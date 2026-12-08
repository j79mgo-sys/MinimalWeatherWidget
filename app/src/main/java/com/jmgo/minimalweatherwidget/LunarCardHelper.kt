package com.jmgo.minimalweatherwidget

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
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
        val innerBoxBg = palette.surfaceMuted
        val innerBoxBorder = palette.cardBorder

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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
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
        headerLayout.addView(tvHeaderPreview)
        headerLayout.addView(tvArrow)
        cardContainer.addView(headerLayout)

        // Cuerpo desplegable
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isOpen) View.VISIBLE else View.GONE
            setPadding(0, dp(10), 0, 0)
        }

        // ============================================================
        // BLOQUE 1: Gráfico de arco de elevación lunar + Luna a la derecha
        // ============================================================
        val arcContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(innerBoxBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), innerBoxBorder)
            }
            setPadding(dp(10), dp(10), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val arcHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(4))
        }
        arcHeaderRow.addView(TextView(context).apply {
            text = "📈 Arco de elevación lunar (posición actual)"
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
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
                layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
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
                dp(206)
            )
        }
        arcContainer.addView(arcView)
        body.addView(arcContainer)

        // ============================================================
        // BLOQUE 3: Distancia a la Ventana de Foto Luna (de un vistazo)
        // ============================================================
        val photoBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(innerBoxBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), innerBoxBorder)
            }
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        val photoHeaderCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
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

        // Banner de veredicto rápido + cuenta atrás
        photoBox.addView(buildPhotoVerdictBanner(context, palette, riseEval, setEval, nextOptimal))

        // Dos pistas visuales: Salida lunar vs Atardecer y Puesta lunar vs Amanecer
        val bestIsRise = when {
            riseEval.isAvailable && !setEval.isAvailable -> true
            !riseEval.isAvailable && setEval.isAvailable -> false
            else -> riseEval.distanceOutsideMins <= setEval.distanceOutsideMins
        }
        if (bestIsRise) {
            photoBox.addView(buildWindowTrackBlock(context, palette, riseEval, isPrimary = true))
            photoBox.addView(buildWindowTrackBlock(context, palette, setEval, isPrimary = false))
        } else {
            photoBox.addView(buildWindowTrackBlock(context, palette, setEval, isPrimary = true))
            photoBox.addView(buildWindowTrackBlock(context, palette, riseEval, isPrimary = false))
        }

        body.addView(photoBox)
        cardContainer.addView(body)

        headerLayout.setOnClickListener {
            isOpen = !isOpen
            prefs.edit().putBoolean(prefKey, isOpen).apply()
            body.visibility = if (isOpen) View.VISIBLE else View.GONE
            tvArrow.text = if (isOpen) "▼" else "▶"
        }

        return cardContainer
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
            ).apply { bottomMargin = dp(10) }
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

    private fun buildWindowTrackBlock(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        ev: WindowEventEval,
        isPrimary: Boolean
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val block = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, if (isPrimary) dp(2) else dp(12), 0, 0)
        }

        val labelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftTitle = if (ev.isRise) {
            "🌇 Salida ${ev.moonTimeStr} · Atard. ${ev.sunTimeStr}"
        } else {
            "🌅 Puesta ${ev.moonTimeStr} · Aman. ${ev.sunTimeStr}"
        }
        labelRow.addView(TextView(context).apply {
            text = leftTitle
            textSize = 11.5f
            typeface = if (isPrimary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(palette.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                marginEnd = dp(8)
            }
        })

        val statusTxt: String
        val statusColor: Int
        if (!ev.isAvailable) {
            statusTxt = "Sin cruce hoy"
            statusColor = palette.textMuted
        } else if (ev.isInside) {
            statusTxt = "${formatSignedOffset(ev.diffMins)} · ✅ Dentro"
            statusColor = palette.greenText
        } else if (ev.distanceOutsideMins <= 90) {
            statusTxt = "${formatSignedOffset(ev.diffMins)} · a ${formatDuration(ev.distanceOutsideMins)}"
            statusColor = palette.amberText
        } else {
            statusTxt = "${formatSignedOffset(ev.diffMins)} · a ${formatDuration(ev.distanceOutsideMins)}"
            statusColor = palette.textMuted
        }

        labelRow.addView(TextView(context).apply {
            text = statusTxt
            textSize = 11f
            isSingleLine = true
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(statusColor)
        })
        block.addView(labelRow)

        if (ev.isAvailable) {
            val gauge = PhotoWindowGaugeView(context, ev, palette).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(36)
                ).apply { topMargin = dp(4) }
            }
            block.addView(gauge)
        }

        return block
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

            val padL = dpF(34f)
            val padR = dpF(14f)
            val padT = dpF(32f)
            val padB = dpF(42f)
            val chartW = w - padL - padR
            val chartH = h - padT - padB

            val maxPointAlt = arcData.points.maxOf { it.altDeg }
            val minPointAlt = arcData.points.minOf { it.altDeg }
            val maxAlt = max(48.0, maxPointAlt + 12.0).coerceAtMost(95.0)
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

            // Líneas horizontales de referencia (+30°, +60°)
            gridPaint.color = if (palette.isDark) Color.argb(60, 148, 163, 184) else Color.argb(70, 100, 116, 139)
            textPaint.textSize = dpF(12f)
            textPaint.color = palette.textMuted
            textPaint.textAlign = Paint.Align.RIGHT
            for (deg in listOf(30, 60)) {
                if (deg < maxAlt - 4.0) {
                    val yg = yOf(deg.toDouble())
                    canvas.drawLine(padL, yg, w - padR, yg, gridPaint)
                    canvas.drawText("${deg}°", padL - dpF(5f), yg + dpF(4f), textPaint)
                }
            }
            // Etiqueta 0°
            canvas.drawText("0°", padL - dpF(5f), yHorizon + dpF(4f), textPaint)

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

            // Marcadores de Salida, Puesta y Culminación
            val riseX = arcData.riseEvent?.let { xOf(it.epochSec) }

            boldTextPaint.textSize = dpF(13f)
            textPaint.textSize = dpF(12f)

            arcData.riseEvent?.let { ev ->
                val ex = xOf(ev.epochSec)
                dotPaint.color = if (palette.isDark) Color.parseColor("#34D399") else Color.parseColor("#059669")
                canvas.drawCircle(ex, yHorizon, dpF(4f), dotPaint)
                val azInt = ((ev.azDeg.roundToInt() % 360) + 360) % 360
                val lbl1 = "↗ ${ev.timeLabel}"
                val lbl2 = MainActivityHelper.azimuthToCardinal(azInt)
                val drawX = ex.coerceIn(padL + dpF(38f), w - padR - dpF(40f))
                boldTextPaint.textAlign = Paint.Align.CENTER
                boldTextPaint.color = dotPaint.color
                canvas.drawText(lbl1, drawX, h - padB + dpF(17f), boldTextPaint)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = palette.textMuted
                canvas.drawText(lbl2, drawX, h - padB + dpF(34f), textPaint)
            }

            arcData.setEvent?.let { ev ->
                val ex = xOf(ev.epochSec)
                val tooCloseToRise = riseX != null && abs(ex - riseX) < dpF(78f)
                dotPaint.color = if (palette.isDark) Color.parseColor("#F87171") else Color.parseColor("#DC2626")
                canvas.drawCircle(ex, yHorizon, dpF(4f), dotPaint)
                if (!tooCloseToRise) {
                    val azInt = ((ev.azDeg.roundToInt() % 360) + 360) % 360
                    val lbl1 = "↘ ${ev.timeLabel}"
                    val lbl2 = MainActivityHelper.azimuthToCardinal(azInt)
                    val drawX = ex.coerceIn(padL + dpF(40f), w - padR - dpF(38f))
                    boldTextPaint.textAlign = Paint.Align.CENTER
                    boldTextPaint.color = dotPaint.color
                    canvas.drawText(lbl1, drawX, h - padB + dpF(17f), boldTextPaint)
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = palette.textMuted
                    canvas.drawText(lbl2, drawX, h - padB + dpF(34f), textPaint)
                }
            }

            val nowX = xOf(arcData.nowSec)
            val nowY = yOf(arcData.nowAltDeg)

            arcData.peakEvent?.let { pk ->
                val px = xOf(pk.epochSec)
                val py = yOf(pk.altDeg)
                dotPaint.color = if (palette.isDark) Color.parseColor("#FDE68A") else Color.parseColor("#B45309")
                canvas.drawCircle(px, py, dpF(3.2f), dotPaint)
                // Mostrar etiqueta de pico solo si no choca con la pastilla de "Ahora"
                if (abs(px - nowX) > dpF(84f) || abs(py - nowY) > dpF(34f)) {
                    textPaint.textSize = dpF(12f)
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = palette.textMuted
                    val pkLbl = String.format(ES_LOCALE, "Máx +%.0f° · %s", pk.altDeg, pk.timeLabel)
                    val labelX = px.coerceIn(padL + dpF(52f), w - padR - dpF(52f))
                    canvas.drawText(pkLbl, labelX, max(dpF(15f), py - dpF(8f)), textPaint)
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

            // Pastilla flotante «Ahora · Azimut · Elevación»
            val azInt = ((arcData.nowAzDeg.roundToInt() % 360) + 360) % 360
            val altSign = if (arcData.nowAltDeg >= 0) "+" else ""
            val pillText = String.format(
                ES_LOCALE,
                "Ahora · %s · %s%.0f°",
                MainActivityHelper.azimuthToCardinal(azInt),
                altSign,
                arcData.nowAltDeg
            )
            boldTextPaint.textSize = dpF(12.5f)
            boldTextPaint.textAlign = Paint.Align.CENTER
            val textW = boldTextPaint.measureText(pillText)
            val pillW = textW + dpF(18f)
            val pillH = dpF(24f)

            val pillCx = nowX.coerceIn(padL + pillW / 2f, w - padR - pillW / 2f)
            val placeAbove = nowY - moonR - dpF(7f) - pillH >= dpF(2f)
            val pillTop = if (placeAbove) nowY - moonR - dpF(7f) - pillH else min(h - padB - pillH - dpF(2f), nowY + moonR + dpF(7f))
            val pillRect = RectF(pillCx - pillW / 2f, pillTop, pillCx + pillW / 2f, pillTop + pillH)

            pillBgPaint.color = if (palette.isDark) Color.parseColor("#0F172A") else Color.parseColor("#FFFFFF")
            pillBorderPaint.color = if (arcData.nowAltDeg >= 0.0) {
                if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
            } else {
                palette.cardBorder
            }
            canvas.drawRoundRect(pillRect, dpF(11f), dpF(11f), pillBgPaint)
            canvas.drawRoundRect(pillRect, dpF(11f), dpF(11f), pillBorderPaint)

            boldTextPaint.color = palette.textPrimary
            canvas.drawText(pillText, pillCx, pillTop + pillH * 0.70f, boldTextPaint)
        }
    }

    // =========================================================================
    // VISTA 3: BARRA DE PRECISIÓN «VENTANA FOTO LUNA» (DE UN VISTAZO)
    // =========================================================================
    private class PhotoWindowGaugeView(
        context: Context,
        private val eval: WindowEventEval,
        private val palette: AppThemeHelper.AppPalette
    ) : View(context) {

        private val d = context.resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val windowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.2f)
        }
        private val sunTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeWidth = dpF(1.6f)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.8f)
        }
        private val tickTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dpF(9.5f)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= dpF(40f)) return

            val padX = dpF(8f)
            val barY = dpF(11f)
            val barH = dpF(8f)
            val barW = w - padX * 2f

            // Escala dinámica: ±6h por defecto, o ±12h si la luna o el margen supera 5.5h
            val maxExtentMins = max(
                abs(eval.diffMins),
                max(eval.beforeMarginMins, eval.afterMarginMins)
            )
            val halfRangeMins = if (maxExtentMins > 330) 720f else 360f
            val rangeHoursLbl = if (halfRangeMins > 400f) "12h" else "6h"

            fun xOfMins(m: Float): Float {
                val frac = ((m + halfRangeMins) / (2f * halfRangeMins)).coerceIn(0f, 1f)
                return padX + frac * barW
            }

            // Pista base
            trackPaint.color = if (palette.isDark) Color.parseColor("#1E293B") else Color.parseColor("#E2E8F0")
            val barRect = RectF(padX, barY - barH / 2f, w - padX, barY + barH / 2f)
            canvas.drawRoundRect(barRect, barH / 2f, barH / 2f, trackPaint)

            // Zona VERDE de ventana configurada [-before, +after]
            val winL = xOfMins(-eval.beforeMarginMins.toFloat())
            val winR = xOfMins(eval.afterMarginMins.toFloat())
            windowPaint.color = if (palette.isDark) Color.parseColor("#15803D") else Color.parseColor("#48BB78")
            val winRect = RectF(winL, barY - barH / 2f, max(winL + dpF(3f), winR), barY + barH / 2f)
            canvas.drawRoundRect(winRect, barH / 2f, barH / 2f, windowPaint)

            // Línea de brecha hasta el borde más cercano cuando está fuera de ventana
            val moonX = xOfMins(eval.diffMins.toFloat())
            val isClose = !eval.isInside && eval.distanceOutsideMins <= 90
            if (!eval.isInside) {
                val nearestEdgeX = if (eval.diffMins < -eval.beforeMarginMins) winL else winR
                gapPaint.color = if (isClose) {
                    if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D69E2E")
                } else {
                    if (palette.isDark) Color.parseColor("#60A5FA") else Color.parseColor("#4A5568")
                }
                canvas.drawLine(moonX, barY, nearestEdgeX, barY, gapPaint)
            }

            // Marca central del Sol (0h)
            val sunX = xOfMins(0f)
            sunTickPaint.color = if (palette.isDark) Color.parseColor("#FDE047") else Color.parseColor("#DD6B20")
            canvas.drawLine(sunX, barY - dpF(6f), sunX, barY + dpF(6f), sunTickPaint)

            // Punto de la Luna actual en la pista
            val dotColor = when {
                eval.isInside -> if (palette.isDark) Color.parseColor("#4ADE80") else Color.parseColor("#2F855A")
                isClose -> if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D69E2E")
                else -> if (palette.isDark) Color.parseColor("#93C5FD") else Color.parseColor("#2B6CB0")
            }
            dotPaint.color = dotColor
            dotRingPaint.color = if (palette.isDark) Color.parseColor("#0F172A") else Color.WHITE
            canvas.drawCircle(moonX, barY, dpF(5.5f), dotPaint)
            canvas.drawCircle(moonX, barY, dpF(5.5f), dotRingPaint)

            // Etiquetas inferiores (-6h, ☀️ Sol, +6h)
            val textY = h - dpF(2f)
            tickTextPaint.color = palette.textMuted
            tickTextPaint.textAlign = Paint.Align.LEFT
            canvas.drawText("-$rangeHoursLbl", padX, textY, tickTextPaint)

            tickTextPaint.textAlign = Paint.Align.CENTER
            val sunLabel = if (eval.isRise) "☀️ Atardecer" else "☀️ Amanecer"
            canvas.drawText(sunLabel, sunX, textY, tickTextPaint)

            tickTextPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("+$rangeHoursLbl", w - padX, textY, tickTextPaint)
        }
    }
}
