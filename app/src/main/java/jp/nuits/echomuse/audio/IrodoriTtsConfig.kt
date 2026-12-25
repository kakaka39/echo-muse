package jp.nuits.echomuse.audio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class IrodoriTtsConfig(
    val baseUrl: String = "",
    val gistRawUrl: String = "",
    val apiKey: String = "",
    val voice: String = "mio",
    val format: String = "pcm",
    val interruptOnNewSentence: Boolean = false,
    val halfDuplexMute: Boolean = true,
) {
    val isConfigured: Boolean
        get() = (baseUrl.startsWith("https://") || gistRawUrl.startsWith("https://")) && apiKey.isNotBlank()

    fun maskedApiKey(): String {
        val key = apiKey.trim()
        if (key.isEmpty()) return ""
        return if (key.length <= 4) "****" else "****${key.takeLast(4)}"
    }

    companion object {
        const val FORMAT_PCM = "pcm"
        const val FORMAT_MP3 = "mp3"
        const val FORMAT_AAC = "aac"

        fun normalizeHttpsUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            require(trimmed.startsWith("https://", ignoreCase = true)) {
                "URL must start with https://"
            }
            return trimmed
        }

        fun normalizeFormat(raw: String?): String = when (raw?.trim()?.lowercase()) {
            FORMAT_MP3 -> FORMAT_MP3
            FORMAT_AAC -> FORMAT_AAC
            else -> FORMAT_PCM
        }
    }
}

class IrodoriTtsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): IrodoriTtsConfig {
        val baseUrl = prefs.getString(KEY_BASE_URL, "").orEmpty()
        val gistRawUrl = prefs.getString(KEY_GIST_RAW_URL, "").orEmpty()
        val voice = prefs.getString(KEY_VOICE, "mio").orEmpty().ifBlank { "mio" }
        val format = IrodoriTtsConfig.normalizeFormat(prefs.getString(KEY_FORMAT, IrodoriTtsConfig.FORMAT_PCM))
        val interrupt = prefs.getBoolean(KEY_INTERRUPT, false)
        val halfDuplex = prefs.getBoolean(KEY_HALF_DUPLEX, true)
        val apiKey = decryptApiKey()
        return IrodoriTtsConfig(
            baseUrl = baseUrl,
            gistRawUrl = gistRawUrl,
            apiKey = apiKey,
            voice = voice,
            format = format,
            interruptOnNewSentence = interrupt,
            halfDuplexMute = halfDuplex,
        )
    }

    fun save(
        baseUrl: String? = null,
        gistRawUrl: String? = null,
        apiKey: String? = null,
        voice: String? = null,
        format: String? = null,
        interruptOnNewSentence: Boolean? = null,
        halfDuplexMute: Boolean? = null,
    ): IrodoriTtsConfig {
        val current = load()
        val nextBase = if (baseUrl != null) IrodoriTtsConfig.normalizeHttpsUrl(baseUrl) else current.baseUrl
        val nextGist = if (gistRawUrl != null) IrodoriTtsConfig.normalizeHttpsUrl(gistRawUrl) else current.gistRawUrl
        val nextVoice = voice?.trim()?.ifBlank { "mio" } ?: current.voice
        val nextFormat = if (format != null) IrodoriTtsConfig.normalizeFormat(format) else current.format
        val nextInterrupt = interruptOnNewSentence ?: current.interruptOnNewSentence
        val nextHalfDuplex = halfDuplexMute ?: current.halfDuplexMute

        val editor = prefs.edit()
            .putString(KEY_BASE_URL, nextBase)
            .putString(KEY_GIST_RAW_URL, nextGist)
            .putString(KEY_VOICE, nextVoice)
            .putString(KEY_FORMAT, nextFormat)
            .putBoolean(KEY_INTERRUPT, nextInterrupt)
            .putBoolean(KEY_HALF_DUPLEX, nextHalfDuplex)

        if (apiKey != null) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                editor.remove(KEY_API_KEY_CT).remove(KEY_API_KEY_IV)
            } else {
                val (ct, iv) = encrypt(trimmed)
                editor.putString(KEY_API_KEY_CT, ct).putString(KEY_API_KEY_IV, iv)
            }
        }
        editor.apply()
        return load()
    }

    fun updateBaseUrl(rawUrl: String): String {
        val normalized = IrodoriTtsConfig.normalizeHttpsUrl(rawUrl)
        if (normalized.isNotEmpty()) {
            prefs.edit().putString(KEY_BASE_URL, normalized).apply()
        }
        return normalized
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): Pair<String, String> {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plain.encodeToByteArray())
        return Base64.encodeToString(ct, Base64.NO_WRAP) to Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    }

    private fun decryptApiKey(): String {
        val ctB64 = prefs.getString(KEY_API_KEY_CT, null) ?: return ""
        val ivB64 = prefs.getString(KEY_API_KEY_IV, null) ?: return ""
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = ks.getKey(KEY_ALIAS, null) as? SecretKey ?: return ""
            val ct = Base64.decode(ctB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ct).decodeToString()
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private const val PREFS_NAME = "echomuse_irodori_tts"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_GIST_RAW_URL = "gist_raw_url"
        private const val KEY_VOICE = "voice"
        private const val KEY_FORMAT = "format"
        private const val KEY_INTERRUPT = "interrupt_mode"
        private const val KEY_HALF_DUPLEX = "half_duplex"
        private const val KEY_API_KEY_CT = "api_key_ct"
        private const val KEY_API_KEY_IV = "api_key_iv"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "echomuse_irodori_tts_key"
        private const val AES_GCM = "AES/GCM/NoPadding"
    }
}
