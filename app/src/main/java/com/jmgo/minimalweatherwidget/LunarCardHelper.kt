package com.jmgo.minimalweatherwidget

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tarjeta plegable «🌙 Luna»:
 *  - Disco lunar realista con el % exacto de iluminación y orientación creciente/menguante
 *  - Azimut actual, elevación actual y fase lunar
 *  - Gráfico de arco de elevación lunar con la Luna posicionada en tiempo real
 *  - Medidor visual «de un vistazo» respecto a la ventana configurada de Foto Luna
 *    + cuenta atrás a la próxima ventana óptima (escaneo de 30 días)
 */
object LunarCardHelper {

    private val MADRID_ZONE: ZoneId = ZoneId.of("Europe/Madrid")
    private val ES_LOCALE: Locale = Locale("es", "ES")

    data class ArcPoint(
        val epochSec: Long,
        val altDeg: Double,
        val azDeg: Double
    )

    data class ArcEvent(
        val epochSec: Long,
        val altDeg: Double,
        val azDeg: Double,
        val timeLabel: String
    )

    data class MoonArcData(
        val points: List<ArcPoint>,
        val startSec: Long,
        val endSec: Long,
        val nowSec: Long,
        val nowAltDeg: Double,
        val nowAzDeg: Double,
        val riseEvent: ArcEvent?,
        val setEvent: ArcEvent?,
        val peakEvent: ArcEvent?
    )

    data class WindowEventEval(
        val isRise: Boolean,
        val moonTimeStr: String,
        val sunTimeStr: String,
        val moonMins: Int,
        val sunMins: Int,
        val diffMins: Int,          // moonMins - sunMins normalizado a [-720, +720]
        val beforeMarginMins: Int,
        val afterMarginMins: Int,
        val distanceOutsideMins: Int, // 0 si está dentro de [-before, +after]
        val isInside: Boolean,
        val isAvailable: Boolean,
        val cloudCover: Int,        // -1 si no disponible
        val moonAzDeg: Int
    )

    data class NextOptimalWindow(
        val daysAhead: Int,
        val date: LocalDate,
        val isRise: Boolean,
        val moonTimeStr: String,
        val sunTimeStr: String,
        val diffMins: Int,
        val illumination: Int,
        val phaseEmoji: String,
        val minutesUntilEvent: Int // >=0 si es hoy y aún no ha pasado
    )

    fun createCollapsibleCard(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        lat: Double,
        lon: Double,
        hourlyItems: List<MainActivity.TimelineItem>
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val prefKey = "card_open_moon"
        var isOpen = prefs.getBoolean(prefKey, false)

        val nowZdt = ZonedDateTime.now(MADRID_ZONE)
        val today = nowZdt.toLocalDate()
        val (_, nowAz) = MainActivityHelper.getMoonAltAz(nowZdt, lat, lon)
        val (illumNow, phaseAngleNow) = MainActivityHelper.getMoonIlluminationAndPhase(nowZdt)
        val todayMoon = MainActivityHelper.calculateAccurateMoonData(today, lat, lon)
        val todaySun = MainActivityHelper.calculateSunTimesStatic(today, lat, lon)
        val window = MainActivityHelper.getLunarPhotoWindow(context)
        val arcData = computeMoonArc(nowZdt, lat, lon)

        val nowAzInt = ((nowAz.roundToInt() % 360) + 360) % 360
        val nowAzLabel = MainActivityHelper.azimuthToCardinal(nowAzInt)

        // Evaluar los 2 eventos de hoy (Salida lunar vs Atardecer y Puesta lunar vs Amanecer)
        val todayIso = today.toString()
        val riseCloud = if (todayMoon.riseTotalMins >= 0) findCloudCover(hourlyItems, todayIso, todayMoon.riseHour) else -1
        val setCloud = if (todayMoon.setTotalMins >= 0) findCloudCover(hourlyItems, todayIso, todayMoon.setHour) else -1

        val riseAz = if (todayMoon.riseTotalMins >= 0) {
            val z = today.atStartOfDay(MADRID_ZONE).plusMinutes(todayMoon.riseTotalMins.toLong())
            ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
        } else 90
        val setAz = if (todayMoon.setTotalMins >= 0) {
            val z = today.atStartOfDay(MADRID_ZONE).plusMinutes(todayMoon.setTotalMins.toLong())
            ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
        } else 270

        val riseEval = evaluateWindowEvent(
            isRise = true,
            moonMins = todayMoon.riseTotalMins,
            moonTimeStr = todayMoon.riseTimeStr,
            sunMins = todaySun.sunsetTotalMins,
            sunTimeStr = formatMins(todaySun.sunsetTotalMins),
            beforeMins = window.sunsetBeforeMins,
            afterMins = window.sunsetAfterMins,
            cloudCover = riseCloud,
            moonAzDeg = riseAz
        )
        val setEval = evaluateWindowEvent(
            isRise = false,
            moonMins = todayMoon.setTotalMins,
            moonTimeStr = todayMoon.setTimeStr,
            sunMins = todaySun.sunriseTotalMins,
            sunTimeStr = formatMins(todaySun.sunriseTotalMins),
            beforeMins = window.sunriseBeforeMins,
            afterMins = window.sunriseAfterMins,
            cloudCover = setCloud,
            moonAzDeg = setAz
        )

        val nextOptimal = findNextOptimalWindow(today, nowZdt, lat, lon, window)

        // Tarjeta Luna en blanco/neutro unificada en dimensiones y cabecera con el resto de fichas
        val cardBgColor = palette.cardBg
        val cardStrokeColor = palette.cardBorder

        val cardContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(cardBgColor)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), cardStrokeColor)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(5), 0, dp(5))
            }
        }

        // Cabecera plegable con altura y alineación idéntica al resto de fichas
        val headerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            isClickable = true
            isFocusable = true
        }

        val headerBadge = when {
            riseEval.isInside || setEval.isInside -> "📷 En ventana"
            nextOptimal != null && nextOptimal.daysAhead == 1 -> "📷 Mañana"
            else -> "$illumNow% · $nowAzLabel"
        }

        val tvTitle = TextView(context).apply {
            text = "🌙 Luna"
            textSize = 15.5f
            setTextColor(palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }

        val btnFullscreen = TextView(context).apply {
            text = "⛶"
            contentDescription = "Pantalla completa"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentBlue)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                setColor(palette.accentBlueBg)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), palette.accentBlueBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val headerSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1.0f)
        }

        val tvHeaderPreview = TextView(context).apply {
            text = headerBadge
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(
                if (riseEval.isInside || setEval.isInside) palette.greenText
                else palette.textMuted
            )
            setPadding(dp(6), dp(1), dp(6), dp(1))
            if (riseEval.isInside || setEval.isInside) {
                background = GradientDrawable().apply {
                    setColor(palette.greenBg)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), palette.greenBorder)
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }

        val tvArrow = TextView(context).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(palette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        }

        headerLayout.addView(tvTitle)
        headerLayout.addView(btnFullscreen)
        headerLayout.addView(headerSpacer)
        headerLayout.addView(tvHeaderPreview)
        headerLayout.addView(tvArrow)
        cardContainer.addView(headerLayout)

        // Cuerpo desplegable compacto
        val body = buildMoonBodyContent(
            context = context,
            palette = palette,
            lat = lat,
            lon = lon,
            arcData = arcData,
            illumNow = illumNow,
            phaseAngleNow = phaseAngleNow,
            nowAzLabel = nowAzLabel,
            window = window,
            riseEval = riseEval,
            setEval = setEval,
            nextOptimal = nextOptimal,
            isFullscreen = false
        ).apply {
            visibility = if (isOpen) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        cardContainer.addView(body)

        btnFullscreen.setOnClickListener {
            showMoonFullscreenDialog(
                context = context,
                palette = palette,
                headerBadge = headerBadge,
                isInWindow = riseEval.isInside || setEval.isInside,
                lat = lat,
                lon = lon,
                arcData = arcData,
                illumNow = illumNow,
                phaseAngleNow = phaseAngleNow,
                nowAzLabel = nowAzLabel,
                window = window,
                riseEval = riseEval,
                setEval = setEval,
                nextOptimal = nextOptimal
            )
        }

        headerLayout.setOnClickListener {
            isOpen = !isOpen
            prefs.edit().putBoolean(prefKey, isOpen).apply()
            body.visibility = if (isOpen) View.VISIBLE else View.GONE
            tvArrow.text = if (isOpen) "▼" else "▶"
        }

        return cardContainer
    }

    private fun buildMoonBodyContent(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        lat: Double,
        lon: Double,
        arcData: MoonArcData,
        illumNow: Int,
        phaseAngleNow: Double,
        nowAzLabel: String,
        window: MainActivityHelper.LunarPhotoWindow,
        riseEval: WindowEventEval,
        setEval: WindowEventEval,
        nextOptimal: NextOptimalWindow?,
        isFullscreen: Boolean
    ): LinearLayout {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val innerBoxBg = palette.surfaceMuted
        val innerBoxBorder = palette.cardBorder

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // ============================================================
        // BLOQUE 1: Elevación + Brújula en vivo (compacto)
        // ============================================================
        val arcContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(innerBoxBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), innerBoxBorder)
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val arcHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
        }
        arcHeaderRow.addView(TextView(context).apply {
            text = "📈 Elevación"
            textSize = 18.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                marginEnd = dp(8)
            }
        })
        arcHeaderRow.addView(
            MoonPhaseDiscView(
                context = context,
                illuminationPct = illumNow,
                phaseAngleDeg = phaseAngleNow,
                isSouthernHemisphere = lat < 0.0,
                isDark = palette.isDark
            ).apply {
                val discSize = if (isFullscreen) dp(44) else dp(38)
                layoutParams = LinearLayout.LayoutParams(discSize, discSize)
            }
        )
        arcContainer.addView(arcHeaderRow)

        val arcView = MoonElevationArcView(
            context = context,
            arcData = arcData,
            phaseAngleDeg = phaseAngleNow,
            isSouthernHemisphere = lat < 0.0,
            palette = palette
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (isFullscreen) dp(216) else dp(188)
            )
        }
        arcContainer.addView(arcView)

        // Separador sutil entre elevación y brújula lunar
        arcContainer.addView(View(context).apply {
            setBackgroundColor(innerBoxBorder)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(6)
            }
        })

        // Pill de puntería en vivo (brújula siempre activa)
        val tvAimStatus = TextView(context).apply {
            text = "🧭 Activando brújula en vivo..."
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentBlue)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(palette.accentBlueBg)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), palette.accentBlueBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(2)
            }
        }
        arcContainer.addView(tvAimStatus)

        fun updateAimPill(headingDeg: Float?, sensorAvailable: Boolean) {
            val bg = tvAimStatus.background as? GradientDrawable
            if (!sensorAvailable) {
                tvAimStatus.text = "🧭 Sin sensor magnético en este dispositivo (Norte arriba)"
                tvAimStatus.setTextColor(palette.textMuted)
                bg?.setColor(palette.surfaceMuted)
                bg?.setStroke(dp(1), palette.cardBorder)
                return
            }
            if (headingDeg == null) {
                tvAimStatus.text = "🧭 Calibrando brújula... mueve suavemente el móvil"
                tvAimStatus.setTextColor(palette.accentBlue)
                bg?.setColor(palette.accentBlueBg)
                bg?.setStroke(dp(1), palette.accentBlueBorder)
                return
            }

            val hInt = ((headingDeg.roundToInt() % 360) + 360) % 360
            val hLabel = MainActivityHelper.azimuthToCardinal(hInt)
            val riseEv = arcData.riseEvent
            val riseDelta = riseEv?.let { angularDistanceDeg(headingDeg.toDouble(), it.azDeg) }
            val moonDelta = angularDistanceDeg(headingDeg.toDouble(), arcData.nowAzDeg)

            when {
                riseEv != null && riseDelta != null && riseDelta <= 8.0 -> {
                    val rAzInt = ((riseEv.azDeg.roundToInt() % 360) + 360) % 360
                    tvAimStatus.text = "🎯 ¡Apuntas a la salida lunar! (${MainActivityHelper.azimuthToCardinal(rAzInt)} · ${riseEv.timeLabel})"
                    tvAimStatus.setTextColor(palette.greenText)
                    bg?.setColor(palette.greenBg)
                    bg?.setStroke(dp(1), palette.greenBorder)
                }
                arcData.nowAltDeg >= 0.0 && moonDelta <= 8.0 -> {
                    tvAimStatus.text = "🎯 ¡Apuntas a la Luna! ($nowAzLabel)"
                    tvAimStatus.setTextColor(palette.amberText)
                    bg?.setColor(palette.amberBg)
                    bg?.setStroke(dp(1), palette.amberBorder)
                }
                riseEv != null -> {
                    tvAimStatus.text = "📱 Apuntas: $hLabel · Gira hacia ↗ Salida (${riseEv.timeLabel})"
                    tvAimStatus.setTextColor(palette.accentBlue)
                    bg?.setColor(palette.accentBlueBg)
                    bg?.setStroke(dp(1), palette.accentBlueBorder)
                }
                else -> {
                    tvAimStatus.text = "📱 Apuntas: $hLabel"
                    tvAimStatus.setTextColor(palette.accentBlue)
                    bg?.setColor(palette.accentBlueBg)
                    bg?.setStroke(dp(1), palette.accentBlueBorder)
                }
            }
        }

        // Brújula lunar siempre en vivo (sin botón de fijar y sin líneas duplicadas debajo)
        val compassView = MoonCompassView(
            context = context,
            arcData = arcData,
            lat = lat,
            lon = lon,
            illuminationPct = illumNow,
            phaseAngleDeg = phaseAngleNow,
            isSouthernHemisphere = lat < 0.0,
            palette = palette,
            onHeadingChanged = { hDeg, available ->
                updateAimPill(hDeg, available)
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (isFullscreen) dp(276) else dp(218)
            )
        }
        arcContainer.addView(compassView)
        if (!compassView.hasCompassSensor) {
            updateAimPill(null, sensorAvailable = false)
        }

        // Botón compacto para ver la guía de calibración de la brújula
        val btnCalibrate = TextView(context).apply {
            text = "♾️ Calibrar brújula"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentBlue)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(palette.cardBg)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), palette.cardBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(2)
            }
            setOnClickListener {
                showCompassCalibrationDialog(context, palette)
            }
        }
        arcContainer.addView(btnCalibrate)

        body.addView(arcContainer)

        // ============================================================
        // BLOQUE 2: Ventana Foto Luna (compacta)
        // ============================================================
        val photoBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(innerBoxBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), innerBoxBorder)
            }
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }

        val photoHeaderCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        photoHeaderCol.addView(TextView(context).apply {
            text = "📷 Ventana Foto Luna"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
        })
        photoHeaderCol.addView(TextView(context).apply {
            text = "Margen: 🌅 -${fmtHours(window.sunriseBeforeMins)}/+${fmtHours(window.sunriseAfterMins)}  ·  🌇 -${fmtHours(window.sunsetBeforeMins)}/+${fmtHours(window.sunsetAfterMins)}"
            textSize = 11f
            setTextColor(palette.textMuted)
            setPadding(0, dp(2), 0, 0)
        })
        photoBox.addView(photoHeaderCol)
        photoBox.addView(buildPhotoVerdictBanner(context, palette, riseEval, setEval, nextOptimal))

        body.addView(photoBox)
        return body
    }

    private fun showMoonFullscreenDialog(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        headerBadge: String,
        isInWindow: Boolean,
        lat: Double,
        lon: Double,
        arcData: MoonArcData,
        illumNow: Int,
        phaseAngleNow: Double,
        nowAzLabel: String,
        window: MainActivityHelper.LunarPhotoWindow,
        riseEval: WindowEventEval,
        setEval: WindowEventEval,
        nextOptimal: NextOptimalWindow?
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val dialog = Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.screenBg)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                dp(12) + sys.left,
                dp(12) + sys.top,
                dp(12) + sys.right,
                dp(12) + sys.bottom
            )
            insets
        }

        // Cabecera fija de pantalla completa
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(10))
        }
        topBar.addView(TextView(context).apply {
            text = "🌙 Luna"
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        })
        topBar.addView(TextView(context).apply {
            text = headerBadge
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isInWindow) palette.greenText else palette.textMuted)
            setPadding(dp(7), dp(2), dp(7), dp(2))
            if (isInWindow) {
                background = GradientDrawable().apply {
                    setColor(palette.greenBg)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), palette.greenBorder)
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        topBar.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1.0f)
        })
        topBar.addView(TextView(context).apply {
            text = "✕ Cerrar"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(palette.cardBg)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), palette.cardBorder)
            }
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(topBar)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1.0f
            )
        }
        val content = buildMoonBodyContent(
            context = context,
            palette = palette,
            lat = lat,
            lon = lon,
            arcData = arcData,
            illumNow = illumNow,
            phaseAngleNow = phaseAngleNow,
            nowAzLabel = nowAzLabel,
            window = window,
            riseEval = riseEval,
            setEval = setEval,
            nextOptimal = nextOptimal,
            isFullscreen = true
        )
        scroll.addView(content)
        root.addView(scroll)

        dialog.setContentView(root)
        dialog.window?.setLayout(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        )
        dialog.show()
    }

    private fun showCompassCalibrationDialog(
        context: Context,
        palette: AppThemeHelper.AppPalette
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.cardBg)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), palette.cardBorder)
            }
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        card.addView(TextView(context).apply {
            text = "♾️ Cómo calibrar la brújula"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, 0, 0, dp(8))
        })

        // Ilustración del movimiento en forma de 8 (∞)
        card.addView(CompassCalibrationDiagramView(context, palette).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(96)
            ).apply { bottomMargin = dp(10) }
        })

        val steps = listOf(
            "1. Traza un ocho en el aire (∞)" to "Sujeta el móvil frente a ti y muévelo despacio dibujando un ocho tumbado (∞) unas 2 o 3 veces seguidas.",
            "2. Gira la muñeca en los 3 ejes" to "Mientras haces el ocho, inclina el teléfono hacia delante y atrás y gíralo suavemente a ambos lados para recalibrar el magnetómetro.",
            "3. Evita interferencias magnéticas" to "Aléjate de fundas con imán, soportes metálicos, altavoces o cables eléctricos mientras apuntas al horizonte."
        )
        for ((title, desc) in steps) {
            val stepBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(palette.surfaceMuted)
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), palette.cardBorder)
                }
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) }
            }
            stepBox.addView(TextView(context).apply {
                text = title
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
            })
            stepBox.addView(TextView(context).apply {
                text = desc
                textSize = 12.5f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(2), 0, 0)
            })
            card.addView(stepBox)
        }

        val btnOk = TextView(context).apply {
            text = "Entendido"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(palette.accentBlue)
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            setOnClickListener { dialog.dismiss() }
        }
        card.addView(btnOk)

        dialog.setContentView(card)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels * 0.90f).roundToInt(),
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        dialog.show()
    }

    private fun buildPhotoVerdictBanner(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        riseEval: WindowEventEval,
        setEval: WindowEventEval,
        nextOptimal: NextOptimalWindow?
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val closest = listOf(riseEval, setEval)
            .filter { it.isAvailable }
            .minByOrNull { it.distanceOutsideMins }

        val isInsideToday = closest != null && closest.isInside
        val isCloseToday = closest != null && !closest.isInside && closest.distanceOutsideMins <= 90

        val bgColor = when {
            isInsideToday -> palette.greenBg
            isCloseToday -> palette.amberBg
            else -> palette.accentBlueBg
        }
        val borderColor = when {
            isInsideToday -> palette.greenBorder
            isCloseToday -> palette.amberBorder
            else -> palette.accentBlueBorder
        }
        val titleColor = when {
            isInsideToday -> palette.greenText
            isCloseToday -> palette.amberText
            else -> palette.accentBlue
        }

        val banner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), borderColor)
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        if (closest != null && closest.isInside) {
            val countdownPart = if (nextOptimal != null && nextOptimal.daysAhead == 0 && nextOptimal.minutesUntilEvent > 0) {
                " · En ${formatDuration(nextOptimal.minutesUntilEvent)}"
            } else ""
            banner.addView(TextView(context).apply {
                text = "✅ ¡En ventana hoy!$countdownPart"
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(titleColor)
            })
            val evIcon = if (closest.isRise) "🌇 Salida lunar" else "🌅 Puesta lunar"
            val sunName = if (closest.isRise) "atardecer" else "amanecer"
            banner.addView(TextView(context).apply {
                text = "$evIcon ${closest.moonTimeStr} (${formatSignedOffset(closest.diffMins)} vs $sunName)"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, dp(5), 0, 0)
            })
            val cloudText = when {
                closest.cloudCover in 0..34 -> "☀️ ${closest.cloudCover}% nubes (cielo despejado)"
                closest.cloudCover in 35..64 -> "⛅ ${closest.cloudCover}% nubes (aprovechable)"
                closest.cloudCover >= 65 -> "☁️ ${closest.cloudCover}% nubes (muy nuboso)"
                else -> ""
            }
            if (cloudText.isNotEmpty()) {
                banner.addView(TextView(context).apply {
                    text = cloudText
                    textSize = 13.5f
                    setTextColor(palette.textSecondary)
                    setPadding(0, dp(4), 0, 0)
                })
            }
        } else if (nextOptimal != null) {
            val whenHeadline = when (nextOptimal.daysAhead) {
                0 -> "📅 Próxima ventana: Hoy"
                1 -> "📅 Próxima ventana: Mañana"
                else -> "📅 Próxima ventana: En ${nextOptimal.daysAhead} días"
            }
            banner.addView(TextView(context).apply {
                text = whenHeadline
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(titleColor)
            })

            val fmt = DateTimeFormatter.ofPattern("EEE d MMM", ES_LOCALE)
            val dateStr = nextOptimal.date.format(fmt).replaceFirstChar { it.uppercase() }
            banner.addView(TextView(context).apply {
                text = "📆 $dateStr  ·  ${nextOptimal.phaseEmoji} ${nextOptimal.illumination}%"
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, dp(6), 0, 0)
            })

            val evIcon = if (nextOptimal.isRise) "🌇 Salida" else "🌅 Puesta"
            val sunName = if (nextOptimal.isRise) "atardecer" else "amanecer"
            banner.addView(TextView(context).apply {
                text = "$evIcon ${nextOptimal.moonTimeStr} (${formatSignedOffset(nextOptimal.diffMins)} vs $sunName)"
                textSize = 14f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(4), 0, 0)
            })
        } else {
            banner.addView(TextView(context).apply {
                text = "📅 Sin ventana en los próximos 30 días"
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(titleColor)
            })
            banner.addView(TextView(context).apply {
                text = "Puedes ampliar el margen en ⚙️ Ajustes."
                textSize = 13.5f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(4), 0, 0)
            })
        }

        return banner
    }

    // =========================================================================
    // CÁLCULO DEL ARCO LUNAR Y EVENTOS
    // =========================================================================
    private fun computeMoonArc(nowZdt: ZonedDateTime, lat: Double, lon: Double): MoonArcData {
        val nowSec = nowZdt.toEpochSecond()
        val (nowAlt, nowAz) = MainActivityHelper.getMoonAltAz(nowZdt, lat, lon)

        // Muestreamos desde now - 16h hasta now + 26h cada 10 minutos
        val stepSec = 600L
        val scanStart = nowSec - 16L * 3600L
        val scanEnd = nowSec + 26L * 3600L

        val rises = mutableListOf<ArcEvent>()
        val sets = mutableListOf<ArcEvent>()

        var prevSec = scanStart
        var prevAlt = MainActivityHelper.getMoonAltAz(Instant.ofEpochSecond(prevSec).atZone(MADRID_ZONE), lat, lon).first
        var t = scanStart + stepSec
        while (t <= scanEnd) {
            val (alt, az) = MainActivityHelper.getMoonAltAz(Instant.ofEpochSecond(t).atZone(MADRID_ZONE), lat, lon)
            if (prevAlt <= 0.0 && alt > 0.0) {
                val frac = if (abs(alt - prevAlt) > 1e-6) (-prevAlt / (alt - prevAlt)).coerceIn(0.0, 1.0) else 0.5
                val crossSec = prevSec + (frac * stepSec).toLong()
                val z = Instant.ofEpochSecond(crossSec).atZone(MADRID_ZONE)
                val (cAlt, cAz) = MainActivityHelper.getMoonAltAz(z, lat, lon)
                rises.add(ArcEvent(crossSec, cAlt, cAz, formatTime(z)))
            } else if (prevAlt >= 0.0 && alt < 0.0) {
                val frac = if (abs(prevAlt - alt) > 1e-6) (prevAlt / (prevAlt - alt)).coerceIn(0.0, 1.0) else 0.5
                val crossSec = prevSec + (frac * stepSec).toLong()
                val z = Instant.ofEpochSecond(crossSec).atZone(MADRID_ZONE)
                val (cAlt, cAz) = MainActivityHelper.getMoonAltAz(z, lat, lon)
                sets.add(ArcEvent(crossSec, cAlt, cAz, formatTime(z)))
            }
            prevSec = t
            prevAlt = alt
            t += stepSec
        }

        // Elegimos el tramo que muestre un arco completo y contenga SIEMPRE el momento actual (nowSec)
        val selectedRise: ArcEvent?
        val selectedSet: ArcEvent?
        var spanStart: Long
        var spanEnd: Long

        if (nowAlt >= 0.0) {
            selectedRise = rises.lastOrNull { it.epochSec <= nowSec }
            selectedSet = sets.firstOrNull { it.epochSec >= nowSec }
            if (selectedRise != null && selectedSet != null && selectedSet.epochSec > selectedRise.epochSec) {
                val pad = ((selectedSet.epochSec - selectedRise.epochSec) * 0.14).toLong().coerceIn(3600L, 7200L)
                spanStart = selectedRise.epochSec - pad
                spanEnd = selectedSet.epochSec + pad
            } else {
                spanStart = nowSec - 10L * 3600L
                spanEnd = nowSec + 10L * 3600L
            }
        } else {
            // Luna bajo el horizonte: mostramos "ahora" a la izquierda + el próximo arco completo
            selectedRise = rises.firstOrNull { it.epochSec > nowSec }
            selectedSet = if (selectedRise != null) sets.firstOrNull { it.epochSec > selectedRise.epochSec } else null
            if (selectedRise != null && selectedSet != null) {
                spanStart = min(nowSec - 3600L, selectedRise.epochSec - 5400L)
                spanEnd = selectedSet.epochSec + 3600L
                // Evitamos tramos excesivamente anchos (>26h)
                if (spanEnd - spanStart > 26L * 3600L) {
                    spanStart = nowSec - 1800L
                    spanEnd = min(spanEnd, spanStart + 25L * 3600L)
                }
            } else {
                spanStart = nowSec - 12L * 3600L
                spanEnd = nowSec + 12L * 3600L
            }
        }

        // Muestreamos 72 puntos uniformes en el tramo para una curva suave
        val sampleCount = 72
        val points = ArrayList<ArcPoint>(sampleCount + 1)
        var peakPoint: ArcPoint? = null
        for (i in 0..sampleCount) {
            val sec = spanStart + ((spanEnd - spanStart) * i) / sampleCount
            val z = Instant.ofEpochSecond(sec).atZone(MADRID_ZONE)
            val (alt, az) = MainActivityHelper.getMoonAltAz(z, lat, lon)
            val p = ArcPoint(sec, alt, az)
            points.add(p)
            if (alt > 0.0 && (peakPoint == null || alt > peakPoint.altDeg)) {
                peakPoint = p
            }
        }

        val peakEvent = peakPoint?.let {
            val z = Instant.ofEpochSecond(it.epochSec).atZone(MADRID_ZONE)
            ArcEvent(it.epochSec, it.altDeg, it.azDeg, formatTime(z))
        }

        return MoonArcData(
            points = points,
            startSec = spanStart,
            endSec = spanEnd,
            nowSec = nowSec,
            nowAltDeg = nowAlt,
            nowAzDeg = nowAz,
            riseEvent = selectedRise?.takeIf { it.epochSec in spanStart..spanEnd },
            setEvent = selectedSet?.takeIf { it.epochSec in spanStart..spanEnd },
            peakEvent = peakEvent
        )
    }

    // =========================================================================
    // EVALUACIÓN DE VENTANA FOTO LUNA + ESCANEO 30 DÍAS
    // =========================================================================
    private fun evaluateWindowEvent(
        isRise: Boolean,
        moonMins: Int,
        moonTimeStr: String,
        sunMins: Int,
        sunTimeStr: String,
        beforeMins: Int,
        afterMins: Int,
        cloudCover: Int,
        moonAzDeg: Int
    ): WindowEventEval {
        if (moonMins < 0) {
            return WindowEventEval(
                isRise = isRise,
                moonTimeStr = "--:--",
                sunTimeStr = sunTimeStr,
                moonMins = -1,
                sunMins = sunMins,
                diffMins = 0,
                beforeMarginMins = beforeMins,
                afterMarginMins = afterMins,
                distanceOutsideMins = Int.MAX_VALUE,
                isInside = false,
                isAvailable = false,
                cloudCover = -1,
                moonAzDeg = moonAzDeg
            )
        }
        val diff = normalizeDiffMins(moonMins - sunMins)
        val distOutside = when {
            diff < -beforeMins -> (-beforeMins) - diff
            diff > afterMins -> diff - afterMins
            else -> 0
        }
        return WindowEventEval(
            isRise = isRise,
            moonTimeStr = moonTimeStr,
            sunTimeStr = sunTimeStr,
            moonMins = moonMins,
            sunMins = sunMins,
            diffMins = diff,
            beforeMarginMins = beforeMins,
            afterMarginMins = afterMins,
            distanceOutsideMins = distOutside,
            isInside = distOutside == 0,
            isAvailable = true,
            cloudCover = cloudCover,
            moonAzDeg = moonAzDeg
        )
    }

    private fun findNextOptimalWindow(
        today: LocalDate,
        nowZdt: ZonedDateTime,
        lat: Double,
        lon: Double,
        window: MainActivityHelper.LunarPhotoWindow
    ): NextOptimalWindow? {
        val nowMinsToday = nowZdt.hour * 60 + nowZdt.minute
        for (d in 0..30) {
            val date = today.plusDays(d.toLong())
            val sun = MainActivityHelper.calculateSunTimesStatic(date, lat, lon)
            val (riseMins, setMins) = findFastMoonRiseSetMins(date, lat, lon)

            val candidates = mutableListOf<NextOptimalWindow>()
            if (riseMins >= 0 && window.isMoonriseGood(riseMins, sun.sunsetTotalMins)) {
                val minsUntil = if (d == 0) riseMins - nowMinsToday else -1
                if (d > 0 || minsUntil >= -15) {
                    val midDay = date.atStartOfDay(MADRID_ZONE).plusHours(12)
                    val (illum, pAngle) = MainActivityHelper.getMoonIlluminationAndPhase(midDay)
                    val (_, emoji) = classifyMoonPhase(illum, pAngle)
                    candidates.add(
                        NextOptimalWindow(
                            daysAhead = d,
                            date = date,
                            isRise = true,
                            moonTimeStr = formatMins(riseMins),
                            sunTimeStr = formatMins(sun.sunsetTotalMins),
                            diffMins = normalizeDiffMins(riseMins - sun.sunsetTotalMins),
                            illumination = illum,
                            phaseEmoji = emoji,
                            minutesUntilEvent = max(0, minsUntil)
                        )
                    )
                }
            }
            if (setMins >= 0 && window.isMoonsetGood(setMins, sun.sunriseTotalMins)) {
                val minsUntil = if (d == 0) setMins - nowMinsToday else -1
                if (d > 0 || minsUntil >= -15) {
                    val midDay = date.atStartOfDay(MADRID_ZONE).plusHours(12)
                    val (illum, pAngle) = MainActivityHelper.getMoonIlluminationAndPhase(midDay)
                    val (_, emoji) = classifyMoonPhase(illum, pAngle)
                    candidates.add(
                        NextOptimalWindow(
                            daysAhead = d,
                            date = date,
                            isRise = false,
                            moonTimeStr = formatMins(setMins),
                            sunTimeStr = formatMins(sun.sunriseTotalMins),
                            diffMins = normalizeDiffMins(setMins - sun.sunriseTotalMins),
                            illumination = illum,
                            phaseEmoji = emoji,
                            minutesUntilEvent = max(0, minsUntil)
                        )
                    )
                }
            }
            if (candidates.isNotEmpty()) {
                return candidates.minByOrNull { abs(it.diffMins) }
            }
        }
        return null
    }

    /** Versión rápida (~4× más ligera que el paso de 5m) para escanear 30 días en <3 ms. */
    private fun findFastMoonRiseSetMins(date: LocalDate, lat: Double, lon: Double): Pair<Int, Int> {
        val startOfDay = date.atStartOfDay(MADRID_ZONE)
        var riseMins = -1
        var setMins = -1
        var prevAlt = MainActivityHelper.getMoonAltAz(startOfDay, lat, lon).first
        val step = 20
        var m = step
        while (m <= 1440) {
            val alt = MainActivityHelper.getMoonAltAz(startOfDay.plusMinutes(m.toLong()), lat, lon).first
            if (prevAlt <= 0.0 && alt > 0.0 && riseMins == -1) {
                val denom = alt - prevAlt
                val frac = if (abs(denom) > 1e-6) (-prevAlt / denom).coerceIn(0.0, 1.0) else 0.5
                riseMins = ((m - step) + frac * step).roundToInt()
            }
            if (prevAlt >= 0.0 && alt < 0.0 && setMins == -1) {
                val denom = prevAlt - alt
                val frac = if (abs(denom) > 1e-6) (prevAlt / denom).coerceIn(0.0, 1.0) else 0.5
                setMins = ((m - step) + frac * step).roundToInt()
            }
            prevAlt = alt
            m += step
        }
        return Pair(riseMins, setMins)
    }

    private fun findCloudCover(items: List<MainActivity.TimelineItem>, isoDate: String, hour: Int): Int {
        val hStr = String.format(Locale.US, "%02d", hour.coerceIn(0, 23))
        val match = items.firstOrNull { !it.isAstroEvent && it.itemDate == isoDate && it.hour == hStr }
        return match?.cloudCover ?: -1
    }

    private fun normalizeDiffMins(rawDiff: Int): Int {
        var d = rawDiff
        if (d < -720) d += 1440 else if (d > 720) d -= 1440
        return d
    }

    private fun classifyMoonPhase(illum: Int, phaseAngle: Double): Pair<String, String> = when {
        illum < 3 -> Pair("Luna Nueva", "🌑")
        phaseAngle < 180.0 && illum < 45 -> Pair("Creciente", "🌒")
        phaseAngle < 180.0 && illum in 45..55 -> Pair("Cuarto Creciente", "🌓")
        phaseAngle < 180.0 -> Pair("Gibosa Creciente", "🌔")
        illum > 97 -> Pair("Luna Llena", "🌕")
        phaseAngle >= 180.0 && illum > 55 -> Pair("Gibosa Menguante", "🌖")
        phaseAngle >= 180.0 && illum in 45..55 -> Pair("Cuarto Menguante", "🌗")
        else -> Pair("Menguante", "🌘")
    }

    private fun formatTime(zdt: ZonedDateTime): String =
        String.format(Locale.US, "%02d:%02d", zdt.hour, zdt.minute)

    private fun formatMins(totalMins: Int): String {
        if (totalMins < 0) return "--:--"
        val h = (totalMins / 60).coerceIn(0, 23)
        val m = (totalMins % 60).coerceIn(0, 59)
        return String.format(Locale.US, "%02d:%02d", h, m)
    }

    private fun formatDuration(absMins: Int): String {
        val m = abs(absMins)
        val h = m / 60
        val rem = m % 60
        return when {
            h == 0 -> "${rem}m"
            rem == 0 -> "${h}h"
            else -> "${h}h ${rem}m"
        }
    }

    private fun formatSignedOffset(diffMins: Int): String {
        val sign = if (diffMins >= 0) "+" else "-"
        return "$sign${formatDuration(abs(diffMins))}"
    }

    private fun fmtHours(mins: Int): String {
        val h = mins / 60.0
        return if (abs(h - h.roundToInt()) < 0.05) {
            "${h.roundToInt()}h"
        } else {
            String.format(ES_LOCALE, "%.1fh", h)
        }
    }

    // =========================================================================
    // VISTA 1: DISCO LUNAR REALISTA CON FASE EXACTA
    // =========================================================================
    private class MoonPhaseDiscView(
        context: Context,
        private val illuminationPct: Int,
        private val phaseAngleDeg: Double,
        private val isSouthernHemisphere: Boolean,
        private val isDark: Boolean
    ) : View(context) {

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val darkDiscPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val litPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val craterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val clipPath = Path()
        private val litPath = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) * 0.40f
            if (r <= 2f) return

            // Halo exterior suave proporcional a la iluminación
            val glowAlpha = (30 + (illuminationPct * 0.55f)).roundToInt().coerceIn(25, 95)
            glowPaint.shader = RadialGradient(
                cx, cy, r * 1.24f,
                intArrayOf(
                    Color.argb(glowAlpha, 253, 230, 138),
                    Color.argb(0, 253, 230, 138)
                ),
                floatArrayOf(0.75f, 1.0f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r * 1.24f, glowPaint)

            // Cara oscura (luz cenicienta)
            darkDiscPaint.shader = RadialGradient(
                cx - r * 0.25f, cy - r * 0.25f, r * 1.4f,
                if (isDark) Color.parseColor("#2B364F") else Color.parseColor("#334155"),
                if (isDark) Color.parseColor("#0F172A") else Color.parseColor("#1E293B"),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, darkDiscPaint)

            // Región iluminada exacta (geometría del terminador)
            if (illuminationPct > 0) {
                buildLitPhasePath(litPath, cx, cy, r, phaseAngleDeg, isSouthernHemisphere)
                litPaint.shader = RadialGradient(
                    cx - r * 0.18f, cy - r * 0.20f, r * 1.35f,
                    intArrayOf(
                        Color.parseColor("#FFFDF5"),
                        Color.parseColor("#FEF3C7"),
                        Color.parseColor("#E5D5A3")
                    ),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.save()
                clipPath.reset()
                clipPath.addCircle(cx, cy, r, Path.Direction.CW)
                canvas.clipPath(clipPath)
                canvas.drawPath(litPath, litPaint)

                // Mares lunares sutiles (aspecto fotográfico)
                canvas.clipPath(litPath)
                craterPaint.color = Color.argb(42, 100, 116, 139)
                canvas.drawCircle(cx - r * 0.24f, cy - r * 0.14f, r * 0.26f, craterPaint)
                canvas.drawCircle(cx + r * 0.22f, cy - r * 0.18f, r * 0.20f, craterPaint)
                canvas.drawCircle(cx + r * 0.10f, cy + r * 0.12f, r * 0.17f, craterPaint)
                craterPaint.color = Color.argb(30, 71, 85, 105)
                canvas.drawCircle(cx - r * 0.08f, cy + r * 0.34f, r * 0.13f, craterPaint)
                canvas.drawCircle(cx + r * 0.34f, cy + r * 0.08f, r * 0.12f, craterPaint)
                canvas.restore()
            }

            // Borde delicado
            rimPaint.strokeWidth = max(1.2f, r * 0.035f)
            rimPaint.color = if (isDark) Color.argb(110, 226, 232, 240) else Color.argb(90, 100, 116, 139)
            canvas.drawCircle(cx, cy, r, rimPaint)
        }
    }

    private fun buildLitPhasePath(
        out: Path,
        cx: Float,
        cy: Float,
        r: Float,
        phaseAngleDeg: Double,
        isSouthernHemisphere: Boolean
    ) {
        out.reset()
        val normD = ((phaseAngleDeg % 360.0) + 360.0) % 360.0
        val cosD = cos(Math.toRadians(normD)).toFloat()
        val waxing = normD < 180.0
        val rightSideLit = if (isSouthernHemisphere) !waxing else waxing

        val steps = 48
        for (i in 0..steps) {
            val t = -1f + 2f * i / steps
            val y = cy + t * r
            val w = sqrt(max(0f, 1f - t * t)) * r
            val xOuter = if (rightSideLit) cx + w else cx - w
            if (i == 0) out.moveTo(xOuter, y) else out.lineTo(xOuter, y)
        }
        for (i in steps downTo 0) {
            val t = -1f + 2f * i / steps
            val y = cy + t * r
            val w = sqrt(max(0f, 1f - t * t)) * r
            val xTerm = if (rightSideLit) cx + cosD * w else cx - cosD * w
            out.lineTo(xTerm, y)
        }
        out.close()
    }

    // =========================================================================
    // VISTA 2: GRÁFICO DE ARCO DE ELEVACIÓN LUNAR + POSICIÓN ACTUAL
    // =========================================================================
    private class MoonElevationArcView(
        context: Context,
        private val arcData: MoonArcData,
        private val phaseAngleDeg: Double,
        private val isSouthernHemisphere: Boolean,
        private val palette: AppThemeHelper.AppPalette
    ) : View(context) {

        private val d = context.resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(0.8f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(4f), dpF(4f)), 0f)
        }
        private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.3f)
        }
        private val arcFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val arcAbovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.5f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arcBelowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.7f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(5f), dpF(4f)), 0f)
        }
        private val dropLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.1f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(3f), dpF(3f)), 0f)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1f)
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpF(12.5f)
        }
        private val boldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpF(13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        private val miniClipPath = Path()
        private val miniLitPath = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= dpF(40f) || h <= dpF(40f) || arcData.points.isEmpty()) return

            val padL = dpF(46f)
            val padR = dpF(12f)
            val padT = dpF(4f)
            val padB = dpF(56f)
            val chartW = w - padL - padR
            val chartH = h - padT - padB

            val maxPointAlt = arcData.points.maxOf { it.altDeg }
            val minPointAlt = arcData.points.minOf { it.altDeg }
            val maxAlt = max(56.0, maxPointAlt + 22.0).coerceAtMost(98.0)
            val minAlt = min(-18.0, minPointAlt - 8.0).coerceAtLeast(-95.0)
            val spanSec = max(1L, arcData.endSec - arcData.startSec).toDouble()

            fun xOf(sec: Long): Float = padL + ((sec - arcData.startSec) / spanSec).toFloat().coerceIn(0f, 1f) * chartW
            fun yOf(alt: Double): Float {
                val frac = ((alt - minAlt) / (maxAlt - minAlt)).toFloat().coerceIn(0f, 1f)
                return padT + (1f - frac) * chartH
            }

            val yHorizon = yOf(0.0)

            // Fondo cielo (sobre horizonte) y tierra (bajo horizonte)
            skyPaint.shader = LinearGradient(
                0f, padT, 0f, yHorizon,
                if (palette.isDark) Color.parseColor("#1E2B4D") else Color.parseColor("#EBF4FF"),
                if (palette.isDark) Color.parseColor("#131C33") else Color.parseColor("#F8FAFF"),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(RectF(padL, padT, w - padR, yHorizon), dpF(6f), dpF(6f), skyPaint)

            groundPaint.color = if (palette.isDark) Color.parseColor("#0B1120") else Color.parseColor("#EDF2F7")
            canvas.drawRect(padL, yHorizon, w - padR, h - padB, groundPaint)

            // Líneas horizontales de referencia (+30°, +60°) con textos +50%
            gridPaint.color = if (palette.isDark) Color.argb(60, 148, 163, 184) else Color.argb(70, 100, 116, 139)
            textPaint.textSize = dpF(18f)
            textPaint.color = palette.textMuted
            textPaint.textAlign = Paint.Align.RIGHT
            for (deg in listOf(30, 60)) {
                if (deg < maxAlt - 4.0) {
                    val yg = yOf(deg.toDouble())
                    canvas.drawLine(padL, yg, w - padR, yg, gridPaint)
                    canvas.drawText("${deg}°", padL - dpF(5f), yg + dpF(6f), textPaint)
                }
            }
            // Etiqueta 0°
            canvas.drawText("0°", padL - dpF(5f), yHorizon + dpF(6f), textPaint)

            // Línea de horizonte (0°)
            horizonPaint.color = if (palette.isDark) Color.parseColor("#475569") else Color.parseColor("#94A3B8")
            canvas.drawLine(padL, yHorizon, w - padR, yHorizon, horizonPaint)

            // Relleno suave bajo el arco sobre el horizonte
            val fillPath = Path()
            var inFill = false
            var fillStartX = padL
            var lastAboveX = padL
            for (p in arcData.points) {
                val px = xOf(p.epochSec)
                val py = yOf(p.altDeg)
                if (p.altDeg >= 0.0) {
                    if (!inFill) {
                        fillPath.moveTo(px, yHorizon)
                        fillPath.lineTo(px, py)
                        fillStartX = px
                        inFill = true
                    } else {
                        fillPath.lineTo(px, py)
                    }
                    lastAboveX = px
                } else if (inFill) {
                    fillPath.lineTo(lastAboveX, yHorizon)
                    fillPath.close()
                    inFill = false
                }
            }
            if (inFill && lastAboveX > fillStartX) {
                fillPath.lineTo(lastAboveX, yHorizon)
                fillPath.close()
            }
            arcFillPaint.shader = LinearGradient(
                0f, padT, 0f, yHorizon,
                if (palette.isDark) Color.argb(90, 251, 191, 36) else Color.argb(75, 245, 158, 11),
                Color.argb(8, 251, 191, 36),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(fillPath, arcFillPaint)

            // Curva del arco (tramos bajo y sobre el horizonte)
            arcAbovePaint.color = if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
            arcBelowPaint.color = if (palette.isDark) Color.parseColor("#64748B") else Color.parseColor("#94A3B8")

            for (i in 0 until arcData.points.size - 1) {
                val p1 = arcData.points[i]
                val p2 = arcData.points[i + 1]
                val x1 = xOf(p1.epochSec)
                val y1 = yOf(p1.altDeg)
                val x2 = xOf(p2.epochSec)
                val y2 = yOf(p2.altDeg)

                if (p1.altDeg >= 0.0 && p2.altDeg >= 0.0) {
                    canvas.drawLine(x1, y1, x2, y2, arcAbovePaint)
                } else if (p1.altDeg < 0.0 && p2.altDeg < 0.0) {
                    canvas.drawLine(x1, y1, x2, y2, arcBelowPaint)
                } else {
                    val frac = (-p1.altDeg / (p2.altDeg - p1.altDeg)).toFloat().coerceIn(0f, 1f)
                    val xm = x1 + (x2 - x1) * frac
                    if (p1.altDeg >= 0.0) {
                        canvas.drawLine(x1, y1, xm, yHorizon, arcAbovePaint)
                        canvas.drawLine(xm, yHorizon, x2, y2, arcBelowPaint)
                    } else {
                        canvas.drawLine(x1, y1, xm, yHorizon, arcBelowPaint)
                        canvas.drawLine(xm, yHorizon, x2, y2, arcAbovePaint)
                    }
                }
            }

            // Marcadores de Salida, Puesta y Culminación (textos +50%)
            var riseLabelRight = -1f

            boldTextPaint.textSize = dpF(19.5f)
            textPaint.textSize = dpF(18f)

            arcData.riseEvent?.let { ev ->
                val ex = xOf(ev.epochSec)
                dotPaint.color = if (palette.isDark) Color.parseColor("#34D399") else Color.parseColor("#059669")
                canvas.drawCircle(ex, yHorizon, dpF(4.5f), dotPaint)
                val azInt = ((ev.azDeg.roundToInt() % 360) + 360) % 360
                val lbl1 = "↗ ${ev.timeLabel}"
                val lbl2 = MainActivityHelper.azimuthToCardinal(azInt)
                val halfW = max(boldTextPaint.measureText(lbl1), textPaint.measureText(lbl2)) / 2f
                val drawX = ex.coerceIn(padL + halfW, (w - padR - halfW).coerceAtLeast(padL + halfW))
                riseLabelRight = drawX + halfW
                boldTextPaint.textAlign = Paint.Align.CENTER
                boldTextPaint.color = dotPaint.color
                canvas.drawText(lbl1, drawX, h - padB + dpF(23f), boldTextPaint)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = palette.textMuted
                canvas.drawText(lbl2, drawX, h - padB + dpF(46f), textPaint)
            }

            arcData.setEvent?.let { ev ->
                val ex = xOf(ev.epochSec)
                dotPaint.color = if (palette.isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
                canvas.drawCircle(ex, yHorizon, dpF(4.5f), dotPaint)
                val azInt = ((ev.azDeg.roundToInt() % 360) + 360) % 360
                val lbl1 = "↘ ${ev.timeLabel}"
                val lbl2 = MainActivityHelper.azimuthToCardinal(azInt)
                val halfW = max(boldTextPaint.measureText(lbl1), textPaint.measureText(lbl2)) / 2f
                val drawX = ex.coerceIn(padL + halfW, (w - padR - halfW).coerceAtLeast(padL + halfW))
                val overlapsRise = riseLabelRight > 0f && (drawX - halfW) < (riseLabelRight + dpF(8f))
                if (!overlapsRise) {
                    boldTextPaint.textAlign = Paint.Align.CENTER
                    boldTextPaint.color = dotPaint.color
                    canvas.drawText(lbl1, drawX, h - padB + dpF(23f), boldTextPaint)
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = palette.textMuted
                    canvas.drawText(lbl2, drawX, h - padB + dpF(46f), textPaint)
                }
            }

            val nowX = xOf(arcData.nowSec)
            val nowY = yOf(arcData.nowAltDeg)

            arcData.peakEvent?.let { pk ->
                val px = xOf(pk.epochSec)
                val py = yOf(pk.altDeg)
                dotPaint.color = if (palette.isDark) Color.parseColor("#FDE68A") else Color.parseColor("#B45309")
                canvas.drawCircle(px, py, dpF(3.5f), dotPaint)
                // Mostrar etiqueta de pico solo si no choca con la pastilla de "Ahora"
                if (abs(px - nowX) > dpF(118f) || abs(py - nowY) > dpF(48f)) {
                    textPaint.textSize = dpF(18f)
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = palette.textMuted
                    val pkLbl = String.format(ES_LOCALE, "Máx +%.0f° · %s", pk.altDeg, pk.timeLabel)
                    val pkHalfW = textPaint.measureText(pkLbl) / 2f
                    val labelX = px.coerceIn(padL + pkHalfW, (w - padR - pkHalfW).coerceAtLeast(padL + pkHalfW))
                    canvas.drawText(pkLbl, labelX, max(padT + dpF(18f), py - dpF(10f)), textPaint)
                }
            }

            // Línea vertical discontinua desde la Luna actual al horizonte
            dropLinePaint.color = if (arcData.nowAltDeg >= 0.0) {
                if (palette.isDark) Color.argb(150, 253, 224, 71) else Color.argb(150, 217, 119, 6)
            } else {
                if (palette.isDark) Color.argb(130, 148, 163, 184) else Color.argb(140, 100, 116, 139)
            }
            canvas.drawLine(nowX, nowY, nowX, yHorizon, dropLinePaint)

            // Mini Luna real en la posición actual sobre el arco
            val moonR = dpF(9f)
            dotPaint.color = if (arcData.nowAltDeg >= 0.0) Color.argb(70, 253, 224, 71) else Color.argb(55, 148, 163, 184)
            canvas.drawCircle(nowX, nowY, moonR * 1.55f, dotPaint)

            dotPaint.color = Color.parseColor("#1E293B")
            canvas.drawCircle(nowX, nowY, moonR, dotPaint)
            buildLitPhasePath(miniLitPath, nowX, nowY, moonR, phaseAngleDeg, isSouthernHemisphere)
            canvas.save()
            miniClipPath.reset()
            miniClipPath.addCircle(nowX, nowY, moonR, Path.Direction.CW)
            canvas.clipPath(miniClipPath)
            dotPaint.color = Color.parseColor("#FEF3C7")
            canvas.drawPath(miniLitPath, dotPaint)
            canvas.restore()

            pillBorderPaint.color = if (arcData.nowAltDeg >= 0.0) Color.parseColor("#F59E0B") else Color.parseColor("#94A3B8")
            canvas.drawCircle(nowX, nowY, moonR, pillBorderPaint)

            // Pastilla flotante «Ahora · Azimut · Elevación» (+50% de tamaño con ajuste seguro)
            val azInt = ((arcData.nowAzDeg.roundToInt() % 360) + 360) % 360
            val altSign = if (arcData.nowAltDeg >= 0) "+" else ""
            val pillText = String.format(
                ES_LOCALE,
                "Ahora · %s · %s%.0f°",
                MainActivityHelper.azimuthToCardinal(azInt),
                altSign,
                arcData.nowAltDeg
            )
            var pillTextSize = dpF(18.5f)
            boldTextPaint.textSize = pillTextSize
            boldTextPaint.textAlign = Paint.Align.CENTER
            var textW = boldTextPaint.measureText(pillText)
            val maxAllowedPillW = (chartW - dpF(4f)).coerceAtLeast(dpF(120f))
            if (textW + dpF(20f) > maxAllowedPillW && textW > 0f) {
                val scale = ((maxAllowedPillW - dpF(20f)) / textW).coerceIn(0.75f, 1f)
                pillTextSize *= scale
                boldTextPaint.textSize = pillTextSize
                textW = boldTextPaint.measureText(pillText)
            }
            val pillW = min(maxAllowedPillW, textW + dpF(20f))
            val pillH = dpF(32f)

            val pillCx = nowX.coerceIn(padL + pillW / 2f, (w - padR - pillW / 2f).coerceAtLeast(padL + pillW / 2f))
            val placeAbove = nowY - moonR - dpF(7f) - pillH >= padT + dpF(2f)
            val pillTop = if (placeAbove) nowY - moonR - dpF(7f) - pillH else min(h - padB - pillH - dpF(2f), nowY + moonR + dpF(7f))
            val pillRect = RectF(pillCx - pillW / 2f, pillTop, pillCx + pillW / 2f, pillTop + pillH)

            pillBgPaint.color = if (palette.isDark) Color.parseColor("#0F172A") else Color.parseColor("#FFFFFF")
            pillBorderPaint.color = if (arcData.nowAltDeg >= 0.0) {
                if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
            } else {
                palette.cardBorder
            }
            canvas.drawRoundRect(pillRect, dpF(14f), dpF(14f), pillBgPaint)
            canvas.drawRoundRect(pillRect, dpF(14f), dpF(14f), pillBorderPaint)

            boldTextPaint.color = palette.textPrimary
            val fm = boldTextPaint.fontMetrics
            val baselineY = pillTop + pillH / 2f - (fm.ascent + fm.descent) / 2f
            canvas.drawText(pillText, pillCx, baselineY, boldTextPaint)
        }
    }

    private fun angularDistanceDeg(aDeg: Double, bDeg: Double): Double {
        val diff = abs(((aDeg - bDeg + 540.0) % 360.0) - 180.0)
        return diff
    }

    // =========================================================================
    // VISTA 3: BRÚJULA LUNAR EN VIVO (NORTE REAL + SALIDA LUNAR + LUNA REAL)
    // =========================================================================
    private class MoonCompassView(
        context: Context,
        private val arcData: MoonArcData,
        lat: Double,
        lon: Double,
        private val illuminationPct: Int,
        private val phaseAngleDeg: Double,
        private val isSouthernHemisphere: Boolean,
        private val palette: AppThemeHelper.AppPalette,
        private val onHeadingChanged: (headingDeg: Float?, sensorAvailable: Boolean) -> Unit
    ) : View(context), SensorEventListener {

        private val d = context.resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        private val rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        private val magSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

        val hasCompassSensor: Boolean =
            rotationSensor != null || (accelSensor != null && magSensor != null)

        private val declinationDeg: Float = try {
            GeomagneticField(lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()).declination
        } catch (_: Exception) {
            0f
        }

        private var isRegistered = false
        private var hasHeading = false
        private var smoothedHeadingDeg = 0f
        private var lastReportedHeadingInt = -999
        private var lastCallbackMs = 0L

        private val rotMatrix = FloatArray(9)
        private val orientationAngles = FloatArray(3)
        private val lastAccel = FloatArray(3)
        private val lastMag = FloatArray(3)
        private var hasAccel = false
        private var hasMag = false

        private val dialBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.5f)
        }
        private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(0.9f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(3.5f), dpF(3.5f)), 0f)
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.2f)
            strokeCap = Paint.Cap.ROUND
        }
        private val riseRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.2f)
            strokeCap = Paint.Cap.ROUND
            pathEffect = DashPathEffect(floatArrayOf(dpF(5f), dpF(3.5f)), 0f)
        }
        private val setRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.3f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(3.5f), dpF(4f)), 0f)
        }
        private val rayExtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.2f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(3f), dpF(3f)), 0f)
        }
        private val sightLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.3f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(3f), dpF(3f)), 0f)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val moonLitPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val craterPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val moonRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.2f)
        }
        private val cardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = dpF(13.5f)
        }
        private val interCardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = dpF(9.5f)
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = dpF(10f)
        }
        private val northTriPath = Path()
        private val sightTriPath = Path()
        private val moonClipPath = Path()
        private val moonLitPath = Path()

        private fun updateSensorRegistration() {
            val shouldRun = isAttachedToWindow &&
                isShown &&
                windowVisibility == VISIBLE &&
                hasCompassSensor

            if (shouldRun && !isRegistered) {
                val sm = sensorManager ?: return
                if (rotationSensor != null) {
                    sm.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI)
                } else if (accelSensor != null && magSensor != null) {
                    sm.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI)
                    sm.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_UI)
                }
                isRegistered = true
                onHeadingChanged(if (hasHeading) smoothedHeadingDeg else null, true)
            } else if (!shouldRun && isRegistered) {
                sensorManager?.unregisterListener(this)
                isRegistered = false
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            updateSensorRegistration()
        }

        override fun onDetachedFromWindow() {
            if (isRegistered) {
                sensorManager?.unregisterListener(this)
                isRegistered = false
            }
            super.onDetachedFromWindow()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            updateSensorRegistration()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            updateSensorRegistration()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            // No-op
        }

        override fun onSensorChanged(event: SensorEvent) {
            val hasMatrix = when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                    true
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    System.arraycopy(event.values, 0, lastAccel, 0, 3)
                    hasAccel = true
                    hasMag && SensorManager.getRotationMatrix(rotMatrix, null, lastAccel, lastMag)
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    System.arraycopy(event.values, 0, lastMag, 0, 3)
                    hasMag = true
                    hasAccel && SensorManager.getRotationMatrix(rotMatrix, null, lastAccel, lastMag)
                }
                else -> false
            }
            if (!hasMatrix) return

            // Proyección horizontal continua (+Y plano a -Z vertical) sin saltos al inclinar el móvil
            val east = rotMatrix[1] - rotMatrix[2]
            val north = rotMatrix[4] - rotMatrix[5]
            val magHeadingDeg = if (hypot(east.toDouble(), north.toDouble()) > 0.12 && rotMatrix[7] >= -0.15f) {
                ((Math.toDegrees(atan2(east.toDouble(), north.toDouble())) + 360.0) % 360.0).toFloat()
            } else {
                SensorManager.getOrientation(rotMatrix, orientationAngles)
                ((Math.toDegrees(orientationAngles[0].toDouble()) + 360.0) % 360.0).toFloat()
            }

            // Corregir declinación magnética para señalar el Norte geográfico real
            val trueHeading = (magHeadingDeg + declinationDeg + 360f) % 360f

            if (!hasHeading) {
                smoothedHeadingDeg = trueHeading
                hasHeading = true
            } else {
                val diff = ((trueHeading - smoothedHeadingDeg + 540f) % 360f) - 180f
                if (abs(diff) < 0.25f) return
                smoothedHeadingDeg = (smoothedHeadingDeg + diff * 0.22f + 360f) % 360f
            }

            invalidate()

            val hInt = ((smoothedHeadingDeg.roundToInt() % 360) + 360) % 360
            val nowMs = System.currentTimeMillis()
            if (hInt != lastReportedHeadingInt && nowMs - lastCallbackMs >= 80L) {
                lastReportedHeadingInt = hInt
                lastCallbackMs = nowMs
                onHeadingChanged(smoothedHeadingDeg, true)
            }
        }

        private fun drawUprightText(
            canvas: Canvas,
            text: String,
            x: Float,
            y: Float,
            rotDeg: Float,
            paint: Paint
        ) {
            canvas.save()
            canvas.translate(x, y)
            canvas.rotate(-rotDeg)
            val fm = paint.fontMetrics
            val baselineOffset = -(fm.ascent + fm.descent) / 2f
            canvas.drawText(text, 0f, baselineOffset, paint)
            canvas.restore()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= dpF(80f) || h <= dpF(80f)) return

            val liveRotating = hasCompassSensor && hasHeading
            val rotDeg = if (liveRotating) -smoothedHeadingDeg else 0f

            val cx = w / 2f
            val cy = h / 2f + dpF(7f)
            val dialR = (min(w, h) / 2f - dpF(33f)).coerceAtLeast(dpF(48f))

            // Fondo radial de la esfera de brújula
            dialBgPaint.shader = RadialGradient(
                cx, cy, dialR,
                if (palette.isDark) Color.parseColor("#1B2A4A") else Color.parseColor("#FFFFFF"),
                if (palette.isDark) Color.parseColor("#0B1326") else Color.parseColor("#EBF4FF"),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, dialR, dialBgPaint)

            // Círculos concéntricos de elevación (30° y 60°)
            innerRingPaint.color = if (palette.isDark) Color.argb(72, 148, 163, 184) else Color.argb(85, 100, 116, 139)
            canvas.drawCircle(cx, cy, dialR * 0.66f, innerRingPaint)
            canvas.drawCircle(cx, cy, dialR * 0.33f, innerRingPaint)

            // Anillo exterior (horizonte 0°)
            ringPaint.color = if (palette.isDark) Color.parseColor("#475569") else Color.parseColor("#94A3B8")
            canvas.drawCircle(cx, cy, dialR, ringPaint)

            // =================================================================
            // CAPA ROTATORIA (gira según el rumbo del móvil para apuntar al Norte real)
            // =================================================================
            canvas.save()
            canvas.rotate(rotDeg, cx, cy)

            // Ejes N-S y E-O
            canvas.drawLine(cx, cy - dialR + dpF(4f), cx, cy + dialR - dpF(4f), innerRingPaint)
            canvas.drawLine(cx - dialR + dpF(4f), cy, cx + dialR - dpF(4f), cy, innerRingPaint)

            // Marcas de grados cada 15°
            val northRed = if (palette.isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
            for (deg in 0 until 360 step 15) {
                val rad = Math.toRadians(deg - 90.0)
                val isMajor = deg % 90 == 0
                val isInter = deg % 45 == 0
                val len = when {
                    isMajor -> dpF(7f)
                    isInter -> dpF(5f)
                    else -> dpF(3f)
                }
                tickPaint.strokeWidth = if (isMajor) dpF(1.6f) else dpF(1.0f)
                tickPaint.color = if (deg == 0) {
                    northRed
                } else if (palette.isDark) {
                    Color.argb(135, 148, 163, 184)
                } else {
                    Color.argb(150, 100, 116, 139)
                }
                val x1 = cx + (dialR - len) * cos(rad).toFloat()
                val y1 = cy + (dialR - len) * sin(rad).toFloat()
                val x2 = cx + dialR * cos(rad).toFloat()
                val y2 = cy + dialR * sin(rad).toFloat()
                canvas.drawLine(x1, y1, x2, y2, tickPaint)
            }

            // Puntero rojo del Norte geográfico en 0°
            northTriPath.reset()
            northTriPath.moveTo(cx, cy - dialR - dpF(6.5f))
            northTriPath.lineTo(cx - dpF(4.8f), cy - dialR + dpF(2f))
            northTriPath.lineTo(cx + dpF(4.8f), cy - dialR + dpF(2f))
            northTriPath.close()
            fillPaint.color = northRed
            canvas.drawPath(northTriPath, fillPaint)

            // Etiquetas cardinales N, E, S, O (siempre legibles en vertical)
            val cardR = dialR + dpF(14.5f)
            cardinalPaint.color = northRed
            drawUprightText(canvas, "N", cx, cy - cardR, rotDeg, cardinalPaint)

            cardinalPaint.color = palette.textPrimary
            drawUprightText(canvas, "S", cx, cy + cardR, rotDeg, cardinalPaint)
            drawUprightText(canvas, "E", cx + cardR, cy, rotDeg, cardinalPaint)
            drawUprightText(canvas, "O", cx - cardR, cy, rotDeg, cardinalPaint)

            // Etiquetas intercardinales NE, SE, SO, NO
            interCardinalPaint.color = palette.textMuted
            val interR = dialR + dpF(13.5f)
            val interLabels = listOf(45.0 to "NE", 135.0 to "SE", 225.0 to "SO", 315.0 to "NO")
            for ((deg, lbl) in interLabels) {
                val rad = Math.toRadians(deg - 90.0)
                val ix = cx + interR * cos(rad).toFloat()
                val iy = cy + interR * sin(rad).toFloat()
                drawUprightText(canvas, lbl, ix, iy, rotDeg, interCardinalPaint)
            }

            // Línea destacada de SALIDA DE LA LUNA (verde) para saber exactamente por dónde sale
            arcData.riseEvent?.let { ev ->
                val riseGreen = if (palette.isDark) Color.parseColor("#34D399") else Color.parseColor("#059669")
                val rad = Math.toRadians(ev.azDeg - 90.0)
                val rx = cx + dialR * cos(rad).toFloat()
                val ry = cy + dialR * sin(rad).toFloat()
                riseRayPaint.color = riseGreen
                canvas.drawLine(cx, cy, rx, ry, riseRayPaint)

                // Punto brillante en el horizonte de salida
                fillPaint.color = if (palette.isDark) Color.argb(75, 52, 211, 153) else Color.argb(65, 5, 150, 105)
                canvas.drawCircle(rx, ry, dpF(8f), fillPaint)
                fillPaint.color = riseGreen
                canvas.drawCircle(rx, ry, dpF(4.8f), fillPaint)

                // Etiqueta compacta «↗ Salida» cerca del punto de salida
                val lblR = dialR * 0.72f
                val lx = cx + lblR * cos(rad).toFloat()
                val ly = cy + lblR * sin(rad).toFloat()
                val lblText = "↗ Salida"
                val tw = badgeTextPaint.measureText(lblText)
                val pw = tw + dpF(10f)
                val ph = dpF(17f)
                canvas.save()
                canvas.translate(lx, ly)
                canvas.rotate(-rotDeg)
                badgeBgPaint.color = if (palette.isDark) Color.argb(225, 6, 78, 59) else Color.argb(235, 236, 253, 245)
                canvas.drawRoundRect(RectF(-pw / 2f, -ph / 2f, pw / 2f, ph / 2f), dpF(8f), dpF(8f), badgeBgPaint)
                badgeTextPaint.color = riseGreen
                val fm = badgeTextPaint.fontMetrics
                canvas.drawText(lblText, 0f, -(fm.ascent + fm.descent) / 2f, badgeTextPaint)
                canvas.restore()
            }

            // Línea sutil y punto de PUESTA DE LA LUNA (rojo) sobre el horizonte
            arcData.setEvent?.let { ev ->
                val setRed = if (palette.isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
                val rad = Math.toRadians(ev.azDeg - 90.0)
                val sx = cx + dialR * cos(rad).toFloat()
                val sy = cy + dialR * sin(rad).toFloat()
                setRayPaint.color = if (palette.isDark) Color.argb(120, 248, 113, 113) else Color.argb(125, 220, 38, 38)
                canvas.drawLine(cx, cy, sx, sy, setRayPaint)
                fillPaint.color = setRed
                canvas.drawCircle(sx, sy, dpF(4.2f), fillPaint)
            }

            // Posición actual de la Luna en la brújula (azimut real + elevación)
            val aboveHorizon = arcData.nowAltDeg >= 0.0
            val azRad = Math.toRadians(arcData.nowAzDeg - 90.0)
            val orbitFrac = if (aboveHorizon) {
                (0.80 - 0.48 * (arcData.nowAltDeg.coerceIn(0.0, 90.0) / 90.0)).toFloat()
            } else {
                0.84f
            }
            val moonX = cx + dialR * orbitFrac * cos(azRad).toFloat()
            val moonY = cy + dialR * orbitFrac * sin(azRad).toFloat()
            val rimX = cx + dialR * cos(azRad).toFloat()
            val rimY = cy + dialR * sin(azRad).toFloat()

            // Proyección discontinua al borde del horizonte para leer el rumbo exacto
            rayExtPaint.color = if (aboveHorizon) {
                if (palette.isDark) Color.argb(145, 251, 191, 36) else Color.argb(145, 217, 119, 6)
            } else {
                if (palette.isDark) Color.argb(120, 148, 163, 184) else Color.argb(130, 100, 116, 139)
            }
            canvas.drawLine(moonX, moonY, rimX, rimY, rayExtPaint)

            // Línea de rumbo desde el observador (centro) hasta la Luna
            rayPaint.color = if (aboveHorizon) {
                if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
            } else {
                if (palette.isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
            }
            rayPaint.pathEffect = if (aboveHorizon) null else DashPathEffect(floatArrayOf(dpF(5f), dpF(4f)), 0f)
            canvas.drawLine(cx, cy, moonX, moonY, rayPaint)
            rayPaint.pathEffect = null

            // Imagen real de la Luna (se mantiene vertical para conservar su fase natural)
            val moonR = dpF(15.5f)
            canvas.save()
            canvas.translate(moonX, moonY)
            canvas.rotate(-rotDeg)

            fillPaint.color = if (aboveHorizon) {
                if (palette.isDark) Color.argb(72, 253, 224, 71) else Color.argb(70, 245, 158, 11)
            } else {
                Color.argb(55, 148, 163, 184)
            }
            canvas.drawCircle(0f, 0f, moonR * 1.38f, fillPaint)

            fillPaint.color = Color.parseColor("#1E293B")
            canvas.drawCircle(0f, 0f, moonR, fillPaint)

            if (illuminationPct > 0) {
                buildLitPhasePath(moonLitPath, 0f, 0f, moonR, phaseAngleDeg, isSouthernHemisphere)
                moonLitPaint.shader = RadialGradient(
                    -moonR * 0.2f,
                    -moonR * 0.2f,
                    moonR * 1.4f,
                    intArrayOf(
                        Color.parseColor("#FFFDF5"),
                        Color.parseColor("#FEF3C7"),
                        Color.parseColor("#E5D5A3")
                    ),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.save()
                moonClipPath.reset()
                moonClipPath.addCircle(0f, 0f, moonR, Path.Direction.CW)
                canvas.clipPath(moonClipPath)
                canvas.drawPath(moonLitPath, moonLitPaint)

                canvas.clipPath(moonLitPath)
                craterPaint.color = Color.argb(42, 100, 116, 139)
                canvas.drawCircle(-moonR * 0.24f, -moonR * 0.14f, moonR * 0.26f, craterPaint)
                canvas.drawCircle(moonR * 0.22f, -moonR * 0.18f, moonR * 0.20f, craterPaint)
                canvas.drawCircle(moonR * 0.10f, moonR * 0.12f, moonR * 0.17f, craterPaint)
                canvas.restore()
            }

            moonRimPaint.color = if (aboveHorizon) Color.parseColor("#F59E0B") else Color.parseColor("#94A3B8")
            moonRimPaint.pathEffect = if (aboveHorizon) null else DashPathEffect(floatArrayOf(dpF(3f), dpF(2.5f)), 0f)
            canvas.drawCircle(0f, 0f, moonR, moonRimPaint)
            moonRimPaint.pathEffect = null
            canvas.restore()

            // Fin de la capa rotatoria
            canvas.restore()

            // =================================================================
            // CAPA FIJA DE PUNTERÍA (hacia dónde apuntas con la parte superior del móvil)
            // =================================================================
            if (liveRotating) {
                val alignedRise = arcData.riseEvent?.let {
                    angularDistanceDeg(smoothedHeadingDeg.toDouble(), it.azDeg) <= 8.0
                } ?: false
                val alignedMoon = aboveHorizon &&
                    angularDistanceDeg(smoothedHeadingDeg.toDouble(), arcData.nowAzDeg) <= 8.0

                val sightColor = when {
                    alignedRise -> if (palette.isDark) Color.parseColor("#34D399") else Color.parseColor("#059669")
                    alignedMoon -> if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
                    else -> palette.accentBlue
                }

                // Línea fina de mira hacia arriba (dirección a la que apunta el teléfono)
                sightLinePaint.color = Color.argb(145, Color.red(sightColor), Color.green(sightColor), Color.blue(sightColor))
                canvas.drawLine(cx, cy - dpF(5f), cx, cy - dialR - dpF(20f), sightLinePaint)

                // Flecha fija superior («hacia donde apuntas»)
                val tipY = cy - dialR - dpF(30f)
                sightTriPath.reset()
                sightTriPath.moveTo(cx, tipY)
                sightTriPath.lineTo(cx - dpF(6f), tipY + dpF(9f))
                sightTriPath.lineTo(cx + dpF(6f), tipY + dpF(9f))
                sightTriPath.close()
                fillPaint.color = sightColor
                canvas.drawPath(sightTriPath, fillPaint)
            }

            // Punto central del observador
            fillPaint.color = palette.accentBlue
            canvas.drawCircle(cx, cy, dpF(3.8f), fillPaint)
            fillPaint.color = if (palette.isDark) Color.parseColor("#0F172A") else Color.WHITE
            canvas.drawCircle(cx, cy, dpF(1.6f), fillPaint)
        }
    }

    // =========================================================================
    // VISTA 4: DIAGRAMA DE MOVIMIENTO EN FORMA DE 8 (∞) PARA CALIBRAR BRÚJULA
    // =========================================================================
    private class CompassCalibrationDiagramView(
        context: Context,
        private val palette: AppThemeHelper.AppPalette
    ) : View(context) {

        private val d = context.resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1f)
        }
        private val loopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(3.2f)
            strokeCap = Paint.Cap.ROUND
            pathEffect = DashPathEffect(floatArrayOf(dpF(7f), dpF(5f)), 0f)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val phonePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val arrowPath = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= dpF(40f) || h <= dpF(40f)) return

            bgPaint.color = palette.accentBlueBg
            borderPaint.color = palette.accentBlueBorder
            canvas.drawRoundRect(RectF(dpF(1f), dpF(1f), w - dpF(1f), h - dpF(1f)), dpF(12f), dpF(12f), bgPaint)
            canvas.drawRoundRect(RectF(dpF(1f), dpF(1f), w - dpF(1f), h - dpF(1f)), dpF(12f), dpF(12f), borderPaint)

            val cx = w / 2f
            val cy = h / 2f
            val rx = min(w * 0.34f, dpF(88f))
            val ry = min(h * 0.34f, dpF(30f))

            // Curva lemniscata (∞)
            path.reset()
            val steps = 80
            for (i in 0..steps) {
                val t = 2.0 * Math.PI * i / steps
                val px = cx + rx * sin(t).toFloat()
                val py = cy + ry * sin(t).toFloat() * cos(t).toFloat() * 1.9f
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            loopPaint.color = palette.accentBlue
            canvas.drawPath(path, loopPaint)

            // Flechas indicando sentido del movimiento en ambos bucles
            fillPaint.color = palette.accentBlue
            val leftTopX = cx - rx * 0.72f
            val leftTopY = cy - ry * 0.92f
            arrowPath.reset()
            arrowPath.moveTo(leftTopX + dpF(7f), leftTopY)
            arrowPath.lineTo(leftTopX - dpF(3f), leftTopY - dpF(5f))
            arrowPath.lineTo(leftTopX - dpF(3f), leftTopY + dpF(5f))
            arrowPath.close()
            canvas.drawPath(arrowPath, fillPaint)

            val rightBotX = cx + rx * 0.72f
            val rightBotY = cy + ry * 0.92f
            arrowPath.reset()
            arrowPath.moveTo(rightBotX - dpF(7f), rightBotY)
            arrowPath.lineTo(rightBotX + dpF(3f), rightBotY - dpF(5f))
            arrowPath.lineTo(rightBotX + dpF(3f), rightBotY + dpF(5f))
            arrowPath.close()
            canvas.drawPath(arrowPath, fillPaint)

            // Icono estilizado de teléfono en el centro inclinado
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(-18f)
            val pw = dpF(18f)
            val ph = dpF(30f)
            phonePaint.color = palette.textPrimary
            canvas.drawRoundRect(RectF(-pw / 2f, -ph / 2f, pw / 2f, ph / 2f), dpF(4f), dpF(4f), phonePaint)
            phonePaint.color = palette.cardBg
            canvas.drawRoundRect(RectF(-pw / 2f + dpF(2.2f), -ph / 2f + dpF(4f), pw / 2f - dpF(2.2f), ph / 2f - dpF(4.5f)), dpF(2f), dpF(2f), phonePaint)
            phonePaint.color = palette.accentBlue
            canvas.drawCircle(0f, 0f, dpF(2.6f), phonePaint)
            canvas.restore()
        }
    }
}
