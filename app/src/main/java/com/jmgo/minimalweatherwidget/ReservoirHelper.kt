package com.jmgo.minimalweatherwidget

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
import java.util.Locale
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Consulta en vivo el estado de los embalses españoles por provincia desde Embalses.net,
 * con respaldo automático al boletín semanal oficial del MITECO (GitHub Pages y copia local en assets).
 */
object ReservoirHelper {

    private const val PREFS_NAME = "minimal_widget_prefs"
    private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L // 6 horas por provincia
    private const val MITECO_CACHE_KEY = "cached_miteco_embalses_json"
    private const val MITECO_CACHE_TIME_KEY = "cached_miteco_embalses_time"
    private const val MITECO_CACHE_TTL_MS = 12L * 60L * 60L * 1000L
    private const val MITECO_REMOTE_URL = "https://j79mgo-sys.github.io/MinimalWeatherWidget/embalses.json"

    data class ProvinceMeta(
        val communityName: String,
        val provinceName: String,
        val slug: String,
        val lat: Double,
        val lon: Double,
        val aliases: List<String> = emptyList()
    )

    data class ReservoirItem(
        val name: String,
        val capacityHm3: Double,
        val storedHm3: Double,
        val percentage: Int
    ) {
        val status: String
            get() = when {
                percentage > 70 -> "Normal / Abundante"
                percentage > 40 -> "Normal / Estable"
                percentage > 20 -> "Reserva Baja"
                else -> "Pre Alerta / Sequía"
            }
    }

    data class ProvinceReservoirData(
        val provinceName: String,
        val communityName: String,
        val storedHm3: Double,
        val capacityHm3: Double,
        val percentage: Double,
        val updatedDate: String,
        val source: String,
        val isLive: Boolean,
        val reservoirs: List<ReservoirItem>
    )

    /**
     * Catálogo oficial de las 46 provincias peninsulares con embalses monitorizados (> 5 hm³).
     */
    val allProvinces: List<ProvinceMeta> = listOf(
        // Andalucía
        ProvinceMeta("Andalucía", "Almería", "provincia-43-almeria.html", 36.84, -2.46),
        ProvinceMeta(
            "Andalucía", "Cádiz", "provincia-9-cadiz.html", 36.53, -5.85,
            listOf(
                "medina", "sidonia", "jerez", "chiclana", "san fernando", "tarifa",
                "algeciras", "puerto de santa maria", "puerto real", "rota", "sanlucar",
                "ubrique", "conil", "barbate", "arcos", "vejer", "la linea", "chipiona"
            )
        ),
        ProvinceMeta("Andalucía", "Córdoba", "provincia-11-cordoba.html", 37.88, -4.78, listOf("lucena", "puente genil", "montilla")),
        ProvinceMeta("Andalucía", "Granada", "provincia-13-granada.html", 37.18, -3.60, listOf("motril", "almunecar", "baza", "guadix")),
        ProvinceMeta("Andalucía", "Huelva", "provincia-10-huelva.html", 37.26, -6.94, listOf("lepe", "almonte", "ayamonte", "aracena")),
        ProvinceMeta("Andalucía", "Jaén", "provincia-7-jaen.html", 37.77, -3.79, listOf("linares", "ubeda", "andujar", "baeza", "cazorla")),
        ProvinceMeta("Andalucía", "Málaga", "provincia-42-malaga.html", 36.72, -4.42, listOf("marbella", "fuengirola", "torremolinos", "estepona", "ronda", "antequera", "velez")),
        ProvinceMeta("Andalucía", "Sevilla", "provincia-6-sevilla.html", 37.39, -5.98, listOf("dos hermanas", "alcala de guadaira", "utrera", "ecija", "carmona")),

        // Aragón
        ProvinceMeta("Aragón", "Huesca", "provincia-26-huesca.html", 42.14, -0.41, listOf("jaca", "barbastro", "monzon")),
        ProvinceMeta("Aragón", "Teruel", "provincia-23-teruel.html", 40.35, -1.11, listOf("alcaniz")),
        ProvinceMeta("Aragón", "Zaragoza", "provincia-25-zaragoza.html", 41.65, -0.89, listOf("calatayud", "caspe")),

        // Asturias
        ProvinceMeta("Asturias", "Asturias", "provincia-37-asturias.html", 43.36, -5.85, listOf("oviedo", "gijon", "aviles")),

        // Cantabria
        ProvinceMeta("Cantabria", "Cantabria", "provincia-29-cantabria.html", 43.18, -4.03, listOf("santander", "torrelavega", "laredo")),

        // Castilla y León
        ProvinceMeta("Castilla y León", "Ávila", "provincia-5-avila.html", 40.66, -4.70),
        ProvinceMeta("Castilla y León", "Burgos", "provincia-14-burgos.html", 42.34, -3.70, listOf("aranda de duero", "miranda de ebro")),
        ProvinceMeta("Castilla y León", "León", "provincia-15-leon.html", 42.60, -5.57, listOf("ponferrada", "astorga")),
        ProvinceMeta("Castilla y León", "Palencia", "provincia-3-palencia.html", 42.01, -4.53),
        ProvinceMeta("Castilla y León", "Salamanca", "provincia-2-salamanca.html", 40.97, -5.66, listOf("bejar", "ciudad rodrigo")),
        ProvinceMeta("Castilla y León", "Segovia", "provincia-16-segovia.html", 40.95, -4.12),
        ProvinceMeta("Castilla y León", "Soria", "provincia-18-soria.html", 41.76, -2.47),
        ProvinceMeta("Castilla y León", "Valladolid", "provincia-19-valladolid.html", 41.65, -4.72),
        ProvinceMeta("Castilla y León", "Zamora", "provincia-17-zamora.html", 41.50, -5.74, listOf("benavente")),

        // Castilla-La Mancha
        ProvinceMeta("Castilla-La Mancha", "Albacete", "provincia-34-albacete.html", 38.99, -1.86, listOf("hellin", "almansa")),
        ProvinceMeta("Castilla-La Mancha", "Ciudad Real", "provincia-8-ciudad-real.html", 38.99, -3.93, listOf("puertollano", "tomelloso", "valdepenas")),
        ProvinceMeta("Castilla-La Mancha", "Cuenca", "provincia-31-cuenca.html", 40.07, -2.14, listOf("tarancon")),
        ProvinceMeta("Castilla-La Mancha", "Guadalajara", "provincia-44-guadalajara.html", 40.63, -3.16),
        ProvinceMeta("Castilla-La Mancha", "Toledo", "provincia-46-toledo.html", 39.86, -4.02, listOf("talavera")),

        // Cataluña
        ProvinceMeta("Cataluña", "Barcelona", "provincia-47-barcelona.html", 41.39, 2.17, listOf("sabadell", "terrassa", "badalona", "mataro", "manresa", "vic")),
        ProvinceMeta("Cataluña", "Girona", "provincia-30-girona.html", 41.98, 2.82, listOf("gerona", "figueres", "blanes")),
        ProvinceMeta("Cataluña", "Lleida", "provincia-20-lleida.html", 41.62, 0.62, listOf("lerida")),
        ProvinceMeta("Cataluña", "Tarragona", "provincia-27-tarragona.html", 41.12, 1.25, listOf("reus", "tortosa")),

        // Comunidad de Madrid
        ProvinceMeta(
            "Comunidad de Madrid", "Madrid", "provincia-45-madrid.html", 40.42, -3.70,
            listOf("mostoles", "alcala de henares", "fuenlabrada", "leganes", "getafe", "alcorcon", "torrejon", "aranjuez")
        ),

        // Comunidad Valenciana
        ProvinceMeta("Comunidad Valenciana", "Alicante", "provincia-35-alicante.html", 38.35, -0.48, listOf("elche", "elx", "benidorm", "torrevieja", "alcoy", "orihuela", "denia")),
        ProvinceMeta("Comunidad Valenciana", "Castellón", "provincia-32-castellon.html", 39.99, -0.05, listOf("castello", "vila real", "vinaros")),
        ProvinceMeta("Comunidad Valenciana", "Valencia", "provincia-33-valencia.html", 39.47, -0.38, listOf("gandia", "sagunto", "paterna", "torrent", "xativa")),

        // Extremadura
        ProvinceMeta("Extremadura", "Badajoz", "provincia-12-badajoz.html", 38.88, -6.97, listOf("merida", "don benito", "almendralejo", "zafra")),
        ProvinceMeta("Extremadura", "Cáceres", "provincia-4-caceres.html", 39.48, -6.37, listOf("plasencia", "navalmoral", "trujillo")),

        // Galicia
        ProvinceMeta("Galicia", "A Coruña", "provincia-48-la-coruna.html", 43.37, -8.40, listOf("la coruna", "coruna", "santiago de compostela", "ferrol")),
        ProvinceMeta("Galicia", "Lugo", "provincia-40-lugo.html", 43.01, -7.56, listOf("monforte")),
        ProvinceMeta("Galicia", "Ourense", "provincia-36-orense.html", 42.34, -7.86, listOf("orense")),
        ProvinceMeta("Galicia", "Pontevedra", "provincia-41-pontevedra.html", 42.43, -8.64, listOf("vigo", "vilagarcia")),

        // La Rioja
        ProvinceMeta("La Rioja", "La Rioja", "provincia-28-la-rioja.html", 42.47, -2.45, listOf("logrono", "calahorra", "haro")),

        // Navarra
        ProvinceMeta("Navarra", "Navarra", "provincia-24-navarra.html", 42.82, -1.64, listOf("pamplona", "iruna", "tudela")),

        // País Vasco
        ProvinceMeta("País Vasco", "Álava", "provincia-22-alava.html", 42.85, -2.67, listOf("araba", "vitoria", "gasteiz")),
        ProvinceMeta("País Vasco", "Guipúzcoa", "provincia-39-guipuzcoa.html", 43.32, -1.98, listOf("gipuzkoa", "san sebastian", "donostia", "irun", "bilbao", "vizcaya", "bizkaia")),

        // Región de Murcia
        ProvinceMeta("Región de Murcia", "Murcia", "provincia-1-murcia.html", 37.99, -1.13, listOf("cartagena", "lorca", "molina de segura", "cieza"))
    )

    private val communitiesGrouped: List<Pair<String, List<ProvinceMeta>>> by lazy {
        allProvinces
            .groupBy { it.communityName }
            .entries
            .sortedBy { normalize(it.key) }
            .map { (comm, provs) -> comm to provs.sortedBy { normalize(it.provinceName) } }
    }

    private fun normalize(input: String): String {
        return Normalizer.normalize(input.lowercase(Locale.ROOT).trim(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    /**
     * Resuelve la provincia española a partir del nombre de la ciudad o sus coordenadas GPS.
     */
    fun resolveProvince(city: String, lat: Double, lon: Double): ProvinceMeta {
        val cleanCity = normalize(city)
        if (cleanCity.isNotEmpty()) {
            // 1. Coincidencia exacta o directa con nombre de provincia
            allProvinces.firstOrNull {
                val p = normalize(it.provinceName)
                cleanCity == p || cleanCity.contains(p)
            }?.let { return it }

            // 2. Coincidencia con alias de ciudades / denominaciones alternativas
            allProvinces.firstOrNull { prov ->
                prov.aliases.any { alias ->
                    val a = normalize(alias)
                    a.isNotEmpty() && (cleanCity == a || cleanCity.contains(a))
                }
            }?.let { return it }
        }

        // 3. Resolución geográfica por cercanía (cualquier pueblo de la península)
        if (!lat.isNaN() && !lon.isNaN() && lat in 35.0..44.5 && lon in -10.5..5.0) {
            val cosLat = cos(Math.toRadians(lat))
            val nearest = allProvinces.minByOrNull { p ->
                val dLat = p.lat - lat
                val dLon = (p.lon - lon) * cosLat
                sqrt(dLat.pow(2) + dLon.pow(2))
            }
            if (nearest != null) return nearest
        }

        return allProvinces.first { it.provinceName == "Cádiz" }
    }

    const val DROUGHT_PREALERT_PCT = 40.0
    const val DROUGHT_ALERT_PCT = 25.0

    /**
     * Semáforo de la ficha de embalses basado únicamente en la media/porcentaje total provincial
     * (referencia Planes Especiales de Sequía en España / ACA):
     *  0 = Verde (normalidad: > 40%),
     *  1 = Ámbar (prealerta / reserva baja: ≤ 40% y > 25%),
     *  2 = Rojo (sequía / excepcionalidad: ≤ 25%).
     */
    fun getSeverityLevel(data: ProvinceReservoirData?): Int {
        if (data == null || data.reservoirs.isEmpty()) return 0
        return when {
            data.percentage <= DROUGHT_ALERT_PCT -> 2
            data.percentage <= DROUGHT_PREALERT_PCT -> 1
            else -> 0
        }
    }

    /**
     * Obtiene los datos de una provincia:
     *  1. Caché local (6h) si no es forceRefresh.
     *  2. Consulta en vivo a embalses.net.
     *  3. Respaldo al JSON oficial MITECO en GitHub Pages.
     *  4. Respaldo offline al JSON oficial MITECO empaquetado en assets/web/embalses.json.
     */
    fun fetchProvinceData(
        context: Context,
        province: ProvinceMeta,
        forceRefresh: Boolean = false
    ): ProvinceReservoirData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cacheKey = "reservoir_live_${province.slug}"
        val timeKey = "reservoir_live_time_${province.slug}"
        val now = System.currentTimeMillis()

        if (!forceRefresh) {
            val cachedTime = prefs.getLong(timeKey, 0L)
            val cachedRaw = prefs.getString(cacheKey, null)
            if (!cachedRaw.isNullOrBlank() && (now - cachedTime) < CACHE_TTL_MS) {
                parseCachedProvince(cachedRaw)?.let { return it }
            }
        }

        // 1. Consulta en vivo a Embalses.net
        val liveData = fetchFromEmbalsesNet(province)
        if (liveData != null && liveData.reservoirs.isNotEmpty()) {
            prefs.edit()
                .putString(cacheKey, serializeProvince(liveData))
                .putLong(timeKey, now)
                .apply()
            return liveData
        }

        // 2. Si falló red y teníamos caché previa en prefs, úsala antes de recurrir a assets
        prefs.getString(cacheKey, null)?.let { cachedRaw ->
            parseCachedProvince(cachedRaw)?.let { return it }
        }

        // 3. Respaldo remoto MITECO (GitHub Pages) + 4. Respaldo local en assets
        return fetchFromMitecoFallback(context, province, forceRefresh)
    }

    private fun fetchFromEmbalsesNet(province: ProvinceMeta): ProvinceReservoirData? {
        return try {
            val html = httpGet("https://www.embalses.net/${province.slug}", timeoutMs = 8500) ?: return null

            val jsonMatch = Regex(
                """<script[^>]*class="treemap-png-datos"[^>]*>([^<]+)</script>""",
                RegexOption.IGNORE_CASE
            ).find(html) ?: return null

            val root = JSONObject(jsonMatch.groupValues[1])
            val extras = root.optJSONObject("extras") ?: return null

            val reservoirs = mutableListOf<ReservoirItem>()
            val keys = extras.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val arr = extras.optJSONArray(key) ?: continue
                if (arr.length() < 5) continue
                val rawName = cleanReservoirName(arr.optString(1, "").trim())
                if (rawName.isEmpty()) continue
                val stored = arr.optDouble(2, 0.0).coerceAtLeast(0.0)
                val cap = arr.optDouble(3, 0.0).coerceAtLeast(0.0)
                val pctRaw = arr.optDouble(4, Double.NaN)
                val pct = if (!pctRaw.isNaN()) {
                    pctRaw.roundToInt().coerceIn(0, 100)
                } else if (cap > 0.0) {
                    ((stored / cap) * 100.0).roundToInt().coerceIn(0, 100)
                } else 0
                reservoirs.add(
                    ReservoirItem(
                        name = rawName,
                        capacityHm3 = (cap * 10.0).roundToInt() / 10.0,
                        storedHm3 = (stored * 10.0).roundToInt() / 10.0,
                        percentage = pct
                    )
                )
            }

            if (reservoirs.isEmpty()) return null
            reservoirs.sortWith(compareByDescending<ReservoirItem> { it.capacityHm3 }.thenBy { it.name })

            // Totales provinciales (desde grupos o sumatorio)
            var totalStored = reservoirs.sumOf { it.storedHm3 }
            var totalCap = reservoirs.sumOf { it.capacityHm3 }
            var totalPct = if (totalCap > 0.0) (totalStored / totalCap) * 100.0 else 0.0

            val grupos = root.optJSONObject("grupos")
            if (grupos != null && grupos.keys().hasNext()) {
                val firstKey = grupos.keys().next()
                val gArr = grupos.optJSONArray(firstKey)
                if (gArr != null && gArr.length() >= 5) {
                    val gStored = gArr.optDouble(2, Double.NaN)
                    val gCap = gArr.optDouble(3, Double.NaN)
                    val gPct = gArr.optDouble(4, Double.NaN)
                    if (!gStored.isNaN() && !gCap.isNaN() && gCap > 0.0) {
                        totalStored = gStored
                        totalCap = gCap
                        totalPct = if (!gPct.isNaN()) gPct else (gStored / gCap) * 100.0
                    }
                }
            }

            val updatedDate = extractEmbalsesNetDate(html) ?: "Actualizado hoy"

            ProvinceReservoirData(
                provinceName = province.provinceName,
                communityName = province.communityName,
                storedHm3 = (totalStored * 10.0).roundToInt() / 10.0,
                capacityHm3 = (totalCap * 10.0).roundToInt() / 10.0,
                percentage = (totalPct * 10.0).roundToInt() / 10.0,
                updatedDate = updatedDate,
                source = "Embalses.net (en vivo)",
                isLive = true,
                reservoirs = reservoirs
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun extractEmbalsesNetDate(html: String): String? {
        // 1. Formato numérico en enlace ?a=07-12-2026
        Regex("""\?a=(\d{2})-(\d{2})-(\d{4})""").find(html)?.let { m ->
            return "${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}"
        }
        // 2. Formato texto: "Datos del 7 de diciembre de 2026"
        Regex(
            """Datos del\s+(\d{1,2})\s+de\s+([a-záéíóúñ]+)\s+de\s+(\d{4})""",
            RegexOption.IGNORE_CASE
        ).find(html)?.let { m ->
            val day = m.groupValues[1].padStart(2, '0')
            val month = spanishMonthToNumber(m.groupValues[2])
            val year = m.groupValues[3]
            if (month != null) return "$day/$month/$year"
            return "${m.groupValues[1]} de ${m.groupValues[2]} de $year"
        }
        return null
    }

    private fun spanishMonthToNumber(monthName: String): String? {
        return when (normalize(monthName)) {
            "enero" -> "01"
            "febrero" -> "02"
            "marzo" -> "03"
            "abril" -> "04"
            "mayo" -> "05"
            "junio" -> "06"
            "julio" -> "07"
            "agosto" -> "08"
            "septiembre", "setiembre" -> "09"
            "octubre" -> "10"
            "noviembre" -> "11"
            "diciembre" -> "12"
            else -> null
        }
    }

    private fun cleanReservoirName(name: String): String {
        return when (name) {
            "La peña" -> "La Peña"
            "La barca" -> "La Barca"
            "Gonzale Lacasa" -> "González Lacasa"
            else -> name
        }
    }

    private fun fetchFromMitecoFallback(
        context: Context,
        province: ProvinceMeta,
        forceRefresh: Boolean
    ): ProvinceReservoirData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        var mitecoRaw: String? = null

        if (!forceRefresh) {
            val cachedTime = prefs.getLong(MITECO_CACHE_TIME_KEY, 0L)
            if ((now - cachedTime) < MITECO_CACHE_TTL_MS) {
                mitecoRaw = prefs.getString(MITECO_CACHE_KEY, null)
            }
        }

        if (mitecoRaw.isNullOrBlank()) {
            val remote = httpGet(MITECO_REMOTE_URL, timeoutMs = 6500)
            if (!remote.isNullOrBlank() && remote.trimStart().startsWith("{")) {
                mitecoRaw = remote
                prefs.edit()
                    .putString(MITECO_CACHE_KEY, remote)
                    .putLong(MITECO_CACHE_TIME_KEY, now)
                    .apply()
            }
        }

        if (mitecoRaw.isNullOrBlank()) {
            mitecoRaw = prefs.getString(MITECO_CACHE_KEY, null)
        }

        if (mitecoRaw.isNullOrBlank()) {
            mitecoRaw = try {
                context.assets.open("web/embalses.json")
                    .bufferedReader(Charset.forName("UTF-8"))
                    .use { it.readText() }
            } catch (_: Exception) {
                null
            }
        }

        if (mitecoRaw.isNullOrBlank()) return null

        return try {
            val root = JSONObject(mitecoRaw)
            val updatedDate = root.optString("updatedDate", "Sin fecha")
            val source = root.optString("source", "MITECO")
            val communities = root.optJSONArray("communities") ?: return null
            val targetNorm = normalize(province.provinceName)

            for (cIdx in 0 until communities.length()) {
                val commObj = communities.optJSONObject(cIdx) ?: continue
                val commName = commObj.optString("communityName", province.communityName)
                val provArr = commObj.optJSONArray("provinces") ?: continue
                for (pIdx in 0 until provArr.length()) {
                    val provObj = provArr.optJSONObject(pIdx) ?: continue
                    val pName = provObj.optString("provinceName", "")
                    if (normalize(pName) != targetNorm) continue

                    val resArr = provObj.optJSONArray("reservoirs") ?: JSONArray()
                    val items = mutableListOf<ReservoirItem>()
                    for (rIdx in 0 until resArr.length()) {
                        val rObj = resArr.optJSONObject(rIdx) ?: continue
                        val cap = rObj.optDouble("capacityHm3", 0.0)
                        val stored = rObj.optDouble("storedHm3", 0.0)
                        val pct = if (cap > 0.0) ((stored / cap) * 100.0).roundToInt().coerceIn(0, 100) else 0
                        items.add(
                            ReservoirItem(
                                name = rObj.optString("name", ""),
                                capacityHm3 = cap,
                                storedHm3 = stored,
                                percentage = pct
                            )
                        )
                    }
                    return ProvinceReservoirData(
                        provinceName = pName,
                        communityName = commName,
                        storedHm3 = provObj.optDouble("storedHm3", items.sumOf { it.storedHm3 }),
                        capacityHm3 = provObj.optDouble("capacityHm3", items.sumOf { it.capacityHm3 }),
                        percentage = provObj.optDouble("percentage", 0.0),
                        updatedDate = updatedDate,
                        source = source,
                        isLive = false,
                        reservoirs = items
                    )
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun serializeProvince(data: ProvinceReservoirData): String {
        val obj = JSONObject()
        obj.put("provinceName", data.provinceName)
        obj.put("communityName", data.communityName)
        obj.put("storedHm3", data.storedHm3)
        obj.put("capacityHm3", data.capacityHm3)
        obj.put("percentage", data.percentage)
        obj.put("updatedDate", data.updatedDate)
        obj.put("source", data.source)
        obj.put("isLive", data.isLive)
        val arr = JSONArray()
        for (r in data.reservoirs) {
            val ro = JSONObject()
            ro.put("name", r.name)
            ro.put("capacityHm3", r.capacityHm3)
            ro.put("storedHm3", r.storedHm3)
            ro.put("percentage", r.percentage)
            arr.put(ro)
        }
        obj.put("reservoirs", arr)
        return obj.toString()
    }

    private fun parseCachedProvince(raw: String): ProvinceReservoirData? {
        return try {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("reservoirs") ?: return null
            val items = mutableListOf<ReservoirItem>()
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                items.add(
                    ReservoirItem(
                        name = r.optString("name", ""),
                        capacityHm3 = r.optDouble("capacityHm3", 0.0),
                        storedHm3 = r.optDouble("storedHm3", 0.0),
                        percentage = r.optInt("percentage", 0)
                    )
                )
            }
            if (items.isEmpty()) return null
            ProvinceReservoirData(
                provinceName = obj.optString("provinceName", ""),
                communityName = obj.optString("communityName", ""),
                storedHm3 = obj.optDouble("storedHm3", 0.0),
                capacityHm3 = obj.optDouble("capacityHm3", 0.0),
                percentage = obj.optDouble("percentage", 0.0),
                updatedDate = obj.optString("updatedDate", ""),
                source = obj.optString("source", "Embalses.net"),
                isLive = obj.optBoolean("isLive", true),
                reservoirs = items
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String, timeoutMs: Int = 7500): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 MinimalWeatherWidget/1.0"
                )
                setRequestProperty("Accept-Language", "es-ES,es;q=0.9")
            }
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader(Charset.forName("UTF-8")).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun formatHm3(value: Double): String {
        return if (value % 1.0 == 0.0) {
            value.roundToInt().toString()
        } else {
            String.format(Locale("es", "ES"), "%.1f", value)
        }
    }

    /**
     * Crea la ficha plegable "💧 Embalses (<Provincia>)" con consulta en vivo,
     * fecha de actualización visible y color semáforo (verde / rojo en sequía).
     */
    fun createCollapsibleCard(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        city: String,
        lat: Double,
        lon: Double,
        scope: CoroutineScope,
        onSeverityChanged: ((Int) -> Unit)? = null
    ): View {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val provinceMeta = resolveProvince(city, lat, lon)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prefKey = "card_open_reservoirs"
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

        val resPrefix = AppLang.tr(context, "💧 Embalses", "💧 Reservoirs")
        val titleView = TextView(context).apply {
            text = "$resPrefix (${provinceMeta.provinceName})"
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

        fun applySeverityStyling(data: ProvinceReservoirData?) {
            val sev = getSeverityLevel(data)
            when {
                sev >= 2 -> {
                    cardBg.setColor(palette.redBg)
                    cardBg.setStroke(dp(1), palette.redBorder)
                }
                sev == 1 -> {
                    cardBg.setColor(palette.amberBg)
                    cardBg.setStroke(dp(1), palette.amberBorder)
                }
                else -> {
                    cardBg.setColor(palette.greenBg)
                    cardBg.setStroke(dp(1), palette.greenBorder)
                }
            }
            val pctSuffix = if (data != null) {
                val pctStr = String.format(AppLang.locale(context), "%.1f%%", data.percentage)
                when {
                    sev >= 2 -> " • ${AppLang.tr(context, "Sequía", "Drought")} ($pctStr)"
                    sev == 1 -> " • ${AppLang.tr(context, "Prealerta", "Drought watch")} ($pctStr)"
                    else -> " • $pctStr"
                }
            } else ""
            titleView.text = "$resPrefix (${provinceMeta.provinceName})$pctSuffix"
            onSeverityChanged?.invoke(sev)
        }

        lateinit var loadData: (Boolean) -> Unit

        fun renderData(data: ProvinceReservoirData?) {
            bodyLayout.removeAllViews()
            if (data == null || data.reservoirs.isEmpty()) {
                val tvErr = TextView(context).apply {
                    text = "No se pudieron obtener los datos de embalses en este momento."
                    textSize = 12.5f
                    setTextColor(palette.textMuted)
                }
                bodyLayout.addView(tvErr)
                return
            }

            // Cabecera de resumen provincial + fecha exacta de actualización
            val summaryBox = LinearLayout(context).apply {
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
                ).apply { setMargins(0, 0, 0, dp(8)) }
            }

            val pctFormatted = String.format(Locale("es", "ES"), "%.1f%%", data.percentage)
            val tvTotal = TextView(context).apply {
                text = "Total ${data.provinceName}: ${formatHm3(data.storedHm3)} / ${formatHm3(data.capacityHm3)} hm³ ($pctFormatted)"
                textSize = 13.5f
                setTextColor(palette.textPrimary)
                typeface = Typeface.DEFAULT_BOLD
            }
            summaryBox.addView(tvTotal)

            val tvUpdated = TextView(context).apply {
                text = "📅 Datos actualizados: ${data.updatedDate} · ${data.source}"
                textSize = 12f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(3), 0, 0)
            }
            summaryBox.addView(tvUpdated)
            bodyLayout.addView(summaryBox)

            // Listado de embalses de la provincia
            for (res in data.reservoirs) {
                bodyLayout.addView(buildReservoirRow(context, palette, res, ::dp))
            }

            // Pie con acciones: Explorar otras provincias + Refrescar en vivo
            val footerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }

            val btnExplore = TextView(context).apply {
                text = "🏞️ Ver otras provincias"
                textSize = 12.5f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    showCommunitiesDialog(context, palette, scope)
                }
            }

            val btnRefresh = TextView(context).apply {
                text = "🔄 Actualizar"
                textSize = 12.5f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(4), dp(2), dp(4))
                setOnClickListener {
                    loadData(true)
                }
            }

            footerRow.addView(btnExplore)
            footerRow.addView(btnRefresh)
            bodyLayout.addView(footerRow)
        }

        loadData = { force ->
            bodyLayout.removeAllViews()
            val tvLoading = TextView(context).apply {
                text = if (force) "Consultando embalses en vivo..." else "Cargando estado de embalses..."
                textSize = 12.5f
                setTextColor(palette.textMuted)
            }
            bodyLayout.addView(tvLoading)

            scope.launch {
                val data = withContext(Dispatchers.IO) {
                    fetchProvinceData(context, provinceMeta, forceRefresh = force)
                }
                applySeverityStyling(data)
                renderData(data)
            }
        }

        headerRow.setOnClickListener {
            isOpen = !isOpen
            bodyLayout.visibility = if (isOpen) View.VISIBLE else View.GONE
            arrowView.text = if (isOpen) "▼" else "▶"
            prefs.edit().putBoolean(prefKey, isOpen).apply()
        }

        // Cargar de inmediato en segundo plano para actualizar semáforo y fecha
        loadData(false)

        return cardContainer
    }

    private fun buildReservoirRow(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        res: ReservoirItem,
        dp: (Int) -> Int
    ): View {
        val itemLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }

        val tvResTitle = TextView(context).apply {
            text = "• ${res.name}: ${formatHm3(res.storedHm3)} hm³ (${res.percentage}%)"
            textSize = 13.5f
            setTextColor(palette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
        }

        val tvResStatus = TextView(context).apply {
            text = "${res.status} (Capacidad: ${formatHm3(res.capacityHm3)} hm³)"
            textSize = 12.2f
            setTextColor(palette.textSecondary)
            setPadding(dp(10), 0, 0, dp(4))
        }

        // Barra proporcional responsive (usa weight en lugar de ancho fijo)
        val barColor = when {
            res.percentage <= 20 -> Color.parseColor("#E53E3E")
            res.percentage <= 40 -> Color.parseColor("#DD6B20")
            else -> palette.accentBlue
        }
        val safePct = res.percentage.coerceIn(0, 100).toFloat()
        val fillWeight = maxOf(safePct, 2f)
        val emptyWeight = (100f - fillWeight).coerceAtLeast(0f)

        val barContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(if (palette.isDark) Color.parseColor("#334155") else Color.parseColor("#CBD5E0"))
                cornerRadius = dp(4).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(8)
            ).apply {
                setMargins(dp(10), 0, 0, 0)
            }
        }

        val barFill = View(context).apply {
            background = GradientDrawable().apply {
                setColor(barColor)
                cornerRadius = dp(4).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, fillWeight)
        }
        barContainer.addView(barFill)
        if (emptyWeight > 0f) {
            val barEmpty = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, emptyWeight)
            }
            barContainer.addView(barEmpty)
        }

        itemLayout.addView(tvResTitle)
        itemLayout.addView(tvResStatus)
        itemLayout.addView(barContainer)
        return itemLayout
    }

    /**
     * Explorador interactivo por Comunidades Autónomas y Provincias (consulta en vivo).
     */
    fun showCommunitiesDialog(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        scope: CoroutineScope
    ) {
        val names = communitiesGrouped.map { it.first }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("💧 Selecciona Comunidad Autónoma")
            .setItems(names) { _, which ->
                val (commName, provinces) = communitiesGrouped[which]
                if (provinces.size == 1) {
                    showProvinceDialog(context, palette, provinces.first(), commName, provinces, scope)
                } else {
                    showProvincesDialog(context, palette, commName, provinces, scope)
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showProvincesDialog(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        communityName: String,
        provinces: List<ProvinceMeta>,
        scope: CoroutineScope
    ) {
        val names = provinces.map { it.provinceName }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("📍 $communityName - Provincia")
            .setItems(names) { _, which ->
                showProvinceDialog(context, palette, provinces[which], communityName, provinces, scope)
            }
            .setNegativeButton("Volver") { _, _ ->
                showCommunitiesDialog(context, palette, scope)
            }
            .show()
    }

    private fun showProvinceDialog(
        context: Context,
        palette: AppThemeHelper.AppPalette,
        province: ProvinceMeta,
        communityName: String,
        communityProvinces: List<ProvinceMeta>,
        scope: CoroutineScope
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val scrollView = ScrollView(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(palette.screenBg)
        }
        scrollView.addView(container)

        lateinit var populate: (Boolean) -> Unit
        populate = { force ->
            container.removeAllViews()
            val tvTitle = TextView(context).apply {
                text = "Embalses en ${province.provinceName}"
                textSize = 16.5f
                setTextColor(palette.accentBlue)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, dp(4))
            }
            container.addView(tvTitle)

            val tvLoading = TextView(context).apply {
                text = "Consultando datos actualizados en vivo..."
                textSize = 13f
                setTextColor(palette.textMuted)
                setPadding(0, dp(8), 0, dp(8))
            }
            container.addView(tvLoading)

            scope.launch {
                val data = withContext(Dispatchers.IO) {
                    fetchProvinceData(context, province, forceRefresh = force)
                }
                container.removeAllViews()
                container.addView(tvTitle)

                if (data == null || data.reservoirs.isEmpty()) {
                    container.addView(TextView(context).apply {
                        text = "No se pudieron cargar los datos de ${province.provinceName}."
                        textSize = 13f
                        setTextColor(palette.textMuted)
                        setPadding(0, dp(8), 0, dp(8))
                    })
                    return@launch
                }

                val pctStr = String.format(Locale("es", "ES"), "%.1f%%", data.percentage)
                container.addView(TextView(context).apply {
                    text = "Total provincial: ${formatHm3(data.storedHm3)} / ${formatHm3(data.capacityHm3)} hm³ ($pctStr)"
                    textSize = 13.5f
                    setTextColor(palette.textPrimary)
                    typeface = Typeface.DEFAULT_BOLD
                })
                container.addView(TextView(context).apply {
                    text = "📅 Actualizado: ${data.updatedDate} · ${data.source}"
                    textSize = 12f
                    setTextColor(palette.accentBlue)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, dp(2), 0, dp(10))
                })

                for (res in data.reservoirs) {
                    val card = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        background = GradientDrawable().apply {
                            setColor(palette.cardBg)
                            cornerRadius = dp(10).toFloat()
                            setStroke(dp(1), palette.cardBorder)
                        }
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { setMargins(0, 0, 0, dp(8)) }
                    }
                    card.addView(buildReservoirRow(context, palette, res, ::dp))
                    container.addView(card)
                }
            }
        }

        val dialog = AlertDialog.Builder(context)
            .setView(scrollView)
            .setPositiveButton("Cerrar", null)
            .setNeutralButton("🔄 Actualizar", null)
            .setNegativeButton("Volver") { _, _ ->
                if (communityProvinces.size == 1) {
                    showCommunitiesDialog(context, palette, scope)
                } else {
                    showProvincesDialog(context, palette, communityName, communityProvinces, scope)
                }
            }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                populate(true)
            }
        }

        populate(false)
        dialog.show()
    }
}
