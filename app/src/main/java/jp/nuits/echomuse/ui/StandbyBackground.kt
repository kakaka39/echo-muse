package jp.nuits.echomuse.ui

import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.WeatherKind

enum class StandbyScene(val drawableRes: Int) {
    MORNING_CLEAR(R.drawable.bg_lake_morning),
    DAY_CLEAR(R.drawable.bg_lake_day),
    EVENING_CLEAR(R.drawable.lake),
    NIGHT_CLEAR(R.drawable.bg_lake_night),
    CLOUDY_DAY(R.drawable.bg_lake_cloudy_day),
    CLOUDY_NIGHT(R.drawable.bg_lake_cloudy_night),
    RAIN(R.drawable.bg_lake_rain),
    SNOW(R.drawable.bg_lake_snow),
}

object StandbyBackgroundResolver {
    fun resolve(hour: Int, weatherKind: WeatherKind?): StandbyScene {
        val normalizedHour = ((hour % 24) + 24) % 24
        val isNight = normalizedHour < 5 || normalizedHour >= 19
        return when (weatherKind) {
            WeatherKind.RAIN, WeatherKind.THUNDER -> StandbyScene.RAIN
            WeatherKind.SNOW -> StandbyScene.SNOW
            WeatherKind.CLOUDY -> if (isNight) StandbyScene.CLOUDY_NIGHT else StandbyScene.CLOUDY_DAY
            WeatherKind.CLEAR, WeatherKind.PARTLY_CLOUDY, null -> when (normalizedHour) {
                in 5..10 -> StandbyScene.MORNING_CLEAR
                in 11..15 -> StandbyScene.DAY_CLEAR
                in 16..18 -> StandbyScene.EVENING_CLEAR
                else -> StandbyScene.NIGHT_CLEAR
            }
        }
    }
}
