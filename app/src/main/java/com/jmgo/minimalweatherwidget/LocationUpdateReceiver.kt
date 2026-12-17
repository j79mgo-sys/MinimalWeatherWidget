package com.jmgo.minimalweatherwidget

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Recibe actualizaciones pasivas/equilibradas de ubicación en segundo plano de Google Play Services
 * cuando el usuario se desplaza al menos ~3 km, y dispara una actualización inmediata del widget
 * mediante WorkManager sin necesidad de abrir la app ni mantener un servicio en primer plano.
 */
class LocationUpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_LOCATION_UPDATE) return
        if (!LocationResult.hasResult(intent)) return

        val location = LocationResult.extractResult(intent)?.lastLocation ?: return
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)

        // Si el usuario tiene una ciudad manual fijada o ya no hay widgets activos, detener seguimiento
        val isManual = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }
        if (isManual || !hasActiveWidgets(appContext)) {
            stopLocationUpdates(appContext)
            return
        }

        val now = System.currentTimeMillis()
        val hasSavedCoords = prefs.contains("lat") && prefs.contains("lon")
        val cachedCity = prefs.getString("cached_widget_city", "")?.trim().orEmpty()
        val distKm = if (hasSavedCoords) {
            val prevLat = prefs.getFloat("lat", location.latitude.toFloat()).toDouble()
            val prevLon = prefs.getFloat("lon", location.longitude.toFloat()).toDouble()
            WeatherWidgetProvider.distanceKm(prevLat, prevLon, location.latitude, location.longitude)
        } else {
            Double.MAX_VALUE
        }

        // Ignorar entregas si el desplazamiento es menor al umbral y ya existe una ciudad cacheada
        if (cachedCity.isNotEmpty() && distKm < MIN_DISPLACEMENT_KM) {
            return
        }

        // Evitar ráfagas de descargas al conducir rápido (enfriamiento de 3 min salvo salto >= 10 km)
        val lastTrigger = prefs.getLong("last_bg_location_trigger_time", 0L)
        if ((now - lastTrigger) < MIN_TRIGGER_COOLDOWN_MS && distKm < 10.0) {
            return
        }

        // Guardar coordenadas frescas e invalidar la caché del widget para que el Worker las use directamente
        prefs.edit()
            .putFloat("bg_fresh_lat", location.latitude.toFloat())
            .putFloat("bg_fresh_lon", location.longitude.toFloat())
            .putLong("bg_fresh_time", now)
            .putLong("last_bg_location_trigger_time", now)
            .putLong("last_fetch_time", 0L)
            .commit()

        WeatherWidgetWorker.enqueueImmediateUpdate(appContext, forceRefresh = true)
    }

    companion object {
        const val ACTION_LOCATION_UPDATE = "com.jmgo.minimalweatherwidget.ACTION_LOCATION_UPDATE"

        private const val REQUEST_CODE = 4201
        private const val INTERVAL_MS = 30L * 60L * 1000L
        private const val MIN_UPDATE_INTERVAL_MS = 15L * 60L * 1000L
        private const val MIN_DISTANCE_METERS = 3000f
        private const val MIN_DISPLACEMENT_KM = 2.5
        private const val MIN_TRIGGER_COOLDOWN_MS = 5L * 60L * 1000L

        @Volatile
        private var isRegisteredInProcess = false

        fun hasActiveWidgets(context: Context): Boolean {
            return try {
                val manager = AppWidgetManager.getInstance(context.applicationContext)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context.applicationContext, LightWeatherWidgetProvider::class.java)
                )
                val ids24h = manager.getAppWidgetIds(
                    ComponentName(context.applicationContext, Weather4Days24hWidgetProvider::class.java)
                )
                val idsInteractive = manager.getAppWidgetIds(
                    ComponentName(context.applicationContext, WeatherInteractive4DaysWidgetProvider::class.java)
                )
                ids.isNotEmpty() || ids24h.isNotEmpty() || idsInteractive.isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }

        fun hasBackgroundLocationPermission(context: Context): Boolean {
            val hasForeground = try {
                context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            } catch (_: Exception) {
                false
            }
            if (!hasForeground) return false

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
                } catch (_: Exception) {
                    false
                }
            } else {
                true
            }
        }

        private fun buildPendingIntent(context: Context): PendingIntent {
            val appContext = context.applicationContext
            // Intent explícito obligatorio para FLAG_MUTABLE en Android 14+ (API 34+)
            val intent = Intent(appContext, LocationUpdateReceiver::class.java).apply {
                action = ACTION_LOCATION_UPDATE
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            return PendingIntent.getBroadcast(appContext, REQUEST_CODE, intent, flags)
        }

        /**
         * Activa o detiene la escucha de desplazamientos (>= 3 km) según el modo GPS,
         * permisos en segundo plano y existencia de widgets activos.
         */
        @JvmStatic
        @SuppressLint("MissingPermission")
        fun syncLocationUpdates(context: Context, forceReRegister: Boolean = false) {
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val isManual = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }

            if (isManual || !hasActiveWidgets(appContext) || !hasBackgroundLocationPermission(appContext)) {
                stopLocationUpdates(appContext)
                return
            }

            val needsPassiveMigration = !prefs.getBoolean("bg_loc_passive_migrated_v1", false)
            if (!forceReRegister && !needsPassiveMigration && isRegisteredInProcess) return

            try {
                // PRIORITY_PASSIVE aprovecha ubicaciones obtenidas por el sistema/otras apps sin despertar antenas
                val request = LocationRequest.Builder(Priority.PRIORITY_PASSIVE, INTERVAL_MS)
                    .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
                    .setMinUpdateDistanceMeters(MIN_DISTANCE_METERS)
                    .setWaitForAccurateLocation(false)
                    .build()

                val fusedClient = LocationServices.getFusedLocationProviderClient(appContext)
                fusedClient.requestLocationUpdates(request, buildPendingIntent(appContext))
                    .addOnSuccessListener {
                        isRegisteredInProcess = true
                        if (needsPassiveMigration) {
                            prefs.edit().putBoolean("bg_loc_passive_migrated_v1", true).apply()
                        }
                    }
                    .addOnFailureListener {
                        isRegisteredInProcess = false
                    }
            } catch (_: SecurityException) {
                isRegisteredInProcess = false
            } catch (_: Exception) {
                isRegisteredInProcess = false
            }
        }

        @JvmStatic
        fun stopLocationUpdates(context: Context) {
            val appContext = context.applicationContext
            isRegisteredInProcess = false
            try {
                val fusedClient = LocationServices.getFusedLocationProviderClient(appContext)
                fusedClient.removeLocationUpdates(buildPendingIntent(appContext))
            } catch (_: Exception) {
            }
        }
    }
}
