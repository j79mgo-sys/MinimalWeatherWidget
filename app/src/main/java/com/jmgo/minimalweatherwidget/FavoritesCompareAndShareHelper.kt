package com.jmgo.minimalweatherwidget

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Funciones de:
 *  1) Vista comparativa de ciudades favoritas (Hoy / Fin de semana)
 *  2) Compartir previsión (Resumen de hoy / Fin de semana / Ficha Luna)
 */
object FavoritesCompareAndShareHelper {

    private val MADRID_ZONE: ZoneId = ZoneId.of("Europe/Madrid")
    private const val CACHE_TTL_MS = 10L * 60L * 1000L

    data class CompareTarget(
        val name: String,
        val code: String,
        val lat: Double,
        val lon: Double,
        val isGps: Boolean
    )

    private data class DailySnap(
        val dateIso: String,
        val weatherCode: Int,
        val tMax: Int,
        val tMin: Int,
        val precipMm: Double,
        val precipProb: Int,
        val windMax: Int
    )

    private data class CityWeatherSnap(
        val fetchedAtMs: Long,
        val currentTemp: Int,
        val currentCode: Int,
        val currentWind: Int,
        val days: List<DailySnap>
    )

    private val compareCache = ConcurrentHashMap<String, CityWeatherSnap>()

    // =========================================================================
    // 1. VISTA COMPARATIVA DE FAVORITOS
    // =========================================================================
    fun showFavoritesComparisonDialog(
        activity: Activity,
        palette: AppThemeHelper.AppPalette,
        currentCity: String,
        currentLat: Double,
        currentLon: Double,
        isManualLocation: Boolean,
        favorites: List<WeatherWidgetProvider.KnownTown>,
        onSelectTown: (CompareTarget) -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val targets = mutableListOf<CompareTarget>()
        if (!isManualLocation && currentCity.isNotBlank()) {
            targets.add(CompareTarget(currentCity, "", currentLat, currentLon, isGps = true))
        }
        for (fav in favorites) {
            if (targets.none { it.name.equals(fav.name, ignoreCase = true) }) {
                targets.add(CompareTarget(fav.name, fav.code, fav.lat, fav.lon, isGps = false))
            }
        }
        if (isManualLocation && currentCity.isNotBlank() &&
            targets.none { it.name.equals(currentCity, ignoreCase = true) }
        ) {
            targets.add(0, CompareTarget(currentCity, "", currentLat, currentLon, isGps = false))
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardBg)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), palette.cardBorder)
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        // Cabecera
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        header.addView(TextView(activity).apply {
            text = AppLang.tr(activity, "📊 Comparar localidades", "📊 Compare locations")
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        })
        header.addView(TextView(activity).apply {
            text = "✕"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textMuted)
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(header)

        // Pestañas: Hoy | Fin de semana
        var showWeekend = false
        val tabRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val btnTabToday = TextView(activity).apply {
            text = AppLang.tr(activity, "☀️ Hoy", "☀️ Today")
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                marginEnd = dp(6)
            }
        }
        val btnTabWeekend = TextView(activity).apply {
            text = AppLang.tr(activity, "🗓️ Fin de semana", "🗓️ Weekend")
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        tabRow.addView(btnTabToday)
        tabRow.addView(btnTabWeekend)
        root.addView(tabRow)

        val listContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(listContainer)
        }
        root.addView(scroll)

        root.addView(TextView(activity).apply {
            text = AppLang.tr(
                activity,
                "Toca cualquier localidad para ver su previsión completa.",
                "Tap any location to view its full forecast."
            )
            textSize = 11.5f
            setTextColor(palette.textMuted)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })

        var loadedResults: List<Pair<CompareTarget, CityWeatherSnap?>> = emptyList()

        fun styleTabs() {
            btnTabToday.setTextColor(if (!showWeekend) palette.chipActiveText else palette.textSecondary)
            btnTabToday.background = GradientDrawable().apply {
                setColor(if (!showWeekend) palette.chipActiveBg else palette.surfaceMuted)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), if (!showWeekend) palette.chipActiveBg else palette.cardBorder)
            }
            btnTabWeekend.setTextColor(if (showWeekend) palette.chipActiveText else palette.textSecondary)
            btnTabWeekend.background = GradientDrawable().apply {
                setColor(if (showWeekend) palette.chipActiveBg else palette.surfaceMuted)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), if (showWeekend) palette.chipActiveBg else palette.cardBorder)
            }
        }

        fun renderRows() {
            listContainer.removeAllViews()
            if (loadedResults.isEmpty()) {
                listContainer.addView(TextView(activity).apply {
                    text = AppLang.tr(activity, "⏳ Cargando previsión de tus localidades...", "⏳ Loading your locations' forecasts...")
                    textSize = 13.5f
                    setTextColor(palette.textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(22), dp(8), dp(22))
                })
                return
            }

            val today = LocalDate.now(MADRID_ZONE)
            val nextSat = findUpcomingDayOfWeek(today, DayOfWeek.SATURDAY)
            val nextFri = nextSat.minusDays(1)
            val nextSun = nextSat.plusDays(1)
            val friIso = nextFri.toString()
            val satIso = nextSat.toString()
            val sunIso = nextSun.toString()
            val includeFri = !nextFri.isBefore(today)

            for ((target, snap) in loadedResults) {
                val isCurrent = target.name.equals(currentCity, ignoreCase = true)
                val rowCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        setColor(if (isCurrent) palette.accentBlueBg else palette.surfaceMuted)
                        cornerRadius = dp(12).toFloat()
                        setStroke(dp(1), if (isCurrent) palette.accentBlueBorder else palette.cardBorder)
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(7) }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        onSelectTown(target)
                    }
                }

                val topLine = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val prefix = if (target.isGps) "📍 " else "★ "
                topLine.addView(TextView(activity).apply {
                    text = "$prefix${target.name}"
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.textPrimary)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
                })

                if (snap == null) {
                    topLine.addView(TextView(activity).apply {
                        text = AppLang.tr(activity, "Sin datos", "No data")
                        textSize = 12f
                        setTextColor(palette.textMuted)
                    })
                    rowCard.addView(topLine)
                } else if (!showWeekend) {
                    val todaySnap = snap.days.firstOrNull()
                    val emoji = wmoToEmoji(snap.currentCode)
                    topLine.addView(TextView(activity).apply {
                        text = "$emoji ${snap.currentTemp}°"
                        textSize = 16.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(palette.textPrimary)
                    })
                    rowCard.addView(topLine)

                    if (todaySnap != null) {
                        val rainStr = if (todaySnap.precipMm >= 0.1 || todaySnap.precipProb >= 20) {
                            String.format(Locale.US, "💧 %.1f mm (%d%%)", todaySnap.precipMm, todaySnap.precipProb)
                        } else {
                            AppLang.tr(activity, "💧 0 mm", "💧 0 mm")
                        }
                        rowCard.addView(TextView(activity).apply {
                            text = "⬆️ ${todaySnap.tMax}°  ⬇️ ${todaySnap.tMin}°   ·   $rainStr   ·   💨 ${todaySnap.windMax} km/h"
                            textSize = 12.2f
                            setTextColor(palette.textSecondary)
                            setPadding(0, dp(4), 0, 0)
                        })
                    }
                } else {
                    rowCard.addView(topLine)
                    val weekendEntries = buildList {
                        if (includeFri) {
                            add(AppLang.tr(activity, "Vie", "Fri") to snap.days.firstOrNull { it.dateIso == friIso })
                        }
                        add(AppLang.tr(activity, "Sáb", "Sat") to snap.days.firstOrNull { it.dateIso == satIso })
                        add(AppLang.tr(activity, "Dom", "Sun") to snap.days.firstOrNull { it.dateIso == sunIso })
                    }

                    weekendEntries.forEachIndexed { idx, (lbl, ds) ->
                        val dayLine = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, if (idx == 0) dp(5) else dp(3), 0, 0)
                        }
                        dayLine.addView(TextView(activity).apply {
                            text = lbl
                            textSize = 12.2f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(palette.textPrimary)
                            minWidth = dp(36)
                        })
                        val detailText = if (ds == null) {
                            "--"
                        } else {
                            val em = wmoToEmoji(ds.weatherCode)
                            val rainStr = if (ds.precipMm >= 0.1 || ds.precipProb >= 20) {
                                String.format(Locale.US, "💧 %.1f mm (%d%%)", ds.precipMm, ds.precipProb)
                            } else {
                                "💧 0 mm"
                            }
                            "$em ${ds.tMax}°/${ds.tMin}°  ·  $rainStr  ·  💨 ${ds.windMax} km/h"
                        }
                        dayLine.addView(TextView(activity).apply {
                            text = detailText
                            textSize = 12.2f
                            setTextColor(palette.textSecondary)
                        })
                        rowCard.addView(dayLine)
                    }
                }
                listContainer.addView(rowCard)
            }
        }

        btnTabToday.setOnClickListener {
            showWeekend = false
            styleTabs()
            renderRows()
        }
        btnTabWeekend.setOnClickListener {
            showWeekend = true
            styleTabs()
            renderRows()
        }

        styleTabs()
        renderRows()

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        val dm = activity.resources.displayMetrics
        dialog.window?.setLayout(
            (dm.widthPixels * 0.93f).roundToInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        dialog.show()

        CoroutineScope(Dispatchers.Main).launch {
            val fetched = withContext(Dispatchers.IO) {
                targets.map { t ->
                    async { t to fetchCitySnap(t.lat, t.lon) }
                }.awaitAll()
            }
            if (!activity.isFinishing && dialog.isShowing) {
                loadedResults = fetched
                renderRows()
            }
        }
    }

    private fun fetchCitySnap(lat: Double, lon: Double): CityWeatherSnap? {
        val key = String.format(Locale.US, "%.3f,%.3f", lat, lon)
        val now = System.currentTimeMillis()
        compareCache[key]?.let { cached ->
            if (now - cached.fetchedAtMs < CACHE_TTL_MS) return cached
        }
        return try {
            val urlStr = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f" +
                    "&current=temperature_2m,weather_code,wind_speed_10m" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,wind_speed_10m_max" +
                    "&timezone=auto&forecast_days=8",
                lat, lon
            )
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                requestMethod = "GET"
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val json = JSONObject(body)
            val cur = json.optJSONObject("current")
            val daily = json.optJSONObject("daily") ?: return null

            val times = daily.optJSONArray("time") ?: return null
            val codes = daily.optJSONArray("weather_code")
            val tmax = daily.optJSONArray("temperature_2m_max")
            val tmin = daily.optJSONArray("temperature_2m_min")
            val psum = daily.optJSONArray("precipitation_sum")
            val pprob = daily.optJSONArray("precipitation_probability_max")
            val wmax = daily.optJSONArray("wind_speed_10m_max")

            val days = mutableListOf<DailySnap>()
            for (i in 0 until times.length()) {
                days.add(
                    DailySnap(
                        dateIso = times.optString(i, ""),
                        weatherCode = codes?.optInt(i, 0) ?: 0,
                        tMax = tmax?.optDouble(i, 0.0)?.roundToInt() ?: 0,
                        tMin = tmin?.optDouble(i, 0.0)?.roundToInt() ?: 0,
                        precipMm = psum?.optDouble(i, 0.0) ?: 0.0,
                        precipProb = pprob?.optInt(i, 0) ?: 0,
                        windMax = wmax?.optDouble(i, 0.0)?.roundToInt() ?: 0
                    )
                )
            }
            val snap = CityWeatherSnap(
                fetchedAtMs = now,
                currentTemp = cur?.optDouble("temperature_2m", days.firstOrNull()?.tMax?.toDouble() ?: 0.0)?.roundToInt() ?: 0,
                currentCode = cur?.optInt("weather_code", days.firstOrNull()?.weatherCode ?: 0) ?: 0,
                currentWind = cur?.optDouble("wind_speed_10m", 0.0)?.roundToInt() ?: 0,
                days = days
            )
            compareCache[key] = snap
            snap
        } catch (_: Exception) {
            null
        }
    }

    // =========================================================================
    // 2. COMPARTIR PREVISIÓN (HOY / FIN DE SEMANA / LUNA)
    // =========================================================================
    fun showShareForecastDialog(
        activity: Activity,
        palette: AppThemeHelper.AppPalette,
        city: String,
        lat: Double,
        lon: Double,
        hourlyItems: List<MainActivity.TimelineItem>
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardBg)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), palette.cardBorder)
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        header.addView(TextView(activity).apply {
            text = AppLang.tr(activity, "📤 Compartir previsión", "📤 Share forecast")
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        })
        header.addView(TextView(activity).apply {
            text = "✕"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textMuted)
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(header)

        fun addOption(title: String, subtitle: String, onClick: () -> Unit) {
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(palette.surfaceMuted)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), palette.cardBorder)
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    onClick()
                }
            }
            card.addView(TextView(activity).apply {
                text = title
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
            })
            card.addView(TextView(activity).apply {
                text = subtitle
                textSize = 12.2f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(2), 0, 0)
            })
            root.addView(card)
        }

        addOption(
            AppLang.tr(activity, "☀️ Resumen de hoy", "☀️ Today's summary"),
            AppLang.tr(activity, "Temperatura actual, máx/mín, lluvia, viento y sol en $city", "Current temp, high/low, rain, wind & sun in $city")
        ) {
            sharePlainText(activity, buildTodayShareText(activity, city, lat, lon, hourlyItems))
        }

        addOption(
            AppLang.tr(activity, "🗓️ Previsión del fin de semana", "🗓️ Weekend forecast"),
            AppLang.tr(activity, "Sábado y domingo resumidos para $city", "Saturday & Sunday summary for $city")
        ) {
            sharePlainText(activity, buildWeekendShareText(activity, city, hourlyItems))
        }

        addOption(
            AppLang.tr(activity, "🌙 Ficha Luna y Foto lunar", "🌙 Moon & Lunar Photo"),
            AppLang.tr(activity, "Fase, iluminación, salida/puesta, azimut y ventana fotográfica", "Phase, illumination, rise/set, azimuth & photo window")
        ) {
            sharePlainText(activity, buildMoonShareText(activity, city, lat, lon))
        }

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.90f).roundToInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    private fun sharePlainText(context: Context, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooserTitle = AppLang.tr(context, "Compartir previsión", "Share forecast")
        context.startActivity(Intent.createChooser(intent, chooserTitle))
    }

    private fun buildTodayShareText(
        context: Context,
        city: String,
        lat: Double,
        lon: Double,
        items: List<MainActivity.TimelineItem>
    ): String {
        val today = LocalDate.now(MADRID_ZONE)
        val todayIso = today.toString()
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", AppLang.locale(context))
        val dateLabel = today.format(fmt).replaceFirstChar { it.uppercase() }

        val todayHours = items.filter { !it.isAstroEvent && it.itemDate == todayIso }
        val temps = todayHours.mapNotNull { parseIntSafe(it.temp) }
        val maxT = temps.maxOrNull()
        val minT = temps.minOrNull()
        val nowHour = ZonedDateTime.now(MADRID_ZONE).hour
        val curItem = todayHours.minByOrNull { kotlin.math.abs((it.hour.toIntOrNull() ?: 12) - nowHour) }
            ?: todayHours.firstOrNull()

        val rainTotal = todayHours.sumOf { parseDoubleSafe(it.rainLiters) }
        val maxRainProb = todayHours.maxOfOrNull { it.rainProb.coerceAtLeast(0) } ?: 0
        val maxWind = todayHours.mapNotNull { parseIntSafe(it.wind) }.maxOrNull() ?: 0
        val maxUv = todayHours.maxOfOrNull { it.uv } ?: 0
        val sun = MainActivityHelper.calculateSunTimesStatic(today, lat, lon)

        return buildString {
            appendLine("🌤️ ${AppLang.tr(context, "El tiempo en", "Weather in")} $city ($dateLabel)")
            if (curItem != null) {
                appendLine("${curItem.icon} ${AppLang.tr(context, "Ahora", "Now")}: ${curItem.temp}")
            }
            if (maxT != null && minT != null) {
                appendLine("🌡️ ${AppLang.tr(context, "Máx/Mín", "High/Low")}: $maxT° / $minT°")
            }
            val rainLine = if (rainTotal >= 0.1 || maxRainProb >= 20) {
                String.format(Locale.US, "%.1f mm (%d%%)", rainTotal, maxRainProb)
            } else {
                AppLang.tr(context, "Sin lluvia (0 mm)", "No rain (0 mm)")
            }
            appendLine("💧 ${AppLang.tr(context, "Lluvia", "Rain")}: $rainLine")
            if (maxWind > 0) appendLine("💨 ${AppLang.tr(context, "Viento máx.", "Max wind")}: $maxWind km/h")
            if (maxUv > 0) appendLine("☀️ UV máx.: $maxUv")
            appendLine("🌅 ${formatMins(sun.sunriseTotalMins)}  ·  🌇 ${formatMins(sun.sunsetTotalMins)}")
            append("— Minimal Weather Widget")
        }
    }

    private fun buildWeekendShareText(
        context: Context,
        city: String,
        items: List<MainActivity.TimelineItem>
    ): String {
        val today = LocalDate.now(MADRID_ZONE)
        val sat = findUpcomingDayOfWeek(today, DayOfWeek.SATURDAY)
        val sun = sat.plusDays(1)
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", AppLang.locale(context))

        fun summarizeDay(d: LocalDate): String {
            val iso = d.toString()
            val hrs = items.filter { !it.isAstroEvent && it.itemDate == iso }
            val lbl = d.format(fmt).replaceFirstChar { it.uppercase() }
            if (hrs.isEmpty()) return "• $lbl: ${AppLang.tr(context, "sin datos horarios", "no hourly data")}"
            val temps = hrs.mapNotNull { parseIntSafe(it.temp) }
            val tMax = temps.maxOrNull() ?: 0
            val tMin = temps.minOrNull() ?: 0
            val mid = hrs.firstOrNull { (it.hour.toIntOrNull() ?: 0) in 12..15 } ?: hrs.first()
            val rain = hrs.sumOf { parseDoubleSafe(it.rainLiters) }
            val prob = hrs.maxOfOrNull { it.rainProb.coerceAtLeast(0) } ?: 0
            val wind = hrs.mapNotNull { parseIntSafe(it.wind) }.maxOrNull() ?: 0
            val rainStr = if (rain >= 0.1 || prob >= 20) {
                String.format(Locale.US, "💧 %.1f mm (%d%%)", rain, prob)
            } else {
                "💧 0 mm"
            }
            return "• $lbl: ${mid.icon} $tMax°/$tMin° · $rainStr · 💨 $wind km/h"
        }

        return buildString {
            appendLine("🗓️ ${AppLang.tr(context, "Fin de semana en", "Weekend in")} $city")
            appendLine(summarizeDay(sat))
            appendLine(summarizeDay(sun))
            append("— Minimal Weather Widget")
        }
    }

    private fun buildMoonShareText(
        context: Context,
        city: String,
        lat: Double,
        lon: Double
    ): String {
        val nowZdt = ZonedDateTime.now(MADRID_ZONE)
        val today = nowZdt.toLocalDate()
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", AppLang.locale(context))
        val dateLabel = today.format(fmt).replaceFirstChar { it.uppercase() }
        val moon = MainActivityHelper.calculateAccurateMoonData(today, lat, lon)
        val sun = MainActivityHelper.calculateSunTimesStatic(today, lat, lon)
        val window = MainActivityHelper.getLunarPhotoWindow(context)

        val riseAz = if (moon.riseTotalMins >= 0) {
            val z = today.atStartOfDay(MADRID_ZONE).plusMinutes(moon.riseTotalMins.toLong())
            val deg = ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
            " (${AppLang.azimuthToCardinal(deg, context)} $deg°)"
        } else ""
        val setAz = if (moon.setTotalMins >= 0) {
            val z = today.atStartOfDay(MADRID_ZONE).plusMinutes(moon.setTotalMins.toLong())
            val deg = ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
            " (${AppLang.azimuthToCardinal(deg, context)} $deg°)"
        } else ""

        val goodRise = moon.riseTotalMins >= 0 && window.isMoonriseGood(moon.riseTotalMins, sun.sunsetTotalMins)
        val goodSet = moon.setTotalMins >= 0 && window.isMoonsetGood(moon.setTotalMins, sun.sunriseTotalMins)

        return buildString {
            appendLine("🌙 ${AppLang.tr(context, "Luna en", "Moon in")} $city ($dateLabel)")
            appendLine("${moon.phaseEmoji} ${moon.phaseName} (${moon.illumination}%)")
            appendLine("↗ ${AppLang.tr(context, "Salida lunar", "Moonrise")}: ${moon.riseTimeStr}$riseAz")
            appendLine("↘ ${AppLang.tr(context, "Puesta lunar", "Moonset")}: ${moon.setTimeStr}$setAz")
            appendLine("🌅 ${AppLang.tr(context, "Amanecer", "Sunrise")}: ${formatMins(sun.sunriseTotalMins)} · 🌇 ${AppLang.tr(context, "Atardecer", "Sunset")}: ${formatMins(sun.sunsetTotalMins)}")
            if (goodRise || goodSet) {
                appendLine("📷 ${AppLang.tr(context, "¡Hoy en ventana óptima para Foto Luna!", "Today is in an optimal Moon Photo window!")}")
            }
            append("— Minimal Weather Widget")
        }
    }

    private fun findUpcomingDayOfWeek(from: LocalDate, dow: DayOfWeek): LocalDate {
        var d = from
        repeat(7) {
            if (d.dayOfWeek == dow) return d
            d = d.plusDays(1)
        }
        return from
    }

    private fun parseIntSafe(s: String): Int? =
        Regex("-?\\d+").find(s)?.value?.toIntOrNull()

    private fun parseDoubleSafe(s: String): Double =
        s.replace(",", ".").replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: 0.0

    private fun formatMins(totalMins: Int): String {
        if (totalMins < 0) return "--:--"
        return String.format(Locale.US, "%02d:%02d", (totalMins / 60).coerceIn(0, 23), (totalMins % 60).coerceIn(0, 59))
    }

    private fun wmoToEmoji(code: Int): String = when (code) {
        0 -> "☀️"
        1, 2 -> "⛅"
        3 -> "☁️"
        45, 48 -> "🌫️"
        51, 53, 55, 56, 57 -> "🌦️"
        61, 63, 65, 66, 67, 80, 81, 82 -> "🌧️"
        71, 73, 75, 77, 85, 86 -> "❄️"
        95, 96, 99 -> "⛈️"
        else -> "🌤️"
    }
}
