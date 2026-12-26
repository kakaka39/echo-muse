package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class WeatherServiceTest {

    @Test
    fun `wmoToKind maps standard codes`() {
        assertEquals(WeatherKind.CLEAR, WeatherClient.wmoToKind(0))
        assertEquals(WeatherKind.PARTLY_CLOUDY, WeatherClient.wmoToKind(1))
        assertEquals(WeatherKind.PARTLY_CLOUDY, WeatherClient.wmoToKind(2))
        assertEquals(WeatherKind.CLOUDY, WeatherClient.wmoToKind(3))
        assertEquals(WeatherKind.CLOUDY, WeatherClient.wmoToKind(45))
        assertEquals(WeatherKind.RAIN, WeatherClient.wmoToKind(61))
        assertEquals(WeatherKind.RAIN, WeatherClient.wmoToKind(80))
        assertEquals(WeatherKind.SNOW, WeatherClient.wmoToKind(73))
        assertEquals(WeatherKind.THUNDER, WeatherClient.wmoToKind(95))
    }

    @Test
    fun `parseForecastJson selects next 5 three-hour slots across midnight`() {
        val json = """
            {
              "current": { "temperature_2m": 11.6, "weather_code": 2, "is_day": 0 },
              "daily": {
                "temperature_2m_max": [14.2],
                "temperature_2m_min": [4.8],
                "precipitation_probability_max": [30]
              },
              "hourly": {
                "time": [
                  "2026-12-25T20:00",
                  "2026-12-25T21:00",
                  "2026-12-25T22:00",
                  "2026-12-25T23:00",
                  "2026-12-26T00:00",
                  "2026-12-26T01:00",
                  "2026-12-26T02:00",
                  "2026-12-26T03:00",
                  "2026-12-26T04:00",
                  "2026-12-26T05:00",
                  "2026-12-26T06:00",
                  "2026-12-26T07:00",
                  "2026-12-26T08:00",
                  "2026-12-26T09:00",
                  "2026-12-26T10:00",
                  "2026-12-26T11:00",
                  "2026-12-26T12:00"
                ],
                "temperature_2m": [11, 10.4, 9.8, 9.1, 8.2, 7.8, 7.1, 6.6, 6.2, 6.0, 6.4, 7.5, 9.1, 11.2, 12.1, 13.0, 13.8],
                "precipitation_probability": [10, 15, 20, 25, 30, 35, 40, 50, null, 20, 10, 5, 0, 0, 0, 5, 15],
                "weather_code": [2, 3, 3, 3, 61, 61, 3, 3, 3, 2, 1, 0, 0, 0, 0, 1, 2],
                "is_day": [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1]
              }
            }
        """.trimIndent()

        val now = LocalDateTime.of(2026, 12, 25, 22, 31)
        val snap = WeatherClient.parseForecastJson(json, "東京", now, fetchedAtMs = 1234L)
        assertEquals("東京", snap.locationName)
        assertEquals(12, snap.currentTempC)
        assertEquals(14, snap.highTempC)
        assertEquals(5, snap.lowTempC)
        assertEquals(30, snap.precipProb)
        assertEquals(WeatherKind.PARTLY_CLOUDY, snap.kind)
        assertEquals(false, snap.isDay)
        assertEquals(5, snap.slots.size)
        assertEquals(listOf(0, 3, 6, 9, 12), snap.slots.map { it.hour })
        assertEquals(listOf(8, 7, 6, 11, 14), snap.slots.map { it.tempC })
        assertEquals(listOf(30, 50, 10, 0, 15), snap.slots.map { it.precipProb })
        assertEquals(listOf(false, false, false, true, true), snap.slots.map { it.isDay })
        assertEquals(
            listOf(
                WeatherKind.RAIN,
                WeatherKind.CLOUDY,
                WeatherKind.PARTLY_CLOUDY,
                WeatherKind.CLEAR,
                WeatherKind.PARTLY_CLOUDY,
            ),
            snap.slots.map { it.kind },
        )
    }

    @Test
    fun `parseForecastJson falls back to hour heuristic when is_day omitted`() {
        val json = """
            {
              "current": { "temperature_2m": 10.0, "weather_code": 0 },
              "daily": {
                "temperature_2m_max": [12.0],
                "temperature_2m_min": [4.0],
                "precipitation_probability_max": [0]
              },
              "hourly": {
                "time": ["2026-12-26T03:00", "2026-12-26T06:00", "2026-12-26T09:00", "2026-12-26T12:00"],
                "temperature_2m": [5, 6, 9, 12],
                "precipitation_probability": [0, 0, 0, 0],
                "weather_code": [0, 0, 0, 0]
              }
            }
        """.trimIndent()
        val snap = WeatherClient.parseForecastJson(json, "東京", LocalDateTime.of(2026, 12, 26, 0, 10))
        assertEquals(false, snap.isDay)
        assertEquals(listOf(false, true, true, true), snap.slots.map { it.isDay })
    }

    @Test
    fun `parseGeocodingJson parses results and handles empty`() {
        val json = """
            {
              "results": [
                { "name": "大阪市", "admin1": "大阪府", "latitude": 34.6937, "longitude": 135.5023 },
                { "name": "東京", "admin1": "東京", "latitude": 35.6762, "longitude": 139.6503 }
              ]
            }
        """.trimIndent()
        val list = WeatherClient.parseGeocodingJson(json)
        assertEquals(2, list.size)
        assertEquals("大阪市 (大阪府)", list[0].name)
        assertEquals("東京", list[1].name)

        assertTrue(WeatherClient.parseGeocodingJson("{}").isEmpty())
    }
}
