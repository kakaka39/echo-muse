package jp.nuits.echomuse.ui

import jp.nuits.echomuse.service.WeatherKind
import org.junit.Assert.assertEquals
import org.junit.Test

class StandbyBackgroundTest {

    @Test
    fun `resolves clear, partly cloudy, and null weather by time of day`() {
        for (kind in listOf(WeatherKind.CLEAR, WeatherKind.PARTLY_CLOUDY, null)) {
            for (h in 5..10) {
                assertEquals("hour=$h kind=$kind", StandbyScene.MORNING_CLEAR, StandbyBackgroundResolver.resolve(h, kind))
            }
            for (h in 11..15) {
                assertEquals("hour=$h kind=$kind", StandbyScene.DAY_CLEAR, StandbyBackgroundResolver.resolve(h, kind))
            }
            for (h in 16..18) {
                assertEquals("hour=$h kind=$kind", StandbyScene.EVENING_CLEAR, StandbyBackgroundResolver.resolve(h, kind))
            }
            for (h in listOf(19, 20, 21, 22, 23, 0, 1, 2, 3, 4)) {
                assertEquals("hour=$h kind=$kind", StandbyScene.NIGHT_CLEAR, StandbyBackgroundResolver.resolve(h, kind))
            }
        }
    }

    @Test
    fun `resolves cloudy by day and night`() {
        for (h in 5..18) {
            assertEquals("hour=$h", StandbyScene.CLOUDY_DAY, StandbyBackgroundResolver.resolve(h, WeatherKind.CLOUDY))
        }
        for (h in listOf(19, 20, 21, 22, 23, 0, 1, 2, 3, 4)) {
            assertEquals("hour=$h", StandbyScene.CLOUDY_NIGHT, StandbyBackgroundResolver.resolve(h, WeatherKind.CLOUDY))
        }
    }

    @Test
    fun `resolves rain, thunder, and snow regardless of hour`() {
        for (h in 0..23) {
            assertEquals(StandbyScene.RAIN, StandbyBackgroundResolver.resolve(h, WeatherKind.RAIN))
            assertEquals(StandbyScene.RAIN, StandbyBackgroundResolver.resolve(h, WeatherKind.THUNDER))
            assertEquals(StandbyScene.SNOW, StandbyBackgroundResolver.resolve(h, WeatherKind.SNOW))
        }
    }

    @Test
    fun `normalizes out-of-range hours`() {
        assertEquals(StandbyScene.DAY_CLEAR, StandbyBackgroundResolver.resolve(36, WeatherKind.CLEAR))
        assertEquals(StandbyScene.NIGHT_CLEAR, StandbyBackgroundResolver.resolve(-1, WeatherKind.CLEAR))
    }
}
