package com.jmgo.minimalweatherwidget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent

/**
 * Segundo widget: muestra exactamente los 4 primeros días del widget original arriba
 * y, al deslizar hacia arriba, las próximas 24 horas divididas en 8 columnas de 3h
 * (medias de viento con flecha, temperatura, lluvia y UV) con iconos fijos a la izquierda.
 */
class Weather4Days24hWidgetProvider : WeatherWidgetProvider() {

    override val isHourly24hWidget: Boolean
        get() = true

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }
}
