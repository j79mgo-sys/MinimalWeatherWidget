package com.jmgo.minimalweatherwidget

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Diálogo unificado de ⚙️ Ajustes organizado por secciones:
 * 1. Widget (tema claro/oscuro/sistema, opacidad, viento máximo y 4.ª fila personalizable)
 * 2. Ventana foto de la Luna (horas antes y después del amanecer y del atardecer)
 * 3. Notificación permanente y aviso de lluvia inminente (horas configurables)
 * 4. Avisos para mañana (botón ver avisos, hora configurable, horario silencioso y 11 condiciones)
 */
object AppSettingsDialog {

    fun show(
        activity: Activity,
        onRequestPermission: (() -> Unit)? = null,
        onLunarWindowChanged: (() -> Unit)? = null,
        onQuakeSettingsChanged: (() -> Unit)? = null,
        onAppThemeChanged: (() -> Unit)? = null
    ) {
        val prefs = activity.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val palette = AppThemeHelper.getPalette(activity)
        val density = activity.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val padSm = (8 * density).toInt()
        val padXs = (4 * density).toInt()

        val scrollView = ScrollView(activity).apply {
            setBackgroundColor(palette.screenBg)
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, padSm, pad, pad)
        }
        scrollView.addView(container)

        fun addSectionHeader(title: String, topMarginDp: Int = 10) {
            val tv = TextView(activity).apply {
                text = title
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accentBlue)
                setPadding(0, (topMarginDp * density).toInt(), 0, (6 * density).toInt())
            }
            container.addView(tv)
        }

        fun createCardBox(bottomMarginDp: Int = 10): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad * 3 / 4, padSm, pad * 3 / 4, padSm)
                background = GradientDrawable().apply {
                    setColor(palette.cardBg)
                    cornerRadius = 10 * density
                    setStroke((1 * density).toInt(), palette.cardBorder)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (bottomMarginDp * density).toInt()
                }
            }
        }

        // ==========================================================
        // SECCIÓN 0: APARIENCIA E IDIOMA
        // ==========================================================
        addSectionHeader(AppLang.tr(activity, "🎨 APARIENCIA E IDIOMA", "🎨 APPEARANCE & LANGUAGE"), topMarginDp = 2)
        val appThemeBox = createCardBox(bottomMarginDp = 12)
        val lblAppTheme = TextView(activity).apply {
            text = AppLang.tr(activity, "Tema de la aplicación:", "App theme:")
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, 0, 0, padXs)
        }
        appThemeBox.addView(lblAppTheme)

        val savedAppTheme = AppThemeHelper.getThemeMode(activity)
        val rgAppTheme = RadioGroup(activity).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val rbAppLight = RadioButton(activity).apply {
            id = View.generateViewId()
            text = AppLang.tr(activity, "Claro", "Light")
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedAppTheme == AppThemeHelper.THEME_LIGHT
        }
        val rbAppDark = RadioButton(activity).apply {
            id = View.generateViewId()
            text = AppLang.tr(activity, "Oscuro", "Dark")
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedAppTheme == AppThemeHelper.THEME_DARK
        }
        val rbAppSystem = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Auto"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedAppTheme == AppThemeHelper.THEME_SYSTEM
        }
        rgAppTheme.addView(rbAppLight)
        rgAppTheme.addView(rbAppDark)
        rgAppTheme.addView(rbAppSystem)
        appThemeBox.addView(rgAppTheme)

        // Idioma (Automático / Español / English)
        val lblAppLang = TextView(activity).apply {
            text = AppLang.tr(activity, "Idioma / Language:", "Language:")
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, padSm, 0, padXs)
        }
        appThemeBox.addView(lblAppLang)

        val savedAppLang = AppLang.getMode(activity)
        val rgAppLang = RadioGroup(activity).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val rbLangAuto = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Auto"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedAppLang == AppLang.LANG_AUTO
        }
        val rbLangEs = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Español"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedAppLang == AppLang.LANG_ES
        }
        val rbLangEn = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "English"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedAppLang == AppLang.LANG_EN
        }
        rgAppLang.addView(rbLangAuto)
        rgAppLang.addView(rbLangEs)
        rgAppLang.addView(rbLangEn)
        appThemeBox.addView(rgAppLang)

        container.addView(appThemeBox)

        // ==========================================================
        // SECCIÓN 1: WIDGET
        // ==========================================================
        addSectionHeader("📱 WIDGET", topMarginDp = 4)

        val widgetBox = createCardBox(bottomMarginDp = 12)

        // 1.0 Botón 1 toque para añadir el widget a la pantalla de inicio
        val btnPinWidget = Button(activity).apply {
            text = AppLang.tr(activity, "➕ Añadir widget a la pantalla de inicio", "➕ Add widget to home screen")
            textSize = 13f
            isAllCaps = false
            setTextColor(palette.chipActiveText)
            background = GradientDrawable().apply {
                setColor(palette.accentBlue)
                cornerRadius = 10 * density
            }
            setPadding(padSm, padXs, padSm, padXs)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = padSm
            }
            setOnClickListener {
                WidgetPinHelper.showPinWidgetPicker(activity)
            }
        }
        widgetBox.addView(btnPinWidget)

        // 1.1 Viento máximo en el widget (ON/OFF)
        val widgetWindGustSwitch = Switch(activity).apply {
            text = AppLang.tr(activity, "💨 Viento máximo en el widget", "💨 Max wind gusts on widget")
            textSize = 14f
            setTextColor(palette.textPrimary)
            isChecked = prefs.getBoolean(WeatherNotificationHelper.PREF_WIDGET_SHOW_WIND_GUST, true)
            setPadding(0, padXs, 0, padSm)
        }
        widgetBox.addView(widgetWindGustSwitch)

        // 1.2 Tema del widget (Claro / Oscuro / Automático)
        val lblTheme = TextView(activity).apply {
            text = AppLang.tr(activity, "Tema del widget:", "Widget theme:")
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, padXs, 0, padXs)
        }
        widgetBox.addView(lblTheme)

        val savedTheme = prefs.getString(WidgetStyleHelper.PREF_WIDGET_THEME_MODE, WidgetStyleHelper.THEME_LIGHT)
        val rgTheme = RadioGroup(activity).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val rbLight = RadioButton(activity).apply {
            id = View.generateViewId()
            text = AppLang.tr(activity, "Claro", "Light")
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedTheme == WidgetStyleHelper.THEME_LIGHT
        }
        val rbDark = RadioButton(activity).apply {
            id = View.generateViewId()
            text = AppLang.tr(activity, "Oscuro", "Dark")
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedTheme == WidgetStyleHelper.THEME_DARK
        }
        val rbSystem = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Auto"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedTheme == WidgetStyleHelper.THEME_SYSTEM
        }
        rgTheme.addView(rbLight, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        rgTheme.addView(rbDark, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        rgTheme.addView(rbSystem, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        widgetBox.addView(rgTheme)

        // 1.3 Opacidad del fondo del widget (0% - 100%)
        val savedAlphaPct = prefs.getInt(WidgetStyleHelper.PREF_WIDGET_BG_ALPHA, WidgetStyleHelper.DEFAULT_WIDGET_BG_ALPHA).coerceIn(0, 100)
        val lblAlpha = TextView(activity).apply {
            text = "Opacidad del fondo: $savedAlphaPct%"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, padSm, 0, padXs)
        }
        val seekAlpha = SeekBar(activity).apply {
            max = 100
            progress = savedAlphaPct
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    lblAlpha.text = "Opacidad del fondo: $progress%"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        widgetBox.addView(lblAlpha)
        widgetBox.addView(seekAlpha)

        // 1.4 4.ª fila personalizable (UV / Deporte / Ambos)
        val lblRow4 = TextView(activity).apply {
            text = "4.ª fila del widget:"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textPrimary)
            setPadding(0, padSm, 0, padXs)
        }
        widgetBox.addView(lblRow4)

        val savedRow4 = WidgetStyleHelper.getRow4Mode(activity)
        val rgRow4 = RadioGroup(activity).apply {
            orientation = RadioGroup.VERTICAL
        }
        val rbRow4Both = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Ambos (U rojo + horas deporte verde)"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedRow4 == WidgetStyleHelper.ROW4_BOTH
        }
        val rbRow4Uv = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Solo UV"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedRow4 == WidgetStyleHelper.ROW4_UV
        }
        val rbRow4Outdoor = RadioButton(activity).apply {
            id = View.generateViewId()
            text = "Solo horas deporte al aire libre (h)"
            textSize = 13f
            setTextColor(palette.textPrimary)
            isChecked = savedRow4 == WidgetStyleHelper.ROW4_OUTDOOR
        }
        rgRow4.addView(rbRow4Both)
        rgRow4.addView(rbRow4Uv)
        rgRow4.addView(rbRow4Outdoor)
        widgetBox.addView(rgRow4)

        container.addView(widgetBox)

        // ==========================================================
        // SECCIÓN 2: VENTANA FOTO DE LA LUNA (📷)
        // ==========================================================
        addSectionHeader("📷 VENTANA FOTO DE LA LUNA")

        val lunarBox = createCardBox(bottomMarginDp = 12)
        val lblLunarDesc = TextView(activity).apply {
            text = "Horas antes y después de la salida del Sol y del atardecer para mostrar el icono 📷:"
            textSize = 12f
            setTextColor(palette.textMuted)
            setPadding(0, 0, 0, padXs)
        }
        lunarBox.addView(lblLunarDesc)

        fun dp(v: Int): Int = (v * density).toInt()
        fun fmtHours(v: Float): String = if (v % 1f == 0f) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

        val savedSrBefore = prefs.getFloat(MainActivityHelper.PREF_LUNAR_SUNRISE_BEFORE_H, MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS)
        val savedSrAfter = prefs.getFloat(MainActivityHelper.PREF_LUNAR_SUNRISE_AFTER_H, MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS)
        val savedSsBefore = prefs.getFloat(MainActivityHelper.PREF_LUNAR_SUNSET_BEFORE_H, MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS)
        val savedSsAfter = prefs.getFloat(MainActivityHelper.PREF_LUNAR_SUNSET_AFTER_H, MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS)

        fun createLunarPairRow(title: String, beforeVal: Float, afterVal: Float): Pair<EditText, EditText> {
            val tvSub = TextView(activity).apply {
                text = title
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.textPrimary)
                setPadding(0, padXs, 0, dp(2))
            }
            lunarBox.addView(tvSub)

            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, padXs)
            }
            val etBefore = EditText(activity).apply {
                setText(fmtHours(beforeVal))
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                textSize = 13f
                setTextColor(palette.textPrimary)
                gravity = Gravity.CENTER
                minWidth = dp(42)
            }
            val tvBefore = TextView(activity).apply {
                text = "h ant."
                textSize = 12.5f
                maxLines = 1
                setTextColor(palette.textMuted)
                setPadding(dp(3), 0, dp(8), 0)
            }
            val etAfter = EditText(activity).apply {
                setText(fmtHours(afterVal))
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                textSize = 13f
                setTextColor(palette.textPrimary)
                gravity = Gravity.CENTER
                minWidth = dp(42)
            }
            val tvAfter = TextView(activity).apply {
                text = "h desp."
                textSize = 12.5f
                maxLines = 1
                setTextColor(palette.textMuted)
                setPadding(dp(3), 0, 0, 0)
            }
            row.addView(etBefore)
            row.addView(tvBefore)
            row.addView(etAfter)
            row.addView(tvAfter)
            lunarBox.addView(row)
            return Pair(etBefore, etAfter)
        }

        val (etLunarSrBefore, etLunarSrAfter) = createLunarPairRow(
            "🌅 Salida del Sol (puesta lunar):", savedSrBefore, savedSrAfter
        )
        val (etLunarSsBefore, etLunarSsAfter) = createLunarPairRow(
            "🌇 Atardecer (salida lunar):", savedSsBefore, savedSsAfter
        )
        container.addView(lunarBox)

        // ==========================================================
        // SECCIÓN 3: NOTIFICACIONES EN TIEMPO REAL
        // ==========================================================
        addSectionHeader(AppLang.tr(activity, "📌 NOTIFICACIONES EN TIEMPO REAL", "📌 REAL-TIME NOTIFICATIONS"))

        val liveNotifBox = createCardBox(bottomMarginDp = 12)
        val persistentSwitch = Switch(activity).apply {
            text = AppLang.tr(activity, "📌 Notificación permanente (Tª actual y UV ≥ 3)", "📌 Ongoing notification (current temp & UV ≥ 3)")
            textSize = 14f
            setTextColor(palette.textPrimary)
            isChecked = prefs.getBoolean(
                WeatherNotificationHelper.PREF_PERSISTENT_CURRENT_ENABLED,
                WeatherNotificationHelper.DEFAULT_PERSISTENT_CURRENT_ENABLED
            )
            setPadding(0, padXs, 0, padSm)
        }
        val savedLat = prefs.getFloat("lat", 36.4578f).toDouble()
        val savedLon = prefs.getFloat("lon", -5.9272f).toDouble()
        val isLocationInSpain = AemetWarningsHelper.isLocationInSpain(savedLat, savedLon)
        val aemetRealtimeSwitch = Switch(activity).apply {
            text = AppLang.tr(activity, "⚠️ Avisos oficiales AEMET al instante", "⚠️ Instant official AEMET alerts (Spain)")
            textSize = 14f
            setTextColor(palette.textPrimary)
            isChecked = AemetWarningsHelper.isRealtimeNotifEnabled(activity)
            setPadding(0, padXs, 0, padSm)
            visibility = if (isLocationInSpain) View.VISIBLE else View.GONE
        }
        val savedImminentRainHours = WeatherNotificationHelper.getImminentRainHours(activity)
        val imminentRainSwitch = Switch(activity).apply {
            text = AppLang.tr(activity, "☔ Aviso de lluvia inminente", "☔ Imminent rain alert")
            textSize = 14f
            setTextColor(palette.textPrimary)
            isChecked = prefs.getBoolean(
                WeatherNotificationHelper.PREF_IMMINENT_RAIN_ENABLED,
                WeatherNotificationHelper.DEFAULT_IMMINENT_RAIN_ENABLED
            )
            setPadding(0, padXs, 0, padXs)
        }
        val imminentRainHoursRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        val tvImminentRainPrefix = TextView(activity).apply {
            text = AppLang.tr(activity, "Antelación:", "Lead time:")
            textSize = 12.5f
            maxLines = 1
            setTextColor(palette.textPrimary)
            setPadding(0, 0, dp(6), 0)
        }
        val etImminentRainHours = EditText(activity).apply {
            setText(savedImminentRainHours.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 13f
            setTextColor(palette.textPrimary)
            gravity = Gravity.CENTER
            minWidth = dp(44)
        }
        val tvImminentRainSuffix = TextView(activity).apply {
            text = "h (1–24)"
            textSize = 12.5f
            maxLines = 1
            setTextColor(palette.textMuted)
            setPadding(dp(6), 0, 0, 0)
        }
        imminentRainHoursRow.addView(tvImminentRainPrefix)
        imminentRainHoursRow.addView(etImminentRainHours)
        imminentRainHoursRow.addView(tvImminentRainSuffix)

        liveNotifBox.addView(persistentSwitch)
        liveNotifBox.addView(aemetRealtimeSwitch)
        liveNotifBox.addView(imminentRainSwitch)
        liveNotifBox.addView(imminentRainHoursRow)
        container.addView(liveNotifBox)

        // ==========================================================
        // SECCIÓN 4: TERREMOTOS (🌋)
        // ==========================================================
        addSectionHeader("🌋 TERREMOTOS")

        val quakeBox = createCardBox(bottomMarginDp = 12)
        val savedQuakeNotif = EarthquakeHelper.isNotifEnabled(activity)
        val savedQuakeBadge = EarthquakeHelper.isWidgetBadgeEnabled(activity)
        val savedQuakeMinMag = EarthquakeHelper.getMinMag(activity)
        val savedQuakeRadius = EarthquakeHelper.getRadiusKm(activity)

        val quakeNotifSwitch = Switch(activity).apply {
            text = "🌋 Avisos de terremotos cercanos"
            textSize = 14f
            setTextColor(palette.textPrimary)
            isChecked = savedQuakeNotif
            setPadding(0, padXs, 0, padSm)
        }
        val quakeBadgeSwitch = Switch(activity).apply {
            text = "📱 Indicador discreto en el widget (🌋)"
            textSize = 14f
            setTextColor(palette.textPrimary)
            isChecked = savedQuakeBadge
            setPadding(0, padXs, 0, padSm)
        }
        quakeBox.addView(quakeNotifSwitch)
        quakeBox.addView(quakeBadgeSwitch)

        val quakeThresholdsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, padXs, 0, padXs)
        }
        val tvMinMag = TextView(activity).apply {
            text = "Mag.:"
            textSize = 12.5f
            maxLines = 1
            setTextColor(palette.textPrimary)
            setPadding(0, 0, dp(3), 0)
        }
        val etQuakeMinMag = EditText(activity).apply {
            setText(String.format(Locale.US, "%.1f", savedQuakeMinMag))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 13f
            setTextColor(palette.textPrimary)
            gravity = Gravity.CENTER
            minWidth = dp(44)
        }
        val tvRadius = TextView(activity).apply {
            text = "Radio:"
            textSize = 12.5f
            maxLines = 1
            setTextColor(palette.textPrimary)
            setPadding(dp(8), 0, dp(3), 0)
        }
        val etQuakeRadius = EditText(activity).apply {
            setText(savedQuakeRadius.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 13f
            setTextColor(palette.textPrimary)
            gravity = Gravity.CENTER
            minWidth = dp(50)
        }
        val tvRadiusUnit = TextView(activity).apply {
            text = "km"
            textSize = 12.5f
            maxLines = 1
            setTextColor(palette.textMuted)
            setPadding(dp(3), 0, 0, 0)
        }
        quakeThresholdsRow.addView(tvMinMag)
        quakeThresholdsRow.addView(etQuakeMinMag)
        quakeThresholdsRow.addView(tvRadius)
        quakeThresholdsRow.addView(etQuakeRadius)
        quakeThresholdsRow.addView(tvRadiusUnit)
        quakeBox.addView(quakeThresholdsRow)

        val lblQuakeHint = TextView(activity).apply {
            text = "Mag. mín. y Radio filtran la ficha 🌋 Terremotos, las notificaciones y el icono 🌋 del widget (últimas 24 h). Respeta el horario silencioso salvo sismos fuertes (≥ 5.0)."
            textSize = 11.5f
            setTextColor(palette.textMuted)
            setPadding(0, dp(2), 0, 0)
        }
        quakeBox.addView(lblQuakeHint)
        container.addView(quakeBox)

        // ==========================================================
        // SECCIÓN 5: AVISOS PARA MAÑANA
        // ==========================================================
        addSectionHeader("🔔 AVISOS PARA MAÑANA")

        // Botón azul para ver avisos actuales de mañana
        val btnViewCurrentAlerts = TextView(activity).apply {
            text = "📋 VER AVISOS ACTUALES DE MAÑANA"
            textSize = 13.5f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3182CE"))
                cornerRadius = 8 * density
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                WeatherNotificationHelper.showCurrentAlertsDialog(activity)
            }
        }
        container.addView(
            btnViewCurrentAlerts,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = padSm }
        )

        // Horario del resumen + Horario silencioso nocturno
        val scheduleBox = createCardBox(bottomMarginDp = 10)
        var selectedSchedHour = prefs.getInt(WeatherNotificationHelper.PREF_SCHEDULE_HOUR, 20)
        var selectedSchedMin = prefs.getInt(WeatherNotificationHelper.PREF_SCHEDULE_MINUTE, 0)

        val btnScheduleTime = Button(activity).apply {
            text = String.format(Locale.US, "⏰ Hora del aviso diario: %02d:%02d", selectedSchedHour, selectedSchedMin)
            textSize = 13f
            setOnClickListener {
                TimePickerDialog(activity, { _, h, m ->
                    selectedSchedHour = h
                    selectedSchedMin = m
                    text = String.format(Locale.US, "⏰ Hora del aviso diario: %02d:%02d", h, m)
                }, selectedSchedHour, selectedSchedMin, true).show()
            }
        }
        scheduleBox.addView(btnScheduleTime)

        var quietStartHour = prefs.getInt(WeatherNotificationHelper.PREF_QUIET_START_HOUR, 23)
        var quietEndHour = prefs.getInt(WeatherNotificationHelper.PREF_QUIET_END_HOUR, 8)

        val swQuietHours = Switch(activity).apply {
            text = "🌙 Horario silencioso nocturno"
            textSize = 13.5f
            setTextColor(palette.textPrimary)
            isChecked = prefs.getBoolean(WeatherNotificationHelper.PREF_QUIET_HOURS_ENABLED, true)
            setPadding(0, padSm, 0, padXs)
        }
        scheduleBox.addView(swQuietHours)

        val quietRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = if (swQuietHours.isChecked) View.VISIBLE else View.GONE
        }
        val btnQuietStart = Button(activity).apply {
            text = String.format(Locale.US, "Desde %02d:00", quietStartHour)
            textSize = 12f
            setOnClickListener {
                TimePickerDialog(activity, { _, h, _ ->
                    quietStartHour = h
                    text = String.format(Locale.US, "Desde %02d:00", h)
                }, quietStartHour, 0, true).show()
            }
        }
        val btnQuietEnd = Button(activity).apply {
            text = String.format(Locale.US, "Hasta %02d:00", quietEndHour)
            textSize = 12f
            setOnClickListener {
                TimePickerDialog(activity, { _, h, _ ->
                    quietEndHour = h
                    text = String.format(Locale.US, "Hasta %02d:00", h)
                }, quietEndHour, 0, true).show()
            }
        }
        val qLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(4, 0, 4, 0)
        }
        quietRow.addView(btnQuietStart, qLp)
        quietRow.addView(btnQuietEnd, qLp)
        scheduleBox.addView(quietRow)

        swQuietHours.setOnCheckedChangeListener { _, isChecked ->
            quietRow.visibility = if (isChecked) View.VISIBLE else View.GONE
        }
        container.addView(scheduleBox)

        // Switch General avisos de mañana
        val masterSwitch = Switch(activity).apply {
            text = "Activar avisos para el tiempo de mañana"
            textSize = 15.5f
            setTextColor(palette.textPrimary)
            isChecked = prefs.getBoolean("notif_enabled", true)
            setPadding(0, 0, 0, padSm)
        }
        container.addView(masterSwitch)

        val allSwitches = mutableListOf<Switch>()
        allSwitches.add(masterSwitch)

        val bulkButtonsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, padSm)
        }
        val btnEnableAll = Button(activity).apply {
            text = "✅ Activar todos"
            textSize = 12.5f
            setOnClickListener { allSwitches.forEach { it.isChecked = true } }
        }
        val btnDisableAll = Button(activity).apply {
            text = "❌ Desactivar todos"
            textSize = 12.5f
            setOnClickListener { allSwitches.forEach { it.isChecked = false } }
        }
        val bulkParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(4, 0, 4, 0)
        }
        bulkButtonsRow.addView(btnEnableAll, bulkParams)
        bulkButtonsRow.addView(btnDisableAll, bulkParams)
        container.addView(bulkButtonsRow)

        val subtitle = TextView(activity).apply {
            text = "Configura las 11 condiciones independientes. Se notificarán únicamente aquellas que estén activadas y se cumplan para mañana:"
            textSize = 13f
            setTextColor(palette.textMuted)
            setPadding(0, 0, 0, padSm)
        }
        container.addView(subtitle)

        fun createThresholdConditionRow(
            title: String,
            unitLabel: String,
            prefKeyEnabled: String,
            prefKeyThreshold: String,
            defaultEnabled: Boolean = true,
            defaultThreshold: Float,
            isDecimal: Boolean = false
        ): Triple<LinearLayout, Switch, EditText> {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, padSm, 0, padSm)
            }
            val switchRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val sw = Switch(activity).apply {
                text = title
                textSize = 14f
                setTextColor(palette.textPrimary)
                isChecked = prefs.getBoolean(prefKeyEnabled, defaultEnabled)
            }
            allSwitches.add(sw)
            switchRow.addView(sw, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(switchRow)

            val inputRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, 4, 0, 0)
                visibility = if (sw.isChecked) View.VISIBLE else View.GONE
            }
            inputRow.addView(TextView(activity).apply {
                text = "Umbral: "
                textSize = 13f
                maxLines = 1
                setTextColor(palette.textSecondary)
            })
            val etValue = EditText(activity).apply {
                inputType = if (isDecimal) (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                else InputType.TYPE_CLASS_NUMBER
                val savedVal = prefs.getFloat(prefKeyThreshold, defaultThreshold)
                setText(if (isDecimal) savedVal.toString() else savedVal.toInt().toString())
                textSize = 14f
                setTextColor(palette.textPrimary)
                setSelectAllOnFocus(true)
            }
            inputRow.addView(etValue, LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
            inputRow.addView(TextView(activity).apply {
                text = " $unitLabel"
                textSize = 13f
                maxLines = 1
                setTextColor(palette.textMuted)
            })
            row.addView(inputRow)

            sw.setOnCheckedChangeListener { _, isChecked ->
                inputRow.visibility = if (isChecked) View.VISIBLE else View.GONE
            }
            return Triple(row, sw, etValue)
        }

        fun createSimpleSwitchRow(title: String, prefKeyEnabled: String, defaultEnabled: Boolean = true): Switch {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, padSm, 0, padSm)
            }
            val sw = Switch(activity).apply {
                text = title
                textSize = 14f
                setTextColor(palette.textPrimary)
                isChecked = prefs.getBoolean(prefKeyEnabled, defaultEnabled)
            }
            allSwitches.add(sw)
            row.addView(sw, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(row)
            return sw
        }

        val (rowWind, swWind, etWind) = createThresholdConditionRow(
            title = "1. 🌬️ Viento superior a:",
            unitLabel = "km/h",
            prefKeyEnabled = "notif_wind_enabled",
            prefKeyThreshold = "notif_wind_threshold",
            defaultThreshold = 35f
        )
        container.addView(rowWind)

        val (rowTempMax, swTempMax, etTempMax) = createThresholdConditionRow(
            title = "2. 🌡️ Temp. Máxima superior a:",
            unitLabel = "ºC",
            prefKeyEnabled = "notif_temp_max_enabled",
            prefKeyThreshold = "notif_temp_max_threshold",
            defaultThreshold = 35f
        )
        container.addView(rowTempMax)

        val (rowTempMin, swTempMin, etTempMin) = createThresholdConditionRow(
            title = "3. ❄️ Temp. Mínima inferior a:",
            unitLabel = "ºC",
            prefKeyEnabled = "notif_temp_min_enabled",
            prefKeyThreshold = "notif_temp_min_threshold",
            defaultThreshold = 10f
        )
        container.addView(rowTempMin)

        val (rowRain, swRain, etRain) = createThresholdConditionRow(
            title = "4. 🌧️ Previsión de lluvia de:",
            unitLabel = "l (mm) o más",
            prefKeyEnabled = "notif_rain_enabled",
            prefKeyThreshold = "notif_rain_threshold",
            defaultThreshold = 1f,
            isDecimal = true
        )
        container.addView(rowRain)

        val (rowUv, swUv, etUv) = createThresholdConditionRow(
            title = "5. ☀️ Índice UV de:",
            unitLabel = "o superior",
            prefKeyEnabled = "notif_uv_enabled",
            prefKeyThreshold = "notif_uv_threshold",
            defaultThreshold = 3f
        )
        container.addView(rowUv)

        val swMoon = createSimpleSwitchRow(
            title = "6. 📷 🌕 Fotografiar la Luna (coincidencia Sol/Luna)",
            prefKeyEnabled = "notif_moon_enabled"
        )

        val (rowTempChange, swTempChange, etTempChange) = createThresholdConditionRow(
            title = "7. 📉 Cambio brusco temp. respecto a hoy:",
            unitLabel = "ºC de variación",
            prefKeyEnabled = "notif_temp_change_enabled",
            prefKeyThreshold = "notif_temp_change_threshold",
            defaultThreshold = 6f
        )
        container.addView(rowTempChange)

        val swStorm = createSimpleSwitchRow("8. ⚡ Riesgo de Tormenta o Granizo", "notif_storm_enabled")
        val swFog = createSimpleSwitchRow("9. 🌫️ Niebla intensa o visibilidad reducida", "notif_fog_enabled")
        val swTides = createSimpleSwitchRow("10. 🌊 Pleamar / Marea alta (en zonas de costa)", "notif_tides_enabled")
        val swAemet = createSimpleSwitchRow("11. 📢 Avisos oficiales AEMET (Fenómenos adversos)", "notif_aemet_warnings_enabled")

        val btnTest = Button(activity).apply {
            text = "🔔 PROBAR AVISOS AHORA"
            textSize = 13f
            setOnClickListener {
                onRequestPermission?.invoke()
                WeatherNotificationHelper.triggerImmediateCheck(activity)
                Toast.makeText(activity, "Comprobando avisos de mañana...", Toast.LENGTH_SHORT).show()
            }
        }
        container.addView(
            btnTest,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = padSm }
        )

        // ==========================================================
        // GUARDAR
        // ==========================================================
        AlertDialog.Builder(activity, AppThemeHelper.dialogThemeRes(activity))
            .setTitle(AppLang.tr(activity, "⚙️ Ajustes", "⚙️ Settings"))
            .setView(scrollView)
            .setPositiveButton(AppLang.tr(activity, "Guardar", "Save")) { dialog, _ ->
                val editor = prefs.edit()
                val mainEnabled = masterSwitch.isChecked
                val persistentEnabled = persistentSwitch.isChecked
                val aemetRealtimeEnabled = aemetRealtimeSwitch.isChecked
                val imminentRainEnabled = imminentRainSwitch.isChecked

                // Sección Apariencia e Idioma
                val chosenAppTheme = when (rgAppTheme.checkedRadioButtonId) {
                    rbAppLight.id -> AppThemeHelper.THEME_LIGHT
                    rbAppDark.id -> AppThemeHelper.THEME_DARK
                    else -> AppThemeHelper.THEME_SYSTEM
                }
                val chosenAppLang = when (rgAppLang.checkedRadioButtonId) {
                    rbLangEs.id -> AppLang.LANG_ES
                    rbLangEn.id -> AppLang.LANG_EN
                    else -> AppLang.LANG_AUTO
                }
                val appThemeChanged = chosenAppTheme != savedAppTheme || chosenAppLang != savedAppLang
                editor.putString(AppThemeHelper.PREF_APP_THEME_MODE, chosenAppTheme)
                editor.putString(AppLang.PREF_APP_LANG, chosenAppLang)

                // Sección Widget
                val chosenTheme = when (rgTheme.checkedRadioButtonId) {
                    rbDark.id -> WidgetStyleHelper.THEME_DARK
                    rbSystem.id -> WidgetStyleHelper.THEME_SYSTEM
                    else -> WidgetStyleHelper.THEME_LIGHT
                }
                val chosenRow4 = when (rgRow4.checkedRadioButtonId) {
                    rbRow4Uv.id -> WidgetStyleHelper.ROW4_UV
                    rbRow4Outdoor.id -> WidgetStyleHelper.ROW4_OUTDOOR
                    else -> WidgetStyleHelper.ROW4_BOTH
                }
                editor.putBoolean(WeatherNotificationHelper.PREF_WIDGET_SHOW_WIND_GUST, widgetWindGustSwitch.isChecked)
                editor.putString(WidgetStyleHelper.PREF_WIDGET_THEME_MODE, chosenTheme)
                editor.putInt(WidgetStyleHelper.PREF_WIDGET_BG_ALPHA, seekAlpha.progress)
                editor.putString(WidgetStyleHelper.PREF_WIDGET_ROW4_MODE, chosenRow4)

                // Sección Ventana Foto de la Luna
                val newSrBefore = (etLunarSrBefore.text.toString().replace(",", ".").toFloatOrNull()
                    ?: MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f)
                val newSrAfter = (etLunarSrAfter.text.toString().replace(",", ".").toFloatOrNull()
                    ?: MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f)
                val newSsBefore = (etLunarSsBefore.text.toString().replace(",", ".").toFloatOrNull()
                    ?: MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f)
                val newSsAfter = (etLunarSsAfter.text.toString().replace(",", ".").toFloatOrNull()
                    ?: MainActivityHelper.DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f)

                val lunarChanged = (newSrBefore != savedSrBefore || newSrAfter != savedSrAfter ||
                    newSsBefore != savedSsBefore || newSsAfter != savedSsAfter)

                editor.putFloat(MainActivityHelper.PREF_LUNAR_SUNRISE_BEFORE_H, newSrBefore)
                editor.putFloat(MainActivityHelper.PREF_LUNAR_SUNRISE_AFTER_H, newSrAfter)
                editor.putFloat(MainActivityHelper.PREF_LUNAR_SUNSET_BEFORE_H, newSsBefore)
                editor.putFloat(MainActivityHelper.PREF_LUNAR_SUNSET_AFTER_H, newSsAfter)
                if (lunarChanged) {
                    editor.remove("cached_hourly_json")
                    editor.remove("cached_hourly_date")
                    editor.putLong("last_fetch_time", 0L)
                }

                // Sección Notificaciones en tiempo real + programación
                val newImminentRainHours = (etImminentRainHours.text.toString().toIntOrNull()
                    ?: WeatherNotificationHelper.DEFAULT_IMMINENT_RAIN_HOURS).coerceIn(1, 24)
                editor.putBoolean(WeatherNotificationHelper.PREF_PERSISTENT_CURRENT_ENABLED, persistentEnabled)
                editor.putBoolean(AemetWarningsHelper.PREF_AEMET_REALTIME_ENABLED, aemetRealtimeEnabled)
                editor.putBoolean(WeatherNotificationHelper.PREF_IMMINENT_RAIN_ENABLED, imminentRainEnabled)
                editor.putInt(WeatherNotificationHelper.PREF_IMMINENT_RAIN_HOURS, newImminentRainHours)
                if (newImminentRainHours != savedImminentRainHours) {
                    editor.remove("last_imminent_rain_notif_time")
                }
                editor.putInt(WeatherNotificationHelper.PREF_SCHEDULE_HOUR, selectedSchedHour)
                editor.putInt(WeatherNotificationHelper.PREF_SCHEDULE_MINUTE, selectedSchedMin)
                editor.putBoolean(WeatherNotificationHelper.PREF_QUIET_HOURS_ENABLED, swQuietHours.isChecked)
                editor.putInt(WeatherNotificationHelper.PREF_QUIET_START_HOUR, quietStartHour)
                editor.putInt(WeatherNotificationHelper.PREF_QUIET_END_HOUR, quietEndHour)

                // Sección Terremotos
                val newQuakeNotif = quakeNotifSwitch.isChecked
                val newQuakeBadge = quakeBadgeSwitch.isChecked
                val newQuakeMinMag = (etQuakeMinMag.text.toString().replace(",", ".").toFloatOrNull()
                    ?: EarthquakeHelper.DEFAULT_MIN_MAG).coerceIn(1.0f, 9.0f)
                val newQuakeRadius = (etQuakeRadius.text.toString().toIntOrNull()
                    ?: EarthquakeHelper.DEFAULT_RADIUS_KM).coerceIn(25, 2000)
                val quakeChanged = (newQuakeNotif != savedQuakeNotif ||
                    newQuakeBadge != savedQuakeBadge ||
                    newQuakeMinMag != savedQuakeMinMag ||
                    newQuakeRadius != savedQuakeRadius)

                editor.putBoolean(EarthquakeHelper.PREF_QUAKE_NOTIF_ENABLED, newQuakeNotif)
                editor.putBoolean(EarthquakeHelper.PREF_WIDGET_QUAKE_BADGE_ENABLED, newQuakeBadge)
                editor.putFloat(EarthquakeHelper.PREF_QUAKE_MIN_MAG, newQuakeMinMag)
                editor.putInt(EarthquakeHelper.PREF_QUAKE_RADIUS_KM, newQuakeRadius)
                if (!newQuakeBadge) {
                    editor.remove(EarthquakeHelper.PREF_WIDGET_QUAKE_BADGE_TEXT)
                    editor.remove(EarthquakeHelper.PREF_WIDGET_QUAKE_BADGE_MAG)
                    editor.remove(EarthquakeHelper.PREF_WIDGET_QUAKE_BADGE_TIME_MS)
                }

                // Sección Avisos de mañana
                editor.putBoolean("notif_enabled", mainEnabled)
                editor.putBoolean("notif_wind_enabled", swWind.isChecked)
                editor.putFloat("notif_wind_threshold", etWind.text.toString().toFloatOrNull() ?: 35f)
                editor.putBoolean("notif_temp_max_enabled", swTempMax.isChecked)
                editor.putFloat("notif_temp_max_threshold", etTempMax.text.toString().toFloatOrNull() ?: 35f)
                editor.putBoolean("notif_temp_min_enabled", swTempMin.isChecked)
                editor.putFloat("notif_temp_min_threshold", etTempMin.text.toString().toFloatOrNull() ?: 10f)
                editor.putBoolean("notif_rain_enabled", swRain.isChecked)
                editor.putFloat("notif_rain_threshold", etRain.text.toString().toFloatOrNull() ?: 1f)
                editor.putBoolean("notif_uv_enabled", swUv.isChecked)
                editor.putFloat("notif_uv_threshold", etUv.text.toString().toFloatOrNull() ?: 3f)
                editor.putBoolean("notif_moon_enabled", swMoon.isChecked)
                editor.putBoolean("notif_temp_change_enabled", swTempChange.isChecked)
                editor.putFloat("notif_temp_change_threshold", etTempChange.text.toString().toFloatOrNull() ?: 6f)
                editor.putBoolean("notif_storm_enabled", swStorm.isChecked)
                editor.putBoolean("notif_fog_enabled", swFog.isChecked)
                editor.putBoolean("notif_tides_enabled", swTides.isChecked)
                editor.putBoolean("notif_aemet_warnings_enabled", swAemet.isChecked)

                editor.apply()
                AppLang.refresh(activity)

                if (quakeChanged && (newQuakeMinMag != savedQuakeMinMag || newQuakeRadius != savedQuakeRadius)) {
                    EarthquakeHelper.clearCache(activity)
                }

                if (mainEnabled || persistentEnabled || aemetRealtimeEnabled || imminentRainEnabled || newQuakeNotif) {
                    onRequestPermission?.invoke()
                }

                WeatherNotificationHelper.scheduleOrCancelWorker(activity, forceUpdate = true)
                WeatherNotificationHelper.updatePersistentCurrentNotification(activity)
                WeatherWidgetWorker.schedulePeriodicWork(activity)

                // Repintar todos los widgets al instante desde caché
                WeatherWidgetProvider.updateAllWidgetsFromCache(activity)

                Toast.makeText(activity, AppLang.tr(activity, "Ajustes guardados", "Settings saved"), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                if (appThemeChanged) {
                    onAppThemeChanged?.invoke()
                } else if (lunarChanged) {
                    onLunarWindowChanged?.invoke()
                } else if (quakeChanged) {
                    onQuakeSettingsChanged?.invoke()
                }

                // Android 16+: ofrecer activar Actualizaciones en directo si encendió la notificación permanente
                if (persistentEnabled && Build.VERSION.SDK_INT >= 36) {
                    val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (!WeatherNotificationHelper.canPostPromoted(nm)) {
                        AlertDialog.Builder(activity)
                            .setTitle("Mostrar en grande en la barra superior")
                            .setMessage("Para ver la temperatura y el UV en grande junto a la hora en la barra de estado, activa «Actualizaciones en directo» en los ajustes de la app.")
                            .setPositiveButton("Abrir ajustes") { _, _ ->
                                try {
                                    val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                                    }
                                    activity.startActivity(settingsIntent)
                                } catch (_: Exception) {
                                    try {
                                        val fallbackIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                                        }
                                        activity.startActivity(fallbackIntent)
                                    } catch (_: Exception) {}
                                }
                            }
                            .setNegativeButton("Ahora no", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Cancelar") { dialog, _ -> dialog.dismiss() }
            .show()
    }
}
