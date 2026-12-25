package jp.nuits.echomuse.audio

/**
 * Splits incremental Muse subtitle deltas into complete, deduplicated utterances
 * suitable for sentence-by-sentence TTS synthesis.
 */
class SentenceChunker(
    private val maxChunkLength: Int = DEFAULT_MAX_CHUNK_LENGTH,
    private val minFirstChars: Int = DEFAULT_MIN_FIRST_CHARS,
    private val minSubsequentChars: Int = DEFAULT_MIN_SUBSEQUENT_CHARS,
    private val dedupeWindowSize: Int = 8,
) {
    private var activeResponseId: String? = null
    private var emittedInResponse: Boolean = false
    private val pending = StringBuilder()
    private val recentNormalized = ArrayDeque<String>()

    @Synchronized
    fun onDelta(responseId: String, delta: String): List<String> {
        val out = mutableListOf<String>()
        activeResponseId = responseId
        if (delta.isEmpty()) return out
        pending.append(delta)
        drainReadySentences(out)
        return out
    }

    @Synchronized
    fun flushIdle(minChars: Int = 1): List<String> {
        if (pending.length < minChars) return emptyList()
        val out = mutableListOf<String>()
        flushPendingInto(out)
        emittedInResponse = false
        return out
    }

    @Synchronized
    fun onDone(responseId: String?, fullText: String): List<String> {
        val out = mutableListOf<String>()
        if (responseId != null) {
            activeResponseId = responseId
        }
        if (!emittedInResponse && pending.isEmpty() && fullText.isNotBlank()) {
            pending.append(fullText)
        }
        flushPendingInto(out)
        emittedInResponse = false
        return out
    }

    @Synchronized
    fun reset() {
        activeResponseId = null
        emittedInResponse = false
        pending.setLength(0)
        recentNormalized.clear()
    }

    private fun drainReadySentences(out: MutableList<String>) {
        drainFrom(pending, out, forceAll = false)
    }

    private fun flushPendingInto(out: MutableList<String>) {
        drainFrom(pending, out, forceAll = true)
    }

    private fun drainFrom(buf: StringBuilder, out: MutableList<String>, forceAll: Boolean) {
        while (buf.isNotEmpty()) {
            val terminatorIdx = findSplitTerminatorIndex(buf, forceAll)
            if (terminatorIdx >= 0) {
                val endIdx = consumeTrailingTerminators(buf, terminatorIdx)
                val chunk = buf.substring(0, endIdx)
                buf.delete(0, endIdx)
                emitIfNew(chunk, out)
                continue
            }
            if (buf.length > maxChunkLength) {
                val splitIdx = findSoftSplitIndex(buf, maxChunkLength)
                val chunk = buf.substring(0, splitIdx)
                buf.delete(0, splitIdx)
                emitIfNew(chunk, out)
                continue
            }
            if (forceAll) {
                val chunk = buf.toString()
                buf.setLength(0)
                emitIfNew(chunk, out)
            }
            break
        }
    }

    private fun findSplitTerminatorIndex(buf: CharSequence, forceAll: Boolean): Int {
        for (i in 0 until buf.length) {
            val ch = buf[i]
            if (ch == '\n') {
                if (forceAll || (emittedInResponse && i >= minSubsequentChars)) return i
                continue
            }
            if (ch in TERMINATORS) {
                val threshold = if (!emittedInResponse) minFirstChars else minSubsequentChars
                if (forceAll || i + 1 >= threshold) return i
            }
        }
        return -1
    }

    private fun consumeTrailingTerminators(buf: CharSequence, firstIdx: Int): Int {
        var idx = firstIdx + 1
        while (idx < buf.length && (buf[idx] in TERMINATORS || buf[idx] in CLOSING_QUOTES)) {
            idx++
        }
        return idx
    }

    private fun findSoftSplitIndex(buf: CharSequence, limit: Int): Int {
        val searchEnd = limit.coerceAtMost(buf.length)
        for (i in searchEnd - 1 downTo (limit / 3).coerceAtLeast(1)) {
            val ch = buf[i]
            if (ch == '、' || ch == ',' || ch == ' ') {
                return i + 1
            }
        }
        return searchEnd
    }

    private fun emitIfNew(raw: String, out: MutableList<String>) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val normalized = normalize(trimmed)
        if (normalized.isEmpty()) return
        if (recentNormalized.contains(normalized)) return
        recentNormalized.addLast(normalized)
        while (recentNormalized.size > dedupeWindowSize) {
            recentNormalized.removeFirst()
        }
        emittedInResponse = true
        out.add(trimmed)
    }

    private fun normalize(text: String): String =
        text.replace(WHITESPACE_REGEX, "")

    companion object {
        const val DEFAULT_MAX_CHUNK_LENGTH = 110
        const val DEFAULT_MIN_FIRST_CHARS = 6
        const val DEFAULT_MIN_SUBSEQUENT_CHARS = 28
        private val TERMINATORS = charArrayOf('。', '！', '？', '!', '?', '\n')
        private val CLOSING_QUOTES = charArrayOf('」', '』', '）', ')', '"')
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
