package com.jmgo.minimalweatherwidget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.work.*
import java.util.concurrent.TimeUnit

class WeatherWidgetWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val hasWidgets = LocationUpdateReceiver.hasActiveWidgets(context)
            val hasPersistentNotif = prefs.getBoolean(
                WeatherNotificationHelper.PREF_PERSISTENT_CURRENT_ENABLED,
                false
            )
            val hasImminentRainNotif = prefs.getBoolean(
                WeatherNotificationHelper.PREF_IMMINENT_RAIN_ENABLED,
                false
            )
            val hasQuakeNotif = EarthquakeHelper.isNotifEnabled(context)
            if (!hasWidgets && !hasPersistentNotif && !hasImminentRainNotif && !hasQuakeNotif) {
                return Result.success()
            }

            // Solo forzar descarga ignorando caché cuando se solicita explícitamente (p. ej. cambio >= 3 km)
            val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
            if (forceRefresh) {
                prefs.edit()
                    .putLong("last_fetch_time", 0L)
                    .commit()
            }

            // Ejecuta la actualización del widget respetando la caché de 1 hora si no es forzada
            WeatherWidgetProvider.performUpdateSync(context)

            // Evalúa lluvia inminente (horas configurables) reutilizando la caché recién actualizada (0 red extra)
            WeatherNotificationHelper.checkAndNotifyImminentRain(context)

            // Comprueba terremotos cercanos y actualiza el indicador discreto del widget
            val quakeBadgeChanged = EarthquakeHelper.refreshAndCheckAlerts(context, forceRefresh = forceRefresh)
            if (quakeBadgeChanged && hasWidgets) {
                try {
                    val manager = AppWidgetManager.getInstance(context)
                    val ids = manager.getAppWidgetIds(
                        ComponentName(context, LightWeatherWidgetProvider::class.java)
                    )
                    if (ids.isNotEmpty()) {
                        val updateIntent = Intent(context, LightWeatherWidgetProvider::class.java).apply {
                            action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                        }
                        context.sendBroadcast(updateIntent)
                    }
                } catch (_: Exception) {}
            }

            // Mantiene sincronizado el seguimiento pasivo por desplazamiento (>= 3 km)
            LocationUpdateReceiver.syncLocationUpdates(context)

            Result.success()
        } catch (e: Exception) {
            e.printStackTrace()
            Result.retry()
        }
    }

    companion object {
        private const val LEGACY_WORK_NAME = "minimal_weather_widget_periodic_work"
        const val WORK_NAME = "minimal_weather_widget_periodic_work_1h"
        const val IMMEDIATE_LOCATION_WORK_NAME = "minimal_weather_widget_immediate_location_work"
        const val KEY_FORCE_REFRESH = "force_refresh"

        fun schedulePeriodicWork(context: Context) {
            val workManager = WorkManager.getInstance(context)
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("migrated_periodic_work_1h", false)) {
                workManager.cancelUniqueWork(LEGACY_WORK_NAME)
                prefs.edit().putBoolean("migrated_periodic_work_1h", true).apply()
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val periodicWorkRequest = PeriodicWorkRequestBuilder<WeatherWidgetWorker>(
                60, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodicWorkRequest
            )
        }

        fun enqueueImmediateUpdate(context: Context, forceRefresh: Boolean = true) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val oneTimeRequest = OneTimeWorkRequestBuilder<WeatherWidgetWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_FORCE_REFRESH to forceRefresh))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_LOCATION_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                oneTimeRequest
            )
        }
    }
}
