package com.jmgo.minimalweatherwidget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.RequiresApi

class Weather7DaysWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return Weather7DaysRemoteViewsFactory(this.applicationContext, intent)
    }

    companion object {
        fun loadDaysFromPrefs(context: Context): List<WeatherWidgetProvider.DayForecast> {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val list = mutableListOf<WeatherWidgetProvider.DayForecast>()
            val nowDate = java.time.LocalDate.now()
            val cachedDateStr = prefs.getString("cached_date", null)
            val baseDate = try {
                if (!cachedDateStr.isNullOrEmpty()) java.time.LocalDate.parse(cachedDateStr) else nowDate
            } catch (_: Exception) {
                nowDate
            }
            val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")

            for (i in 0 until 7) {
                val targetDate = baseDate.plusDays(i.toLong())
                val expectedDayName = diasSemana[targetDate.dayOfWeek.value % 7]
                val savedTemp = prefs.getString("c_temp_$i", "") ?: ""
                val parts = savedTemp.split("/")
                val maxT = parts.getOrNull(0)?.trim() ?: ""
                val minT = parts.getOrNull(1)?.trim() ?: ""
                val rawWind = prefs.getString("c_wind_$i", "") ?: ""
                val savedWindSpeed = prefs.getInt("c_wind_speed_$i", 0)
                val savedMoonPhoto = prefs.getBoolean("c_moon_$i", false)
                val savedRain = (prefs.getString("c_rain_$i", "") ?: "").replace("💧", "☂\uFE0E").replace("☂️", "☂\uFE0E")
                val savedUv = prefs.getInt("c_uv_$i", 0)
                val savedAppMax = prefs.getString("c_app_max_$i", "") ?: ""
                val savedAppMin = prefs.getString("c_app_min_$i", "") ?: ""
                val savedOutdoor = prefs.getString("c_outdoor_$i", null)
                    ?: WeatherWidgetProvider.calculateDayOutdoorBadge(prefs, maxT, minT, savedWindSpeed, savedRain, savedUv)

                list.add(
                    WeatherWidgetProvider.DayForecast(
                        dayName = expectedDayName,
                        icon = prefs.getString("c_icon_$i", "⛅") ?: "⛅",
                        windText = WeatherWidgetProvider.sanitizeWidgetWind(rawWind),
                        windSpeedVal = savedWindSpeed,
                        maxTemp = if (maxT.isNotEmpty()) maxT else "--",
                        minTemp = if (minT.isNotEmpty()) minT else "--",
                        rainStr = savedRain,
                        hasGoodMoonPhoto = savedMoonPhoto,
                        uvMax = savedUv,
                        uvStart = prefs.getString("c_uv_start_$i", "") ?: "",
                        uvEnd = prefs.getString("c_uv_end_$i", "") ?: "",
                        outdoorBadge = savedOutdoor,
                        apparentMaxTemp = savedAppMax,
                        apparentMinTemp = savedAppMin
                    )
                )
            }
            return list
        }

        fun buildRowRemoteViews(
            context: Context,
            daysDataList: List<WeatherWidgetProvider.DayForecast>,
            position: Int
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_row_4cols)
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)

            val showMoon = prefs.getBoolean("show_widget_moon", true)
            val showWind = prefs.getBoolean("show_widget_wind", true)
            val showRain = prefs.getBoolean("show_widget_rain", true)
            val showUv = prefs.getBoolean("show_widget_uv", true)
            val showSunlight = prefs.getBoolean("show_widget_sunlight", true)

            val cardIds = listOf(R.id.card0, R.id.card1, R.id.card2, R.id.card3)
            val iconIds = listOf(R.id.icon0, R.id.icon1, R.id.icon2, R.id.icon3)
            val dayIds = listOf(R.id.day0, R.id.day1, R.id.day2, R.id.day3)
            val camIds = listOf(R.id.cam0, R.id.cam1, R.id.cam2, R.id.cam3)
            val windIds = listOf(R.id.wind0, R.id.wind1, R.id.wind2, R.id.wind3)
            val tempIds = listOf(R.id.temp0, R.id.temp1, R.id.temp2, R.id.temp3)
            val rainIds = listOf(R.id.rain0, R.id.rain1, R.id.rain2, R.id.rain3)
            val uvStartIds = listOf(R.id.uvStart0, R.id.uvStart1, R.id.uvStart2, R.id.uvStart3)
            val uvIconIds = listOf(R.id.uvIcon0, R.id.uvIcon1, R.id.uvIcon2, R.id.uvIcon3)
            val outdoorIds = listOf(R.id.outdoor0, R.id.outdoor1, R.id.outdoor2, R.id.outdoor3)

            val startDayIdx = position * 4

            for (col in 0 until 4) {
                val dayIdx = startDayIdx + col

                if (dayIdx < daysDataList.size) {
                    val d = daysDataList[dayIdx]
                    views.setViewVisibility(cardIds[col], View.VISIBLE)

                    views.setTextViewText(iconIds[col], d.icon)
                    views.setTextViewText(dayIds[col], d.dayName)

                    // Color día / fin de semana
                    val isWeekend = (d.dayName == "S" || d.dayName == "D")
                    if (isWeekend) {
                        views.setInt(cardIds[col], "setBackgroundResource", R.drawable.bg_weekend_light)
                        views.setTextColor(dayIds[col], Color.parseColor("#DD6B20"))
                    } else {
                        views.setInt(cardIds[col], "setBackgroundResource", 0)
                        views.setTextColor(dayIds[col], Color.parseColor("#D69E2E"))
                    }

                    // Cámara lunar
                    if (showMoon && d.hasGoodMoonPhoto) {
                        views.setViewVisibility(camIds[col], View.VISIBLE)
                        views.setTextViewText(camIds[col], "📷")
                    } else {
                        views.setViewVisibility(camIds[col], View.INVISIBLE)
                    }

                    // Viento
                    if (showWind) {
                        views.setViewVisibility(windIds[col], View.VISIBLE)
                        val windSpeed = d.windSpeedVal
                        val isWindHigh = windSpeed >= 30
                        val windColor = if (isWindHigh) Color.parseColor("#E53E3E") else Color.parseColor("#4A5568")
                        views.setTextViewText(windIds[col], WeatherWidgetProvider.sanitizeWidgetWind(d.windText))
                        views.setTextColor(windIds[col], windColor)
                    } else {
                        views.setViewVisibility(windIds[col], View.GONE)
                    }

                    // Temperaturas (temperatura real por defecto)
                    if (d.maxTemp.isNotEmpty()) {
                        val maxDisplay = d.maxTemp
                        val minDisplay = d.minTemp

                        val maxVal = maxDisplay.toIntOrNull() ?: 0
                        val minVal = minDisplay.toIntOrNull() ?: 99

                        val tempColor = when {
                            maxVal >= 30 -> Color.parseColor("#E53E3E")
                            minVal <= 10 -> Color.parseColor("#3182CE")
                            else -> Color.parseColor("#1A202C")
                        }

                        views.setTextViewText(tempIds[col], "$maxDisplay / $minDisplay")
                        views.setTextColor(tempIds[col], tempColor)
                    }

                    // Lluvia y UV
                    val uvFormatted = if (showUv) WeatherWidgetProvider.formatUvRangeForWidget(d.uvStart, d.uvEnd) else ""
                    val rainNumber = if (showRain) WeatherWidgetProvider.stripRainIcon(d.rainStr) else ""
                    val uvIconColor = Color.parseColor("#DD6B20")

                    if (rainNumber.isNotEmpty()) {
                        views.setViewVisibility(rainIds[col], View.VISIBLE)
                        views.setTextViewText(rainIds[col], rainNumber)
                        views.setTextViewCompoundDrawables(rainIds[col], R.drawable.ic_umbrella_blue, 0, 0, 0)
                    } else {
                        views.setViewVisibility(rainIds[col], View.GONE)
                        views.setTextViewText(rainIds[col], "")
                        views.setTextViewCompoundDrawables(rainIds[col], 0, 0, 0, 0)
                    }
                    views.setTextViewText(uvStartIds[col], uvFormatted)
                    views.setTextViewText(uvIconIds[col], if (uvFormatted.isNotEmpty()) "UV" else "")
                    views.setTextColor(uvIconIds[col], uvIconColor)

                    // Deporte verde
                    if (showSunlight) {
                        views.setViewVisibility(outdoorIds[col], View.VISIBLE)
                        views.setTextViewText(outdoorIds[col], d.outdoorBadge)

                        val count = d.outdoorBadge.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 0
                        val sportsColor = if (count > 0) Color.parseColor("#2E7D32") else Color.parseColor("#718096")
                        views.setTextColor(outdoorIds[col], sportsColor)
                    } else {
                        views.setViewVisibility(outdoorIds[col], View.GONE)
                    }

                    // Fill-in Intent para abrir la app al tocar
                    val fillInIntent = Intent()
                    views.setOnClickFillInIntent(cardIds[col], fillInIntent)

                } else {
                    // Columna vacía de relleno para la 2.ª fila -> INVISIBLE
                    views.setViewVisibility(cardIds[col], View.INVISIBLE)
                }
            }

            return views
        }

        @RequiresApi(Build.VERSION_CODES.S)
        fun buildRemoteCollectionItems(context: Context): RemoteViews.RemoteCollectionItems {
            val days = loadDaysFromPrefs(context)
            val builder = RemoteViews.RemoteCollectionItems.Builder()
                .setHasStableIds(true)
                .setViewTypeCount(1)

            if (days.isNotEmpty()) {
                for (position in 0 until 2) {
                    builder.addItem(position.toLong(), buildRowRemoteViews(context, days, position))
                }
            }
            return builder.build()
        }
    }
}

class Weather7DaysRemoteViewsFactory(
    private val context: Context,
    private val intent: Intent
) : RemoteViewsService.RemoteViewsFactory {

    private var daysDataList: List<WeatherWidgetProvider.DayForecast> = emptyList()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        daysDataList = Weather7DaysWidgetService.loadDaysFromPrefs(context)

        if (prefs.getLong("last_fetch_time", 0L) == 0L) {
            WeatherWidgetProvider.requestRefresh(context)
        }
    }

    override fun onDestroy() {
        daysDataList = emptyList()
    }

    override fun getCount(): Int {
        // 2 filas: Fila 0 = Días 1..4, Fila 1 = Días 5..7
        return if (daysDataList.isEmpty()) 0 else 2
    }

    override fun getViewAt(position: Int): RemoteViews {
        return Weather7DaysWidgetService.buildRowRemoteViews(context, daysDataList, position)
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 1
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = true
}
