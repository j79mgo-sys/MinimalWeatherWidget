package com.jmgo.minimalweatherwidget

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit

class WeatherWidgetWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            // Fuerza la descarga fresca en las preferencias de forma síncrona (.commit())
            context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                .edit()
                .putLong("last_fetch_time", 0L)
                .commit()

            // Ejecuta de forma síncrona la actualización completa del widget y espera a que termine
            WeatherWidgetProvider.performUpdateSync(context)

            // Mantiene sincronizado el seguimiento automático por desplazamiento (>= 3 km)
            LocationUpdateReceiver.syncLocationUpdates(context)

            Result.success()
        } catch (e: Exception) {
            e.printStackTrace()
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "minimal_weather_widget_periodic_work"
        const val IMMEDIATE_LOCATION_WORK_NAME = "minimal_weather_widget_immediate_location_work"

        fun schedulePeriodicWork(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val periodicWorkRequest = PeriodicWorkRequestBuilder<WeatherWidgetWorker>(
                30, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodicWorkRequest
            )
        }

        fun enqueueImmediateUpdate(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val oneTimeRequest = OneTimeWorkRequestBuilder<WeatherWidgetWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_LOCATION_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                oneTimeRequest
            )
        }
    }
}
