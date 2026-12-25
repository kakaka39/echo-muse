package jp.nuits.echomuse.audio

/**
 * Pure-Kotlin controller that reveals subtitle characters monotonically in sync
 * with actual audio playback progress (AudioTrack frames for PCM, elapsed ms for MP3).
 */
class SubtitleSyncController(
    private val sampleRate: Int = 24_000,
) {
    class Segment(
        val text: String,
        val isNewResponse: Boolean,
        val startFrame: Long,
        val weights: FloatArray,
        val totalWeight: Float,
        val estimatedFrames: Long,
        var endFrame: Long? = null,
        var writeCompletedAtMs: Long = 0L,
        var revealedChars: Int = 0,
        var started: Boolean = false,
    )

    private val committed = StringBuilder()
    private val segments = ArrayDeque<Segment>()
    private var lastEmitted: String = ""

    private var lastHeadFrames: Long = -1L
    private var lastHeadAdvanceMs: Long = 0L

    private var msPerWeight: Float = DEFAULT_MS_PER_WEIGHT

    private var mp3ActiveText: String? = null
    private var mp3ActiveWeights: FloatArray = FloatArray(0)
    private var mp3ActiveTotalWeight: Float = 0f
    private var mp3RevealedChars: Int = 0

    @Synchronized
    fun beginPcmSegment(text: String, isNewResponse: Boolean, startFrame: Long): Segment {
        val weights = computeCumulativeWeights(text)
        val totalWeight = if (weights.isNotEmpty()) weights[weights.size - 1] else 0f
        val estimatedFrames = ((totalWeight * msPerWeight * sampleRate) / 1000f)
            .toLong()
            .coerceAtLeast((sampleRate / 10L).coerceAtLeast(1L))
        return Segment(
            text = text,
            isNewResponse = isNewResponse,
            startFrame = startFrame,
            weights = weights,
            totalWeight = totalWeight,
            estimatedFrames = estimatedFrames,
        ).also { segments.addLast(it) }
    }

    @Synchronized
    fun finishPcmSegment(segment: Segment, endFrame: Long, nowMs: Long) {
        segment.endFrame = endFrame
        segment.writeCompletedAtMs = nowMs
        val durationFrames = endFrame - segment.startFrame
        if (durationFrames > 0L && segment.totalWeight > 0f) {
            val actualMs = (durationFrames * 1000f) / sampleRate.toFloat()
            updateSpeakingRate(actualMs / segment.totalWeight)
        }
    }

    @Synchronized
    fun tickPcm(headFrames: Long, nowMs: Long): String? {
        if (mp3ActiveText != null) return null
        if (lastHeadAdvanceMs == 0L || headFrames > lastHeadFrames) {
            lastHeadFrames = headFrames
            lastHeadAdvanceMs = nowMs
        }

        var partial = ""
        while (segments.isNotEmpty()) {
            val seg = segments.first()
            if (seg.text.isEmpty()) {
                segments.removeFirst()
                continue
            }
            if (headFrames < seg.startFrame) {
                break
            }
            if (!seg.started) {
                seg.started = true
                if (seg.isNewResponse && committed.isNotEmpty()) {
                    committed.append("\n\n")
                }
            }
            val end = seg.endFrame
            val stalledAfterWrite = end != null &&
                seg.writeCompletedAtMs > 0L &&
                nowMs - seg.writeCompletedAtMs >= HAL_STALL_WRITE_GRACE_MS &&
                nowMs - lastHeadAdvanceMs >= HAL_STALL_HEAD_GRACE_MS
            if (end != null && (headFrames >= end || stalledAfterWrite)) {
                committed.append(seg.text)
                trimCommittedIfHuge()
                segments.removeFirst()
                continue
            }

            val played = (headFrames - seg.startFrame).coerceAtLeast(0L)
            val targetChars = if (end != null) {
                val effectiveDuration = ((end - seg.startFrame) * FINISH_LEAD_RATIO)
                    .toLong()
                    .coerceAtLeast(1L)
                val frac = (played.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
                charsForFraction(seg.weights, seg.totalWeight, frac)
            } else {
                val denom = maxOf(seg.estimatedFrames, played + (sampleRate / 5L))
                val frac = (played.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                val maxStreamingChars = (seg.text.length - 1).coerceAtLeast(1)
                charsForFraction(seg.weights, seg.totalWeight, frac).coerceAtMost(maxStreamingChars)
            }
            val minChars = if (played > 0L || seg.started) 1 else 0
            seg.revealedChars = maxOf(seg.revealedChars, maxOf(targetChars, minChars))
                .coerceAtMost(seg.text.length)
            partial = seg.text.substring(0, seg.revealedChars)
            break
        }

        return emitIfChanged(partial)
    }

    @Synchronized
    fun beginMp3Segment(text: String, isNewResponse: Boolean, nowMs: Long): Long {
        if (isNewResponse && committed.isNotEmpty()) {
            committed.append("\n\n")
        }
        val weights = computeCumulativeWeights(text)
        val totalWeight = if (weights.isNotEmpty()) weights[weights.size - 1] else 0f
        mp3ActiveText = text
        mp3ActiveWeights = weights
        mp3ActiveTotalWeight = totalWeight
        mp3RevealedChars = 0
        return (totalWeight * msPerWeight).toLong().coerceAtLeast(MIN_MP3_ESTIMATE_MS)
    }

    @Synchronized
    fun tickMp3(text: String, elapsedMs: Long, estimatedMs: Long): String? {
        if (text.isEmpty()) return null
        if (mp3ActiveText != text) {
            mp3ActiveText = text
            mp3ActiveWeights = computeCumulativeWeights(text)
            mp3ActiveTotalWeight = if (mp3ActiveWeights.isNotEmpty()) {
                mp3ActiveWeights[mp3ActiveWeights.size - 1]
            } else {
                0f
            }
            mp3RevealedChars = 0
        }
        val frac = (elapsedMs.toFloat() / estimatedMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        val rawTarget = charsForFraction(mp3ActiveWeights, mp3ActiveTotalWeight, frac)
        val target = if (frac >= FINISH_LEAD_RATIO.toFloat()) {
            text.length
        } else {
            rawTarget.coerceAtMost((text.length - 1).coerceAtLeast(1))
        }
        mp3RevealedChars = maxOf(mp3RevealedChars, target).coerceAtMost(text.length)
        return emitIfChanged(text.substring(0, mp3RevealedChars))
    }

    @Synchronized
    fun finishMp3Segment(text: String, actualElapsedMs: Long): String? {
        val totalWeight = if (mp3ActiveText == text) {
            mp3ActiveTotalWeight
        } else {
            val weights = computeCumulativeWeights(text)
            if (weights.isNotEmpty()) weights[weights.size - 1] else 0f
        }
        if (actualElapsedMs > 0L && totalWeight > 0f) {
            updateSpeakingRate(actualElapsedMs.toFloat() / totalWeight)
        }
        committed.append(text)
        trimCommittedIfHuge()
        mp3ActiveText = null
        mp3ActiveWeights = FloatArray(0)
        mp3ActiveTotalWeight = 0f
        mp3RevealedChars = 0
        return emitIfChanged("")
    }

    @Synchronized
    fun onInterrupt(): String? {
        if (segments.isNotEmpty()) {
            val current = segments.first()
            if (current.revealedChars > 0 && current.revealedChars <= current.text.length) {
                committed.append(current.text.substring(0, current.revealedChars))
                trimCommittedIfHuge()
            }
            segments.clear()
        }
        val activeMp3 = mp3ActiveText
        if (activeMp3 != null && mp3RevealedChars > 0) {
            committed.append(activeMp3.substring(0, mp3RevealedChars.coerceAtMost(activeMp3.length)))
            trimCommittedIfHuge()
        }
        mp3ActiveText = null
        mp3ActiveWeights = FloatArray(0)
        mp3ActiveTotalWeight = 0f
        mp3RevealedChars = 0
        lastHeadFrames = -1L
        lastHeadAdvanceMs = 0L
        return emitIfChanged("")
    }

    @Synchronized
    fun appendCommittedLine(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return null
        if (committed.isNotEmpty()) {
            committed.append("\n\n")
        }
        committed.append(trimmed)
        trimCommittedIfHuge()
        return emitIfChanged("")
    }

    @Synchronized
    fun hasPendingSegments(): Boolean = segments.isNotEmpty() || mp3ActiveText != null

    @Synchronized
    fun reset() {
        committed.setLength(0)
        segments.clear()
        lastEmitted = ""
        lastHeadFrames = -1L
        lastHeadAdvanceMs = 0L
        mp3ActiveText = null
        mp3ActiveWeights = FloatArray(0)
        mp3ActiveTotalWeight = 0f
        mp3RevealedChars = 0
    }

    private fun emitIfChanged(partial: String): String? {
        val candidate = (committed.toString() + partial).takeLast(MAX_SUBTITLE_CHARS)
        if (candidate == lastEmitted) return null
        lastEmitted = candidate
        return candidate
    }

    private fun trimCommittedIfHuge() {
        if (committed.length > MAX_SUBTITLE_CHARS * 2) {
            committed.delete(0, committed.length - MAX_SUBTITLE_CHARS)
        }
    }

    private fun updateSpeakingRate(sampleMsPerWeight: Float) {
        msPerWeight = (msPerWeight * (1f - EMA_ALPHA) + sampleMsPerWeight * EMA_ALPHA)
            .coerceIn(MIN_MS_PER_WEIGHT, MAX_MS_PER_WEIGHT)
    }

    private fun charsForFraction(weights: FloatArray, totalWeight: Float, frac: Float): Int {
        if (weights.isEmpty() || totalWeight <= 0f || frac <= 0f) return 0
        val targetWeight = totalWeight * frac.coerceIn(0f, 1f)
        for (i in weights.indices) {
            if (weights[i] >= targetWeight) return i + 1
        }
        return weights.size
    }

    companion object {
        const val MAX_SUBTITLE_CHARS = 2400
        private const val DEFAULT_MS_PER_WEIGHT = 200f
        private const val MIN_MS_PER_WEIGHT = 100f
        private const val MAX_MS_PER_WEIGHT = 350f
        private const val EMA_ALPHA = 0.3f
        private const val FINISH_LEAD_RATIO = 0.95
        private const val HAL_STALL_WRITE_GRACE_MS = 300L
        private const val HAL_STALL_HEAD_GRACE_MS = 250L
        private const val MIN_MP3_ESTIMATE_MS = 300L

        private val PAUSE_PUNCTUATION = charArrayOf('、', '。', '！', '？', ',', '.', '!', '?', '…', '・')
        private val LIGHT_PUNCTUATION = charArrayOf('「', '」', '『', '』', '（', '）', '(', ')')

        fun computeCumulativeWeights(text: String): FloatArray {
            val out = FloatArray(text.length)
            var sum = 0f
            for (i in text.indices) {
                val ch = text[i]
                val w = when {
                    ch in PAUSE_PUNCTUATION -> 1.8f
                    ch.isWhitespace() || ch in LIGHT_PUNCTUATION -> 0.3f
                    else -> 1.0f
                }
                sum += w
                out[i] = sum
            }
            return out
        }
    }
}
