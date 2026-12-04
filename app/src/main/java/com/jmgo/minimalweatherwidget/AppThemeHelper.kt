package com.jmgo.minimalweatherwidget

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Centraliza el tema claro/oscuro/sistema de la aplicación principal y sus diálogos.
 */
object AppThemeHelper {

    const val PREF_APP_THEME_MODE = "app_theme_mode"
    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    data class AppPalette(
        val isDark: Boolean,
        val screenBg: Int,
        val stickyBg: Int,
        val cardBg: Int,
        val cardBorder: Int,
        val surfaceMuted: Int,
        val chipBg: Int,
        val chipBorder: Int,
        val chipActiveBg: Int,
        val chipActiveText: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val textMuted: Int,
        val accentBlue: Int,
        val accentBlueBg: Int,
        val accentBlueBorder: Int,
        val greenBg: Int,
        val greenBorder: Int,
        val greenText: Int,
        val redBg: Int,
        val redBorder: Int,
        val redText: Int,
        val amberBg: Int,
        val amberBorder: Int,
        val amberText: Int,
        val astroNeutralBg: Int,
        val hourlyDetailBg: Int,
        val hourlyDetailBorder: Int,
        val divider: Int,
        val handleColor: Int
    )

    fun getThemeMode(context: Context): String {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return prefs.getString(PREF_APP_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM
    }

    fun isDark(context: Context): Boolean {
        return when (getThemeMode(context)) {
            THEME_DARK -> true
            THEME_LIGHT -> false
            else -> {
                val nightFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                nightFlags == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    fun getPalette(context: Context): AppPalette {
        return if (isDark(context)) {
            AppPalette(
                isDark = true,
                screenBg = Color.parseColor("#0F172A"),
                stickyBg = Color.parseColor("#111827"),
                cardBg = Color.parseColor("#1E293B"),
                cardBorder = Color.parseColor("#334155"),
                surfaceMuted = Color.parseColor("#1E293B"),
                chipBg = Color.parseColor("#1E293B"),
                chipBorder = Color.parseColor("#334155"),
                chipActiveBg = Color.parseColor("#2563EB"),
                chipActiveText = Color.WHITE,
                textPrimary = Color.parseColor("#F1F5F9"),
                textSecondary = Color.parseColor("#CBD5E1"),
                textMuted = Color.parseColor("#94A3B8"),
                accentBlue = Color.parseColor("#60A5FA"),
                accentBlueBg = Color.parseColor("#172554"),
                accentBlueBorder = Color.parseColor("#1D4ED8"),
                greenBg = Color.parseColor("#052E16"),
                greenBorder = Color.parseColor("#15803D"),
                greenText = Color.parseColor("#86EFAC"),
                redBg = Color.parseColor("#450A0A"),
                redBorder = Color.parseColor("#B91C1C"),
                redText = Color.parseColor("#FCA5A5"),
                amberBg = Color.parseColor("#451A03"),
                amberBorder = Color.parseColor("#B45309"),
                amberText = Color.parseColor("#FCD34D"),
                astroNeutralBg = Color.parseColor("#1E293B"),
                hourlyDetailBg = Color.parseColor("#0F172A"),
                hourlyDetailBorder = Color.parseColor("#334155"),
                divider = Color.parseColor("#334155"),
                handleColor = Color.parseColor("#475569")
            )
        } else {
            AppPalette(
                isDark = false,
                screenBg = Color.parseColor("#F5F7FA"),
                stickyBg = Color.parseColor("#F5F7FA"),
                cardBg = Color.parseColor("#FFFFFF"),
                cardBorder = Color.parseColor("#E2E8F0"),
                surfaceMuted = Color.parseColor("#F7FAFC"),
                chipBg = Color.parseColor("#FFFFFF"),
                chipBorder = Color.parseColor("#E2E8F0"),
                chipActiveBg = Color.parseColor("#2B6CB0"),
                chipActiveText = Color.WHITE,
                textPrimary = Color.parseColor("#1A202C"),
                textSecondary = Color.parseColor("#2D3748"),
                textMuted = Color.parseColor("#718096"),
                accentBlue = Color.parseColor("#2B6CB0"),
                accentBlueBg = Color.parseColor("#EBF8FF"),
                accentBlueBorder = Color.parseColor("#BEE3F8"),
                greenBg = Color.parseColor("#F0FFF4"),
                greenBorder = Color.parseColor("#C6F6D5"),
                greenText = Color.parseColor("#276749"),
                redBg = Color.parseColor("#FFF5F5"),
                redBorder = Color.parseColor("#FEB2B2"),
                redText = Color.parseColor("#C53030"),
                amberBg = Color.parseColor("#FFFAF0"),
                amberBorder = Color.parseColor("#FBD38D"),
                amberText = Color.parseColor("#9C4221"),
                astroNeutralBg = Color.parseColor("#EDF2F7"),
                hourlyDetailBg = Color.parseColor("#F8FAFC"),
                hourlyDetailBorder = Color.parseColor("#E2E8F0"),
                divider = Color.parseColor("#E2E8F0"),
                handleColor = Color.parseColor("#CBD5E0")
            )
        }
    }

    fun applySystemBars(activity: Activity) {
        try {
            val dark = isDark(activity)
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        } catch (_: Exception) {}
    }

    fun dialogThemeRes(context: Context): Int {
        return if (isDark(context)) {
            android.R.style.Theme_DeviceDefault_Dialog_Alert
        } else {
            android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        }
    }
}
