package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.SavedPairing
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NightDimControllerTest {

    private fun expectFailure(block: () -> Unit): CommandFailure {
        try {
            block()
        } catch (e: CommandFailure) {
            return e
        }
        fail("Expected CommandFailure")
        throw AssertionError()
    }

    @Test
    fun `store round-trips valid config and falls back on corrupt file`() {
        val dir = Files.createTempDirectory("night-dim-store").toFile()
        try {
            val file = File(dir, "night-dim.json")
            val store = NightDimStore(file)
            assertEquals(NightDimConfig(), store.load())

            val custom = NightDimConfig(
                mode = NightDimMode.NIGHT,
                nightPercent = 35,
                darkLux = 3,
                brightLux = 25,
            )
            store.save(custom)
            assertEquals(custom, store.load())

            // Corrupt JSON falls back to defaults
            file.writeText("{not valid json")
            assertEquals(NightDimConfig(), store.load())

            // Invalid dark_lux >= bright_lux falls back to defaults
            file.writeText("""{"mode":"auto","night_percent":10,"dark_lux":20,"bright_lux":15}""")
            assertEquals(NightDimConfig(), store.load())

            // Out-of-range night_percent falls back to defaults
            file.writeText("""{"mode":"auto","night_percent":120,"dark_lux":5,"bright_lux":15}""")
            assertEquals(NightDimConfig(), store.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `config validation rejects invalid ranges and thresholds`() {
        assertTrue(NightDimConfig(NightDimMode.AUTO, 0, 0, 1).isValid())
        assertTrue(NightDimConfig(NightDimMode.DAY, 100, 9999, 10_000).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, -1, 5, 15).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, 101, 5, 15).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, 0, -1, 15).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, 0, 5, 0).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, 0, 5, 10_001).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, 0, 15, 15).isValid())
        assertFalse(NightDimConfig(NightDimMode.AUTO, 0, 20, 15).isValid())
    }

    @Test
    fun `cycleMode rotates auto to night to day to auto`() {
        val dir = Files.createTempDirectory("night-dim-cycle").toFile()
        try {
            val store = NightDimStore(File(dir, "night-dim.json"))
            val ctrl = NightDimController(store = store, sensorAvailable = false)
            assertEquals(NightDimMode.AUTO, ctrl.snapshot().config.mode)
            assertFalse(ctrl.snapshot().nightActive)

            val night = ctrl.cycleMode()
            assertEquals(NightDimMode.NIGHT, night.config.mode)
            assertTrue(night.nightActive)

            val day = ctrl.cycleMode()
            assertEquals(NightDimMode.DAY, day.config.mode)
            assertFalse(day.nightActive)

            val auto = ctrl.cycleMode()
            assertEquals(NightDimMode.AUTO, auto.config.mode)
            assertFalse(auto.nightActive)

            assertEquals(NightDimMode.AUTO, store.load().mode)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `auto dim timer handles 4s dark hold, 1s bright hold, initial spike cancel, deadband, and invalid readings`() {
        var clock = 0L
        var scheduledDelay: Long? = null
        var scheduledAction: (() -> Unit)? = null
        var cancelledCount = 0
        val cfg = NightDimConfig(mode = NightDimMode.AUTO, darkLux = 5, brightLux = 15)

        val ctrl = NightDimController(
            store = null,
            sensorAvailable = true,
            nowMs = { clock },
            scheduleTimer = { delay, action ->
                scheduledDelay = delay
                scheduledAction = {
                    scheduledDelay = null
                    scheduledAction = null
                    action()
                }
            },
            cancelTimer = {
                cancelledCount += 1
                scheduledDelay = null
                scheduledAction = null
            },
        )

        // Ignore non-finite / negative values
        ctrl.onSensorReading(Float.NaN)
        ctrl.onSensorReading(Float.POSITIVE_INFINITY)
        ctrl.onSensorReading(-2f)
        assertNull(ctrl.snapshot().ambientLux)
        assertNull(scheduledDelay)

        // Simulate Echo Show 5 initial 0-lux spike followed by real bright reading 500ms later
        ctrl.onSensorReading(0f)
        assertEquals(4_000L, scheduledDelay)
        assertFalse(ctrl.snapshot().nightActive)
        clock = 500L
        ctrl.onSensorReading(40f)
        assertNull(scheduledDelay)
        assertTrue(cancelledCount >= 1)
        assertFalse(ctrl.snapshot().nightActive)

        // Sustained dark for 4s triggers night mode
        clock = 1_000L
        ctrl.onSensorReading(5f)
        assertEquals(4_000L, scheduledDelay)
        clock = 4_999L
        ctrl.onTimerFired()
        assertFalse(ctrl.snapshot().nightActive)
        clock = 5_000L
        scheduledAction?.invoke()
        assertTrue(ctrl.snapshot().nightActive)

        // Deadband keeps previous state
        clock = 6_000L
        ctrl.onSensorReading(10f)
        assertNull(scheduledDelay)
        assertTrue(ctrl.snapshot().nightActive)

        // Bright reading held for 1s clears night mode
        clock = 7_000L
        ctrl.onSensorReading(15f)
        assertEquals(1_000L, scheduledDelay)
        clock = 7_999L
        ctrl.onTimerFired()
        assertTrue(ctrl.snapshot().nightActive)
        clock = 8_000L
        scheduledAction?.invoke()
        assertFalse(ctrl.snapshot().nightActive)
    }

    @Test
    fun `no sensor device stays day in auto mode while manual night and day still work`() {
        val ctrl = NightDimController(store = null, sensorAvailable = false)
        ctrl.onSensorReading(0f)
        assertFalse(ctrl.snapshot().nightActive)
        assertEquals(NightDimMode.NIGHT, ctrl.cycleMode().config.mode)
        assertTrue(ctrl.snapshot().nightActive)
        assertEquals(NightDimMode.DAY, ctrl.cycleMode().config.mode)
        assertFalse(ctrl.snapshot().nightActive)
    }

    @Test
    fun `brightness computation interpolates standby dimming and caps call brightness`() {
        val day = NightDimBrightness.compute(nightActive = false, nightPercent = 0, inCall = false)
        assertEquals(-1f, day.screenBrightness, 0.0001f)
        assertEquals(0, day.scrimAlpha)

        val dayCall = NightDimBrightness.compute(nightActive = false, nightPercent = 0, inCall = true)
        assertEquals(-1f, dayCall.screenBrightness, 0.0001f)
        assertEquals(0, dayCall.scrimAlpha)

        val night0 = NightDimBrightness.compute(nightActive = true, nightPercent = 0, inCall = false)
        assertEquals(0.004f, night0.screenBrightness, 0.0001f)
        assertEquals(204, night0.scrimAlpha) // 80% of 255

        val night50 = NightDimBrightness.compute(nightActive = true, nightPercent = 50, inCall = false)
        assertEquals(0.022f, night50.screenBrightness, 0.0001f)
        assertEquals(153, night50.scrimAlpha) // 60% of 255

        val night100 = NightDimBrightness.compute(nightActive = true, nightPercent = 100, inCall = false)
        assertEquals(0.04f, night100.screenBrightness, 0.0001f)
        assertEquals(102, night100.scrimAlpha) // 40% of 255

        val nightCall = NightDimBrightness.compute(nightActive = true, nightPercent = 0, inCall = true)
        assertEquals(0.15f, nightCall.screenBrightness, 0.0001f)
        assertEquals(0, nightCall.scrimAlpha)
    }

    @Test
    fun `commands enforce pairing, validate inputs, round-trip, and hide path on storage_error`() {
        val dir = Files.createTempDirectory("night-dim-cmd").toFile()
        val runtime = EchoMuseRuntime
        val gadgetStore = GadgetStateStore(dir)
        val nightFile = File(dir, "night-dim.json")
        try {
            runtime.attachStoreForTest(gadgetStore, initialState = EchoMuseUiState())
            runtime.resetNightDimForTest(store = NightDimStore(nightFile), sensorAvailable = true)

            // Unpaired rejection
            assertEquals("unpaired", expectFailure {
                runtime.executeDeviceCommand("display.status", JSONObject(), ownerKey = "wrong")
            }.code)
            assertEquals("unpaired", expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject().put("mode", "night"), ownerKey = "wrong")
            }.code)

            // Pair device
            val pairing = SavedPairing("test", "refresh", "device", "", "", "", "", 0, "none", "gadget-123abc")
            gadgetStore.saveNewPairing(pairing)
            runtime.refreshStateFromDisk()
            val owner = gadgetStore.loadPairing()!!.pairingId

            val initial = runtime.executeDeviceCommand("display.status", JSONObject(), ownerKey = owner)
            assertEquals("auto", initial.getString("mode"))
            assertFalse(initial.getBoolean("night_active"))
            assertTrue(initial.isNull("ambient_lux"))
            assertEquals(0, initial.getInt("night_percent"))
            assertEquals(5, initial.getInt("dark_lux"))
            assertEquals(15, initial.getInt("bright_lux"))

            // Partial update round-trip
            val updated = runtime.executeDeviceCommand(
                "display.set_night_mode",
                JSONObject()
                    .put("mode", "night")
                    .put("night_percent", 40)
                    .put("dark_lux", 8)
                    .put("bright_lux", 30),
                ownerKey = owner,
            )
            assertEquals("night", updated.getString("mode"))
            assertTrue(updated.getBoolean("night_active"))
            assertEquals(40, updated.getInt("night_percent"))
            assertEquals(8, updated.getInt("dark_lux"))
            assertEquals(30, updated.getInt("bright_lux"))

            // Validation failures
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject(), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject().put("mode", "invalid"), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject().put("night_percent", 101), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject().put("dark_lux", 30), ownerKey = owner)
            }.code)
            assertEquals("invalid_params", expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject().put("bright_lux", 8), ownerKey = owner)
            }.code)

            // Storage failure returns fixed storage_error without leaking file path
            val blockingParent = File(dir, "blocked-file")
            blockingParent.writeText("not a directory")
            val failingStore = NightDimStore(File(blockingParent, "night-dim.json"))
            runtime.resetNightDimForTest(store = failingStore, sensorAvailable = true)
            val err = expectFailure {
                runtime.executeDeviceCommand("display.set_night_mode", JSONObject().put("mode", "day"), ownerKey = owner)
            }
            assertEquals("storage_error", err.code)
            assertFalse(err.message.contains(dir.absolutePath))
            assertFalse(err.message.contains("night-dim.json"))

            // device.guide stays within 4096 UTF-8 bytes
            val guide = requireNotNull(runtime.buildDeviceDescription("test").guide)
            assertTrue(guide.toByteArray(Charsets.UTF_8).size in 1..4096)
            assertTrue(guide.contains("display.status"))
            assertTrue(guide.contains("display.set_night_mode"))
        } finally {
            runtime.resetNightDimForTest(store = null, sensorAvailable = false)
            runtime.attachStoreForTest(null, initialState = EchoMuseUiState())
            dir.deleteRecursively()
        }
    }
}
