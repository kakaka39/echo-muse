package jp.nuits.echomuse.service

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

enum class WeatherKind {
    CLEAR,
    PARTLY_CLOUDY,
    CLOUDY,
    RAIN,
    SNOW,
    THUNDER,
}

data class WeatherLocation(
    val name: String,
    val latitude: Double,
    val longitude: Double,
) {
    companion object {
        val DEFAULT = WeatherLocation("東京", 35.6762, 139.6503)
    }
}

data class HourlySlot(
    val hour: Int,
    val tempC: Int,
    val precipProb: Int,
    val kind: WeatherKind,
    val isDay: Boolean = true,
)

data class WeatherSnapshot(
    val locationName: String,
    val currentTempC: Int,
    val highTempC: Int,
    val lowTempC: Int,
    val precipProb: Int,
    val kind: WeatherKind,
    val isDay: Boolean = true,
    val slots: List<HourlySlot>,
    val fetchedAtMs: Long,
)

class WeatherLocationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): WeatherLocation {
        val name = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: return WeatherLocation.DEFAULT
        val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull() ?: return WeatherLocation.DEFAULT
        val lon = prefs.getString(KEY_LON, null)?.toDoubleOrNull() ?: return WeatherLocation.DEFAULT
        return WeatherLocation(name = name, latitude = lat, longitude = lon)
    }

    fun save(location: WeatherLocation) {
        prefs.edit()
            .putString(KEY_NAME, location.name.trim())
            .putString(KEY_LAT, location.latitude.toString())
            .putString(KEY_LON, location.longitude.toString())
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "echomuse_weather"
        private const val KEY_NAME = "name"
        private const val KEY_LAT = "lat"
        private const val KEY_LON = "lon"
    }
}

object WeatherClient {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val SLOT_COUNT = 5
    private const val SLOT_STEP_HOURS = 3
    private val HOURLY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")

    fun wmoToKind(code: Int): WeatherKind = when (code) {
        0 -> WeatherKind.CLEAR
        1, 2 -> WeatherKind.PARTLY_CLOUDY
        3, 45, 48 -> WeatherKind.CLOUDY
        in 51..67, in 80..82 -> WeatherKind.RAIN
        in 71..77, 85, 86 -> WeatherKind.SNOW
        in 95..99 -> WeatherKind.THUNDER
        else -> WeatherKind.CLOUDY
    }

    fun parseForecastJson(
        json: String,
        locationName: String,
        nowLocal: LocalDateTime = LocalDateTime.now(),
        fetchedAtMs: Long = System.currentTimeMillis(),
    ): WeatherSnapshot {
        val root = JSONObject(json)
        val current = root.getJSONObject("current")
        val currentTemp = current.optDouble("temperature_2m", 0.0).roundToInt()
        val currentCode = current.optInt("weather_code", 3)
        val currentIsDay = current.optInt("is_day", if (nowLocal.hour in 6..17) 1 else 0) != 0

        val daily = root.getJSONObject("daily")
        val highTemp = daily.getJSONArray("temperature_2m_max").optDouble(0, currentTemp.toDouble()).roundToInt()
        val lowTemp = daily.getJSONArray("temperature_2m_min").optDouble(0, currentTemp.toDouble()).roundToInt()
        val dailyPrecipArr = daily.optJSONArray("precipitation_probability_max")
        val dailyPrecip = if (dailyPrecipArr != null && dailyPrecipArr.length() > 0 && !dailyPrecipArr.isNull(0)) {
            dailyPrecipArr.optInt(0, 0).coerceIn(0, 100)
        } else {
            0
        }

        val hourly = root.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        val temps = hourly.getJSONArray("temperature_2m")
        val precips = hourly.optJSONArray("precipitation_probability")
        val codes = hourly.getJSONArray("weather_code")
        val isDays = hourly.optJSONArray("is_day")

        val floorNow = nowLocal.withMinute(0).withSecond(0).withNano(0)
        val slots = mutableListOf<HourlySlot>()
        var nextTarget: LocalDateTime? = null
        for (i in 0 until times.length()) {
            val tsStr = times.optString(i, "")
            val ts = try {
                LocalDateTime.parse(tsStr, HOURLY_FMT)
            } catch (_: Exception) {
                continue
            }
            if (nextTarget == null) {
                if (ts.isAfter(floorNow) && ts.hour % SLOT_STEP_HOURS == 0) {
                    nextTarget = ts
                } else {
                    continue
                }
            } else if (ts != nextTarget) {
                continue
            }

            val tempC = temps.optDouble(i, 0.0).roundToInt()
            val precip = if (precips != null && i < precips.length() && !precips.isNull(i)) {
                precips.optInt(i, 0).coerceIn(0, 100)
            } else {
                0
            }
            val code = codes.optInt(i, 3)
            val slotIsDay = if (isDays != null && i < isDays.length() && !isDays.isNull(i)) {
                isDays.optInt(i, 1) != 0
            } else {
                ts.hour in 6..17
            }
            slots.add(
                HourlySlot(
                    hour = ts.hour,
                    tempC = tempC,
                    precipProb = precip,
                    kind = wmoToKind(code),
                    isDay = slotIsDay,
                ),
            )
            if (slots.size >= SLOT_COUNT) break
            nextTarget = ts.plusHours(SLOT_STEP_HOURS.toLong())
        }

        return WeatherSnapshot(
            locationName = locationName,
            currentTempC = currentTemp,
            highTempC = highTemp,
            lowTempC = lowTemp,
            precipProb = dailyPrecip,
            kind = wmoToKind(currentCode),
            isDay = currentIsDay,
            slots = slots,
            fetchedAtMs = fetchedAtMs,
        )
    }

    fun parseGeocodingJson(json: String): List<WeatherLocation> {
        val root = JSONObject(json)
        val results = root.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<WeatherLocation>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val name = item.optString("name", "").trim()
            if (name.isEmpty()) continue
            val admin1 = item.optString("admin1", "").trim()
            val displayName = if (admin1.isNotEmpty() && admin1 != name) "$name ($admin1)" else name
            val lat = item.optDouble("latitude", Double.NaN)
            val lon = item.optDouble("longitude", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            out.add(WeatherLocation(name = displayName, latitude = lat, longitude = lon))
        }
        return out
    }

    fun fetchForecast(location: WeatherLocation): WeatherSnapshot {
        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${location.latitude}&longitude=${location.longitude}" +
            "&current=temperature_2m,weather_code,is_day" +
            "&hourly=temperature_2m,precipitation_probability,weather_code,is_day" +
            "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=auto&forecast_days=2"
        val body = httpGet(url)
        val displayName = location.name.substringBefore(" (").ifBlank { location.name }
        return parseForecastJson(body, displayName)
    }

    fun searchLocations(query: String): List<WeatherLocation> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=ja&format=json"
        val body = httpGet(url)
        return parseGeocodingJson(body)
    }

    private fun httpGet(urlStr: String): String {
        var conn: HttpsURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpsURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }
}
