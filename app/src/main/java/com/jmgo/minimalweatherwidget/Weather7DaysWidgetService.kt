package com.jmgo.minimalweatherwidget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.RequiresApi

class Weather7DaysWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return Weather7DaysRemoteViewsFactory(this.applicationContext, intent)
    }

    companion object {
        private val GUST_REGEX = Regex("\\((\\d+)\\)")

        private data class StyledWindParts(
            val arrow: String,
            val arrowColor: Int,
            val body: CharSequence
        )

        private fun arrowSymbolToDrawableRes(arrow: String): Int = when (arrow) {
            "↑" -> R.drawable.ic_wind_arrow_up
            "↗" -> R.drawable.ic_wind_arrow_up_right
            "→" -> R.drawable.ic_wind_arrow_right
            "↘" -> R.drawable.ic_wind_arrow_down_right
            "↓" -> R.drawable.ic_wind_arrow_down
            "↙" -> R.drawable.ic_wind_arrow_down_left
            "←" -> R.drawable.ic_wind_arrow_left
            "↖" -> R.drawable.ic_wind_arrow_up_left
            else -> 0
        }

        private fun buildStyledWindParts(
            rawWind: String,
            meanSpeed: Int,
            windThreshold: Float
        ): StyledWindParts {
            val greenColor = Color.parseColor("#2E7D32")
            val redColor = Color.parseColor("#E53E3E")

            val clean = WeatherWidgetProvider.sanitizeWidgetWind(rawWind).trim()
            if (clean.isEmpty()) return StyledWindParts("", greenColor, "")

            val firstSpace = clean.indexOf(' ')
            val hasLeadingArrow = firstSpace > 0 && clean[0].digitToIntOrNull() == null
            val arrow = if (hasLeadingArrow) clean.substring(0, firstSpace).trim() else ""
            val bodyStr = if (hasLeadingArrow) clean.substring(firstSpace + 1).trim() else clean

            val gustMatch = GUST_REGEX.find(bodyStr)
            val gustSpeed = gustMatch?.groupValues?.getOrNull(1)?.toIntOrNull()

            val meanHigh = meanSpeed >= windThreshold
            val gustHigh = gustSpeed != null && gustSpeed >= windThreshold

            val span = SpannableString(bodyStr)
            val arrowColor: Int

            // Color según umbral de avisos:
            // - media >= umbral -> todo en rojo (flecha, media y rachas)
            // - solo rachas >= umbral -> flecha y media en verde, (rachas) en rojo
            // - ambos < umbral -> todo en verde
            when {
                meanHigh -> {
                    arrowColor = redColor
                    if (bodyStr.isNotEmpty()) {
                        span.setSpan(
                            ForegroundColorSpan(redColor),
                            0,
                            bodyStr.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
                gustHigh && gustMatch != null -> {
                    arrowColor = greenColor
                    val gustStart = gustMatch.range.first
                    if (gustStart > 0) {
                        span.setSpan(
                            ForegroundColorSpan(greenColor),
                            0,
                            gustStart,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                    span.setSpan(
                        ForegroundColorSpan(redColor),
                        gustStart,
                        bodyStr.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                else -> {
                    arrowColor = greenColor
                    if (bodyStr.isNotEmpty()) {
                        span.setSpan(
                            ForegroundColorSpan(greenColor),
                            0,
                            bodyStr.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            }

            return StyledWindParts(arrow = arrow, arrowColor = arrowColor, body = span)
        }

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
                val savedRainProb = prefs.getInt("c_rain_prob_$i", -1)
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
                        apparentMinTemp = savedAppMin,
                        rainProbMax = savedRainProb
                    )
                )
            }
            return list
        }

        fun buildRowRemoteViews(
            context: Context,
            daysDataList: List<WeatherWidgetProvider.DayForecast>,
            position: Int,
            widgetWidthDp: Float = 0f,
            widgetHeightDp: Float = 0f
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_row_4cols)
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)

            val showMoon = prefs.getBoolean("show_widget_moon", true)
            val showWind = prefs.getBoolean("show_widget_wind", true)
            val showRain = prefs.getBoolean("show_widget_rain", true)
            val showUv = prefs.getBoolean("show_widget_uv", true)
            val windThreshold = prefs.getFloat("notif_wind_threshold", 35.0f)

            val cardIds = listOf(R.id.card0, R.id.card1, R.id.card2, R.id.card3)
            val iconBoxIds = listOf(R.id.iconBox0, R.id.iconBox1, R.id.iconBox2, R.id.iconBox3)
            val iconIds = listOf(R.id.icon0, R.id.icon1, R.id.icon2, R.id.icon3)
            val dayIds = listOf(R.id.day0, R.id.day1, R.id.day2, R.id.day3)
            val camIds = listOf(R.id.cam0, R.id.cam1, R.id.cam2, R.id.cam3)
            val windRowIds = listOf(R.id.windRow0, R.id.windRow1, R.id.windRow2, R.id.windRow3)
            val windArrowIds = listOf(R.id.windArrow0, R.id.windArrow1, R.id.windArrow2, R.id.windArrow3)
            val windIds = listOf(R.id.wind0, R.id.wind1, R.id.wind2, R.id.wind3)
            val tempIconIds = listOf(R.id.tempIcon0, R.id.tempIcon1, R.id.tempIcon2, R.id.tempIcon3)
            val tempIds = listOf(R.id.temp0, R.id.temp1, R.id.temp2, R.id.temp3)
            val uvStartIds = listOf(R.id.uvStart0, R.id.uvStart1, R.id.uvStart2, R.id.uvStart3)
            val rainRowIds = listOf(R.id.rainRow0, R.id.rainRow1, R.id.rainRow2, R.id.rainRow3)
            val rainIds = listOf(R.id.rain0, R.id.rain1, R.id.rain2, R.id.rain3)

            // Cálculo exacto de alturas y tamaño de fuente uniforme a partir de las dimensiones reales del widget
            val hasExactSize = widgetWidthDp > 0f && widgetHeightDp > 0f
            val activeBottomRows = 1 +
                (if (showWind) 1 else 0) +
                (if (showUv) 1 else 0) +
                (if (showRain) 1 else 0)

            var rowTargetHeightDp = 116f
            var topHeightDp = 42f
            var uniformTextDp = 14.5f
            var iconTextDp = 34f
            var dayTextDp = 26.25f
            var camTextDp = 23.6f

            if (hasExactSize) {
                // Cabecera fija de 22dp + 2dp de margen de seguridad del borde exterior
                val listHeightDp = (widgetHeightDp - 24f).coerceAtLeast(88f)
                // Si el widget es muy alto (4x4 / >=240dp), repartir para mostrar las 2 filas a la vez
                rowTargetHeightDp = if (widgetHeightDp >= 240f) listHeightDp / 2f else listHeightDp
                topHeightDp = (rowTargetHeightDp * 0.36f).coerceIn(32f, 56f)
                val rowHeightDp = ((rowTargetHeightDp - topHeightDp) / activeBottomRows.toFloat()).coerceAtLeast(14f)
                val colWidthDp = (widgetWidthDp / 4f).coerceAtLeast(56f)

                // Textos +10% más grandes manteniendo margen seguro y tamaño idéntico en las 4 filas
                val maxByHeight = (rowHeightDp * 0.79f).coerceIn(10.5f, 17.5f)
                val maxByWidth = (colWidthDp / 5.1f).coerceIn(10.5f, 17.5f)
                uniformTextDp = minOf(maxByHeight, maxByWidth)
                iconTextDp = (topHeightDp * 0.80f).coerceIn(26f, 46f)
                // Día 2,5x más grande y cámara igual de grande que el día
                dayTextDp = (10.5f * 2.5f).coerceAtMost(topHeightDp * 0.65f)
                camTextDp = (dayTextDp * 0.90f)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    views.setViewLayoutHeight(R.id.rowRootContainer, rowTargetHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                }
            }

            val startDayIdx = position * 4

            for (col in 0 until 4) {
                val dayIdx = startDayIdx + col

                if (hasExactSize) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        views.setViewLayoutHeight(cardIds[col], rowTargetHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                        views.setViewLayoutHeight(iconBoxIds[col], topHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                    }
                    // Aplicar exactamente el mismo tamaño en dp (inmune al fontScale del sistema)
                    views.setTextViewTextSize(iconIds[col], TypedValue.COMPLEX_UNIT_DIP, iconTextDp)
                    views.setTextViewTextSize(dayIds[col], TypedValue.COMPLEX_UNIT_DIP, dayTextDp)
                    views.setTextViewTextSize(camIds[col], TypedValue.COMPLEX_UNIT_DIP, camTextDp)
                    views.setTextViewTextSize(windIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(tempIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(uvStartIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(rainIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                }

                if (dayIdx < daysDataList.size) {
                    val d = daysDataList[dayIdx]
                    views.setViewVisibility(cardIds[col], View.VISIBLE)

                    views.setTextViewText(iconIds[col], d.icon)
                    views.setTextViewText(dayIds[col], d.dayName)

                    // Pastilla del día + fondo fin de semana
                    val isWeekend = (d.dayName == "S" || d.dayName == "D")
                    if (isWeekend) {
                        views.setInt(cardIds[col], "setBackgroundResource", R.drawable.bg_weekend_light)
                        views.setInt(dayIds[col], "setBackgroundResource", R.drawable.bg_widget_pill_weekend)
                        views.setTextColor(dayIds[col], Color.parseColor("#DD6B20"))
                    } else {
                        views.setInt(cardIds[col], "setBackgroundResource", 0)
                        views.setInt(dayIds[col], "setBackgroundResource", R.drawable.bg_widget_pill_day)
                        views.setTextColor(dayIds[col], Color.parseColor("#D69E2E"))
                    }

                    // Pastilla cámara lunar superpuesta (arriba derecha)
                    if (showMoon && d.hasGoodMoonPhoto) {
                        views.setViewVisibility(camIds[col], View.VISIBLE)
                        views.setTextViewText(camIds[col], "📷")
                    } else {
                        views.setViewVisibility(camIds[col], View.GONE)
                    }

                    // Fila 1 - Viento: flecha vectorial centrada + velocidad/rachas con colores según umbral
                    if (showWind) {
                        views.setViewVisibility(windRowIds[col], View.VISIBLE)
                        val windParts = buildStyledWindParts(d.windText, d.windSpeedVal, windThreshold)
                        val arrowRes = arrowSymbolToDrawableRes(windParts.arrow)
                        if (arrowRes != 0) {
                            views.setViewVisibility(windArrowIds[col], View.VISIBLE)
                            views.setImageViewResource(windArrowIds[col], arrowRes)
                            views.setInt(windArrowIds[col], "setColorFilter", windParts.arrowColor)
                        } else {
                            views.setViewVisibility(windArrowIds[col], View.GONE)
                        }
                        views.setTextViewText(windIds[col], windParts.body)
                    } else {
                        views.setViewVisibility(windRowIds[col], View.GONE)
                    }

                    // Fila 2 - Temperaturas (rojo >= 30, azul <= 10, verde intermedio)
                    if (d.maxTemp.isNotEmpty()) {
                        val maxDisplay = d.maxTemp
                        val minDisplay = d.minTemp

                        val maxVal = maxDisplay.toIntOrNull() ?: 0
                        val minVal = minDisplay.toIntOrNull() ?: 99

                        val tempColor = when {
                            maxVal >= 30 -> Color.parseColor("#E53E3E")
                            minVal <= 10 -> Color.parseColor("#3182CE")
                            else -> Color.parseColor("#2E7D32")
                        }

                        views.setTextViewText(tempIds[col], "$maxDisplay / $minDisplay")
                        views.setTextColor(tempIds[col], tempColor)
                        views.setInt(tempIconIds[col], "setColorFilter", tempColor)
                    }

                    // Fila 3 - UV: fila dedicada alineada en rejilla (INVISIBLE cuando no hay UV >= 3)
                    val uvFormatted = if (showUv) WeatherWidgetProvider.formatUvRangeForWidget(d.uvStart, d.uvEnd) else ""
                    if (!showUv) {
                        views.setViewVisibility(uvStartIds[col], View.GONE)
                    } else if (uvFormatted.isNotEmpty()) {
                        val fullUvText = "UV $uvFormatted"
                        val uvSpan = SpannableString(fullUvText).apply {
                            setSpan(
                                ForegroundColorSpan(Color.parseColor("#DD6B20")),
                                0,
                                2,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            setSpan(
                                ForegroundColorSpan(Color.parseColor("#E53E3E")),
                                2,
                                fullUvText.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        views.setViewVisibility(uvStartIds[col], View.VISIBLE)
                        views.setTextViewText(uvStartIds[col], uvSpan)
                    } else {
                        views.setViewVisibility(uvStartIds[col], View.INVISIBLE)
                        views.setTextViewText(uvStartIds[col], "UV 11-5")
                    }

                    // Fila 4 - Lluvia sin píldora (paraguas + litros, alineada en rejilla)
                    val rainNumber = if (showRain) WeatherWidgetProvider.stripRainIcon(d.rainStr) else ""
                    if (!showRain) {
                        views.setViewVisibility(rainRowIds[col], View.GONE)
                    } else if (rainNumber.isNotEmpty()) {
                        views.setViewVisibility(rainRowIds[col], View.VISIBLE)
                        views.setViewVisibility(rainIds[col], View.VISIBLE)
                        views.setTextViewText(rainIds[col], rainNumber)
                        views.setTextViewCompoundDrawables(rainIds[col], R.drawable.ic_umbrella_blue_large, 0, 0, 0)
                    } else {
                        views.setViewVisibility(rainRowIds[col], View.VISIBLE)
                        views.setViewVisibility(rainIds[col], View.INVISIBLE)
                        views.setTextViewText(rainIds[col], "18")
                        views.setTextViewCompoundDrawables(rainIds[col], R.drawable.ic_umbrella_blue_large, 0, 0, 0)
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
        fun buildRemoteCollectionItems(
            context: Context,
            widgetWidthDp: Float = 0f,
            widgetHeightDp: Float = 0f
        ): RemoteViews.RemoteCollectionItems {
            val days = loadDaysFromPrefs(context)
            val builder = RemoteViews.RemoteCollectionItems.Builder()
                .setHasStableIds(true)
                .setViewTypeCount(1)

            if (days.isNotEmpty()) {
                for (position in 0 until 2) {
                    builder.addItem(
                        position.toLong(),
                        buildRowRemoteViews(context, days, position, widgetWidthDp, widgetHeightDp)
                    )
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
