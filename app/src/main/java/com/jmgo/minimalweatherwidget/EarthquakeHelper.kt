package com.jmgo.minimalweatherwidget

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*

/**
 * Gestión de terremotos en tiempo real:
 * - Fuente primaria: EMSC / SeismicPortal (FDSN GeoJSON, excelente cobertura en España y Europa)
 * - Respaldo automático: USGS Earthquake API (FDSN GeoJSON)
 * - Cálculo de distancia Haversine, caché eficiente, notificaciones deduplicadas y
 *   estado para el indicador discreto en la cabecera del widget (últimas 24 h).
 */
object EarthquakeHelper {

    const val PREF_QUAKE_NOTIF_ENABLED = "notif_quake_enabled"
    const val PREF_QUAKE_MIN_MAG = "notif_quake_min_mag"
    const val PREF_QUAKE_RADIUS_KM = "notif_quake_radius_km"
    const val PREF_WIDGET_QUAKE_BADGE_ENABLED = "widget_quake_badge_enabled"
    const val PREF_QUAKE_SCOPE = "quake_card_scope"

    const val PREF_WIDGET_QUAKE_BADGE_TEXT = "widget_quake_badge_text"
    const val PREF_WIDGET_QUAKE_BADGE_MAG = "widget_quake_badge_mag"
    const val PREF_WIDGET_QUAKE_BADGE_TIME_MS = "widget_quake_badge_time_ms"

    const val EXTRA_OPEN_EARTHQUAKES = "extra_open_earthquakes"
    const val IGN_EARTHQUAKES_URL = "https://www.ign.es/web/ign/portal/ultimos-terremotos"

    const val DEFAULT_MIN_MAG = 3.5f
    const val DEFAULT_RADIUS_KM = 300

    private const val PREF_NOTIFIED_IDS = "notified_quake_ids_json"
    private const val PREF_LAST_BG_CHECK_MS = "last_quake_bg_check_ms"
    private const val CHANNEL_ID = "weather_earthquakes_channel"
    private const val CHANNEL_NAME = "Terremotos cercanos"
    private const val NOTIFICATION_ID_BASE = 2100

    private const val CACHE_TTL_MS = 15L * 60L * 1000L
    private const val BG_THROTTLE_MS = 25L * 60L * 1000L
    private const val BADGE_WINDOW_MS = 24L * 60L * 60L * 1000L
    private const val NOTIF_MAX_AGE_MS = 6L * 60L * 60L * 1000L

    enum class Scope(val key: String) {
        NEARBY("nearby"),
        SPAIN("spain"),
        WORLD("world");

        companion object {
            fun fromKey(key: String?): Scope = entries.firstOrNull { it.key == key } ?: NEARBY
        }
    }

    data class EarthquakeEvent(
        val id: String,
        val magnitude: Double,
        val place: String,
        val timeMillis: Long,
        val depthKm: Double,
        val lat: Double,
        val lon: Double,
        val distanceKm: Double,
        val source: String
    )

    data class FetchResult(
        val events: List<EarthquakeEvent>,
        val sourceUsed: String
    )

    data class MagStyle(
        val textColor: String,
        val bgColor: String,
        val borderColor: String,
        val severityLabel: String
    )

    fun getMinMag(context: Context): Float {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return prefs.getFloat(PREF_QUAKE_MIN_MAG, DEFAULT_MIN_MAG).coerceIn(1.0f, 9.0f)
    }

    fun getRadiusKm(context: Context): Int {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return prefs.getInt(PREF_QUAKE_RADIUS_KM, DEFAULT_RADIUS_KM).coerceIn(25, 2000)
    }

    fun isWidgetBadgeEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_WIDGET_QUAKE_BADGE_ENABLED, true)
    }

    fun isNotifEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_QUAKE_NOTIF_ENABLED, true)
    }

    fun getSavedScope(context: Context): Scope {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        return Scope.fromKey(prefs.getString(PREF_QUAKE_SCOPE, Scope.NEARBY.key))
    }

    fun saveScope(context: Context, scope: Scope) {
        context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_QUAKE_SCOPE, scope.key)
            .apply()
    }

    fun clearCache(context: Context) {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        Scope.entries.forEach { s ->
            editor.remove("quake_cache_${s.key}")
            editor.remove("quake_cache_time_${s.key}")
            editor.remove("quake_cache_meta_${s.key}")
        }
        editor.remove(PREF_LAST_BG_CHECK_MS)
        editor.apply()
    }

    /**
     * Devuelve el badge discreto activo para la cabecera del widget (p. ej. ("🌋3.8", 3.8))
     * solo si está habilitado en ajustes y el terremoto ocurrió en las últimas 24 horas.
     */
    fun getActiveWidgetBadge(context: Context): Pair<String, Double>? {
        if (!isWidgetBadgeEnabled(context)) return null
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val text = prefs.getString(PREF_WIDGET_QUAKE_BADGE_TEXT, "")?.trim().orEmpty()
        if (text.isEmpty()) return null
        val timeMs = prefs.getLong(PREF_WIDGET_QUAKE_BADGE_TIME_MS, 0L)
        if (timeMs <= 0L || (System.currentTimeMillis() - timeMs) > BADGE_WINDOW_MS) {
            return null
        }
        val mag = prefs.getFloat(PREF_WIDGET_QUAKE_BADGE_MAG, 0f).toDouble()
        return Pair(text, mag)
    }

    /**
     * Calcula y guarda el indicador discreto para el widget a partir de los eventos cercanos.
     * Devuelve true si el estado del badge ha cambiado.
     */
    fun updateWidgetQuakeBadge(context: Context, nearbyEvents: List<EarthquakeEvent>): Boolean {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val oldText = prefs.getString(PREF_WIDGET_QUAKE_BADGE_TEXT, "").orEmpty()

        val badgeEnabled = isWidgetBadgeEnabled(context)
        val minMag = getMinMag(context).toDouble()
        val radiusKm = getRadiusKm(context).toDouble()
        val nowMs = System.currentTimeMillis()

        val candidate = if (badgeEnabled) {
            nearbyEvents
                .filter {
                    it.magnitude >= minMag &&
                        it.distanceKm <= radiusKm &&
                        (nowMs - it.timeMillis) in 0..BADGE_WINDOW_MS
                }
                .maxWithOrNull(compareBy<EarthquakeEvent> { it.magnitude }.thenBy { it.timeMillis })
        } else {
            null
        }

        val newText = candidate?.let { String.format(Locale.US, "🌋%.1f", it.magnitude) }.orEmpty()
        val editor = prefs.edit()
        if (candidate != null) {
            editor.putString(PREF_WIDGET_QUAKE_BADGE_TEXT, newText)
            editor.putFloat(PREF_WIDGET_QUAKE_BADGE_MAG, candidate.magnitude.toFloat())
            editor.putLong(PREF_WIDGET_QUAKE_BADGE_TIME_MS, candidate.timeMillis)
        } else {
            editor.remove(PREF_WIDGET_QUAKE_BADGE_TEXT)
            editor.remove(PREF_WIDGET_QUAKE_BADGE_MAG)
            editor.remove(PREF_WIDGET_QUAKE_BADGE_TIME_MS)
        }
        editor.apply()
        return newText != oldText
    }

    /**
     * Descarga terremotos para el alcance solicitado usando EMSC como fuente primaria
     * y USGS como respaldo automático. Usa caché ligera de 15 min salvo forceRefresh.
     */
    fun fetchEarthquakes(
        context: Context,
        scope: Scope,
        userLat: Double,
        userLon: Double,
        forceRefresh: Boolean = false
    ): FetchResult {
        val radiusKm = getRadiusKm(context)
        val userMinMag = getMinMag(context).toDouble()
        val effectiveMinMag = if (scope == Scope.WORLD) max(userMinMag, 4.5) else userMinMag
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val metaSig = "${scope.key}_${radiusKm}_${String.format(Locale.US, "%.1f_%.1f_%.1f", effectiveMinMag, userLat, userLon)}"

        if (!forceRefresh) {
            val cachedTime = prefs.getLong("quake_cache_time_${scope.key}", 0L)
            val cachedMeta = prefs.getString("quake_cache_meta_${scope.key}", "")
            val cachedJson = prefs.getString("quake_cache_${scope.key}", null)
            if (cachedMeta == metaSig && cachedJson != null && (System.currentTimeMillis() - cachedTime) < CACHE_TTL_MS) {
                parseCachedResult(cachedJson)?.let { return it }
            }
        }

        val emscResult = fetchFromEmsc(scope, userLat, userLon, radiusKm, effectiveMinMag)
        val finalResult = if (emscResult != null) {
            emscResult
        } else {
            fetchFromUsgs(scope, userLat, userLon, radiusKm, effectiveMinMag) ?: FetchResult(emptyList(), "Sin conexión")
        }

        if (finalResult.sourceUsed != "Sin conexión") {
            prefs.edit()
                .putString("quake_cache_${scope.key}", serializeResult(finalResult))
                .putLong("quake_cache_time_${scope.key}", System.currentTimeMillis())
                .putString("quake_cache_meta_${scope.key}", metaSig)
                .apply()
        }

        if (scope == Scope.NEARBY) {
            updateWidgetQuakeBadge(context, finalResult.events)
        }

        return finalResult
    }

    /**
     * Ejecutado por WeatherWidgetWorker en segundo plano:
     * actualiza el badge discreto del widget y lanza notificación si hay sismos cercanos nuevos.
     * Devuelve true si el badge del widget ha cambiado.
     */
    fun refreshAndCheckAlerts(context: Context, forceRefresh: Boolean = false): Boolean {
        val notifOn = isNotifEnabled(context)
        val badgeOn = isWidgetBadgeEnabled(context)
        if (!notifOn && !badgeOn) {
            return updateWidgetQuakeBadge(context, emptyList())
        }

        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        val lastBg = prefs.getLong(PREF_LAST_BG_CHECK_MS, 0L)
        if (!forceRefresh && (nowMs - lastBg) < BG_THROTTLE_MS) {
            return false
        }

        val lat = prefs.getFloat("lat", 36.4578f).toDouble()
        val lon = prefs.getFloat("lon", -5.9272f).toDouble()
        val result = fetchEarthquakes(context, Scope.NEARBY, lat, lon, forceRefresh = true)
        prefs.edit().putLong(PREF_LAST_BG_CHECK_MS, nowMs).apply()

        val badgeChanged = updateWidgetQuakeBadge(context, result.events)
        if (notifOn && result.events.isNotEmpty()) {
            checkAndNotifyNearbyQuakes(context, result.events)
        }
        return badgeChanged
    }

    private fun checkAndNotifyNearbyQuakes(context: Context, events: List<EarthquakeEvent>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val minMag = getMinMag(context).toDouble()
        val radiusKm = getRadiusKm(context).toDouble()
        val nowMs = System.currentTimeMillis()
        val inQuiet = WeatherNotificationHelper.isInQuietHours(context)

        val notifiedIds = loadNotifiedIds(prefs)
        val candidates = events.filter { ev ->
            ev.magnitude >= minMag &&
                ev.distanceKm <= radiusKm &&
                (nowMs - ev.timeMillis) in 0..NOTIF_MAX_AGE_MS &&
                !notifiedIds.contains(ev.id) &&
                (!inQuiet || ev.magnitude >= 5.0)
        }.sortedByDescending { it.magnitude }

        if (candidates.isEmpty()) return

        val top = candidates.first()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Avisos de terremotos recientes cercanos a tu ubicación"
        }
        nm.createNotificationChannel(channel)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_EARTHQUAKES, true)
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_BASE,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val magStr = String.format(Locale.US, "%.1f", top.magnitude)
        val distStr = "${top.distanceKm.roundToInt()} km"
        val depthStr = "${top.depthKm.roundToInt()} km"
        val timeStr = formatLocalTime(top.timeMillis)

        val title = "🌋 Terremoto M$magStr a $distStr"
        val body = "${top.place} • $timeStr • Prof. $depthStr" +
            if (candidates.size > 1) " (+${candidates.size - 1} más)" else ""

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        nm.notify(NOTIFICATION_ID_BASE, notif)

        candidates.forEach { notifiedIds.add(it.id) }
        saveNotifiedIds(prefs, notifiedIds)
    }

    private fun fetchFromEmsc(
        scope: Scope,
        userLat: Double,
        userLon: Double,
        radiusKm: Int,
        minMag: Double
    ): FetchResult? {
        return try {
            val startIso = Instant.now().minus(7, ChronoUnit.DAYS)
                .truncatedTo(ChronoUnit.SECONDS)
                .toString()
                .removeSuffix("Z")

            val base = StringBuilder("https://www.seismicportal.eu/fdsnws/event/1/query?format=json&limit=35&orderby=time&start=$startIso")
            when (scope) {
                Scope.NEARBY -> {
                    val deg = (radiusKm / 111.0).coerceAtLeast(0.5) + 0.1
                    base.append(String.format(Locale.US, "&lat=%.4f&lon=%.4f&maxradius=%.3f&minmag=%.1f", userLat, userLon, deg, minMag))
                }
                Scope.SPAIN -> {
                    base.append(String.format(Locale.US, "&minlat=27.0&maxlat=44.5&minlon=-19.0&maxlon=5.0&minmag=%.1f", minMag))
                }
                Scope.WORLD -> {
                    base.append(String.format(Locale.US, "&minmag=%.1f", minMag))
                }
            }

            val conn = (URL(base.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 8000
                setRequestProperty("User-Agent", "MinimalWeatherWidget/1.0")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NO_CONTENT) {
                conn.disconnect()
                return FetchResult(emptyList(), "EMSC")
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                return null
            }
            val raw = conn.inputStream.bufferedReader(Charset.forName("UTF-8")).use { it.readText() }
            conn.disconnect()

            val root = JSONObject(raw)
            val features = root.optJSONArray("features") ?: JSONArray()
            val list = mutableListOf<EarthquakeEvent>()

            for (i in 0 until features.length()) {
                val feat = features.optJSONObject(i) ?: continue
                val props = feat.optJSONObject("properties") ?: continue
                val geom = feat.optJSONObject("geometry")
                val coords = geom?.optJSONArray("coordinates")

                val mag = props.optDouble("mag", Double.NaN)
                if (mag.isNaN() || mag < minMag) continue

                val lon = props.optDouble("lon", coords?.optDouble(0, Double.NaN) ?: Double.NaN)
                val lat = props.optDouble("lat", coords?.optDouble(1, Double.NaN) ?: Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue

                val rawDepth = props.optDouble("depth", Double.NaN)
                val depthKm = when {
                    !rawDepth.isNaN() -> abs(rawDepth)
                    coords != null && coords.length() > 2 -> abs(coords.optDouble(2, 0.0))
                    else -> 0.0
                }

                val timeStr = props.optString("time", "")
                val timeMs = parseIsoTimeMillis(timeStr)
                if (timeMs <= 0L) continue

                val dist = haversineKm(userLat, userLon, lat, lon)
                if (scope == Scope.NEARBY && dist > radiusKm.toDouble()) continue

                val place = formatPlaceName(props.optString("flynn_region", "Región desconocida"))
                val id = feat.optString("id", props.optString("unid", "emsc_$timeMs")).ifBlank { "emsc_$timeMs" }

                list.add(
                    EarthquakeEvent(
                        id = id,
                        magnitude = mag,
                        place = place,
                        timeMillis = timeMs,
                        depthKm = depthKm,
                        lat = lat,
                        lon = lon,
                        distanceKm = dist,
                        source = "EMSC"
                    )
                )
            }

            FetchResult(list.sortedByDescending { it.timeMillis }, "EMSC")
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromUsgs(
        scope: Scope,
        userLat: Double,
        userLon: Double,
        radiusKm: Int,
        minMag: Double
    ): FetchResult? {
        return try {
            val startIso = Instant.now().minus(7, ChronoUnit.DAYS)
                .truncatedTo(ChronoUnit.SECONDS)
                .toString()
                .removeSuffix("Z")

            val base = StringBuilder("https://earthquake.usgs.gov/fdsnws/event/1/query?format=geojson&limit=35&orderby=time&starttime=$startIso")
            when (scope) {
                Scope.NEARBY -> {
                    base.append(String.format(Locale.US, "&latitude=%.4f&longitude=%.4f&maxradiuskm=%d&minmagnitude=%.1f", userLat, userLon, radiusKm, minMag))
                }
                Scope.SPAIN -> {
                    base.append(String.format(Locale.US, "&minlatitude=27.0&maxlatitude=44.5&minlongitude=-19.0&maxlongitude=5.0&minmagnitude=%.1f", minMag))
                }
                Scope.WORLD -> {
                    base.append(String.format(Locale.US, "&minmagnitude=%.1f", minMag))
                }
            }

            val conn = (URL(base.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 8000
                setRequestProperty("User-Agent", "MinimalWeatherWidget/1.0")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                return null
            }
            val raw = conn.inputStream.bufferedReader(Charset.forName("UTF-8")).use { it.readText() }
            conn.disconnect()

            val root = JSONObject(raw)
            val features = root.optJSONArray("features") ?: JSONArray()
            val list = mutableListOf<EarthquakeEvent>()

            for (i in 0 until features.length()) {
                val feat = features.optJSONObject(i) ?: continue
                val props = feat.optJSONObject("properties") ?: continue
                val coords = feat.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue

                val mag = props.optDouble("mag", Double.NaN)
                if (mag.isNaN() || mag < minMag) continue
                val lon = coords.optDouble(0, Double.NaN)
                val lat = coords.optDouble(1, Double.NaN)
                val depthKm = abs(coords.optDouble(2, 0.0))
                if (lat.isNaN() || lon.isNaN()) continue

                val timeMs = props.optLong("time", 0L)
                if (timeMs <= 0L) continue

                val dist = haversineKm(userLat, userLon, lat, lon)
                if (scope == Scope.NEARBY && dist > radiusKm.toDouble()) continue

                val place = props.optString("place", "Región desconocida").ifBlank { "Región desconocida" }
                val id = feat.optString("id", "usgs_$timeMs").ifBlank { "usgs_$timeMs" }

                list.add(
                    EarthquakeEvent(
                        id = id,
                        magnitude = mag,
                        place = place,
                        timeMillis = timeMs,
                        depthKm = depthKm,
                        lat = lat,
                        lon = lon,
                        distanceKm = dist,
                        source = "USGS"
                    )
                )
            }

            FetchResult(list.sortedByDescending { it.timeMillis }, "USGS")
        } catch (_: Exception) {
            null
        }
    }

    private fun parseIsoTimeMillis(iso: String): Long {
        if (iso.isBlank()) return 0L
        return try {
            val normalized = if (iso.endsWith("Z") || iso.contains("+")) iso else "${iso}Z"
            Instant.parse(normalized).toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }

    private fun formatPlaceName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Región desconocida"
        // Si viene todo en mayúsculas (típico en EMSC: "STRAIT OF GIBRALTAR"), pasarlo a formato legible
        return if (trimmed == trimmed.uppercase(Locale.ROOT)) {
            trimmed.lowercase(Locale.ROOT)
                .split(" ")
                .joinToString(" ") { w ->
                    when (w) {
                        "of", "de", "del", "la", "el", "en", "y", "near", "coast" -> w
                        else -> w.replaceFirstChar { it.titlecase(Locale.ROOT) }
                    }
                }
                .replaceFirstChar { it.titlecase(Locale.ROOT) }
        } else {
            trimmed
        }
    }

    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
        return 2 * r * asin(min(1.0, sqrt(a)))
    }

    fun magnitudeStyle(mag: Double): MagStyle {
        return when {
            mag >= 5.5 -> MagStyle("#C53030", "#FFF5F5", "#FEB2B2", "Fuerte")
            mag >= 4.5 -> MagStyle("#C05621", "#FFEDD5", "#FBD38D", "Moderado")
            mag >= 3.0 -> MagStyle("#B7791F", "#FEFCBF", "#F6E05E", "Ligero")
            else -> MagStyle("#2F855A", "#F0FFF4", "#C6F6D5", "Menor")
        }
    }

    fun formatRelativeTime(timeMillis: Long): String {
        val diffSec = ((System.currentTimeMillis() - timeMillis) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 60 -> "hace unos seg."
            diffSec < 3600 -> "hace ${diffSec / 60} min"
            diffSec < 86400 -> "hace ${diffSec / 3600} h"
            else -> "hace ${diffSec / 86400} d"
        }
    }

    fun formatLocalTime(timeMillis: Long): String {
        return try {
            val zdt = Instant.ofEpochMilli(timeMillis).atZone(ZoneId.systemDefault())
            DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.getDefault()).format(zdt)
        } catch (_: Exception) {
            "--:--"
        }
    }

    private fun serializeResult(res: FetchResult): String {
        val root = JSONObject()
        root.put("source", res.sourceUsed)
        val arr = JSONArray()
        res.events.forEach { ev ->
            arr.put(
                JSONObject().apply {
                    put("id", ev.id)
                    put("mag", ev.magnitude)
                    put("place", ev.place)
                    put("time", ev.timeMillis)
                    put("depth", ev.depthKm)
                    put("lat", ev.lat)
                    put("lon", ev.lon)
                    put("dist", ev.distanceKm)
                    put("src", ev.source)
                }
            )
        }
        root.put("events", arr)
        return root.toString()
    }

    private fun parseCachedResult(jsonStr: String): FetchResult? {
        return try {
            val root = JSONObject(jsonStr)
            val source = root.optString("source", "EMSC")
            val arr = root.optJSONArray("events") ?: JSONArray()
            val list = mutableListOf<EarthquakeEvent>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    EarthquakeEvent(
                        id = o.optString("id"),
                        magnitude = o.optDouble("mag"),
                        place = o.optString("place"),
                        timeMillis = o.optLong("time"),
                        depthKm = o.optDouble("depth"),
                        lat = o.optDouble("lat"),
                        lon = o.optDouble("lon"),
                        distanceKm = o.optDouble("dist"),
                        source = o.optString("src", source)
                    )
                )
            }
            FetchResult(list, source)
        } catch (_: Exception) {
            null
        }
    }

    private fun loadNotifiedIds(prefs: android.content.SharedPreferences): MutableList<String> {
        val raw = prefs.getString(PREF_NOTIFIED_IDS, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) out.add(s)
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun saveNotifiedIds(prefs: android.content.SharedPreferences, ids: List<String>) {
        val trimmed = ids.distinct().takeLast(50)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        prefs.edit().putString(PREF_NOTIFIED_IDS, arr.toString()).apply()
    }
}
