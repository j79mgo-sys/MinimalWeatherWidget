package com.jmgo.minimalweatherwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.os.BundleCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tercer widget (4 días interactivo):
 * - Estado inicial: muestra los 4 próximos días igual que el widget de 4 días.
 * - Al pulsar sobre cualquiera de los 4 días: cambia dentro del mismo widget a la vista
 *   con el resumen del día pulsado a la izquierda y 7 franjas horarias a la derecha
 *   (0–3, 4–7 sombreadas de noche, 9, 12, 15, 18, 21), perfectamente alineadas por fila:
 *   Fila superior (icono + hora) -> Viento (media) -> Temperatura (media) -> Agua (total litros, sin paraguas) -> UV (>= 3).
 * - Tanto el resumen del día como las franjas horarias se calculan sobre exactamente las mismas
 *   horas válidas (para hoy, desde la hora actual en adelante; para los demás días, 0..23)
 *   para garantizar coincidencia total en litros, temperaturas, viento, UV e iconos.
 * - Al pulsar de nuevo sobre la tarjeta del día a la izquierda: vuelve a la previsión de 4 días.
 */
class WeatherInteractive4DaysWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        try {
            WeatherWidgetWorker.schedulePeriodicWork(context)
            LocationUpdateReceiver.syncLocationUpdates(context, forceReRegister = true)
        } catch (_: Exception) {}
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        try {
            if (!LocationUpdateReceiver.hasActiveWidgets(context)) {
                LocationUpdateReceiver.stopLocationUpdates(context)
            }
        } catch (_: Exception) {}
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            appWidgetIds.forEach { id ->
                editor.remove(prefKeySelectedDay(id))
            }
            editor.apply()
        } catch (_: Exception) {}
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val appContext = context.applicationContext
        when (intent.action) {
            ACTION_SELECT_DAY -> {
                val appWidgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                val dayIdx = intent.getIntExtra(EXTRA_DAY_INDEX, -1)
                if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID && dayIdx in 0..3) {
                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    prefs.edit().putInt(prefKeySelectedDay(appWidgetId), dayIdx).apply()
                    val manager = AppWidgetManager.getInstance(appContext)
                    updateWidgetIdsFromCache(appContext, manager, intArrayOf(appWidgetId))
                }
            }

            ACTION_BACK_TO_DAYS -> {
                val appWidgetId = intent.getIntExtra(
                    AppWidgetManager.EXTRA_APPWIDGET_ID,
                    AppWidgetManager.INVALID_APPWIDGET_ID
                )
                if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    prefs.edit().putInt(prefKeySelectedDay(appWidgetId), -1).apply()
                    val manager = AppWidgetManager.getInstance(appContext)
                    updateWidgetIdsFromCache(appContext, manager, intArrayOf(appWidgetId))
                }
            }

            WeatherWidgetProvider.ACTION_REFRESH -> {
                appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putLong("last_fetch_time", 0L)
                    .commit()
                val manager = AppWidgetManager.getInstance(appContext)
                val ids = manager.getAppWidgetIds(
                    ComponentName(appContext, WeatherInteractive4DaysWidgetProvider::class.java)
                )
                onUpdate(appContext, manager, ids)
            }

            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                try {
                    WeatherWidgetWorker.schedulePeriodicWork(appContext)
                    LocationUpdateReceiver.syncLocationUpdates(appContext, forceReRegister = true)
                    WeatherNotificationHelper.updatePersistentCurrentNotification(appContext)
                    updateAllFromCache(appContext)
                } catch (_: Exception) {}
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val appContext = context.applicationContext
        try {
            WeatherWidgetWorker.schedulePeriodicWork(appContext)
            LocationUpdateReceiver.syncLocationUpdates(appContext)
        } catch (_: Exception) {}

        try {
            updateWidgetIdsFromCache(appContext, appWidgetManager, appWidgetIds)
        } catch (_: Exception) {}

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                WeatherWidgetProvider.performUpdateSync(appContext, appWidgetManager, null)
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        try {
            updateWidgetIdsFromCache(
                appContext = context.applicationContext,
                appWidgetManager = appWidgetManager,
                ids = intArrayOf(appWidgetId),
                overrideOptions = newOptions
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    companion object {
        private const val PREFS_NAME = "minimal_widget_prefs"
        const val ACTION_SELECT_DAY = "com.jmgo.minimalweatherwidget.ACTION_INTERACTIVE_SELECT_DAY"
        const val ACTION_BACK_TO_DAYS = "com.jmgo.minimalweatherwidget.ACTION_INTERACTIVE_BACK_TO_DAYS"
        const val EXTRA_DAY_INDEX = "extra_interactive_day_index"

        private val GUST_REGEX = Regex("\\((\\d+)\\)")

        private data class SlotSpec(
            val label: String,
            val hours: IntRange,
            val isNight: Boolean
        )

        private val DAY_SLOTS = listOf(
            SlotSpec("0-3", 0..3, isNight = true),
            SlotSpec("4-7", 4..7, isNight = true),
            SlotSpec("8-10", 8..10, isNight = false),
            SlotSpec("11-13", 11..13, isNight = false),
            SlotSpec("14-16", 14..16, isNight = false),
            SlotSpec("17-19", 17..19, isNight = false),
            SlotSpec("20-23", 20..23, isNight = false)
        )

        private data class DayHourlySlot(
            val label: String,
            val isNight: Boolean,
            val isSunset: Boolean,
            val isPast: Boolean,
            val icon: String,
            val avgWindSpeed: Int?,
            val avgWindDeg: Int,
            val avgTemp: Int?,
            val totalRainMm: Double,
            val maxUv: Double
        )

        private data class ConsistentDayBundle(
            val day: WeatherWidgetProvider.DayForecast,
            val slots: List<DayHourlySlot>
        )

        private data class StyledWindParts(
            val arrow: String,
            val arrowColor: Int,
            val body: CharSequence
        )

        private fun prefKeySelectedDay(appWidgetId: Int): String = "selected_day_widget_$appWidgetId"

        @JvmStatic
        fun updateAllFromCache(
            context: Context,
            currentTemp: String = "--",
            currentUv: Int = 0
        ) {
            try {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext)
                val ids = manager.getAppWidgetIds(
                    ComponentName(appContext, WeatherInteractive4DaysWidgetProvider::class.java)
                )
                if (ids.isNotEmpty()) {
                    updateWidgetIdsFromCache(appContext, manager, ids, currentTemp, currentUv)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        private fun updateWidgetIdsFromCache(
            appContext: Context,
            appWidgetManager: AppWidgetManager,
            ids: IntArray,
            currentTemp: String = "--",
            currentUv: Int = 0,
            overrideOptions: Bundle? = null
        ) {
            if (ids.isEmpty()) return
            ids.forEach { appWidgetId ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val options = overrideOptions ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                    val sizes = BundleCompat.getParcelableArrayList(
                        options,
                        AppWidgetManager.OPTION_APPWIDGET_SIZES,
                        SizeF::class.java
                    )?.filter { it.width > 0f && it.height > 0f }

                    if (!sizes.isNullOrEmpty()) {
                        val viewMapping = sizes.associateWith { size ->
                            buildRemoteViewsForSize(
                                appContext = appContext,
                                appWidgetId = appWidgetId,
                                currentTemp = currentTemp,
                                currentUv = currentUv,
                                widgetWidthDp = size.width,
                                widgetHeightDp = size.height
                            )
                        }
                        appWidgetManager.updateAppWidget(appWidgetId, RemoteViews(viewMapping))
                    } else {
                        val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).toFloat()
                        val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).toFloat()
                        val widthDp = if (minWidth > 0f) minWidth else 340f
                        val heightDp = if (maxHeight > 0f) maxHeight else 146f
                        val views = buildRemoteViewsForSize(
                            appContext = appContext,
                            appWidgetId = appWidgetId,
                            currentTemp = currentTemp,
                            currentUv = currentUv,
                            widgetWidthDp = widthDp,
                            widgetHeightDp = heightDp
                        )
                        appWidgetManager.updateAppWidget(appWidgetId, views)
                    }
                } else {
                    val options = overrideOptions ?: appWidgetManager.getAppWidgetOptions(appWidgetId)
                    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).toFloat()
                    val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).toFloat()
                    val views = buildRemoteViewsForSize(
                        appContext = appContext,
                        appWidgetId = appWidgetId,
                        currentTemp = currentTemp,
                        currentUv = currentUv,
                        widgetWidthDp = if (minWidth > 0f) minWidth else 0f,
                        widgetHeightDp = if (maxHeight > 0f) maxHeight else 0f
                    )
                    appWidgetManager.updateAppWidget(appWidgetId, views)
                }
            }
        }

        private fun buildRemoteViewsForSize(
            appContext: Context,
            appWidgetId: Int,
            currentTemp: String,
            currentUv: Int,
            widgetWidthDp: Float,
            widgetHeightDp: Float
        ): RemoteViews {
            val views = RemoteViews(appContext.packageName, R.layout.widget_weather_interactive_4days)
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val palette = WidgetStyleHelper.getPalette(appContext)
            val bgAlpha = WidgetStyleHelper.getBackgroundAlphaInt(appContext)

            views.setImageViewResource(R.id.widgetBgImage, palette.widgetBgRes)
            views.setInt(R.id.widgetBgImage, "setImageAlpha", bgAlpha)

            bindHeader(appContext, views, prefs, palette, currentTemp, currentUv)

            val rawDays = Weather7DaysWidgetService.loadDaysFromPrefs(appContext)
            if (rawDays.isEmpty()) {
                views.setViewVisibility(R.id.llInteractive4Days, View.GONE)
                views.setViewVisibility(R.id.llInteractiveDayDetail, View.GONE)
                views.setViewVisibility(R.id.empty_view, View.VISIBLE)
                views.setTextColor(R.id.empty_view, palette.muted)
                views.setOnClickPendingIntent(R.id.empty_view, createRefreshPendingIntent(appContext, appWidgetId))
                return views
            }

            views.setViewVisibility(R.id.empty_view, View.GONE)

            // Construimos los 4 días y sus franjas horarias desde la misma fuente horaria para coincidencia total
            val bundles = (0 until minOf(4, rawDays.size)).map { idx ->
                buildConsistentDayAndSlots(appContext, idx, rawDays[idx])
            }

            val selectedDayIdx = prefs.getInt(prefKeySelectedDay(appWidgetId), -1)
            val validSelected = selectedDayIdx in bundles.indices

            if (validSelected) {
                views.setViewVisibility(R.id.llInteractive4Days, View.GONE)
                views.setViewVisibility(R.id.llInteractiveDayDetail, View.VISIBLE)
                bindDayDetailView(
                    appContext = appContext,
                    appWidgetId = appWidgetId,
                    views = views,
                    prefs = prefs,
                    palette = palette,
                    bundle = bundles[selectedDayIdx],
                    widgetWidthDp = widgetWidthDp,
                    widgetHeightDp = widgetHeightDp
                )
            } else {
                views.setViewVisibility(R.id.llInteractiveDayDetail, View.GONE)
                views.setViewVisibility(R.id.llInteractive4Days, View.VISIBLE)
                bind4DaysView(
                    appContext = appContext,
                    appWidgetId = appWidgetId,
                    views = views,
                    prefs = prefs,
                    palette = palette,
                    days = bundles.map { it.day },
                    widgetWidthDp = widgetWidthDp,
                    widgetHeightDp = widgetHeightDp
                )
            }

            return views
        }

        private fun bindHeader(
            appContext: Context,
            views: RemoteViews,
            prefs: android.content.SharedPreferences,
            palette: WidgetStyleHelper.WidgetPalette,
            fallbackTemp: String,
            fallbackUv: Int
        ) {
            val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openAppPendingIntent = PendingIntent.getActivity(
                appContext, 301, openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val refreshIntent = Intent(appContext, WeatherInteractive4DaysWidgetProvider::class.java).apply {
                action = WeatherWidgetProvider.ACTION_REFRESH
            }
            val refreshPendingIntent = PendingIntent.getBroadcast(
                appContext, 302, refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            views.setOnClickPendingIntent(R.id.llWidgetHeader, openAppPendingIntent)
            views.setOnClickPendingIntent(R.id.llWidgetHeaderLeft, openAppPendingIntent)
            views.setOnClickPendingIntent(R.id.tvWidgetHeaderTime, refreshPendingIntent)

            val mainLocation = prefs.getString("main_screen_location", "")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("widget_header_city_v2", "")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("city", "")?.trim().orEmpty()
            val mainUpdateTime = prefs.getString("main_screen_update_time", "")?.trim().orEmpty()
            val mainTemp = prefs.getString("main_screen_temp", null)
                ?.replace("°", "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("widget_header_temp_v2", null)
                    ?.replace("°", "")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                ?: fallbackTemp.replace("°", "").trim()
            val mainUv = when {
                prefs.contains("main_screen_uv") -> prefs.getInt("main_screen_uv", 0)
                prefs.contains("widget_header_uv_v2") -> prefs.getInt("widget_header_uv_v2", fallbackUv)
                else -> fallbackUv
            }

            val cleanUpdateTime = mainUpdateTime
                .replace("Act.:", "", ignoreCase = true)
                .replace("Act:", "", ignoreCase = true)
                .trim()

            views.setTextViewText(R.id.tvWidgetHeaderLocation, mainLocation)
            views.setTextColor(R.id.tvWidgetHeaderLocation, palette.headerCity)
            views.setTextColor(R.id.tvWidgetHeaderTime, palette.headerTime)

            if (cleanUpdateTime.isNotEmpty()) {
                views.setViewVisibility(R.id.tvWidgetHeaderTime, View.VISIBLE)
                views.setTextViewText(R.id.tvWidgetHeaderTime, cleanUpdateTime)
            } else {
                views.setViewVisibility(R.id.tvWidgetHeaderTime, View.GONE)
            }

            if (mainTemp.isNotEmpty() && mainTemp != "--") {
                views.setViewVisibility(R.id.tvWidgetHeaderTemp, View.VISIBLE)
                views.setTextViewText(R.id.tvWidgetHeaderTemp, "$mainTemp°")
                val tempVal = mainTemp.toDoubleOrNull()
                val tempColor = when {
                    tempVal == null -> palette.muted
                    tempVal >= 30.0 -> palette.red
                    tempVal <= 10.0 -> palette.blue
                    else -> palette.green
                }
                views.setTextColor(R.id.tvWidgetHeaderTemp, tempColor)
            } else {
                views.setViewVisibility(R.id.tvWidgetHeaderTemp, View.GONE)
            }

            if (mainUv >= 3) {
                views.setViewVisibility(R.id.tvWidgetHeaderUv, View.VISIBLE)
                views.setTextViewText(R.id.tvWidgetHeaderUv, "UV $mainUv")
                views.setTextColor(R.id.tvWidgetHeaderUv, palette.red)
            } else {
                views.setViewVisibility(R.id.tvWidgetHeaderUv, View.GONE)
            }

            val quakeBadge = EarthquakeHelper.getActiveWidgetBadge(appContext)
            if (quakeBadge != null) {
                views.setViewVisibility(R.id.tvWidgetHeaderQuake, View.VISIBLE)
                views.setTextViewText(R.id.tvWidgetHeaderQuake, quakeBadge.first)
                val quakeColor = if (quakeBadge.second >= 4.5) palette.red else palette.orange
                views.setTextColor(R.id.tvWidgetHeaderQuake, quakeColor)
                views.setOnClickPendingIntent(R.id.tvWidgetHeaderQuake, openAppPendingIntent)
            } else {
                views.setViewVisibility(R.id.tvWidgetHeaderQuake, View.GONE)
            }
        }

        private fun computeUniformMetrics(
            widgetWidthDp: Float,
            widgetHeightDp: Float,
            activeBottomRows: Int,
            row4Mode: String
        ): Triple<Float, Float, Float> {
            val hasExactSize = widgetWidthDp > 0f && widgetHeightDp > 0f
            if (!hasExactSize) return Triple(42f, 14.5f, 34f)
            val bodyHeightDp = (widgetHeightDp - 24f).coerceAtLeast(88f)
            val topHeightDp = (bodyHeightDp * 0.36f).coerceIn(34f, 56f)
            val rowHeightDp = ((bodyHeightDp - topHeightDp) / activeBottomRows.toFloat()).coerceAtLeast(14f)
            val colWidthDp = (widgetWidthDp / 4f).coerceAtLeast(56f)
            val widthDivisor = if (row4Mode == WidgetStyleHelper.ROW4_BOTH) 5.35f else 5.1f
            val maxByHeight = (rowHeightDp * 0.79f).coerceIn(10.5f, 17.5f)
            val maxByWidth = (colWidthDp / widthDivisor).coerceIn(10.5f, 17.5f)
            val uniformTextDp = minOf(maxByHeight, maxByWidth)
            val iconTextDp = (topHeightDp * 0.80f).coerceIn(26f, 46f)
            return Triple(topHeightDp, uniformTextDp, iconTextDp)
        }

        private fun bind4DaysView(
            appContext: Context,
            appWidgetId: Int,
            views: RemoteViews,
            prefs: android.content.SharedPreferences,
            palette: WidgetStyleHelper.WidgetPalette,
            days: List<WeatherWidgetProvider.DayForecast>,
            widgetWidthDp: Float,
            widgetHeightDp: Float
        ) {
            val showMoon = prefs.getBoolean("show_widget_moon", true)
            val showWind = prefs.getBoolean("show_widget_wind", true)
            val showWindGust = prefs.getBoolean(WeatherNotificationHelper.PREF_WIDGET_SHOW_WIND_GUST, true)
            val showRain = prefs.getBoolean("show_widget_rain", true)
            val row4Mode = WidgetStyleHelper.getRow4Mode(appContext)
            val windThreshold = prefs.getFloat("notif_wind_threshold", 35.0f)

            val activeBottomRows = 2 + (if (showWind) 1 else 0) + (if (showRain) 1 else 0)
            val hasExactSize = widgetWidthDp > 0f && widgetHeightDp > 0f
            val (topHeightDp, uniformTextDp, iconTextDp) = computeUniformMetrics(
                widgetWidthDp, widgetHeightDp, activeBottomRows, row4Mode
            )
            val dayTextDp = (10.5f * 2.5f).coerceAtMost(topHeightDp * 0.65f)
            val camTextDp = dayTextDp * 0.90f

            val cardIds = intArrayOf(R.id.iCard0, R.id.iCard1, R.id.iCard2, R.id.iCard3)
            val iconBoxIds = intArrayOf(R.id.iIconBox0, R.id.iIconBox1, R.id.iIconBox2, R.id.iIconBox3)
            val iconIds = intArrayOf(R.id.iIcon0, R.id.iIcon1, R.id.iIcon2, R.id.iIcon3)
            val dayIds = intArrayOf(R.id.iDay0, R.id.iDay1, R.id.iDay2, R.id.iDay3)
            val camIds = intArrayOf(R.id.iCam0, R.id.iCam1, R.id.iCam2, R.id.iCam3)
            val windRowIds = intArrayOf(R.id.iWindRow0, R.id.iWindRow1, R.id.iWindRow2, R.id.iWindRow3)
            val windArrowIds = intArrayOf(R.id.iWindArrow0, R.id.iWindArrow1, R.id.iWindArrow2, R.id.iWindArrow3)
            val windIds = intArrayOf(R.id.iWind0, R.id.iWind1, R.id.iWind2, R.id.iWind3)
            val tempIconIds = intArrayOf(R.id.iTempIcon0, R.id.iTempIcon1, R.id.iTempIcon2, R.id.iTempIcon3)
            val tempIds = intArrayOf(R.id.iTemp0, R.id.iTemp1, R.id.iTemp2, R.id.iTemp3)
            val rainRowIds = intArrayOf(R.id.iRainRow0, R.id.iRainRow1, R.id.iRainRow2, R.id.iRainRow3)
            val rainIds = intArrayOf(R.id.iRain0, R.id.iRain1, R.id.iRain2, R.id.iRain3)
            val uvStartIds = intArrayOf(R.id.iUvStart0, R.id.iUvStart1, R.id.iUvStart2, R.id.iUvStart3)

            for (col in 0 until 4) {
                if (hasExactSize) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        views.setViewLayoutHeight(iconBoxIds[col], topHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                    }
                    views.setTextViewTextSize(iconIds[col], TypedValue.COMPLEX_UNIT_DIP, iconTextDp)
                    views.setTextViewTextSize(dayIds[col], TypedValue.COMPLEX_UNIT_DIP, dayTextDp)
                    views.setTextViewTextSize(camIds[col], TypedValue.COMPLEX_UNIT_DIP, camTextDp)
                    views.setTextViewTextSize(windIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(tempIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(rainIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(uvStartIds[col], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                }

                if (col < days.size) {
                    val d = days[col]
                    views.setViewVisibility(cardIds[col], View.VISIBLE)
                    bindSingleDayCardContent(
                        views = views,
                        day = d,
                        palette = palette,
                        showMoon = showMoon,
                        showWind = showWind,
                        showWindGust = showWindGust,
                        showRain = showRain,
                        row4Mode = row4Mode,
                        windThreshold = windThreshold,
                        cardId = cardIds[col],
                        iconId = iconIds[col],
                        dayId = dayIds[col],
                        camId = camIds[col],
                        windRowId = windRowIds[col],
                        windArrowId = windArrowIds[col],
                        windId = windIds[col],
                        tempIconId = tempIconIds[col],
                        tempId = tempIds[col],
                        rainRowId = rainRowIds[col],
                        rainId = rainIds[col],
                        uvStartId = uvStartIds[col],
                        isSelectedCard = false,
                        forceKeepAll4Rows = false
                    )
                    views.setOnClickPendingIntent(
                        cardIds[col],
                        createSelectDayPendingIntent(appContext, appWidgetId, col)
                    )
                } else {
                    views.setViewVisibility(cardIds[col], View.INVISIBLE)
                }
            }
        }

        private fun bindDayDetailView(
            appContext: Context,
            appWidgetId: Int,
            views: RemoteViews,
            prefs: android.content.SharedPreferences,
            palette: WidgetStyleHelper.WidgetPalette,
            bundle: ConsistentDayBundle,
            widgetWidthDp: Float,
            widgetHeightDp: Float
        ) {
            val showMoon = prefs.getBoolean("show_widget_moon", true)
            val showWindGust = prefs.getBoolean(WeatherNotificationHelper.PREF_WIDGET_SHOW_WIND_GUST, true)
            val row4Mode = WidgetStyleHelper.getRow4Mode(appContext)
            val windThreshold = prefs.getFloat("notif_wind_threshold", 35.0f)

            // En la vista detalle siempre mantenemos las 4 filas activas para alineación exacta 1:1
            val hasExactSize = widgetWidthDp > 0f && widgetHeightDp > 0f
            val (topHeightDp, uniformTextDp, iconTextDp) = computeUniformMetrics(
                widgetWidthDp, widgetHeightDp, activeBottomRows = 4, row4Mode = row4Mode
            )
            val dayTextDp = (10.5f * 2.3f).coerceAtMost(topHeightDp * 0.62f)
            val camTextDp = dayTextDp * 0.85f
            val hourlyColWidthDp = if (hasExactSize) ((widgetWidthDp * 0.745f) / 7f).coerceAtLeast(28f) else 36f
            val maxTimeByWidth = (hourlyColWidthDp / 3.25f).coerceIn(9f, 12.5f)
            val hourlyTimeTextDp = minOf((uniformTextDp * 0.80f).coerceIn(9.5f, 12.5f), maxTimeByWidth)
            val hourlyIconTextDp = (topHeightDp * 0.40f).coerceIn(13f, 20f)

            if (hasExactSize) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    views.setViewLayoutHeight(R.id.detailIconBox, topHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                }
                views.setTextViewTextSize(R.id.detailIcon, TypedValue.COMPLEX_UNIT_DIP, (iconTextDp * 0.94f).coerceIn(24f, 42f))
                views.setTextViewTextSize(R.id.detailDay, TypedValue.COMPLEX_UNIT_DIP, dayTextDp)
                views.setTextViewTextSize(R.id.detailCam, TypedValue.COMPLEX_UNIT_DIP, camTextDp)
                views.setTextViewTextSize(R.id.detailWind, TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                views.setTextViewTextSize(R.id.detailTemp, TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                views.setTextViewTextSize(R.id.detailRain, TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                views.setTextViewTextSize(R.id.detailUvStart, TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
            }

            // Tarjeta resumen izquierda del día pulsado (pulsar vuelve a los 4 días)
            bindSingleDayCardContent(
                views = views,
                day = bundle.day,
                palette = palette,
                showMoon = showMoon,
                showWind = true,
                showWindGust = showWindGust,
                showRain = true,
                row4Mode = row4Mode,
                windThreshold = windThreshold,
                cardId = R.id.detailDayCard,
                iconId = R.id.detailIcon,
                dayId = R.id.detailDay,
                camId = R.id.detailCam,
                windRowId = R.id.detailWindRow,
                windArrowId = R.id.detailWindArrow,
                windId = R.id.detailWind,
                tempIconId = R.id.detailTempIcon,
                tempId = R.id.detailTemp,
                rainRowId = R.id.detailRainRow,
                rainId = R.id.detailRain,
                uvStartId = R.id.detailUvStart,
                isSelectedCard = true,
                forceKeepAll4Rows = true
            )
            views.setOnClickPendingIntent(
                R.id.detailDayCard,
                createBackToDaysPendingIntent(appContext, appWidgetId)
            )

            val slots = bundle.slots

            val colIds = intArrayOf(
                R.id.dhCol0, R.id.dhCol1, R.id.dhCol2, R.id.dhCol3,
                R.id.dhCol4, R.id.dhCol5, R.id.dhCol6
            )
            val topIds = intArrayOf(
                R.id.dhTop0, R.id.dhTop1, R.id.dhTop2, R.id.dhTop3,
                R.id.dhTop4, R.id.dhTop5, R.id.dhTop6
            )
            val divIds = intArrayOf(
                R.id.dhDiv1, R.id.dhDiv2, R.id.dhDiv3,
                R.id.dhDiv4, R.id.dhDiv5, R.id.dhDiv6
            )
            val timeIds = intArrayOf(
                R.id.dhTime0, R.id.dhTime1, R.id.dhTime2, R.id.dhTime3,
                R.id.dhTime4, R.id.dhTime5, R.id.dhTime6
            )
            val iconIds = intArrayOf(
                R.id.dhIcon0, R.id.dhIcon1, R.id.dhIcon2, R.id.dhIcon3,
                R.id.dhIcon4, R.id.dhIcon5, R.id.dhIcon6
            )
            val windArrowIds = intArrayOf(
                R.id.dhWindArrow0, R.id.dhWindArrow1, R.id.dhWindArrow2, R.id.dhWindArrow3,
                R.id.dhWindArrow4, R.id.dhWindArrow5, R.id.dhWindArrow6
            )
            val windIds = intArrayOf(
                R.id.dhWind0, R.id.dhWind1, R.id.dhWind2, R.id.dhWind3,
                R.id.dhWind4, R.id.dhWind5, R.id.dhWind6
            )
            val tempIds = intArrayOf(
                R.id.dhTemp0, R.id.dhTemp1, R.id.dhTemp2, R.id.dhTemp3,
                R.id.dhTemp4, R.id.dhTemp5, R.id.dhTemp6
            )
            val rainIds = intArrayOf(
                R.id.dhRain0, R.id.dhRain1, R.id.dhRain2, R.id.dhRain3,
                R.id.dhRain4, R.id.dhRain5, R.id.dhRain6
            )
            val uvIds = intArrayOf(
                R.id.dhUv0, R.id.dhUv1, R.id.dhUv2, R.id.dhUv3,
                R.id.dhUv4, R.id.dhUv5, R.id.dhUv6
            )

            val dividerColor = if (palette.isDark) Color.parseColor("#334155") else Color.parseColor("#D8E0EA")
            val nightSplitColor = if (palette.isDark) Color.parseColor("#475569") else Color.parseColor("#B8C7D9")
            val nightBgColor = if (palette.isDark) Color.parseColor("#2463B3ED") else Color.parseColor("#182B6CB0")
            val sunsetBgColor = if (palette.isDark) Color.parseColor("#28F6AD55") else Color.parseColor("#24ED8936")
            val timeTextColor = if (palette.isDark) Color.parseColor("#CBD5E1") else Color.parseColor("#4A5568")
            val pastTimeColor = if (palette.isDark) Color.parseColor("#64748B") else Color.parseColor("#A0AEC0")

            for (dIdx in divIds.indices) {
                val color = if (dIdx == 1) nightSplitColor else dividerColor
                views.setInt(divIds[dIdx], "setBackgroundColor", color)
            }

            for (i in DAY_SLOTS.indices) {
                val slot = slots[i]

                // Sombreado de noche (0–3 y 4–7) y tono naranja suave en la columna del atardecer
                val colBgColor = when {
                    slot.isSunset -> sunsetBgColor
                    slot.isNight -> nightBgColor
                    else -> Color.TRANSPARENT
                }
                views.setInt(colIds[i], "setBackgroundColor", colBgColor)

                // Misma altura de zona superior que el icono del día + mismo tamaño de texto que el día
                if (hasExactSize) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        views.setViewLayoutHeight(topIds[i], topHeightDp, TypedValue.COMPLEX_UNIT_DIP)
                    }
                    views.setTextViewTextSize(timeIds[i], TypedValue.COMPLEX_UNIT_DIP, hourlyTimeTextDp)
                    views.setTextViewTextSize(iconIds[i], TypedValue.COMPLEX_UNIT_DIP, hourlyIconTextDp)
                    views.setTextViewTextSize(windIds[i], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(tempIds[i], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(rainIds[i], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                    views.setTextViewTextSize(uvIds[i], TypedValue.COMPLEX_UNIT_DIP, uniformTextDp)
                }

                // Cabecera superior: franja horaria + pequeño icono meteorológico
                views.setTextViewText(timeIds[i], slot.label)
                views.setTextColor(timeIds[i], if (slot.isPast) pastTimeColor else timeTextColor)
                if (!slot.isPast && slot.icon.isNotEmpty()) {
                    views.setViewVisibility(iconIds[i], View.VISIBLE)
                    views.setTextViewText(iconIds[i], slot.icon)
                } else {
                    views.setViewVisibility(iconIds[i], View.INVISIBLE)
                    views.setTextViewText(iconIds[i], "☀️")
                }

                if (slot.isPast) {
                    // Franja ya pasada del día de hoy: celdas limpias para coincidir al 100% con el resumen del día
                    views.setViewVisibility(windArrowIds[i], View.GONE)
                    views.setTextViewText(windIds[i], "")
                    views.setTextViewText(tempIds[i], "")
                    views.setViewVisibility(rainIds[i], View.INVISIBLE)
                    views.setTextViewText(rainIds[i], "0")
                    views.setViewVisibility(uvIds[i], View.INVISIBLE)
                    views.setTextViewText(uvIds[i], "3")
                    continue
                }

                // 1.º VIENTO (media del rango)
                if (slot.avgWindSpeed != null) {
                    val wColor = if (slot.avgWindSpeed >= windThreshold) palette.red else palette.green
                    val arrowRes = degreesToArrowDrawableRes(slot.avgWindDeg)
                    if (arrowRes != 0) {
                        views.setViewVisibility(windArrowIds[i], View.VISIBLE)
                        views.setImageViewResource(windArrowIds[i], arrowRes)
                        views.setInt(windArrowIds[i], "setColorFilter", wColor)
                    } else {
                        views.setViewVisibility(windArrowIds[i], View.GONE)
                    }
                    views.setTextViewText(windIds[i], slot.avgWindSpeed.toString())
                    views.setTextColor(windIds[i], wColor)
                } else {
                    views.setViewVisibility(windArrowIds[i], View.GONE)
                    views.setTextViewText(windIds[i], "")
                }

                // 2.º TEMPERATURA (media del rango)
                if (slot.avgTemp != null) {
                    val tColor = when {
                        slot.avgTemp >= 30 -> palette.red
                        slot.avgTemp <= 10 -> palette.blue
                        else -> palette.green
                    }
                    views.setTextViewText(tempIds[i], "${slot.avgTemp}°")
                    views.setTextColor(tempIds[i], tColor)
                } else {
                    views.setTextViewText(tempIds[i], "")
                }

                // 3.º AGUA (total de litros del rango SIN paraguas: vacío si 0, "0" si >0 y <0.5, redondeo si >=0.5)
                if (slot.totalRainMm > 0.0001) {
                    val rainLabel = if (slot.totalRainMm < 0.5) "0" else slot.totalRainMm.roundToInt().toString()
                    views.setViewVisibility(rainIds[i], View.VISIBLE)
                    views.setTextViewText(rainIds[i], rainLabel)
                    views.setTextColor(rainIds[i], palette.rainBlue)
                } else {
                    views.setViewVisibility(rainIds[i], View.INVISIBLE)
                    views.setTextViewText(rainIds[i], "0")
                }

                // 4.º UV (solo si es 3 o superior, usando el mismo umbral >= 2.95 que la previsión del día)
                if (slot.maxUv >= 2.95) {
                    val uvDisplay = slot.maxUv.roundToInt().coerceAtLeast(3)
                    val uvColor = if (uvDisplay >= 6) palette.red else palette.orange
                    views.setViewVisibility(uvIds[i], View.VISIBLE)
                    views.setTextViewText(uvIds[i], uvDisplay.toString())
                    views.setTextColor(uvIds[i], uvColor)
                } else {
                    views.setViewVisibility(uvIds[i], View.INVISIBLE)
                    views.setTextViewText(uvIds[i], "3")
                }
            }
        }

        private fun bindSingleDayCardContent(
            views: RemoteViews,
            day: WeatherWidgetProvider.DayForecast,
            palette: WidgetStyleHelper.WidgetPalette,
            showMoon: Boolean,
            showWind: Boolean,
            showWindGust: Boolean,
            showRain: Boolean,
            row4Mode: String,
            windThreshold: Float,
            cardId: Int,
            iconId: Int,
            dayId: Int,
            camId: Int,
            windRowId: Int,
            windArrowId: Int,
            windId: Int,
            tempIconId: Int,
            tempId: Int,
            rainRowId: Int,
            rainId: Int,
            uvStartId: Int,
            isSelectedCard: Boolean,
            forceKeepAll4Rows: Boolean
        ) {
            views.setTextViewText(iconId, day.icon)
            views.setTextViewText(dayId, day.dayName)

            val isWeekend = (day.dayName == "S" || day.dayName == "D")
            if (isSelectedCard) {
                val selectedBg = if (palette.isDark) {
                    R.drawable.bg_widget_selected_day_dark
                } else {
                    R.drawable.bg_widget_selected_day_light
                }
                views.setInt(cardId, "setBackgroundResource", selectedBg)
            } else if (isWeekend) {
                views.setInt(cardId, "setBackgroundResource", palette.weekendCardBgRes)
            } else {
                views.setInt(cardId, "setBackgroundResource", 0)
            }

            if (isWeekend) {
                views.setInt(dayId, "setBackgroundResource", palette.weekendPillBgRes)
                views.setTextColor(dayId, palette.weekendText)
            } else {
                views.setInt(dayId, "setBackgroundResource", palette.dayPillBgRes)
                views.setTextColor(dayId, palette.dayText)
            }

            if (showMoon && day.hasGoodMoonPhoto) {
                views.setViewVisibility(camId, View.VISIBLE)
                views.setInt(camId, "setBackgroundResource", palette.moonPillBgRes)
                views.setTextViewText(camId, "📷")
            } else {
                views.setViewVisibility(camId, View.GONE)
            }

            // Fila 1: Viento
            if (showWind || forceKeepAll4Rows) {
                views.setViewVisibility(windRowId, View.VISIBLE)
                val windParts = buildStyledWindParts(day.windText, day.windSpeedVal, windThreshold, showWindGust, palette)
                val arrowRes = arrowSymbolToDrawableRes(windParts.arrow)
                if (arrowRes != 0) {
                    views.setViewVisibility(windArrowId, View.VISIBLE)
                    views.setImageViewResource(windArrowId, arrowRes)
                    views.setInt(windArrowId, "setColorFilter", windParts.arrowColor)
                } else {
                    views.setViewVisibility(windArrowId, View.GONE)
                }
                views.setTextViewText(windId, windParts.body)
            } else {
                views.setViewVisibility(windRowId, View.GONE)
            }

            // Fila 2: Temperatura
            if (day.maxTemp.isNotEmpty()) {
                val maxVal = day.maxTemp.toIntOrNull() ?: 0
                val minVal = day.minTemp.toIntOrNull() ?: 99
                val tempColor = when {
                    maxVal >= 30 -> palette.red
                    minVal <= 10 -> palette.blue
                    else -> palette.green
                }
                views.setTextViewText(tempId, "${day.maxTemp} / ${day.minTemp}")
                views.setTextColor(tempId, tempColor)
                views.setInt(tempIconId, "setColorFilter", tempColor)
            }

            // Fila 3: Agua / Lluvia (con paraguas en la tarjeta del día)
            val rainNumber = if (showRain || forceKeepAll4Rows) WeatherWidgetProvider.stripRainIcon(day.rainStr) else ""
            if (!showRain && !forceKeepAll4Rows) {
                views.setViewVisibility(rainRowId, View.GONE)
            } else if (rainNumber.isNotEmpty()) {
                views.setViewVisibility(rainRowId, View.VISIBLE)
                views.setViewVisibility(rainId, View.VISIBLE)
                views.setTextViewText(rainId, rainNumber)
                views.setTextColor(rainId, palette.rainBlue)
                views.setTextViewCompoundDrawables(rainId, R.drawable.ic_umbrella_blue_large, 0, 0, 0)
            } else {
                views.setViewVisibility(rainRowId, View.VISIBLE)
                views.setViewVisibility(rainId, View.INVISIBLE)
                views.setTextViewText(rainId, "18")
                views.setTextViewCompoundDrawables(rainId, R.drawable.ic_umbrella_blue_large, 0, 0, 0)
            }

            // Fila 4: Personalizable (UV / Deporte / Ambos)
            val uvFormatted = WeatherWidgetProvider.formatUvRangeForWidget(day.uvStart, day.uvEnd)
            val row4Text = WidgetStyleHelper.buildRow4Text(
                mode = row4Mode,
                uvFormatted = uvFormatted,
                outdoorBadge = day.outdoorBadge,
                palette = palette
            )
            if (row4Text != null) {
                views.setViewVisibility(uvStartId, View.VISIBLE)
                views.setTextViewText(uvStartId, row4Text)
            } else {
                views.setViewVisibility(uvStartId, View.INVISIBLE)
                views.setTextViewText(uvStartId, "UV 11-5")
            }
        }

        /**
         * Calcula conjuntamente el resumen del día y sus 7 franjas horarias desde la MISMA serie
         * horaria y aplicando el MISMO recorte horario (para hoy: desde la hora actual en adelante;
         * para días futuros: 0..23). Así lluvia, viento, temperatura, UV e iconos coinciden al 100%.
         */
        private fun buildConsistentDayAndSlots(
            context: Context,
            dayIdx: Int,
            baseDay: WeatherWidgetProvider.DayForecast
        ): ConsistentDayBundle {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val nowDate = LocalDate.now()
            val cachedDateStr = prefs.getString("cached_date", null)
            val baseDate = try {
                if (!cachedDateStr.isNullOrEmpty()) LocalDate.parse(cachedDateStr) else nowDate
            } catch (_: Exception) {
                nowDate
            }
            val targetDate = baseDate.plusDays(dayIdx.toLong())
            val targetDateStr = targetDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
            val isToday = (targetDate == nowDate)
            val minHour = if (isToday) LocalTime.now().hour else 0

            val savedLat = prefs.getFloat("lat", 36.4578f).toDouble()
            val savedLon = prefs.getFloat("lon", -5.9272f).toDouble()
            val fallbackSunsetHour = try {
                MainActivityHelper.calculateSunTimesStatic(targetDate, savedLat, savedLon).sunsetHour
            } catch (_: Exception) {
                -1
            }

            // 1. Fuente principal: JSON crudo de Open-Meteo
            val rawJson = prefs.getString("cached_open_meteo_raw_json", null)
            if (!rawJson.isNullOrBlank()) {
                computeBundleFromOpenMeteoJson(rawJson, targetDateStr, minHour, baseDay, fallbackSunsetHour)?.let { return it }
            }

            // 2. Respaldo: array horario guardado por MainActivity
            val mainHourlyJson = prefs.getString("cached_hourly_json", null)
            if (!mainHourlyJson.isNullOrBlank()) {
                computeBundleFromMainHourlyJson(mainHourlyJson, targetDateStr, minHour, baseDay, fallbackSunsetHour)?.let { return it }
            }

            val emptySlots = DAY_SLOTS.map {
                val isSlotNight = it.isNight || (fallbackSunsetHour >= 0 && it.hours.first > fallbackSunsetHour)
                DayHourlySlot(
                    label = it.label,
                    isNight = isSlotNight,
                    isSunset = fallbackSunsetHour in it.hours,
                    isPast = it.hours.last < minHour,
                    icon = "",
                    avgWindSpeed = null,
                    avgWindDeg = 0,
                    avgTemp = null,
                    totalRainMm = 0.0,
                    maxUv = 0.0
                )
            }
            return ConsistentDayBundle(day = baseDay, slots = emptySlots)
        }

        private fun computeBundleFromOpenMeteoJson(
            rawJson: String,
            targetDateStr: String,
            minHour: Int,
            baseDay: WeatherWidgetProvider.DayForecast,
            fallbackSunsetHour: Int
        ): ConsistentDayBundle? {
            val root = try {
                JSONObject(rawJson)
            } catch (_: Exception) {
                return null
            }
            val hourly = root.optJSONObject("hourly") ?: return null
            val times = hourly.optJSONArray("time") ?: return null
            val tempArr = hourly.optJSONArray("temperature_2m")
            val windArr = hourly.optJSONArray("wind_speed_10m")
            val gustArr = hourly.optJSONArray("wind_gusts_10m")
            val windDirArr = hourly.optJSONArray("wind_direction_10m")
            val rainArr = hourly.optJSONArray("precipitation")
            val uvArr = hourly.optJSONArray("uv_index")
            val codeArr = hourly.optJSONArray("weather_code")

            // Hora exacta del atardecer para el día seleccionado
            var sunsetHour = fallbackSunsetHour
            val dailyObj = root.optJSONObject("daily")
            val dailyTimes = dailyObj?.optJSONArray("time")
            val dailySunsets = dailyObj?.optJSONArray("sunset")
            if (dailyTimes != null && dailySunsets != null) {
                for (i in 0 until minOf(dailyTimes.length(), dailySunsets.length())) {
                    if (dailyTimes.optString(i, "").startsWith(targetDateStr)) {
                        val sIso = dailySunsets.optString(i, "")
                        if (sIso.length >= 13) {
                            sIso.substring(11, 13).toIntOrNull()?.let { sunsetHour = it }
                        }
                        break
                    }
                }
            }

            val hourToIdx = HashMap<Int, Int>(24)
            for (i in 0 until times.length()) {
                val ts = times.optString(i, "")
                if (ts.length >= 13 && ts.startsWith(targetDateStr)) {
                    ts.substring(11, 13).toIntOrNull()?.let { hh ->
                        hourToIdx[hh] = i
                    }
                }
            }
            if (hourToIdx.isEmpty()) return null

            // Acumuladores globales del día sobre exactamente las horas >= minHour
            var dayTempMin = Double.POSITIVE_INFINITY
            var dayTempMax = Double.NEGATIVE_INFINITY
            var dayWindMax = -1.0
            var dayGustMax = -1.0
            var daySinSum = 0.0
            var dayCosSum = 0.0
            var dayDirCount = 0
            var dayRainTotal = 0.0
            var dayUvMax = 0.0
            var firstUv3Hour = -1
            var lastUv3Hour = -1
            val dayCodes = ArrayList<Int>(24)

            val slots = DAY_SLOTS.map { spec ->
                var windSum = 0.0
                var windCount = 0
                var sinSum = 0.0
                var cosSum = 0.0
                var dirCount = 0
                var tempSum = 0.0
                var tempCount = 0
                var rainTotal = 0.0
                var slotMaxUv = 0.0
                var validHoursInSlot = 0
                val slotCodes = ArrayList<Int>(4)

                for (h in spec.hours) {
                    if (h < minHour) continue
                    val idx = hourToIdx[h] ?: continue
                    validHoursInSlot++

                    var curWind = 1.0
                    if (windArr != null && idx < windArr.length() && !windArr.isNull(idx)) {
                        val v = windArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            windSum += v
                            windCount++
                            curWind = v.coerceAtLeast(0.5)
                            if (v > dayWindMax) dayWindMax = v
                        }
                    }

                    if (gustArr != null && idx < gustArr.length() && !gustArr.isNull(idx)) {
                        val g = gustArr.optDouble(idx, Double.NaN)
                        if (!g.isNaN() && g > dayGustMax) dayGustMax = g
                    }

                    if (windDirArr != null && idx < windDirArr.length() && !windDirArr.isNull(idx)) {
                        val deg = windDirArr.optDouble(idx, Double.NaN)
                        if (!deg.isNaN()) {
                            val rad = Math.toRadians(deg)
                            sinSum += sin(rad) * curWind
                            cosSum += cos(rad) * curWind
                            dirCount++
                            daySinSum += sin(rad) * curWind
                            dayCosSum += cos(rad) * curWind
                            dayDirCount++
                        }
                    }

                    if (tempArr != null && idx < tempArr.length() && !tempArr.isNull(idx)) {
                        val v = tempArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            tempSum += v
                            tempCount++
                            if (v < dayTempMin) dayTempMin = v
                            if (v > dayTempMax) dayTempMax = v
                        }
                    }

                    if (rainArr != null && idx < rainArr.length() && !rainArr.isNull(idx)) {
                        val v = rainArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN() && v > 0.0) {
                            rainTotal += v
                            dayRainTotal += v
                        }
                    }

                    if (uvArr != null && idx < uvArr.length() && !uvArr.isNull(idx)) {
                        val v = uvArr.optDouble(idx, Double.NaN)
                        if (!v.isNaN()) {
                            val clamped = v.coerceAtLeast(0.0)
                            if (clamped > slotMaxUv) slotMaxUv = clamped
                            if (clamped > dayUvMax) dayUvMax = clamped
                            if (clamped >= 2.95) {
                                if (firstUv3Hour == -1) firstUv3Hour = h
                                lastUv3Hour = h
                            }
                        }
                    }

                    if (codeArr != null && idx < codeArr.length() && !codeArr.isNull(idx)) {
                        val c = codeArr.optInt(idx, -1)
                        if (c >= 0) {
                            slotCodes.add(c)
                            dayCodes.add(c)
                        }
                    }
                }

                val isPast = (validHoursInSlot == 0)
                val isSlotSunset = sunsetHour in spec.hours
                val isSlotNight = spec.isNight || (sunsetHour >= 0 && spec.hours.first > sunsetHour)
                val avgDeg = if (dirCount > 0) {
                    (((Math.toDegrees(atan2(sinSum, cosSum)) % 360.0) + 360.0) % 360.0).roundToInt()
                } else {
                    0
                }
                val slotIcon = if (isPast) "" else pickSlotEmoji(slotCodes, rainTotal, isSlotNight)

                DayHourlySlot(
                    label = spec.label,
                    isNight = isSlotNight,
                    isSunset = isSlotSunset,
                    isPast = isPast,
                    icon = slotIcon,
                    avgWindSpeed = if (windCount > 0) (windSum / windCount).roundToInt() else null,
                    avgWindDeg = avgDeg,
                    avgTemp = if (tempCount > 0) (tempSum / tempCount).roundToInt() else null,
                    totalRainMm = rainTotal,
                    maxUv = slotMaxUv
                )
            }

            // Resumen del día 100% coherente con las 7 franjas horarias
            val dayRainStr = when {
                dayRainTotal <= 0.0001 -> ""
                dayRainTotal < 0.5 -> "☂\uFE0E0"
                else -> "☂\uFE0E${dayRainTotal.roundToInt()}"
            }
            val dayMaxTempStr = if (dayTempMax > Double.NEGATIVE_INFINITY) dayTempMax.roundToInt().toString() else baseDay.maxTemp
            val dayMinTempStr = if (dayTempMin < Double.POSITIVE_INFINITY) dayTempMin.roundToInt().toString() else baseDay.minTemp
            val dayWindInt = if (dayWindMax >= 0.0) dayWindMax.roundToInt() else baseDay.windSpeedVal
            val dayGustInt = if (dayGustMax >= 0.0) dayGustMax.roundToInt() else dayWindInt
            val dayWindDeg = if (dayDirCount > 0) {
                (((Math.toDegrees(atan2(daySinSum, dayCosSum)) % 360.0) + 360.0) % 360.0).roundToInt()
            } else {
                0
            }
            val dayWindText = if (dayWindMax >= 0.0) {
                val arrow = degreesToArrowSymbol(dayWindDeg)
                if (dayGustInt > dayWindInt && dayGustInt > 0) "$arrow $dayWindInt ($dayGustInt)" else "$arrow $dayWindInt"
            } else {
                baseDay.windText
            }
            val dayUvStart = if (firstUv3Hour != -1) firstUv3Hour.toString() else ""
            val dayUvEnd = if (lastUv3Hour != -1) (lastUv3Hour + 1).toString() else ""
            val dayIcon = if (dayCodes.isNotEmpty()) pickSlotEmoji(dayCodes, dayRainTotal, isNight = false) else baseDay.icon

            val consistentDay = baseDay.copy(
                icon = dayIcon,
                windText = dayWindText,
                windSpeedVal = dayWindInt,
                maxTemp = dayMaxTempStr,
                minTemp = dayMinTempStr,
                rainStr = dayRainStr,
                uvMax = dayUvMax.roundToInt(),
                uvStart = dayUvStart,
                uvEnd = dayUvEnd
            )
            return ConsistentDayBundle(day = consistentDay, slots = slots)
        }

        private fun computeBundleFromMainHourlyJson(
            arrJson: String,
            targetDateStr: String,
            minHour: Int,
            baseDay: WeatherWidgetProvider.DayForecast,
            fallbackSunsetHour: Int
        ): ConsistentDayBundle? {
            val arr = try {
                JSONArray(arrJson)
            } catch (_: Exception) {
                return null
            }
            val hourToObj = HashMap<Int, JSONObject>(24)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("isEvent", false)) continue
                val date = obj.optString("itemDate", "")
                val time = obj.optString("time", "")
                if (date == targetDateStr && time.length >= 2) {
                    time.substring(0, 2).toIntOrNull()?.let { hh ->
                        hourToObj[hh] = obj
                    }
                }
            }
            if (hourToObj.isEmpty()) return null

            var dayTempMin = Double.POSITIVE_INFINITY
            var dayTempMax = Double.NEGATIVE_INFINITY
            var dayWindMax = -1.0
            var dayRainTotal = 0.0
            var firstUv3Hour = -1
            var lastUv3Hour = -1

            val slots = DAY_SLOTS.map { spec ->
                var windSum = 0.0
                var windCount = 0
                var sinSum = 0.0
                var cosSum = 0.0
                var dirCount = 0
                var tempSum = 0.0
                var tempCount = 0
                var rainTotal = 0.0
                var slotMaxUv = 0.0
                var validHoursInSlot = 0
                var bestIcon = ""

                for (h in spec.hours) {
                    if (h < minHour) continue
                    val obj = hourToObj[h] ?: continue
                    validHoursInSlot++

                    val windStr = obj.optString("wind", "").trim()
                    val numMatch = Regex("(\\d+)").find(windStr)
                    val curWind = numMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.also {
                        windSum += it
                        windCount++
                        if (it > dayWindMax) dayWindMax = it
                    }?.coerceAtLeast(0.5) ?: 1.0

                    arrowCharToDegrees(windStr.take(1))?.let { deg ->
                        val rad = Math.toRadians(deg)
                        sinSum += sin(rad) * curWind
                        cosSum += cos(rad) * curWind
                        dirCount++
                    }

                    obj.optString("temp", "").replace("°", "").trim().toDoubleOrNull()?.let {
                        tempSum += it
                        tempCount++
                        if (it < dayTempMin) dayTempMin = it
                        if (it > dayTempMax) dayTempMax = it
                    }

                    val rainRaw = obj.optString("rainLiters", "")
                        .replace("l", "", ignoreCase = true)
                        .replace("mm", "", ignoreCase = true)
                        .replace(",", ".")
                        .trim()
                    val rVal = rainRaw.toDoubleOrNull() ?: 0.0
                    if (rVal > 0.0) {
                        rainTotal += rVal
                        dayRainTotal += rVal
                    }

                    val uvVal = obj.optInt("uv", 0).coerceAtLeast(0).toDouble()
                    if (uvVal > slotMaxUv) slotMaxUv = uvVal
                    if (uvVal >= 3.0) {
                        if (firstUv3Hour == -1) firstUv3Hour = h
                        lastUv3Hour = h
                    }

                    val ic = obj.optString("icon", "").trim()
                    if (ic.isNotEmpty() && bestIcon.isEmpty()) bestIcon = ic
                }

                val isPast = (validHoursInSlot == 0)
                val isSlotSunset = fallbackSunsetHour in spec.hours
                val isSlotNight = spec.isNight || (fallbackSunsetHour >= 0 && spec.hours.first > fallbackSunsetHour)
                val avgDeg = if (dirCount > 0) {
                    (((Math.toDegrees(atan2(sinSum, cosSum)) % 360.0) + 360.0) % 360.0).roundToInt()
                } else {
                    0
                }
                val finalIcon = when {
                    isPast -> ""
                    rainTotal > 0.0001 -> "🌧️"
                    isSlotNight -> when (bestIcon) {
                        "☀️" -> "🌙"
                        "⛅" -> "☁️"
                        "" -> "🌙"
                        else -> bestIcon
                    }
                    bestIcon.isNotEmpty() -> bestIcon
                    else -> "⛅"
                }

                DayHourlySlot(
                    label = spec.label,
                    isNight = isSlotNight,
                    isSunset = isSlotSunset,
                    isPast = isPast,
                    icon = finalIcon,
                    avgWindSpeed = if (windCount > 0) (windSum / windCount).roundToInt() else null,
                    avgWindDeg = avgDeg,
                    avgTemp = if (tempCount > 0) (tempSum / tempCount).roundToInt() else null,
                    totalRainMm = rainTotal,
                    maxUv = slotMaxUv
                )
            }

            val dayRainStr = when {
                dayRainTotal <= 0.0001 -> ""
                dayRainTotal < 0.5 -> "☂\uFE0E0"
                else -> "☂\uFE0E${dayRainTotal.roundToInt()}"
            }
            val consistentDay = baseDay.copy(
                maxTemp = if (dayTempMax > Double.NEGATIVE_INFINITY) dayTempMax.roundToInt().toString() else baseDay.maxTemp,
                minTemp = if (dayTempMin < Double.POSITIVE_INFINITY) dayTempMin.roundToInt().toString() else baseDay.minTemp,
                rainStr = dayRainStr,
                uvStart = if (firstUv3Hour != -1) firstUv3Hour.toString() else "",
                uvEnd = if (lastUv3Hour != -1) (lastUv3Hour + 1).toString() else ""
            )
            return ConsistentDayBundle(day = consistentDay, slots = slots)
        }

        private fun pickSlotEmoji(codes: List<Int>, rainTotalMm: Double, isNight: Boolean): String {
            if (codes.isEmpty()) {
                return when {
                    rainTotalMm > 0.0001 -> "🌧️"
                    isNight -> "🌙"
                    else -> "⛅"
                }
            }
            // Si hay precipitación real en el tramo, priorizamos tormenta / nieve / lluvia
            if (rainTotalMm > 0.0001) {
                if (codes.any { it in 95..99 }) return "⛈️"
                if (codes.any { it in 71..77 }) return "❄️"
                return "🌧️"
            }
            // En franjas nocturnas nunca mostramos sol: despejado/poco nuboso -> luna, nuboso -> nube
            if (isNight) {
                var clearCnt = 0
                var cloudyCnt = 0
                for (c in codes) {
                    if (c == 0 || c == 1) clearCnt++ else cloudyCnt++
                }
                return if (clearCnt >= cloudyCnt) "🌙" else "☁️"
            }
            // Sin precipitación de día: elegimos el cielo predominante
            var overcastCnt = 0
            var partlyCnt = 0
            var clearCnt = 0
            for (c in codes) {
                when (c) {
                    0 -> clearCnt++
                    1, 2 -> partlyCnt++
                    else -> overcastCnt++
                }
            }
            return when {
                overcastCnt >= partlyCnt && overcastCnt >= clearCnt -> "☁️"
                partlyCnt >= clearCnt -> "⛅"
                else -> "☀️"
            }
        }

        private fun createSelectDayPendingIntent(context: Context, appWidgetId: Int, dayIdx: Int): PendingIntent {
            val intent = Intent(context, WeatherInteractive4DaysWidgetProvider::class.java).apply {
                action = ACTION_SELECT_DAY
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(EXTRA_DAY_INDEX, dayIdx)
            }
            val requestCode = (appWidgetId * 10) + dayIdx
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createBackToDaysPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
            val intent = Intent(context, WeatherInteractive4DaysWidgetProvider::class.java).apply {
                action = ACTION_BACK_TO_DAYS
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val requestCode = (appWidgetId * 10) + 9
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createRefreshPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
            val intent = Intent(context, WeatherInteractive4DaysWidgetProvider::class.java).apply {
                action = WeatherWidgetProvider.ACTION_REFRESH
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val requestCode = (appWidgetId * 10) + 8
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun arrowSymbolToDrawableRes(arrow: String): Int = when (arrow) {
            "↑" -> R.drawable.ic_wind_arrow_up
            "↗" -> R.drawable.ic_wind_arrow_up_right
            "→" -> R.drawable.ic_wind_arrow_right
            "↘" -> R.drawable.ic_wind_arrow_down_right
            "↓" -> R.drawable.ic_wind_arrow_down
            "↙" -> R.drawable.ic_wind_arrow_down_left
            "←" -> R.drawable.ic_wind_arrow_left
            "↖" -> R.drawable.ic_wind_arrow_up_left
            else -> 0
        }

        private fun degreesToArrowSymbol(deg: Int): String {
            val norm = ((deg % 360) + 360) % 360
            return when (((norm + 22) % 360) / 45) {
                0 -> "↓"
                1 -> "↙"
                2 -> "←"
                3 -> "↖"
                4 -> "↑"
                5 -> "↗"
                6 -> "→"
                7 -> "↘"
                else -> "•"
            }
        }

        private fun degreesToArrowDrawableRes(deg: Int): Int {
            val norm = ((deg % 360) + 360) % 360
            return when (((norm + 22) % 360) / 45) {
                0 -> R.drawable.ic_wind_arrow_down
                1 -> R.drawable.ic_wind_arrow_down_left
                2 -> R.drawable.ic_wind_arrow_left
                3 -> R.drawable.ic_wind_arrow_up_left
                4 -> R.drawable.ic_wind_arrow_up
                5 -> R.drawable.ic_wind_arrow_up_right
                6 -> R.drawable.ic_wind_arrow_right
                7 -> R.drawable.ic_wind_arrow_down_right
                else -> 0
            }
        }

        private fun arrowCharToDegrees(ch: String): Double? = when (ch) {
            "↓" -> 0.0
            "↙" -> 45.0
            "←" -> 90.0
            "↖" -> 135.0
            "↑" -> 180.0
            "↗" -> 225.0
            "→" -> 270.0
            "↘" -> 315.0
            else -> null
        }

        private fun buildStyledWindParts(
            rawWind: String,
            meanSpeed: Int,
            windThreshold: Float,
            showWindGust: Boolean,
            palette: WidgetStyleHelper.WidgetPalette
        ): StyledWindParts {
            val greenColor = palette.green
            val redColor = palette.red
            val clean = WeatherWidgetProvider.sanitizeWidgetWind(rawWind).trim()
            if (clean.isEmpty()) return StyledWindParts("", greenColor, "")

            val firstSpace = clean.indexOf(' ')
            val hasLeadingArrow = firstSpace > 0 && clean[0].digitToIntOrNull() == null
            val arrow = if (hasLeadingArrow) clean.substring(0, firstSpace).trim() else ""
            val rawBodyStr = if (hasLeadingArrow) clean.substring(firstSpace + 1).trim() else clean
            val bodyStr = if (showWindGust) {
                rawBodyStr
            } else {
                rawBodyStr.replace(GUST_REGEX, "").replace(Regex("\\s+"), " ").trim()
            }

            val gustMatch = if (showWindGust) GUST_REGEX.find(bodyStr) else null
            val gustSpeed = gustMatch?.groupValues?.getOrNull(1)?.toIntOrNull()

            val meanHigh = meanSpeed >= windThreshold
            val gustHigh = showWindGust && gustSpeed != null && gustSpeed >= windThreshold

            val span = SpannableString(bodyStr)
            val arrowColor: Int

            when {
                meanHigh -> {
                    arrowColor = redColor
                    if (bodyStr.isNotEmpty()) {
                        span.setSpan(ForegroundColorSpan(redColor), 0, bodyStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                gustHigh -> {
                    arrowColor = greenColor
                    val gustStart = gustMatch.range.first
                    if (gustStart > 0) {
                        span.setSpan(ForegroundColorSpan(greenColor), 0, gustStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    span.setSpan(ForegroundColorSpan(redColor), gustStart, bodyStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> {
                    arrowColor = greenColor
                    if (bodyStr.isNotEmpty()) {
                        span.setSpan(ForegroundColorSpan(greenColor), 0, bodyStr.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }

            return StyledWindParts(arrow = arrow, arrowColor = arrowColor, body = span)
        }
    }
}
