package jp.nuits.echomuse.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import jp.nuits.muse.audio.AndroidPcm24kTrack
import jp.nuits.muse.audio.SoundPlayer
import jp.nuits.muse.protocol.VoicePcmSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/**
 * Wraps [AndroidPcm24kTrack] so official Muse call audio can be muted cleanly
 * while keeping the ability to fall back to the official voice if TTS fails.
 */
class MuteablePcmSink(
    private val delegate: AndroidPcm24kTrack,
    @Volatile var muted: Boolean,
    @Volatile var irodoriSpeaking: Boolean = false,
    @Volatile var typingActive: Boolean = false,
) : VoicePcmSink, Closeable {
    override val queueCapacityBytes: Int
        get() = delegate.queueCapacityBytes

    override val queuedBytes: Int
        get() = when {
            typingActive -> maxOf(delegate.queuedBytes, 4800)
            muted -> if (irodoriSpeaking) 4800 else 0
            else -> delegate.queuedBytes
        }

    override fun writePcm(pcm: ByteArray): Int {
        if (muted) return pcm.size
        return delegate.writePcm(pcm)
    }

    override fun flushPcm(): Int = delegate.flushPcm()

    override fun close() {
        delegate.close()
    }
}

sealed class IrodoriHealthResult {
    data object Ok : IrodoriHealthResult()
    data class Unauthorized(val code: Int = 401) : IrodoriHealthResult()
    data class Error(val code: Int, val message: String) : IrodoriHealthResult()
}

private class IrodoriHttpException(val code: Int, message: String) : IOException(message)

private class ByteArrayMediaDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0L || position >= data.size) return -1
        val pos = position.toInt()
        val toRead = size.coerceAtMost(data.size - pos)
        System.arraycopy(data, pos, buffer, offset, toRead)
        return toRead
    }

    override fun getSize(): Long = data.size.toLong()

    override fun close() {}
}

object IrodoriTtsClient {
    private const val TAG = "IrodoriTtsClient"
    private const val SAMPLE_RATE = 24_000
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val HEALTH_READ_TIMEOUT_MS = 8_000
    private const val SPEECH_READ_TIMEOUT_MS = 30_000
    private const val MAX_MP3_BYTES = 2 * 1024 * 1024

    fun checkHealth(config: IrodoriTtsConfig): IrodoriHealthResult {
        val base = config.baseUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) {
            return IrodoriHealthResult.Error(0, "Base URL must start with https://")
        }
        if (config.apiKey.isBlank()) {
            return IrodoriHealthResult.Error(0, "API key is empty")
        }
        var conn: HttpsURLConnection? = null
        return try {
            conn = (URL("$base/health").openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = HEALTH_READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
                setRequestProperty("ngrok-skip-browser-warning", "1")
                setRequestProperty("X-Tunnel-Skip-AntiPhishing-Page", "true")
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            when (code) {
                200 -> IrodoriHealthResult.Ok
                401 -> IrodoriHealthResult.Unauthorized(401)
                else -> IrodoriHealthResult.Error(code, "HTTP $code")
            }
        } catch (e: Exception) {
            IrodoriHealthResult.Error(0, e.message ?: "connection failed")
        } finally {
            conn?.disconnect()
        }
    }

    fun fetchBaseUrlFromGist(gistRawUrl: String): String {
        val normalized = IrodoriTtsConfig.normalizeHttpsUrl(gistRawUrl)
        require(normalized.isNotEmpty()) { "Gist URL is empty" }
        var conn: HttpsURLConnection? = null
        try {
            conn = (URL(normalized).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = HEALTH_READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code != 200) throw IrodoriHttpException(code, "Gist HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val url = JSONObject(body).optString("base_url", "")
            val baseUrl = IrodoriTtsConfig.normalizeHttpsUrl(url)
            if (baseUrl.isEmpty()) throw IOException("base_url missing in Gist JSON")
            return baseUrl
        } finally {
            conn?.disconnect()
        }
    }

    fun streamPcm(
        config: IrodoriTtsConfig,
        text: String,
        activeConnectionRef: AtomicReference<HttpsURLConnection?>,
        onFirstChunk: (latencyMs: Long) -> Unit,
        onPcmBytes: (data: ByteArray, length: Int) -> Unit,
        shouldCancel: () -> Boolean,
    ) {
        val base = IrodoriTtsConfig.normalizeHttpsUrl(config.baseUrl)
        val payload = JSONObject()
            .put("model", "irodori-tts-v5-mf")
            .put("input", text)
            .put("voice", config.voice.ifBlank { "mio" })
            .put("response_format", "pcm")
            .put("codec_decoder", "fast-24k")
            .toString()
            .encodeToByteArray()

        val startMs = SystemClock.elapsedRealtime()
        val conn = (URL("$base/v1/audio/speech").openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = SPEECH_READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            setRequestProperty("ngrok-skip-browser-warning", "1")
            setRequestProperty("X-Tunnel-Skip-AntiPhishing-Page", "true")
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(payload.size)
        }
        activeConnectionRef.set(conn)
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code != 200) {
                val errBody = try {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
                } catch (_: Exception) {
                    ""
                }
                throw IrodoriHttpException(code, "TTS HTTP $code $errBody".trim())
            }
            val buf = ByteArray(4096)
            var remainder = -1
            var gotFirst = false
            conn.inputStream.use { input ->
                while (!shouldCancel()) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    if (!gotFirst) {
                        gotFirst = true
                        val latency = SystemClock.elapsedRealtime() - startMs
                        Log.i(TAG, "First PCM chunk in ${latency}ms (len=${text.length})")
                        onFirstChunk(latency)
                    }
                    // Keep 16-bit PCM sample alignment across chunk boundaries.
                    if (remainder >= 0) {
                        val aligned = ByteArray(read + 1)
                        aligned[0] = remainder.toByte()
                        System.arraycopy(buf, 0, aligned, 1, read)
                        val usable = aligned.size and -2
                        if (usable > 0) onPcmBytes(aligned, usable)
                        remainder = if (usable < aligned.size) aligned[aligned.size - 1].toInt() and 0xFF else -1
                    } else {
                        val usable = read and -2
                        if (usable > 0) onPcmBytes(buf, usable)
                        remainder = if (usable < read) buf[read - 1].toInt() and 0xFF else -1
                    }
                }
            }
        } finally {
            activeConnectionRef.compareAndSet(conn, null)
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    fun fetchMp3(
        config: IrodoriTtsConfig,
        text: String,
        activeConnectionRef: AtomicReference<HttpsURLConnection?>,
    ): ByteArray {
        val base = IrodoriTtsConfig.normalizeHttpsUrl(config.baseUrl)
        val payload = JSONObject()
            .put("model", "irodori-tts-v5-mf")
            .put("input", text)
            .put("voice", config.voice.ifBlank { "mio" })
            .put("response_format", "mp3")
            .toString()
            .encodeToByteArray()

        val conn = (URL("$base/v1/audio/speech").openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = SPEECH_READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer ${config.apiKey}")
            setRequestProperty("ngrok-skip-browser-warning", "1")
            setRequestProperty("X-Tunnel-Skip-AntiPhishing-Page", "true")
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(payload.size)
        }
        activeConnectionRef.set(conn)
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code != 200) {
                throw IrodoriHttpException(code, "TTS HTTP $code")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            conn.inputStream.use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    if (out.size() + read > MAX_MP3_BYTES) break
                    out.write(buf, 0, read)
                }
            }
            return out.toByteArray()
        } finally {
            activeConnectionRef.compareAndSet(conn, null)
            try {
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    fun createPcm24kAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(SAMPLE_RATE / 2)
        val bufSize = (minBuf * 2).coerceAtLeast(SAMPLE_RATE)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufSize)
            .build()
    }
}

/**
 * Coordinates sentence chunking, FIFO queuing, HTTP streaming, AudioTrack/MP3 playback,
 * half-duplex echo suppression, and fallback for a single Echo Muse live call.
 */
class IrodoriCallSpeaker(
    private val store: IrodoriTtsStore,
    private val scope: CoroutineScope,
    private val mp3PlayerProvider: () -> SoundPlayer,
    private val onMicMuteNeeded: (durationMs: Long) -> Unit,
    private val onPlaybackActive: (Boolean) -> Unit = {},
    private val onSubtitleTextChanged: (String) -> Unit = {},
    private val onFallbackToOfficial: (reason: String) -> Unit,
) : Closeable {
    private data class QueuedUtterance(
        val text: String,
        val isNewResponse: Boolean,
        val enqueuedAtMs: Long,
    )

    private sealed class PreparedUtterance {
        data class PcmStream(
            val text: String,
            val isNewResponse: Boolean,
            val chunks: Channel<ByteArray>,
        ) : PreparedUtterance()

        data class Mp3Bytes(
            val text: String,
            val isNewResponse: Boolean,
            val bytes: ByteArray,
        ) : PreparedUtterance()
    }

    private val chunker = SentenceChunker()
    private val subtitleSync = SubtitleSyncController(sampleRate = 24_000)
    private val queue = Channel<QueuedUtterance>(capacity = 32)
    private val readyChannel = Channel<PreparedUtterance>(capacity = Channel.UNLIMITED)
    private val activeConnection = AtomicReference<HttpsURLConnection?>()
    private val interrupted = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val fellBack = AtomicBoolean(false)
    private val writingAudio = AtomicBoolean(false)
    private val playbackActiveReported = AtomicBoolean(false)

    @Volatile
    private var currentConfig: IrodoriTtsConfig = store.load()
    @Volatile
    private var lastDeltaResponseId: String? = null
    @Volatile
    private var pendingNewResponse: Boolean = false
    @Volatile
    private var totalFramesWritten: Long = 0L
    @Volatile
    private var activeMp3Player: MediaPlayer? = null
    @Volatile
    private var activeMp3Done: CompletableDeferred<Unit>? = null
    private var audioTrack: AudioTrack? = null
    private var idleFlushJob: Job? = null
    private var fetchJob: Job? = null
    private var playJob: Job? = null
    private var subtitleJob: Job? = null
    private var warmupJob: Job? = null

    fun start() {
        warmupJob = scope.launch(Dispatchers.IO) {
            refreshConfigAndCheckHealth(allowWarmup = true)
        }
        fetchJob = scope.launch(Dispatchers.IO) {
            for (item in queue) {
                if (closed.get() || fellBack.get()) break
                val ageMs = SystemClock.elapsedRealtime() - item.enqueuedAtMs
                if (ageMs > MAX_QUEUE_AGE_MS) {
                    Log.w(TAG, "Dropping stale TTS utterance (${ageMs}ms old)")
                    continue
                }
                interrupted.set(false)
                fetchWithRetry(item)
            }
            readyChannel.close()
        }
        playJob = scope.launch(Dispatchers.IO) {
            for (prepared in readyChannel) {
                if (closed.get() || fellBack.get()) break
                if (interrupted.get()) {
                    if (prepared is PreparedUtterance.PcmStream) prepared.chunks.cancel()
                    continue
                }
                try {
                    playPrepared(prepared)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "playPrepared error: ${e.message}", e)
                }
            }
        }
        subtitleJob = scope.launch(Dispatchers.Default) {
            while (isActive && !closed.get() && !fellBack.get()) {
                if (currentConfig.format != IrodoriTtsConfig.FORMAT_MP3) {
                    val head = currentPlaybackHeadFrames()
                    subtitleSync.tickPcm(head, SystemClock.elapsedRealtime())?.let { subtitle ->
                        onSubtitleTextChanged(subtitle)
                    }
                }
                if (!writingAudio.get() && !subtitleSync.hasPendingSegments()) {
                    reportPlaybackActive(false)
                }
                delay(SUBTITLE_TICK_MS)
            }
        }
    }

    fun appendUserLine(line: String) {
        if (closed.get()) return
        subtitleSync.appendCommittedLine(line)?.let { subtitle ->
            onSubtitleTextChanged(subtitle)
        }
        pendingNewResponse = true
    }

    fun onTranscriptDelta(responseId: String, delta: String) {
        if (closed.get() || fellBack.get()) return
        if (responseId.isNotEmpty() && responseId != lastDeltaResponseId) {
            if (lastDeltaResponseId != null) {
                pendingNewResponse = true
            }
            lastDeltaResponseId = responseId
        }
        val sentences = chunker.onDelta(responseId, delta)
        if (sentences.isNotEmpty()) {
            Log.i(TAG, "emit reason=delta count=${sentences.size} lens=${sentences.map { it.length }}")
            enqueueAll(sentences)
        }
        scheduleIdleFlush()
    }

    fun onTranscriptDone(responseId: String?, fullText: String) {
        if (closed.get() || fellBack.get()) return
        idleFlushJob?.cancel()
        if (!responseId.isNullOrEmpty() && responseId != lastDeltaResponseId) {
            if (lastDeltaResponseId != null) {
                pendingNewResponse = true
            }
            lastDeltaResponseId = responseId
        }
        val sentences = chunker.onDone(responseId, fullText)
        Log.i(TAG, "onDone len=${fullText.length} emit=${sentences.map { it.length }}")
        if (sentences.isNotEmpty()) {
            enqueueAll(sentences)
        }
    }

    private fun scheduleIdleFlush() {
        idleFlushJob?.cancel()
        idleFlushJob = scope.launch(Dispatchers.Default) {
            delay(IDLE_FLUSH_MS)
            val flushed = chunker.flushIdle(minChars = 1)
            if (flushed.isNotEmpty()) {
                Log.i(TAG, "emit reason=idle lens=${flushed.map { it.length }}")
                enqueueAll(flushed)
            }
        }
    }

    fun interruptCurrent() {
        interrupted.set(true)
        idleFlushJob?.cancel()
        drainQueue()
        activeConnection.getAndSet(null)?.let { conn ->
            scope.launch(Dispatchers.IO) {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        subtitleSync.onInterrupt()?.let { subtitle ->
            onSubtitleTextChanged(subtitle)
        }
        stopActiveMp3()
        synchronized(this) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                totalFramesWritten = 0L
                audioTrack?.play()
            } catch (_: Exception) {
            }
        }
        if (!writingAudio.get()) {
            reportPlaybackActive(false)
        }
    }

    private fun enqueueAll(sentences: List<String>) {
        if (currentConfig.interruptOnNewSentence) {
            interruptCurrent()
            interrupted.set(false)
        }
        val now = SystemClock.elapsedRealtime()
        sentences.forEachIndexed { index, text ->
            val isNew = if (index == 0 && pendingNewResponse) {
                pendingNewResponse = false
                true
            } else {
                false
            }
            queue.trySend(QueuedUtterance(text, isNew, now))
        }
    }

    private fun drainQueue() {
        while (queue.tryReceive().isSuccess) {
            // discard pending text
        }
        while (true) {
            val next = readyChannel.tryReceive().getOrNull() ?: break
            if (next is PreparedUtterance.PcmStream) next.chunks.cancel()
        }
    }

    private fun refreshConfigAndCheckHealth(allowWarmup: Boolean): Boolean {
        val loaded = store.load()
        currentConfig = loaded
        if (loaded.apiKey.isBlank()) {
            triggerFallback("API key not configured")
            return false
        }
        if (loaded.baseUrl.isBlank() && loaded.gistRawUrl.isNotBlank()) {
            try {
                val url = IrodoriTtsClient.fetchBaseUrlFromGist(loaded.gistRawUrl)
                store.updateBaseUrl(url)
                currentConfig = currentConfig.copy(baseUrl = url)
            } catch (e: Exception) {
                Log.w(TAG, "Gist URL fetch failed: ${e.message}")
            }
        }
        val health = IrodoriTtsClient.checkHealth(currentConfig)
        if (health is IrodoriHealthResult.Unauthorized) {
            triggerFallback("API key invalid (401)")
            return false
        }
        if (health is IrodoriHealthResult.Error && currentConfig.gistRawUrl.isNotBlank()) {
            try {
                val refreshedUrl = IrodoriTtsClient.fetchBaseUrlFromGist(currentConfig.gistRawUrl)
                if (refreshedUrl != currentConfig.baseUrl) {
                    store.updateBaseUrl(refreshedUrl)
                    currentConfig = currentConfig.copy(baseUrl = refreshedUrl)
                }
                val retry = IrodoriTtsClient.checkHealth(currentConfig)
                if (retry is IrodoriHealthResult.Unauthorized) {
                    triggerFallback("API key invalid (401)")
                    return false
                }
                if (retry !is IrodoriHealthResult.Ok) {
                    Log.w(TAG, "Health check failed after Gist refresh: $retry")
                    return false
                }
            } catch (e: Exception) {
                Log.w(TAG, "Health check + Gist refresh failed: ${e.message}")
                return false
            }
        }
        if (allowWarmup && health is IrodoriHealthResult.Ok) {
            Log.i(TAG, "Irodori TTS health OK")
        }
        return true
    }

    private suspend fun fetchWithRetry(item: QueuedUtterance) {
        val text = item.text
        val backoffs = longArrayOf(0L, 500L, 1_500L)
        var triedGistRefresh = false
        for (attempt in backoffs.indices) {
            if (closed.get() || interrupted.get() || fellBack.get()) return
            if (backoffs[attempt] > 0L) delay(backoffs[attempt])
            try {
                val cfg = currentConfig
                if (cfg.format == IrodoriTtsConfig.FORMAT_MP3) {
                    val mp3 = IrodoriTtsClient.fetchMp3(cfg, text, activeConnection)
                    if (closed.get() || interrupted.get()) return
                    if (mp3.isNotEmpty()) {
                        readyChannel.send(PreparedUtterance.Mp3Bytes(text, item.isNewResponse, mp3))
                    }
                } else {
                    val chunks = Channel<ByteArray>(capacity = Channel.UNLIMITED)
                    var announced = false
                    var totalBytes = 0
                    try {
                        IrodoriTtsClient.streamPcm(
                            config = cfg,
                            text = text,
                            activeConnectionRef = activeConnection,
                            onFirstChunk = {
                                if (!announced) {
                                    announced = true
                                    val sent = readyChannel.trySend(
                                        PreparedUtterance.PcmStream(text, item.isNewResponse, chunks),
                                    )
                                    if (!sent.isSuccess) {
                                        Log.w(TAG, "Failed to enqueue PCM stream (closed=${sent.isClosed})")
                                    }
                                }
                            },
                            onPcmBytes = { data, length ->
                                if (closed.get() || interrupted.get()) return@streamPcm
                                totalBytes += length
                                chunks.trySend(data.copyOf(length))
                            },
                            shouldCancel = { closed.get() || interrupted.get() },
                        )
                        Log.i(TAG, "Fetched PCM utterance (${text.length} chars, $totalBytes bytes)")
                    } finally {
                        chunks.close()
                    }
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IrodoriHttpException) {
                when (e.code) {
                    401 -> {
                        triggerFallback("API key invalid (401)")
                        return
                    }
                    400 -> {
                        Log.w(TAG, "Skipping invalid TTS utterance: ${e.message}")
                        return
                    }
                    503 -> {
                        Log.w(TAG, "TTS busy (503), attempt ${attempt + 1}")
                    }
                    502, 504 -> {
                        if (!triedGistRefresh && currentConfig.gistRawUrl.isNotBlank()) {
                            triedGistRefresh = true
                            try {
                                val url = IrodoriTtsClient.fetchBaseUrlFromGist(currentConfig.gistRawUrl)
                                store.updateBaseUrl(url)
                                currentConfig = currentConfig.copy(baseUrl = url)
                            } catch (_: Exception) {
                            }
                        }
                        Log.w(TAG, "Tunnel error (${e.code}), attempt ${attempt + 1}")
                    }
                    else -> {
                        Log.w(TAG, "TTS HTTP error: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                if (closed.get() || interrupted.get()) return
                if (!triedGistRefresh && currentConfig.gistRawUrl.isNotBlank()) {
                    triedGistRefresh = true
                    try {
                        val url = IrodoriTtsClient.fetchBaseUrlFromGist(currentConfig.gistRawUrl)
                        store.updateBaseUrl(url)
                        currentConfig = currentConfig.copy(baseUrl = url)
                    } catch (_: Exception) {
                    }
                }
                Log.w(TAG, "TTS connection error (attempt ${attempt + 1}): ${e.message}")
            }
        }
        triggerFallback("TTS unreachable after retries")
    }

    private suspend fun playPrepared(prepared: PreparedUtterance) {
        val cfg = currentConfig
        writingAudio.set(true)
        reportPlaybackActive(true)
        try {
            when (prepared) {
                is PreparedUtterance.Mp3Bytes -> {
                    if (cfg.halfDuplexMute) onMicMuteNeeded(15_000L)
                    val done = CompletableDeferred<Unit>()
                    val mp = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        setDataSource(ByteArrayMediaDataSource(prepared.bytes))
                        setOnCompletionListener { done.complete(Unit) }
                        setOnErrorListener { _, what, extra ->
                            Log.w(TAG, "MP3 MediaPlayer error what=$what extra=$extra")
                            done.complete(Unit)
                            true
                        }
                        prepare()
                    }
                    val durationMs = mp.duration.toLong().coerceAtLeast(300L)
                    var started = false
                    try {
                        if (closed.get() || interrupted.get() || fellBack.get()) return
                        subtitleSync.beginMp3Segment(
                            text = prepared.text,
                            isNewResponse = prepared.isNewResponse,
                            nowMs = SystemClock.elapsedRealtime(),
                        )
                        synchronized(this) {
                            activeMp3Player = mp
                            activeMp3Done = done
                        }
                        mp.start()
                        started = true
                        while (!done.isCompleted && !closed.get() && !interrupted.get() && !fellBack.get()) {
                            val posMs = try {
                                mp.currentPosition.toLong().coerceAtLeast(0L)
                            } catch (_: Exception) {
                                0L
                            }
                            subtitleSync.tickMp3(prepared.text, posMs, durationMs)?.let { subtitle ->
                                onSubtitleTextChanged(subtitle)
                            }
                            delay(SUBTITLE_TICK_MS)
                        }
                    } finally {
                        synchronized(this) {
                            if (activeMp3Player === mp) activeMp3Player = null
                            if (activeMp3Done === done) activeMp3Done = null
                        }
                        done.complete(Unit)
                        try {
                            if (started) mp.stop()
                        } catch (_: Exception) {
                        }
                        try {
                            mp.release()
                        } catch (_: Exception) {
                        }
                        if (started && !interrupted.get() && !closed.get()) {
                            subtitleSync.finishMp3Segment(prepared.text, durationMs)?.let { subtitle ->
                                onSubtitleTextChanged(subtitle)
                            }
                        }
                        if (started && cfg.halfDuplexMute) onMicMuteNeeded(ECHO_TAIL_GUARD_MS)
                    }
                }
                is PreparedUtterance.PcmStream -> {
                    val track = obtainAudioTrack()
                    var wroteAny = false
                    var skippedLeadingSilence = false
                    var segment: SubtitleSyncController.Segment? = null
                    val prebuffer = ByteArrayOutputStream()
                    var prebufferFlushed = false
                    try {
                        for (chunk in prepared.chunks) {
                            if (closed.get() || interrupted.get()) break
                            reportPlaybackActive(true)
                            if (cfg.halfDuplexMute) onMicMuteNeeded(1_200L)
                            val toWrite = if (!skippedLeadingSilence) {
                                val firstVoiceIdx = findFirstAudibleOffset(chunk, SILENCE_THRESHOLD)
                                if (firstVoiceIdx < 0) continue
                                skippedLeadingSilence = true
                                val start = (firstVoiceIdx - LEADING_PAD_BYTES).coerceAtLeast(0) and -2
                                chunk.copyOfRange(start, chunk.size)
                            } else {
                                chunk
                            }
                            if (toWrite.isEmpty()) continue
                            if (!prebufferFlushed) {
                                prebuffer.write(toWrite)
                                if (prebuffer.size() >= PREBUFFER_BYTES) {
                                    val bytes = prebuffer.toByteArray()
                                    if (segment == null) {
                                        segment = subtitleSync.beginPcmSegment(
                                            text = prepared.text,
                                            isNewResponse = prepared.isNewResponse,
                                            startFrame = totalFramesWritten,
                                        )
                                    }
                                    if (writePcmAndTrackFrames(track, bytes) > 0) {
                                        wroteAny = true
                                    }
                                    prebuffer.reset()
                                    prebufferFlushed = true
                                }
                            } else {
                                if (segment == null) {
                                    segment = subtitleSync.beginPcmSegment(
                                        text = prepared.text,
                                        isNewResponse = prepared.isNewResponse,
                                        startFrame = totalFramesWritten,
                                    )
                                }
                                if (writePcmAndTrackFrames(track, toWrite) > 0) {
                                    wroteAny = true
                                }
                            }
                        }
                        if (!closed.get() && !interrupted.get() && !prebufferFlushed && prebuffer.size() > 0) {
                            val bytes = prebuffer.toByteArray()
                            if (segment == null) {
                                segment = subtitleSync.beginPcmSegment(
                                    text = prepared.text,
                                    isNewResponse = prepared.isNewResponse,
                                    startFrame = totalFramesWritten,
                                )
                            }
                            if (writePcmAndTrackFrames(track, bytes) > 0) {
                                wroteAny = true
                            }
                        }
                    } finally {
                        prepared.chunks.cancel()
                        segment?.let { seg ->
                            subtitleSync.finishPcmSegment(
                                segment = seg,
                                endFrame = totalFramesWritten,
                                nowMs = SystemClock.elapsedRealtime(),
                            )
                        }
                        if (wroteAny && cfg.halfDuplexMute) onMicMuteNeeded(ECHO_TAIL_GUARD_MS)
                    }
                }
            }
        } finally {
            writingAudio.set(false)
            if (!subtitleSync.hasPendingSegments()) {
                reportPlaybackActive(false)
            }
        }
    }

    private fun writePcmAndTrackFrames(track: AudioTrack, bytes: ByteArray): Int {
        val written = track.write(bytes, 0, bytes.size)
        if (written > 0) {
            totalFramesWritten += written / 2L
        }
        return written
    }

    private fun reportPlaybackActive(active: Boolean) {
        if (playbackActiveReported.compareAndSet(!active, active)) {
            onPlaybackActive(active)
        }
    }

    private fun findFirstAudibleOffset(pcmLe16: ByteArray, threshold: Int): Int {
        var i = 0
        while (i + 1 < pcmLe16.size) {
            val sample = (pcmLe16[i].toInt() and 0xFF) or (pcmLe16[i + 1].toInt() shl 8)
            val signed = if (sample >= 32768) sample - 65536 else sample
            if (kotlin.math.abs(signed) >= threshold) return i
            i += 2
        }
        return -1
    }

    private fun triggerFallback(reason: String) {
        if (fellBack.compareAndSet(false, true)) {
            Log.w(TAG, "Falling back to official voice: $reason")
            drainQueue()
            withContextFallback(reason)
        }
    }

    private fun withContextFallback(reason: String) {
        onFallbackToOfficial(reason)
    }

    @Synchronized
    private fun currentPlaybackHeadFrames(): Long {
        val current = audioTrack ?: return 0L
        if (current.state != AudioTrack.STATE_INITIALIZED) return 0L
        return try {
            current.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        } catch (_: Exception) {
            0L
        }
    }

    @Synchronized
    private fun obtainAudioTrack(): AudioTrack {
        val current = audioTrack
        if (current != null && current.state == AudioTrack.STATE_INITIALIZED) {
            if (current.playState != AudioTrack.PLAYSTATE_PLAYING) current.play()
            return current
        }
        totalFramesWritten = 0L
        return IrodoriTtsClient.createPcm24kAudioTrack().also {
            it.play()
            audioTrack = it
        }
    }

    private fun stopActiveMp3() {
        val player: MediaPlayer?
        val done: CompletableDeferred<Unit>?
        synchronized(this) {
            player = activeMp3Player
            activeMp3Player = null
            done = activeMp3Done
            activeMp3Done = null
        }
        done?.complete(Unit)
        if (player != null) {
            try {
                player.stop()
            } catch (_: Exception) {
            }
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Signals that no more utterances will be queued and suspends until all queued
     * synthesis, audio playback, and PCM subtitle tail playback have completed.
     */
    suspend fun finishAndAwaitPlayback() {
        idleFlushJob?.cancel()
        queue.close()
        fetchJob?.join()
        playJob?.join()
        while (!closed.get() && !fellBack.get() && subtitleSync.hasPendingSegments()) {
            delay(50L)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        idleFlushJob?.cancel()
        warmupJob?.cancel()
        fetchJob?.cancel()
        playJob?.cancel()
        subtitleJob?.cancel()
        drainQueue()
        queue.close()
        readyChannel.close()
        stopActiveMp3()
        activeConnection.getAndSet(null)?.let { conn ->
            scope.launch(Dispatchers.IO) {
                try {
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        synchronized(this) {
            try {
                audioTrack?.stop()
            } catch (_: Exception) {
            }
            try {
                audioTrack?.release()
            } catch (_: Exception) {
            }
            audioTrack = null
            totalFramesWritten = 0L
        }
        subtitleSync.reset()
        chunker.reset()
    }

    companion object {
        private const val TAG = "IrodoriCallSpeaker"
        private const val IDLE_FLUSH_MS = 4_000L
        private const val MAX_QUEUE_AGE_MS = 30_000L
        private const val PREBUFFER_BYTES = 9_600
        private const val SILENCE_THRESHOLD = 180
        private const val LEADING_PAD_BYTES = 1_920
        private const val ECHO_TAIL_GUARD_MS = 600L
        private const val SUBTITLE_TICK_MS = 33L
    }
}
