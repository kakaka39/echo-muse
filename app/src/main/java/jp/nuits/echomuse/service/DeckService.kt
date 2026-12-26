package jp.nuits.echomuse.service

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import jp.nuits.echomuse.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class DeckAction(
    val id: String,
    val labelRes: Int,
    val iconRes: Int,
    val accentColor: Int,
    val tintWhite: Boolean = true,
) {
    // Row 1: Web & Tab
    DANIME("danime", R.string.deck_danime, R.drawable.ic_deck_danime, 0xFFFB923C.toInt(), tintWhite = false),
    PRIME("prime", R.string.deck_prime, R.drawable.ic_deck_prime, 0xFF38BDF8.toInt(), tintWhite = false),
    NETFLIX("netflix", R.string.deck_netflix, R.drawable.ic_deck_netflix, 0xFFEF4444.toInt(), tintWhite = false),
    TWITTER("twitter", R.string.deck_twitter, R.drawable.ic_deck_twitter, 0xFFE5E7EB.toInt(), tintWhite = false),
    CLOSE_TAB("close_tab", R.string.deck_close_tab, R.drawable.ic_deck_close_tab, 0xFFFA686D.toInt()),
    // Row 2: View & Apps
    FULLSCREEN("fullscreen", R.string.deck_fullscreen, R.drawable.ic_deck_fullscreen, 0xFFA78BFA.toInt()),
    PIP("pip", R.string.deck_pip, R.drawable.ic_deck_pip, 0xFFFBBF24.toInt()),
    MONITORING("monitoring", R.string.deck_monitoring, R.drawable.ic_deck_monitoring, 0xFF60A5FA.toInt()),
    ANTIGRAVITY("antigravity", R.string.deck_antigravity, R.drawable.ic_deck_antigravity, 0xFFE5E7EB.toInt(), tintWhite = false),
    MUSE("muse", R.string.deck_muse, R.drawable.ic_deck_muse, 0xFF9AF4E3.toInt(), tintWhite = false),
    // Row 3: Capture & Media
    VIDEOSHOT("videoshot", R.string.deck_videoshot, R.drawable.ic_deck_videoshot, 0xFFF472B6.toInt()),
    REWIND("rewind", R.string.deck_rewind, R.drawable.ic_deck_rewind, 0xFF38BDF8.toInt()),
    PLAY_PAUSE("play_pause", R.string.deck_play_pause, R.drawable.ic_deck_play_pause, 0xFF34D399.toInt()),
    FORWARD("forward", R.string.deck_forward, R.drawable.ic_deck_forward, 0xFF38BDF8.toInt()),
    MUTE("mute", R.string.deck_mute, R.drawable.ic_deck_mute, 0xFFFA686D.toInt()),
}

data class DeckConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val apiKey: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    fun maskedApiKey(): String {
        val key = apiKey.trim()
        if (key.isEmpty()) return ""
        return if (key.length <= 4) "****" else "****${key.takeLast(4)}"
    }

    companion object {
        const val DEFAULT_BASE_URL = ""

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            require(
                trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true),
            ) {
                "URL must start with http:// or https://"
            }
            return trimmed
        }
    }
}

sealed class DeckResult {
    data object Ok : DeckResult()
    data object Unauthorized : DeckResult()
    data class Error(val message: String) : DeckResult()
}

class DeckStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): DeckConfig {
        val baseUrl = prefs.getString(KEY_BASE_URL, DeckConfig.DEFAULT_BASE_URL)
            .orEmpty()
            .ifBlank { DeckConfig.DEFAULT_BASE_URL }
        return DeckConfig(baseUrl = baseUrl, apiKey = decryptApiKey())
    }

    fun save(baseUrl: String? = null, apiKey: String? = null): DeckConfig {
        val current = load()
        val nextUrl = if (baseUrl != null) {
            DeckConfig.normalizeUrl(baseUrl).ifBlank { DeckConfig.DEFAULT_BASE_URL }
        } else {
            current.baseUrl
        }
        val editor = prefs.edit().putString(KEY_BASE_URL, nextUrl)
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
        private const val PREFS_NAME = "echomuse_deck"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_KEY_CT = "api_key_ct"
        private const val KEY_API_KEY_IV = "api_key_iv"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "echomuse_deck_token_key"
        private const val AES_GCM = "AES/GCM/NoPadding"
    }
}

object DeckClient {
    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val READ_TIMEOUT_MS = 4_000

    fun checkHealth(config: DeckConfig): DeckResult {
        val base = try {
            DeckConfig.normalizeUrl(config.baseUrl)
        } catch (e: Exception) {
            return DeckResult.Error(e.message ?: "Invalid URL")
        }
        if (base.isEmpty()) return DeckResult.Error("URL is empty")
        if (config.apiKey.isBlank()) return DeckResult.Error("Token is empty")
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$base/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
                setRequestProperty("Accept", "application/json")
            }
            when (conn.responseCode) {
                200 -> DeckResult.Ok
                401 -> DeckResult.Unauthorized
                else -> DeckResult.Error("HTTP ${conn.responseCode}")
            }
        } catch (e: Exception) {
            DeckResult.Error(e.message ?: "Connection failed")
        } finally {
            conn?.disconnect()
        }
    }

    fun trigger(config: DeckConfig, actionId: String): DeckResult {
        val base = try {
            DeckConfig.normalizeUrl(config.baseUrl)
        } catch (e: Exception) {
            return DeckResult.Error(e.message ?: "Invalid URL")
        }
        if (base.isEmpty()) return DeckResult.Error("URL is empty")
        if (config.apiKey.isBlank()) return DeckResult.Error("Token is empty")
        val payload = JSONObject().put("id", actionId).toString().encodeToByteArray()
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$base/trigger").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${config.apiKey}")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(payload.size)
            }
            conn.outputStream.use { it.write(payload) }
            when (val code = conn.responseCode) {
                200 -> DeckResult.Ok
                401 -> DeckResult.Unauthorized
                else -> {
                    val errText = try {
                        val raw = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        JSONObject(raw).optString("error", "HTTP $code")
                    } catch (_: Exception) {
                        "HTTP $code"
                    }
                    DeckResult.Error(errText)
                }
            }
        } catch (e: Exception) {
            DeckResult.Error(e.message ?: "Connection failed")
        } finally {
            conn?.disconnect()
        }
    }
}
