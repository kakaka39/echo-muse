package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt

enum class NightDimMode(val wireName: String) {
    AUTO("auto"),
    NIGHT("night"),
    DAY("day");

    fun next(): NightDimMode = when (this) {
        AUTO -> NIGHT
        NIGHT -> DAY
        DAY -> AUTO
    }

    companion object {
        fun fromWire(raw: String?): NightDimMode? =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class NightDimConfig(
    val mode: NightDimMode = NightDimMode.AUTO,
    val nightPercent: Int = 0,
    val darkLux: Int = 5,
    val brightLux: Int = 15,
) {
    fun isValid(): Boolean =
        nightPercent in 0..100 &&
            darkLux >= 0 &&
            brightLux in 1..10_000 &&
            darkLux < brightLux
}

data class DisplayDimStyle(
    /** Window screenBrightness override in [0, 1], or -1f for system/normal brightness. */
    val screenBrightness: Float,
    /** Black overlay alpha in 0..255. */
    val scrimAlpha: Int,
    val nightActive: Boolean,
)

object NightDimBrightness {
    const val CALL_NIGHT_BRIGHTNESS = 0.15f
    private const val MIN_STANDBY_BRIGHTNESS = 0.004f
    private const val MAX_STANDBY_BRIGHTNESS = 0.04f
    private const val MAX_SCRIM_ALPHA = 0.80f
    private const val MIN_SCRIM_ALPHA = 0.40f

    fun compute(nightActive: Boolean, nightPercent: Int, inCall: Boolean): DisplayDimStyle {
        if (!nightActive) {
            return DisplayDimStyle(screenBrightness = -1f, scrimAlpha = 0, nightActive = false)
        }
        if (inCall) {
            return DisplayDimStyle(
                screenBrightness = CALL_NIGHT_BRIGHTNESS,
                scrimAlpha = 0,
                nightActive = true,
            )
        }
        val t = nightPercent.coerceIn(0, 100) / 100f
        val brightness = MIN_STANDBY_BRIGHTNESS + (MAX_STANDBY_BRIGHTNESS - MIN_STANDBY_BRIGHTNESS) * t
        val scrimOpacity = MAX_SCRIM_ALPHA - (MAX_SCRIM_ALPHA - MIN_SCRIM_ALPHA) * t
        return DisplayDimStyle(
            screenBrightness = brightness,
            scrimAlpha = (scrimOpacity * 255f).roundToInt().coerceIn(0, 255),
            nightActive = true,
        )
    }
}

class NightDimStore(private val file: File) {
    fun load(): NightDimConfig {
        if (!file.exists()) return NightDimConfig()
        return try {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val mode = NightDimMode.fromWire(obj.optString("mode", "")) ?: return NightDimConfig()
            val nightPercent = parseStrictInt(obj.opt("night_percent")) ?: return NightDimConfig()
            val darkLux = parseStrictInt(obj.opt("dark_lux")) ?: return NightDimConfig()
            val brightLux = parseStrictInt(obj.opt("bright_lux")) ?: return NightDimConfig()
            val cfg = NightDimConfig(
                mode = mode,
                nightPercent = nightPercent,
                darkLux = darkLux,
                brightLux = brightLux,
            )
            if (cfg.isValid()) cfg else NightDimConfig()
        } catch (_: Exception) {
            NightDimConfig()
        }
    }

    fun save(config: NightDimConfig) {
        if (!config.isValid()) {
            throw IllegalArgumentException("Invalid NightDimConfig")
        }
        val parent = file.parentFile ?: throw IOException("Missing parent directory")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create settings directory")
        }
        val payload = JSONObject()
            .put("mode", config.mode.wireName)
            .put("night_percent", config.nightPercent)
            .put("dark_lux", config.darkLux)
            .put("bright_lux", config.brightLux)
            .toString()
            .encodeToByteArray()

        val temp = File.createTempFile("night-dim-", ".tmp", parent)
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: Exception) {
            try {
                temp.delete()
            } catch (_: Exception) {
            }
            if (e is IOException) throw e
            throw IOException("Failed to persist settings", e)
        }
    }
}

internal fun parseStrictInt(raw: Any?): Int? {
    if (raw !is Number) return null
    val d = raw.toDouble()
    if (!d.isFinite() || d % 1.0 != 0.0) return null
    if (d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
    return d.toInt()
}

/**
 * Pure hysteresis + hold-timer state machine for on-change ambient light sensors.
 * Ignores non-finite/negative values and requires dark_lux or below for [darkHoldMs]
 * to dim, or bright_lux or above for [brightHoldMs] to brighten.
 */
class AutoDimTimerStateMachine(
    var sensorAvailable: Boolean = false,
    val darkHoldMs: Long = 4_000L,
    val brightHoldMs: Long = 1_000L,
) {
    var ambientLux: Int? = null
        private set
    var autoNightActive: Boolean = false
        private set
    var pendingTarget: Boolean? = null
        private set
    var pendingDeadlineMs: Long = 0L
        private set

    fun onSensorReading(rawLux: Float, config: NightDimConfig, nowMs: Long): Long? {
        if (!rawLux.isFinite() || rawLux < 0f) return remainingDelayMs(nowMs)
        ambientLux = rawLux.roundToInt()
        return evaluate(rawLux.toDouble(), config, nowMs)
    }

    fun onConfigChanged(config: NightDimConfig, nowMs: Long): Long? {
        val current = ambientLux ?: return null
        return evaluate(current.toDouble(), config, nowMs)
    }

    private fun evaluate(lux: Double, config: NightDimConfig, nowMs: Long): Long? {
        if (!sensorAvailable) {
            clearPending()
            return null
        }
        val desired: Boolean? = when {
            lux <= config.darkLux && !autoNightActive -> true
            lux >= config.brightLux && autoNightActive -> false
            else -> null
        }
        if (desired == null) {
            clearPending()
            return null
        }
        if (pendingTarget != desired) {
            val hold = if (desired) darkHoldMs else brightHoldMs
            pendingTarget = desired
            pendingDeadlineMs = nowMs + hold
        }
        return remainingDelayMs(nowMs)
    }

    fun onTimerTick(nowMs: Long): Boolean {
        val target = pendingTarget ?: return false
        if (nowMs < pendingDeadlineMs) return false
        autoNightActive = target
        clearPending()
        return true
    }

    fun effectiveNightActive(mode: NightDimMode): Boolean = when (mode) {
        NightDimMode.NIGHT -> true
        NightDimMode.DAY -> false
        NightDimMode.AUTO -> sensorAvailable && autoNightActive
    }

    private fun remainingDelayMs(nowMs: Long): Long? {
        if (pendingTarget == null) return null
        return (pendingDeadlineMs - nowMs).coerceAtLeast(0L)
    }

    private fun clearPending() {
        pendingTarget = null
        pendingDeadlineMs = 0L
    }
}

data class NightDimSnapshot(
    val config: NightDimConfig,
    val nightActive: Boolean,
    val ambientLux: Int?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("mode", config.mode.wireName)
        .put("night_active", nightActive)
        .put("ambient_lux", ambientLux ?: JSONObject.NULL)
        .put("night_percent", config.nightPercent)
        .put("dark_lux", config.darkLux)
        .put("bright_lux", config.brightLux)
}

class NightDimController(
    private val store: NightDimStore?,
    sensorAvailable: Boolean,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val scheduleTimer: (delayMs: Long, action: () -> Unit) -> Unit = { _, _ -> },
    private val cancelTimer: () -> Unit = {},
    private val onChanged: (NightDimSnapshot) -> Unit = {},
) {
    private val lock = Any()
    private val stateMachine = AutoDimTimerStateMachine(sensorAvailable = sensorAvailable)
    private var config: NightDimConfig = synchronized(lock) { store?.load() ?: NightDimConfig() }

    fun snapshot(): NightDimSnapshot = synchronized(lock) {
        buildSnapshotLocked()
    }

    fun cycleMode(): NightDimSnapshot {
        val snap = synchronized(lock) {
            val next = config.copy(mode = config.mode.next())
            try {
                store?.save(next)
            } catch (_: Exception) {
                // Never crash UI button interaction on persistence failure.
            }
            config = next
            buildSnapshotLocked()
        }
        onChanged(snap)
        return snap
    }

    fun onSensorReading(rawLux: Float) {
        if (!rawLux.isFinite() || rawLux < 0f) return
        val prevTarget: Boolean?
        val nextTarget: Boolean?
        val delayMs: Long?
        synchronized(lock) {
            prevTarget = stateMachine.pendingTarget
            delayMs = stateMachine.onSensorReading(rawLux, config, nowMs())
            nextTarget = stateMachine.pendingTarget
        }
        syncTimer(prevTarget, nextTarget, delayMs)
    }

    fun onTimerFired() {
        val snap: NightDimSnapshot? = synchronized(lock) {
            if (stateMachine.onTimerTick(nowMs())) buildSnapshotLocked() else null
        }
        if (snap != null) {
            onChanged(snap)
        }
    }

    fun updateFromCommand(params: JSONObject): NightDimSnapshot {
        val hasMode = params.has("mode")
        val hasPercent = params.has("night_percent")
        val hasDark = params.has("dark_lux")
        val hasBright = params.has("bright_lux")
        if (!hasMode && !hasPercent && !hasDark && !hasBright) {
            throw CommandFailure("invalid_params", "At least one setting must be provided")
        }

        val parsedMode = if (hasMode) {
            val raw = params.opt("mode")
            if (raw !is String) {
                throw CommandFailure("invalid_params", "mode must be auto, night, or day")
            }
            NightDimMode.fromWire(raw)
                ?: throw CommandFailure("invalid_params", "mode must be auto, night, or day")
        } else null

        val parsedPercent = if (hasPercent) {
            parseStrictInt(params.opt("night_percent"))?.takeIf { it in 0..100 }
                ?: throw CommandFailure("invalid_params", "night_percent must be an integer from 0 to 100")
        } else null

        val parsedDark = if (hasDark) {
            parseStrictInt(params.opt("dark_lux"))?.takeIf { it >= 0 }
                ?: throw CommandFailure("invalid_params", "dark_lux must be a non-negative integer")
        } else null

        val parsedBright = if (hasBright) {
            parseStrictInt(params.opt("bright_lux"))?.takeIf { it in 1..10_000 }
                ?: throw CommandFailure("invalid_params", "bright_lux must be an integer from 1 to 10000")
        } else null

        val prevTarget: Boolean?
        val nextTarget: Boolean?
        val delayMs: Long?
        val snap: NightDimSnapshot
        synchronized(lock) {
            val next = NightDimConfig(
                mode = parsedMode ?: config.mode,
                nightPercent = parsedPercent ?: config.nightPercent,
                darkLux = parsedDark ?: config.darkLux,
                brightLux = parsedBright ?: config.brightLux,
            )
            if (!next.isValid()) {
                throw CommandFailure("invalid_params", "dark_lux must be less than bright_lux")
            }
            try {
                store?.save(next)
            } catch (_: Exception) {
                throw CommandFailure(STORAGE_ERROR, STORAGE_ERROR_MESSAGE)
            }
            config = next
            prevTarget = stateMachine.pendingTarget
            delayMs = stateMachine.onConfigChanged(config, nowMs())
            nextTarget = stateMachine.pendingTarget
            snap = buildSnapshotLocked()
        }
        syncTimer(prevTarget, nextTarget, delayMs)
        onChanged(snap)
        return snap
    }

    private fun syncTimer(prevTarget: Boolean?, nextTarget: Boolean?, delayMs: Long?) {
        if (nextTarget == null) {
            if (prevTarget != null) cancelTimer()
            return
        }
        if (prevTarget != nextTarget && delayMs != null) {
            cancelTimer()
            scheduleTimer(delayMs) { onTimerFired() }
        }
    }

    private fun buildSnapshotLocked(): NightDimSnapshot = NightDimSnapshot(
        config = config,
        nightActive = stateMachine.effectiveNightActive(config.mode),
        ambientLux = stateMachine.ambientLux,
    )

    companion object {
        const val STORAGE_ERROR = "storage_error"
        const val STORAGE_ERROR_MESSAGE = "Failed to save night mode settings."
    }
}
