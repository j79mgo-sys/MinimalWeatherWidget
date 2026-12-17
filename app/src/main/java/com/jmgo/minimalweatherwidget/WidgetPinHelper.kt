package com.jmgo.minimalweatherwidget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * Permite fijar cualquiera de los dos widgets de la app en la pantalla de inicio en 1 toque
 * (AppWidgetManager.requestPinAppWidget, disponible desde Android 8 / API 26),
 * sin modificar los proveedores de widget.
 */
object WidgetPinHelper {

    const val PREF_HIDE_PIN_BANNER = "hide_pin_widget_banner"

    fun showPinWidgetPicker(activity: Activity) {
        val manager = AppWidgetManager.getInstance(activity)
        val supported = try {
            manager.isRequestPinAppWidgetSupported
        } catch (_: Exception) {
            false
        }

        if (!supported) {
            AlertDialog.Builder(activity)
                .setTitle(AppLang.tr(activity, "📱 Añadir widget al inicio", "📱 Add widget to home screen"))
                .setMessage(
                    AppLang.tr(
                        activity,
                        "Tu lanzador no permite fijar widgets automáticamente.\n\nPara añadirlo manualmente:\n1. Mantén pulsado un espacio vacío en tu pantalla de inicio.\n2. Toca «Widgets».\n3. Busca «Minimal Weather Widget» y arrástralo al escritorio.",
                        "Your launcher doesn't support automatic widget pinning.\n\nTo add it manually:\n1. Long-press an empty area on your home screen.\n2. Tap \"Widgets\".\n3. Find \"Minimal Weather Widget\" and drag it onto your screen."
                    )
                )
                .setPositiveButton(AppLang.tr(activity, "Entendido", "Got it"), null)
                .show()
            return
        }

        val options = arrayOf(
            AppLang.tr(activity, "📅 Previsión 7 días (4×2)", "📅 7-day forecast (4×2)"),
            AppLang.tr(activity, "⏱️ 4 días + Próximas 24h", "⏱️ 4 days + Next 24h"),
            AppLang.tr(activity, "👆 4 días interactivo (por horas)", "👆 Interactive 4 days (hourly)")
        )

        AlertDialog.Builder(activity)
            .setTitle(AppLang.tr(activity, "➕ Añadir widget al inicio", "➕ Add widget to home screen"))
            .setItems(options) { _, which ->
                val providerClass = when (which) {
                    0 -> LightWeatherWidgetProvider::class.java
                    1 -> Weather4Days24hWidgetProvider::class.java
                    else -> WeatherInteractive4DaysWidgetProvider::class.java
                }
                pinProvider(activity, manager, providerClass)
            }
            .setNegativeButton(AppLang.tr(activity, "Cancelar", "Cancel"), null)
            .show()
    }

    private fun pinProvider(activity: Activity, manager: AppWidgetManager, providerClass: Class<*>) {
        try {
            val provider = ComponentName(activity, providerClass)
            val ok = manager.requestPinAppWidget(provider, null, null)
            if (ok) {
                activity.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(PREF_HIDE_PIN_BANNER, true)
                    .apply()
                Toast.makeText(
                    activity,
                    AppLang.tr(
                        activity,
                        "Confirma en el aviso del sistema para colocar el widget",
                        "Confirm in the system prompt to place the widget"
                    ),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    activity,
                    AppLang.tr(
                        activity,
                        "Tu pantalla de inicio no aceptó la solicitud. Añádelo desde el menú de Widgets.",
                        "Your launcher declined the request. Add it from the Widgets menu."
                    ),
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (_: Exception) {
            Toast.makeText(
                activity,
                AppLang.tr(
                    activity,
                    "Añádelo manteniendo pulsada tu pantalla de inicio → Widgets",
                    "Add it by long-pressing your home screen → Widgets"
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * Crea un banner compacto y descartable para añadir el widget en 1 toque
     * cuando el usuario aún no tiene ningún widget puesto en el escritorio.
     */
    fun createInlinePinBannerIfNeeded(
        activity: Activity,
        palette: AppThemeHelper.AppPalette
    ): View? {
        val prefs = activity.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_HIDE_PIN_BANNER, false)) return null
        if (LocationUpdateReceiver.hasActiveWidgets(activity)) return null

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(8), dp(9))
            background = GradientDrawable().apply {
                setColor(palette.accentBlueBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), palette.accentBlueBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val tv = TextView(activity).apply {
            text = AppLang.tr(
                activity,
                "📱 Pon el widget en tu inicio en 1 toque",
                "📱 Add the widget to your home screen in 1 tap"
            )
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.accentBlue)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                marginEnd = dp(8)
            }
        }

        val btnAdd = TextView(activity).apply {
            text = AppLang.tr(activity, "➕ Añadir", "➕ Add")
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.chipActiveText)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                setColor(palette.accentBlue)
                cornerRadius = dp(10).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showPinWidgetPicker(activity)
            }
        }

        val btnClose = TextView(activity).apply {
            text = "✕"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textMuted)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                prefs.edit().putBoolean(PREF_HIDE_PIN_BANNER, true).apply()
                box.visibility = View.GONE
            }
        }

        box.addView(tv)
        box.addView(btnAdd)
        box.addView(btnClose)
        return box
    }
}
