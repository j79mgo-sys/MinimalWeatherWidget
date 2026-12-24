package com.jmgo.minimalweatherwidget

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Consulta exclusivamente los avisos oficiales del Plan Meteoalerta directamente
 * desde los canales RSS/CAP públicos de la web oficial de AEMET (www.aemet.es).
 *
 * - Sin API key y sin avisos sintéticos inventados a 7 días.
 * - Filtra automáticamente avisos ya expirados (solo vigentes hoy / mañana / pasado mañana).
 * - Enriquece cada aviso activo con su XML CAP oficial para mostrar el detalle exacto (km/h, mm, etc.).
 */
object AemetWarningsHelper {

    private const val PREFS_NAME = "minimal_widget_prefs"
    private const val CACHE_TTL_MS = 20L * 60L * 1000L // 20 minutos por provincia
    private val MADRID_ZONE: ZoneId = ZoneId.of("Europe/Madrid")
    private val CANARY_ZONE: ZoneId = ZoneId.of("Atlantic/Canary")
    private val ES_LOCALE = Locale("es", "ES")

    const val PREF_AEMET_REALTIME_ENABLED = "notif_aemet_realtime_enabled"
    const val DEFAULT_AEMET_REALTIME_ENABLED = true
    const val EXTRA_OPEN_AEMET_WARNINGS = "extra_open_aemet_warnings"
    private const val AEMET_CHANNEL_ID = "aemet_official_warnings_channel"
    private const val AEMET_NOTIFICATION_ID = 2005
    private const val PREF_AEMET_NOTIFIED_KEYS = "aemet_notified_warning_keys"

    fun isRealtimeNotifEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_AEMET_REALTIME_ENABLED, DEFAULT_AEMET_REALTIME_ENABLED)
    }

    /**
     * Comprueba avisos oficiales activos de AEMET para la ubicación actual y envía
     * una notificación push instantánea si aparece un aviso amarillo, naranja o rojo nuevo.
     */
    fun checkAndNotifyOfficialWarnings(context: Context, forceRefresh: Boolean = false) {
        try {
            if (!isRealtimeNotifEnabled(context)) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val code = prefs.getString("code", "") ?: ""
            val city = prefs.getString("city", "") ?: ""
            val lat = prefs.getFloat("lat", 0f).toDouble()
            val lon = prefs.getFloat("lon", 0f).toDouble()
            if (lat == 0.0 && lon == 0.0) return

            val province = resolveProvince(code, city, lat, lon) ?: return
            val res = fetchOfficialWarnings(context, province, forceRefresh = forceRefresh)
            if (!res.fetchOk) return

            if (res.warnings.isEmpty()) {
                prefs.edit().remove(PREF_AEMET_NOTIFIED_KEYS).apply()
                return
            }

            val seenRaw = prefs.getStringSet(PREF_AEMET_NOTIFIED_KEYS, emptySet()) ?: emptySet()
            val currentKeys = LinkedHashMap<String, OfficialWarning>()
            for (w in res.warnings) {
                val key = "${province.ineCode}|${w.level}|${w.phenomenon}|${w.zone}|${w.startEpochSec}|${w.endEpochSec}"
                currentKeys[key] = w
            }

            val newEntries = currentKeys.filterKeys { it !in seenRaw }
            if (newEntries.isEmpty()) {
                // Limpiar claves antiguas expiradas
                val activeSeen = seenRaw.intersect(currentKeys.keys)
                if (activeSeen.size != seenRaw.size) {
                    prefs.edit().putStringSet(PREF_AEMET_NOTIFIED_KEYS, activeSeen).apply()
                }
                return
            }

            val newWarnings = newEntries.values.toList()
            val hasSevere = newWarnings.any { it.level == "ROJO" || it.level == "NARANJA" }
            // Respetar horario silencioso para avisos amarillos; naranja/rojo se entregan siempre
            if (!hasSevere && WeatherNotificationHelper.isInQuietHours(context)) {
                return
            }

            val updatedSeen = seenRaw.intersect(currentKeys.keys) + newEntries.keys
            prefs.edit().putStringSet(PREF_AEMET_NOTIFIED_KEYS, updatedSeen).apply()

            val top = newWarnings.minByOrNull { w ->
                when (w.level) {
                    "ROJO" -> 0
                    "NARANJA" -> 1
                    else -> 2
                }
            } ?: newWarnings.first()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                AEMET_CHANNEL_ID,
                AppLang.tr(context, "Avisos oficiales AEMET", "Official AEMET Warnings"),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = AppLang.tr(
                    context,
                    "Alertas instantáneas cuando AEMET activa un aviso amarillo, naranja o rojo en tu provincia",
                    "Instant alerts when AEMET activates a yellow, orange, or red warning in your province"
                )
            }
            nm.createNotificationChannel(channel)

            val levelName = when (top.level) {
                "ROJO" -> AppLang.tr(context, "ROJO", "RED")
                "NARANJA" -> AppLang.tr(context, "NARANJA", "ORANGE")
                else -> AppLang.tr(context, "AMARILLO", "YELLOW")
            }
            val title = if (newWarnings.size == 1) {
                AppLang.tr(
                    context,
                    "${top.levelEmoji} Aviso $levelName AEMET · ${province.provinceName}",
                    "${top.levelEmoji} AEMET $levelName Alert · ${province.provinceName}"
                )
            } else {
                AppLang.tr(
                    context,
                    "${top.levelEmoji} ${newWarnings.size} avisos AEMET · ${province.provinceName}",
                    "${top.levelEmoji} ${newWarnings.size} AEMET alerts · ${province.provinceName}"
                )
            }

            val shortBody = "${top.phenomenon} (${top.zone}) · ${top.scheduleLabel}"
            val fullBody = buildString {
                for ((idx, w) in newWarnings.take(4).withIndex()) {
                    if (idx > 0) append("\n")
                    append("${w.levelEmoji} ${w.phenomenon} (${w.zone}) · ${w.scheduleLabel}")
                    if (idx == 0 && w.description.isNotBlank()) {
                        append("\n${w.description}")
                    }
                }
            }

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_AEMET_WARNINGS, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                AEMET_NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(context, AEMET_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_weather_status_chip)
                .setContentTitle(title)
                .setContentText(shortBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(fullBody))
                .setPriority(if (hasSevere) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            nm.notify(AEMET_NOTIFICATION_ID, notif)
        } catch (_: Exception) {
        }
    }

    data class ProvinceAemetMeta(
        val ineCode: String,       // Código INE 2 dígitos (01..52)
        val ccaaCode: String,      // Código CCAA AEMET (61..79)
        val provinceName: String,
        val lat: Double,
        val lon: Double,
        val useCcaaFeed: Boolean = false, // Baleares (64), Canarias (65), Ceuta (78), Melilla (79)
        val islandFilterKeywords: List<String> = emptyList()
    ) {
        val rssUrl: String
            get() = if (useCcaaFeed) {
                "https://www.aemet.es/documentos_d/eltiempo/prediccion/avisos/rss/CAP_AFAC${ccaaCode}_RSS.xml"
            } else {
                "https://www.aemet.es/documentos_d/eltiempo/prediccion/avisos/rss/CAP_AFAP${ccaaCode}${ineCode}_RSS.xml"
            }

        val webUrl: String
            get() = if (useCcaaFeed) {
                "https://www.aemet.es/es/eltiempo/prediccion/avisos?w=hoy&a=a$ccaaCode"
            } else {
                "https://www.aemet.es/es/eltiempo/prediccion/avisos?w=hoy&p=${ccaaCode}${ineCode}"
            }

        val zoneId: ZoneId
            get() = if (ccaaCode == "65") CANARY_ZONE else MADRID_ZONE
    }

    data class OfficialWarning(
        val level: String,          // ROJO, NARANJA, AMARILLO
        val levelEmoji: String,     // 🔴, 🟠, 🟡
        val phenomenon: String,     // Lluvias, Vientos, Costeros, Tormentas...
        val zone: String,           // Zona oficial Meteoalerta (ej. Litoral gaditano)
        val scheduleLabel: String,  // Ej. "Hoy · 14:00 – 23:59" o "Mañana · 00:00 – 12:00"
        val description: String,    // Detalle oficial del CAP XML o descripción RSS
        val startEpochSec: Long,
        val endEpochSec: Long,
        val isActiveNow: Boolean
    )

    data class ProvinceWarningsResult(
        val province: ProvinceAemetMeta,
        val warnings: List<OfficialWarning>,
        val checkedTimeLabel: String,
        val feedUpdatedLabel: String,
        val fetchOk: Boolean
    )

    /**
     * Catálogo oficial de las 52 provincias / ciudades autónomas de España con sus
     * códigos exactos INE y CCAA de AEMET Meteoalerta.
     */
    val allProvinces: List<ProvinceAemetMeta> = listOf(
        // Andalucía (61)
        ProvinceAemetMeta("04", "61", "Almería", 36.84, -2.46),
        ProvinceAemetMeta("11", "61", "Cádiz", 36.53, -5.85),
        ProvinceAemetMeta("14", "61", "Córdoba", 37.88, -4.78),
        ProvinceAemetMeta("18", "61", "Granada", 37.18, -3.60),
        ProvinceAemetMeta("21", "61", "Huelva", 37.26, -6.94),
        ProvinceAemetMeta("23", "61", "Jaén", 37.77, -3.79),
        ProvinceAemetMeta("29", "61", "Málaga", 36.72, -4.42),
        ProvinceAemetMeta("41", "61", "Sevilla", 37.39, -5.98),

        // Aragón (62)
        ProvinceAemetMeta("22", "62", "Huesca", 42.14, -0.41),
        ProvinceAemetMeta("44", "62", "Teruel", 40.35, -1.11),
        ProvinceAemetMeta("50", "62", "Zaragoza", 41.65, -0.89),

        // Principado de Asturias (63)
        ProvinceAemetMeta("33", "63", "Asturias", 43.36, -5.85),

        // Illes Balears (64)
        ProvinceAemetMeta("07", "64", "Illes Balears", 39.57, 2.65, useCcaaFeed = true),

        // Canarias (65)
        ProvinceAemetMeta(
            "35", "65", "Las Palmas", 28.12, -15.43,
            useCcaaFeed = true,
            islandFilterKeywords = listOf("gran canaria", "lanzarote", "fuerteventura")
        ),
        ProvinceAemetMeta(
            "38", "65", "S. C. de Tenerife", 28.47, -16.25,
            useCcaaFeed = true,
            islandFilterKeywords = listOf("tenerife", "la palma", "la gomera", "el hierro")
        ),

        // Cantabria (66)
        ProvinceAemetMeta("39", "66", "Cantabria", 43.18, -4.03),

        // Castilla y León (67)
        ProvinceAemetMeta("05", "67", "Ávila", 40.66, -4.70),
        ProvinceAemetMeta("09", "67", "Burgos", 42.34, -3.70),
        ProvinceAemetMeta("24", "67", "León", 42.60, -5.57),
        ProvinceAemetMeta("34", "67", "Palencia", 42.01, -4.53),
        ProvinceAemetMeta("37", "67", "Salamanca", 40.97, -5.66),
        ProvinceAemetMeta("40", "67", "Segovia", 40.95, -4.12),
        ProvinceAemetMeta("42", "67", "Soria", 41.76, -2.47),
        ProvinceAemetMeta("47", "67", "Valladolid", 41.65, -4.72),
        ProvinceAemetMeta("49", "67", "Zamora", 41.50, -5.74),

        // Castilla-La Mancha (68)
        ProvinceAemetMeta("02", "68", "Albacete", 38.99, -1.86),
        ProvinceAemetMeta("13", "68", "Ciudad Real", 38.99, -3.93),
        ProvinceAemetMeta("16", "68", "Cuenca", 40.07, -2.14),
        ProvinceAemetMeta("19", "68", "Guadalajara", 40.63, -3.16),
        ProvinceAemetMeta("45", "68", "Toledo", 39.86, -4.02),

        // Cataluña (69)
        ProvinceAemetMeta("08", "69", "Barcelona", 41.39, 2.17),
        ProvinceAemetMeta("17", "69", "Girona", 41.98, 2.82),
        ProvinceAemetMeta("25", "69", "Lleida", 41.62, 0.62),
        ProvinceAemetMeta("43", "69", "Tarragona", 41.12, 1.25),

        // Extremadura (70)
        ProvinceAemetMeta("06", "70", "Badajoz", 38.88, -6.97),
        ProvinceAemetMeta("10", "70", "Cáceres", 39.48, -6.37),

        // Galicia (71)
        ProvinceAemetMeta("15", "71", "A Coruña", 43.37, -8.40),
        ProvinceAemetMeta("27", "71", "Lugo", 43.01, -7.56),
        ProvinceAemetMeta("32", "71", "Ourense", 42.34, -7.86),
        ProvinceAemetMeta("36", "71", "Pontevedra", 42.43, -8.64),

        // Comunidad de Madrid (72)
        ProvinceAemetMeta("28", "72", "Madrid", 40.42, -3.70),

        // Región de Murcia (73)
        ProvinceAemetMeta("30", "73", "Murcia", 37.99, -1.13),

        // Comunidad Foral de Navarra (74)
        ProvinceAemetMeta("31", "74", "Navarra", 42.82, -1.64),

        // País Vasco (75)
        ProvinceAemetMeta("01", "75", "Álava", 42.85, -2.67),
        ProvinceAemetMeta("20", "75", "Guipúzcoa", 43.32, -1.98),
        ProvinceAemetMeta("48", "75", "Vizcaya", 43.26, -2.93),

        // La Rioja (76)
        ProvinceAemetMeta("26", "76", "La Rioja", 42.47, -2.45),

        // Comunitat Valenciana (77)
        ProvinceAemetMeta("03", "77", "Alicante", 38.35, -0.48),
        ProvinceAemetMeta("12", "77", "Castellón", 39.99, -0.05),
        ProvinceAemetMeta("46", "77", "Valencia", 39.47, -0.38),

        // Ceuta (78) y Melilla (79)
        ProvinceAemetMeta("51", "78", "Ceuta", 35.89, -5.32, useCcaaFeed = true),
        ProvinceAemetMeta("52", "79", "Melilla", 35.29, -2.94, useCcaaFeed = true)
    )

    private val byIne: Map<String, ProvinceAemetMeta> by lazy {
        allProvinces.associateBy { it.ineCode }
    }

    private fun normalize(input: String): String {
        return Normalizer.normalize(input.lowercase(Locale.ROOT).trim(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    /**
     * Comprueba si unas coordenadas geográficas están dentro de España
     * (Península, Baleares, Ceuta, Melilla o Canarias).
     */
    fun isLocationInSpain(lat: Double, lon: Double): Boolean {
        if (lat.isNaN() || lon.isNaN()) return false
        val inPeninsulaOrBalears = lat in 35.0..44.2 && lon in -10.0..4.8
        val inCanarias = lat in 27.3..29.6 && lon in -18.5..-13.0
        return inPeninsulaOrBalears || inCanarias
    }

    /**
     * Resuelve la provincia española exacta para AEMET usando:
     * 0) Verificación geográfica (si hay coordenadas válidas fuera de España, devuelve null para evitar homónimos como Córdoba AR o Guadalajara MX),
     * 1) El código INE municipal (2 primeros dígitos),
     * 2) Coincidencia por nombre de ciudad/provincia,
     * 3) Cercanía geográfica por coordenadas (incluyendo Canarias, Baleares, Ceuta y Melilla).
     */
    fun resolveProvince(municipioCode: String, city: String, lat: Double, lon: Double): ProvinceAemetMeta? {
        val hasValidCoords = !lat.isNaN() && !lon.isNaN() && (lat != 0.0 || lon != 0.0)
        if (hasValidCoords && !isLocationInSpain(lat, lon)) {
            return null
        }

        val digits = municipioCode.filter { it.isDigit() }
        if (digits.length >= 2) {
            byIne[digits.substring(0, 2)]?.let { return it }
        }

        val cleanCity = normalize(city)
        if (cleanCity.isNotEmpty()) {
            allProvinces.firstOrNull { p ->
                val n = normalize(p.provinceName)
                cleanCity == n || cleanCity.contains(n)
            }?.let { return it }

            // Islas Canarias / Baleares por nombre de isla
            if (cleanCity.contains("mallorca") || cleanCity.contains("palma") && !cleanCity.contains("las palmas") && !cleanCity.contains("la palma") ||
                cleanCity.contains("menorca") || cleanCity.contains("ibiza") || cleanCity.contains("eivissa") || cleanCity.contains("formentera")
            ) {
                return byIne["07"]
            }
            if (cleanCity.contains("tenerife") || cleanCity.contains("la palma") || cleanCity.contains("gomera") || cleanCity.contains("hierro")) {
                return byIne["38"]
            }
            if (cleanCity.contains("gran canaria") || cleanCity.contains("lanzarote") || cleanCity.contains("fuerteventura") || cleanCity.contains("las palmas")) {
                return byIne["35"]
            }
        }

        if (!isLocationInSpain(lat, lon)) {
            return null
        }

        val cosLat = cos(Math.toRadians(lat))
        return allProvinces.minByOrNull { p ->
            val dLat = p.lat - lat
            val dLon = (p.lon - lon) * cosLat
            sqrt(dLat.pow(2) + dLon.pow(2))
        }
    }

    /**
     * Nivel semáforo para la ficha y el Panel de Fichas:
     * 0 = Verde (sin avisos), 1 = Amarillo, 2 = Rojo (Naranja o Rojo oficial AEMET).
     */
    fun getSeverityLevel(warnings: List<OfficialWarning>): Int {
        if (warnings.isEmpty()) return 0
        val hasSevere = warnings.any {
            it.level.equals("ROJO", ignoreCase = true) ||
                it.level.equals("NARANJA", ignoreCase = true)
        }
        return if (hasSevere) 2 else 1
    }

    /**
     * Descarga y parsea únicamente los avisos oficiales vigentes de AEMET para la provincia dada.
     */
    fun fetchOfficialWarnings(
        context: Context,
        province: ProvinceAemetMeta,
        forceRefresh: Boolean = false
    ): ProvinceWarningsResult {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cacheKey = "aemet_official_rss_${province.ccaaCode}_${province.ineCode}"
        val timeKey = "aemet_official_rss_time_${province.ccaaCode}_${province.ineCode}"
        val nowMs = System.currentTimeMillis()
        val nowEpochSec = nowMs / 1000L

        if (!forceRefresh) {
            val savedTime = prefs.getLong(timeKey, 0L)
            val savedJson = prefs.getString(cacheKey, null)
            if (!savedJson.isNullOrBlank() && (nowMs - savedTime) in 0L until CACHE_TTL_MS) {
                parseCachedResult(savedJson, province, nowEpochSec)?.let { return it }
            }
        }

        val xml = httpGet(province.rssUrl, timeoutMs = 8500)
        if (!xml.isNullOrBlank() && xml.contains("<channel>")) {
            val result = parseOfficialRss(xml, province, nowEpochSec)
            prefs.edit()
                .putString(cacheKey, serializeResult(result))
                .putLong(timeKey, nowMs)
                .apply()
            return result
        }

        // Si falló la red, usar caché previa si existe (re-filtrando expirados)
        prefs.getString(cacheKey, null)?.let { savedJson ->
            parseCachedResult(savedJson, province, nowEpochSec)?.let { return it }
        }

        val nowLabel = ZonedDateTime.now(province.zoneId).format(DateTimeFormatter.ofPattern("HH:mm"))
        return ProvinceWarningsResult(
            province = province,
            warnings = emptyList(),
            checkedTimeLabel = nowLabel,
            feedUpdatedLabel = "",
            fetchOk = false
        )
    }

    private fun parseOfficialRss(
        rssXml: String,
        province: ProvinceAemetMeta,
        nowEpochSec: Long
    ): ProvinceWarningsResult {
        val zoneId = province.zoneId
        val checkedLabel = ZonedDateTime.ofInstant(Instant.ofEpochSecond(nowEpochSec), zoneId)
            .format(DateTimeFormatter.ofPattern("HH:mm"))

        val feedPubRaw = extractTag(rssXml.substringBefore("<item>"), "lastBuildDate")
            .ifBlank { extractTag(rssXml.substringBefore("<item>"), "pubDate") }
        val feedUpdatedLabel = formatPubDate(feedPubRaw, zoneId)

        val rawItems = rssXml.split("<item>").drop(1)
        val parsed = mutableListOf<OfficialWarning>()

        for (itemBlock in rawItems) {
            val block = itemBlock.substringBefore("</item>")
            val title = decodeXmlEntities(extractTag(block, "title")).trim()
            val desc = decodeXmlEntities(extractTag(block, "description")).trim()
            val link = decodeXmlEntities(extractTag(block, "link")).trim()

            // Saltar el ítem resumen del archivo tar.gz
            if (title.startsWith("Estado completo", ignoreCase = true) ||
                link.endsWith(".tar.gz", ignoreCase = true)
            ) {
                continue
            }

            // Solo avisos oficiales con nivel amarillo, naranja o rojo
            val (level, emoji) = detectLevel(title, desc) ?: continue

            // Para Canarias (CCAA 65), filtrar por las islas de la provincia (Las Palmas vs S.C. Tenerife)
            if (province.islandFilterKeywords.isNotEmpty()) {
                val normTitle = normalize(title)
                if (province.islandFilterKeywords.none { normTitle.contains(it) }) {
                    continue
                }
            }

            // Extraer fenómeno y zona del título oficial: "Aviso. Nivel amarillo. Vientos. Interior norte de Castellón"
            val parts = title.split(".").map { it.trim() }.filter { it.isNotEmpty() }
            val phenomenon = if (parts.size >= 3) parts[2] else "Fenómeno adverso"
            val zone = if (parts.size >= 4) parts.drop(3).joinToString(". ") else province.provinceName

            // Parsear vigencia oficial desde la descripción RSS:
            // "de 00:00 12-12-2026 CET (UTC+1) a 05:59 12-12-2026 CET (UTC+1)"
            var (startSec, endSec) = parseValidityRange(desc, zoneId)

            // Filtrar avisos ya expirados
            if (endSec > 0L && endSec < nowEpochSec) {
                continue
            }

            var detailText = desc
            var isCancelled = false

            // Enriquecer con el XML CAP oficial individual (solo para avisos vigentes, máx 10)
            if (link.startsWith("https://www.aemet.es/") && link.endsWith(".xml", ignoreCase = true) && parsed.size < 10) {
                val capXml = httpGet(link, timeoutMs = 4500)
                if (!capXml.isNullOrBlank()) {
                    val msgType = extractTag(capXml, "msgType")
                    if (msgType.equals("Cancel", ignoreCase = true)) {
                        isCancelled = true
                    } else {
                        val infoBlock = capXml.substringAfter("<info>", "").substringBefore("</info>", "")
                        if (infoBlock.isNotBlank()) {
                            val capDesc = decodeXmlEntities(extractTag(infoBlock, "description")).trim()
                            val capOnset = extractTag(infoBlock, "onset").trim()
                            val capExpires = extractTag(infoBlock, "expires").trim()

                            parseIsoEpochSec(capOnset)?.let { startSec = it }
                            parseIsoEpochSec(capExpires)?.let { endSec = it }

                            if (capDesc.isNotBlank()) {
                                detailText = capDesc
                            }
                        }
                    }
                }
            }

            if (isCancelled) continue
            if (endSec > 0L && endSec < nowEpochSec) continue

            val scheduleLabel = buildScheduleLabel(startSec, endSec, nowEpochSec, zoneId)
            val activeNow = startSec in 1L..nowEpochSec && (endSec == 0L || nowEpochSec <= endSec)

            parsed.add(
                OfficialWarning(
                    level = level,
                    levelEmoji = emoji,
                    phenomenon = phenomenon,
                    zone = zone,
                    scheduleLabel = scheduleLabel,
                    description = detailText,
                    startEpochSec = startSec,
                    endEpochSec = endSec,
                    isActiveNow = activeNow
                )
            )
        }

        // Ordenar por severidad (ROJO > NARANJA > AMARILLO), luego inicio cronológico, luego zona
        val sorted = parsed.sortedWith(
            compareByDescending<OfficialWarning> { levelPriority(it.level) }
                .thenBy { it.startEpochSec }
                .thenBy { it.zone }
        )

        return ProvinceWarningsResult(
            province = province,
            warnings = sorted,
            checkedTimeLabel = checkedLabel,
            feedUpdatedLabel = feedUpdatedLabel,
            fetchOk = true
        )
    }

    private fun levelPriority(level: String): Int = when (level.uppercase(Locale.ROOT)) {
        "ROJO" -> 3
        "NARANJA" -> 2
        "AMARILLO" -> 1
        else -> 0
    }

    private fun detectLevel(title: String, desc: String): Pair<String, String>? {
        val text = "${title.lowercase(Locale.ROOT)} ${desc.lowercase(Locale.ROOT)}"
        return when {
            text.contains("nivel rojo") -> "ROJO" to "🔴"
            text.contains("nivel naranja") -> "NARANJA" to "🟠"
            text.contains("nivel amarillo") -> "AMARILLO" to "🟡"
            else -> null
        }
    }

    private fun parseValidityRange(desc: String, defaultZone: ZoneId): Pair<Long, Long> {
        val rx = Regex(
            """de\s+(\d{2}:\d{2})\s+(\d{2}-\d{2}-\d{4})\s+[A-Z]+\s*\(UTC([+-]\d+)?\)\s+a\s+(\d{2}:\d{2})\s+(\d{2}-\d{2}-\d{4})\s+[A-Z]+\s*\(UTC([+-]\d+)?\)""",
            RegexOption.IGNORE_CASE
        )
        val m = rx.find(desc) ?: return 0L to 0L
        val fmt = DateTimeFormatter.ofPattern("HH:mm dd-MM-yyyy")
        return try {
            val startLdt = LocalDateTime.parse("${m.groupValues[1]} ${m.groupValues[2]}", fmt)
            val endLdt = LocalDateTime.parse("${m.groupValues[4]} ${m.groupValues[5]}", fmt)
            val startOff = parseUtcOffset(m.groupValues[3], defaultZone, startLdt)
            val endOff = parseUtcOffset(m.groupValues[6], defaultZone, endLdt)
            startLdt.toEpochSecond(startOff) to endLdt.toEpochSecond(endOff)
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun parseUtcOffset(raw: String, fallbackZone: ZoneId, ldt: LocalDateTime): ZoneOffset {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ZoneOffset.UTC
        return try {
            ZoneOffset.ofHours(trimmed.toInt())
        } catch (_: Exception) {
            fallbackZone.rules.getOffset(ldt)
        }
    }

    private fun parseIsoEpochSec(iso: String): Long? {
        if (iso.isBlank()) return null
        return try {
            OffsetDateTime.parse(iso).toEpochSecond()
        } catch (_: Exception) {
            null
        }
    }

    private fun buildScheduleLabel(
        startSec: Long,
        endSec: Long,
        nowSec: Long,
        zoneId: ZoneId
    ): String {
        if (startSec <= 0L || endSec <= 0L) return "Vigente (AEMET)"
        val today = Instant.ofEpochSecond(nowSec).atZone(zoneId).toLocalDate()
        val startZdt = Instant.ofEpochSecond(startSec).atZone(zoneId)
        val endZdt = Instant.ofEpochSecond(endSec).atZone(zoneId)
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

        fun dayName(d: LocalDate): String = when (d) {
            today -> "Hoy"
            today.plusDays(1) -> "Mañana"
            else -> d.format(DateTimeFormatter.ofPattern("EEE d", ES_LOCALE))
                .replaceFirstChar { it.uppercase(ES_LOCALE) }
        }

        val startDay = startZdt.toLocalDate()
        val endDay = endZdt.toLocalDate()
        val startHm = startZdt.format(timeFmt)
        val endHm = endZdt.format(timeFmt)

        val activePrefix = if (nowSec in startSec..endSec) "Activo · " else ""
        return if (startDay == endDay) {
            "$activePrefix${dayName(startDay)} ($startHm – $endHm)"
        } else {
            "$activePrefix${dayName(startDay)} $startHm → ${dayName(endDay)} $endHm"
        }
    }

    private fun formatPubDate(raw: String, zoneId: ZoneId): String {
        if (raw.isBlank()) return ""
        return try {
            val inst = OffsetDateTime.parse(raw).toInstant()
            inst.atZone(zoneId).format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))
        } catch (_: Exception) {
            try {
                val zdt = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                zdt.withZoneSameInstant(zoneId).format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))
            } catch (_: Exception) {
                ""
            }
        }
    }

    private fun extractTag(xml: String, tag: String): String {
        val open = "<$tag>"
        val close = "</$tag>"
        val start = xml.indexOf(open)
        if (start < 0) return ""
        val end = xml.indexOf(close, start + open.length)
        if (end < 0) return ""
        return xml.substring(start + open.length, end)
            .removePrefix("<![CDATA[")
            .removeSuffix("]]>")
    }

    private fun decodeXmlEntities(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
    }

    private fun serializeResult(res: ProvinceWarningsResult): String {
        val obj = JSONObject()
        obj.put("checkedTimeLabel", res.checkedTimeLabel)
        obj.put("feedUpdatedLabel", res.feedUpdatedLabel)
        val arr = JSONArray()
        for (w in res.warnings) {
            arr.put(JSONObject().apply {
                put("level", w.level)
                put("levelEmoji", w.levelEmoji)
                put("phenomenon", w.phenomenon)
                put("zone", w.zone)
                put("scheduleLabel", w.scheduleLabel)
                put("description", w.description)
                put("startEpochSec", w.startEpochSec)
                put("endEpochSec", w.endEpochSec)
            })
        }
        obj.put("warnings", arr)
        return obj.toString()
    }

    private fun parseCachedResult(
        raw: String,
        province: ProvinceAemetMeta,
        nowEpochSec: Long
    ): ProvinceWarningsResult? {
        return try {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("warnings") ?: JSONArray()
            val list = mutableListOf<OfficialWarning>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val startSec = item.optLong("startEpochSec", 0L)
                val endSec = item.optLong("endEpochSec", 0L)
                if (endSec > 0L && endSec < nowEpochSec) continue
                list.add(
                    OfficialWarning(
                        level = item.optString("level", "AMARILLO"),
                        levelEmoji = item.optString("levelEmoji", "🟡"),
                        phenomenon = item.optString("phenomenon", "Aviso"),
                        zone = item.optString("zone", province.provinceName),
                        scheduleLabel = buildScheduleLabel(startSec, endSec, nowEpochSec, province.zoneId),
                        description = item.optString("description", ""),
                        startEpochSec = startSec,
                        endEpochSec = endSec,
                        isActiveNow = startSec in 1L..nowEpochSec && (endSec == 0L || nowEpochSec <= endSec)
                    )
                )
            }
            ProvinceWarningsResult(
                province = province,
                warnings = list,
                checkedTimeLabel = obj.optString("checkedTimeLabel", ""),
                feedUpdatedLabel = obj.optString("feedUpdatedLabel", ""),
                fetchOk = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String, timeoutMs: Int = 8000): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MinimalWeatherWidget/1.0")
                setRequestProperty("Accept", "application/xml, text/xml, */*")
            }
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader(Charset.forName("UTF-8")).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Crea la ficha plegable "⚠️ Avisos AEMET" cargando únicamente los avisos oficiales
     * vigentes de la web de AEMET (hoy – pasado mañana), con semáforo sincronizado.
     */
    fun createCollapsibleCard(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        municipioCode: String,
        city: String,
        lat: Double,
        lon: Double,
        scope: CoroutineScope,
        forceRefresh: Boolean = false,
        onSeverityChanged: ((Int) -> Unit)? = null
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val province = resolveProvince(municipioCode, city, lat, lon)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prefKey = "card_open_warnings"
        var isOpen = prefs.getBoolean(prefKey, false)

        val cardBg = GradientDrawable().apply {
            setColor(palette.greenBg)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), palette.greenBorder)
        }

        val cardContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBg
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(5), 0, dp(5))
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            isClickable = true
            isFocusable = true
        }

        val titleView = TextView(context).apply {
            val baseLbl = AppLang.tr(context, "⚠️ Avisos AEMET", "⚠️ AEMET Warnings")
            text = if (province != null) "$baseLbl (${province.provinceName})" else baseLbl
            textSize = 15.5f
            setTextColor(palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val arrowView = TextView(context).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(palette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        }

        headerRow.addView(titleView)
        headerRow.addView(arrowView)
        cardContainer.addView(headerRow)

        val bodyLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isOpen) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        cardContainer.addView(bodyLayout)

        headerRow.setOnClickListener {
            isOpen = !isOpen
            bodyLayout.visibility = if (isOpen) View.VISIBLE else View.GONE
            arrowView.text = if (isOpen) "▼" else "▶"
            prefs.edit().putBoolean(prefKey, isOpen).apply()
        }

        if (province == null) {
            bodyLayout.addView(TextView(context).apply {
                text = AppLang.tr(
                    context,
                    "Los avisos oficiales de AEMET solo están disponibles para ubicaciones de España.",
                    "Official AEMET weather warnings are only available for locations in Spain."
                )
                textSize = 12.5f
                setTextColor(palette.textSecondary)
            })
            onSeverityChanged?.invoke(0)
            return cardContainer
        }

        fun applySeverityStyling(warnings: List<OfficialWarning>) {
            val sev = getSeverityLevel(warnings)
            when (sev) {
                2 -> {
                    cardBg.setColor(palette.redBg)
                    cardBg.setStroke(dp(1), palette.redBorder)
                }
                1 -> {
                    cardBg.setColor(palette.amberBg)
                    cardBg.setStroke(dp(1), palette.amberBorder)
                }
                else -> {
                    cardBg.setColor(palette.greenBg)
                    cardBg.setStroke(dp(1), palette.greenBorder)
                }
            }
            val suffix = when {
                warnings.isEmpty() -> ""
                warnings.size == 1 -> AppLang.tr(context, " • 1 aviso", " • 1 alert")
                else -> AppLang.tr(context, " • ${warnings.size} avisos", " • ${warnings.size} alerts")
            }
            val baseLbl = AppLang.tr(context, "⚠️ Avisos AEMET", "⚠️ AEMET Warnings")
            titleView.text = "$baseLbl (${province.provinceName})$suffix"
            onSeverityChanged?.invoke(sev)
        }

        lateinit var loadWarnings: (Boolean) -> Unit

        fun renderResult(res: ProvinceWarningsResult) {
            bodyLayout.removeAllViews()

            if (!res.fetchOk) {
                bodyLayout.addView(TextView(context).apply {
                    text = AppLang.tr(
                        context,
                        "No se pudo conectar con los avisos oficiales de AEMET en este momento.",
                        "Could not reach official AEMET warnings right now."
                    )
                    textSize = 12.5f
                    setTextColor(palette.textMuted)
                })
            } else if (res.warnings.isEmpty()) {
                bodyLayout.addView(TextView(context).apply {
                    text = AppLang.tr(
                        context,
                        "🟢 Sin avisos oficiales activos en ${res.province.provinceName}",
                        "🟢 No active official warnings in ${res.province.provinceName}"
                    )
                    textSize = 14f
                    setTextColor(palette.greenText)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, dp(4))
                })
                bodyLayout.addView(TextView(context).apply {
                    text = AppLang.tr(
                        context,
                        "No hay avisos amarillos, naranjas o rojos vigentes en la web oficial de AEMET (hoy – pasado mañana).",
                        "No active yellow, orange, or red warnings on the official AEMET website (today – day after tomorrow)."
                    )
                    textSize = 12.5f
                    setTextColor(palette.textSecondary)
                })
            } else {
                for (w in res.warnings) {
                    val itemBox = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        background = GradientDrawable().apply {
                            setColor(palette.cardBg)
                            cornerRadius = dp(10).toFloat()
                            setStroke(dp(1), palette.cardBorder)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(7) }
                    }

                    val levelColorInt = when (w.level) {
                        "ROJO" -> Color.parseColor("#E53E3E")
                        "NARANJA" -> Color.parseColor("#DD6B20")
                        else -> if (palette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#B7791F")
                    }

                    val levelLabel = AppLang.tr(
                        context,
                        "Nivel ${w.level.lowercase(ES_LOCALE).replaceFirstChar { it.uppercase(ES_LOCALE) }}",
                        when (w.level) {
                            "ROJO" -> "Red Level"
                            "NARANJA" -> "Orange Level"
                            else -> "Yellow Level"
                        }
                    )
                    itemBox.addView(TextView(context).apply {
                        text = "${w.levelEmoji} ${w.phenomenon} · $levelLabel"
                        textSize = 13.5f
                        setTextColor(levelColorInt)
                        typeface = Typeface.DEFAULT_BOLD
                    })

                    itemBox.addView(TextView(context).apply {
                        text = "📍 ${w.zone}  ·  🕒 ${w.scheduleLabel}"
                        textSize = 12.2f
                        setTextColor(palette.textPrimary)
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, dp(3), 0, dp(2))
                    })

                    if (w.description.isNotBlank()) {
                        itemBox.addView(TextView(context).apply {
                            text = w.description
                            textSize = 12.2f
                            setTextColor(palette.textSecondary)
                        })
                    }

                    bodyLayout.addView(itemBox)
                }
            }

            // Pie con hora de consulta oficial + enlace a aemet.es + refresco
            val metaText = buildString {
                append(AppLang.tr(context, "Fuente: AEMET oficial", "Source: Official AEMET"))
                if (res.feedUpdatedLabel.isNotBlank()) {
                    append(AppLang.tr(context, " (boletín ${res.feedUpdatedLabel})", " (bulletin ${res.feedUpdatedLabel})"))
                } else if (res.checkedTimeLabel.isNotBlank()) {
                    append(" (${res.checkedTimeLabel})")
                }
            }
            bodyLayout.addView(TextView(context).apply {
                text = metaText
                textSize = 11.2f
                setTextColor(palette.textMuted)
                setPadding(0, dp(6), 0, dp(2))
            })

            val footerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, 0)
            }

            val btnWeb = TextView(context).apply {
                text = AppLang.tr(context, "🌐 Ver en aemet.es", "🌐 Open aemet.es")
                textSize = 12.5f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(province.webUrl)))
                    } catch (_: Exception) {
                    }
                }
            }

            val btnRefresh = TextView(context).apply {
                text = AppLang.tr(context, "🔄 Actualizar", "🔄 Refresh")
                textSize = 12.5f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(4), dp(2), dp(4))
                setOnClickListener {
                    loadWarnings(true)
                }
            }

            footerRow.addView(btnWeb)
            footerRow.addView(btnRefresh)
            bodyLayout.addView(footerRow)
        }

        loadWarnings = { force ->
            bodyLayout.removeAllViews()
            bodyLayout.addView(TextView(context).apply {
                text = AppLang.tr(context, "Consultando avisos oficiales de AEMET...", "Checking official AEMET warnings...")
                textSize = 12.5f
                setTextColor(palette.textMuted)
            })

            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    fetchOfficialWarnings(context, province, forceRefresh = force)
                }
                applySeverityStyling(res.warnings)
                renderResult(res)
            }
        }

        loadWarnings(forceRefresh)
        return cardContainer
    }
}
