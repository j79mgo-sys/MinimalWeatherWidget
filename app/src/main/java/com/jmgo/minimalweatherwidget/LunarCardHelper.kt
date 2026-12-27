package com.jmgo.minimalweatherwidget

import android.app.DatePickerDialog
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

    private val LOCAL_ZONE: ZoneId
        get() = ZoneId.systemDefault()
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
        val peakEvent: ArcEvent?,
        val isLiveToday: Boolean = true,
        val referenceLabel: String = "Ahora"
    )

    data class NightSkyEval(
        val score: Int,
        val level: Int, // 0=Excelente, 1=Bueno, 2=Regular, 3=Desfavorable
        val badgeText: String,
        val headlineText: String,
        val avgCloudPct: Int?, // null if >7d outside forecast
        val highCloudPct: Int?,
        val moonIllumPct: Int,
        val moonAboveAtNight: Boolean,
        val darkWindowText: String,
        val adviceText: String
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

    data class MoonTileStatus(
        val headerBadge: String,
        val isInWindowToday: Boolean
    )

    fun getMoonTileStatus(
        context: Context,
        lat: Double,
        lon: Double,
        hourlyItems: List<MainActivity.TimelineItem>
    ): MoonTileStatus {
        val nowZdt = ZonedDateTime.now(LOCAL_ZONE)
        val today = nowZdt.toLocalDate()
        val (_, nowAz) = MainActivityHelper.getMoonAltAz(nowZdt, lat, lon)
        val (illumNow, _) = MainActivityHelper.getMoonIlluminationAndPhase(nowZdt)
        val todayMoon = MainActivityHelper.calculateAccurateMoonData(today, lat, lon)
        val todaySun = MainActivityHelper.calculateSunTimesStatic(today, lat, lon)
        val window = MainActivityHelper.getLunarPhotoWindow(context)

        val nowAzInt = ((nowAz.roundToInt() % 360) + 360) % 360
        val nowAzLabel = AppLang.azimuthToCardinal(nowAzInt, context)

        val todayIso = today.toString()
        val riseCloud = if (todayMoon.riseTotalMins >= 0) findCloudCover(hourlyItems, todayIso, todayMoon.riseHour) else -1
        val setCloud = if (todayMoon.setTotalMins >= 0) findCloudCover(hourlyItems, todayIso, todayMoon.setHour) else -1
        val riseAz = if (todayMoon.riseTotalMins >= 0) {
            val z = today.atStartOfDay(LOCAL_ZONE).plusMinutes(todayMoon.riseTotalMins.toLong())
            ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
        } else 90
        val setAz = if (todayMoon.setTotalMins >= 0) {
            val z = today.atStartOfDay(LOCAL_ZONE).plusMinutes(todayMoon.setTotalMins.toLong())
            ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
        } else 270

        val riseEvalToday = evaluateWindowEvent(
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
        val setEvalToday = evaluateWindowEvent(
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
        val isInWindowToday = riseEvalToday.isInside || setEvalToday.isInside
        val headerBadge = when {
            isInWindowToday -> AppLang.tr(context, "📷 En ventana", "📷 In window")
            nextOptimal != null && nextOptimal.daysAhead == 1 -> AppLang.tr(context, "📷 Mañana", "📷 Tomorrow")
            else -> "$illumNow% · $nowAzLabel"
        }
        return MoonTileStatus(headerBadge = headerBadge, isInWindowToday = isInWindowToday)
    }

    fun openFullscreen(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        lat: Double,
        lon: Double,
        hourlyItems: List<MainActivity.TimelineItem>
    ) {
        val nowZdt = ZonedDateTime.now(LOCAL_ZONE)
        val today = nowZdt.toLocalDate()
        val window = MainActivityHelper.getLunarPhotoWindow(context)
        val nextOptimal = findNextOptimalWindow(today, nowZdt, lat, lon, window)
        val status = getMoonTileStatus(context, lat, lon, hourlyItems)
        showMoonFullscreenDialog(
            context = context,
            palette = palette,
            headerBadge = status.headerBadge,
            isInWindow = status.isInWindowToday,
            lat = lat,
            lon = lon,
            hourlyItems = hourlyItems,
            window = window,
            nextOptimal = nextOptimal,
            initialDate = today
        )
    }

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

        val nowZdt = ZonedDateTime.now(LOCAL_ZONE)
        val today = nowZdt.toLocalDate()
        val (_, nowAz) = MainActivityHelper.getMoonAltAz(nowZdt, lat, lon)
        val (illumNow, _) = MainActivityHelper.getMoonIlluminationAndPhase(nowZdt)
        val todayMoon = MainActivityHelper.calculateAccurateMoonData(today, lat, lon)
        val todaySun = MainActivityHelper.calculateSunTimesStatic(today, lat, lon)
        val window = MainActivityHelper.getLunarPhotoWindow(context)

        val nowAzInt = ((nowAz.roundToInt() % 360) + 360) % 360
        val nowAzLabel = AppLang.azimuthToCardinal(nowAzInt, context)

        val todayIso = today.toString()
        val riseCloud = if (todayMoon.riseTotalMins >= 0) findCloudCover(hourlyItems, todayIso, todayMoon.riseHour) else -1
        val setCloud = if (todayMoon.setTotalMins >= 0) findCloudCover(hourlyItems, todayIso, todayMoon.setHour) else -1
        val riseAz = if (todayMoon.riseTotalMins >= 0) {
            val z = today.atStartOfDay(LOCAL_ZONE).plusMinutes(todayMoon.riseTotalMins.toLong())
            ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
        } else 90
        val setAz = if (todayMoon.setTotalMins >= 0) {
            val z = today.atStartOfDay(LOCAL_ZONE).plusMinutes(todayMoon.setTotalMins.toLong())
            ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
        } else 270

        val riseEvalToday = evaluateWindowEvent(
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
        val setEvalToday = evaluateWindowEvent(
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

        val headerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            isClickable = true
            isFocusable = true
        }

        val isInWindowToday = riseEvalToday.isInside || setEvalToday.isInside
        val headerBadge = when {
            isInWindowToday -> AppLang.tr(context, "📷 En ventana", "📷 In window")
            nextOptimal != null && nextOptimal.daysAhead == 1 -> AppLang.tr(context, "📷 Mañana", "📷 Tomorrow")
            else -> "$illumNow% · $nowAzLabel"
        }

        val tvTitle = TextView(context).apply {
            text = AppLang.tr(context, "🌙 Luna", "🌙 Moon")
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
            contentDescription = AppLang.tr(context, "Pantalla completa", "Full screen")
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
                if (isInWindowToday) palette.greenText
                else palette.textMuted
            )
            setPadding(dp(6), dp(1), dp(6), dp(1))
            if (isInWindowToday) {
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

        var currentSelectedDate = today

        val body = buildMoonBodyContent(
            context = context,
            palette = palette,
            lat = lat,
            lon = lon,
            hourlyItems = hourlyItems,
            window = window,
            nextOptimal = nextOptimal,
            initialDate = currentSelectedDate,
            onDateSelected = { currentSelectedDate = it },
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
                isInWindow = isInWindowToday,
                lat = lat,
                lon = lon,
                hourlyItems = hourlyItems,
                window = window,
                nextOptimal = nextOptimal,
                initialDate = currentSelectedDate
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
        hourlyItems: List<MainActivity.TimelineItem>,
        window: MainActivityHelper.LunarPhotoWindow,
        nextOptimal: NextOptimalWindow?,
        initialDate: LocalDate,
        onDateSelected: ((LocalDate) -> Unit)? = null,
        isFullscreen: Boolean
    ): LinearLayout {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val innerBoxBg = palette.surfaceMuted
        val innerBoxBorder = palette.cardBorder
        val today = ZonedDateTime.now(LOCAL_ZONE).toLocalDate()

        var selectedDate = initialDate
        var showSun = prefs.getBoolean("moon_compass_show_sun", true)

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Contenedores dinámicos para re-renderizar limpiamente al cambiar de fecha
        val topPlannerSlot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val block1Slot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val block2Slot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val block3Slot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        body.addView(topPlannerSlot)
        body.addView(block1Slot)
        body.addView(block2Slot)
        body.addView(block3Slot)

        fun formatSelectorDateLabel(date: LocalDate): String {
            val loc = AppLang.locale(context)
            val fmt = DateTimeFormatter.ofPattern("EEE d MMM", loc)
            val formatted = date.format(fmt).replaceFirstChar { it.uppercase() }
            return when (date) {
                today -> "${AppLang.tr(context, "Hoy", "Today")} · $formatted"
                today.plusDays(1) -> "${AppLang.tr(context, "Mañana", "Tomorrow")} · $formatted"
                today.minusDays(1) -> "${AppLang.tr(context, "Ayer", "Yesterday")} · $formatted"
                else -> formatted
            }
        }

        fun renderForDate(date: LocalDate) {
            selectedDate = date
            onDateSelected?.invoke(date)

            val nowZdt = ZonedDateTime.now(LOCAL_ZONE)
            val isToday = date == today
            val selArc = computeMoonArc(context, nowZdt, date, lat, lon)
            val refZdt = Instant.ofEpochSecond(selArc.nowSec).atZone(LOCAL_ZONE)
            val (selIllum, selPhaseAngle) = MainActivityHelper.getMoonIlluminationAndPhase(refZdt)
            val selAzInt = ((selArc.nowAzDeg.roundToInt() % 360) + 360) % 360
            val selAzLabel = AppLang.azimuthToCardinal(selAzInt, context)
            val sunAz = MainActivityHelper.calculateSunAzimuths(date, lat, lon)

            val selMoon = MainActivityHelper.calculateAccurateMoonData(date, lat, lon)
            val selSun = MainActivityHelper.calculateSunTimesStatic(date, lat, lon)
            val selIso = date.toString()
            val riseCloud = if (selMoon.riseTotalMins >= 0) findCloudCover(hourlyItems, selIso, selMoon.riseHour) else -1
            val setCloud = if (selMoon.setTotalMins >= 0) findCloudCover(hourlyItems, selIso, selMoon.setHour) else -1
            val riseAz = if (selMoon.riseTotalMins >= 0) {
                val z = date.atStartOfDay(LOCAL_ZONE).plusMinutes(selMoon.riseTotalMins.toLong())
                ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
            } else 90
            val setAz = if (selMoon.setTotalMins >= 0) {
                val z = date.atStartOfDay(LOCAL_ZONE).plusMinutes(selMoon.setTotalMins.toLong())
                ((MainActivityHelper.getMoonAltAz(z, lat, lon).second.roundToInt() % 360) + 360) % 360
            } else 270

            val riseEval = evaluateWindowEvent(
                isRise = true,
                moonMins = selMoon.riseTotalMins,
                moonTimeStr = selMoon.riseTimeStr,
                sunMins = selSun.sunsetTotalMins,
                sunTimeStr = formatMins(selSun.sunsetTotalMins),
                beforeMins = window.sunsetBeforeMins,
                afterMins = window.sunsetAfterMins,
                cloudCover = riseCloud,
                moonAzDeg = riseAz
            )
            val setEval = evaluateWindowEvent(
                isRise = false,
                moonMins = selMoon.setTotalMins,
                moonTimeStr = selMoon.setTimeStr,
                sunMins = selSun.sunriseTotalMins,
                sunTimeStr = formatMins(selSun.sunriseTotalMins),
                beforeMins = window.sunriseBeforeMins,
                afterMins = window.sunriseAfterMins,
                cloudCover = setCloud,
                moonAzDeg = setAz
            )

            // ============================================================
            // BARRA SUPERIOR: Botón horizontal alargado "Planificador" + "RA"
            // ============================================================
            topPlannerSlot.removeAllViews()
            val topActionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val btnTopPlanner = TextView(context).apply {
                text = AppLang.tr(context, "🗺️ Planificador", "🗺️ Planner")
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    setColor(if (palette.isDark) Color.parseColor("#2563EB") else Color.parseColor("#2B6CB0"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), if (palette.isDark) Color.parseColor("#60A5FA") else Color.parseColor("#1D4ED8"))
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    LunarPhotoPlannerDialog.show(
                        context = context,
                        lat = lat,
                        lon = lon,
                        initialDate = date,
                        initialAzDeg = selArc.nowAzDeg,
                        initialAltDeg = selArc.nowAltDeg
                    )
                }
            }
            val btnTopAr = TextView(context).apply {
                text = AppLang.tr(context, "📷 RA", "📷 AR")
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = GradientDrawable().apply {
                    setColor(if (palette.isDark) Color.parseColor("#4F46E5") else Color.parseColor("#4338CA"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), if (palette.isDark) Color.parseColor("#818CF8") else Color.parseColor("#3730A3"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val initMin = if (isToday) {
                        nowZdt.hour * 60 + nowZdt.minute
                    } else if (selMoon.riseTotalMins in 0..1439) {
                        selMoon.riseTotalMins
                    } else {
                        21 * 60
                    }
                    val savedZoom = prefs.getFloat("lunar_planner_zoom_x", 1f).coerceIn(1f, 120f)
                    LunarArActivity.launch(
                        context = context,
                        lat = lat,
                        lon = lon,
                        date = date,
                        minuteOfDay = initMin,
                        zoomX = if (savedZoom > 10f) 5f else savedZoom
                    )
                }
            }
            topActionsRow.addView(btnTopPlanner)
            topActionsRow.addView(btnTopAr)
            topPlannerSlot.addView(topActionsRow)

            // ============================================================
            // BLOQUE 1: Selector de fecha + Elevación + Brújula en vivo
            // ============================================================
            block1Slot.removeAllViews()
            val arcContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(innerBoxBg)
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), innerBoxBorder)
                }
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }

            // Selector de fecha compacto: ◀  [📅 fecha]  ▶  [Hoy]
            val dateBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }

            fun makeNavBtn(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
                text = label
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentBlue)
                gravity = Gravity.CENTER
                setPadding(dp(11), dp(5), dp(11), dp(5))
                background = GradientDrawable().apply {
                    setColor(palette.cardBg)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), palette.cardBorder)
                }
                setOnClickListener { onClick() }
            }

            val btnPrevDay = makeNavBtn("◀") { renderForDate(date.minusDays(1)) }
            val btnNextDay = makeNavBtn("▶") { renderForDate(date.plusDays(1)) }

            val btnPickDate = TextView(context).apply {
                text = "📅 ${formatSelectorDateLabel(date)}"
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isToday) palette.textPrimary else palette.accentBlue)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = GradientDrawable().apply {
                    setColor(if (isToday) palette.cardBg else palette.accentBlueBg)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), if (isToday) palette.cardBorder else palette.accentBlueBorder)
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    DatePickerDialog(
                        context,
                        { _, year, month, dayOfMonth ->
                            renderForDate(LocalDate.of(year, month + 1, dayOfMonth))
                        },
                        date.year,
                        date.monthValue - 1,
                        date.dayOfMonth
                    ).show()
                }
            }

            dateBar.addView(btnPrevDay)
            dateBar.addView(btnPickDate)
            dateBar.addView(btnNextDay)

            if (!isToday) {
                dateBar.addView(TextView(context).apply {
                    text = AppLang.tr(context, "Hoy", "Today")
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.greenText)
                    gravity = Gravity.CENTER
                    setPadding(dp(9), dp(5), dp(9), dp(5))
                    background = GradientDrawable().apply {
                        setColor(palette.greenBg)
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(1), palette.greenBorder)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(6) }
                    setOnClickListener { renderForDate(today) }
                })
            }
            arcContainer.addView(dateBar)

            val arcHeaderRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), 0)
            }
            val titleCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                    marginEnd = dp(8)
                }
            }
            titleCol.addView(TextView(context).apply {
                text = AppLang.tr(context, "📈 Elevación", "📈 Elevation")
                textSize = 18.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                includeFontPadding = false
            })
            val (phaseNameSel, phaseEmojiSel) = classifyMoonPhase(context, selIllum, selPhaseAngle)
            titleCol.addView(TextView(context).apply {
                text = "$phaseEmojiSel $phaseNameSel · $selIllum%"
                textSize = 11.5f
                setTextColor(palette.textMuted)
            })
            arcHeaderRow.addView(titleCol)
            arcHeaderRow.addView(
                MoonPhaseDiscView(
                    context = context,
                    illuminationPct = selIllum,
                    phaseAngleDeg = selPhaseAngle,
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
                arcData = selArc,
                phaseAngleDeg = selPhaseAngle,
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

            val tvAimStatus = TextView(context).apply {
                text = AppLang.tr(context, "🧭 Activando brújula en vivo...", "🧭 Activating live compass...")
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
                    tvAimStatus.text = AppLang.tr(
                        context,
                        "🧭 Sin sensor magnético en este dispositivo (Norte arriba)",
                        "🧭 No magnetic sensor on this device (North up)"
                    )
                    tvAimStatus.setTextColor(palette.textMuted)
                    bg?.setColor(palette.surfaceMuted)
                    bg?.setStroke(dp(1), palette.cardBorder)
                    return
                }
                if (headingDeg == null) {
                    tvAimStatus.text = AppLang.tr(
                        context,
                        "🧭 Calibrando brújula... mueve suavemente el móvil",
                        "🧭 Calibrating compass... move phone gently"
                    )
                    tvAimStatus.setTextColor(palette.accentBlue)
                    bg?.setColor(palette.accentBlueBg)
                    bg?.setStroke(dp(1), palette.accentBlueBorder)
                    return
                }

                val hInt = ((headingDeg.roundToInt() % 360) + 360) % 360
                val hLabel = AppLang.azimuthToCardinal(hInt, context)
                val riseEv = selArc.riseEvent
                val riseDelta = riseEv?.let { angularDistanceDeg(headingDeg.toDouble(), it.azDeg) }
                val moonDelta = angularDistanceDeg(headingDeg.toDouble(), selArc.nowAzDeg)

                when {
                    riseEv != null && riseDelta != null && riseDelta <= 8.0 -> {
                        val rAzInt = ((riseEv.azDeg.roundToInt() % 360) + 360) % 360
                        val rDir = AppLang.azimuthToCardinal(rAzInt, context)
                        tvAimStatus.text = AppLang.tr(
                            context,
                            "🎯 ¡Apuntas a la salida lunar! ($rDir · ${riseEv.timeLabel})",
                            "🎯 Aiming at moonrise! ($rDir · ${riseEv.timeLabel})"
                        )
                        tvAimStatus.setTextColor(palette.greenText)
                        bg?.setColor(palette.greenBg)
                        bg?.setStroke(dp(1), palette.greenBorder)
                    }
                    selArc.nowAltDeg >= 0.0 && moonDelta <= 8.0 -> {
                        tvAimStatus.text = AppLang.tr(
                            context,
                            "🎯 ¡Apuntas a la Luna! ($selAzLabel)",
                            "🎯 Aiming at the Moon! ($selAzLabel)"
                        )
                        tvAimStatus.setTextColor(palette.amberText)
                        bg?.setColor(palette.amberBg)
                        bg?.setStroke(dp(1), palette.amberBorder)
                    }
                    riseEv != null -> {
                        tvAimStatus.text = AppLang.tr(
                            context,
                            "📱 Apuntas: $hLabel · Gira hacia ↗ Salida (${riseEv.timeLabel})",
                            "📱 Aiming: $hLabel · Turn to ↗ Rise (${riseEv.timeLabel})"
                        )
                        tvAimStatus.setTextColor(palette.accentBlue)
                        bg?.setColor(palette.accentBlueBg)
                        bg?.setStroke(dp(1), palette.accentBlueBorder)
                    }
                    else -> {
                        tvAimStatus.text = AppLang.tr(context, "📱 Apuntas: $hLabel", "📱 Aiming: $hLabel")
                        tvAimStatus.setTextColor(palette.accentBlue)
                        bg?.setColor(palette.accentBlueBg)
                        bg?.setStroke(dp(1), palette.accentBlueBorder)
                    }
                }
            }

            val compassView = MoonCompassView(
                context = context,
                arcData = selArc,
                sunAzimuths = sunAz,
                initialShowSun = showSun,
                lat = lat,
                lon = lon,
                illuminationPct = selIllum,
                phaseAngleDeg = selPhaseAngle,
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

            // Fila inferior de controles de la brújula: [☀️ Sol]  [♾️ Calibrar brújula]
            val compassActionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            }

            val btnToggleSun = TextView(context).apply {
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(11), dp(5), dp(11), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            }

            fun styleSunButton() {
                btnToggleSun.text = if (showSun) {
                    AppLang.tr(context, "☀️ Sol: Sí", "☀️ Sun: On")
                } else {
                    AppLang.tr(context, "☀️ Sol: No", "☀️ Sun: Off")
                }
                btnToggleSun.setTextColor(if (showSun) palette.amberText else palette.textMuted)
                btnToggleSun.background = GradientDrawable().apply {
                    setColor(if (showSun) palette.amberBg else palette.cardBg)
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), if (showSun) palette.amberBorder else palette.cardBorder)
                }
            }
            styleSunButton()
            btnToggleSun.setOnClickListener {
                showSun = !showSun
                prefs.edit().putBoolean("moon_compass_show_sun", showSun).apply()
                styleSunButton()
                compassView.setShowSun(showSun)
            }

            val btnCalibrate = TextView(context).apply {
                text = AppLang.tr(context, "♾️ Calibrar brújula", "♾️ Calibrate compass")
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
                setOnClickListener {
                    showCompassCalibrationDialog(context, palette)
                }
            }

            compassActionsRow.addView(btnToggleSun)
            compassActionsRow.addView(btnCalibrate)
            arcContainer.addView(compassActionsRow)
            block1Slot.addView(arcContainer)

            // ============================================================
            // BLOQUE 2: Ventana Foto Luna (con salto 1-toque a próxima ventana óptima)
            // ============================================================
            block2Slot.removeAllViews()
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
                text = AppLang.tr(context, "📷 Ventana Foto Luna", "📷 Moon Photo Window")
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
            })
            photoHeaderCol.addView(TextView(context).apply {
                val marginLbl = AppLang.tr(context, "Margen", "Margin")
                text = "$marginLbl: 🌅 -${fmtHours(window.sunriseBeforeMins)}/+${fmtHours(window.sunriseAfterMins)}  ·  🌇 -${fmtHours(window.sunsetBeforeMins)}/+${fmtHours(window.sunsetAfterMins)}"
                textSize = 11f
                setTextColor(palette.textMuted)
                setPadding(0, dp(2), 0, 0)
            })
            photoBox.addView(photoHeaderCol)
            photoBox.addView(
                buildPhotoVerdictBanner(
                    context = context,
                    palette = palette,
                    selectedDate = date,
                    today = today,
                    riseEval = riseEval,
                    setEval = setEval,
                    nextOptimal = nextOptimal,
                    onJumpToOptimalDate = { targetDate -> renderForDate(targetDate) }
                )
            )

            block2Slot.addView(photoBox)

            // ============================================================
            // BLOQUE 3: Cielo nocturno / Estrellas (Vía Láctea y observación)
            // ============================================================
            block3Slot.removeAllViews()
            val nightEval = evaluateNightSky(context, date, lat, lon, hourlyItems)
            block3Slot.addView(buildNightSkyBlock(context, palette, nightEval, date, today))
        }

        renderForDate(selectedDate)
        return body
    }

    private fun showMoonFullscreenDialog(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        headerBadge: String,
        isInWindow: Boolean,
        lat: Double,
        lon: Double,
        hourlyItems: List<MainActivity.TimelineItem>,
        window: MainActivityHelper.LunarPhotoWindow,
        nextOptimal: NextOptimalWindow?,
        initialDate: LocalDate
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

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(10))
        }
        topBar.addView(TextView(context).apply {
            text = AppLang.tr(context, "🌙 Luna", "🌙 Moon")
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
            text = AppLang.tr(context, "✕ Cerrar", "✕ Close")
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
            hourlyItems = hourlyItems,
            window = window,
            nextOptimal = nextOptimal,
            initialDate = initialDate,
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
            text = AppLang.tr(context, "♾️ Cómo calibrar la brújula", "♾️ How to calibrate the compass")
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, 0, 0, dp(8))
        })

        card.addView(CompassCalibrationDiagramView(context, palette).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(96)
            ).apply { bottomMargin = dp(10) }
        })

        val steps = listOf(
            AppLang.tr(context, "1. Traza un ocho en el aire (∞)", "1. Trace a figure-8 in the air (∞)") to
                AppLang.tr(
                    context,
                    "Sujeta el móvil frente a ti y muévelo despacio dibujando un ocho tumbado (∞) unas 2 o 3 veces seguidas.",
                    "Hold the phone in front of you and slowly draw a sideways figure-8 (∞) 2 or 3 times."
                ),
            AppLang.tr(context, "2. Gira la muñeca en los 3 ejes", "2. Tilt across all 3 axes") to
                AppLang.tr(
                    context,
                    "Mientras haces el ocho, inclina el teléfono hacia delante y atrás y gíralo suavemente a ambos lados para recalibrar el magnetómetro.",
                    "While tracing the figure-8, tilt the phone forward, backward, and side to side to recalibrate the magnetometer."
                ),
            AppLang.tr(context, "3. Evita interferencias magnéticas", "3. Avoid magnetic interference") to
                AppLang.tr(
                    context,
                    "Aléjate de fundas con imán, soportes metálicos, altavoces o cables eléctricos mientras apuntas al horizonte.",
                    "Stay away from magnetic cases, metal mounts, speakers, or power cables while aiming at the horizon."
                )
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
            text = AppLang.tr(context, "Entendido", "Got it")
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
        selectedDate: LocalDate,
        today: LocalDate,
        riseEval: WindowEventEval,
        setEval: WindowEventEval,
        nextOptimal: NextOptimalWindow?,
        onJumpToOptimalDate: (LocalDate) -> Unit
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()
        val isToday = selectedDate == today

        val closest = listOf(riseEval, setEval)
            .filter { it.isAvailable }
            .minByOrNull { it.distanceOutsideMins }

        val isInsideSel = closest != null && closest.isInside
        val isCloseSel = closest != null && !closest.isInside && closest.distanceOutsideMins <= 90

        val bgColor = when {
            isInsideSel -> palette.greenBg
            isCloseSel -> palette.amberBg
            else -> palette.accentBlueBg
        }
        val borderColor = when {
            isInsideSel -> palette.greenBorder
            isCloseSel -> palette.amberBorder
            else -> palette.accentBlueBorder
        }
        val titleColor = when {
            isInsideSel -> palette.greenText
            isCloseSel -> palette.amberText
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
            val countdownPart = if (isToday && nextOptimal != null && nextOptimal.daysAhead == 0 && nextOptimal.minutesUntilEvent > 0) {
                " · ${AppLang.tr(context, "En", "In")} ${formatDuration(nextOptimal.minutesUntilEvent)}"
            } else ""
            val inWinTitle = if (isToday) {
                AppLang.tr(context, "✅ ¡En ventana hoy!", "✅ In photo window today!")
            } else {
                val fmt = DateTimeFormatter.ofPattern("d MMM", AppLang.locale(context))
                AppLang.tr(
                    context,
                    "✅ ¡En ventana el ${selectedDate.format(fmt)}!",
                    "✅ In photo window on ${selectedDate.format(fmt)}!"
                )
            }
            banner.addView(TextView(context).apply {
                text = "$inWinTitle$countdownPart"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(titleColor)
            })
            val evIcon = if (closest.isRise) {
                AppLang.tr(context, "🌇 Salida lunar", "🌇 Moonrise")
            } else {
                AppLang.tr(context, "🌅 Puesta lunar", "🌅 Moonset")
            }
            val sunName = if (closest.isRise) {
                AppLang.tr(context, "atardecer", "sunset")
            } else {
                AppLang.tr(context, "amanecer", "sunrise")
            }
            banner.addView(TextView(context).apply {
                text = "$evIcon ${closest.moonTimeStr} (${formatSignedOffset(closest.diffMins)} vs $sunName)"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, dp(5), 0, 0)
            })
            val cloudText = when {
                closest.cloudCover in 0..34 -> AppLang.tr(context, "☀️ ${closest.cloudCover}% nubes (cielo despejado)", "☀️ ${closest.cloudCover}% clouds (clear sky)")
                closest.cloudCover in 35..64 -> AppLang.tr(context, "⛅ ${closest.cloudCover}% nubes (aprovechable)", "⛅ ${closest.cloudCover}% clouds (partly cloudy)")
                closest.cloudCover >= 65 -> AppLang.tr(context, "☁️ ${closest.cloudCover}% nubes (muy nuboso)", "☁️ ${closest.cloudCover}% clouds (mostly cloudy)")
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
                0 -> AppLang.tr(context, "📅 Próxima ventana: Hoy", "📅 Next window: Today")
                1 -> AppLang.tr(context, "📅 Próxima ventana: Mañana", "📅 Next window: Tomorrow")
                else -> AppLang.tr(
                    context,
                    "📅 Próxima ventana: En ${nextOptimal.daysAhead} días",
                    "📅 Next window: In ${nextOptimal.daysAhead} days"
                )
            }
            banner.addView(TextView(context).apply {
                text = whenHeadline
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(titleColor)
            })

            val fmt = DateTimeFormatter.ofPattern("EEE d MMM", AppLang.locale(context))
            val dateStr = nextOptimal.date.format(fmt).replaceFirstChar { it.uppercase() }
            banner.addView(TextView(context).apply {
                text = "📆 $dateStr  ·  ${nextOptimal.phaseEmoji} ${nextOptimal.illumination}%"
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, dp(6), 0, 0)
            })

            val evIcon = if (nextOptimal.isRise) {
                AppLang.tr(context, "🌇 Salida", "🌇 Rise")
            } else {
                AppLang.tr(context, "🌅 Puesta", "🌅 Set")
            }
            val sunName = if (nextOptimal.isRise) {
                AppLang.tr(context, "atardecer", "sunset")
            } else {
                AppLang.tr(context, "amanecer", "sunrise")
            }
            banner.addView(TextView(context).apply {
                text = "$evIcon ${nextOptimal.moonTimeStr} (${formatSignedOffset(nextOptimal.diffMins)} vs $sunName)"
                textSize = 14f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(4), 0, 0)
            })

            if (nextOptimal.date != selectedDate) {
                banner.addView(TextView(context).apply {
                    text = AppLang.tr(
                        context,
                        "🧭 Toca aquí para simular la brújula ese día →",
                        "🧭 Tap here to preview compass for that day →"
                    )
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(palette.accentBlue)
                    setPadding(0, dp(6), 0, 0)
                })
                banner.isClickable = true
                banner.isFocusable = true
                banner.setOnClickListener {
                    onJumpToOptimalDate(nextOptimal.date)
                }
            }
        } else {
            banner.addView(TextView(context).apply {
                text = AppLang.tr(context, "📅 Sin ventana en los próximos 30 días", "📅 No window in the next 30 days")
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(titleColor)
            })
            banner.addView(TextView(context).apply {
                text = AppLang.tr(context, "Puedes ampliar el margen en ⚙️ Ajustes.", "You can widen the margin in ⚙️ Settings.")
                textSize = 13.5f
                setTextColor(palette.textSecondary)
                setPadding(0, dp(4), 0, 0)
            })
        }

        return banner
    }

    // =========================================================================
    // BLOQUE 3: MODO CIELO NOCTURNO / ESTRELLAS (VÍA LÁCTEA Y OBSERVACIÓN)
    // =========================================================================
    private fun evaluateNightSky(
        context: Context,
        date: LocalDate,
        lat: Double,
        lon: Double,
        hourlyItems: List<MainActivity.TimelineItem>
    ): NightSkyEval {
        val dateIso = date.toString()
        val nextIso = date.plusDays(1).toString()

        val nightItems = hourlyItems.filter { item ->
            if (item.isAstroEvent) return@filter false
            val h = item.hour.toIntOrNull() ?: return@filter false
            (item.itemDate == dateIso && h >= 21) || (item.itemDate == nextIso && h <= 5)
        }

        // Muestra astronómica de la Luna durante la noche (22:00 a 04:00)
        val nightStart = date.atStartOfDay(LOCAL_ZONE).plusHours(22)
        val moonAlts = (0..6).map { idx ->
            MainActivityHelper.getMoonAltAz(nightStart.plusHours(idx.toLong()), lat, lon).first
        }
        val midnight = date.plusDays(1).atStartOfDay(LOCAL_ZONE)
        val (moonIllum, _) = MainActivityHelper.getMoonIlluminationAndPhase(midnight)
        val maxMoonAlt = moonAlts.maxOrNull() ?: -10.0
        val moonAboveCount = moonAlts.count { it > 2.0 }
        val moonAboveAtNight = moonAboveCount > 0

        // Determinar franja sin Luna (oscuridad lunar)
        val darkSlots = moonAlts.mapIndexedNotNull { idx, alt -> if (alt <= 2.0) (22 + idx) % 24 else null }
        val darkWindowText = when {
            moonIllum <= 15 || darkSlots.size >= 6 -> AppLang.tr(context, "Toda la noche oscura", "Dark all night")
            darkSlots.isNotEmpty() -> {
                val hStart = String.format(Locale.US, "%02d:00", darkSlots.first())
                val hEnd = String.format(Locale.US, "%02d:00", (darkSlots.last() + 1) % 24)
                AppLang.tr(context, "Sin Luna: $hStart–$hEnd", "Moon-free: $hStart–$hEnd")
            }
            else -> AppLang.tr(context, "Luna presente toda la noche", "Moon up all night")
        }

        val avgCloud: Int? = if (nightItems.isNotEmpty()) {
            nightItems.map { it.cloudCover.coerceIn(0, 100) }.average().roundToInt()
        } else null
        val highCloudsList = nightItems.mapNotNull { if (it.cloudHigh >= 0) it.cloudHigh else null }
        val highCloudAvg: Int? = if (highCloudsList.isNotEmpty()) highCloudsList.average().roundToInt() else null
        val lowCloudAvg: Int? = nightItems.mapNotNull { if (it.cloudLow >= 0) it.cloudLow else null }
            .takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        val hasRain = nightItems.any { item ->
            val mm = item.rainLiters.replace(",", ".").replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: 0.0
            mm >= 0.2 || item.rainProb >= 55
        }
        val maxRainProb = nightItems.maxOfOrNull { it.rainProb } ?: 0

        val moonPenalty = if (moonAboveAtNight) {
            val presenceFactor = moonAboveCount / 7.0
            val glare = (moonIllum / 100.0) * 32.0 * presenceFactor
            if (maxMoonAlt > 15.0) glare.roundToInt() else (glare * 0.65).roundToInt()
        } else 0

        val score = if (avgCloud != null) {
            val cloudPen = (avgCloud * 0.85).roundToInt()
            val rainPen = when {
                hasRain -> 35
                maxRainProb >= 30 -> 12
                else -> 0
            }
            (100 - cloudPen - rainPen - moonPenalty).coerceIn(0, 100)
        } else {
            (100 - moonPenalty).coerceIn(35, 100)
        }

        val level = when {
            avgCloud != null && (avgCloud >= 75 || hasRain) -> 3
            score >= 74 -> 0
            score >= 52 -> 1
            score >= 30 -> 2
            else -> 3
        }

        val badgeText = when (level) {
            0 -> AppLang.tr(context, "🌌 Excelente", "🌌 Excellent")
            1 -> AppLang.tr(context, "✨ Bueno", "✨ Good")
            2 -> AppLang.tr(context, "⛅ Regular", "⛅ Fair")
            else -> AppLang.tr(context, "☁️ Desfavorable", "☁️ Poor")
        }

        val headlineText = when {
            avgCloud == null -> when {
                moonIllum <= 20 || !moonAboveAtNight -> AppLang.tr(
                    context,
                    "Oscuridad lunar ideal para Vía Láctea",
                    "Ideal dark Moon phase for Milky Way"
                )
                moonIllum <= 55 -> AppLang.tr(
                    context,
                    "Buena fase lunar para estrellas",
                    "Good lunar phase for stargazing"
                )
                else -> AppLang.tr(
                    context,
                    "Luna brillante esa noche ($moonIllum%)",
                    "Bright Moon that night ($moonIllum%)"
                )
            }
            level == 0 -> AppLang.tr(
                context,
                "Cielo limpio y oscuro · Ideal para Vía Láctea",
                "Clear dark sky · Ideal for Milky Way"
            )
            level == 1 -> AppLang.tr(
                context,
                "Buen cielo para estrellas y constelaciones",
                "Good sky for stars & constellations"
            )
            level == 2 -> AppLang.tr(
                context,
                "Nubes parciales o brillo lunar moderado",
                "Partial clouds or moderate moonlight"
            )
            else -> AppLang.tr(
                context,
                if (hasRain) "Lluvia o cielo cubierto esta noche" else "Cielo muy cubierto esta noche",
                if (hasRain) "Rain or overcast sky tonight" else "Heavily overcast sky tonight"
            )
        }

        val adviceText = when {
            avgCloud == null -> AppLang.tr(
                context,
                "La previsión de nubes está disponible hasta 7 días vista. $darkWindowText.",
                "Cloud cover forecast is available within 7 days. $darkWindowText."
            )
            hasRain -> AppLang.tr(
                context,
                "Posibilidad de precipitación nocturna (máx. $maxRainProb%). No recomendado para equipo óptico.",
                "Chance of overnight rain (max $maxRainProb%). Not recommended for optics."
            )
            highCloudAvg != null && lowCloudAvg != null && highCloudAvg >= 45 && lowCloudAvg <= 20 && avgCloud <= 55 -> AppLang.tr(
                context,
                "Predominan nubes altas ($highCloudAvg%): las estrellas brillantes serán visibles entre velos.",
                "Mostly high cirrus clouds ($highCloudAvg%): bright stars will peek through thin haze."
            )
            level == 0 -> AppLang.tr(
                context,
                "Condiciones óptimas para astrofotografía y cielo profundo. $darkWindowText.",
                "Optimal conditions for astrophotography and deep sky. $darkWindowText."
            )
            level == 1 && moonIllum >= 50 && moonAboveAtNight -> AppLang.tr(
                context,
                "Cielo despejado, pero la Luna ($moonIllum%) lavará la Vía Láctea. $darkWindowText.",
                "Clear sky, but moonlight ($moonIllum%) will wash out the Milky Way. $darkWindowText."
            )
            level == 1 -> AppLang.tr(
                context,
                "Aléjate de luces urbanas para aprovechar los claros. $darkWindowText.",
                "Head away from city lights to enjoy the clear intervals. $darkWindowText."
            )
            else -> AppLang.tr(
                context,
                "Media nocturna de $avgCloud% de nubes. $darkWindowText.",
                "Night average cloud cover $avgCloud%. $darkWindowText."
            )
        }

        return NightSkyEval(
            score = score,
            level = level,
            badgeText = badgeText,
            headlineText = headlineText,
            avgCloudPct = avgCloud,
            highCloudPct = highCloudAvg,
            moonIllumPct = moonIllum,
            moonAboveAtNight = moonAboveAtNight,
            darkWindowText = darkWindowText,
            adviceText = adviceText
        )
    }

    private fun buildNightSkyBlock(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        eval: NightSkyEval,
        selectedDate: LocalDate,
        today: LocalDate
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val (badgeBg, badgeBorder, badgeFg) = when (eval.level) {
            0 -> Triple(palette.greenBg, palette.greenBorder, palette.greenText)
            1 -> Triple(palette.accentBlueBg, palette.accentBlueBorder, palette.accentBlue)
            2 -> Triple(palette.amberBg, palette.amberBorder, palette.amberText)
            else -> Triple(palette.redBg, palette.redBorder, palette.redText)
        }

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(palette.surfaceMuted)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), palette.cardBorder)
            }
            setPadding(dp(10), dp(9), dp(10), dp(10))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        headerRow.addView(TextView(context).apply {
            val nightLabel = if (selectedDate == today) {
                AppLang.tr(context, "🌌 Cielo nocturno / Estrellas", "🌌 Night Sky / Stargazing")
            } else {
                val fmt = DateTimeFormatter.ofPattern("d MMM", AppLang.locale(context))
                AppLang.tr(
                    context,
                    "🌌 Estrellas (${selectedDate.format(fmt)})",
                    "🌌 Stargazing (${selectedDate.format(fmt)})"
                )
            }
            text = nightLabel
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        })
        headerRow.addView(TextView(context).apply {
            text = eval.badgeText
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(badgeFg)
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                setColor(badgeBg)
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), badgeBorder)
            }
        })
        box.addView(headerRow)

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(badgeBg)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), badgeBorder)
            }
            setPadding(dp(11), dp(8), dp(11), dp(8))
        }

        inner.addView(TextView(context).apply {
            text = eval.headlineText
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(badgeFg)
        })

        val cloudMetric = if (eval.avgCloudPct != null) {
            AppLang.tr(context, "☁️ Nubes noche: ${eval.avgCloudPct}%", "☁️ Night clouds: ${eval.avgCloudPct}%")
        } else {
            AppLang.tr(context, "☁️ Nubes: >7 días", "☁️ Clouds: >7 days")
        }
        val moonMetric = AppLang.tr(context, "🌙 Luna: ${eval.moonIllumPct}%", "🌙 Moon: ${eval.moonIllumPct}%")
        inner.addView(TextView(context).apply {
            text = "$cloudMetric  ·  $moonMetric"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, dp(4), 0, 0)
        })

        inner.addView(TextView(context).apply {
            text = eval.adviceText
            textSize = 12f
            setTextColor(palette.textSecondary)
            setPadding(0, dp(3), 0, 0)
        })

        box.addView(inner)
        return box
    }

    // =========================================================================
    // CÁLCULO DEL ARCO LUNAR Y EVENTOS
    // =========================================================================
    private fun computeMoonArc(
        context: Context,
        nowZdt: ZonedDateTime,
        selectedDate: LocalDate,
        lat: Double,
        lon: Double
    ): MoonArcData {
        val isLiveToday = selectedDate == nowZdt.toLocalDate()
        val anchorZdt = if (isLiveToday) nowZdt else selectedDate.atStartOfDay(LOCAL_ZONE).plusHours(12)
        val anchorSec = anchorZdt.toEpochSecond()

        // Muestreamos un rango amplio cada 10 minutos
        val stepSec = 600L
        val scanStart = if (isLiveToday) anchorSec - 16L * 3600L else selectedDate.atStartOfDay(LOCAL_ZONE).toEpochSecond() - 6L * 3600L
        val scanEnd = if (isLiveToday) anchorSec + 26L * 3600L else selectedDate.atStartOfDay(LOCAL_ZONE).toEpochSecond() + 36L * 3600L

        val rises = mutableListOf<ArcEvent>()
        val sets = mutableListOf<ArcEvent>()

        var prevSec = scanStart
        var prevAlt = MainActivityHelper.getMoonAltAz(Instant.ofEpochSecond(prevSec).atZone(LOCAL_ZONE), lat, lon).first
        var t = scanStart + stepSec
        while (t <= scanEnd) {
            val (alt, _) = MainActivityHelper.getMoonAltAz(Instant.ofEpochSecond(t).atZone(LOCAL_ZONE), lat, lon)
            if (prevAlt <= 0.0 && alt > 0.0) {
                val frac = if (abs(alt - prevAlt) > 1e-6) (-prevAlt / (alt - prevAlt)).coerceIn(0.0, 1.0) else 0.5
                val crossSec = prevSec + (frac * stepSec).toLong()
                val z = Instant.ofEpochSecond(crossSec).atZone(LOCAL_ZONE)
                val (cAlt, cAz) = MainActivityHelper.getMoonAltAz(z, lat, lon)
                rises.add(ArcEvent(crossSec, cAlt, cAz, formatTime(z)))
            } else if (prevAlt >= 0.0 && alt < 0.0) {
                val frac = if (abs(prevAlt - alt) > 1e-6) (prevAlt / (prevAlt - alt)).coerceIn(0.0, 1.0) else 0.5
                val crossSec = prevSec + (frac * stepSec).toLong()
                val z = Instant.ofEpochSecond(crossSec).atZone(LOCAL_ZONE)
                val (cAlt, cAz) = MainActivityHelper.getMoonAltAz(z, lat, lon)
                sets.add(ArcEvent(crossSec, cAlt, cAz, formatTime(z)))
            }
            prevSec = t
            prevAlt = alt
            t += stepSec
        }

        val dayStartSec = selectedDate.atStartOfDay(LOCAL_ZONE).toEpochSecond()
        val dayEndSec = dayStartSec + 24L * 3600L

        val selectedRise: ArcEvent?
        val selectedSet: ArcEvent?
        var spanStart: Long
        var spanEnd: Long
        val refSec: Long

        if (isLiveToday) {
            refSec = nowZdt.toEpochSecond()
            val (nowAlt, _) = MainActivityHelper.getMoonAltAz(nowZdt, lat, lon)
            if (nowAlt >= 0.0) {
                selectedRise = rises.lastOrNull { it.epochSec <= refSec }
                selectedSet = sets.firstOrNull { it.epochSec >= refSec }
                if (selectedRise != null && selectedSet != null && selectedSet.epochSec > selectedRise.epochSec) {
                    val pad = ((selectedSet.epochSec - selectedRise.epochSec) * 0.14).toLong().coerceIn(3600L, 7200L)
                    spanStart = selectedRise.epochSec - pad
                    spanEnd = selectedSet.epochSec + pad
                } else {
                    spanStart = refSec - 10L * 3600L
                    spanEnd = refSec + 10L * 3600L
                }
            } else {
                selectedRise = rises.firstOrNull { it.epochSec > refSec }
                selectedSet = if (selectedRise != null) sets.firstOrNull { it.epochSec > selectedRise.epochSec } else null
                if (selectedRise != null && selectedSet != null) {
                    spanStart = min(refSec - 3600L, selectedRise.epochSec - 5400L)
                    spanEnd = selectedSet.epochSec + 3600L
                    if (spanEnd - spanStart > 26L * 3600L) {
                        spanStart = refSec - 1800L
                        spanEnd = min(spanEnd, spanStart + 25L * 3600L)
                    }
                } else {
                    spanStart = refSec - 12L * 3600L
                    spanEnd = refSec + 12L * 3600L
                }
            }
        } else {
            // Fecha simulada: priorizamos la salida lunar de esa fecha + su arco completo hasta la puesta
            selectedRise = rises.firstOrNull { it.epochSec in dayStartSec..dayEndSec }
                ?: rises.lastOrNull { it.epochSec < dayStartSec }
            selectedSet = if (selectedRise != null) {
                sets.firstOrNull { it.epochSec > selectedRise.epochSec }
            } else {
                sets.firstOrNull { it.epochSec in dayStartSec..dayEndSec }
            }

            if (selectedRise != null && selectedSet != null && selectedSet.epochSec > selectedRise.epochSec) {
                val pad = ((selectedSet.epochSec - selectedRise.epochSec) * 0.16).toLong().coerceIn(3600L, 7200L)
                spanStart = selectedRise.epochSec - pad
                spanEnd = selectedSet.epochSec + pad
                // Situamos el punto de referencia ligeramente tras la salida (+1h) o en la culminación si ya pasó
                refSec = (selectedRise.epochSec + 3600L).coerceAtMost((selectedRise.epochSec + selectedSet.epochSec) / 2L)
            } else {
                spanStart = dayStartSec
                spanEnd = dayEndSec
                refSec = dayStartSec + 22L * 3600L
            }
        }

        val refZdt = Instant.ofEpochSecond(refSec).atZone(LOCAL_ZONE)
        val (refAlt, refAz) = MainActivityHelper.getMoonAltAz(refZdt, lat, lon)
        val refLabel = if (isLiveToday) AppLang.tr(context, "Ahora", "Now") else formatTime(refZdt)

        // Muestreamos 72 puntos uniformes en el tramo para una curva suave
        val sampleCount = 72
        val points = ArrayList<ArcPoint>(sampleCount + 1)
        var peakPoint: ArcPoint? = null
        for (i in 0..sampleCount) {
            val sec = spanStart + ((spanEnd - spanStart) * i) / sampleCount
            val z = Instant.ofEpochSecond(sec).atZone(LOCAL_ZONE)
            val (alt, az) = MainActivityHelper.getMoonAltAz(z, lat, lon)
            val p = ArcPoint(sec, alt, az)
            points.add(p)
            if (alt > 0.0 && (peakPoint == null || alt > peakPoint.altDeg)) {
                peakPoint = p
            }
        }

        val peakEvent = peakPoint?.let {
            val z = Instant.ofEpochSecond(it.epochSec).atZone(LOCAL_ZONE)
            ArcEvent(it.epochSec, it.altDeg, it.azDeg, formatTime(z))
        }

        return MoonArcData(
            points = points,
            startSec = spanStart,
            endSec = spanEnd,
            nowSec = refSec,
            nowAltDeg = refAlt,
            nowAzDeg = refAz,
            riseEvent = selectedRise?.takeIf { it.epochSec in spanStart..spanEnd },
            setEvent = selectedSet?.takeIf { it.epochSec in spanStart..spanEnd },
            peakEvent = peakEvent,
            isLiveToday = isLiveToday,
            referenceLabel = refLabel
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
                    val midDay = date.atStartOfDay(LOCAL_ZONE).plusHours(12)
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
                    val midDay = date.atStartOfDay(LOCAL_ZONE).plusHours(12)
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
        val startOfDay = date.atStartOfDay(LOCAL_ZONE)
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

    private fun classifyMoonPhase(context: Context, illum: Int, phaseAngle: Double): Pair<String, String> = when {
        illum < 3 -> Pair(AppLang.tr(context, "Luna Nueva", "New Moon"), "🌑")
        phaseAngle < 180.0 && illum < 45 -> Pair(AppLang.tr(context, "Creciente", "Waxing Crescent"), "🌒")
        phaseAngle < 180.0 && illum in 45..55 -> Pair(AppLang.tr(context, "Cuarto Creciente", "First Quarter"), "🌓")
        phaseAngle < 180.0 -> Pair(AppLang.tr(context, "Gibosa Creciente", "Waxing Gibbous"), "🌔")
        illum > 97 -> Pair(AppLang.tr(context, "Luna Llena", "Full Moon"), "🌕")
        phaseAngle >= 180.0 && illum > 55 -> Pair(AppLang.tr(context, "Gibosa Menguante", "Waning Gibbous"), "🌖")
        phaseAngle >= 180.0 && illum in 45..55 -> Pair(AppLang.tr(context, "Cuarto Menguante", "Last Quarter"), "🌗")
        else -> Pair(AppLang.tr(context, "Menguante", "Waning Crescent"), "🌘")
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
                val lbl2 = AppLang.azimuthToCardinal(azInt, context)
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
                val lbl2 = AppLang.azimuthToCardinal(azInt, context)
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
                // Mostrar etiqueta de pico solo si no choca con la pastilla de referencia
                if (abs(px - nowX) > dpF(118f) || abs(py - nowY) > dpF(48f)) {
                    textPaint.textSize = dpF(18f)
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.color = palette.textMuted
                    val maxWord = AppLang.tr(context, "Máx", "Max")
                    val pkLbl = String.format(AppLang.locale(context), "%s +%.0f° · %s", maxWord, pk.altDeg, pk.timeLabel)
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

            // Pastilla flotante «Ahora/Hora · Azimut · Elevación»
            val azInt = ((arcData.nowAzDeg.roundToInt() % 360) + 360) % 360
            val altSign = if (arcData.nowAltDeg >= 0) "+" else ""
            val pillText = String.format(
                AppLang.locale(context),
                "%s · %s · %s%.0f°",
                arcData.referenceLabel,
                AppLang.azimuthToCardinal(azInt, context),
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
        private val sunAzimuths: MainActivityHelper.SunAzimuthInfo,
        initialShowSun: Boolean,
        lat: Double,
        lon: Double,
        private val illuminationPct: Int,
        private val phaseAngleDeg: Double,
        private val isSouthernHemisphere: Boolean,
        private val palette: AppThemeHelper.AppPalette,
        private val onHeadingChanged: (headingDeg: Float?, sensorAvailable: Boolean) -> Unit
    ) : View(context), SensorEventListener {

        private var showSun: Boolean = initialShowSun

        fun setShowSun(enabled: Boolean) {
            if (showSun != enabled) {
                showSun = enabled
                invalidate()
            }
        }

        private val sunRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.6f)
            pathEffect = DashPathEffect(floatArrayOf(dpF(3.5f), dpF(3.5f)), 0f)
        }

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

            // Etiquetas cardinales N, E, S, O/W (siempre legibles en vertical)
            val cardR = dialR + dpF(14.5f)
            val westChar = if (AppLang.isEnglish(context)) "W" else "O"
            cardinalPaint.color = northRed
            drawUprightText(canvas, "N", cx, cy - cardR, rotDeg, cardinalPaint)

            cardinalPaint.color = palette.textPrimary
            drawUprightText(canvas, "S", cx, cy + cardR, rotDeg, cardinalPaint)
            drawUprightText(canvas, "E", cx + cardR, cy, rotDeg, cardinalPaint)
            drawUprightText(canvas, westChar, cx - cardR, cy, rotDeg, cardinalPaint)

            // Etiquetas intercardinales NE, SE, SO/SW, NO/NW
            interCardinalPaint.color = palette.textMuted
            val interR = dialR + dpF(13.5f)
            val interLabels = if (AppLang.isEnglish(context)) {
                listOf(45.0 to "NE", 135.0 to "SE", 225.0 to "SW", 315.0 to "NW")
            } else {
                listOf(45.0 to "NE", 135.0 to "SE", 225.0 to "SO", 315.0 to "NO")
            }
            for ((deg, lbl) in interLabels) {
                val rad = Math.toRadians(deg - 90.0)
                val ix = cx + interR * cos(rad).toFloat()
                val iy = cy + interR * sin(rad).toFloat()
                drawUprightText(canvas, lbl, ix, iy, rotDeg, interCardinalPaint)
            }

            // Marcadores sutiles de SOL (amanecer / atardecer) si están activados
            if (showSun) {
                sunAzimuths.sunriseAzDeg?.let { srAz ->
                    val sunGold = if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D97706")
                    val rad = Math.toRadians(srAz - 90.0)
                    val sx = cx + dialR * cos(rad).toFloat()
                    val sy = cy + dialR * sin(rad).toFloat()
                    sunRayPaint.color = if (palette.isDark) Color.argb(120, 251, 191, 36) else Color.argb(125, 217, 119, 6)
                    canvas.drawLine(cx, cy, sx, sy, sunRayPaint)
                    fillPaint.color = sunGold
                    canvas.drawCircle(sx, sy, dpF(4.4f), fillPaint)

                    val lblR = dialR * 0.56f
                    val lx = cx + lblR * cos(rad).toFloat()
                    val ly = cy + lblR * sin(rad).toFloat()
                    val lblText = "🌅 ${sunAzimuths.sunriseTimeStr}"
                    val tw = badgeTextPaint.measureText(lblText)
                    val pw = tw + dpF(8f)
                    val ph = dpF(15.5f)
                    canvas.save()
                    canvas.translate(lx, ly)
                    canvas.rotate(-rotDeg)
                    badgeBgPaint.color = if (palette.isDark) Color.argb(215, 120, 53, 15) else Color.argb(230, 254, 243, 199)
                    canvas.drawRoundRect(RectF(-pw / 2f, -ph / 2f, pw / 2f, ph / 2f), dpF(7f), dpF(7f), badgeBgPaint)
                    badgeTextPaint.color = sunGold
                    val fm = badgeTextPaint.fontMetrics
                    canvas.drawText(lblText, 0f, -(fm.ascent + fm.descent) / 2f, badgeTextPaint)
                    canvas.restore()
                }
                sunAzimuths.sunsetAzDeg?.let { ssAz ->
                    val sunOrange = if (palette.isDark) Color.parseColor("#FB923C") else Color.parseColor("#EA580C")
                    val rad = Math.toRadians(ssAz - 90.0)
                    val sx = cx + dialR * cos(rad).toFloat()
                    val sy = cy + dialR * sin(rad).toFloat()
                    sunRayPaint.color = if (palette.isDark) Color.argb(120, 251, 146, 60) else Color.argb(125, 234, 88, 12)
                    canvas.drawLine(cx, cy, sx, sy, sunRayPaint)
                    fillPaint.color = sunOrange
                    canvas.drawCircle(sx, sy, dpF(4.4f), fillPaint)

                    val lblR = dialR * 0.56f
                    val lx = cx + lblR * cos(rad).toFloat()
                    val ly = cy + lblR * sin(rad).toFloat()
                    val lblText = "🌇 ${sunAzimuths.sunsetTimeStr}"
                    val tw = badgeTextPaint.measureText(lblText)
                    val pw = tw + dpF(8f)
                    val ph = dpF(15.5f)
                    canvas.save()
                    canvas.translate(lx, ly)
                    canvas.rotate(-rotDeg)
                    badgeBgPaint.color = if (palette.isDark) Color.argb(215, 124, 45, 18) else Color.argb(230, 255, 237, 213)
                    canvas.drawRoundRect(RectF(-pw / 2f, -ph / 2f, pw / 2f, ph / 2f), dpF(7f), dpF(7f), badgeBgPaint)
                    badgeTextPaint.color = sunOrange
                    val fm = badgeTextPaint.fontMetrics
                    canvas.drawText(lblText, 0f, -(fm.ascent + fm.descent) / 2f, badgeTextPaint)
                    canvas.restore()
                }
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
                val lblText = AppLang.tr(context, "↗ Salida", "↗ Rise")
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
