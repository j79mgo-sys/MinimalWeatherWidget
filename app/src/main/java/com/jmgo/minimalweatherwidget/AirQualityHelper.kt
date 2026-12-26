package com.jmgo.minimalweatherwidget

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Calidad del aire (ICA Europeo), calima (polvo sahariano + PM10/PM2.5) y polen
 * usando Open-Meteo Air Quality API (gratuita, sin API key).
 */
object AirQualityHelper {

    private const val PREFS_NAME = "minimal_widget_prefs"
    private const val CACHE_JSON_KEY = "cached_air_quality_json"
    private const val CACHE_META_KEY = "cached_air_quality_meta"
    private const val CACHE_TIME_KEY = "cached_air_quality_time"
    private const val CACHE_TTL_MS = 30L * 60L * 1000L

    data class PollenEntry(
        val name: String,
        val value: Double,
        val level: String,
        val colorHex: String
    )

    data class AirQualityData(
        val europeanAqi: Int,
        val aqiLabel: String,
        val aqiColorHex: String,
        val dust: Double,
        val maxDust24h: Double,
        val dustLabel: String,
        val dustColorHex: String,
        val pm10: Double,
        val pm25: Double,
        val pollens: List<PollenEntry>,
        val hasHighCalimaOrPoorAir: Boolean
    )

    fun fetchAirQuality(context: Context, lat: Double, lon: Double, forceRefresh: Boolean = false): AirQualityData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val metaSig = String.format(Locale.US, "%.2f_%.2f", lat, lon)
        val now = System.currentTimeMillis()

        if (!forceRefresh) {
            val cachedMeta = prefs.getString(CACHE_META_KEY, "")
            val cachedTime = prefs.getLong(CACHE_TIME_KEY, 0L)
            val cachedJson = prefs.getString(CACHE_JSON_KEY, null)
            if (cachedMeta == metaSig && !cachedJson.isNullOrBlank() && (now - cachedTime) < CACHE_TTL_MS) {
                parseAirQualityJson(cachedJson)?.let { return it }
            }
        }

        val url = String.format(
            Locale.US,
            "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f" +
                "&current=european_aqi,pm10,pm2_5,dust,alder_pollen,birch_pollen,grass_pollen,mugwort_pollen,olive_pollen,ragweed_pollen" +
                "&hourly=dust,european_aqi&timezone=auto&forecast_days=2",
            lat, lon
        )

        val resp = httpGet(url)
        if (!resp.isNullOrBlank()) {
            val parsed = parseAirQualityJson(resp)
            if (parsed != null) {
                prefs.edit()
                    .putString(CACHE_JSON_KEY, resp)
                    .putString(CACHE_META_KEY, metaSig)
                    .putLong(CACHE_TIME_KEY, now)
                    .apply()
                return parsed
            }
        }

        val fallbackJson = prefs.getString(CACHE_JSON_KEY, null)
        return if (!fallbackJson.isNullOrBlank()) parseAirQualityJson(fallbackJson) else null
    }

    private fun httpGet(urlStr: String): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6500
                readTimeout = 6500
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader(Charset.forName("UTF-8")).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseAirQualityJson(raw: String): AirQualityData? {
        return try {
            val root = JSONObject(raw)
            val current = root.optJSONObject("current") ?: return null

            val aqi = current.optDouble("european_aqi", Double.NaN).let { if (it.isNaN()) 0 else it.roundToInt() }
            val pm10 = current.optDouble("pm10", 0.0).let { if (it.isNaN()) 0.0 else it }
            val pm25 = current.optDouble("pm2_5", 0.0).let { if (it.isNaN()) 0.0 else it }
            val dust = current.optDouble("dust", 0.0).let { if (it.isNaN()) 0.0 else it }

            var maxDust24h = dust
            val hourly = root.optJSONObject("hourly")
            val dustArr = hourly?.optJSONArray("dust")
            if (dustArr != null) {
                val limit = minOf(24, dustArr.length())
                for (i in 0 until limit) {
                    val v = dustArr.optDouble(i, Double.NaN)
                    if (!v.isNaN() && v > maxDust24h) maxDust24h = v
                }
            }

            val (aqiLabel, aqiColor) = when {
                aqi <= 20 -> "Buena" to "#2F855A"
                aqi <= 40 -> "Razonable" to "#38A169"
                aqi <= 60 -> "Moderada" to "#D69E2E"
                aqi <= 80 -> "Mala" to "#DD6B20"
                aqi <= 100 -> "Muy mala" to "#E53E3E"
                else -> "Extrema" to "#9B2C2C"
            }

            val (dustLabel, dustColor) = when {
                dust < 20.0 -> "Sin calima" to "#2F855A"
                dust < 50.0 -> "Calima ligera" to "#D69E2E"
                dust < 100.0 -> "Calima moderada" to "#DD6B20"
                else -> "Calima intensa" to "#E53E3E"
            }

            val rawPollens = listOf(
                "Olivo" to current.optDouble("olive_pollen", 0.0),
                "Gramíneas" to current.optDouble("grass_pollen", 0.0),
                "Abedul" to current.optDouble("birch_pollen", 0.0),
                "Aliso" to current.optDouble("alder_pollen", 0.0),
                "Artemisa" to current.optDouble("mugwort_pollen", 0.0),
                "Ambrosía" to current.optDouble("ragweed_pollen", 0.0)
            )

            val pollens = rawPollens.mapNotNull { (name, rawVal) ->
                if (rawVal.isNaN() || rawVal < 1.0) return@mapNotNull null
                val (lvl, col) = when {
                    rawVal < 20.0 -> "Bajo" to "#2F855A"
                    rawVal < 80.0 -> "Moderado" to "#D69E2E"
                    else -> "Alto" to "#E53E3E"
                }
                PollenEntry(name, rawVal, lvl, col)
            }.sortedByDescending { it.value }

            AirQualityData(
                europeanAqi = aqi,
                aqiLabel = aqiLabel,
                aqiColorHex = aqiColor,
                dust = dust,
                maxDust24h = maxDust24h,
                dustLabel = dustLabel,
                dustColorHex = dustColor,
                pm10 = pm10,
                pm25 = pm25,
                pollens = pollens,
                hasHighCalimaOrPoorAir = (aqi > 60 || dust >= 50.0)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Nivel semáforo para la ficha:
     *  0 = Verde (aire correcto), 1 = Amarillo (aviso moderado), 2 = Rojo (aviso importante).
     */
    fun getSeverityLevel(data: AirQualityData?): Int {
        if (data == null) return 0
        val hasHighPollen = data.pollens.any { it.value >= 80.0 }
        val hasModPollen = data.pollens.any { it.value >= 20.0 }
        return when {
            data.europeanAqi > 60 || data.dust >= 100.0 || hasHighPollen -> 2
            data.europeanAqi > 40 || data.dust >= 20.0 || hasModPollen -> 1
            else -> 0
        }
    }

    /**
     * Construye la ficha plegable "🌫️ Aire, Calima y Polen" con dimensiones y código
     * de colores semáforo idénticos al resto de fichas (verde/amarillo/rojo).
     */
    fun createCollapsibleCard(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        lat: Double,
        lon: Double,
        scope: CoroutineScope,
        onSeverityChanged: ((Int) -> Unit)? = null
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prefKey = "card_open_air_quality"
        var isOpen = prefs.getBoolean(prefKey, false)
        var loadedOnce = false

        val cardBg = GradientDrawable().apply {
            setColor(palette.greenBg)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), palette.greenBorder)
        }

        val cardContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBg
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(5), 0, dp(5))
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            isClickable = true
            isFocusable = true
        }

        val baseTitle = AppLang.tr(context, "🌫️ Aire, Calima y Polen", "🌫️ Air Quality, Dust & Pollen")
        val titleView = TextView(context).apply {
            text = baseTitle
            textSize = 15.5f
            setTextColor(palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val arrowView = TextView(context).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(palette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        }

        headerRow.addView(titleView)
        headerRow.addView(arrowView)
        cardContainer.addView(headerRow)

        val bodyLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isOpen) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        cardContainer.addView(bodyLayout)

        fun applySeverityStyling(data: AirQualityData?) {
            val sev = getSeverityLevel(data)
            when (sev) {
                2 -> {
                    cardBg.setColor(palette.redBg)
                    cardBg.setStroke(dp(1), palette.redBorder)
                }
                1 -> {
                    cardBg.setColor(palette.amberBg)
                    cardBg.setStroke(dp(1), palette.amberBorder)
                }
                else -> {
                    cardBg.setColor(palette.greenBg)
                    cardBg.setStroke(dp(1), palette.greenBorder)
                }
            }
            titleView.text = when {
                data == null -> baseTitle
                data.dust >= 50.0 -> "$baseTitle • ${data.dustLabel}"
                data.europeanAqi > 60 -> "$baseTitle • ${AppLang.tr(context, "ICA", "AQI")} ${data.aqiLabel}"
                data.pollens.any { it.value >= 80.0 } -> "$baseTitle • ${AppLang.tr(context, "Polen alto", "High pollen")}"
                sev == 1 && data.dust >= 20.0 -> "$baseTitle • ${data.dustLabel}"
                sev == 1 && data.europeanAqi > 40 -> "$baseTitle • ${AppLang.tr(context, "ICA", "AQI")} ${data.aqiLabel}"
                sev == 1 && data.pollens.any { it.value >= 20.0 } -> "$baseTitle • ${AppLang.tr(context, "Polen moderado", "Moderate pollen")}"
                else -> baseTitle
            }
            onSeverityChanged?.invoke(sev)
        }

        fun renderData(data: AirQualityData?) {
            bodyLayout.removeAllViews()
            if (data == null) {
                val tvErr = TextView(context).apply {
                    text = "No se pudieron cargar los datos de calidad del aire."
                    textSize = 12.5f
                    setTextColor(palette.textMuted)
                }
                bodyLayout.addView(tvErr)
                return
            }

            // Fila 1: ICA + Calima + Botón refresco
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(8))
            }

            fun makeMetricPill(title: String, mainVal: String, subVal: String, badgeHex: String): LinearLayout {
                return LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(palette.cardBg)
                        cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), palette.cardBorder)
                    }
                    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    lp.setMargins(0, 0, dp(6), 0)
                    layoutParams = lp

                    addView(TextView(context).apply {
                        text = title
                        textSize = 11f
                        setTextColor(palette.textMuted)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    addView(TextView(context).apply {
                        text = mainVal
                        textSize = 14f
                        setTextColor(Color.parseColor(badgeHex))
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, dp(2), 0, dp(1))
                    })
                    addView(TextView(context).apply {
                        text = subVal
                        textSize = 11f
                        setTextColor(palette.textSecondary)
                    })
                }
            }

            topRow.addView(
                makeMetricPill(
                    "ICA Europeo",
                    "${data.europeanAqi} · ${data.aqiLabel}",
                    String.format(Locale.US, "PM10: %.0f · PM2.5: %.0f", data.pm10, data.pm25),
                    data.aqiColorHex
                )
            )
            topRow.addView(
                makeMetricPill(
                    "Calima (Polvo)",
                    data.dustLabel,
                    String.format(Locale.US, "Ahora %.0f · Máx %.0f µg/m³", data.dust, data.maxDust24h),
                    data.dustColorHex
                )
            )
            bodyLayout.addView(topRow)

            // Sección Polen
            val pollenTitle = TextView(context).apply {
                text = "🌼 Niveles de polen"
                textSize = 12.5f
                setTextColor(palette.textPrimary)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(2), 0, dp(4))
            }
            bodyLayout.addView(pollenTitle)

            if (data.pollens.isEmpty()) {
                bodyLayout.addView(TextView(context).apply {
                    text = "Sin concentraciones relevantes de polen hoy."
                    textSize = 12f
                    setTextColor(palette.textMuted)
                })
            } else {
                for (p in data.pollens) {
                    val pRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(4), dp(8), dp(4))
                        val lp = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        lp.setMargins(0, 0, 0, dp(4))
                        layoutParams = lp
                        background = GradientDrawable().apply {
                            setColor(palette.cardBg)
                            cornerRadius = dp(8).toFloat()
                        }
                    }
                    pRow.addView(TextView(context).apply {
                        text = p.name
                        textSize = 12.5f
                        setTextColor(palette.textPrimary)
                        typeface = Typeface.DEFAULT_BOLD
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    pRow.addView(TextView(context).apply {
                        text = String.format(Locale.US, "%s (%.0f gr/m³)", p.level, p.value)
                        textSize = 12f
                        setTextColor(Color.parseColor(p.colorHex))
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    bodyLayout.addView(pRow)
                }
            }

            // Pie discreto con actualización
            val footerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            footerRow.addView(TextView(context).apply {
                text = "Fuente: Open-Meteo Air Quality (CAMS)"
                textSize = 10.5f
                setTextColor(palette.textMuted)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val btnRefresh = TextView(context).apply {
                text = "🔄 Actualizar"
                textSize = 11.5f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(2), dp(4), dp(2))
                isClickable = true
                isFocusable = true
            }
            footerRow.addView(btnRefresh)
            bodyLayout.addView(footerRow)

            btnRefresh.setOnClickListener {
                bodyLayout.removeAllViews()
                bodyLayout.addView(TextView(context).apply {
                    text = "⏳ Actualizando calidad del aire..."
                    textSize = 12.5f
                    setTextColor(palette.textMuted)
                })
                scope.launch(Dispatchers.IO) {
                    val fresh = fetchAirQuality(context, lat, lon, forceRefresh = true)
                    withContext(Dispatchers.Main) {
                        applySeverityStyling(fresh)
                        renderData(fresh)
                    }
                }
            }
        }

        fun loadIfNeeded() {
            if (loadedOnce) return
            loadedOnce = true
            bodyLayout.removeAllViews()
            bodyLayout.addView(TextView(context).apply {
                text = "⏳ Consultando calidad del aire, calima y polen..."
                textSize = 12.5f
                setTextColor(palette.textMuted)
            })
            scope.launch(Dispatchers.IO) {
                val res = fetchAirQuality(context, lat, lon, forceRefresh = false)
                withContext(Dispatchers.Main) {
                    applySeverityStyling(res)
                    renderData(res)
                }
            }
        }

        if (isOpen) {
            loadIfNeeded()
        } else {
            // Cargar y renderizar en segundo plano para actualizar el semáforo y tener la ficha lista al abrirla
            loadedOnce = true
            bodyLayout.removeAllViews()
            bodyLayout.addView(TextView(context).apply {
                text = "⏳ Consultando calidad del aire, calima y polen..."
                textSize = 12.5f
                setTextColor(palette.textMuted)
            })
            scope.launch(Dispatchers.IO) {
                val res = fetchAirQuality(context, lat, lon, forceRefresh = false)
                withContext(Dispatchers.Main) {
                    applySeverityStyling(res)
                    renderData(res)
                }
            }
        }

        headerRow.setOnClickListener {
            isOpen = !isOpen
            bodyLayout.visibility = if (isOpen) View.VISIBLE else View.GONE
            arrowView.text = if (isOpen) "▼" else "▶"
            prefs.edit().putBoolean(prefKey, isOpen).apply()
            if (isOpen) loadIfNeeded()
        }

        return cardContainer
    }
}
