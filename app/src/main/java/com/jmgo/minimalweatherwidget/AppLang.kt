package com.jmgo.minimalweatherwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.Month
import java.util.Locale

/**
 * Soporte bilingüe automático Español / Inglés para toda la app.
 * - En modo "auto" (por defecto), usa Español si el idioma del dispositivo es "es"
 *   e Inglés para cualquier otro idioma.
 * - El usuario puede forzar Español o English desde Ajustes.
 */
object AppLang {

    const val PREF_APP_LANG = "app_lang_mode"
    const val LANG_AUTO = "auto"
    const val LANG_ES = "es"
    const val LANG_EN = "en"

    @Volatile
    private var cachedMode: String? = null

    fun refresh(context: Context) {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        cachedMode = prefs.getString(PREF_APP_LANG, LANG_AUTO) ?: LANG_AUTO
    }

    fun getMode(context: Context): String {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val mode = prefs.getString(PREF_APP_LANG, LANG_AUTO) ?: LANG_AUTO
        cachedMode = mode
        return mode
    }

    fun isEnglish(context: Context? = null): Boolean {
        val mode = if (context != null) {
            cachedMode ?: getMode(context)
        } else {
            cachedMode ?: LANG_AUTO
        }
        return when (mode) {
            LANG_EN -> true
            LANG_ES -> false
            else -> !Locale.getDefault().language.equals("es", ignoreCase = true)
        }
    }

    fun locale(context: Context? = null): Locale =
        if (isEnglish(context)) Locale.US else Locale("es", "ES")

    fun tr(es: String, en: String): String = if (isEnglish()) en else es

    fun tr(context: Context?, es: String, en: String): String =
        if (isEnglish(context)) en else es

    fun cardinalPoints(context: Context? = null): Array<String> =
        if (isEnglish(context)) {
            arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        } else {
            arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
        }

    fun azimuthToCardinal(azDeg: Int, context: Context? = null): String {
        val norm = ((azDeg % 360) + 360) % 360
        val dirs = cardinalPoints(context)
        val idx = ((norm + 22.5) / 45.0).toInt() % 8
        return "${norm}° ${dirs[idx]}"
    }

    fun shortDayInitial(dow: DayOfWeek, context: Context? = null): String {
        return if (isEnglish(context)) {
            when (dow) {
                DayOfWeek.MONDAY -> "Mon"
                DayOfWeek.TUESDAY -> "Tue"
                DayOfWeek.WEDNESDAY -> "Wed"
                DayOfWeek.THURSDAY -> "Thu"
                DayOfWeek.FRIDAY -> "Fri"
                DayOfWeek.SATURDAY -> "Sat"
                DayOfWeek.SUNDAY -> "Sun"
            }
        } else {
            when (dow) {
                DayOfWeek.MONDAY -> "L"
                DayOfWeek.TUESDAY -> "M"
                DayOfWeek.WEDNESDAY -> "X"
                DayOfWeek.THURSDAY -> "J"
                DayOfWeek.FRIDAY -> "V"
                DayOfWeek.SATURDAY -> "S"
                DayOfWeek.SUNDAY -> "D"
            }
        }
    }

    fun shortMonthName(month: Month, context: Context? = null): String {
        return if (isEnglish(context)) {
            when (month) {
                Month.JANUARY -> "Jan"
                Month.FEBRUARY -> "Feb"
                Month.MARCH -> "Mar"
                Month.APRIL -> "Apr"
                Month.MAY -> "May"
                Month.JUNE -> "Jun"
                Month.JULY -> "Jul"
                Month.AUGUST -> "Aug"
                Month.SEPTEMBER -> "Sep"
                Month.OCTOBER -> "Oct"
                Month.NOVEMBER -> "Nov"
                Month.DECEMBER -> "Dec"
            }
        } else {
            when (month) {
                Month.JANUARY -> "ene"
                Month.FEBRUARY -> "feb"
                Month.MARCH -> "mar"
                Month.APRIL -> "abr"
                Month.MAY -> "may"
                Month.JUNE -> "jun"
                Month.JULY -> "jul"
                Month.AUGUST -> "ago"
                Month.SEPTEMBER -> "sep"
                Month.OCTOBER -> "oct"
                Month.NOVEMBER -> "nov"
                Month.DECEMBER -> "dic"
            }
        }
    }
}
