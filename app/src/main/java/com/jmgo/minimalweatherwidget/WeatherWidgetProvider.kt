package com.jmgo.minimalweatherwidget

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.core.os.BundleCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

open class WeatherWidgetProvider : AppWidgetProvider() {

    data class KnownTown(val name: String, val code: String, val lat: Double, val lon: Double)
    data class LocationData(val lat: Double, val lon: Double, val cityName: String, val municipioCode: String)
    data class OpenMeteoResult(
        val currentTemp: String?,
        val days: List<DayForecast>,
        val currentUv: Int,
        val currentRain: String,
        val rawJson: String? = null
    )

    data class DayForecast(
        val dayName: String,
        val icon: String,
        val windText: String,
        val windSpeedVal: Int,
        val maxTemp: String,
        val minTemp: String,
        val rainStr: String,
        val hasGoodMoonPhoto: Boolean,
        val uvMax: Int = 0,
        val uvStart: String = "",
        val uvEnd: String = "",
        val outdoorBadge: String = "🏃🟢",
        val apparentMaxTemp: String = "",
        val apparentMinTemp: String = "",
        val rainProbMax: Int = -1
    )

    open val isHourly24hWidget: Boolean
        get() = false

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

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH -> {
                context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putLong("last_fetch_time", 0L)
                    .commit()

                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(ComponentName(context, this::class.java))
                onUpdate(context, manager, ids)
            }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                try {
                    WeatherWidgetWorker.schedulePeriodicWork(context)
                    LocationUpdateReceiver.syncLocationUpdates(context, forceReRegister = true)
                    WeatherNotificationHelper.updatePersistentCurrentNotification(context)
                } catch (_: Exception) {}
            }
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        try {
            WeatherWidgetWorker.schedulePeriodicWork(context)
            LocationUpdateReceiver.syncLocationUpdates(context)
        } catch (_: Exception) {}

        val pendingResult = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                performUpdateSync(context, appWidgetManager, null)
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
            applyToSingleProviderIds(
                appContext = context.applicationContext,
                appWidgetManager = appWidgetManager,
                ids = intArrayOf(appWidgetId),
                layoutRes = R.layout.widget_weather_light,
                currentTemp = "--",
                currentUv = 0,
                isHourly24h = isHourly24hWidget,
                overrideOptions = newOptions
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    companion object {
        // Fuerza una descarga nueva de datos (ignora la caché) y actualiza los widgets
        const val ACTION_REFRESH = "com.jmgo.minimalweatherwidget.ACTION_REFRESH"

        // Extra que se añade al abrir la app desde el widget
        const val EXTRA_REFRESH_FROM_WIDGET = "refresh_from_widget"
        // Índice del día (0..6) pulsado en el widget para hacer scroll directo en MainActivity
        const val EXTRA_TARGET_DAY_INDEX = "extra_target_day_index"

        private const val CACHE_VERSION = 28
        // 59 minutos para que el worker periódico de 60 minutos encuentre la caché caducada
        private const val CACHE_MILLIS = 59 * 60 * 1000L
        // Evita descargas concurrentes simultáneas de datos del widget
        private val updateLock = Any()

        fun getAemetApiKey(context: Context): String {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            return prefs.getString("user_aemet_api_key", "")?.trim() ?: ""
        }

        val DEFAULT_RECENT_TOWNS = listOf(
            KnownTown("Medina Sidonia", "11023", 36.4578, -5.9272),
            KnownTown("San Fernando", "11031", 36.4646, -6.1969),
            KnownTown("Cádiz", "11012", 36.5271, -6.2886),
            KnownTown("Chiclana de la Frontera", "11015", 36.4194, -6.1494),
            KnownTown("Puerto Real", "11027", 36.5282, -6.1901)
        )

        /**
         * Pide a los widgets que descarguen datos nuevos y se redibujen.
         * Se puede llamar desde la app (cambio de ubicación, al abrirla, etc.).
         */
        fun requestRefresh(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val lightIds = manager.getAppWidgetIds(ComponentName(appContext, LightWeatherWidgetProvider::class.java))
            val ids24h = manager.getAppWidgetIds(ComponentName(appContext, Weather4Days24hWidgetProvider::class.java))
            val targetClass = when {
                lightIds.isNotEmpty() -> LightWeatherWidgetProvider::class.java
                ids24h.isNotEmpty() -> Weather4Days24hWidgetProvider::class.java
                else -> WeatherInteractive4DaysWidgetProvider::class.java
            }
            val refreshIntent = Intent(appContext, targetClass).apply {
                action = ACTION_REFRESH
            }
            appContext.sendBroadcast(refreshIntent)
        }

        /**
         * Repinta al instante desde caché todos los widgets instalados (7 días y 4 días + 24h).
         */
        @JvmStatic
        fun updateAllWidgetsFromCache(context: Context) {
            try {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext)
                val lightIds = manager.getAppWidgetIds(
                    ComponentName(appContext, LightWeatherWidgetProvider::class.java)
                )
                applyToWidgets(appContext, manager, lightIds, "", "--", 0, "0%", emptyList())
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        private fun getHeaderCityV2(prefs: android.content.SharedPreferences): String {
            val v2City = prefs.getString("widget_header_city_v2", null)?.trim()
            if (!v2City.isNullOrEmpty()) return v2City
            return prefs.getString("city", "Medina Sidonia")?.trim()?.ifBlank { "Medina Sidonia" }
                ?: "Medina Sidonia"
        }

        private fun getHeaderTempV2(prefs: android.content.SharedPreferences, fallback: String): String {
            val v2Temp = prefs.getString("widget_header_temp_v2", null)?.replace("°", "")?.trim()
            if (!v2Temp.isNullOrEmpty()) return v2Temp
            return fallback.replace("°", "").trim().ifBlank { "--" }
        }

        private fun getHeaderUvV2(prefs: android.content.SharedPreferences, fallback: Int): Int {
            return if (prefs.contains("widget_header_uv_v2")) {
                prefs.getInt("widget_header_uv_v2", fallback)
            } else {
                fallback
            }
        }

        private fun getHeaderRainV2(prefs: android.content.SharedPreferences, fallback: String): String {
            val v2Rain = prefs.getString("widget_header_rain_v2", null)?.trim()
            if (!v2Rain.isNullOrEmpty()) return v2Rain
            return fallback.trim().ifBlank { "0%" }
        }

        /**
         * Sincroniza directamente la cabecera del widget (localidad, temperatura actual, UV actual y lluvia actual)
         * con los valores exactos que muestra MainActivity, usando claves exclusivas _v2.
         */
        @JvmStatic
        fun syncHeaderFromApp(
            context: Context,
            cityName: String,
            currentTemp: String,
            currentUv: Int,
            currentRain: String = "0%"
        ) {
            val cleanCity = cityName.trim().ifBlank { "Medina Sidonia" }
            val cleanTemp = currentTemp.replace("°", "").trim().ifBlank { "--" }
            val cleanRain = currentRain.trim().ifBlank { "0%" }

            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val editor = prefs.edit()
                .putString("widget_header_city_v2", cleanCity)
                .putString("widget_header_temp_v2", cleanTemp)
                .putInt("widget_header_uv_v2", currentUv)
                .putString("widget_header_rain_v2", cleanRain)
            if (cleanCity.isNotBlank()) {
                editor.putString("main_screen_location", cleanCity)
            }
            if (cleanTemp.isNotBlank() && cleanTemp != "--") {
                editor.putString("main_screen_temp", cleanTemp)
                editor.putInt("main_screen_uv", currentUv)
            }
            editor.commit()
            WeatherNotificationHelper.updatePersistentCurrentNotification(context)

            try {
                val appContext = context.applicationContext
                val manager = AppWidgetManager.getInstance(appContext)
                val lightIds = manager.getAppWidgetIds(
                    ComponentName(appContext, LightWeatherWidgetProvider::class.java)
                )
                applyToWidgets(appContext, manager, lightIds, cleanCity, cleanTemp, currentUv, cleanRain, emptyList())
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        /**
         * Guarda exactamente la ubicación, la hora de actualización, la temperatura actual y el UV actual
         * que muestra la pantalla principal (MainActivity) para que el widget únicamente los lea y muestre.
         */
        @JvmStatic
        fun syncMainScreenHeader(
            context: Context,
            locationText: String,
            updateTimeText: String,
            currentTemp: String = "",
            currentUv: Int = 0,
            updateWidgets: Boolean = true
        ) {
            val appContext = context.applicationContext
            val cleanTemp = currentTemp.replace("°", "").trim()
            val prefs = appContext.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putString("main_screen_location", locationText.trim())
                .putString("main_screen_update_time", updateTimeText.trim())
                .putString("main_screen_temp", cleanTemp)
                .putInt("main_screen_uv", currentUv)
                .commit()

            WeatherNotificationHelper.updatePersistentCurrentNotification(appContext)

            if (updateWidgets) {
                try {
                    val manager = AppWidgetManager.getInstance(appContext)
                    val lightIds = manager.getAppWidgetIds(
                        ComponentName(appContext, LightWeatherWidgetProvider::class.java)
                    )
                    applyToWidgets(appContext, manager, lightIds, "", "--", 0, "0%", emptyList())
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        @JvmStatic
        fun isWidgetCacheFreshFor(context: Context, cityName: String): Boolean {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val savedCity = prefs.getString("cached_widget_city", "") ?: ""
            val savedVersion = prefs.getInt("cache_version", 1)
            val savedDate = prefs.getString("cached_date", "")
            val currentDateStr = java.time.LocalDate.now().toString()
            val lastFetch = if (savedVersion < CACHE_VERSION) 0L else prefs.getLong("last_fetch_time", 0L)
            val now = System.currentTimeMillis()
            val hasRawHourlyJson = !prefs.getString("cached_open_meteo_raw_json", null).isNullOrBlank()
            return savedCity.equals(cityName, ignoreCase = true) &&
                savedDate == currentDateStr &&
                hasRawHourlyJson &&
                lastFetch > 0L &&
                (now - lastFetch) in 0L until CACHE_MILLIS
        }

        @JvmStatic
        fun saveWidgetDaysCache(
            context: Context,
            locInfo: LocationData,
            openMeteoData: OpenMeteoResult,
            currentTime: Long,
            updateTimeStr: String,
            invalidateHourlyOnMove: Boolean = false
        ): Boolean {
            val fetchedDays = openMeteoData.days
            if (fetchedDays.isEmpty()) return false

            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val savedCity = prefs.getString("cached_widget_city", "") ?: ""
            val isSameLocation = (savedCity == locInfo.cityName)
            val currentDateStr = java.time.LocalDate.now().toString()
            val currentTemp = openMeteoData.currentTemp ?: "--"
            val anyGoodMoonPhoto = fetchedDays.any { it.hasGoodMoonPhoto }

            val prevWidgetLat = safeGetDouble(prefs, "cached_widget_lat", locInfo.lat)
            val prevWidgetLon = safeGetDouble(prefs, "cached_widget_lon", locInfo.lon)
            val movedFar = prefs.contains("cached_widget_lat") &&
                distanceKm(prevWidgetLat, prevWidgetLon, locInfo.lat, locInfo.lon) >= 3.0

            val editor = prefs.edit()
            editor.putInt("cache_version", CACHE_VERSION)
            editor.putLong("last_fetch_time", currentTime)
            editor.putString("cached_date", currentDateStr)
            editor.putString("cached_widget_city", locInfo.cityName)
            editor.putFloat("cached_widget_lat", locInfo.lat.toFloat())
            editor.putFloat("cached_widget_lon", locInfo.lon.toFloat())
            editor.putString("cached_temp", currentTemp)
            editor.putInt("cached_current_uv", openMeteoData.currentUv)
            editor.putString("cached_widget_update_time", updateTimeStr)
            editor.putBoolean("cached_moon_photo", anyGoodMoonPhoto)
            editor.putBoolean("is_cache_fallback", false)
            if (!openMeteoData.rawJson.isNullOrBlank()) {
                editor.putString("cached_open_meteo_raw_json", openMeteoData.rawJson)
            }

            if (invalidateHourlyOnMove && (!isSameLocation || movedFar)) {
                editor.remove("cached_hourly_json")
                editor.remove("cached_hourly_date")
                editor.putLong("last_hourly_fetch_time", 0L)
            }

            for (i in 0 until minOf(7, fetchedDays.size)) {
                val d = fetchedDays[i]
                editor.putString("c_day_$i", d.dayName)
                editor.putString("c_icon_$i", d.icon)
                editor.putString("c_wind_$i", d.windText)
                editor.putInt("c_wind_speed_$i", d.windSpeedVal)
                editor.putString("c_temp_$i", "${d.maxTemp} / ${d.minTemp}")
                editor.putString("c_rain_$i", d.rainStr)
                editor.putInt("c_rain_prob_$i", d.rainProbMax)
                editor.putInt("c_uv_$i", d.uvMax)
                editor.putString("c_uv_start_$i", d.uvStart)
                editor.putString("c_uv_end_$i", d.uvEnd)
                editor.putString("c_outdoor_$i", d.outdoorBadge)
                editor.putString("c_app_max_$i", d.apparentMaxTemp)
                editor.putString("c_app_min_$i", d.apparentMinTemp)
                editor.putBoolean("c_moon_$i", d.hasGoodMoonPhoto)
            }
            return editor.commit()
        }

        @JvmStatic
        fun performUpdateSync(
            context: Context,
            appWidgetManager: AppWidgetManager? = null,
            appWidgetIds: IntArray? = null
        ) {
            synchronized(updateLock) {
                val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                val locInfo = resolveLocationAndMunicipio(context, forceFreshLocation = false)
                val savedCity = prefs.getString("cached_widget_city", "") ?: ""
                val isSameLocation = (savedCity == locInfo.cityName)

                val savedVersion = prefs.getInt("cache_version", 1)
                val savedDate = prefs.getString("cached_date", "")
                val currentDateStr = java.time.LocalDate.now().toString()
                val nowDate = java.time.LocalDate.now()
                val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")
                val todayExpectedDayName = diasSemana[nowDate.dayOfWeek.value % 7]
                val cachedDay0Name = prefs.getString("c_day_0", "") ?: ""

                val isSameDay = isSameLocation && (savedDate == currentDateStr) && (cachedDay0Name == todayExpectedDayName)
                val lastFetch = if (savedVersion < CACHE_VERSION) 0L else prefs.getLong("last_fetch_time", 0L)

                val currentTime = System.currentTimeMillis()
                val hasRawHourlyJson = !prefs.getString("cached_open_meteo_raw_json", null).isNullOrBlank()
                val isCacheValid = isSameDay && hasRawHourlyJson && (currentTime - lastFetch) in 0L until CACHE_MILLIS

                val daysData = mutableListOf<DayForecast>()
                var currentTemp = getHeaderTempV2(prefs, prefs.getString("cached_temp", "--") ?: "--")
                var currentUv = getHeaderUvV2(prefs, prefs.getInt("cached_current_uv", 0))
                var currentRain = getHeaderRainV2(prefs, "0%")
                var anyGoodMoonPhoto = false
                var didFreshFetch = false
                var effectiveUpdateTime = prefs.getString("cached_widget_update_time", "") ?: ""

                if (!isCacheValid) {
                    val updateTimeStr = java.time.LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))

                    val openMeteoData = fetchOpenMeteoDetailed(locInfo.lat, locInfo.lon, days = 7, context = context)
                    val fetchedDays = openMeteoData.days
                    val fetchedCurrentTemp = openMeteoData.currentTemp
                    currentUv = openMeteoData.currentUv
                    currentRain = openMeteoData.currentRain

                    if (fetchedDays.isNotEmpty()) {
                        // Evita sobrescribir datos si el usuario cambió a una ciudad manual durante la descarga
                        val latestIsManual = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }
                        val latestHeaderCity = getHeaderCityV2(prefs)
                        if (latestIsManual && latestHeaderCity.isNotBlank() && latestHeaderCity != locInfo.cityName) {
                            return
                        }

                        didFreshFetch = true
                        effectiveUpdateTime = updateTimeStr
                        daysData.addAll(fetchedDays)
                        currentTemp = fetchedCurrentTemp ?: "--"
                        anyGoodMoonPhoto = daysData.any { it.hasGoodMoonPhoto }

                        saveWidgetDaysCache(
                            context = context,
                            locInfo = locInfo,
                            openMeteoData = openMeteoData,
                            currentTime = currentTime,
                            updateTimeStr = updateTimeStr,
                            invalidateHourlyOnMove = true
                        )
                    }
                }

                if (daysData.isEmpty()) {
                    prefs.edit().putBoolean("is_cache_fallback", true).commit()
                    anyGoodMoonPhoto = prefs.getBoolean("cached_moon_photo", false)
                    if (isSameLocation) {
                        currentUv = getHeaderUvV2(prefs, prefs.getInt("cached_current_uv", 0))
                        currentRain = getHeaderRainV2(prefs, "0%")
                    } else {
                        // La ciudad cambió y la descarga falló: no mostrar datos de la ciudad anterior
                        currentTemp = "--"
                        currentUv = 0
                        currentRain = "--"
                    }

                    val cachedDateStr = prefs.getString("cached_date", null)
                    val baseDate = try {
                        if (!cachedDateStr.isNullOrEmpty()) java.time.LocalDate.parse(cachedDateStr) else nowDate
                    } catch (_: Exception) {
                        nowDate
                    }

                    for (i in 0 until 7) {
                        val targetDate = baseDate.plusDays(i.toLong())
                        val expectedDayName = diasSemana[targetDate.dayOfWeek.value % 7]
                        val savedTemp = prefs.getString("c_temp_$i", "") ?: ""
                        val parts = savedTemp.split("/")
                        val maxT = parts.getOrNull(0)?.trim() ?: ""
                        val minT = parts.getOrNull(1)?.trim() ?: ""
                        val rawWind = prefs.getString("c_wind_$i", "") ?: ""
                        val savedWindSpeed = prefs.getInt("c_wind_speed_$i", 0)
                        val savedMoonPhoto = prefs.getBoolean("c_moon_$i", false)
                        val savedRain = (prefs.getString("c_rain_$i", "") ?: "").replace("💧", "☂\uFE0E").replace("☂️", "☂\uFE0E")
                        val savedRainProb = prefs.getInt("c_rain_prob_$i", -1)
                        val savedUv = prefs.getInt("c_uv_$i", 0)
                        val savedOutdoor = prefs.getString("c_outdoor_$i", null)
                            ?: calculateDayOutdoorBadge(prefs, maxT, minT, savedWindSpeed, savedRain, savedUv)

                        daysData.add(
                            DayForecast(
                                dayName = expectedDayName,
                                icon = prefs.getString("c_icon_$i", "⛅") ?: "⛅",
                                windText = sanitizeWidgetWind(rawWind),
                                windSpeedVal = savedWindSpeed,
                                maxTemp = maxT,
                                minTemp = minT,
                                rainStr = savedRain,
                                hasGoodMoonPhoto = savedMoonPhoto,
                                uvMax = savedUv,
                                uvStart = prefs.getString("c_uv_start_$i", "") ?: "",
                                uvEnd = prefs.getString("c_uv_end_$i", "") ?: "",
                                outdoorBadge = savedOutdoor,
                                rainProbMax = savedRainProb
                            )
                        )
                    }
                }

                val appContext = context.applicationContext
                val manager = appWidgetManager ?: AppWidgetManager.getInstance(appContext)
                val lightIds = if (appWidgetIds != null && appWidgetIds.isNotEmpty()) {
                    appWidgetIds
                } else {
                    manager.getAppWidgetIds(ComponentName(appContext, LightWeatherWidgetProvider::class.java))
                }

                // Actualizar SIEMPRE las claves _v2 y las compartidas main_screen_* de la cabecera
                // para que los refrescos en segundo plano (cada 30 min) actualicen también la cabecera del widget
                val isManualFinal = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }
                val finalHeaderCity = if (isManualFinal) {
                    getHeaderCityV2(prefs)
                } else {
                    locInfo.cityName
                }
                val cleanCurrentTemp = currentTemp.replace("°", "").trim()
                val headerEditor = prefs.edit()
                    .putString("widget_header_city_v2", finalHeaderCity)
                    .putString("widget_header_temp_v2", cleanCurrentTemp)
                    .putInt("widget_header_uv_v2", currentUv)
                    .putString("widget_header_rain_v2", currentRain)

                val existingMainLoc = prefs.getString("main_screen_location", "")?.trim().orEmpty()
                if (didFreshFetch || existingMainLoc.isEmpty() || (!isManualFinal && existingMainLoc != finalHeaderCity)) {
                    headerEditor.putString("main_screen_location", finalHeaderCity)
                    if (effectiveUpdateTime.isNotBlank()) {
                        headerEditor.putString("main_screen_update_time", effectiveUpdateTime)
                    }
                    if (cleanCurrentTemp.isNotBlank() && cleanCurrentTemp != "--") {
                        headerEditor.putString("main_screen_temp", cleanCurrentTemp)
                    }
                    headerEditor.putInt("main_screen_uv", currentUv)
                }
                headerEditor.commit()
                WeatherNotificationHelper.updatePersistentCurrentNotification(appContext)

                val headerCity = getHeaderCityV2(prefs)
                val headerTemp = getHeaderTempV2(prefs, currentTemp)
                val headerUv = getHeaderUvV2(prefs, currentUv)
                val headerRain = getHeaderRainV2(prefs, currentRain)

                // Pintar la cabecera ya, sin esperar a los avisos de AEMET
                applyToWidgets(
                    appContext, manager, lightIds, R.layout.widget_weather_light,
                    headerCity, headerTemp, headerUv, headerRain, anyGoodMoonPhoto, daysData, emptyList()
                )

                var multiDayWarnings: List<WeatherNotificationHelper.AemetDayWarning> = emptyList()
                try {
                    val widgetDailySummaries = daysData.mapIndexed { index, d ->
                        val date = java.time.LocalDate.now().plusDays(index.toLong())
                        val fullLabel = when (index) {
                            0 -> "Hoy"
                            1 -> "Mañana"
                            else -> "${d.dayName} (${date.dayOfMonth}/${date.monthValue})"
                        }
                        MainActivity.DailySummary(
                            date = date,
                            dayName = d.dayName,
                            fullDayLabel = fullLabel,
                            icon = d.icon,
                            windText = d.windText,
                            windSpeedVal = d.windSpeedVal,
                            maxTemp = d.maxTemp,
                            minTemp = d.minTemp,
                            rainStr = d.rainStr,
                            uvStart = d.uvStart,
                            uvEnd = d.uvEnd
                        )
                    }

                    multiDayWarnings = WeatherNotificationHelper.fetchAemetMultiDayWarnings(
                        appContext, locInfo.municipioCode, locInfo.lat, locInfo.lon, widgetDailySummaries,
                        forceRefresh = didFreshFetch
                    )
                } catch (_: Exception) {
                }

                // Repintar solo si AEMET aportó avisos nuevos
                if (multiDayWarnings.isNotEmpty()) {
                    val latestHeaderCity = getHeaderCityV2(prefs)
                    val latestHeaderTemp = getHeaderTempV2(prefs, headerTemp)
                    val latestHeaderUv = getHeaderUvV2(prefs, headerUv)
                    val latestHeaderRain = getHeaderRainV2(prefs, headerRain)
                    applyToWidgets(
                        appContext, manager, lightIds, R.layout.widget_weather_light,
                        latestHeaderCity, latestHeaderTemp, latestHeaderUv, latestHeaderRain, anyGoodMoonPhoto, daysData, multiDayWarnings
                    )
                }
            }
        }

        @JvmStatic
        fun fixLongitudeSignIfNeeded(cityName: String, lat: Double, lon: Double): Double {
            return lon
        }

        fun getRecentTowns(context: Context): MutableList<KnownTown> {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val jsonStr = prefs.getString("recent_towns_json", null)
            if (jsonStr.isNullOrEmpty()) {
                return DEFAULT_RECENT_TOWNS.toMutableList()
            }
            return try {
                val arr = JSONArray(jsonStr)
                val list = mutableListOf<KnownTown>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val tName = o.getString("name")
                    val tLat = o.getDouble("lat")
                    val rawLon = o.getDouble("lon")
                    val fixedLon = fixLongitudeSignIfNeeded(tName, tLat, rawLon)
                    list.add(
                        KnownTown(
                            name = tName,
                            code = o.optString("code", ""),
                            lat = tLat,
                            lon = fixedLon
                        )
                    )
                }
                if (list.isEmpty()) DEFAULT_RECENT_TOWNS.toMutableList() else list
            } catch (e: Exception) {
                DEFAULT_RECENT_TOWNS.toMutableList()
            }
        }

        fun saveRecentTown(context: Context, town: KnownTown) {
            val list = getRecentTowns(context)
            list.removeAll { it.name.equals(town.name, ignoreCase = true) }
            list.add(0, town)
            val trimmed = list.take(10)
            val arr = JSONArray()
            for (t in trimmed) {
                val o = JSONObject().apply {
                    put("name", t.name)
                    put("code", t.code)
                    put("lat", t.lat)
                    put("lon", t.lon)
                }
                arr.put(o)
            }
            context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("recent_towns_json", arr.toString())
                .apply()
        }

        fun findAemetMunicipioCode(context: Context, townName: String): String {
            val cleanTarget = normalizeText(townName)
            for (t in DEFAULT_RECENT_TOWNS) {
                if (normalizeText(t.name) == cleanTarget) return t.code
            }

            val prefs = context.getSharedPreferences("minimal_master_cache", Context.MODE_PRIVATE)
            var masterJsonStr = prefs.getString("municipios_json", null)
            val apiKey = getAemetApiKey(context)

            if (masterJsonStr == null && apiKey.isNotBlank()) {
                try {
                    val url = "https://opendata.aemet.es/opendata/api/maestro/municipios/?api_key=${apiKey.trim()}"
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 8000
                        readTimeout = 8000
                    }
                    if (conn.responseCode == 200) {
                        val resp = conn.inputStream.bufferedReader(Charset.forName("ISO-8859-15")).use { it.readText() }
                        val trimmedResp = resp.trim()
                        if (trimmedResp.startsWith("[")) {
                            val fullArr = JSONArray(trimmedResp)
                            val compactArr = JSONArray()
                            for (i in 0 until fullArr.length()) {
                                val item = fullArr.getJSONObject(i)
                                val id = item.optString("id", "").replace("id", "")
                                val nombre = item.optString("nombre", "")
                                if (id.length == 5 && nombre.isNotEmpty()) {
                                    compactArr.put(JSONObject().apply {
                                        put("id", id)
                                        put("n", nombre)
                                    })
                                }
                            }
                            masterJsonStr = compactArr.toString()
                            prefs.edit().putString("municipios_json", masterJsonStr).apply()
                        } else if (trimmedResp.startsWith("{")) {
                            val step1 = JSONObject(trimmedResp)
                            val datosUrl = step1.optString("datos", "")
                            if (datosUrl.isNotEmpty()) {
                                val conn2 = (URL(datosUrl).openConnection() as HttpURLConnection).apply {
                                    requestMethod = "GET"
                                    connectTimeout = 8000
                                    readTimeout = 8000
                                }
                                if (conn2.responseCode == 200) {
                                    val resp2 = conn2.inputStream.bufferedReader(Charset.forName("ISO-8859-15")).use { it.readText() }
                                    val fullArr = JSONArray(resp2)
                                    val compactArr = JSONArray()
                                    for (i in 0 until fullArr.length()) {
                                        val item = fullArr.getJSONObject(i)
                                        val id = item.optString("id", "").replace("id", "")
                                        val nombre = item.optString("nombre", "")
                                        if (id.length == 5 && nombre.isNotEmpty()) {
                                            compactArr.put(JSONObject().apply {
                                                put("id", id)
                                                put("n", nombre)
                                            })
                                        }
                                    }
                                    masterJsonStr = compactArr.toString()
                                    prefs.edit().putString("municipios_json", masterJsonStr).apply()
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
            }

            if (!masterJsonStr.isNullOrEmpty()) {
                try {
                    val arr = JSONArray(masterJsonStr)
                    var partialMatch = ""
                    for (i in 0 until arr.length()) {
                        val item = arr.getJSONObject(i)
                        val n = normalizeText(item.getString("n"))
                        val id = item.getString("id")
                        if (n == cleanTarget) return id
                        if (partialMatch.isEmpty() && (n.contains(cleanTarget) || cleanTarget.contains(n))) {
                            partialMatch = id
                        }
                    }
                    if (partialMatch.isNotEmpty()) return partialMatch
                } catch (_: Exception) {}
            }
            return ""
        }

        private fun normalizeText(input: String): String {
            return java.text.Normalizer.normalize(input.lowercase(Locale("es", "ES")).trim(), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        }

        @JvmStatic
        fun calculateDayOutdoorBadge(prefs: android.content.SharedPreferences?, maxTempStr: String, minTempStr: String, windSpeed: Int, rainStr: String, uvMax: Int): String {
            val optMinT = prefs?.getInt("outdoor_temp_opt_min", 10) ?: 10
            val optMaxT = prefs?.getInt("outdoor_temp_opt_max", 24) ?: 24
            val redMinT = prefs?.getInt("outdoor_temp_red_min", 4) ?: 4
            val redMaxT = prefs?.getInt("outdoor_temp_red_max", 31) ?: 31

            val rainOptMax = (prefs?.getFloat("outdoor_rain_opt_max", 0.0f) ?: 0.0f).toDouble()
            val rainRedMax = (prefs?.getFloat("outdoor_rain_red_max", 1.5f) ?: 1.5f).toDouble()

            val windOptMax = prefs?.getInt("outdoor_wind_opt_max", 25) ?: 25
            val windRedMax = prefs?.getInt("outdoor_wind_red_max", 40) ?: 40

            val uvOptMax = prefs?.getInt("outdoor_uv_opt_max", 5) ?: 5
            val uvRedMax = prefs?.getInt("outdoor_uv_red_max", 8) ?: 8

            val maxT = maxTempStr.toIntOrNull() ?: 20
            val minT = minTempStr.toIntOrNull() ?: 15
            val avgT = (maxT + minT) / 2

            val cleanRain = stripRainIcon(rainStr).replace("mm", "").replace("l/m²", "").trim()
            val r = cleanRain.toDoubleOrNull() ?: 0.0

            val tempLevel = when {
                avgT in optMinT..optMaxT -> 2
                avgT in redMinT..<optMinT || avgT in (optMaxT + 1)..redMaxT -> 1
                else -> 0
            }

            val rainLevel = when {
                r <= rainOptMax -> 2
                r <= rainRedMax -> 1
                else -> 0
            }

            val windLevel = when {
                windSpeed <= windOptMax -> 2
                windSpeed <= windRedMax -> 1
                else -> 0
            }

            val uvLevel = when {
                uvMax <= uvOptMax -> 2
                uvMax < uvRedMax -> 1
                else -> 0
            }

            val levels = listOf(tempLevel, rainLevel, windLevel, uvLevel)
            return when {
                levels.contains(0) -> "🏃🔴"
                levels.contains(1) -> "🏃🟡"
                else -> "🏃🟢 8h"
            }
        }

    private fun getWarningLevelForDay(
        dayIndex: Int,
        dayForecast: DayForecast,
        multiDayWarnings: List<WeatherNotificationHelper.AemetDayWarning>
    ): String? {
        var highestLevel: String? = null

        fun updateIfHigher(level: String) {
            fun levelScore(l: String) = when (l.uppercase()) {
                "ROJO" -> 3
                "NARANJA" -> 2
                "AMARILLO" -> 1
                else -> 0
            }
            if (levelScore(level) > levelScore(highestLevel ?: "")) {
                highestLevel = level.uppercase()
            }
        }

        val targetDate = java.time.LocalDate.now().plusDays(dayIndex.toLong())

        for (w in multiDayWarnings) {
            if (w.levelColor == "VERDE") continue

            val matchesDay = if (w.date != null) {
                w.date == targetDate
            } else {
                when (dayIndex) {
                    0 -> w.dayLabel.startsWith("Hoy", ignoreCase = true)
                    1 -> w.dayLabel.startsWith("Mañana", ignoreCase = true)
                    else -> w.dayLabel.contains("(${targetDate.dayOfMonth}/${targetDate.monthValue})")
                }
            }

            if (matchesDay) {
                updateIfHigher(w.levelColor)
            }
        }

        return highestLevel
    }

    fun formatUvRangeForWidget(startRaw: String, endRaw: String): String {
        if (startRaw.isBlank()) return ""
        if (startRaw.contains("-")) return startRaw

        if (endRaw.isBlank()) {
            return startRaw
        }

        val startInt = startRaw.toIntOrNull() ?: return startRaw
        val endInt = endRaw.toIntOrNull() ?: return startRaw

        if (startInt == endInt) return "$startInt"

        val sDisplay = if (startInt > 12) startInt - 12 else if (startInt == 0) 12 else startInt
        val eDisplay = if (endInt > 12) endInt - 12 else if (endInt == 0) 12 else endInt
        return "$sDisplay-$eDisplay"
    }

    private fun applyToWidgets(
        context: Context,
        appWidgetManager: AppWidgetManager,
        ids: IntArray,
        cityName: String,
        currentTemp: String,
        currentUv: Int,
        currentRain: String = "0%",
        multiDayWarnings: List<WeatherNotificationHelper.AemetDayWarning> = emptyList()
    ) {
        applyToWidgets(
            context,
            appWidgetManager,
            ids,
            R.layout.widget_weather_light,
            cityName,
            currentTemp,
            currentUv,
            currentRain,
            false,
            emptyList(),
            multiDayWarnings
        )
    }

    private fun buildWidgetRemoteViewsForSize(
        appContext: Context,
        layoutRes: Int,
        currentTemp: String,
        currentUv: Int,
        widgetWidthDp: Float,
        widgetHeightDp: Float,
        isHourly24h: Boolean = false
    ): RemoteViews {
        val views = RemoteViews(appContext.packageName, layoutRes)
        val palette = WidgetStyleHelper.getPalette(appContext)
        val bgAlpha = WidgetStyleHelper.getBackgroundAlphaInt(appContext)

        views.setImageViewResource(R.id.widgetBgImage, palette.widgetBgRes)
        views.setInt(R.id.widgetBgImage, "setImageAlpha", bgAlpha)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val collectionItems = if (isHourly24h) {
                Weather4Days24hWidgetService.buildRemoteCollectionItems(
                    appContext,
                    widgetWidthDp,
                    widgetHeightDp
                )
            } else {
                Weather7DaysWidgetService.buildRemoteCollectionItems(
                    appContext,
                    widgetWidthDp,
                    widgetHeightDp
                )
            }
            views.setRemoteAdapter(R.id.lvWidgetDays, collectionItems)
        } else {
            val serviceClass = if (isHourly24h) {
                Weather4Days24hWidgetService::class.java
            } else {
                Weather7DaysWidgetService::class.java
            }
            val serviceIntent = Intent(appContext, serviceClass).apply {
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.lvWidgetDays, serviceIntent)
        }

        val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            appContext, 0, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Template para el ListView: tocar cualquier parte del widget abre la app arriba del todo
        val dayTemplateIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val dayTemplateFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val dayTemplatePendingIntent = PendingIntent.getActivity(
            appContext, if (isHourly24h) 102 else 101, dayTemplateIntent, dayTemplateFlags
        )
        views.setPendingIntentTemplate(R.id.lvWidgetDays, dayTemplatePendingIntent)
        views.setOnClickPendingIntent(R.id.widgetRoot, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.llWidgetHeader, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.llWidgetHeaderLeft, openAppPendingIntent)
        views.setOnClickPendingIntent(R.id.tvWidgetHeaderTime, openAppPendingIntent)
        views.setEmptyView(R.id.lvWidgetDays, R.id.empty_view)
        views.setOnClickPendingIntent(R.id.empty_view, openAppPendingIntent)

        // Leer únicamente los datos guardados por la pantalla principal
        val prefs = appContext.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val mainLocation = prefs.getString("main_screen_location", "")?.trim().orEmpty()
        val mainUpdateTime = prefs.getString("main_screen_update_time", "")?.trim().orEmpty()
        val mainTemp = prefs.getString("main_screen_temp", null)
            ?.replace("°", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: getHeaderTempV2(prefs, currentTemp)
        val mainUv = if (prefs.contains("main_screen_uv")) {
            prefs.getInt("main_screen_uv", 0)
        } else {
            getHeaderUvV2(prefs, currentUv)
        }

        val cleanUpdateTime = mainUpdateTime
            .replace("Act.:", "", ignoreCase = true)
            .replace("Act:", "", ignoreCase = true)
            .trim()

        views.setTextViewText(R.id.tvWidgetHeaderLocation, mainLocation)
        views.setTextColor(R.id.tvWidgetHeaderLocation, palette.headerCity)
        views.setTextColor(R.id.tvWidgetHeaderTime, palette.headerTime)
        views.setTextColor(R.id.empty_view, palette.muted)

        if (cleanUpdateTime.isNotEmpty()) {
            views.setViewVisibility(R.id.tvWidgetHeaderTime, View.VISIBLE)
            views.setTextViewText(R.id.tvWidgetHeaderTime, cleanUpdateTime)
        } else {
            views.setViewVisibility(R.id.tvWidgetHeaderTime, View.GONE)
        }

        // Temperatura actual: rojo >= 30, azul <= 10, verde entre 10 y 30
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

        // UV actual: solo mostrar en rojo si es 3 o superior
        if (mainUv >= 3) {
            views.setViewVisibility(R.id.tvWidgetHeaderUv, View.VISIBLE)
            views.setTextViewText(R.id.tvWidgetHeaderUv, "UV $mainUv")
            views.setTextColor(R.id.tvWidgetHeaderUv, palette.red)
        } else {
            views.setViewVisibility(R.id.tvWidgetHeaderUv, View.GONE)
        }

        // Indicador discreto de terremoto cercano (< 24 h): oculto si no hay actividad destacable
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

        return views
    }

    private fun applyToSingleProviderIds(
        appContext: Context,
        appWidgetManager: AppWidgetManager,
        ids: IntArray,
        layoutRes: Int,
        currentTemp: String,
        currentUv: Int,
        isHourly24h: Boolean,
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
                        buildWidgetRemoteViewsForSize(
                            appContext = appContext,
                            layoutRes = layoutRes,
                            currentTemp = currentTemp,
                            currentUv = currentUv,
                            widgetWidthDp = size.width,
                            widgetHeightDp = size.height,
                            isHourly24h = isHourly24h
                        )
                    }
                    appWidgetManager.updateAppWidget(appWidgetId, RemoteViews(viewMapping))
                } else {
                    val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0).toFloat()
                    val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0).toFloat()
                    val widthDp = if (minWidth > 0f) minWidth else 340f
                    val heightDp = if (maxHeight > 0f) maxHeight else 146f
                    val views = buildWidgetRemoteViewsForSize(
                        appContext = appContext,
                        layoutRes = layoutRes,
                        currentTemp = currentTemp,
                        currentUv = currentUv,
                        widgetWidthDp = widthDp,
                        widgetHeightDp = heightDp,
                        isHourly24h = isHourly24h
                    )
                    appWidgetManager.updateAppWidget(appWidgetId, views)
                }
            } else {
                val views = buildWidgetRemoteViewsForSize(
                    appContext = appContext,
                    layoutRes = layoutRes,
                    currentTemp = currentTemp,
                    currentUv = currentUv,
                    widgetWidthDp = 0f,
                    widgetHeightDp = 0f,
                    isHourly24h = isHourly24h
                )
                appWidgetManager.updateAppWidget(appWidgetId, views)
                @Suppress("DEPRECATION")
                appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.lvWidgetDays)
            }
        }
    }

    private fun applyToWidgets(
        context: Context,
        appWidgetManager: AppWidgetManager,
        ids: IntArray,
        layoutRes: Int,
        cityName: String,
        currentTemp: String,
        currentUv: Int,
        currentRain: String = "0%",
        anyGoodMoonPhoto: Boolean,
        daysData: List<DayForecast>,
        multiDayWarnings: List<WeatherNotificationHelper.AemetDayWarning> = emptyList(),
        overrideOptions: Bundle? = null
    ) {
        val appContext = context.applicationContext
        // 1. Widget original de 7 días (4 días + 3 días)
        applyToSingleProviderIds(
            appContext = appContext,
            appWidgetManager = appWidgetManager,
            ids = ids,
            layoutRes = layoutRes,
            currentTemp = currentTemp,
            currentUv = currentUv,
            isHourly24h = false,
            overrideOptions = overrideOptions
        )
        // 2. Segundo widget (4 primeros días idénticos + 24h por columnas al deslizar)
        val ids24h = appWidgetManager.getAppWidgetIds(
            ComponentName(appContext, Weather4Days24hWidgetProvider::class.java)
        )
        applyToSingleProviderIds(
            appContext = appContext,
            appWidgetManager = appWidgetManager,
            ids = ids24h,
            layoutRes = layoutRes,
            currentTemp = currentTemp,
            currentUv = currentUv,
            isHourly24h = true,
            overrideOptions = null
        )
        // 3. Tercer widget (4 días interactivo: al pulsar un día muestra su previsión por horas)
        WeatherInteractive4DaysWidgetProvider.updateAllFromCache(
            context = appContext,
            currentTemp = currentTemp,
            currentUv = currentUv
        )
    }



    @JvmStatic
    fun sanitizeWidgetWind(raw: String): String {
        return raw.replace("\n", " ")
            .replace("km/h", "", ignoreCase = true)
            .replace("|", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun safeGetDouble(prefs: android.content.SharedPreferences, key: String, defaultVal: Double): Double {
        return try {
            prefs.getFloat(key, defaultVal.toFloat()).toDouble()
        } catch (_: Exception) {
            try {
                prefs.getString(key, null)?.toDoubleOrNull() ?: defaultVal
            } catch (_: Exception) {
                defaultVal
            }
        }
    }

    @JvmStatic
    @JvmOverloads
    @SuppressLint("MissingPermission")
    fun resolveLocationAndMunicipio(context: Context, forceFreshLocation: Boolean = false): LocationData {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val isManual = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }
        val savedCode = try { prefs.getString("code", "11023") ?: "11023" } catch (_: Exception) { "11023" }
        val savedCity = try {
            if (isManual) {
                getHeaderCityV2(prefs)
            } else {
                prefs.getString("city", null)?.takeIf { it.isNotBlank() }
                    ?: prefs.getString("widget_header_city_v2", null)?.takeIf { it.isNotBlank() }
                    ?: "Medina Sidonia"
            }
        } catch (_: Exception) { "Medina Sidonia" }
        val hasSavedCoords = prefs.contains("lat") && prefs.contains("lon")
        val savedLat = safeGetDouble(prefs, "lat", 36.4578)
        var savedLon = safeGetDouble(prefs, "lon", -5.9272)
        savedLon = fixLongitudeSignIfNeeded(savedCity, savedLat, savedLon)

        // Si la ubicación es manual, nunca usar GPS ni sobrescribir city: devolver siempre el city guardado por MainActivity
        if (isManual) {
            return LocationData(savedLat, savedLon, savedCity, savedCode)
        }

        val hasPerm = try {
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }

        if (!hasPerm) return LocationData(savedLat, savedLon, savedCity, savedCode)

        val now = System.currentTimeMillis()
        var bestLoc: Location? = null

        // 0. Si LocationUpdateReceiver acaba de recibir coordenadas frescas (< 5 min), reutilizarlas directamente
        val bgFreshTime = prefs.getLong("bg_fresh_time", 0L)
        if (bgFreshTime > 0L && (now - bgFreshTime) in 0L..(5L * 60L * 1000L) &&
            prefs.contains("bg_fresh_lat") && prefs.contains("bg_fresh_lon")
        ) {
            val freshLat = safeGetDouble(prefs, "bg_fresh_lat", savedLat)
            val freshLon = safeGetDouble(prefs, "bg_fresh_lon", savedLon)
            bestLoc = Location("fused_bg").apply {
                latitude = freshLat
                longitude = freshLon
                time = bgFreshTime
            }
            prefs.edit()
                .remove("bg_fresh_time")
                .remove("bg_fresh_lat")
                .remove("bg_fresh_lon")
                .apply()
        }

        // 1. Si no se fuerza lectura activa, probar primero lastLocation (sin despertar radio/GPS)
        if (bestLoc == null && !forceFreshLocation) {
            try {
                val fusedClient = LocationServices.getFusedLocationProviderClient(context)
                val lastLoc = Tasks.await(fusedClient.lastLocation, 2, TimeUnit.SECONDS)
                if (lastLoc != null && (now - lastLoc.time) in 0L..(30L * 60L * 1000L)) {
                    bestLoc = lastLoc
                }
            } catch (_: Exception) {
            }
        }

        // 2. Solo si se fuerza o lastLocation no existe / es antigua (> 30 min), pedir ubicación activa
        if (bestLoc == null) {
            try {
                val fusedClient = LocationServices.getFusedLocationProviderClient(context)
                val cts = CancellationTokenSource()
                val task = fusedClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                val loc = Tasks.await(task, 10, TimeUnit.SECONDS)
                if (loc != null) {
                    bestLoc = loc
                } else {
                    val lastLocTask = fusedClient.lastLocation
                    bestLoc = Tasks.await(lastLocTask, 3, TimeUnit.SECONDS)
                }
            } catch (_: Exception) {
                // Si el sistema restringe el GPS en segundo plano, no bloquear la descarga meteorológica.
            }
        }

        // 3. Fallback a LocationManager si FusedLocationProviderClient no devolvió nada
        if (bestLoc == null) {
            try {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                if (lm != null) {
                    for (provider in lm.getProviders(true)) {
                        val l = try { lm.getLastKnownLocation(provider) } catch (_: Exception) { null } ?: continue
                        if (bestLoc == null || l.time > bestLoc.time) {
                            bestLoc = l
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        // 4. Si sigue sin haber ubicación fresca, usar las últimas coordenadas guardadas sin bloquear
        if (bestLoc == null) {
            return LocationData(savedLat, savedLon, savedCity, savedCode)
        }

        val lat = bestLoc.latitude
        val lon = bestLoc.longitude

        // Si el desplazamiento es pequeño (< 1.5 km) y ya tenemos ciudad guardada, evitar geocodificación inversa
        val distFromSaved = if (hasSavedCoords) distanceKm(savedLat, savedLon, lat, lon) else Double.MAX_VALUE
        if (!forceFreshLocation && hasSavedCoords && savedCity.isNotBlank() && distFromSaved < 1.5) {
            return LocationData(savedLat, savedLon, savedCity, savedCode)
        }

        val detectedCity = getCityFromGps(context, lat, lon) ?: savedCity
        val resolvedCode = if (!AemetWarningsHelper.isLocationInSpain(lat, lon)) {
            ""
        } else if (detectedCity.equals(savedCity, ignoreCase = true) && savedCode.isNotBlank()) {
            savedCode
        } else {
            findAemetMunicipioCode(context, detectedCity)
        }

        // Re-verificar antes de escribir por si MainActivity activó ubicación manual durante la lectura de GPS
        val isManualNow = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }
        if (isManualNow) {
            val latestCode = try { prefs.getString("code", savedCode) ?: savedCode } catch (_: Exception) { savedCode }
            val latestCity = try {
                getHeaderCityV2(prefs)
            } catch (_: Exception) { savedCity }
            val latestLat = safeGetDouble(prefs, "lat", savedLat)
            val latestLon = fixLongitudeSignIfNeeded(latestCity, latestLat, safeGetDouble(prefs, "lon", savedLon))
            return LocationData(latestLat, latestLon, latestCity, latestCode)
        }

        prefs.edit()
            .putString("city", detectedCity)
            .putString("code", resolvedCode)
            .putFloat("lat", lat.toFloat())
            .putFloat("lon", lon.toFloat())
            .commit()

        return LocationData(lat, lon, detectedCity, resolvedCode)
    }

    @JvmStatic
    fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }

    @Suppress("DEPRECATION")
    private fun getCityFromGps(context: Context, lat: Double, lon: Double): String? {
        // 1. Android Geocoder principal
        try {
            val geocoder = Geocoder(context, Locale("es", "ES"))
            val addr = geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
            val name = addr?.locality ?: addr?.subLocality ?: addr?.subAdminArea
            if (!name.isNullOrBlank()) return name.trim()
        } catch (_: Exception) {}

        // 2. Respaldo fiable con BigDataCloud (geocodificación inversa en español sin API key)
        try {
            val url = "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=$lat&longitude=$lon&localityLanguage=es"
            val resp = httpGet(url, Charset.forName("UTF-8"))
            if (resp != null) {
                val json = JSONObject(resp)
                val name = json.optString("locality", "").ifBlank {
                    json.optString("city", "").ifBlank {
                        json.optString("principalSubdivision", "")
                    }
                }
                if (name.isNotBlank()) return name.trim()
            }
        } catch (_: Exception) {}

        return null
    }

    @JvmStatic
    fun fetchOpenMeteoFallbackAndCurrent(lat: Double, lon: Double, days: Int = 7, context: Context? = null): Triple<String?, List<DayForecast>, Int> {
        val detailed = fetchOpenMeteoDetailed(lat, lon, days, context)
        return Triple(detailed.currentTemp, detailed.days, detailed.currentUv)
    }

    @JvmStatic
    fun fetchOpenMeteoDetailed(lat: Double, lon: Double, days: Int = 7, context: Context? = null): OpenMeteoResult {
        val prefs = context?.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return try {
            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,uv_index,precipitation&daily=weather_code,temperature_2m_max,temperature_2m_min,apparent_temperature_max,apparent_temperature_min,precipitation_sum,precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,sunrise,sunset,uv_index_max&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability,weather_code,wind_speed_10m,wind_gusts_10m,wind_direction_10m,uv_index,relative_humidity_2m,dew_point_2m,cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high,surface_pressure&timezone=auto&forecast_days=%d",
                lat, lon, days + 2
            )
            val resp = httpGet(url, Charset.forName("UTF-8")) ?: return OpenMeteoResult(null, emptyList(), 0, "0%")
            val json = JSONObject(resp)

            val currentObj = json.optJSONObject("current")
            val currentTemp = currentObj?.optDouble("temperature_2m")?.roundToInt()?.toString()
            val currentUvRaw = currentObj?.optDouble("uv_index", -1.0) ?: -1.0
            var currentUv = if (currentUvRaw >= 0.0 && !currentUvRaw.isNaN()) currentUvRaw.roundToInt() else -1
            val currentPrecipMm = currentObj?.optDouble("precipitation", 0.0)?.let { if (it.isNaN()) 0.0 else it } ?: 0.0

            val daily = json.optJSONObject("daily") ?: return OpenMeteoResult(currentTemp, emptyList(), maxOf(0, currentUv), "0%")
            val times = daily.getJSONArray("time")
            val codes = daily.getJSONArray("weather_code")
            val maxs = daily.getJSONArray("temperature_2m_max")
            val mins = daily.getJSONArray("temperature_2m_min")
            val rains = daily.getJSONArray("precipitation_sum")
            val dailyRainProbs = daily.optJSONArray("precipitation_probability_max")
            val windSpeeds = daily.getJSONArray("wind_speed_10m_max")
            val windGusts = daily.optJSONArray("wind_gusts_10m_max")
            val windDirs = daily.getJSONArray("wind_direction_10m_dominant")
            val sunsets = daily.optJSONArray("sunset")
            val uvs = daily.optJSONArray("uv_index_max")

            val omByDate = mutableMapOf<LocalDate, Int>()
            for (k in 0 until times.length()) {
                val fechaStr = times.getString(k).substring(0, 10)
                try {
                    val d = LocalDate.parse(fechaStr, DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                    omByDate[d] = k
                } catch (_: Exception) {}
            }

            val hourlyObj = json.optJSONObject("hourly")
            val hourlyTime = hourlyObj?.optJSONArray("time")
            val hourlyUv = hourlyObj?.optJSONArray("uv_index")
            val hourlyRainProb = hourlyObj?.optJSONArray("precipitation_probability")

            val nowIso = LocalDate.now().toString() + String.format(Locale.US, "T%02d:00", java.time.LocalTime.now().hour)
            var currentRainProb = -1
            if (hourlyTime != null) {
                for (k in 0 until hourlyTime.length()) {
                    if (hourlyTime.optString(k, "").startsWith(nowIso)) {
                        if (currentUv < 0 && hourlyUv != null && k < hourlyUv.length()) {
                            val uvV = hourlyUv.optDouble(k, 0.0)
                            currentUv = if (uvV.isNaN()) 0 else uvV.roundToInt()
                        }
                        if (hourlyRainProb != null && k < hourlyRainProb.length()) {
                            val probV = hourlyRainProb.optDouble(k, -1.0)
                            if (probV >= 0.0 && !probV.isNaN()) {
                                currentRainProb = probV.roundToInt()
                            }
                        }
                        break
                    }
                }
            }
            if (currentUv < 0) currentUv = 0

            val currentRain = when {
                currentRainProb >= 0 -> "${currentRainProb}%"
                currentPrecipMm <= 0.0 -> "0mm"
                currentPrecipMm < 1.0 -> String.format(Locale.US, "%.1fmm", currentPrecipMm)
                else -> "${currentPrecipMm.roundToInt()}mm"
            }

            val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")
            val list = mutableListOf<DayForecast>()
            val nowDate = LocalDate.now()

            val nowHour = java.time.LocalTime.now().hour

            for (idx in 0 until days) {
                val targetDate = nowDate.plusDays(idx.toLong())
                val i = omByDate[targetDate] ?: continue
                val fechaStr = targetDate.toString()
                val dayName = diasSemana[targetDate.dayOfWeek.value % 7]

                val moonData = MainActivityHelper.calculateAccurateMoonData(targetDate, lat, lon)
                var icon = wmoCodeToEmoji(codes.optInt(i, 0))
                var maxT = maxs.optDouble(i, 0.0).roundToInt().toString()
                var minT = mins.optDouble(i, 0.0).roundToInt().toString()

                var rainMm = rains.optDouble(i, 0.0)
                val dailyProbRaw = dailyRainProbs?.optDouble(i, -1.0) ?: -1.0
                var rainProbMax = if (dailyProbRaw >= 0.0 && !dailyProbRaw.isNaN()) dailyProbRaw.roundToInt() else -1
                var wSpeed = windSpeeds.optDouble(i, 0.0).roundToInt()
                var wGust = if (windGusts != null && !windGusts.optDouble(i, 0.0).isNaN()) windGusts.optDouble(i, 0.0).roundToInt() else wSpeed
                val wDeg = windDirs.optInt(i, 0)
                var uvMax = if (uvs != null && !uvs.optDouble(i, 0.0).isNaN()) uvs.optDouble(i, 0.0).roundToInt() else 0

                // Para Hoy (idx == 0): calcular la previsión solo para lo que queda de día (desde la hora actual)
                if (idx == 0 && hourlyObj != null) {
                    val hourlyTemps = hourlyObj.optJSONArray("temperature_2m")
                    val hourlyRains = hourlyObj.optJSONArray("precipitation")
                    val hourlyWinds = hourlyObj.optJSONArray("wind_speed_10m")
                    val hourlyGusts = hourlyObj.optJSONArray("wind_gusts_10m")
                    val hourlyCodes = hourlyObj.optJSONArray("weather_code")

                    val remTemps = mutableListOf<Double>()
                    var remRainSum = 0.0
                    var remRainProbMax = -1
                    var remWindMax = 0.0
                    var remGustMax = 0.0
                    val remCodes = mutableListOf<Int>()
                    val remUvs = mutableListOf<Double>()

                    if (hourlyTime != null) {
                        for (k in 0 until hourlyTime.length()) {
                            val tStr = hourlyTime.optString(k, "")
                            if (tStr.startsWith(fechaStr)) {
                                val h = if (tStr.length >= 13) tStr.substring(11, 13).toIntOrNull() ?: 0 else 0
                                if (h >= nowHour) {
                                    if (hourlyTemps != null && !hourlyTemps.optDouble(k, Double.NaN).isNaN()) {
                                        remTemps.add(hourlyTemps.optDouble(k))
                                    }
                                    if (hourlyRains != null && !hourlyRains.optDouble(k, Double.NaN).isNaN()) {
                                        remRainSum += hourlyRains.optDouble(k)
                                    }
                                    if (hourlyRainProb != null && k < hourlyRainProb.length()) {
                                        val p = hourlyRainProb.optDouble(k, -1.0)
                                        if (p >= 0.0 && !p.isNaN()) {
                                            remRainProbMax = maxOf(remRainProbMax, p.roundToInt())
                                        }
                                    }
                                    if (hourlyWinds != null && !hourlyWinds.optDouble(k, Double.NaN).isNaN()) {
                                        remWindMax = maxOf(remWindMax, hourlyWinds.optDouble(k))
                                    }
                                    if (hourlyGusts != null && !hourlyGusts.optDouble(k, Double.NaN).isNaN()) {
                                        remGustMax = maxOf(remGustMax, hourlyGusts.optDouble(k))
                                    }
                                    if (hourlyCodes != null) {
                                        remCodes.add(hourlyCodes.optInt(k))
                                    }
                                    if (hourlyUv != null && !hourlyUv.optDouble(k, Double.NaN).isNaN()) {
                                        remUvs.add(hourlyUv.optDouble(k))
                                    }
                                }
                            }
                        }
                    }

                    if (remTemps.isNotEmpty()) {
                        maxT = remTemps.maxOrNull()?.roundToInt()?.toString() ?: maxT
                        minT = remTemps.minOrNull()?.roundToInt()?.toString() ?: minT
                    }
                    rainMm = remRainSum
                    if (remRainProbMax >= 0) rainProbMax = remRainProbMax
                    if (remWindMax > 0) wSpeed = remWindMax.roundToInt()
                    if (remGustMax > 0) wGust = remGustMax.roundToInt()
                    if (remUvs.isNotEmpty()) uvMax = maxOf(0, remUvs.maxOrNull()?.roundToInt() ?: 0)
                    if (remCodes.isNotEmpty()) icon = Companion.wmoCodeToEmoji(remCodes.first())
                } else if (rainProbMax < 0 && hourlyTime != null && hourlyRainProb != null) {
                    var dayProbMax = -1
                    for (k in 0 until minOf(hourlyTime.length(), hourlyRainProb.length())) {
                        if (hourlyTime.optString(k, "").startsWith(fechaStr)) {
                            val p = hourlyRainProb.optDouble(k, -1.0)
                            if (p >= 0.0 && !p.isNaN()) {
                                dayProbMax = maxOf(dayProbMax, p.roundToInt())
                            }
                        }
                    }
                    rainProbMax = dayProbMax
                }

                val rainStr = formatWidgetLitersWithoutUnit(rainMm)
                val windText = if (wGust > wSpeed && wGust > 0) {
                    "${degreesToArrow(wDeg)} $wSpeed ($wGust)"
                } else {
                    "${degreesToArrow(wDeg)} $wSpeed"
                }

                var uvStart = ""
                var uvEnd = ""
                if (hourlyTime != null && hourlyUv != null) {
                    var firstHourWithUv3 = -1
                    var lastHourWithUv3 = -1

                    val minHourToConsider = if (idx == 0) nowHour else 0

                    for (k in 0 until minOf(hourlyTime.length(), hourlyUv.length())) {
                        val tStr = hourlyTime.optString(k, "")
                        if (tStr.startsWith(fechaStr)) {
                            val hour = if (tStr.length >= 13) {
                                tStr.substring(11, 13).toIntOrNull() ?: 0
                            } else 0

                            if (hour >= minHourToConsider) {
                                val uvVal = hourlyUv.optDouble(k, 0.0)
                                if (uvVal >= 2.95) {
                                    if (firstHourWithUv3 == -1) {
                                        firstHourWithUv3 = hour
                                    }
                                    lastHourWithUv3 = hour
                                }
                            }
                        }
                    }

                    if (firstHourWithUv3 != -1 && lastHourWithUv3 != -1) {
                        uvStart = "$firstHourWithUv3"
                        uvEnd = "${lastHourWithUv3 + 1}"
                    }
                }

                val sunData = MainActivityHelper.calculateSunTimesStatic(targetDate, lat, lon)
                val sunriseH = sunData.sunriseHour
                val sunsetH = sunData.sunsetHour

                val sunsetIso = sunsets?.optString(i, "") ?: ""
                val sunsetMins = if (sunsetIso.length >= 16) {
                    val h = sunsetIso.substring(11, 13).toIntOrNull() ?: 18
                    val m = sunsetIso.substring(14, 16).toIntOrNull() ?: 30
                    h * 60 + m
                } else {
                    sunData.sunsetTotalMins
                }
                val sunriseMins = sunData.sunriseTotalMins
                val lunarWindow = MainActivityHelper.getLunarPhotoWindow(context)

                val hourlyCloudCover = hourlyObj?.optJSONArray("cloud_cover")
                fun getCloudAtHour(hour: Int): Int {
                    if (hourlyTime == null || hourlyCloudCover == null || hour < 0) return 0
                    val key = String.format(Locale.US, "%sT%02d:", fechaStr, hour.coerceIn(0, 23))
                    for (k in 0 until minOf(hourlyTime.length(), hourlyCloudCover.length())) {
                        if (hourlyTime.optString(k, "").startsWith(key)) {
                            val c = hourlyCloudCover.optDouble(k, 0.0)
                            return if (c.isNaN()) 0 else c.roundToInt()
                        }
                    }
                    return 0
                }

                // Filtrar foto lunar por nubosidad (< 65% nubes en la hora del evento)
                val riseGood = lunarWindow.isMoonriseGood(moonData.riseTotalMins, sunsetMins) &&
                    getCloudAtHour(moonData.riseHour) < 65
                val setGood = lunarWindow.isMoonsetGood(moonData.setTotalMins, sunriseMins) &&
                    getCloudAtHour(moonData.setHour) < 65
                val rawGoodMoon = riseGood || setGood

                val isGoodMoon = if (idx == 0 && rawGoodMoon) {
                    val nowMins = nowHour * 60 + java.time.LocalTime.now().minute
                    val riseFuture = moonData.riseTotalMins >= nowMins
                    val setFuture = moonData.setTotalMins >= nowMins
                    (riseGood && riseFuture) || (setGood && setFuture)
                } else {
                    rawGoodMoon
                }

                var greenCount = 0
                if (hourlyObj != null && hourlyTime != null) {
                    val hourlyTemps = hourlyObj.optJSONArray("temperature_2m")
                    val hourlyRains = hourlyObj.optJSONArray("precipitation")
                    val hourlyWinds = hourlyObj.optJSONArray("wind_speed_10m")
                    val hourlyUvs = hourlyObj.optJSONArray("uv_index")

                    val optMinT = prefs?.getInt("outdoor_temp_opt_min", 10) ?: 10
                    val optMaxT = prefs?.getInt("outdoor_temp_opt_max", 24) ?: 24

                    val rainOptMax = (prefs?.getFloat("outdoor_rain_opt_max", 0.0f) ?: 0.0f).toDouble()
                    val windOptMax = prefs?.getInt("outdoor_wind_opt_max", 25) ?: 25
                    val uvOptMax = prefs?.getInt("outdoor_uv_opt_max", 5) ?: 5

                    val startH = if (idx == 0) maxOf(sunriseH, nowHour) else sunriseH

                    for (k in 0 until minOf(hourlyTime.length(), hourlyTemps?.length() ?: 0)) {
                        val tStr = hourlyTime.optString(k, "")
                        if (tStr.startsWith(fechaStr)) {
                            val h = if (tStr.length >= 13) tStr.substring(11, 13).toIntOrNull() ?: 0 else 0
                            if (h in startH..sunsetH) {
                                val t = hourlyTemps?.optDouble(k, 20.0) ?: 20.0
                                val r = hourlyRains?.optDouble(k, 0.0) ?: 0.0
                                val w = hourlyWinds?.optDouble(k, 10.0) ?: 10.0
                                val uv = hourlyUvs?.optDouble(k, 0.0) ?: 0.0

                                val tOk = (t >= optMinT && t <= optMaxT)
                                val rOk = (r <= rainOptMax)
                                val wOk = (w <= windOptMax)
                                val uvOk = (uv <= uvOptMax)

                                if (tOk && rOk && wOk && uvOk) {
                                    greenCount++
                                }
                            }
                        }
                    }
                }

                val badge = "🏃 $greenCount h"

                list.add(
                    DayForecast(
                        dayName = dayName,
                        icon = icon,
                        windText = windText,
                        windSpeedVal = wSpeed,
                        maxTemp = maxT,
                        minTemp = minT,
                        rainStr = rainStr,
                        hasGoodMoonPhoto = isGoodMoon,
                        uvMax = uvMax,
                        uvStart = uvStart,
                        uvEnd = uvEnd,
                        outdoorBadge = badge,
                        rainProbMax = rainProbMax
                    )
                )
            }
            OpenMeteoResult(currentTemp, list, currentUv, currentRain, rawJson = resp)
        } catch (e: Exception) {
            OpenMeteoResult(null, emptyList(), 0, "0%", rawJson = null)
        }
    }

    @JvmStatic
    fun stripRainIcon(raw: String): String {
        return raw
            .replace("💧", "")
            .replace("☂️", "")
            .replace("☂\uFE0E", "")
            .replace("☂", "")
            .replace("☔", "")
            .replace("\uFE0E", "")
            .replace("\uFE0F", "")
            .trim()
    }

    private fun formatWidgetLitersWithoutUnit(mm: Double): String {
        val rounded = mm.roundToInt()
        if (rounded <= 0) return ""
        return "☂\uFE0E$rounded"
    }

    private fun httpGet(urlStr: String, charset: Charset): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 7000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader(charset).use { it.readText() }
        } catch (e: Exception) {
            null
        }
    }

    @JvmStatic
    fun extractMaxDoubleFromPeriodArray(arr: JSONArray?): Double {
        if (arr == null) return 0.0
        var maxVal = 0.0
        for (i in 0 until arr.length()) {
            val vStr = arr.getJSONObject(i).optString("value", "").replace(",", ".")
            if (vStr.equals("Ip", ignoreCase = true)) {
                if (maxVal < 0.1) maxVal = 0.1
            } else {
                val v = vStr.toDoubleOrNull() ?: 0.0
                if (v > maxVal) maxVal = v
            }
        }
        return maxVal
    }

    fun extractMaxIntFromPeriodArray(arr: JSONArray?): Int {
        if (arr == null) return 0
        var maxVal = 0
        for (i in 0 until arr.length()) {
            val vStr = arr.getJSONObject(i).optString("value", "")
            val v = vStr.toIntOrNull() ?: 0
            if (v > maxVal) maxVal = v
        }
        return maxVal
    }

    @JvmStatic
    fun extractFirstNonEmptyString(arr: JSONArray?, key: String): String {
        if (arr == null) return ""
        for (i in 0 until arr.length()) {
            val v = arr.getJSONObject(i).optString(key, "").trim()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun extractMainWind(arr: JSONArray?): Pair<String, Int> {
        if (arr == null) return Pair("C", 0)
        var bestDir = "C"
        var maxSpeed = -1
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val dir = obj.optString("direccion", "").trim()
            val vel = obj.optString("velocidad", "").toIntOrNull() ?: -1
            if (dir.isNotEmpty() && vel > maxSpeed) {
                maxSpeed = vel
                bestDir = dir
            }
        }
        return Pair(bestDir, if (maxSpeed < 0) 0 else maxSpeed)
    }

    private fun windDirToArrow(dir: String): String = when (dir.uppercase()) {
        "N" -> "↓"
        "S" -> "↑"
        "E" -> "←"
        "O", "W" -> "→"
        "NE" -> "↙"
        "NO", "NW" -> "↘"
        "SE" -> "↖"
        "SO", "SW" -> "↗"
        else -> "•"
    }

    private fun degreesToArrow(deg: Int): String = when (((deg + 22) % 360) / 45) {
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

    private fun windSpeedToBars(speedKmh: Int): String = when {
        speedKmh < 15 -> "|"
        speedKmh < 30 -> "||"
        else -> "|||"
    }

        private fun aemetSkyToEmoji(code: String): String {
            val clean = code.replace("n", "").trim()
            return when {
                clean == "11" -> "☀️"
                clean in listOf("12", "13", "14", "17", "23", "24", "43", "44", "45") -> "⛅"
                clean in listOf("15", "16", "71", "72", "73", "74", "75") || clean.startsWith("8") -> "☁️"
                clean.startsWith("2") || clean.startsWith("4") || clean.startsWith("5") || clean.startsWith("6") -> "🌧️"
                clean.startsWith("3") || clean.startsWith("7") -> "❄️"
                else -> "⛅"
            }
        }

        private fun wmoCodeToEmoji(code: Int): String = when (code) {
            0 -> "☀️"
            1, 2 -> "⛅"
            3, 45, 48 -> "☁️"
            in 51..67, in 80..82 -> "🌧️"
            in 71..77 -> "❄️"
            in 95..99 -> "⛈️"
            else -> "⛅"
        }
    }
}