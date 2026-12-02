package com.jmgo.minimalweatherwidget

import android.Manifest
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

class MainActivity : ComponentActivity() {

    private companion object {
        const val REQ_CODE_BG_LOCATION = 1002
        // 59 minutos: caché de 1 hora sincronizada con el refresco periódico
        const val CACHE_MILLIS = 59 * 60 * 1000L
        // Cada cuánto se actualiza solo mientras la app está abierta
        const val AUTO_REFRESH_INTERVAL_MS = 60 * 60 * 1000L
        const val UV_MIN_TO_SHOW = 3
    }

    private lateinit var rootLayout: FrameLayout
    private lateinit var swipeRefreshLayout: SwipeRefreshLayout
    private lateinit var contentLayout: LinearLayout
    private lateinit var stickyContainer: LinearLayout
    private lateinit var btnStarSticky: TextView
    private lateinit var btnRefreshSticky: TextView
    private lateinit var stickyTitle: TextView
    private lateinit var stickyHeaderDay: TextView
    private lateinit var stickyTimeView: TextView
    private lateinit var dayNavBar: LinearLayout
    private val dayNavChips = mutableListOf<TextView>()
    private var activeDayChipIndex: Int = -1
    private var pendingScrollDayIndex: Int = -1
    private var pendingScrollToTop: Boolean = true
    private var pendingOpenEarthquakes: Boolean = false
    private var earthquakesCardView: View? = null
    private var earthquakesExpandAction: (() -> Unit)? = null
    private var earthquakesReloadTrigger: ((Boolean) -> Unit)? = null
    private var lastStickyHeaderHeight: Int = 0
    private lateinit var scrollView: ScrollView
    private val dayHeadersInfo = mutableListOf<DayHeaderInfo>()

    private var lastLoadedItems = listOf<TimelineItem>()
    private var currentCityName = ""

    // Control de actualizaciones
    @Volatile private var isLoading = false
    private var permissionFlowDone = false
    private var pendingForceRefresh = false
    private var wasBgLocationGranted = false
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val autoRefreshRunnable = object : Runnable {
        override fun run() {
            checkCacheAndLoadData(forceRefresh = true)
            refreshHandler.postDelayed(this, AUTO_REFRESH_INTERVAL_MS)
        }
    }

    data class DayHeaderInfo(val topY: Int, val dayLabel: String)

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionFlowDone = true
        val force = pendingForceRefresh
        pendingForceRefresh = false
        checkCacheAndLoadData(forceRefresh = force)
        checkAndRequestBackgroundLocationPermission()
    }

    private fun hasForegroundLocationPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasBackgroundLocationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun checkAndRequestBackgroundLocationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (hasForegroundLocationPermission() && !hasBackgroundLocationPermission()) {
                val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                val askedBg = prefs.getBoolean("asked_background_location", false)
                if (!askedBg) {
                    AlertDialog.Builder(this)
                        .setMessage("Para que el widget actualice tu localidad automáticamente cuando te desplaces sin abrir la app, selecciona 'Permitir todo el tiempo' en la siguiente pantalla.")
                        .setPositiveButton("Continuar") { _, _ ->
                            prefs.edit().putBoolean("asked_background_location", true).apply()
                            requestPermissions(
                                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                                REQ_CODE_BG_LOCATION
                            )
                        }
                        .setNegativeButton("Cancelar") { dialog, _ ->
                            prefs.edit().putBoolean("asked_background_location", true).apply()
                            dialog.dismiss()
                        }
                        .setCancelable(false)
                        .show()
                }
            }
        }
    }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            WeatherNotificationHelper.scheduleOrCancelWorker(this)
            WeatherNotificationHelper.updatePersistentCurrentNotification(this)
        }
    }

    private fun checkAndRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun checkCurrentAlertsIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(WeatherNotificationHelper.EXTRA_SHOW_CURRENT_ALERTS, false) == true) {
            intent.removeExtra(WeatherNotificationHelper.EXTRA_SHOW_CURRENT_ALERTS)
            WeatherNotificationHelper.showCurrentAlertsDialog(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        wasBgLocationGranted = hasBackgroundLocationPermission()

        WeatherNotificationHelper.scheduleOrCancelWorker(this)
        WeatherNotificationHelper.updatePersistentCurrentNotification(this)
        WeatherWidgetWorker.schedulePeriodicWork(this)
        LocationUpdateReceiver.syncLocationUpdates(this)

        if (savedInstanceState == null) {
            checkCurrentAlertsIntent(intent)
        }

        // Si el usuario tocó un día concreto en el widget, saltaremos directamente a ese día
        if (savedInstanceState == null) {
            val targetDay = intent?.getIntExtra(WeatherWidgetProvider.EXTRA_TARGET_DAY_INDEX, -1) ?: -1
            if (targetDay >= 0) {
                pendingScrollDayIndex = targetDay
                pendingScrollToTop = false
                intent?.removeExtra(WeatherWidgetProvider.EXTRA_TARGET_DAY_INDEX)
            }
            if (intent?.getBooleanExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES, false) == true) {
                pendingOpenEarthquakes = true
                pendingScrollToTop = false
                intent?.removeExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES)
                getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("card_open_earthquakes", true).apply()
            }
        }

        // Al pulsar el widget respetamos la caché de 1 hora para evitar descargas innecesarias
        if (savedInstanceState == null &&
            intent?.getBooleanExtra(WeatherWidgetProvider.EXTRA_REFRESH_FROM_WIDGET, false) == true
        ) {
            intent?.removeExtra(WeatherWidgetProvider.EXTRA_REFRESH_FROM_WIDGET)
        }

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F5F7FA"))
        }

        swipeRefreshLayout = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(
                Color.parseColor("#2B6CB0"),
                Color.parseColor("#3182CE")
            )
            setOnRefreshListener {
                if (!isLoading) {
                    checkCacheAndLoadData(forceRefresh = true)
                } else {
                    isRefreshing = false
                }
            }
        }

        scrollView = ScrollView(this).apply {
            isFillViewport = true
            descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
            isFocusableInTouchMode = true
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                updateStickyHeader(scrollY)
            }
        }

        // Aseguramos que la temperatura real quede activa por defecto
        val initPrefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        if (initPrefs.getBoolean("use_apparent_temp", false)) {
            initPrefs.edit().putBoolean("use_apparent_temp", false).apply()
        }

        contentLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(188), dp(16), dp(32))
        }

        scrollView.addView(contentLayout)
        swipeRefreshLayout.addView(scrollView)
        rootLayout.addView(swipeRefreshLayout)

        fun createHeaderIconButton(
            emojiIcon: String,
            isLast: Boolean = false,
            onClick: () -> Unit
        ): TextView {
            return TextView(this).apply {
                text = emojiIcon
                textSize = 20f
                setTextColor(Color.parseColor("#1A202C"))
                gravity = Gravity.CENTER
                minHeight = dp(38)
                setPadding(0, dp(2), 0, dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#EBF8FF"))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.parseColor("#BEE3F8"))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                val lp = LinearLayout.LayoutParams(
                    0,
                    dp(38),
                    1.0f
                ).apply { setMargins(0, 0, if (isLast) 0 else dp(4), 0) }
                layoutParams = lp
            }
        }

        stickyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FFFFFF"))
            setPadding(dp(16), dp(36), dp(16), dp(8))
            elevation = dp(4).toFloat()
        }

        // Fila 1 (Superior): Nombre de ubicación + Estrella favorita
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(2))
        }

        stickyTitle = TextView(this).apply {
            id = android.R.id.text1
            text = "Cargando..."
            textSize = 19f
            setTextColor(Color.parseColor("#1A202C"))
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }

        btnStarSticky = TextView(this).apply {
            text = "☆"
            textSize = 24f
            setTextColor(Color.parseColor("#A0AEC0"))
            gravity = Gravity.CENTER
            minHeight = dp(38)
            minWidth = dp(38)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleCurrentCityFavorite() }
        }

        row1.addView(stickyTitle)
        row1.addView(btnStarSticky)

        // Fila 2 (Intermedia): Hora de actualización + botón de refresco manual
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        stickyTimeView = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(Color.parseColor("#718096"))
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1.0f
            )
        }

        btnRefreshSticky = TextView(this).apply {
            text = "🔄 Actualizar"
            textSize = 12f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EBF8FF"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#BEE3F8"))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (!isLoading) {
                    checkCacheAndLoadData(forceRefresh = true)
                }
            }
        }

        row2.addView(stickyTimeView)
        row2.addView(btnRefreshSticky)

        // Fila 3 (Inferior): Todos los botones juntos empezando por Ubicación
        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val btnChangeCity = createHeaderIconButton("📍") { showCitySelectorDialog() }
        val btnMaps = createHeaderIconButton("🗺️") { showAemetMapsDialog() }
        val btnEmbalses = createHeaderIconButton("🏞️") { showReservoirsCommunitiesDialog() }
        val btnSports = createHeaderIconButton("🏃") { showOutdoorSportsSettingsDialog() }
        val btnWeb = createHeaderIconButton("🌐") { openWebVersion() }
        val btnHelp = createHeaderIconButton("📖") { showHelpManualDialog() }
        val btnSettings = createHeaderIconButton("⚙️", isLast = true) {
            WeatherNotificationHelper.showNotificationSettingsDialog(
                activity = this@MainActivity,
                onRequestPermission = { checkAndRequestNotificationPermission() },
                onLunarWindowChanged = { checkCacheAndLoadData(forceRefresh = true) },
                onQuakeSettingsChanged = { earthquakesReloadTrigger?.invoke(true) }
            )
        }

        row3.addView(btnChangeCity)
        row3.addView(btnMaps)
        row3.addView(btnEmbalses)
        row3.addView(btnSports)
        row3.addView(btnWeb)
        row3.addView(btnHelp)
        row3.addView(btnSettings)

        dayNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        stickyHeaderDay = TextView(this).apply {
            text = ""
            textSize = 15f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, 0)
            visibility = TextView.GONE
        }

        stickyContainer.addView(row1)
        stickyContainer.addView(row2)
        stickyContainer.addView(row3)
        stickyContainer.addView(dayNavBar)
        stickyContainer.addView(stickyHeaderDay)

        val headerParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP
        }
        rootLayout.addView(stickyContainer, headerParams)

        stickyContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val headerHeight = stickyContainer.height
            if (headerHeight > 0 && headerHeight != lastStickyHeaderHeight) {
                lastStickyHeaderHeight = headerHeight
                contentLayout.setPadding(dp(16), headerHeight + dp(10), dp(16), dp(32))
                swipeRefreshLayout.setProgressViewOffset(
                    false,
                    headerHeight + dp(4),
                    headerHeight + dp(56)
                )
            }
        }

        setContentView(rootLayout)

        requestPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    // La app ya estaba abierta y el usuario pulsa el widget o una notificación
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        checkCurrentAlertsIntent(intent)
        val targetDay = intent.getIntExtra(WeatherWidgetProvider.EXTRA_TARGET_DAY_INDEX, -1)
        if (targetDay >= 0) {
            intent.removeExtra(WeatherWidgetProvider.EXTRA_TARGET_DAY_INDEX)
            pendingScrollDayIndex = targetDay
            pendingScrollToTop = false
            if (dayHeadersInfo.isNotEmpty()) {
                scrollToDayIndex(targetDay)
            }
        } else if (intent.getBooleanExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES, false)) {
            intent.removeExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES)
            getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("card_open_earthquakes", true).apply()
            val card = earthquakesCardView
            if (card != null) {
                earthquakesExpandAction?.invoke()
                scrollView.post {
                    val headerH = stickyContainer.height.takeIf { it > 0 } ?: dp(160)
                    scrollView.smoothScrollTo(0, (card.top - headerH - dp(8)).coerceAtLeast(0))
                }
            } else {
                pendingOpenEarthquakes = true
                pendingScrollToTop = false
            }
        } else {
            // Al abrir desde la cabecera del widget o el icono de la app, empezar arriba (Avisos AEMET)
            pendingScrollDayIndex = -1
            pendingScrollToTop = true
            scrollView.post {
                scrollView.scrollTo(0, 0)
                updateStickyHeader(0)
            }
        }
        if (intent.getBooleanExtra(WeatherWidgetProvider.EXTRA_REFRESH_FROM_WIDGET, false)) {
            intent.removeExtra(WeatherWidgetProvider.EXTRA_REFRESH_FROM_WIDGET)
            if (permissionFlowDone) {
                checkCacheAndLoadData(forceRefresh = false)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CODE_BG_LOCATION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                wasBgLocationGranted = true
                LocationUpdateReceiver.syncLocationUpdates(this, forceReRegister = true)
                WeatherWidgetProvider.requestRefresh(this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!wasBgLocationGranted && hasBackgroundLocationPermission()) {
            wasBgLocationGranted = true
            LocationUpdateReceiver.syncLocationUpdates(this, forceReRegister = true)
            WeatherWidgetProvider.requestRefresh(this)
        }
        WeatherNotificationHelper.updatePersistentCurrentNotification(this)
        // Al volver a la app, solo recarga si los datos tienen más de 1 hora
        if (permissionFlowDone) {
            checkCacheAndLoadData(forceRefresh = false)
        }
        refreshHandler.removeCallbacks(autoRefreshRunnable)
        refreshHandler.postDelayed(autoRefreshRunnable, AUTO_REFRESH_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        refreshHandler.removeCallbacks(autoRefreshRunnable)
    }

    private fun isTownFavorite(townName: String): Boolean {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val favsJson = prefs.getString("favorite_towns_json", null) ?: return false
        return try {
            val arr = JSONArray(favsJson)
            for (i in 0 until arr.length()) {
                val name = arr.getJSONObject(i).optString("name", "")
                if (name.equals(townName, ignoreCase = true)) return true
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun toggleCurrentCityFavorite() {
        if (currentCityName.isBlank() || currentCityName == "Cargando...") return
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val favsJson = prefs.getString("favorite_towns_json", null)
        val favsList = mutableListOf<WeatherWidgetProvider.KnownTown>()
        if (!favsJson.isNullOrEmpty()) {
            try {
                val arr = JSONArray(favsJson)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    favsList.add(
                        WeatherWidgetProvider.KnownTown(
                            name = o.getString("name"),
                            code = o.optString("code", ""),
                            lat = o.getDouble("lat"),
                            lon = o.getDouble("lon")
                        )
                    )
                }
            } catch (_: Exception) {}
        }

        val isAlreadyFav = favsList.any { it.name.equals(currentCityName, ignoreCase = true) }

        if (isAlreadyFav) {
            favsList.removeAll { it.name.equals(currentCityName, ignoreCase = true) }
        } else {
            val currentCode = prefs.getString("code", "11023") ?: "11023"
            val currentLat = prefs.getFloat("lat", 36.4578f).toDouble()
            val currentLon = prefs.getFloat("lon", -5.9272f).toDouble()
            favsList.add(
                WeatherWidgetProvider.KnownTown(
                    name = currentCityName,
                    code = currentCode,
                    lat = currentLat,
                    lon = currentLon
                )
            )
        }

        val newArr = JSONArray()
        for (t in favsList) {
            val o = JSONObject().apply {
                put("name", t.name)
                put("code", t.code)
                put("lat", t.lat)
                put("lon", t.lon)
            }
            newArr.put(o)
        }

        prefs.edit().putString("favorite_towns_json", newArr.toString()).apply()
        updateStarUI()
    }

    private fun updateStarUI() {
        val isFav = isTownFavorite(currentCityName)
        val starText = if (isFav) "★" else "☆"
        val starColor = if (isFav) Color.parseColor("#D69E2E") else Color.parseColor("#A0AEC0")

        if (::btnStarSticky.isInitialized) {
            btnStarSticky.text = starText
            btnStarSticky.setTextColor(starColor)
        }
    }

    private fun getFavoriteTowns(): List<WeatherWidgetProvider.KnownTown> {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val favsJson = prefs.getString("favorite_towns_json", null) ?: return emptyList()
        val list = mutableListOf<WeatherWidgetProvider.KnownTown>()
        try {
            val arr = JSONArray(favsJson)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    WeatherWidgetProvider.KnownTown(
                        name = o.getString("name"),
                        code = o.optString("code", ""),
                        lat = o.getDouble("lat"),
                        lon = o.getDouble("lon")
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private data class GeoSearchResult(
        val name: String,
        val admin1: String,
        val admin2: String,
        val country: String,
        val countryCode: String,
        val lat: Double,
        val lon: Double
    ) {
        val isSpain: Boolean
            get() = countryCode.equals("ES", ignoreCase = true) || country.equals("España", ignoreCase = true)

        fun formattedSubtitle(): String {
            val parts = mutableListOf<String>()
            val cleanAdmin2 = admin2.removePrefix("Provincia de ").trim()
            if (cleanAdmin2.isNotEmpty() &&
                !cleanAdmin2.equals(name, ignoreCase = true) &&
                !cleanAdmin2.equals(admin1, ignoreCase = true)
            ) {
                parts.add(cleanAdmin2)
            }
            if (admin1.isNotEmpty() && !admin1.equals(name, ignoreCase = true)) {
                parts.add(admin1)
            }
            if (country.isNotEmpty()) {
                parts.add(country)
            }
            return parts.joinToString(", ")
        }
    }

    private fun countryCodeToFlag(code: String): String {
        if (code.length != 2) return "📍"
        val upper = code.uppercase(Locale.ROOT)
        if (upper[0] !in 'A'..'Z' || upper[1] !in 'A'..'Z') return "📍"
        val first = Character.toChars(0x1F1E6 + (upper[0] - 'A'))
        val second = Character.toChars(0x1F1E6 + (upper[1] - 'A'))
        return String(first) + String(second)
    }

    private fun fetchGeoSearchSuggestions(query: String): List<GeoSearchResult> {
        val cleanQuery = query.trim()
        if (cleanQuery.length < 2) return emptyList()
        return try {
            val geoUrl =
                "https://geocoding-api.open-meteo.com/v1/search?name=${java.net.URLEncoder.encode(cleanQuery, "UTF-8")}&count=20&language=es&format=json"
            val resp = httpGet(geoUrl, Charset.forName("UTF-8")) ?: return emptyList()
            val json = JSONObject(resp)
            val results = json.optJSONArray("results") ?: return emptyList()

            val parsed = mutableListOf<GeoSearchResult>()
            val seenKeys = mutableSetOf<String>()
            for (i in 0 until results.length()) {
                val item = results.getJSONObject(i)
                val name = item.optString("name", "").trim()
                val lat = item.optDouble("latitude", Double.NaN)
                val lon = item.optDouble("longitude", Double.NaN)
                if (name.isEmpty() || lat.isNaN() || lon.isNaN()) continue

                val admin1 = item.optString("admin1", "").trim()
                val admin2 = item.optString("admin2", "").trim()
                val country = item.optString("country", "").trim()
                val countryCode = item.optString("country_code", "").trim()

                val dedupKey = "${name.lowercase(Locale.ROOT)}|${admin1.lowercase(Locale.ROOT)}|${admin2.lowercase(Locale.ROOT)}|${country.lowercase(Locale.ROOT)}"
                if (seenKeys.add(dedupKey)) {
                    parsed.add(
                        GeoSearchResult(
                            name = name,
                            admin1 = admin1,
                            admin2 = admin2,
                            country = country,
                            countryCode = countryCode,
                            lat = lat,
                            lon = lon
                        )
                    )
                }
            }

            // Prioridad a España manteniendo el orden de relevancia/población dentro de cada grupo
            val (spainResults, worldResults) = parsed.partition { it.isSpain }
            spainResults + worldResults
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun showCitySelectorDialog() {
        val favoriteTowns = getFavoriteTowns()
        val options = mutableListOf<String>()
        options.add("📡 Usar ubicación GPS actual")
        options.add("🔍 Buscar ubicación...")

        if (favoriteTowns.isEmpty()) {
            options.add("★ (Sin favoritas — pulsa ☆ para añadir)")
        } else {
            for (t in favoriteTowns) {
                options.add("★ ${t.name}")
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Seleccionar ubicación")
            .setItems(options.toTypedArray()) { _, which ->
                val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                when (which) {
                    0 -> {
                        prefs.edit()
                            .putBoolean("manual_location", false)
                            .putLong("last_fetch_time", 0L)
                            .putLong("last_hourly_fetch_time", 0L)
                            .remove("cached_hourly_json")
                            .remove("cached_hourly_date")
                            .commit()
                        LocationUpdateReceiver.syncLocationUpdates(this@MainActivity, forceReRegister = true)
                        WeatherWidgetProvider.requestRefresh(this@MainActivity)
                        checkCacheAndLoadData(forceRefresh = true)
                    }
                    1 -> {
                        showSearchMunicipioAutocompleteDialog()
                    }
                    else -> {
                        if (favoriteTowns.isNotEmpty()) {
                            val town = favoriteTowns[which - 2]
                            prefs.edit()
                                .putBoolean("manual_location", true)
                                .putString("city", town.name)
                                .putString("code", town.code)
                                .putFloat("lat", town.lat.toFloat())
                                .putFloat("lon", town.lon.toFloat())
                                .putLong("last_fetch_time", 0L)
                                .putLong("last_hourly_fetch_time", 0L)
                                .remove("cached_hourly_json")
                                .remove("cached_hourly_date")
                                .commit()

                            LocationUpdateReceiver.stopLocationUpdates(this@MainActivity)
                            WeatherWidgetProvider.syncHeaderFromApp(this@MainActivity, town.name, "--", 0, "--")
                            checkCacheAndLoadData(forceRefresh = true)
                        }
                    }
                }
            }
            .show()
    }

    private fun showSearchMunicipioAutocompleteDialog() {
        val input = EditText(this).apply {
            hint = "Escribe localidad (ej. Madrid, París...)"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 15f
            setTextColor(Color.parseColor("#1A202C"))
            setHintTextColor(Color.parseColor("#A0AEC0"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F7FAFC"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#CBD5E0"))
            }
        }

        val statusTv = TextView(this).apply {
            text = "Escribe al menos 2 caracteres para ver alternativas"
            textSize = 12f
            setTextColor(Color.parseColor("#718096"))
            setPadding(dp(4), dp(8), dp(4), dp(4))
        }

        val resultsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val resultsScroll = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(260)
            ).apply { topMargin = dp(8) }
            addView(resultsContainer)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
            addView(input)
            addView(statusTv)
            addView(resultsScroll)
        }

        var searchJob: Job? = null
        var latestResults: List<GeoSearchResult> = emptyList()

        val dialog = AlertDialog.Builder(this)
            .setTitle("🔍 Buscar ubicación")
            .setView(container)
            .setPositiveButton("Seleccionar", null)
            .setNegativeButton("Cancelar", null)
            .create()

        fun renderSuggestions(list: List<GeoSearchResult>, queryUsed: String) {
            resultsContainer.removeAllViews()
            if (list.isEmpty()) {
                resultsScroll.visibility = View.GONE
                statusTv.visibility = View.VISIBLE
                statusTv.text = "No se encontraron ubicaciones para \"$queryUsed\""
                return
            }

            statusTv.visibility = View.GONE
            resultsScroll.visibility = View.VISIBLE

            for (item in list) {
                val subtitle = item.formattedSubtitle()
                val flag = countryCodeToFlag(item.countryCode)

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    background = GradientDrawable().apply {
                        setColor(if (item.isSpain) Color.parseColor("#EBF8FF") else Color.parseColor("#F7FAFC"))
                        cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), if (item.isSpain) Color.parseColor("#BEE3F8") else Color.parseColor("#E2E8F0"))
                    }
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        searchJob?.cancel()
                        dialog.dismiss()
                        selectResolvedGeoLocation(item)
                    }
                }

                val tvName = TextView(this).apply {
                    text = "$flag ${item.name}"
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#2B6CB0"))
                }
                row.addView(tvName)

                if (subtitle.isNotEmpty()) {
                    val tvSub = TextView(this).apply {
                        text = subtitle
                        textSize = 12f
                        setTextColor(Color.parseColor("#4A5568"))
                        setPadding(0, dp(2), 0, 0)
                    }
                    row.addView(tvSub)
                }

                resultsContainer.addView(row)
            }
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchJob?.cancel()
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 2) {
                    latestResults = emptyList()
                    resultsContainer.removeAllViews()
                    resultsScroll.visibility = View.GONE
                    statusTv.visibility = View.VISIBLE
                    statusTv.text = "Escribe al menos 2 caracteres para ver alternativas"
                    return
                }

                searchJob = CoroutineScope(Dispatchers.Main).launch {
                    delay(300)
                    if (!isActive || !dialog.isShowing) return@launch
                    statusTv.visibility = View.VISIBLE
                    statusTv.text = "Buscando \"$q\"..."
                    val fetched = withContext(Dispatchers.IO) { fetchGeoSearchSuggestions(q) }
                    if (!isActive || !dialog.isShowing) return@launch
                    latestResults = fetched
                    renderSuggestions(fetched, q)
                }
            }
        })

        fun confirmFirstOrSearch() {
            val query = input.text.toString().trim()
            if (query.isEmpty()) return
            searchJob?.cancel()
            dialog.dismiss()
            if (latestResults.isNotEmpty()) {
                selectResolvedGeoLocation(latestResults.first())
            } else {
                searchAndSelectTown(query)
            }
        }

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                confirmFirstOrSearch()
                true
            } else {
                false
            }
        }

        dialog.setOnShowListener {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener { confirmFirstOrSearch() }
        }

        dialog.setOnDismissListener {
            searchJob?.cancel()
        }

        dialog.show()
    }

    private fun showAemetMapsDialog() {
        if (isFinishing || isDestroyed) return
        try {
            val dialog = android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)

            val rootLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#F7FAFC"))
            }

            // Barra superior del mapa
            val headerBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setBackgroundColor(Color.parseColor("#2B6CB0"))
            }

            val tvTitle = TextView(this).apply {
                text = "🗺️ Mapas de la AEMET"
                textSize = 17f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val webView = android.webkit.WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.setGeolocationEnabled(true)
                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String,
                        callback: android.webkit.GeolocationPermissions.Callback
                    ) {
                        callback.invoke(origin, true, false)
                    }
                }
                webViewClient = android.webkit.WebViewClient()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val btnClose = TextView(this).apply {
                text = "✕ Cerrar"
                textSize = 14f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2C5282"))
                    cornerRadius = dp(8).toFloat()
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    try {
                        webView.destroy()
                    } catch (_: Exception) {}
                    try {
                        dialog.dismiss()
                    } catch (_: Exception) {}
                }
            }

            headerBar.addView(tvTitle)
            headerBar.addView(btnClose)
            rootLayout.addView(headerBar)

            // Barra de Pestañas de Mapas con scroll horizontal
            val tabsScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setBackgroundColor(Color.parseColor("#EDF2F7"))
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }

            val tabsLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            data class MapTab(val label: String, val url: String)
            val mapTabs = listOf(
                MapTab("⚠️ Avisos", "https://www.aemet.es/es/eltiempo/prediccion/avisos"),
                MapTab("🌧️ Radar Lluvia", "https://www.aemet.es/es/eltiempo/observacion/radar"),
                MapTab("🏖️ Playas", "https://www.aemet.es/es/eltiempo/prediccion/playas"),
                MapTab("🛰️ Satélite Meteosat", "https://www.aemet.es/es/eltiempo/observacion/satelite"),
                MapTab("🌡️ Temperaturas y Municipios", "https://www.aemet.es/es/eltiempo/prediccion/municipios"),
                MapTab("🔥 Incendios", "https://www.aemet.es/es/eltiempo/prediccion/incendios"),
                MapTab("⚡ Rayos y Tormentas", "https://www.aemet.es/es/eltiempo/observacion/rayos"),
                MapTab("🌋 Terremotos (IGN)", EarthquakeHelper.IGN_EARTHQUAKES_URL)
            )

            var selectedTabBtn: TextView? = null

            mapTabs.forEachIndexed { index, tab ->
                val btnTab = TextView(this).apply {
                    text = tab.label
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    minHeight = dp(36)
                    setPadding(dp(12), dp(6), dp(12), dp(6))

                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, dp(6), 0) }
                    layoutParams = lp

                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        selectedTabBtn?.apply {
                            setTextColor(Color.parseColor("#2D3748"))
                            background = GradientDrawable().apply {
                                setColor(Color.parseColor("#E2E8F0"))
                                cornerRadius = dp(8).toFloat()
                            }
                        }
                        selectedTabBtn = this
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#3182CE"))
                            cornerRadius = dp(8).toFloat()
                        }

                        try {
                            webView.loadUrl(tab.url)
                        } catch (_: Exception) {}
                    }
                }

                if (index == 0) {
                    selectedTabBtn = btnTab
                    btnTab.setTextColor(Color.WHITE)
                    btnTab.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#3182CE"))
                        cornerRadius = dp(8).toFloat()
                    }
                    try {
                        webView.loadUrl(tab.url)
                    } catch (_: Exception) {}
                } else {
                    btnTab.setTextColor(Color.parseColor("#2D3748"))
                    btnTab.background = GradientDrawable().apply {
                        setColor(Color.parseColor("#E2E8F0"))
                        cornerRadius = dp(8).toFloat()
                    }
                }

                tabsLayout.addView(btnTab)
            }

            tabsScroll.addView(tabsLayout)
            rootLayout.addView(tabsScroll)
            rootLayout.addView(webView)

            dialog.setContentView(rootLayout)
            dialog.show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun showHelpManualDialog() {
        val container = ScrollView(this).apply {
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }

        val htmlText = """
            <h3>📖 MANUAL Y GUÍA DE USO</h3>
            <p><b>Minimal Weather Widget</b> combina previsión meteorológica de 7 días, avisos oficiales de AEMET, embalses, astronomía lunar, notificaciones inteligentes y un widget 4×2 altamente personalizable.</p>

            <hr/>

            <h4 style="color:#2B6CB0;">1. 📍 UBICACIÓN, FAVORITOS Y ACTUALIZACIÓN</h4>
            <ul>
              <li><b>GPS (📍) y Búsqueda</b>: Detecta tu ubicación automáticamente o busca cualquier municipio de España o ciudad del mundo.</li>
              <li><b>Favoritos (☆ / ★)</b>: Guarda tus municipios habituales para cambiar entre ellos al instante.</li>
              <li><b>Desliza hacia abajo o pulsa 🔄</b>: Fuerza una descarga inmediata. En uso normal se respeta una caché eficiente de 1 hora.</li>
            </ul>

            <h4 style="color:#2B6CB0;">2. 📱 WIDGET 4×2 PERSONALIZABLE</h4>
            <ul>
              <li><b>7 Días con scroll vertical</b>: 4 columnas por fila (días 1–4 y, deslizando, días 5–7).</li>
              <li><b>Toque en un día</b>: Abre la app desplazada directamente al detalle horario de ese día.</li>
              <li><b>Toque en la hora (HH:mm)</b>: Refresca el widget al instante desde la pantalla de inicio.</li>
              <li><b>Filas de cada día</b>: 1) Viento con dirección y rachas opcionales, 2) Temperatura máxima/mínima, 3) Lluvia acumulada, 4) Personalizable entre <b>Solo UV</b>, <b>Solo horas de deporte</b> o <b>Ambos</b> (<span style="color:#E53E3E;"><b>U</b></span> rojo + <span style="color:#2F855A;"><b>h</b></span> verde).</li>
              <li><b>Tema y opacidad</b>: Elige Claro, Oscuro o Automático del sistema y ajusta la transparencia del fondo (0%–100%) en ⚙️ Ajustes.</li>
            </ul>

            <h4 style="color:#2B6CB0;">3. 📈 GRÁFICO 24H Y BARRA RÁPIDA DE 7 DÍAS</h4>
            <ul>
              <li><b>Barra de 7 días</b>: Pulsa cualquier día en la barra superior para saltar al instante a su previsión por horas.</li>
              <li><b>Gráfico Próximas 24h</b>: Muestra de un vistazo la curva de temperatura y las barras de lluvia (puedes plegarlo pulsando su título).</li>
            </ul>

            <h4 style="color:#2B6CB0;">4. 🏃 DEPORTE AL AIRE LIBRE Y 📷 ASTRONOMÍA</h4>
            <ul>
              <li><b>Semáforo deportivo (🏃)</b>: Evalúa cada hora diurna según tus umbrales personales de temperatura, viento, lluvia y UV.</li>
              <li><b>Cámara lunar (📷)</b>: Marca noches óptimas para fotografiar la Luna según tu ventana configurable (horas antes y después del amanecer y del atardecer en ⚙️ Ajustes). Pulsa un evento lunar para ver acimut, elevación y crepúsculos.</li>
            </ul>

            <h4 style="color:#2B6CB0;">5. ⚙️ AJUSTES, AVISOS Y TERREMOTOS</h4>
            <ul>
              <li><b>🌋 Terremotos</b>: Tarjeta plegable con sismos recientes (<b>Cercanos</b>, <b>España</b> y <b>Mundo</b> vía EMSC/USGS + acceso al portal del IGN). Incluye avisos configurables (magnitud mínima y radio) y un <b>indicador discreto 🌋 en el widget</b> que solo aparece si hay un sismo cercano en las últimas 24 h.</li>
              <li><b>Lluvia inminente</b>: Avisa si va a llover en las próximas 1–2 horas reutilizando la caché sin gastar batería extra.</li>
              <li><b>Avisos para mañana</b>: Configura tus umbrales (lluvia, viento, temperaturas, avisos AEMET, ventana lunar) y elige la <b>hora exacta</b> del resumen diario.</li>
              <li><b>Horario de silencio nocturno</b>: Evita notificaciones mientras duermes (por defecto de 23:00 a 08:00, configurable; los sismos fuertes ≥ 5.0 avisan siempre).</li>
            </ul>
        """.trimIndent()

        val content = TextView(this).apply {
            text = android.text.Html.fromHtml(htmlText, android.text.Html.FROM_HTML_MODE_LEGACY)
            textSize = 13.5f
            setTextColor(Color.parseColor("#2D3748"))
            setLineSpacing(dp(2).toFloat(), 1.05f)
        }

        container.addView(content)

        AlertDialog.Builder(this)
            .setTitle("📖 Manual y Guía de Uso")
            .setView(container)
            .setPositiveButton("Entendido", null)
            .show()
    }

    private fun selectResolvedGeoLocation(result: GeoSearchResult) {
        getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("manual_location", true)
            .commit()
        LocationUpdateReceiver.stopLocationUpdates(this)
        WeatherWidgetProvider.syncHeaderFromApp(this, result.name, "--", 0, "--")

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val code = if (result.isSpain) {
                    WeatherWidgetProvider.findAemetMunicipioCode(this@MainActivity, result.name)
                } else {
                    ""
                }

                withContext(Dispatchers.Main) {
                    try {
                        val newTown = WeatherWidgetProvider.KnownTown(result.name, code, result.lat, result.lon)
                        WeatherWidgetProvider.saveRecentTown(this@MainActivity, newTown)

                        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                        prefs.edit()
                            .putBoolean("manual_location", true)
                            .putString("city", result.name)
                            .putString("code", code)
                            .putFloat("lat", result.lat.toFloat())
                            .putFloat("lon", result.lon.toFloat())
                            .putLong("last_fetch_time", 0L)
                            .putLong("last_hourly_fetch_time", 0L)
                            .remove("cached_hourly_json")
                            .remove("cached_hourly_date")
                            .commit()

                        WeatherWidgetProvider.syncHeaderFromApp(this@MainActivity, result.name, "--", 0, "--")
                        checkCacheAndLoadData(forceRefresh = true)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun searchAndSelectTown(query: String) {
        val immediateName = query.trim().replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("manual_location", true)
            .commit()
        LocationUpdateReceiver.stopLocationUpdates(this)
        WeatherWidgetProvider.syncHeaderFromApp(this, immediateName, "--", 0, "--")

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val suggestions = fetchGeoSearchSuggestions(query)
                val best = suggestions.firstOrNull()
                if (best != null) {
                    withContext(Dispatchers.Main) {
                        selectResolvedGeoLocation(best)
                    }
                    return@launch
                }

                val code = WeatherWidgetProvider.findAemetMunicipioCode(this@MainActivity, query)
                val lat = 36.4194
                val lon = -6.1494

                withContext(Dispatchers.Main) {
                    try {
                        val newTown = WeatherWidgetProvider.KnownTown(immediateName, code, lat, lon)
                        WeatherWidgetProvider.saveRecentTown(this@MainActivity, newTown)

                        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                        prefs.edit()
                            .putBoolean("manual_location", true)
                            .putString("city", immediateName)
                            .putString("code", if (code.isNotBlank()) code else "11023")
                            .putFloat("lat", lat.toFloat())
                            .putFloat("lon", lon.toFloat())
                            .putLong("last_fetch_time", 0L)
                            .putLong("last_hourly_fetch_time", 0L)
                            .remove("cached_hourly_json")
                            .remove("cached_hourly_date")
                            .commit()

                        WeatherWidgetProvider.syncHeaderFromApp(this@MainActivity, immediateName, "--", 0, "--")
                        checkCacheAndLoadData(forceRefresh = true)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun notifyWidgetsUpdate() {
        try {
            val manager = AppWidgetManager.getInstance(this)

            // Actualizar widget oscuro con su propio ID
            val darkIds = manager.getAppWidgetIds(ComponentName(this, WeatherWidgetProvider::class.java))
            if (darkIds.isNotEmpty()) {
                val darkIntent = Intent(this, WeatherWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, darkIds)
                }
                sendBroadcast(darkIntent)
            }

            // Actualizar widget claro con su propio ID
            val lightIds = manager.getAppWidgetIds(ComponentName(this, LightWeatherWidgetProvider::class.java))
            if (lightIds.isNotEmpty()) {
                val lightIntent = Intent(this, LightWeatherWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, lightIds)
                }
                sendBroadcast(lightIntent)
            }


        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkCacheAndLoadData(forceRefresh: Boolean) {
        // Una carga normal se ignora si ya hay otra en curso; una forzada siempre se ejecuta
        if (!forceRefresh && isLoading) return
        isLoading = true

        if (::btnRefreshSticky.isInitialized && forceRefresh) {
            btnRefreshSticky.post {
                btnRefreshSticky.text = "⏳ Actualizando..."
                btnRefreshSticky.isEnabled = false
                btnRefreshSticky.alpha = 0.7f
            }
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()

                val lastHourlyFetch = prefs.getLong("last_hourly_fetch_time", 0L)
                val savedHourlyVersion = prefs.getInt("hourly_cache_version", 1)
                val savedHourlyDate = prefs.getString("cached_hourly_date", "")
                val currentDateStr = LocalDate.now().toString()
                val isSameDay = (savedHourlyDate == currentDateStr)
                val currentHourlyVersion = 13
                val isHourlyCacheValid = !forceRefresh && isSameDay && (savedHourlyVersion == currentHourlyVersion) && (now - lastHourlyFetch) in 0L until CACHE_MILLIS

                val isManual = try { prefs.getBoolean("manual_location", false) } catch (_: Exception) { false }

                // En modo GPS usa lastLocation primero (sin despertar radio) salvo que se fuerce refresco manual
                val locData = if (!isManual) {
                    WeatherWidgetProvider.resolveLocationAndMunicipio(this@MainActivity, forceFreshLocation = forceRefresh)
                } else {
                    WeatherWidgetProvider.LocationData(
                        lat = prefs.getFloat("lat", 36.4578f).toDouble(),
                        lon = prefs.getFloat("lon", -5.9272f).toDouble(),
                        cityName = prefs.getString("city", "Medina Sidonia") ?: "Medina Sidonia",
                        municipioCode = prefs.getString("code", "11023") ?: "11023"
                    )
                }
                val city = locData.cityName
                currentCityName = city
                val code = locData.municipioCode
                val lat = locData.lat
                val lon = locData.lon

                val cachedHourlyCity = prefs.getString("cached_hourly_city", "") ?: ""
                val cachedHourlyLat = prefs.getFloat("cached_hourly_lat", 0f).toDouble()
                val cachedHourlyLon = prefs.getFloat("cached_hourly_lon", 0f).toDouble()
                val movedFar = cachedHourlyLat != 0.0 && cachedHourlyLon != 0.0 &&
                        WeatherWidgetProvider.distanceKm(cachedHourlyLat, cachedHourlyLon, lat, lon) >= 3.0
                val locationChanged = (cachedHourlyCity.isNotBlank() && !cachedHourlyCity.equals(city, ignoreCase = true)) || movedFar

                val effectiveHourlyCacheValid = isHourlyCacheValid && !locationChanged

                var itemsList = emptyList<TimelineItem>()
                var sourceUsed = prefs.getString("cached_hourly_source", "Fuente: Open-Meteo") ?: "Fuente: Open-Meteo"
                var updateTimeStr = prefs.getString("cached_update_time_str", "--:--") ?: "--:--"
                var fetchedDaysForSummary: List<WeatherWidgetProvider.DayForecast> = emptyList()
                var didFreshDownload = false

                if (!isSameDay || locationChanged) {
                    prefs.edit()
                        .remove("cached_hourly_json")
                        .remove("cached_hourly_date")
                        .putLong("last_hourly_fetch_time", 0L)
                        .apply()
                } else if (effectiveHourlyCacheValid) {
                    itemsList = loadHourlyCache(prefs)
                }

                if (itemsList.isEmpty()) {
                    // Una sola petición a Open-Meteo sirve tanto para la vista horaria como para los 7 días y el widget
                    val openMeteoData = WeatherWidgetProvider.fetchOpenMeteoDetailed(
                        lat = lat,
                        lon = lon,
                        days = 7,
                        context = this@MainActivity
                    )
                    itemsList = fetchOpenMeteoHourlyWithSunMoonAndTides(lat, lon, preloadedJson = openMeteoData.rawJson)
                    fetchedDaysForSummary = openMeteoData.days
                    sourceUsed = "Fuente: Open-Meteo"

                    if (itemsList.isNotEmpty()) {
                        didFreshDownload = true
                        updateTimeStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
                        saveHourlyCache(prefs, itemsList, sourceUsed, updateTimeStr, now, currentHourlyVersion)
                        prefs.edit()
                            .putString("cached_hourly_city", city)
                            .putFloat("cached_hourly_lat", lat.toFloat())
                            .putFloat("cached_hourly_lon", lon.toFloat())
                            .apply()

                        if (openMeteoData.days.isNotEmpty()) {
                            WeatherWidgetProvider.saveWidgetDaysCache(
                                context = this@MainActivity,
                                locInfo = locData,
                                openMeteoData = openMeteoData,
                                currentTime = now,
                                updateTimeStr = updateTimeStr,
                                invalidateHourlyOnMove = false
                            )
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            android.widget.Toast.makeText(this@MainActivity, "⚠️ Error al conectar con Open-Meteo. Mostrando datos previos.", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }

                val filteredItemsList = filterFutureTimelineItems(itemsList)
                val dailySummaries = when {
                    fetchedDaysForSummary.isNotEmpty() -> build7DaySummariesFromDays(fetchedDaysForSummary)
                    WeatherWidgetProvider.isWidgetCacheFreshFor(this@MainActivity, city) -> {
                        build7DaySummariesFromDays(Weather7DaysWidgetService.loadDaysFromPrefs(this@MainActivity))
                    }
                    else -> {
                        val fallbackData = WeatherWidgetProvider.fetchOpenMeteoDetailed(lat, lon, days = 7, context = this@MainActivity)
                        if (fallbackData.days.isNotEmpty()) {
                            WeatherWidgetProvider.saveWidgetDaysCache(
                                context = this@MainActivity,
                                locInfo = locData,
                                openMeteoData = fallbackData,
                                currentTime = now,
                                updateTimeStr = updateTimeStr.takeIf { it != "--:--" }
                                    ?: LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                                invalidateHourlyOnMove = false
                            )
                            build7DaySummariesFromDays(fallbackData.days)
                        } else {
                            build7DaySummariesFromDays(Weather7DaysWidgetService.loadDaysFromPrefs(this@MainActivity))
                        }
                    }
                }

                // Evaluar avisos AEMET en Dispatchers.IO (con caché de 1 hora) en vez de en el hilo principal
                val aemetWarnings = WeatherNotificationHelper.fetchAemetMultiDayWarnings(
                    this@MainActivity, code, lat, lon, dailySummaries, forceRefresh = forceRefresh
                )

                val shouldRefreshWidget = didFreshDownload || locationChanged
                lastLoadedItems = filteredItemsList

                withContext(Dispatchers.Main) {
                    stickyTimeView.text = "Act.: $updateTimeStr"
                    renderTimeline(city, filteredItemsList, sourceUsed, aemetWarnings)
                    if (shouldRefreshWidget) {
                        // La caché del widget ya se acaba de guardar arriba; solo repinta sin volver a descargar
                        notifyWidgetsUpdate()
                    }
                }
            } finally {
                isLoading = false
                if (::btnRefreshSticky.isInitialized) {
                    btnRefreshSticky.post {
                        btnRefreshSticky.text = "🔄 Actualizar"
                        btnRefreshSticky.isEnabled = true
                        btnRefreshSticky.alpha = 1.0f
                    }
                }
                if (::swipeRefreshLayout.isInitialized) {
                    swipeRefreshLayout.post {
                        swipeRefreshLayout.isRefreshing = false
                    }
                }
            }
        }
    }

    private fun filterFutureTimelineItems(list: List<TimelineItem>): List<TimelineItem> {
        if (list.isEmpty()) return emptyList()
        val nowDate = LocalDate.now()
        val nowHour = LocalTime.now().hour
        val currentMinuteOfDay = nowHour * 60

        return list.filter { item ->
            val itemDate = try {
                if (item.itemDate.isNotBlank()) LocalDate.parse(item.itemDate) else null
            } catch (_: Exception) { null }

            if (itemDate != null && itemDate < nowDate) {
                return@filter false
            }

            if (item.dayLabel == "Hoy" || (itemDate != null && itemDate == nowDate)) {
                if (item.isAstroEvent) {
                    item.sortMinute >= currentMinuteOfDay
                } else {
                    val h = item.hour.toIntOrNull() ?: 0
                    h >= nowHour
                }
            } else {
                true
            }
        }
    }

    private fun saveHourlyCache(
        prefs: android.content.SharedPreferences,
        list: List<TimelineItem>,
        source: String,
        timeStr: String,
        timestamp: Long,
        version: Int
    ) {
        val arr = JSONArray()
        for (item in list) {
            val obj = JSONObject().apply {
                put("dayLabel", item.dayLabel)
                put("hour", item.hour)
                put("sortMinute", item.sortMinute)
                put("timeStr", item.timeStr)
                put("isAstroEvent", item.isAstroEvent)
                put("astroTitle", item.astroTitle)
                put("astroDetails", item.astroDetails)
                put("iconEmoji", item.iconEmoji)
                put("isGoodPhoto", item.isGoodPhoto)
                put("icon", item.icon)
                put("temp", item.temp)
                put("wind", item.wind)
                put("rainLiters", item.rainLiters)
                put("rainProb", item.rainProb)
                put("uv", item.uv)
                put("itemDate", item.itemDate)
            }
            arr.put(obj)
        }
        prefs.edit()
            .putInt("hourly_cache_version", version)
            .putString("cached_hourly_date", LocalDate.now().toString())
            .putString("cached_hourly_json", arr.toString())
            .putString("cached_hourly_source", source)
            .putString("cached_update_time_str", timeStr)
            .putLong("last_hourly_fetch_time", timestamp)
            .apply()
    }

    private fun loadHourlyCache(prefs: android.content.SharedPreferences): List<TimelineItem> {
        val jsonStr = prefs.getString("cached_hourly_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<TimelineItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    TimelineItem(
                        dayLabel = obj.optString("dayLabel"),
                        hour = obj.optString("hour"),
                        sortMinute = obj.optInt("sortMinute"),
                        timeStr = obj.optString("timeStr"),
                        isAstroEvent = obj.optBoolean("isAstroEvent"),
                        astroTitle = obj.optString("astroTitle"),
                        astroDetails = obj.optString("astroDetails"),
                        iconEmoji = obj.optString("iconEmoji"),
                        isGoodPhoto = obj.optBoolean("isGoodPhoto"),
                        icon = obj.optString("icon"),
                        temp = obj.optString("temp"),
                        wind = obj.optString("wind"),
                        rainLiters = obj.optString("rainLiters"),
                        uv = obj.optInt("uv", 0),
                        itemDate = obj.optString("itemDate", ""),
                        rainProb = obj.optInt("rainProb", -1)
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    data class DailySummary(
        val date: LocalDate,
        val dayName: String,
        val fullDayLabel: String,
        val icon: String,
        val windText: String,
        val windSpeedVal: Int,
        val maxTemp: String,
        val minTemp: String,
        val rainStr: String,
        val uvStart: String,
        val uvEnd: String
    )

    private fun build7DaySummariesFromDays(fetchedDays: List<WeatherWidgetProvider.DayForecast>): List<DailySummary> {
        val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")
        val list = mutableListOf<DailySummary>()
        val nowDate = LocalDate.now()

        for (i in 0 until minOf(7, fetchedDays.size)) {
            val d = fetchedDays[i]
            val date = nowDate.plusDays(i.toLong())
            val dayName = diasSemana[date.dayOfWeek.value % 7]
            val fullLabel = when (i) {
                0 -> "Hoy"
                1 -> "Mañana"
                else -> "${diasSemana[date.dayOfWeek.value % 7]} ${date.dayOfMonth}"
            }
            list.add(
                DailySummary(
                    date = date,
                    dayName = dayName,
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
            )
        }
        return list
    }

    private fun createSevenDayCard(d: DailySummary, warningLevel: String? = null): View {
        val isWeekend = d.date.dayOfWeek.value >= 6 || d.dayName == "S" || d.dayName == "D"

        val (bgColor, strokeColor, strokeWidthDp) = when (warningLevel?.uppercase()) {
            "ROJO" -> Triple(Color.parseColor("#FEE2E2"), Color.parseColor("#EF4444"), 2)
            "NARANJA" -> Triple(Color.parseColor("#FFEDD5"), Color.parseColor("#F97316"), 2)
            "AMARILLO" -> Triple(Color.parseColor("#FEF9C3"), Color.parseColor("#EAB308"), 2)
            else -> Triple(
                if (isWeekend) Color.parseColor("#EBF8FF") else Color.parseColor("#FFFFFF"),
                if (isWeekend) Color.parseColor("#BEE3F8") else Color.parseColor("#E2E8F0"),
                1
            )
        }

        val cardBg = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(strokeWidthDp), strokeColor)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = cardBg
            setPadding(dp(8), dp(10), dp(8), dp(10))
            val lp = LinearLayout.LayoutParams(dp(86), dp(112)).apply {
                setMargins(0, 0, dp(8), 0)
            }
            layoutParams = lp
            isClickable = true
            isFocusable = true
        }

        val tvDayIcon = TextView(this).apply {
            text = "${d.dayName} ${d.icon}"
            textSize = 15f
            setTextColor(Color.parseColor("#D69E2E"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
        }

        val isWindHigh = d.windSpeedVal >= 30
        val windColor = if (isWindHigh) Color.parseColor("#E53E3E") else Color.parseColor("#718096")
        val tvWind = TextView(this).apply {
            text = d.windText
            textSize = 11f
            setTextColor(windColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }

        val maxVal = d.maxTemp.toIntOrNull() ?: 0
        val minVal = d.minTemp.toIntOrNull() ?: 99
        val tempColor = when {
            maxVal >= 30 -> Color.parseColor("#E53E3E")
            minVal <= 10 -> Color.parseColor("#3182CE")
            else -> Color.parseColor("#1A202C")
        }

        val tvTemp = TextView(this).apply {
            text = "${d.maxTemp} / ${d.minTemp}"
            textSize = 13f
            setTextColor(tempColor)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
        }

        val rainUvRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(26))
        }

        val rainNumber = WeatherWidgetProvider.stripRainIcon(d.rainStr)
        if (rainNumber.isNotEmpty()) {
            val tvRain = TextView(this).apply {
                text = rainNumber
                textSize = 11f
                setTextColor(Color.parseColor("#3182CE"))
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(1)
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_umbrella_blue, 0, 0, 0)
            }
            rainUvRow.addView(tvRain)
        }

        if (d.uvStart.isNotEmpty()) {
            val uvLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                if (rainNumber.isNotEmpty()) setPadding(dp(3), 0, 0, 0)
            }
            val tvStart = TextView(this).apply {
                text = d.uvStart
                textSize = 9f
                setTextColor(Color.parseColor("#E53E3E"))
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
            }
            val tvEnd = TextView(this).apply {
                text = d.uvEnd
                textSize = 9f
                setTextColor(Color.parseColor("#E53E3E"))
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
            }
            uvLayout.addView(tvStart)
            uvLayout.addView(tvEnd)

            val tvSun = TextView(this).apply {
                text = "☀️"
                textSize = 9f
                includeFontPadding = false
            }
            val uvSunRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            uvSunRow.addView(uvLayout)
            uvSunRow.addView(tvSun)
            rainUvRow.addView(uvSunRow)
        }

        container.addView(tvDayIcon)
        container.addView(tvWind)
        container.addView(tvTemp)
        container.addView(rainUvRow)

        return container
    }

    private fun showLunarPhotoDetailSheet(date: LocalDate, city: String, lat: Double, lon: Double) {
        val moon = MainActivityHelper.calculateAccurateMoonData(date, lat, lon)
        val sun = MainActivityHelper.calculateSunTimesStatic(date, lat, lon)
        val zone = ZoneId.of("Europe/Madrid")
        val startOfDay = date.atStartOfDay(zone)

        val formatDay = date.format(DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM", Locale("es", "ES")))

        val riseDetailsStr = if (moon.riseTotalMins >= 0) {
            val zdtRise = startOfDay.plusMinutes(moon.riseTotalMins.toLong())
            val (alt, az) = MainActivityHelper.getMoonAltAz(zdtRise, lat, lon)
            val altSign = if (alt >= 0) "+${alt.roundToInt()}°" else "${alt.roundToInt()}°"
            val azDeg = if (az.isNaN()) moon.riseAzimuth else az.roundToInt()
            "${moon.riseTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: $altSign"
        } else {
            "No hay salida de la luna este día"
        }

        val setDetailsStr = if (moon.setTotalMins >= 0) {
            val zdtSet = startOfDay.plusMinutes(moon.setTotalMins.toLong())
            val (alt, az) = MainActivityHelper.getMoonAltAz(zdtSet, lat, lon)
            val altSign = if (alt >= 0) "+${alt.roundToInt()}°" else "${alt.roundToInt()}°"
            val azDeg = if (az.isNaN()) 270 else az.roundToInt()
            "${moon.setTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: $altSign"
        } else {
            "No hay puesta de la luna este día"
        }

        val sunsetMins = sun.sunsetTotalMins
        val sunriseMins = sun.sunriseTotalMins

        val civilDuskMins = (sunsetMins + 30) % 1440
        val nauticalDuskMins = (sunsetMins + 60) % 1440
        val civilDawnMins = (sunriseMins - 30 + 1440) % 1440
        val nauticalDawnMins = (sunriseMins - 60 + 1440) % 1440

        fun fmtMins(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60 % 24, m % 60)

        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFFFF"))
                cornerRadii = floatArrayOf(
                    dp(20).toFloat(), dp(20).toFloat(),
                    dp(20).toFloat(), dp(20).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
        }

        val handle = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CBD5E0"))
                cornerRadius = dp(3).toFloat()
            }
            val lp = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, 0, 0, dp(14))
            }
            layoutParams = lp
        }
        container.addView(handle)

        val tvHeaderTitle = TextView(this).apply {
            text = "📷 Detalle Fotografía Lunar — $city"
            textSize = 17f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
        }
        val tvHeaderSub = TextView(this).apply {
            text = formatDay.replaceFirstChar { it.uppercase() }
            textSize = 13f
            setTextColor(Color.parseColor("#718096"))
            setPadding(0, dp(2), 0, dp(12))
        }
        container.addView(tvHeaderTitle)
        container.addView(tvHeaderSub)

        val phaseCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F0FFF4"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#A3E635"))
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, dp(10))
            }
            layoutParams = lp
        }
        val tvPhaseEmoji = TextView(this).apply {
            text = moon.phaseEmoji
            textSize = 32f
            setPadding(0, 0, dp(12), 0)
        }
        val tvPhaseText = TextView(this).apply {
            text = "${moon.phaseName} — ${moon.illumination}% Iluminada"
            textSize = 15f
            setTextColor(Color.parseColor("#276749"))
            typeface = Typeface.DEFAULT_BOLD
        }
        phaseCard.addView(tvPhaseEmoji)
        phaseCard.addView(tvPhaseText)
        container.addView(phaseCard)

        fun addDetailRow(icon: String, title: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val tvTitle = TextView(this).apply {
                text = "$icon $title"
                textSize = 13.5f
                setTextColor(Color.parseColor("#1A202C"))
                typeface = Typeface.DEFAULT_BOLD
            }
            val tvVal = TextView(this).apply {
                text = value
                textSize = 13f
                setTextColor(Color.parseColor("#4A5568"))
                setPadding(dp(22), dp(2), 0, 0)
            }
            row.addView(tvTitle)
            row.addView(tvVal)
            container.addView(row)
        }

        addDetailRow("🌅", "Salida de la Luna (Moonrise)", riseDetailsStr)
        addDetailRow("🌇", "Puesta de la Luna (Moonset)", setDetailsStr)

        val tvTwilightHeader = TextView(this).apply {
            text = "✨ Ventanas Óptimas de Luz Ambiente (Crepúsculos)"
            textSize = 14f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(10), 0, dp(4))
        }
        container.addView(tvTwilightHeader)

        addDetailRow("🌆", "Atardecer — Crepúsculo Civil / Náutico", "${fmtMins(civilDuskMins)} (Civil)  •  ${fmtMins(nauticalDuskMins)} (Náutico)")
        addDetailRow("🌄", "Amanecer — Crepúsculo Civil / Náutico", "${fmtMins(civilDawnMins)} (Civil)  •  ${fmtMins(nauticalDawnMins)} (Náutico)")

        dialog.setContentView(container)
        dialog.window?.let { w ->
            w.setLayout(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            w.setGravity(Gravity.BOTTOM)
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        dialog.show()
    }

    private fun azimuthToCardinal(az: Int): String {
        val directions = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSO", "SO", "OSO", "O", "ONO", "NO", "NNO")
        val index = (Math.round((az % 360) / 22.5)).toInt() % 16
        val cleanIdx = if (index < 0) index + 16 else index
        return "$az° ${directions[cleanIdx]}"
    }

    private fun getStickyScrollOffset(): Int {
        val measured = if (::stickyContainer.isInitialized && stickyContainer.height > 0) {
            stickyContainer.height
        } else {
            dp(168)
        }
        return measured + dp(4)
    }

    private fun scrollToDayIndex(index: Int) {
        if (index !in dayHeadersInfo.indices) return
        val targetY = maxOf(0, dayHeadersInfo[index].topY - getStickyScrollOffset())
        pendingScrollDayIndex = -1
        pendingScrollToTop = false
        scrollView.post {
            scrollView.smoothScrollTo(0, targetY)
            updateDayNavHighlight(index)
        }
    }

    private fun scrollToDayHeader(targetDayLabel: String) {
        for (i in 0 until contentLayout.childCount) {
            val child = contentLayout.getChildAt(i)
            val tag = child.tag as? String
            if (tag != null && tag.startsWith("DAY_HEADER_")) {
                val dayName = tag.removePrefix("DAY_HEADER_")
                if (dayName.contains(targetDayLabel, ignoreCase = true) || targetDayLabel.contains(dayName, ignoreCase = true)) {
                    scrollView.post {
                        scrollView.smoothScrollTo(0, maxOf(0, child.top - getStickyScrollOffset()))
                    }
                    break
                }
            }
        }
    }

    private fun createAemetWarningsCard(warnings: List<WeatherNotificationHelper.AemetDayWarning>): View {
        val paddingPx = dp(14)
        val hasWarnings = warnings.isNotEmpty()

        val cardBgColor = if (hasWarnings) "#FFF5F5" else "#F0FFF4"
        val cardStrokeColor = if (hasWarnings) "#FEB2B2" else "#C6F6D5"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        if (!hasWarnings) {
            val tvSub = TextView(this).apply {
                text = "🟢 Sin avisos meteorológicos adversos"
                textSize = 14f
                setTextColor(Color.parseColor("#276749"))
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, dp(4))
            }
            val tvDesc = TextView(this).apply {
                text = "No hay avisos amarillos, naranjas o rojos activos para esta ubicación en la predicción oficial AEMET."
                textSize = 13f
                setTextColor(Color.parseColor("#4A5568"))
            }
            container.addView(tvSub)
            container.addView(tvDesc)
        } else {
            for (w in warnings) {
                val itemLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(4), 0, dp(4))
                }
                val tvTitle = TextView(this).apply {
                    text = "${w.levelEmoji} ${w.dayLabel} - Aviso ${w.levelColor}"
                    textSize = 13.5f
                    val textColor = when (w.levelColor) {
                        "ROJO" -> "#E53E3E"
                        "NARANJA" -> "#DD6B20"
                        else -> "#D69E2E"
                    }
                    setTextColor(Color.parseColor(textColor))
                    typeface = Typeface.DEFAULT_BOLD
                }
                val tvDesc = TextView(this).apply {
                    text = w.description
                    textSize = 13f
                    setTextColor(Color.parseColor("#2D3748"))
                }
                itemLayout.addView(tvTitle)
                itemLayout.addView(tvDesc)
                container.addView(itemLayout)
            }
        }

        return container
    }

    private data class OutdoorRating(
        val label: String,
        val color: String,
        val bg: String,
        val border: String
    )

    private fun parseTempInt(tempStr: String): Int {
        val digits = tempStr.replace("°C", "").replace("°", "").trim()
        return digits.toIntOrNull() ?: 20
    }

    private fun parseWindInt(windStr: String): Int {
        val match = Regex("""(\d+)""").find(windStr)
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 10
    }

    private fun parseRainDouble(rainStr: String): Double {
        val clean = rainStr.replace("mm", "").replace("l/m²", "").replace("l", "").trim()
        return clean.toDoubleOrNull() ?: 0.0
    }

    private fun calculateOutdoorItemScore(item: TimelineItem): Double {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)

        val optMinT = prefs.getInt("outdoor_temp_opt_min", 10)
        val optMaxT = prefs.getInt("outdoor_temp_opt_max", 24)
        val redMinT = prefs.getInt("outdoor_temp_red_min", 4)
        val redMaxT = prefs.getInt("outdoor_temp_red_max", 31)

        val rainOptMax = prefs.getFloat("outdoor_rain_opt_max", 0.0f).toDouble()
        val rainRedMax = prefs.getFloat("outdoor_rain_red_max", 1.5f).toDouble()

        val windOptMax = prefs.getInt("outdoor_wind_opt_max", 25)
        val windRedMax = prefs.getInt("outdoor_wind_red_max", 40)

        val uvOptMax = prefs.getInt("outdoor_uv_opt_max", 5)
        val uvRedMax = prefs.getInt("outdoor_uv_red_max", 8)

        val t = parseTempInt(item.temp)
        val w = parseWindInt(item.wind)
        val r = parseRainDouble(item.rainLiters)
        val uv = item.uv

        val tempLevel = when {
            t in optMinT..optMaxT -> 2
            t in redMinT..<optMinT || t in (optMaxT + 1)..redMaxT -> 1
            else -> 0
        }

        val rainLevel = when {
            r <= rainOptMax -> 2
            r <= rainRedMax -> 1
            else -> 0
        }

        val windLevel = when {
            w <= windOptMax -> 2
            w <= windRedMax -> 1
            else -> 0
        }

        val uvLevel = when {
            uv <= uvOptMax -> 2
            uv < uvRedMax -> 1
            else -> 0
        }

        val levels = listOf(tempLevel, rainLevel, windLevel, uvLevel)

        return when {
            levels.contains(0) -> {
                val redCount = levels.count { it == 0 }
                (35.0 - (redCount - 1) * 10.0).coerceAtLeast(10.0)
            }
            levels.contains(1) -> {
                val yellowCount = levels.count { it == 1 }
                (55.0 - (yellowCount - 1) * 5.0).coerceAtLeast(40.0)
            }
            else -> 95.0
        }
    }

    private fun createOutdoorSportsCard(list: List<TimelineItem>): View {
        val paddingPx = dp(14)

        val validItems = list.filter { !it.isAstroEvent }
        if (validItems.isEmpty()) {
            return View(this)
        }

        val dayGroupsMap = mutableMapOf<String, MutableList<TimelineItem>>()
        for (item in validItems) {
            val groupKey = item.dayLabel.ifEmpty { "Previsión" }
            dayGroupsMap.getOrPut(groupKey) { mutableListOf() }.add(item)
        }

        val fourDaysList = dayGroupsMap.entries.take(4)

        val firstDayItems = fourDaysList.firstOrNull()?.value ?: emptyList()
        val firstDayTimeItems = firstDayItems.filter { item ->
            val h = item.hour.split(":").firstOrNull()?.toIntOrNull() ?: 12
            h in 7..21
        }.ifEmpty { firstDayItems }

        val firstScores = firstDayTimeItems.map { calculateOutdoorItemScore(it) }
        val overallScore = if (firstScores.isNotEmpty()) firstScores.average().toInt() else 75

        val overallRating = when {
            overallScore >= 80 -> OutdoorRating("Excelente 🟢", "#2E7D32", "#E8F5E9", "#A5D6A7")
            overallScore >= 40 -> OutdoorRating("Moderado 🟡", "#F57F17", "#FFFDE7", "#FFF59D")
            else -> OutdoorRating("Poco Favorable 🔴", "#C62828", "#FFEBEE", "#EF9A9A")
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        for ((dayName, items) in fourDaysList) {
            val daytime = items.filter { item ->
                val hourInt = item.hour.split(":").firstOrNull()?.toIntOrNull() ?: 12
                hourInt in 7..21
            }.ifEmpty { items }

            val totalCount = daytime.size
            var redHours = 0
            var yellowHours = 0
            var greenHours = 0

            for (item in daytime) {
                val itemScore = calculateOutdoorItemScore(item)
                when {
                    itemScore >= 80.0 -> greenHours++
                    itemScore >= 40.0 -> yellowHours++
                    else -> redHours++
                }
            }

            val dayRating = when {
                redHours >= 3 -> OutdoorRating("Poco Favorable 🔴", "#C62828", "#FFEBEE", "#EF9A9A")
                yellowHours >= 3 -> OutdoorRating("Moderado 🟡", "#F57F17", "#FFFDE7", "#FFF59D")
                greenHours == totalCount && totalCount > 0 -> OutdoorRating("Excelente 🟢", "#2E7D32", "#E8F5E9", "#A5D6A7")
                redHours > 0 || yellowHours > 0 -> OutdoorRating("Moderado 🟡", "#F57F17", "#FFFDE7", "#FFF59D")
                else -> OutdoorRating("Excelente 🟢", "#2E7D32", "#E8F5E9", "#A5D6A7")
            }

            val dayAvgScore = if (daytime.isNotEmpty()) daytime.map { calculateOutdoorItemScore(it) }.average().toInt() else 75

            val dayRowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }

            val tvDayLabel = TextView(this).apply {
                text = "• $dayName"
                textSize = 14f
                setTextColor(Color.parseColor("#2D3748"))
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }

            val tvDayBadge = TextView(this).apply {
                text = "$dayAvgScore% • ${dayRating.label}"
                textSize = 13f
                setTextColor(Color.parseColor(dayRating.color))
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.parseColor(dayRating.border))
                }
                setPadding(dp(10), dp(5), dp(10), dp(5))
            }

            dayRowLayout.addView(tvDayLabel)
            dayRowLayout.addView(tvDayBadge)
            container.addView(dayRowLayout)
        }

        val tips = mutableListOf<String>()
        val maxUv = firstDayTimeItems.maxOfOrNull { it.uv } ?: 0
        val maxWind = firstDayTimeItems.maxOfOrNull { parseWindInt(it.wind) } ?: 0
        val totalRain = firstDayTimeItems.sumOf { parseRainDouble(it.rainLiters) }
        val minTemp = firstDayTimeItems.minOfOrNull { parseTempInt(it.temp) } ?: 20
        val maxTemp = firstDayTimeItems.maxOfOrNull { parseTempInt(it.temp) } ?: 20

        if (maxUv >= 6) tips.add("🧴 Protección solar (UV $maxUv)")
        if (maxWind >= 25) tips.add("💨 Cortavientos ($maxWind km/h)")
        if (totalRain > 0) tips.add("🌧️ Ropa impermeable")
        if (minTemp < 12) tips.add("🧥 Ropa térmica / capas")
        if (maxTemp > 28) tips.add("💧 Hidratación alta")

        if (tips.isNotEmpty()) {
            val tvTips = TextView(this).apply {
                text = "💡 Consejos: ${tips.joinToString(" • ")}"
                textSize = 12.5f
                setTextColor(Color.parseColor("#4A5568"))
                setPadding(0, dp(8), 0, dp(2))
            }
            container.addView(tvTips)
        }

        return container
    }

    private fun openWebVersion() {
        try {
            val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val publicUrl = prefs.getString("cfg_public_url", null) ?: "https://j79mgo-sys.github.io/MinimalWeatherWidget/"
            val webView = android.webkit.WebView(this).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = true
                settings.setGeolocationEnabled(true)
                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String,
                        callback: android.webkit.GeolocationPermissions.Callback
                    ) {
                        callback.invoke(origin, true, false)
                    }
                }
                webViewClient = android.webkit.WebViewClient()
                loadUrl(publicUrl)
            }

            val topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.parseColor("#2B6CB0"))
                setPadding(dp(10), dp(4), dp(10), dp(4))
                gravity = Gravity.CENTER_VERTICAL
            }

            val titleTv = TextView(this).apply {
                text = "🌐 Web"
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }

            val btnShare = TextView(this).apply {
                text = "🔗 Compartir"
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }

            val btnClose = TextView(this).apply {
                text = "❌ Cerrar"
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }

            topBar.addView(titleTv)
            topBar.addView(btnShare)
            topBar.addView(btnClose)

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(topBar)
                addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
            }

            val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            dialog.setContentView(container)

            btnShare.setOnClickListener {
                val currentUrl = prefs.getString("cfg_public_url", null) ?: publicUrl
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Minimal Weather Widget Web")
                    putExtra(Intent.EXTRA_TEXT, "Consulta el tiempo en directo en nuestra versión web: $currentUrl")
                }
                startActivity(Intent.createChooser(shareIntent, "Compartir Versión Web"))
            }

            btnClose.setOnClickListener {
                dialog.dismiss()
            }

            dialog.show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Error al abrir la versión web", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun showOutdoorSportsSettingsDialog() {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)

        val currentOptMinT = prefs.getInt("outdoor_temp_opt_min", 10)
        val currentOptMaxT = prefs.getInt("outdoor_temp_opt_max", 24)
        val currentRedMinT = prefs.getInt("outdoor_temp_red_min", 4)
        val currentRedMaxT = prefs.getInt("outdoor_temp_red_max", 31)

        val currentRainOptMax = prefs.getFloat("outdoor_rain_opt_max", 0.0f)
        val currentRainRedMax = prefs.getFloat("outdoor_rain_red_max", 1.5f)

        val currentWindOptMax = prefs.getInt("outdoor_wind_opt_max", 25)
        val currentWindRedMax = prefs.getInt("outdoor_wind_red_max", 40)

        val currentUvOptMax = prefs.getInt("outdoor_uv_opt_max", 5)
        val currentUvRedMax = prefs.getInt("outdoor_uv_red_max", 7)

        val scrollView = android.widget.ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        scrollView.addView(layout)

        fun createSectionTitle(title: String) {
            val tv = TextView(this@MainActivity).apply {
                text = title
                textSize = 15f
                setTextColor(Color.parseColor("#2B6CB0"))
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(12), 0, dp(4))
            }
            layout.addView(tv)
        }

        fun createSingleColorRow(iconEmoji: String, labelText: String, initialVal: String): EditText {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }

            val tvIcon = TextView(this@MainActivity).apply {
                text = iconEmoji
                textSize = 15f
                setPadding(0, 0, dp(6), 0)
            }

            val tvLabel = TextView(this@MainActivity).apply {
                text = labelText
                textSize = 13.5f
                setTextColor(Color.parseColor("#2D3748"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }

            val et = EditText(this@MainActivity).apply {
                setText(initialVal)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                textSize = 13.5f
                gravity = Gravity.CENTER
                minWidth = dp(55)
            }

            row.addView(tvIcon)
            row.addView(tvLabel)
            row.addView(et)
            layout.addView(row)
            return et
        }

        fun createInfoRow(iconEmoji: String, infoText: String) {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }

            val tvIcon = TextView(this@MainActivity).apply {
                text = iconEmoji
                textSize = 15f
                setPadding(0, 0, dp(6), 0)
            }

            val tvLabel = TextView(this@MainActivity).apply {
                text = infoText
                textSize = 13f
                setTextColor(Color.parseColor("#C62828"))
            }

            row.addView(tvIcon)
            row.addView(tvLabel)
            layout.addView(row)
        }

        fun createRangeColorRow(iconEmoji: String, labelText: String, initialMin: String, initialMax: String): Pair<EditText, EditText> {
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
            }

            val tvIcon = TextView(this@MainActivity).apply {
                text = iconEmoji
                textSize = 15f
                setPadding(0, 0, dp(6), 0)
            }

            val tvLabel = TextView(this@MainActivity).apply {
                text = labelText
                textSize = 13f
                setTextColor(Color.parseColor("#2D3748"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            }

            val etMin = EditText(this@MainActivity).apply {
                setText(initialMin)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                textSize = 13f
                gravity = Gravity.CENTER
                minWidth = dp(45)
            }

            val tvTo = TextView(this@MainActivity).apply {
                text = "a"
                textSize = 13f
                setTextColor(Color.parseColor("#718096"))
                setPadding(dp(4), 0, dp(4), 0)
            }

            val etMax = EditText(this@MainActivity).apply {
                setText(initialMax)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                textSize = 13f
                gravity = Gravity.CENTER
                minWidth = dp(45)
            }

            row.addView(tvIcon)
            row.addView(tvLabel)
            row.addView(etMin)
            row.addView(tvTo)
            row.addView(etMax)
            layout.addView(row)
            return Pair(etMin, etMax)
        }

        // Section 1: Temperature
        createSectionTitle("🌡️ Sensación Térmica / Temperatura (°C)")
        val (etOptMinT, etOptMaxT) = createRangeColorRow("🟢", "Excelente (Rango °C):", currentOptMinT.toString(), currentOptMaxT.toString())
        val (etRedMinT, etRedMaxT) = createRangeColorRow("🟠", "Moderado (Rango °C):", currentRedMinT.toString(), currentRedMaxT.toString())
        createInfoRow("🔴", "Poco Favorable (< Moderado Mín o > Moderado Máx)")

        // Section 2: Wind
        createSectionTitle("💨 Viento (km/h)")
        val etWindOptMax = createSingleColorRow("🟢", "Excelente (Hasta km/h):", currentWindOptMax.toString())
        val etWindRedMax = createSingleColorRow("🟠", "Moderado (Hasta km/h):", currentWindRedMax.toString())
        createInfoRow("🔴", "Poco Favorable (> Moderado)")

        // Section 3: UV
        createSectionTitle("☀️ Índice Radiación UV")
        val etUvOptMax = createSingleColorRow("🟢", "Excelente (Hasta):", currentUvOptMax.toString())
        val etUvRedMax = createSingleColorRow("🟠", "Moderado (Hasta):", currentUvRedMax.toString())
        createInfoRow("🔴", "Poco Favorable (> Moderado)")

        // Section 4: Rain
        createSectionTitle("🌧️ Lluvia / Precipitación (mm/h)")
        val etRainOptMax = createSingleColorRow("🟢", "Excelente (Hasta mm/h):", currentRainOptMax.toString())
        val etRainRedMax = createSingleColorRow("🟠", "Moderado (Hasta mm/h):", currentRainRedMax.toString())
        createInfoRow("🔴", "Poco Favorable (> Moderado)")

        AlertDialog.Builder(this)
            .setTitle("🏃 Matriz Deportes al Aire Libre")
            .setView(scrollView)
            .setPositiveButton("Guardar") { _, _ ->
                val newOptMinT = etOptMinT.text.toString().toIntOrNull() ?: 10
                val newOptMaxT = etOptMaxT.text.toString().toIntOrNull() ?: 24
                val newRedMinT = etRedMinT.text.toString().toIntOrNull() ?: 4
                val newRedMaxT = etRedMaxT.text.toString().toIntOrNull() ?: 31

                val newRainOptMax = etRainOptMax.text.toString().toFloatOrNull() ?: 0.0f
                val newRainRedMax = etRainRedMax.text.toString().toFloatOrNull() ?: 1.5f

                val newWindOptMax = etWindOptMax.text.toString().toIntOrNull() ?: 25
                val newWindRedMax = etWindRedMax.text.toString().toIntOrNull() ?: 40

                val newUvOptMax = etUvOptMax.text.toString().toIntOrNull() ?: 5
                val newUvRedMax = etUvRedMax.text.toString().toIntOrNull() ?: 7

                prefs.edit()
                    .putInt("outdoor_temp_opt_min", newOptMinT)
                    .putInt("outdoor_temp_opt_max", newOptMaxT)
                    .putInt("outdoor_temp_red_min", newRedMinT)
                    .putInt("outdoor_temp_red_max", newRedMaxT)
                    .putFloat("outdoor_rain_opt_max", newRainOptMax)
                    .putFloat("outdoor_rain_red_max", newRainRedMax)
                    .putInt("outdoor_wind_opt_max", newWindOptMax)
                    .putInt("outdoor_wind_red_max", newWindRedMax)
                    .putInt("outdoor_uv_opt_max", newUvOptMax)
                    .putInt("outdoor_uv_red_max", newUvRedMax)
                    .apply()

                android.widget.Toast.makeText(this, "Matriz de configuración guardada", android.widget.Toast.LENGTH_SHORT).show()
                checkCacheAndLoadData(forceRefresh = true)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    data class Reservoir(val name: String, val capacityHm3: Double, val storedHm3: Double) {
        val percentage: Int get() = if (capacityHm3 > 0) ((storedHm3 / capacityHm3) * 100).roundToInt().coerceIn(0, 100) else 0
        val status: String get() = when {
            percentage > 70 -> "Normal / Abundante"
            percentage > 40 -> "Normal / Estable"
            percentage > 20 -> "Reserva Baja"
            else -> "Pre Alerta / Sequía"
        }
    }

    data class ProvinceData(val provinceName: String, val reservoirs: List<Reservoir>)
    data class CommunityData(val communityName: String, val provinces: List<ProvinceData>)

    private val spainReservoirsData = listOf(
        CommunityData("Andalucía", listOf(
            ProvinceData("Cádiz", listOf(
                Reservoir("Guadalcacín II", 800.3, 312.0),
                Reservoir("Zahara - El Gastor", 223.0, 78.5),
                Reservoir("Bornos", 200.0, 72.0),
                Reservoir("Celemín", 45.0, 18.2),
                Reservoir("Barbate", 228.0, 64.0)
            )),
            ProvinceData("Sevilla", listOf(
                Reservoir("José Torán", 113.0, 48.0),
                Reservoir("El Pintado", 213.0, 92.5),
                Reservoir("Gergal", 35.0, 24.0)
            )),
            ProvinceData("Málaga", listOf(
                Reservoir("La Viñuela", 164.0, 35.2),
                Reservoir("Guadalhorce", 126.0, 42.0),
                Reservoir("Conde de Guadalhorce", 67.0, 28.5)
            )),
            ProvinceData("Granada", listOf(
                Reservoir("Negratín", 567.0, 195.0),
                Reservoir("Bermejales", 102.0, 44.0),
                Reservoir("Rules", 117.0, 65.0)
            )),
            ProvinceData("Córdoba", listOf(
                Reservoir("Iznájar", 981.0, 320.0),
                Reservoir("Bembézar", 342.0, 145.0),
                Reservoir("San Rafael de Navallana", 157.0, 82.0)
            )),
            ProvinceData("Jaén", listOf(
                Reservoir("Tranco de Beas", 498.0, 210.0),
                Reservoir("Guadalmena", 400.0, 168.0),
                Reservoir("Jándula", 56.0, 24.0)
            )),
            ProvinceData("Huelva", listOf(
                Reservoir("Aracena", 128.0, 85.0),
                Reservoir("Chanza", 341.0, 210.0)
            )),
            ProvinceData("Almería", listOf(
                Reservoir("Cuevas del Almanzora", 159.0, 28.0),
                Reservoir("Benínar", 69.0, 12.5)
            ))
        )),
        CommunityData("Madrid", listOf(
            ProvinceData("Madrid", listOf(
                Reservoir("El Atazar", 425.0, 290.0),
                Reservoir("Valmayor", 124.0, 88.0),
                Reservoir("Santillana", 91.0, 68.0),
                Reservoir("El Pardo", 47.0, 38.0)
            ))
        )),
        CommunityData("Castilla-La Mancha", listOf(
            ProvinceData("Guadalajara", listOf(
                Reservoir("Entrepeñas", 835.0, 310.0),
                Reservoir("Buendía", 1639.0, 480.0),
                Reservoir("Alcorlo", 180.0, 115.0)
            )),
            ProvinceData("Toledo", listOf(
                Reservoir("Cazalegas", 10.0, 6.5)
            )),
            ProvinceData("Ciudad Real", listOf(
                Reservoir("Gasset", 39.0, 22.0),
                Reservoir("Torre de Abraham", 183.0, 45.0)
            ))
        )),
        CommunityData("Cataluña", listOf(
            ProvinceData("Barcelona", listOf(
                Reservoir("Sau", 151.0, 42.0),
                Reservoir("Susqueda", 233.0, 78.0)
            )),
            ProvinceData("Gerona", listOf(
                Reservoir("Boadella", 61.0, 28.0)
            )),
            ProvinceData("Lérida", listOf(
                Reservoir("Canelles", 679.0, 245.0),
                Reservoir("Santa Ana", 237.0, 110.0)
            ))
        )),
        CommunityData("Aragón", listOf(
            ProvinceData("Zaragoza", listOf(
                Reservoir("Mequinenza", 1533.0, 980.0),
                Reservoir("Yesa", 447.0, 210.0)
            )),
            ProvinceData("Huesca", listOf(
                Reservoir("Mediano", 436.0, 260.0),
                Reservoir("El Grado", 400.0, 230.0)
            ))
        )),
        CommunityData("Comunidad Valenciana", listOf(
            ProvinceData("Valencia", listOf(
                Reservoir("Tous", 379.0, 145.0),
                Reservoir("Loriguilla", 73.0, 31.0)
            )),
            ProvinceData("Alicante", listOf(
                Reservoir("Amadorio", 16.0, 8.5),
                Reservoir("Tibi", 4.0, 2.0)
            ))
        )),
        CommunityData("Castilla y León", listOf(
            ProvinceData("León", listOf(
                Reservoir("Riaño", 651.0, 410.0),
                Reservoir("Barrios de Luna", 308.0, 195.0)
            )),
            ProvinceData("Burgos", listOf(
                Reservoir("Ebro", 541.0, 320.0)
            )),
            ProvinceData("Salamanca", listOf(
                Reservoir("Almendra", 2648.0, 1420.0)
            ))
        ))
    )

    private fun showReservoirsCommunitiesDialog() {
        val names = spainReservoirsData.map { it.communityName }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("💧 Selecciona Comunidad Autónoma")
            .setItems(names) { _, which ->
                val community = spainReservoirsData[which]
                showReservoirsProvincesDialog(community)
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showReservoirsProvincesDialog(community: CommunityData) {
        val names = community.provinces.map { it.provinceName }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("📍 ${community.communityName} - Provincia")
            .setItems(names) { _, which ->
                val province = community.provinces[which]
                showReservoirsListDialog(province, community)
            }
            .setNegativeButton("Volver") { _, _ -> showReservoirsCommunitiesDialog() }
            .show()
    }

    private fun showReservoirsListDialog(province: ProvinceData, community: CommunityData) {
        val scrollView = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        scrollView.addView(container)

        val title = TextView(this).apply {
            text = "Embalses en ${province.provinceName}"
            textSize = 16f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(12))
        }
        container.addView(title)

        for (res in province.reservoirs) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F7FAFC"))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.parseColor("#E2E8F0"))
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(8)) }
                layoutParams = lp
            }

            val tvName = TextView(this).apply {
                text = "🌊 ${res.name}"
                textSize = 14.5f
                setTextColor(Color.parseColor("#1A202C"))
                typeface = Typeface.DEFAULT_BOLD
            }
            card.addView(tvName)

            val tvDetails = TextView(this).apply {
                text = "Agua: ${res.storedHm3} hm³ / ${res.capacityHm3} hm³ (${res.percentage}%) • ${res.status}"
                textSize = 13f
                setTextColor(Color.parseColor("#4A5568"))
                setPadding(0, dp(4), 0, dp(6))
            }
            card.addView(tvDetails)

            // Barra horizontal azul de progreso
            val barBackground = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(4).toFloat()
            }
            val barContainer = FrameLayout(this).apply {
                background = barBackground
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(10)
                )
            }

            val progressWidthPx = maxOf(dp(4), (dp(260) * (res.percentage / 100.0)).toInt())
            val barProgress = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#3182CE"))
                    cornerRadius = dp(4).toFloat()
                }
                layoutParams = FrameLayout.LayoutParams(
                    progressWidthPx,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            barContainer.addView(barProgress)
            card.addView(barContainer)

            container.addView(card)
        }

        AlertDialog.Builder(this)
            .setView(scrollView)
            .setPositiveButton("Cerrar", null)
            .setNegativeButton("Volver") { _, _ -> 
                showReservoirsProvincesDialog(community)
            }
            .show()
    }

    private fun normalizeCity(input: String): String {
        return java.text.Normalizer.normalize(input.lowercase().trim(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }

    private fun findProvinceDataForCity(city: String): ProvinceData? {
        val cleanCity = normalizeCity(city)
        for (comm in spainReservoirsData) {
            for (prov in comm.provinces) {
                val cleanProv = normalizeCity(prov.provinceName)
                if (cleanCity.contains(cleanProv) || cleanProv.contains(cleanCity)) {
                    return prov
                }
            }
        }
        if (cleanCity.contains("medina") || cleanCity.contains("sidonia") || cleanCity.contains("cadiz") ||
            cleanCity.contains("jerez") || cleanCity.contains("chiclana") || cleanCity.contains("san fernando") ||
            cleanCity.contains("tarifa") || cleanCity.contains("algeciras") || cleanCity.contains("puerto") ||
            cleanCity.contains("rota") || cleanCity.contains("sanlucar") || cleanCity.contains("ubrique") || cleanCity.contains("conil")) {
            return spainReservoirsData.firstOrNull()?.provinces?.firstOrNull { it.provinceName == "Cádiz" }
        }
        return spainReservoirsData.firstOrNull()?.provinces?.firstOrNull { it.provinceName == "Cádiz" }
    }

    private fun createProvinceReservoirsCard(city: String): View {
        return try {
            val provData = findProvinceDataForCity(city) ?: return View(this)

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }

            for (res in provData.reservoirs) {
                val itemLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp(4), 0, dp(6))
                }

                val tvResTitle = TextView(this).apply {
                    text = "• ${res.name}: ${res.storedHm3} hm³ (${res.percentage}%)"
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#2D3748"))
                    typeface = Typeface.DEFAULT_BOLD
                }

                val tvResStatus = TextView(this).apply {
                    text = "${res.status} (Capacidad: ${res.capacityHm3} hm³)"
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#4A5568"))
                    setPadding(dp(10), 0, 0, dp(4))
                }

                val barBackground = GradientDrawable().apply {
                    setColor(Color.parseColor("#CBD5E0"))
                    cornerRadius = dp(4).toFloat()
                }
                val barContainer = FrameLayout(this).apply {
                    background = barBackground
                    val lpBar = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(8)
                    ).apply {
                        setMargins(dp(10), 0, 0, 0)
                    }
                    layoutParams = lpBar
                }

                val safePct = res.percentage.toDouble().coerceIn(0.0, 100.0)
                val progressWidthPx = maxOf(dp(4), (dp(240) * (safePct / 100.0)).toInt())
                val barProgress = View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#3182CE"))
                        cornerRadius = dp(4).toFloat()
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        progressWidthPx,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                barContainer.addView(barProgress)

                itemLayout.addView(tvResTitle)
                itemLayout.addView(tvResStatus)
                itemLayout.addView(barContainer)
                container.addView(itemLayout)
            }

            container.setOnClickListener {
                showReservoirsCommunitiesDialog()
            }

            container
        } catch (e: Exception) {
            View(this)
        }
    }

    private fun makeCardCollapsible(
        prefKey: String,
        headerTitle: String,
        contentView: View,
        bgColorHex: String = "#FFFFFF",
        strokeColorHex: String = "#E2E8F0",
        defaultOpen: Boolean = false
    ): View {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        var isOpen = prefs.getBoolean(prefKey, defaultOpen)

        val cardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgColorHex))
                cornerRadius = dp(14).toFloat()
                if (strokeColorHex.isNotEmpty()) {
                    setStroke(dp(1), Color.parseColor(strokeColorHex))
                }
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(6), 0, dp(6))
            }
            layoutParams = lp
        }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, if (isOpen) dp(8) else 0)
        }

        val tvTitle = TextView(this).apply {
            text = headerTitle
            textSize = 15.5f
            setTextColor(Color.parseColor("#1A202C"))
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }

        val tvArrow = TextView(this).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
        }

        headerLayout.addView(tvTitle)
        headerLayout.addView(tvArrow)
        cardContainer.addView(headerLayout)

        contentView.visibility = if (isOpen) View.VISIBLE else View.GONE
        cardContainer.addView(contentView)

        headerLayout.setOnClickListener {
            isOpen = !isOpen
            prefs.edit().putBoolean(prefKey, isOpen).apply()
            contentView.visibility = if (isOpen) View.VISIBLE else View.GONE
            tvArrow.text = if (isOpen) "▼" else "▶"
            headerLayout.setPadding(0, 0, 0, if (isOpen) dp(8) else 0)
        }

        return cardContainer
    }

    private fun renderTimeline(
        city: String,
        list: List<TimelineItem>,
        sourceUsed: String,
        aemetWarnings: List<WeatherNotificationHelper.AemetDayWarning> = emptyList()
    ) {
        contentLayout.removeAllViews()

        stickyTitle.text = city
        updateStarUI()

        // Tarjeta de Avisos AEMET (Fenómenos Adversos)
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val lat = prefs.getFloat("lat", 36.4578f).toDouble()
        val lon = prefs.getFloat("lon", -5.9272f).toDouble()
        val currentHourItem = list.firstOrNull { !it.isAstroEvent }
        val currentScreenTemp = currentHourItem?.temp
            ?.replace("°", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: prefs.getString("cached_temp", "--")
            ?: "--"
        val currentScreenUv = currentHourItem?.uv ?: prefs.getInt("cached_current_uv", 0)
        val currentScreenRain = when {
            currentHourItem != null && currentHourItem.rainProb >= 0 -> "${currentHourItem.rainProb}%"
            currentHourItem != null && currentHourItem.rainLiters.isNotBlank() ->
                currentHourItem.rainLiters.replace(" l", "mm").trim()
            currentHourItem != null -> "0%"
            else -> prefs.getString("widget_header_rain_v2", "0%") ?: "0%"
        }
        WeatherWidgetProvider.syncMainScreenHeader(
            this,
            stickyTitle.text?.toString().orEmpty(),
            stickyTimeView.text?.toString().orEmpty(),
            currentScreenTemp,
            currentScreenUv,
            updateWidgets = false
        )
        WeatherWidgetProvider.syncHeaderFromApp(this, city, currentScreenTemp, currentScreenUv, currentScreenRain)

        val innerWarnings = createAemetWarningsCard(aemetWarnings)
        val hasWarnings = aemetWarnings.isNotEmpty()
        val warningsCard = makeCardCollapsible(
            "card_open_warnings", "⚠️ Avisos AEMET", innerWarnings,
            if (hasWarnings) "#FFF5F5" else "#F0FFF4",
            if (hasWarnings) "#FEB2B2" else "#C6F6D5"
        )
        contentLayout.addView(warningsCard)

        if (list.isNotEmpty()) {
            val provData = findProvinceDataForCity(city)
            val provName = provData?.provinceName ?: "Cádiz"
            val innerReservoirs = createProvinceReservoirsCard(city)
            val reservoirsCard = makeCardCollapsible(
                "card_open_reservoirs", "💧 Embalses ($provName)", innerReservoirs,
                "#EBF8FF", "#BEE3F8"
            )
            contentLayout.addView(reservoirsCard)
        }

        // Tarjeta plegable de 🌋 Terremotos (EMSC primario + USGS respaldo)
        val quakesCard = createEarthquakesCollapsibleCard(lat, lon)
        earthquakesCardView = quakesCard
        contentLayout.addView(quakesCard)

        dayHeadersInfo.clear()

        if (list.isEmpty()) {
            dayNavBar.visibility = View.GONE
            val err = TextView(this).apply {
                text = "No se pudieron cargar los datos. Comprueba tu conexión."
                textSize = 16f
                setTextColor(Color.parseColor("#4A5568"))
            }
            contentLayout.addView(err)
            return
        }

        // Tarjeta con gráfico de las próximas 24 horas (temperatura + lluvia)
        val rainNumberRegex = Regex("(\\d+(?:[.,]\\d+)?)")
        val chart24hPoints = list.asSequence()
            .filter { !it.isAstroEvent }
            .take(24)
            .mapNotNull { item ->
                val tempF = item.temp.replace("°", "").trim().toFloatOrNull() ?: return@mapNotNull null
                val rainF = rainNumberRegex.find(item.rainLiters)
                    ?.groupValues?.getOrNull(1)
                    ?.replace(",", ".")
                    ?.toFloatOrNull() ?: 0f
                Forecast24hChartView.HourPoint("${item.hour}h", tempF, rainF)
            }
            .toList()

        if (chart24hPoints.size >= 2) {
            val chartWrapper = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            val tvLegend = TextView(this).apply {
                text = "🟠 Temperatura (°C)   •   🔵 Lluvia (l/m²)"
                textSize = 11.5f
                setTextColor(Color.parseColor("#718096"))
                setPadding(dp(2), 0, dp(2), dp(4))
            }
            val chartView = Forecast24hChartView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(148)
                )
                setData(chart24hPoints)
            }
            chartWrapper.addView(tvLegend)
            chartWrapper.addView(chartView)

            val chartCard = makeCardCollapsible(
                prefKey = "card_open_chart_24h",
                headerTitle = "📈 Próximas 24 horas",
                contentView = chartWrapper,
                bgColorHex = "#FFFFFF",
                strokeColorHex = "#E2E8F0",
                defaultOpen = true
            )
            contentLayout.addView(chartCard)
        }

        // Título de Previsión por Horas
        val tvHourlyTitle = TextView(this).apply {
            text = "⏱️ Previsión por Horas"
            textSize = 15f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4), dp(10), dp(4), dp(2))
        }
        contentLayout.addView(tvHourlyTitle)

        var currentDayHeader = ""

        for (item in list) {
            if (item.dayLabel != currentDayHeader) {
                currentDayHeader = item.dayLabel
                val dayHeader = TextView(this).apply {
                    text = currentDayHeader
                    tag = "DAY_HEADER_$currentDayHeader"
                    textSize = 17f
                    setTextColor(Color.parseColor("#2B6CB0"))
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(4), dp(22), dp(4), dp(8))
                }
                contentLayout.addView(dayHeader)
            }

            if (item.isAstroEvent) {
                val isMoon = item.astroTitle.contains("Luna")
                val isTide = item.astroTitle.contains("Pleamar") || item.astroTitle.contains("Bajamar")
                val isSpecialGreen = isMoon || isTide

                val cardColor = if (item.isGoodPhoto) "#EBF8FF" else if (isSpecialGreen) "#F0FFF4" else "#EDF2F7"
                val borderColor = if (item.isGoodPhoto) "#3182CE" else if (isSpecialGreen) "#38A169" else "#00000000"

                val astroBg = GradientDrawable().apply {
                    setColor(Color.parseColor(cardColor))
                    cornerRadius = dp(10).toFloat()
                    if (item.isGoodPhoto || isSpecialGreen) {
                        setStroke(dp(2), Color.parseColor(borderColor))
                    }
                }

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = astroBg
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    val params = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    params.setMargins(0, 0, 0, dp(4))
                    layoutParams = params
                }

                val tvTime = TextView(this).apply {
                    text = item.timeStr
                    textSize = 14f
                    setTextColor(Color.parseColor("#2D3748"))
                    typeface = Typeface.DEFAULT_BOLD
                    isSingleLine = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
                }

                val tvDesc = TextView(this).apply {
                    text = "${item.iconEmoji} ${item.astroTitle}"
                    textSize = 14f
                    setTextColor(if (item.isGoodPhoto) Color.parseColor("#2B6CB0") else if (isSpecialGreen) Color.parseColor("#276749") else Color.parseColor("#2D3748"))
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.8f)
                }

                val tvAzimuth = TextView(this).apply {
                    text = item.astroDetails
                    textSize = 12f
                    setTextColor(Color.parseColor("#4A5568"))
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.9f)
                }

                row.addView(tvTime)
                row.addView(tvDesc)
                row.addView(tvAzimuth)

                if (isMoon) {
                    row.isClickable = true
                    row.isFocusable = true
                    row.setOnClickListener {
                        val parsedDate = try {
                            if (item.itemDate.isNotBlank()) LocalDate.parse(item.itemDate) else LocalDate.now()
                        } catch (_: Exception) { LocalDate.now() }
                        showLunarPhotoDetailSheet(parsedDate, city, lat, lon)
                    }
                }

                contentLayout.addView(row)

            } else {
                val cardBg = GradientDrawable().apply {
                    setColor(Color.parseColor("#FFFFFF"))
                    cornerRadius = dp(14).toFloat()
                }

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = cardBg
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    val params = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    params.setMargins(0, 0, 0, dp(6))
                    layoutParams = params
                }

                val tvHour = TextView(this).apply {
                    text = "${item.hour}:00"
                    textSize = 15f
                    setTextColor(Color.parseColor("#1A202C"))
                    typeface = Typeface.DEFAULT_BOLD
                    isSingleLine = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.1f)
                }

                val tvIcon = TextView(this).apply {
                    text = item.icon
                    textSize = 26f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.6f)
                }

                val tempVal = item.temp.toIntOrNull() ?: 0
                val tempColor = when {
                    tempVal >= 35 -> Color.parseColor("#E53E3E")
                    tempVal <= 10 -> Color.parseColor("#3182CE")
                    else -> Color.parseColor("#2D3748")
                }

                val tvTemp = TextView(this).apply {
                    text = "${item.temp}°"
                    textSize = 17f
                    setTextColor(tempColor)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f)
                }

                val windColor = if (item.wind.contains("|||")) Color.parseColor("#E53E3E") else Color.parseColor("#718096")
                val tvWind = TextView(this).apply {
                    text = item.wind
                    textSize = 13f
                    setTextColor(windColor)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
                }

                // UV al lado de la lluvia: solo se muestra si es 3 o más (si no, el hueco queda vacío)
                val tvUv = TextView(this).apply {
                    text = if (item.uv >= UV_MIN_TO_SHOW) "UV${item.uv}" else ""
                    textSize = 13f
                    setTextColor(Color.parseColor("#E53E3E"))
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f)
                }

                val tvRain = TextView(this).apply {
                    text = item.rainLiters
                    textSize = 13f
                    setTextColor(Color.parseColor("#3182CE"))
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f)
                }

                val hInt = item.hour.toIntOrNull() ?: 12
                val parsedDate = try {
                    if (item.itemDate.isNotBlank()) java.time.LocalDate.parse(item.itemDate) else java.time.LocalDate.now()
                } catch (_: Exception) {
                    java.time.LocalDate.now()
                }
                val sunData = MainActivityHelper.calculateSunTimesStatic(parsedDate, lat, lon)
                val isDaylight = hInt in sunData.sunriseHour..sunData.sunsetHour

                val outdoorBadgeStr = if (isDaylight) {
                    val itemOutdoorScore = calculateOutdoorItemScore(item)
                    when {
                        itemOutdoorScore >= 80.0 -> "🏃🟢"
                        itemOutdoorScore >= 40.0 -> "🏃🟡"
                        else -> "🏃🔴"
                    }
                } else {
                    ""
                }

                val tvOutdoor = TextView(this).apply {
                    text = outdoorBadgeStr
                    textSize = 13f
                    gravity = Gravity.END
                    isSingleLine = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
                }

                row.addView(tvHour)
                row.addView(tvIcon)
                row.addView(tvTemp)
                row.addView(tvWind)
                row.addView(tvUv)
                row.addView(tvRain)
                row.addView(tvOutdoor)

                contentLayout.addView(row)
            }
        }

        contentLayout.post {
            dayHeadersInfo.clear()
            for (i in 0 until contentLayout.childCount) {
                val child = contentLayout.getChildAt(i)
                val tag = child.tag as? String
                if (tag != null && tag.startsWith("DAY_HEADER_")) {
                    val dayName = tag.removePrefix("DAY_HEADER_")
                    dayHeadersInfo.add(DayHeaderInfo(child.top, dayName))
                }
            }
            rebuildDayNavBar()
            if (pendingOpenEarthquakes && earthquakesCardView != null) {
                pendingOpenEarthquakes = false
                pendingScrollToTop = false
                earthquakesExpandAction?.invoke()
                val headerH = stickyContainer.height.takeIf { it > 0 } ?: dp(160)
                val targetY = ((earthquakesCardView?.top ?: 0) - headerH - dp(8)).coerceAtLeast(0)
                scrollView.smoothScrollTo(0, targetY)
            } else if (pendingScrollDayIndex in dayHeadersInfo.indices) {
                scrollToDayIndex(pendingScrollDayIndex)
            } else if (pendingScrollToTop) {
                pendingScrollDayIndex = -1
                pendingScrollToTop = false
                scrollView.scrollTo(0, 0)
                updateStickyHeader(0)
            } else {
                pendingScrollDayIndex = -1
                updateStickyHeader(scrollView.scrollY)
            }
        }
    }

    private fun createEarthquakesCollapsibleCard(userLat: Double, userLon: Double): View {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val prefKey = "card_open_earthquakes"
        var isOpen = prefs.getBoolean(prefKey, false)
        var currentScope = EarthquakeHelper.getSavedScope(this)

        val cardBg = GradientDrawable().apply {
            setColor(Color.parseColor("#FFFFFF"))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.parseColor("#E2E8F0"))
        }

        val cardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(6), 0, dp(6))
            }
        }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, if (isOpen) dp(8) else 0)
        }

        val tvTitle = TextView(this).apply {
            text = "🌋 Terremotos"
            textSize = 15.5f
            setTextColor(Color.parseColor("#1A202C"))
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }

        val tvArrow = TextView(this).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
        }

        headerLayout.addView(tvTitle)
        headerLayout.addView(tvArrow)
        cardContainer.addView(headerLayout)

        val bodyLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isOpen) View.VISIBLE else View.GONE
        }

        // Barra de alcance: Cercanos / España / Mundo + refresco
        val scopeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }

        val scopeButtons = mutableMapOf<EarthquakeHelper.Scope, TextView>()
        val scopes = listOf(
            EarthquakeHelper.Scope.NEARBY to "📍 Cercanos",
            EarthquakeHelper.Scope.SPAIN to "🇪🇸 España",
            EarthquakeHelper.Scope.WORLD to "🌍 Mundo"
        )

        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val tvFooter = TextView(this).apply {
            text = "🗺️ Ver mapa sísmico oficial (IGN)"
            textSize = 12f
            setTextColor(Color.parseColor("#2B6CB0"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(EarthquakeHelper.IGN_EARTHQUAKES_URL)))
                } catch (_: Exception) {}
            }
        }

        fun styleScopeButtons() {
            scopeButtons.forEach { (sc, btn) ->
                val active = sc == currentScope
                btn.setTextColor(if (active) Color.WHITE else Color.parseColor("#2D3748"))
                btn.background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (active) "#2B6CB0" else "#EDF2F7"))
                    cornerRadius = dp(8).toFloat()
                }
            }
        }

        fun broadcastWidgetQuakeRefresh() {
            try {
                val manager = AppWidgetManager.getInstance(this)
                val ids = manager.getAppWidgetIds(ComponentName(this, LightWeatherWidgetProvider::class.java))
                if (ids.isNotEmpty()) {
                    val upd = Intent(this, LightWeatherWidgetProvider::class.java).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                    sendBroadcast(upd)
                }
            } catch (_: Exception) {}
        }

        fun loadScope(scope: EarthquakeHelper.Scope, forceRefresh: Boolean) {
            listContainer.removeAllViews()
            listContainer.addView(TextView(this).apply {
                text = "Consultando actividad sísmica..."
                textSize = 12.5f
                setTextColor(Color.parseColor("#718096"))
                setPadding(dp(2), dp(6), dp(2), dp(6))
            })

            CoroutineScope(Dispatchers.IO).launch {
                val res = EarthquakeHelper.fetchEarthquakes(this@MainActivity, scope, userLat, userLon, forceRefresh)
                var badgeChanged = false
                if (scope == EarthquakeHelper.Scope.NEARBY) {
                    badgeChanged = EarthquakeHelper.updateWidgetQuakeBadge(this@MainActivity, res.events)
                } else if (forceRefresh) {
                    val nearbyRes = EarthquakeHelper.fetchEarthquakes(
                        this@MainActivity, EarthquakeHelper.Scope.NEARBY, userLat, userLon, forceRefresh = true
                    )
                    badgeChanged = EarthquakeHelper.updateWidgetQuakeBadge(this@MainActivity, nearbyRes.events)
                }

                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    if (badgeChanged) broadcastWidgetQuakeRefresh()

                    // Actualizar cabecera y resaltado según sismos cercanos recientes (< 24 h)
                    val activeBadge = EarthquakeHelper.getActiveWidgetBadge(this@MainActivity)
                    if (scope == EarthquakeHelper.Scope.NEARBY) {
                        val minMag = EarthquakeHelper.getMinMag(this@MainActivity).toDouble()
                        val radiusKm = EarthquakeHelper.getRadiusKm(this@MainActivity).toDouble()
                        val nowMs = System.currentTimeMillis()
                        val topRecent = res.events
                            .filter { it.magnitude >= minMag && it.distanceKm <= radiusKm && (nowMs - it.timeMillis) <= 24L * 3600L * 1000L }
                            .maxByOrNull { it.magnitude }
                        if (topRecent != null) {
                            tvTitle.text = String.format(
                                Locale.US,
                                "🌋 Terremotos (M%.1f a %d km)",
                                topRecent.magnitude,
                                topRecent.distanceKm.roundToInt()
                            )
                            val isStrong = topRecent.magnitude >= 4.5
                            cardBg.setColor(Color.parseColor(if (isStrong) "#FFF5F5" else "#FFFAF0"))
                            cardBg.setStroke(dp(1), Color.parseColor(if (isStrong) "#FEB2B2" else "#FBD38D"))
                        } else {
                            tvTitle.text = "🌋 Terremotos"
                            cardBg.setColor(Color.parseColor("#FFFFFF"))
                            cardBg.setStroke(dp(1), Color.parseColor("#E2E8F0"))
                        }
                    } else if (activeBadge != null) {
                        tvTitle.text = "🌋 Terremotos (${activeBadge.first})"
                    } else {
                        tvTitle.text = "🌋 Terremotos"
                    }

                    listContainer.removeAllViews()
                    if (res.events.isEmpty()) {
                        val radiusKm = EarthquakeHelper.getRadiusKm(this@MainActivity)
                        val emptyMsg = when (scope) {
                            EarthquakeHelper.Scope.NEARBY -> "Sin terremotos registrados en los últimos 7 días en un radio de $radiusKm km."
                            EarthquakeHelper.Scope.SPAIN -> "Sin terremotos registrados en España en los últimos 7 días."
                            EarthquakeHelper.Scope.WORLD -> "Sin terremotos M≥4.5 disponibles en este momento."
                        }
                        listContainer.addView(TextView(this@MainActivity).apply {
                            text = emptyMsg
                            textSize = 12.5f
                            setTextColor(Color.parseColor("#4A5568"))
                            setPadding(dp(2), dp(6), dp(2), dp(6))
                        })
                    } else {
                        val radiusKm = EarthquakeHelper.getRadiusKm(this@MainActivity)
                        val subtitleText = when (scope) {
                            EarthquakeHelper.Scope.NEARBY -> "Últimos 7 días • Radio $radiusKm km • Fuente: ${res.sourceUsed}"
                            EarthquakeHelper.Scope.SPAIN -> "Últimos 7 días • España y entorno • Fuente: ${res.sourceUsed}"
                            EarthquakeHelper.Scope.WORLD -> "Últimos 7 días • Mundo (M ≥ 4.5) • Fuente: ${res.sourceUsed}"
                        }
                        listContainer.addView(TextView(this@MainActivity).apply {
                            text = subtitleText
                            textSize = 11f
                            setTextColor(Color.parseColor("#718096"))
                            setPadding(dp(2), 0, dp(2), dp(6))
                        })

                        res.events.take(12).forEach { ev ->
                            val style = EarthquakeHelper.magnitudeStyle(ev.magnitude)
                            val row = LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(8), dp(7), dp(8), dp(7))
                                background = GradientDrawable().apply {
                                    setColor(Color.parseColor("#F7FAFC"))
                                    cornerRadius = dp(10).toFloat()
                                    setStroke(dp(1), Color.parseColor("#EDF2F7"))
                                }
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply {
                                    bottomMargin = dp(5)
                                }
                                isClickable = true
                                isFocusable = true
                                setOnClickListener { showEarthquakeDetailDialog(ev) }
                            }

                            val tvMag = TextView(this@MainActivity).apply {
                                text = String.format(Locale.US, "%.1f", ev.magnitude)
                                textSize = 14f
                                typeface = Typeface.DEFAULT_BOLD
                                gravity = Gravity.CENTER
                                setTextColor(Color.parseColor(style.textColor))
                                background = GradientDrawable().apply {
                                    setColor(Color.parseColor(style.bgColor))
                                    cornerRadius = dp(8).toFloat()
                                    setStroke(dp(1), Color.parseColor(style.borderColor))
                                }
                                layoutParams = LinearLayout.LayoutParams(dp(44), dp(34)).apply {
                                    marginEnd = dp(10)
                                }
                            }

                            val infoCol = LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            val tvPlace = TextView(this@MainActivity).apply {
                                text = ev.place
                                textSize = 13f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(Color.parseColor("#1A202C"))
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }
                            val distPart = "a ${ev.distanceKm.roundToInt()} km"
                            val depthPart = "Prof. ${ev.depthKm.roundToInt()} km"
                            val relTime = EarthquakeHelper.formatRelativeTime(ev.timeMillis)
                            val localTime = EarthquakeHelper.formatLocalTime(ev.timeMillis)
                            val tvMeta = TextView(this@MainActivity).apply {
                                text = "$relTime ($localTime) • $distPart • $depthPart"
                                textSize = 11.5f
                                setTextColor(Color.parseColor("#718096"))
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }
                            infoCol.addView(tvPlace)
                            infoCol.addView(tvMeta)

                            row.addView(tvMag)
                            row.addView(infoCol)
                            listContainer.addView(row)
                        }
                    }
                }
            }
        }

        scopes.forEach { (sc, label) ->
            val btn = TextView(this).apply {
                text = label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    currentScope = sc
                    EarthquakeHelper.saveScope(this@MainActivity, sc)
                    styleScopeButtons()
                    loadScope(sc, forceRefresh = false)
                }
            }
            scopeButtons[sc] = btn
            scopeRow.addView(btn)
        }

        val btnReloadQuakes = TextView(this).apply {
            text = "🔄"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EBF8FF"))
                cornerRadius = dp(8).toFloat()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { loadScope(currentScope, forceRefresh = true) }
        }
        scopeRow.addView(btnReloadQuakes)

        styleScopeButtons()
        bodyLayout.addView(scopeRow)
        bodyLayout.addView(listContainer)
        bodyLayout.addView(tvFooter)
        cardContainer.addView(bodyLayout)

        fun setCardOpen(open: Boolean) {
            isOpen = open
            prefs.edit().putBoolean(prefKey, open).apply()
            bodyLayout.visibility = if (open) View.VISIBLE else View.GONE
            tvArrow.text = if (open) "▼" else "▶"
            headerLayout.setPadding(0, 0, 0, if (open) dp(8) else 0)
        }

        headerLayout.setOnClickListener {
            setCardOpen(!isOpen)
        }

        earthquakesExpandAction = { setCardOpen(true) }
        earthquakesReloadTrigger = { force -> loadScope(currentScope, forceRefresh = force) }

        // Carga asíncrona inmediata (respeta caché de 15 min) para mantener cabecera y badge al día
        loadScope(currentScope, forceRefresh = false)

        return cardContainer
    }

    private fun showEarthquakeDetailDialog(ev: EarthquakeHelper.EarthquakeEvent) {
        val style = EarthquakeHelper.magnitudeStyle(ev.magnitude)
        val magStr = String.format(Locale.US, "%.1f", ev.magnitude)
        val coordsStr = String.format(Locale.US, "%.4f, %.4f", ev.lat, ev.lon)
        val msg = buildString {
            appendLine("📍 Lugar: ${ev.place}")
            appendLine("📊 Magnitud: M $magStr (${style.severityLabel})")
            appendLine("🕒 Fecha y hora: ${EarthquakeHelper.formatLocalTime(ev.timeMillis)} (${EarthquakeHelper.formatRelativeTime(ev.timeMillis)})")
            appendLine("📏 Distancia desde aquí: ${ev.distanceKm.roundToInt()} km")
            appendLine("⬇️ Profundidad: ${ev.depthKm.roundToInt()} km")
            appendLine("🌐 Epicentro: $coordsStr")
            append("📡 Fuente: ${ev.source}")
        }

        AlertDialog.Builder(this)
            .setTitle("🌋 Terremoto M $magStr")
            .setMessage(msg)
            .setPositiveButton("📍 Ver en Mapa") { _, _ ->
                try {
                    val uri = Uri.parse(
                        String.format(
                            Locale.US,
                            "geo:%.5f,%.5f?q=%.5f,%.5f(%s)",
                            ev.lat, ev.lon, ev.lat, ev.lon, Uri.encode("M$magStr ${ev.place}")
                        )
                    )
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    try {
                        val webUrl = String.format(Locale.US, "https://maps.google.com/?q=%.5f,%.5f", ev.lat, ev.lon)
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webUrl)))
                    } catch (_: Exception) {}
                }
            }
            .setNeutralButton("🌋 Portal IGN") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(EarthquakeHelper.IGN_EARTHQUAKES_URL)))
                } catch (_: Exception) {}
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun formatShortDayChipLabel(dayLabel: String): String {
        val clean = dayLabel.trim()
        if (clean.equals("Hoy", ignoreCase = true)) return "Hoy"
        if (clean.startsWith("Mañana", ignoreCase = true)) return "Mañ"
        val parts = clean.split(" ")
        val dayName = parts.firstOrNull().orEmpty().lowercase(Locale.ROOT)
        val dayNum = parts.getOrNull(1).orEmpty()
        val initial = when {
            dayName.startsWith("lun") -> "L"
            dayName.startsWith("mar") -> "M"
            dayName.startsWith("mié") || dayName.startsWith("mie") -> "X"
            dayName.startsWith("jue") -> "J"
            dayName.startsWith("vie") -> "V"
            dayName.startsWith("sáb") || dayName.startsWith("sab") -> "S"
            dayName.startsWith("dom") -> "D"
            else -> clean.take(1).uppercase(Locale.ROOT)
        }
        return if (dayNum.isNotEmpty()) "$initial $dayNum" else initial
    }

    private fun rebuildDayNavBar() {
        dayNavBar.removeAllViews()
        dayNavChips.clear()
        activeDayChipIndex = -1

        val visibleDays = dayHeadersInfo.take(7)
        if (visibleDays.isEmpty()) {
            dayNavBar.visibility = View.GONE
            return
        }

        dayNavBar.visibility = View.VISIBLE
        visibleDays.forEachIndexed { idx, info ->
            val chip = TextView(this).apply {
                text = formatShortDayChipLabel(info.dayLabel)
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isSingleLine = true
                setPadding(dp(2), dp(5), dp(2), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1.0f
                ).apply {
                    setMargins(0, 0, if (idx == visibleDays.lastIndex) 0 else dp(3), 0)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { scrollToDayIndex(idx) }
            }
            dayNavChips.add(chip)
            dayNavBar.addView(chip)
        }
        updateDayNavHighlight(0)
    }

    private fun updateDayNavHighlight(activeIdx: Int) {
        if (dayNavChips.isEmpty()) return
        val clamped = activeIdx.coerceIn(0, dayNavChips.lastIndex)
        if (clamped == activeDayChipIndex) return
        activeDayChipIndex = clamped
        dayNavChips.forEachIndexed { idx, chip ->
            val selected = idx == clamped
            chip.setTextColor(if (selected) Color.WHITE else Color.parseColor("#2B6CB0"))
            chip.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (selected) "#2B6CB0" else "#EDF2F7"))
                cornerRadius = dp(8).toFloat()
            }
        }
    }

    private fun updateStickyHeader(scrollY: Int) {
        if (dayHeadersInfo.isEmpty()) {
            stickyHeaderDay.text = ""
            stickyHeaderDay.visibility = TextView.GONE
            return
        }
        val threshold = getStickyScrollOffset() + dp(12)
        val activeIdx = dayHeadersInfo.indexOfLast { scrollY >= it.topY - threshold }.let {
            if (it < 0) 0 else it
        }
        updateDayNavHighlight(activeIdx)
        // La barra de 7 días ya muestra claramente el día activo sin duplicar líneas en la cabecera
        stickyHeaderDay.visibility = TextView.GONE
    }

    data class CoastPoint(val name: String, val lat: Double, val lon: Double, val marineLat: Double, val marineLon: Double)
    private val coastPoints = listOf(
        CoastPoint("Cádiz / San Fernando / Chiclana", 36.4600, -6.1800, 36.4500, -6.2800),
        CoastPoint("Bahía de Algeciras", 36.1400, -5.4500, 36.1200, -5.4000),
        CoastPoint("Costa de la Luz (Tarifa/Zahara)", 36.0100, -5.6000, 36.0000, -5.6500),
        CoastPoint("Costa Noroeste (Sanlúcar/Rota)", 36.7800, -6.3500, 36.7500, -6.4200)
    )

    private fun getNearestCoastPoint(lat: Double, lon: Double): CoastPoint? {
        val r = 6371.0
        for (cp in coastPoints) {
            val dLat = Math.toRadians(cp.lat - lat)
            val dLon = Math.toRadians(cp.lon - lon)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat)) * cos(Math.toRadians(cp.lat)) * sin(dLon / 2).pow(2)
            val dist = 2.0 * r * asin(sqrt(a))

            if (dist <= 15.0) return cp
        }
        return null
    }

    private fun fetchOpenMeteoSunTimes(lat: Double, lon: Double): Map<LocalDate, MainActivityHelper.SunStaticInfo> {
        val map = mutableMapOf<LocalDate, MainActivityHelper.SunStaticInfo>()
        try {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&daily=sunrise,sunset&timezone=Europe%2FMadrid&forecast_days=4"
            val resp = httpGet(url, Charset.forName("UTF-8")) ?: return map
            val daily = JSONObject(resp).optJSONObject("daily") ?: return map
            val times = daily.getJSONArray("time")
            val rises = daily.getJSONArray("sunrise")
            val sets = daily.getJSONArray("sunset")
            for (i in 0 until times.length()) {
                val date = LocalDate.parse(times.getString(i).substring(0, 10))
                val rStr = rises.optString(i, "")
                val sStr = sets.optString(i, "")
                if (rStr.length >= 16 && sStr.length >= 16) {
                    val srH = rStr.substring(11, 13).toIntOrNull() ?: 7
                    val srM = rStr.substring(14, 16).toIntOrNull() ?: 30
                    val ssH = sStr.substring(11, 13).toIntOrNull() ?: 18
                    val ssM = sStr.substring(14, 16).toIntOrNull() ?: 30
                    map[date] = MainActivityHelper.SunStaticInfo(srH, srM, srH * 60 + srM, ssH, ssM, ssH * 60 + ssM)
                }
            }
        } catch (_: Exception) {}
        return map
    }

    // UV por hora de Open-Meteo (AEMET no lo incluye). Clave: "2026-11-05T11"
    private fun fetchOpenMeteoHourlyUv(lat: Double, lon: Double): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        try {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&hourly=uv_index&timezone=Europe%2FMadrid&forecast_days=4"
            val resp = httpGet(url, Charset.forName("UTF-8")) ?: return map
            val hourly = JSONObject(resp).optJSONObject("hourly") ?: return map
            val times = hourly.getJSONArray("time")
            val uvs = hourly.optJSONArray("uv_index") ?: return map
            for (i in 0 until times.length()) {
                val v = uvs.optDouble(i, 0.0)
                if (v.isNaN()) continue
                map[times.getString(i).substring(0, 13)] = v.roundToInt()
            }
        } catch (_: Exception) {}
        return map
    }

    private fun fetchOpenMeteoTides(lat: Double, lon: Double): Map<LocalDate, List<AstroEvent>> {
        val map = mutableMapOf<LocalDate, MutableList<AstroEvent>>()
        val coast = getNearestCoastPoint(lat, lon) ?: return map
        try {
            val url = "https://marine-api.open-meteo.com/v1/marine?latitude=${coast.marineLat}&longitude=${coast.marineLon}&hourly=sea_level_height_msl&timezone=Europe%2FMadrid&forecast_days=4"
            val resp = httpGet(url, Charset.forName("UTF-8")) ?: return map
            val hourly = JSONObject(resp).optJSONObject("hourly") ?: return map
            val times = hourly.getJSONArray("time")
            val levels = hourly.optJSONArray("sea_level_height_msl") ?: return map

            val n = times.length()
            val heights = DoubleArray(n) { idx -> levels.optDouble(idx, Double.NaN) }

            for (i in 1 until n - 1) {
                val y1 = heights[i - 1]
                val y2 = heights[i]
                val y3 = heights[i + 1]
                if (y1.isNaN() || y2.isNaN() || y3.isNaN()) continue

                val isHigh = (y2 > y1 && y2 >= y3) || (y2 >= y1 && y2 > y3)
                val isLow = (y2 < y1 && y2 <= y3) || (y2 <= y1 && y2 < y3)

                if (isHigh || isLow) {
                    val denom = (y1 - 2.0 * y2 + y3)
                    val deltaHours = if (abs(denom) > 1e-5) (0.5 * (y1 - y3) / denom).coerceIn(-0.5, 0.5) else 0.0
                    val peakVal = y2 - 0.25 * (y1 - y3) * deltaHours

                    val tStr = times.getString(i)
                    val date = LocalDate.parse(tStr.substring(0, 10))
                    val baseHour = tStr.substring(11, 13).toIntOrNull() ?: 0
                    val baseMin = tStr.substring(14, 16).toIntOrNull() ?: 0

                    var exactMins = (baseHour * 60 + baseMin + (deltaHours * 60.0).roundToInt())
                    var eventDate = date
                    if (exactMins < 0) {
                        exactMins += 1440
                        eventDate = date.minusDays(1)
                    } else if (exactMins >= 1440) {
                        exactMins -= 1440
                        eventDate = date.plusDays(1)
                    }

                    val fH = (exactMins / 60).coerceIn(0, 23)
                    val fM = (exactMins % 60).coerceIn(0, 59)
                    val title = if (isHigh) "Pleamar" else "Bajamar"
                    val sign = if (peakVal >= 0) "+" else ""
                    val heightFormatted = String.format(Locale.US, "%s%.2f m", sign, peakVal)

                    val dayList = map.getOrPut(eventDate) { mutableListOf() }
                    if (dayList.none { abs(it.exactMinute - exactMins) < 120 && it.title == title }) {
                        dayList.add(
                            AstroEvent(
                                hourInt = fH,
                                exactMinute = exactMins,
                                timeStr = String.format("%02d:%02d", fH, fM),
                                title = title,
                                details = "Nivel: $heightFormatted",
                                iconEmoji = if (isHigh) "🌊" else "🏖️",
                                isGoodPhoto = false
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {}
        return map
    }

    private fun fetchOpenMeteoHourlyWithSunMoonAndTides(
        lat: Double,
        lon: Double,
        preloadedJson: String? = null
    ): List<TimelineItem> {
        return try {
            val resp = preloadedJson ?: run {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                        "&hourly=temperature_2m,precipitation,precipitation_probability,weather_code,wind_speed_10m,wind_direction_10m,uv_index" +
                        "&daily=sunrise,sunset&timezone=auto&forecast_days=7"
                httpGet(url, Charset.forName("UTF-8"))
            } ?: return emptyList()
            val json = JSONObject(resp)
            val hourly = json.getJSONObject("hourly")
            val daily = json.optJSONObject("daily")

            val sunMap = mutableMapOf<LocalDate, MainActivityHelper.SunStaticInfo>()
            if (daily != null) {
                val dTimes = daily.getJSONArray("time")
                val rises = daily.getJSONArray("sunrise")
                val sets = daily.getJSONArray("sunset")
                for (i in 0 until dTimes.length()) {
                    val d = LocalDate.parse(dTimes.getString(i).substring(0, 10))
                    val rStr = rises.optString(i, "")
                    val sStr = sets.optString(i, "")
                    if (rStr.length >= 16 && sStr.length >= 16) {
                        val srH = rStr.substring(11, 13).toIntOrNull() ?: 7
                        val srM = rStr.substring(14, 16).toIntOrNull() ?: 30
                        val ssH = sStr.substring(11, 13).toIntOrNull() ?: 18
                        val ssM = sStr.substring(14, 16).toIntOrNull() ?: 30
                        sunMap[d] = MainActivityHelper.SunStaticInfo(srH, srM, srH * 60 + srM, ssH, ssM, ssH * 60 + ssM)
                    }
                }
            }

            val times = hourly.getJSONArray("time")
            val temps = hourly.getJSONArray("temperature_2m")
            val rains = hourly.getJSONArray("precipitation")
            val rainProbs = hourly.optJSONArray("precipitation_probability")
            val codes = hourly.getJSONArray("weather_code")
            val speeds = hourly.getJSONArray("wind_speed_10m")
            val dirs = hourly.optJSONArray("wind_direction_10m")
            val uvs = hourly.optJSONArray("uv_index")

            val result = mutableListOf<TimelineItem>()
            val nowDate = LocalDate.now()
            val maxDateExclusive = nowDate.plusDays(7)
            val nowHour = LocalTime.now().hour
            val diasSemana = listOf("Domingo", "Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado")
            val nearCoast = getNearestCoastPoint(lat, lon) != null
            val tidesMap = if (nearCoast) fetchOpenMeteoTides(lat, lon) else emptyMap()

            val mapByDate = mutableMapOf<LocalDate, MutableList<TimelineItem>>()

            for (i in 0 until times.length()) {
                val tStr = times.getString(i)
                val dateStr = tStr.substring(0, 10)
                val hourStr = tStr.substring(11, 13)
                val minStr = tStr.substring(14, 16)
                val hInt = hourStr.toIntOrNull() ?: 0
                val mInt = minStr.toIntOrNull() ?: 0
                val date = LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("yyyy-MM-dd"))

                if (date < nowDate || !date.isBefore(maxDateExclusive)) continue
                if (date == nowDate && hInt < nowHour) continue

                val dayLabel = when (date) {
                    nowDate -> "Hoy"
                    nowDate.plusDays(1) -> "Mañana (${diasSemana[date.dayOfWeek.value % 7]})"
                    else -> "${diasSemana[date.dayOfWeek.value % 7]} ${date.dayOfMonth}"
                }

                val temp = temps.optDouble(i, 0.0).roundToInt().toString()
                val rainMm = rains.optDouble(i, 0.0)
                val rainLiters = formatLiters(rainMm.toString())
                val rainProbRaw = if (rainProbs != null && i < rainProbs.length()) rainProbs.optDouble(i, -1.0) else -1.0
                val rainProbVal = if (rainProbRaw >= 0.0 && !rainProbRaw.isNaN()) rainProbRaw.roundToInt() else -1
                val icon = wmoCodeToEmoji(codes.optInt(i, 0))
                val spd = speeds.optDouble(i, 0.0).roundToInt()
                val deg = dirs?.optInt(i, 0) ?: 0
                val windStr = "${degreesToArrow(deg)} ${windSpeedToBars(spd)} $spd"
                val uvRaw = uvs?.optDouble(i, 0.0) ?: 0.0
                val uvVal = if (uvRaw.isNaN()) 0 else uvRaw.roundToInt()

                val listForDay = mapByDate.getOrPut(date) { mutableListOf() }
                listForDay.add(
                    TimelineItem(
                        dayLabel = dayLabel, hour = hourStr, sortMinute = hInt * 60 + mInt, timeStr = "",
                        isAstroEvent = false, astroTitle = "", astroDetails = "", iconEmoji = "", isGoodPhoto = false,
                        icon = icon, temp = temp, wind = windStr, rainLiters = rainLiters,
                        uv = uvVal, itemDate = date.toString(), rainProb = rainProbVal
                    )
                )
            }

            for ((date, dayItems) in mapByDate) {
                if (date < nowDate) continue
                val astroEvents = buildAstroAndTideEventsForDay(
                    date, lat, lon, nearCoast,
                    sunMap[date],
                    tidesMap[date]
                )
                for (astro in astroEvents) {
                    if (date == nowDate && astro.hourInt < nowHour) continue
                    dayItems.add(
                        TimelineItem(
                            dayLabel = dayItems.firstOrNull()?.dayLabel ?: "",
                            hour = String.format("%02d", astro.hourInt),
                            sortMinute = astro.exactMinute,
                            timeStr = astro.timeStr,
                            isAstroEvent = true,
                            astroTitle = astro.title,
                            astroDetails = astro.details,
                            iconEmoji = astro.iconEmoji,
                            isGoodPhoto = astro.isGoodPhoto,
                            icon = "", temp = "", wind = "", rainLiters = "",
                            itemDate = date.toString()
                        )
                    )
                }
                result.addAll(dayItems.sortedBy { it.sortMinute })
            }
            result
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun formatLiters(raw: String): String {
        val clean = raw.trim().replace(",", ".")
        if (clean.equals("Ip", ignoreCase = true)) return "0 l"
        val value = clean.toDoubleOrNull() ?: 0.0
        if (value <= 0.0) return ""
        if (value < 0.5) return "0 l"
        val rounded = value.roundToInt()
        if (rounded <= 0) return "0 l"
        return "$rounded l"
    }

    private data class AstroEvent(
        val hourInt: Int,
        val exactMinute: Int,
        val timeStr: String,
        val title: String,
        val details: String,
        val iconEmoji: String,
        val isGoodPhoto: Boolean
    )

    private fun buildAstroAndTideEventsForDay(
        date: LocalDate,
        lat: Double,
        lon: Double,
        nearCoast: Boolean,
        openMeteoSun: MainActivityHelper.SunStaticInfo?,
        openMeteoTides: List<AstroEvent>?
    ): List<AstroEvent> {
        val list = mutableListOf<AstroEvent>()
        val sun = openMeteoSun ?: MainActivityHelper.calculateSunTimesStatic(date, lat, lon)

        list.add(
            AstroEvent(
                hourInt = sun.sunriseHour.coerceIn(0, 23),
                exactMinute = sun.sunriseTotalMins,
                timeStr = String.format("%02d:%02d", sun.sunriseHour, sun.sunriseMin),
                title = "Salida del Sol",
                details = "",
                iconEmoji = "🌅",
                isGoodPhoto = false
            )
        )

        list.add(
            AstroEvent(
                hourInt = sun.sunsetHour.coerceIn(0, 23),
                exactMinute = sun.sunsetTotalMins,
                timeStr = String.format("%02d:%02d", sun.sunsetHour, sun.sunsetMin),
                title = "Puesta del Sol",
                details = "",
                iconEmoji = "🌇",
                isGoodPhoto = false
            )
        )

        val moonInfo = MainActivityHelper.calculateAccurateMoonData(date, lat, lon)
        val lunarWindow = MainActivityHelper.getLunarPhotoWindow(this)

        if (moonInfo.riseTotalMins >= 0) {
            val isMoonRiseGood = lunarWindow.isMoonriseGood(moonInfo.riseTotalMins, sun.sunsetTotalMins)
            list.add(
                AstroEvent(
                    hourInt = moonInfo.riseHour.coerceIn(0, 23),
                    exactMinute = moonInfo.riseTotalMins,
                    timeStr = moonInfo.riseTimeStr,
                    title = if (isMoonRiseGood) "Salida Luna (📷 ¡Óptima!)" else "Salida de la Luna",
                    details = "Azimut: ${moonInfo.riseAzimuth}° • ${moonInfo.phaseName} (${moonInfo.illumination}%)",
                    iconEmoji = moonInfo.phaseEmoji,
                    isGoodPhoto = isMoonRiseGood
                )
            )
        }

        if (moonInfo.setTotalMins >= 0) {
            val isMoonSetGood = lunarWindow.isMoonsetGood(moonInfo.setTotalMins, sun.sunriseTotalMins)
            list.add(
                AstroEvent(
                    hourInt = moonInfo.setHour.coerceIn(0, 23),
                    exactMinute = moonInfo.setTotalMins,
                    timeStr = moonInfo.setTimeStr,
                    title = if (isMoonSetGood) "Puesta Luna (📷 ¡Óptima!)" else "Puesta de la Luna",
                    details = "Fase: ${moonInfo.phaseName} (${moonInfo.illumination}%)",
                    iconEmoji = moonInfo.phaseEmoji,
                    isGoodPhoto = isMoonSetGood
                )
            )
        }

        if (nearCoast) {
            if (!openMeteoTides.isNullOrEmpty()) {
                list.addAll(openMeteoTides)
            } else {
                val tideShift = (date.dayOfYear * 50) % 720
                val pleamar1Mins = (330 + tideShift) % 1440
                val bajamar1Mins = (pleamar1Mins + 372) % 1440
                val pleamar2Mins = (bajamar1Mins + 372) % 1440
                val bajamar2Mins = (pleamar2Mins + 372) % 1440

                val tideEvents = listOf(
                    Triple(pleamar1Mins, "Pleamar", String.format("%02d:%02d", pleamar1Mins / 60, pleamar1Mins % 60)),
                    Triple(bajamar1Mins, "Bajamar", String.format("%02d:%02d", bajamar1Mins / 60, bajamar1Mins % 60)),
                    Triple(pleamar2Mins, "Pleamar", String.format("%02d:%02d", pleamar2Mins / 60, pleamar2Mins % 60)),
                    Triple(bajamar2Mins, "Bajamar", String.format("%02d:%02d", bajamar2Mins / 60, bajamar2Mins % 60))
                )

                for (tide in tideEvents) {
                    val h = tide.first / 60
                    val title = tide.second
                    list.add(
                        AstroEvent(
                            hourInt = h.coerceIn(0, 23),
                            exactMinute = tide.first,
                            timeStr = tide.third,
                            title = title,
                            details = "",
                            iconEmoji = if (title == "Pleamar") "🌊" else "🏖️",
                            isGoodPhoto = false
                        )
                    )
                }
            }
        }

        return list.sortedBy { it.exactMinute }
    }

    private fun parseHourlyPeriodArray(arr: JSONArray?): Map<String, String> {
        val map = mutableMapOf<String, String>()
        if (arr == null) return map
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val p = obj.optString("periodo", "")
            val v = obj.optString("value", "")
            if (p.isNotEmpty() && v.isNotEmpty()) map[p] = v
        }
        return map
    }

    private fun parseHourlyWindArray(arr: JSONArray?): Map<String, Pair<String, Int>> {
        val map = mutableMapOf<String, Pair<String, Int>>()
        if (arr == null) return map
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val p = obj.optString("periodo", "")
            val dirArr = obj.optJSONArray("direccion")
            val velArr = obj.optJSONArray("velocidad")
            if (p.isNotEmpty() && dirArr != null && velArr != null && dirArr.length() > 0 && velArr.length() > 0) {
                val dir = dirArr.optString(0, "C")
                val vel = velArr.optString(0, "0").toIntOrNull() ?: 0
                map[p] = Pair(dir, vel)
            }
        }
        return map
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    data class TimelineItem(
        val dayLabel: String,
        val hour: String,
        val sortMinute: Int,
        val timeStr: String,
        val isAstroEvent: Boolean,
        val astroTitle: String,
        val astroDetails: String,
        val iconEmoji: String,
        val isGoodPhoto: Boolean,
        val icon: String,
        val temp: String,
        val wind: String,
        val rainLiters: String,
        val uv: Int = 0,
        val itemDate: String = "",
        val rainProb: Int = -1
    )
}

object MainActivityHelper {
    const val PREF_LUNAR_SUNRISE_BEFORE_H = "lunar_sunrise_before_hours"
    const val PREF_LUNAR_SUNRISE_AFTER_H = "lunar_sunrise_after_hours"
    const val PREF_LUNAR_SUNSET_BEFORE_H = "lunar_sunset_before_hours"
    const val PREF_LUNAR_SUNSET_AFTER_H = "lunar_sunset_after_hours"
    const val DEFAULT_LUNAR_WINDOW_HOURS = 1.5f

    data class LunarPhotoWindow(
        val sunriseBeforeMins: Int,
        val sunriseAfterMins: Int,
        val sunsetBeforeMins: Int,
        val sunsetAfterMins: Int
    ) {
        fun isMoonriseGood(riseMins: Int, sunsetMins: Int): Boolean {
            if (riseMins < 0) return false
            var diff = riseMins - sunsetMins
            if (diff < -720) diff += 1440 else if (diff > 720) diff -= 1440
            return diff >= -sunsetBeforeMins && diff <= sunsetAfterMins
        }

        fun isMoonsetGood(setMins: Int, sunriseMins: Int): Boolean {
            if (setMins < 0) return false
            var diff = setMins - sunriseMins
            if (diff < -720) diff += 1440 else if (diff > 720) diff -= 1440
            return diff >= -sunriseBeforeMins && diff <= sunriseAfterMins
        }
    }

    fun getLunarPhotoWindow(context: Context?): LunarPhotoWindow {
        val prefs = context?.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val srBefore = ((prefs?.getFloat(PREF_LUNAR_SUNRISE_BEFORE_H, DEFAULT_LUNAR_WINDOW_HOURS)
            ?: DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f) * 60f).roundToInt()
        val srAfter = ((prefs?.getFloat(PREF_LUNAR_SUNRISE_AFTER_H, DEFAULT_LUNAR_WINDOW_HOURS)
            ?: DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f) * 60f).roundToInt()
        val ssBefore = ((prefs?.getFloat(PREF_LUNAR_SUNSET_BEFORE_H, DEFAULT_LUNAR_WINDOW_HOURS)
            ?: DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f) * 60f).roundToInt()
        val ssAfter = ((prefs?.getFloat(PREF_LUNAR_SUNSET_AFTER_H, DEFAULT_LUNAR_WINDOW_HOURS)
            ?: DEFAULT_LUNAR_WINDOW_HOURS).coerceIn(0f, 12f) * 60f).roundToInt()
        return LunarPhotoWindow(srBefore, srAfter, ssBefore, ssAfter)
    }

    data class CoastPoint(val name: String, val lat: Double, val lon: Double, val marineLat: Double, val marineLon: Double)
    val coastPoints = listOf(
        CoastPoint("Cádiz / San Fernando / Chiclana", 36.4600, -6.1800, 36.4500, -6.2800),
        CoastPoint("Bahía de Algeciras", 36.1400, -5.4500, 36.1200, -5.4000),
        CoastPoint("Costa de la Luz (Tarifa/Zahara)", 36.0100, -5.6000, 36.0000, -5.6500),
        CoastPoint("Costa Noroeste (Sanlúcar/Rota)", 36.7800, -6.3500, 36.7500, -6.4200)
    )

    fun getNearestCoastPoint(lat: Double, lon: Double): CoastPoint? {
        val r = 6371.0
        for (cp in coastPoints) {
            val dLat = Math.toRadians(cp.lat - lat)
            val dLon = Math.toRadians(cp.lon - lon)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat)) * cos(Math.toRadians(cp.lat)) * sin(dLon / 2).pow(2)
            val dist = 2.0 * r * asin(sqrt(a))
            if (dist <= 15.0) return cp
        }
        return null
    }

    data class AccurateMoonData(
        val phaseName: String,
        val phaseEmoji: String,
        val illumination: Int,
        val riseHour: Int,
        val riseMin: Int,
        val riseTotalMins: Int,
        val riseTimeStr: String,
        val riseAzimuth: Int,
        val setHour: Int,
        val setMin: Int,
        val setTotalMins: Int,
        val setTimeStr: String
    )

    data class SunStaticInfo(
        val sunriseHour: Int,
        val sunriseMin: Int,
        val sunriseTotalMins: Int,
        val sunsetHour: Int,
        val sunsetMin: Int,
        val sunsetTotalMins: Int
    )

    fun calculateSunTimesStatic(date: LocalDate, lat: Double, lon: Double): SunStaticInfo {
        val latRad = Math.toRadians(lat)
        val dayOfYear = date.dayOfYear
        val declination = 23.44 * sin(Math.toRadians(360.0 * (284 + dayOfYear) / 365.0))
        val declRad = Math.toRadians(declination)
        val cosHourAngle = -tan(latRad) * tan(declRad)
        val hourAngle = Math.toDegrees(acos(cosHourAngle.coerceIn(-1.0, 1.0)))
        val solarNoonUtc = 12.0 - (lon / 15.0)

        val zone = ZoneId.of("Europe/Madrid")
        val zdt = date.atStartOfDay(zone)
        val tzOffset = zdt.offset.totalSeconds / 3600.0

        val sunriseDecimal = solarNoonUtc - (hourAngle / 15.0) + tzOffset
        val sunsetDecimal = solarNoonUtc + (hourAngle / 15.0) + tzOffset

        val srH = sunriseDecimal.toInt().coerceIn(0, 23)
        val srM = ((sunriseDecimal - srH) * 60).toInt().coerceIn(0, 59)
        val ssH = sunsetDecimal.toInt().coerceIn(0, 23)
        val ssM = ((sunsetDecimal - ssH) * 60).toInt().coerceIn(0, 59)

        return SunStaticInfo(srH, srM, srH * 60 + srM, ssH, ssM, ssH * 60 + ssM)
    }

    fun calculateAccurateMoonData(date: LocalDate, lat: Double, lon: Double): AccurateMoonData {
        val zone = ZoneId.of("Europe/Madrid")
        val startOfDay = date.atStartOfDay(zone)

        var riseMins = -1
        var setMins = -1
        var riseAz = 90

        var prevAlt = getMoonAltAz(startOfDay, lat, lon).first
        val stepMins = 5
        for (m in stepMins..(24 * 60) step stepMins) {
            val t = startOfDay.plusMinutes(m.toLong())
            val (alt, az) = getMoonAltAz(t, lat, lon)
            if (prevAlt <= 0.0 && alt > 0.0 && riseMins == -1) {
                val denom = alt - prevAlt
                val frac = if (abs(denom) > 1e-6) (-prevAlt / denom).coerceIn(0.0, 1.0) else 0.0
                riseMins = ((m - stepMins) + frac * stepMins).roundToInt()
                riseAz = if (az.isNaN()) 90 else az.roundToInt()
            }
            if (prevAlt >= 0.0 && alt < 0.0 && setMins == -1) {
                val denom = prevAlt - alt
                val frac = if (abs(denom) > 1e-6) (prevAlt / denom).coerceIn(0.0, 1.0) else 0.0
                setMins = ((m - stepMins) + frac * stepMins).roundToInt()
            }
            prevAlt = alt
        }

        val midDay = startOfDay.plusHours(12)
        val (illum, phaseAngle) = getMoonIlluminationAndPhase(midDay)
        val (name, emoji) = when {
            illum < 3 -> Pair("Nueva", "🌑")
            phaseAngle < 180.0 && illum < 45 -> Pair("Creciente", "🌒")
            phaseAngle < 180.0 && illum in 45..55 -> Pair("Cuarto Creciente", "🌓")
            phaseAngle < 180.0 -> Pair("Gibosa Creciente", "🌔")
            illum > 97 -> Pair("Llena", "🌕")
            phaseAngle >= 180.0 && illum > 55 -> Pair("Gibosa Menguante", "🌖")
            phaseAngle >= 180.0 && illum in 45..55 -> Pair("Cuarto Menguante", "🌗")
            else -> Pair("Menguante", "🌘")
        }

        val rH = if (riseMins >= 0) (riseMins / 60).coerceIn(0, 23) else 0
        val rM = if (riseMins >= 0) (riseMins % 60).coerceIn(0, 59) else 0
        val sH = if (setMins >= 0) (setMins / 60).coerceIn(0, 23) else 0
        val sM = if (setMins >= 0) (setMins % 60).coerceIn(0, 59) else 0

        return AccurateMoonData(
            phaseName = name,
            phaseEmoji = emoji,
            illumination = illum,
            riseHour = rH,
            riseMin = rM,
            riseTotalMins = riseMins,
            riseTimeStr = if (riseMins >= 0) String.format("%02d:%02d", rH, rM) else "--:--",
            riseAzimuth = riseAz,
            setHour = sH,
            setMin = sM,
            setTotalMins = setMins,
            setTimeStr = if (setMins >= 0) String.format("%02d:%02d", sH, sM) else "--:--"
        )
    }

    private fun toDaysJ2000(zdt: ZonedDateTime): Double {
        val epochSec = zdt.toEpochSecond()
        return (epochSec - 946728000.0) / 86400.0
    }

    fun getMoonAltAz(zdt: ZonedDateTime, lat: Double, lon: Double): Pair<Double, Double> {
        val d = toDaysJ2000(zdt)
        val L = Math.toRadians((218.316 + 13.176396 * d) % 360.0)
        val M = Math.toRadians((134.963 + 13.064993 * d) % 360.0)
        val F = Math.toRadians((93.272 + 13.229350 * d) % 360.0)
        val D = Math.toRadians((297.850 + 12.190749 * d) % 360.0)

        val lonEcl = L + Math.toRadians(
            6.289 * sin(M) +
                    1.274 * sin(2.0 * D - M) +
                    0.658 * sin(2.0 * D) +
                    0.214 * sin(2.0 * M) -
                    0.186 * sin(Math.toRadians((357.529 + 0.98560028 * d) % 360.0))
        )
        val latEcl = Math.toRadians(5.128 * sin(F) + 0.280 * sin(M + F) + 0.277 * sin(M - F))

        val e = Math.toRadians(23.439 - 0.00000036 * d)

        val ra = atan2(sin(lonEcl) * cos(e) - tan(latEcl) * sin(e), cos(lonEcl))
        val dec = asin((sin(latEcl) * cos(e) + cos(latEcl) * sin(e) * sin(lonEcl)).coerceIn(-1.0, 1.0))

        val gmst = (280.46061837 + 360.98564736629 * d) % 360.0
        val lst = Math.toRadians((gmst + lon + 360.0) % 360.0)
        val ha = lst - ra

        val latRad = Math.toRadians(lat)
        val sinAlt = sin(latRad) * sin(dec) + cos(latRad) * cos(dec) * cos(ha)
        val alt = Math.toDegrees(asin(sinAlt.coerceIn(-1.0, 1.0)))

        val y = sin(ha)
        val x = cos(ha) * sin(latRad) - tan(dec) * cos(latRad)
        val az = (Math.toDegrees(atan2(y, x)) + 180.0 + 360.0) % 360.0

        return Pair(alt - 0.125, az)
    }

    private fun getMoonIlluminationAndPhase(zdt: ZonedDateTime): Pair<Int, Double> {
        val d = toDaysJ2000(zdt)
        val D = (297.850 + 12.190749 * d) % 360.0
        val normD = if (D < 0) D + 360.0 else D
        val rawIllum = (1.0 - cos(Math.toRadians(normD))) / 2.0 * 100.0
        val illum = if (rawIllum.isNaN()) 50 else rawIllum.roundToInt().coerceIn(0, 100)
        return Pair(illum, normD)
    }
}