package com.jmgo.minimalweatherwidget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan

/**
 * Centraliza la apariencia del widget (tema claro/oscuro/sistema, opacidad y 4.ª fila personalizable).
 */
object WidgetStyleHelper {

    const val PREF_WIDGET_THEME_MODE = "widget_theme_mode"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"
    const val THEME_SYSTEM = "system"

    const val PREF_WIDGET_BG_ALPHA = "widget_bg_alpha_pct" // 0..100
    const val DEFAULT_WIDGET_BG_ALPHA = 95

    const val PREF_WIDGET_ROW4_MODE = "widget_row4_mode"
    const val ROW4_UV = "uv"
    const val ROW4_OUTDOOR = "outdoor"
    const val ROW4_BOTH = "both"

    data class WidgetPalette(
        val isDark: Boolean,
        val widgetBgRes: Int,
        val weekendCardBgRes: Int,
        val dayPillBgRes: Int,
        val weekendPillBgRes: Int,
        val moonPillBgRes: Int,
        val headerCity: Int,
        val headerTime: Int,
        val dayText: Int,
        val weekendText: Int,
        val green: Int,
        val red: Int,
        val blue: Int,
        val rainBlue: Int,
        val orange: Int,
        val muted: Int
    )

    fun isDarkTheme(context: Context): Boolean {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return when (prefs.getString(PREF_WIDGET_THEME_MODE, THEME_LIGHT)) {
            THEME_DARK -> true
            THEME_SYSTEM -> {
                val nightFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightFlags == Configuration.UI_MODE_NIGHT_YES
            }
            else -> false
        }
    }

    fun getBackgroundAlphaInt(context: Context): Int {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val pct = prefs.getInt(PREF_WIDGET_BG_ALPHA, DEFAULT_WIDGET_BG_ALPHA).coerceIn(0, 100)
        return (pct * 255 / 100).coerceIn(0, 255)
    }

    fun getRow4Mode(context: Context): String {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return prefs.getString(PREF_WIDGET_ROW4_MODE, ROW4_BOTH) ?: ROW4_BOTH
    }

    fun getPalette(context: Context): WidgetPalette {
        val dark = isDarkTheme(context)
        return if (dark) {
            WidgetPalette(
                isDark = true,
                widgetBgRes = R.drawable.bg_widget_dark,
                weekendCardBgRes = R.drawable.bg_weekend_dark,
                dayPillBgRes = R.drawable.bg_widget_pill_day_dark,
                weekendPillBgRes = R.drawable.bg_widget_pill_weekend_dark,
                moonPillBgRes = R.drawable.bg_widget_pill_moon_dark,
                headerCity = Color.parseColor("#63B3ED"),
                headerTime = Color.parseColor("#A0AEC0"),
                dayText = Color.parseColor("#F6E05E"),
                weekendText = Color.parseColor("#F6AD55"),
                green = Color.parseColor("#68D391"),
                red = Color.parseColor("#FC8181"),
                blue = Color.parseColor("#63B3ED"),
                rainBlue = Color.parseColor("#63B3ED"),
                orange = Color.parseColor("#F6AD55"),
                muted = Color.parseColor("#A0AEC0")
            )
        } else {
            WidgetPalette(
                isDark = false,
                widgetBgRes = R.drawable.bg_widget_light,
                weekendCardBgRes = R.drawable.bg_weekend_light,
                dayPillBgRes = R.drawable.bg_widget_pill_day,
                weekendPillBgRes = R.drawable.bg_widget_pill_weekend,
                moonPillBgRes = R.drawable.bg_widget_pill_moon,
                headerCity = Color.parseColor("#1565C0"),
                headerTime = Color.parseColor("#718096"),
                dayText = Color.parseColor("#D69E2E"),
                weekendText = Color.parseColor("#DD6B20"),
                green = Color.parseColor("#2E7D32"),
                red = Color.parseColor("#E53E3E"),
                blue = Color.parseColor("#3182CE"),
                rainBlue = Color.parseColor("#1D4ED8"),
                orange = Color.parseColor("#DD6B20"),
                muted = Color.parseColor("#718096")
            )
        }
    }

    fun extractOutdoorHours(outdoorBadge: String): Int {
        return outdoorBadge.replace(Regex("[^0-9]"), "").toIntOrNull() ?: 0
    }

    /**
     * Construye el texto estilizado para la 4.ª fila personalizable:
     * - ROW4_UV: "UV 11-5" (o null si no hay UV >= 3 -> INVISIBLE)
     * - ROW4_OUTDOOR: "10h" en verde (sin muñeco de correr)
     * - ROW4_BOTH: "U11-5" en rojo + "10h" en verde (o solo "10h" si no hay UV)
     */
    fun buildRow4Text(
        mode: String,
        uvFormatted: String,
        outdoorBadge: String,
        palette: WidgetPalette
    ): CharSequence? {
        val hours = extractOutdoorHours(outdoorBadge)
        val hoursColor = if (hours > 0) palette.green else palette.muted
        val hoursText = "${hours}h"

        return when (mode) {
            ROW4_UV -> {
                if (uvFormatted.isEmpty()) return null
                val full = "UV $uvFormatted"
                SpannableString(full).apply {
                    setSpan(ForegroundColorSpan(palette.orange), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(palette.red), 2, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            ROW4_OUTDOOR -> {
                SpannableString(hoursText).apply {
                    setSpan(ForegroundColorSpan(hoursColor), 0, hoursText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            else -> {
                // ROW4_BOTH: "U1-2 10h" -> U+rango en rojo y horas+h en verde (sin muñeco)
                if (uvFormatted.isEmpty()) {
                    SpannableString(hoursText).apply {
                        setSpan(ForegroundColorSpan(hoursColor), 0, hoursText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                } else {
                    val uvPart = "U$uvFormatted"
                    val full = "$uvPart $hoursText"
                    SpannableString(full).apply {
                        setSpan(ForegroundColorSpan(palette.red), 0, uvPart.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(ForegroundColorSpan(hoursColor), uvPart.length + 1, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
        }
    }
}
