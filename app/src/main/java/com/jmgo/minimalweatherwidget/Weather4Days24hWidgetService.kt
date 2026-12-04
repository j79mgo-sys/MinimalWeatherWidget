package com.jmgo.minimalweatherwidget

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.annotation.RequiresApi
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class Weather4Days24hWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return Weather4Days24hRemoteViewsFactory(this.applicationContext, intent)
    }

    companion object {
        private const val NUM_BUCKETS = 8
        private const val HOURS_PER_BUCKET = 3 // 8 columnas × 3 h = 24 horas exactas
        private val HOUR_KEY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH", Locale.US)

        data class Period24hColumn(
            val hourLabel: String,
            val avgTemp: Int?,
            val avgWindSpeed: Int?,
            val avgWindDeg: Int,
            val avgRainMm: Double,
            val avgUv: Int?,
            val isNextDay: Boolean = false
        )

        private fun degreesToArrowDrawableRes(deg: Int): Int {
            val norm = ((deg % 360) + 360) % 360
            return when (((norm + 22) % 360) / 45) {
                0 -> R.drawable.ic_wind_arrow_down
                1 -> R.drawable.ic_wind_arrow_down_left
                2 -> R.drawable.ic_wind_arrow_left
                3 -> R.drawable.ic_wind_arrow_up_left
                4 -> R.drawable.ic_wind_arrow_up
                5 -> R.drawable.ic_wind_arrow_up_right
                6 -> R.drawable.ic_wind_arrow_right
                7 -> R.drawable.ic_wind_arrow_down_right
                else -> 0
            }
        }

        private fun formatAvgRain(avgRainMm: Double): String {
            if (avgRainMm < 0.05) return "-"
            if (avgRainMm >= 9.95) return "${avgRainMm.roundToInt()}"
            val formatted = String.format(Locale.US, "%.1f", avgRainMm)
            return if (formatted.endsWith(".0")) formatted.dropLast(2) else formatted
        }

        private fun arrowCharToDegrees(ch: String): Double? = when (ch) {
            "↓" -> 0.0
            "↙" -> 45.0
            "←" -> 90.0
            "↖" -> 135.0
            "↑" -> 180.0
            "↗" -> 225.0
            "→" -> 270.0
            "↘" -> 315.0
            else -> null
        }

        private fun computeFromMainHourlyArray(
            arrJson: String,
            nowStart: LocalDateTime
        ): List<Period24hColumn>? {
            val arr = try {
                JSONArray(arrJson)
            } catch (_: Exception) {
                return null
            }
            val map = HashMap<String, JSONObject>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("isEvent", false)) continue
                val date = obj.optString("itemDate", "")
                val time = obj.optString("time", "")
                if (date.length == 10 && time.length >= 2) {
                    val hh = time.substring(0, 2)
                    map["${date}T$hh"] = obj
                }
            }
            if (map.isEmpty()) return null

            val todayDate = nowStart.toLocalDate()
            val result = ArrayList<Period24hColumn>(NUM_BUCKETS)
            for (b in 0 until NUM_BUCKETS) {
                val bucketStart = nowStart.plusHours((b * HOURS_PER_BUCKET).toLong())
                val hourLabel = String.format(Locale.US, "%02dh", bucketStart.hour)
                val isNextDay = bucketStart.toLocalDate().isAfter(todayDate)
                var tempSum = 0.0
                var tempCount = 0
                var windSum = 0.0
                var windCount = 0
                var sinSum = 0.0
                var cosSum = 0.0
                var dirCount = 0
                var rainSum = 0.0
                var rainCount = 0
                var uvSum = 0.0
                var uvCount = 0

                for (hOff in 0 until HOURS_PER_BUCKET) {
                    val key = bucketStart.plusHours(hOff.toLong()).format(HOUR_KEY_FMT)
                    val obj = map[key] ?: continue

                    val tStr = obj.optString("temp", "").replace("°", "").trim()
                    tStr.toDoubleOrNull()?.let { tempSum += it; tempCount++ }

                    val windStr = obj.optString("wind", "").trim()
                    val numMatch = Regex("(\\d+)").find(windStr)
                    val curWind = numMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.also {
                        windSum += it
                        windCount++
                    }?.coerceAtLeast(0.5) ?: 1.0
                    val firstTok = windStr.take(1)
                    arrowCharToDegrees(firstTok)?.let { deg ->
                        val rad = Math.toRadians(deg)
                        sinSum += sin(rad) * curWind
                        cosSum += cos(rad) * curWind
                        dirCount++
                    }

                    val rainRaw = obj.optString("rainLiters", "")
                        .replace("l", "", ignoreCase = true)
                        .replace("mm", "", ignoreCase = true)
                        .replace(",", ".")
                        .trim()
                    val rVal = rainRaw.toDoubleOrNull() ?: 0.0
                    rainSum += rVal.coerceAtLeast(0.0)
                    rainCount++

                    val uvVal = obj.optInt("uv", 0).coerceAtLeast(0)
                    uvSum += uvVal
                    uvCount++
                }

                val avgDeg = if (dirCount > 0) {
                    (((Math.toDegrees(atan2(sinSum, cosSum)) % 360.0) + 360.0) % 360.0).roundToInt()
                } else {
                    0
                }
                result.add(
                    Period24hColumn(
                        hourLabel = hourLabel,
                        avgTemp = if (tempCount > 0) (tempSum / tempCount).roundToInt() else null,
                        avgWindSpeed = if (windCount > 0) (windSum / windCount).roundToInt() else null,
                        avgWindDeg = avgDeg,
                        avgRainMm = if (rainCount > 0) (rainSum / rainCount) else 0.0,
                        avgUv = if (uvCount > 0) (uvSum / uvCount).roundToInt() else null,
                        isNextDay = isNextDay
                    )
                )
            }
            return result
        }

        fun computeNext24hBuckets(context: Context): List<Period24hColumn> {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", MODE_PRIVATE)
            val rawJson = prefs.getString("cached_open_meteo_raw_json", null)
                ?.takeIf { it.isNotBlank() }

            val nowStart = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS)

            val hourlyObj = try {
                if (!rawJson.isNullOrBlank()) JSONObject(rawJson).optJSONObject("hourly") else null
            } catch (_: Exception) {
                null
            }

            if (hourlyObj == null) {
                val mainHourly = prefs.getString("cached_hourly_json", null)?.takeIf { it.isNotBlank() }
                if (mainHourly != null) {
                    computeFromMainHourlyArray(mainHourly, nowStart)?.let { return it }
                }
            }

            val timeArr = hourlyObj?.optJSONArray("time")
            val tempArr = hourlyObj?.optJSONArray("temperature_2m")
            val windArr = hourlyObj?.optJSONArray("wind_speed_10m")
            val windDirArr = hourlyObj?.optJSONArray("wind_direction_10m")
            val rainArr = hourlyObj?.optJSONArray("precipitation")
            val uvArr = hourlyObj?.optJSONArray("uv_index")

            val keyToIndex = HashMap<String, Int>()
            if (timeArr != null) {
                for (i in 0 until timeArr.length()) {
                    val ts = timeArr.optString(i, "")
                    if (ts.length >= 13) {
                        keyToIndex[ts.substring(0, 13)] = i
                    }
                }
            }

            val todayDate = nowStart.toLocalDate()
            val result = ArrayList<Period24hColumn>(NUM_BUCKETS)
            for (b in 0 until NUM_BUCKETS) {
                val bucketStart = nowStart.plusHours((b * HOURS_PER_BUCKET).toLong())
                val hourLabel = String.format(Locale.US, "%02dh", bucketStart.hour)
                val isNextDay = bucketStart.toLocalDate().isAfter(todayDate)

                var tempSum = 0.0
                var tempCount = 0
                var windSum = 0.0
                var windCount = 0
                var sinSum = 0.0
                var cosSum = 0.0
                var dirCount = 0
                var rainSum = 0.0
                var rainCount = 0
                var uvSum = 0.0
                var uvCount = 0

                for (hOff in 0 until HOURS_PER_BUCKET) {
                    val key = bucketStart.plusHours(hOff.toLong()).format(HOUR_KEY_FMT)
                    val idx = keyToIndex[key] ?: continue

                    if (tempArr != null && idx < tempArr.length() && !tempArr.isNull(idx)) {
                        val v = tempArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            tempSum += v
                            tempCount++
                        }
                    }

                    var curWind = 1.0
                    if (windArr != null && idx < windArr.length() && !windArr.isNull(idx)) {
                        val v = windArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            windSum += v
                            windCount++
                            curWind = v.coerceAtLeast(0.5)
                        }
                    }

                    if (windDirArr != null && idx < windDirArr.length() && !windDirArr.isNull(idx)) {
                        val deg = windDirArr.optDouble(idx, Double.NaN)
                        if (!deg.isNaN()) {
                            val rad = Math.toRadians(deg)
                            sinSum += sin(rad) * curWind
                            cosSum += cos(rad) * curWind
                            dirCount++
                        }
                    }

                    if (rainArr != null && idx < rainArr.length() && !rainArr.isNull(idx)) {
                        val v = rainArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            rainSum += v.coerceAtLeast(0.0)
                            rainCount++
                        }
                    }

                    if (uvArr != null && idx < uvArr.length() && !uvArr.isNull(idx)) {
                        val v = uvArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            uvSum += v.coerceAtLeast(0.0)
                            uvCount++
                        }
                    }
                }

                val avgDeg = if (dirCount > 0) {
                    (((Math.toDegrees(atan2(sinSum, cosSum)) % 360.0) + 360.0) % 360.0).roundToInt()
                } else {
                    0
                }

                result.add(
                    Period24hColumn(
                        hourLabel = hourLabel,
                        avgTemp = if (tempCount > 0) (tempSum / tempCount).roundToInt() else null,
                        avgWindSpeed = if (windCount > 0) (windSum / windCount).roundToInt() else null,
                        avgWindDeg = avgDeg,
                        avgRainMm = if (rainCount > 0) (rainSum / rainCount) else 0.0,
                        avgUv = if (uvCount > 0) (uvSum / uvCount).roundToInt() else null,
                        isNextDay = isNextDay
                    )
                )
            }
            return result
        }

        fun buildRow24hRemoteViews(
            context: Context,
            widgetWidthDp: Float = 0f,
            widgetHeightDp: Float = 0f
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_row_24h_cols)
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val palette = WidgetStyleHelper.getPalette(context)
            val windThreshold = prefs.getFloat("notif_wind_threshold", 35.0f)
            val subtleDashColor = if (palette.isDark) Color.parseColor("#4A5568") else Color.parseColor("#CBD5E1")

            val timeIds = intArrayOf(
                R.id.h24Time0, R.id.h24Time1, R.id.h24Time2, R.id.h24Time3,
                R.id.h24Time4, R.id.h24Time5, R.id.h24Time6, R.id.h24Time7
            )
            val windArrowIds = intArrayOf(
                R.id.h24WindArrow0, R.id.h24WindArrow1, R.id.h24WindArrow2, R.id.h24WindArrow3,
                R.id.h24WindArrow4, R.id.h24WindArrow5, R.id.h24WindArrow6, R.id.h24WindArrow7
            )
            val windIds = intArrayOf(
                R.id.h24Wind0, R.id.h24Wind1, R.id.h24Wind2, R.id.h24Wind3,
                R.id.h24Wind4, R.id.h24Wind5, R.id.h24Wind6, R.id.h24Wind7
            )
            val tempIds = intArrayOf(
                R.id.h24Temp0, R.id.h24Temp1, R.id.h24Temp2, R.id.h24Temp3,
                R.id.h24Temp4, R.id.h24Temp5, R.id.h24Temp6, R.id.h24Temp7
            )
            val rainIds = intArrayOf(
                R.id.h24Rain0, R.id.h24Rain1, R.id.h24Rain2, R.id.h24Rain3,
                R.id.h24Rain4, R.id.h24Rain5, R.id.h24Rain6, R.id.h24Rain7
            )
            val uvIds = intArrayOf(
                R.id.h24Uv0, R.id.h24Uv1, R.id.h24Uv2, R.id.h24Uv3,
                R.id.h24Uv4, R.id.h24Uv5, R.id.h24Uv6, R.id.h24Uv7
            )

            val colIds = intArrayOf(
                R.id.h24Col0, R.id.h24Col1, R.id.h24Col2, R.id.h24Col3,
                R.id.h24Col4, R.id.h24Col5, R.id.h24Col6, R.id.h24Col7
            )
            val dividerIds = intArrayOf(
                R.id.h24Div0, R.id.h24Div1, R.id.h24Div2, R.id.h24Div3,
                R.id.h24Div4, R.id.h24Div5, R.id.h24Div6, R.id.h24Div7
            )
            val dividerColor = if (palette.isDark) Color.parseColor("#334155") else Color.parseColor("#D8E0EA")
            val daySplitColor = palette.headerCity
            val nextDayBgColor = if (palette.isDark) Color.parseColor("#2463B3ED") else Color.parseColor("#182B6CB0")

            // Iconos fijos a la izquierda (uno por cada fila de datos)
            views.setInt(R.id.h24IconTime, "setColorFilter", palette.headerCity)
            views.setInt(R.id.h24IconWind, "setColorFilter", palette.green)
            views.setInt(R.id.h24IconTemp, "setColorFilter", palette.orange)
            views.setTextColor(R.id.h24IconUv, palette.orange)

            // Mismo tamaño de texto que la previsión de 4 días (igualando fórmula de Weather7DaysWidgetService)
            val hasExactSize = widgetWidthDp > 0f && widgetHeightDp > 0f
            var dataTextDp = 14.5f
            var windTextDp = 14.0f
            var arrowSizeDp = 13.0f

            if (hasExactSize) {
                val showWind = prefs.getBoolean("show_widget_wind", true)
                val showRain = prefs.getBoolean("show_widget_rain", true)
                val row4Mode = WidgetStyleHelper.getRow4Mode(context)
                val activeBottomRows = 1 + (if (showWind) 1 else 0) + (if (showRain) 1 else 0) + 1

                val listHeightDp = (widgetHeightDp - 24f).coerceAtLeast(88f)
                val rowTargetHeightDp = if (widgetHeightDp >= 240f) listHeightDp / 2f else listHeightDp

                // Tamaño exacto usado por la fila de 4 días
                val dayTopHeightDp = (rowTargetHeightDp * 0.36f).coerceIn(32f, 56f)
                val dayRowHeightDp = ((rowTargetHeightDp - dayTopHeightDp) / activeBottomRows.toFloat()).coerceAtLeast(14f)
                val dayColWidthDp = (widgetWidthDp / 4f).coerceAtLeast(56f)
                val dayWidthDivisor = if (row4Mode == WidgetStyleHelper.ROW4_BOTH) 5.35f else 5.1f
                val dayUniformTextDp = minOf(
                    (dayRowHeightDp * 0.79f).coerceIn(10.5f, 17.5f),
                    (dayColWidthDp / dayWidthDivisor).coerceIn(10.5f, 17.5f)
                )

                val row24hHeightDp = (rowTargetHeightDp / 5f).coerceAtLeast(16f)
                val colWidthDp = ((widgetWidthDp - 28f) / NUM_BUCKETS.toFloat()).coerceAtLeast(28f)

                // Igualar al máximo el tamaño de 4 días sin recortar en columnas estrechas
                dataTextDp = minOf(
                    dayUniformTextDp,
                    row24hHeightDp * 0.80f,
                    colWidthDp / 2.35f
                ).coerceIn(11.0f, 17.5f)

                windTextDp = minOf(
                    dataTextDp,
                    colWidthDp / 2.60f
                ).coerceIn(10.5f, 16.5f)

                val uvLabelTextDp = (dataTextDp * 0.90f).coerceIn(10.5f, 15.5f)
                arrowSizeDp = (windTextDp * 0.92f).coerceIn(11.0f, 15.0f)
                val leftIconDp = (dataTextDp * 1.18f).coerceIn(14.5f, 20.5f)
                val thermoW = (dataTextDp * 1.02f).coerceIn(13.0f, 18.0f)
                val thermoH = (dataTextDp * 1.24f).coerceIn(15.5f, 21.5f)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    views.setViewLayoutHeight(R.id.row24hRootContainer, rowTargetHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutWidth(R.id.h24IconTime, leftIconDp, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutHeight(R.id.h24IconTime, leftIconDp, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutWidth(R.id.h24IconWind, leftIconDp, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutHeight(R.id.h24IconWind, leftIconDp, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutWidth(R.id.h24IconTemp, thermoW, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutHeight(R.id.h24IconTemp, thermoH, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutWidth(R.id.h24IconRain, leftIconDp, TypedValue.COMPLEX_UNIT_DIP)
                    views.setViewLayoutHeight(R.id.h24IconRain, leftIconDp, TypedValue.COMPLEX_UNIT_DIP)
                }
                views.setTextViewTextSize(R.id.h24IconUv, TypedValue.COMPLEX_UNIT_DIP, uvLabelTextDp)
            }

            val buckets = computeNext24hBuckets(context)

            for (i in 0 until NUM_BUCKETS) {
                val col = buckets.getOrNull(i) ?: continue
                val prevCol = if (i > 0) buckets.getOrNull(i - 1) else null
                val isDaySplit = i > 0 && col.isNextDay && prevCol != null && !prevCol.isNextDay

                // Separador vertical: línea gruesa destacada cuando cambia de día, fina en el resto
                views.setInt(dividerIds[i], "setBackgroundColor", if (isDaySplit) daySplitColor else dividerColor)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    views.setViewLayoutWidth(
                        dividerIds[i],
                        if (isDaySplit) 2.5f else 1.0f,
                        TypedValue.COMPLEX_UNIT_DIP
                    )
                }

                // Fondo ligeramente distinto para los tramos del día siguiente
                views.setInt(
                    colIds[i],
                    "setBackgroundColor",
                    if (col.isNextDay) nextDayBgColor else Color.TRANSPARENT
                )

                if (hasExactSize) {
                    views.setTextViewTextSize(timeIds[i], TypedValue.COMPLEX_UNIT_DIP, dataTextDp)
                    views.setTextViewTextSize(windIds[i], TypedValue.COMPLEX_UNIT_DIP, windTextDp)
                    views.setTextViewTextSize(tempIds[i], TypedValue.COMPLEX_UNIT_DIP, dataTextDp)
                    views.setTextViewTextSize(rainIds[i], TypedValue.COMPLEX_UNIT_DIP, dataTextDp)
                    views.setTextViewTextSize(uvIds[i], TypedValue.COMPLEX_UNIT_DIP, dataTextDp)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        views.setViewLayoutWidth(windArrowIds[i], arrowSizeDp, TypedValue.COMPLEX_UNIT_DIP)
                        views.setViewLayoutHeight(windArrowIds[i], arrowSizeDp, TypedValue.COMPLEX_UNIT_DIP)
                    }
                }

                // Fila 1: Hora (24h)
                views.setTextViewText(timeIds[i], col.hourLabel)
                views.setTextColor(timeIds[i], palette.headerCity)

                // Fila 2: Viento (flecha + media)
                if (col.avgWindSpeed != null) {
                    val windColor = if (col.avgWindSpeed >= windThreshold) palette.red else palette.green
                    val arrowRes = degreesToArrowDrawableRes(col.avgWindDeg)
                    if (arrowRes != 0) {
                        views.setViewVisibility(windArrowIds[i], View.VISIBLE)
                        views.setImageViewResource(windArrowIds[i], arrowRes)
                        views.setInt(windArrowIds[i], "setColorFilter", windColor)
                    } else {
                        views.setViewVisibility(windArrowIds[i], View.GONE)
                    }
                    views.setTextViewText(windIds[i], "${col.avgWindSpeed}")
                    views.setTextColor(windIds[i], windColor)
                } else {
                    views.setViewVisibility(windArrowIds[i], View.GONE)
                    views.setTextViewText(windIds[i], "-")
                    views.setTextColor(windIds[i], subtleDashColor)
                }

                // Fila 3: Temperatura media
                if (col.avgTemp != null) {
                    val tempColor = when {
                        col.avgTemp >= 30 -> palette.red
                        col.avgTemp <= 10 -> palette.blue
                        else -> palette.green
                    }
                    views.setTextViewText(tempIds[i], "${col.avgTemp}°")
                    views.setTextColor(tempIds[i], tempColor)
                } else {
                    views.setTextViewText(tempIds[i], "--")
                    views.setTextColor(tempIds[i], subtleDashColor)
                }

                // Fila 4: Lluvia media
                val rainStr = formatAvgRain(col.avgRainMm)
                views.setTextViewText(rainIds[i], rainStr)
                views.setTextColor(rainIds[i], if (rainStr == "-") subtleDashColor else palette.rainBlue)

                // Fila 5: UV medio (solo mostrar si es >= 3)
                val uvVal = col.avgUv ?: 0
                if (uvVal >= 3) {
                    views.setTextViewText(uvIds[i], "$uvVal")
                    views.setTextColor(uvIds[i], palette.red)
                } else {
                    views.setTextViewText(uvIds[i], "")
                }
            }

            // Tocar cualquier zona de la fila 24h abre la app arriba del todo
            views.setOnClickFillInIntent(R.id.row24hRootContainer, Intent())
            return views
        }

        @RequiresApi(Build.VERSION_CODES.S)
        fun buildRemoteCollectionItems(
            context: Context,
            widgetWidthDp: Float = 0f,
            widgetHeightDp: Float = 0f
        ): RemoteViews.RemoteCollectionItems {
            val days = Weather7DaysWidgetService.loadDaysFromPrefs(context)
            val builder = RemoteViews.RemoteCollectionItems.Builder()
                .setHasStableIds(true)
                .setViewTypeCount(2)

            if (days.isNotEmpty()) {
                // Posición 0: Primeros 4 días idénticos al widget original
                builder.addItem(
                    0L,
                    Weather7DaysWidgetService.buildRowRemoteViews(
                        context, days, 0, widgetWidthDp, widgetHeightDp
                    )
                )
                // Posición 1 (al deslizar hacia arriba): Próximas 24h por columnas (cada 3h, media del período)
                builder.addItem(
                    1L,
                    buildRow24hRemoteViews(context, widgetWidthDp, widgetHeightDp)
                )
            }
            return builder.build()
        }
    }
}

class Weather4Days24hRemoteViewsFactory(
    private val context: Context,
    @Suppress("UNUSED_PARAMETER") intent: Intent
) : RemoteViewsService.RemoteViewsFactory {

    private var daysDataList: List<WeatherWidgetProvider.DayForecast> = emptyList()

    override fun onCreate() {}

    override fun onDataSetChanged() {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        daysDataList = Weather7DaysWidgetService.loadDaysFromPrefs(context)

        if (prefs.getLong("last_fetch_time", 0L) == 0L ||
            prefs.getString("cached_open_meteo_raw_json", null).isNullOrBlank()
        ) {
            WeatherWidgetProvider.requestRefresh(context)
        }
    }

    override fun onDestroy() {
        daysDataList = emptyList()
    }

    override fun getCount(): Int {
        // Fila 0: Días 1..4 idénticos al original, Fila 1: Próximas 24h por columnas
        return if (daysDataList.isEmpty()) 0 else 2
    }

    override fun getViewAt(position: Int): RemoteViews {
        return if (position == 0) {
            Weather7DaysWidgetService.buildRowRemoteViews(context, daysDataList, 0)
        } else {
            Weather4Days24hWidgetService.buildRow24hRemoteViews(context)
        }
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 2
    override fun getItemId(position: Int): Long = position.toLong()
    override fun hasStableIds(): Boolean = true
}
