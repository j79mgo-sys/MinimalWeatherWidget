package com.jmgo.minimalweatherwidget

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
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

    private lateinit var appPalette: AppThemeHelper.AppPalette
    private lateinit var rootLayout: FrameLayout
    private lateinit var swipeRefreshLayout: SwipeRefreshLayout
    private lateinit var contentLayout: LinearLayout
    private lateinit var stickyContainer: LinearLayout
    private lateinit var btnStarSticky: TextView
    private lateinit var btnRefreshSticky: TextView
    private lateinit var stickyTitle: TextView
    private lateinit var stickyHeaderDay: TextView
    private lateinit var stickyTimeView: TextView
    private lateinit var favChipsScroll: HorizontalScrollView
    private lateinit var favChipsBar: LinearLayout
    private lateinit var dayNavBar: LinearLayout
    private val dayNavChips = mutableListOf<TextView>()
    private var activeDayChipIndex: Int = -1
    private var pendingScrollToTop: Boolean = true
    private var pendingOpenEarthquakes: Boolean = false
    private var pendingOpenWarnings: Boolean = false
    private var earthquakesCardView: View? = null
    private var earthquakesExpandAction: (() -> Unit)? = null
    private var earthquakesReloadTrigger: ((Boolean) -> Unit)? = null
    private var openEarthquakesFichaAction: (() -> Unit)? = null
    private var openWarningsFichaAction: (() -> Unit)? = null
    private var activeFichaDialog: Dialog? = null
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
    private var waitingForBgPermissionResult = false
    private var activeDisclosureDialog: AlertDialog? = null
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
        if (hasForegroundLocationPermission() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            !hasBackgroundLocationPermission() &&
            !getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                .getBoolean("asked_background_location", false)
        ) {
            // Mostrar primero el paso de ubicación en segundo plano antes de cargar datos
            checkAndRequestBackgroundLocationPermission(loadDataOnFinish = true)
        } else {
            finishPermissionFlowAndLoad()
        }
    }

    private fun finishPermissionFlowAndLoad() {
        permissionFlowDone = true
        val force = pendingForceRefresh
        pendingForceRefresh = false
        LocationUpdateReceiver.syncLocationUpdates(this)
        checkCacheAndLoadData(forceRefresh = force)
        maybeRequestInitialNotificationPermission()
    }

    private fun maybeRequestInitialNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_initial_notifications_v1", false)) return
        prefs.edit().putBoolean("asked_initial_notifications_v1", true).apply()

        scrollView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return@postDelayed
            AlertDialog.Builder(this)
                .setTitle(AppLang.tr(this, "🔔 Activar notificaciones", "🔔 Enable notifications"))
                .setMessage(
                    AppLang.tr(
                        this,
                        "Permite las notificaciones para ver la temperatura actual en la barra de estado y recibir avisos de lluvia próxima, alertas oficiales AEMET y terremotos cercanos.\n\nPuedes personalizarlas o desactivarlas cuando quieras en Ajustes.",
                        "Allow notifications to see the current temperature in the status bar and receive upcoming rain alerts, official AEMET warnings, and nearby earthquakes.\n\nYou can customize or disable them anytime in Settings."
                    )
                )
                .setPositiveButton(AppLang.tr(this, "Permitir", "Allow")) { d, _ ->
                    d.dismiss()
                    checkAndRequestNotificationPermission()
                }
                .setNegativeButton(AppLang.tr(this, "Ahora no", "Not now")) { d, _ ->
                    d.dismiss()
                }
                .show()
        }, 700L)
    }

    private fun hasForegroundLocationPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasBackgroundLocationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun startLocationPermissionFlow() {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        if (hasForegroundLocationPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !hasBackgroundLocationPermission() &&
                !prefs.getBoolean("asked_background_location", false)
            ) {
                checkAndRequestBackgroundLocationPermission(loadDataOnFinish = true)
            } else {
                finishPermissionFlowAndLoad()
            }
            return
        }

        val disclosureResponded = prefs.getBoolean("location_disclosure_responded", false)
        if (!disclosureResponded) {
            showLocationProminentDisclosure(
                onAccepted = {
                    prefs.edit().putBoolean("location_disclosure_responded", true).apply()
                    requestPermissionLauncher.launch(
                        arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)
                    )
                },
                onRejected = {
                    prefs.edit()
                        .putBoolean("location_disclosure_responded", true)
                        .putBoolean("asked_background_location", true)
                        .putBoolean("manual_location", true)
                        .apply()
                    finishPermissionFlowAndLoad()
                }
            )
        } else {
            finishPermissionFlowAndLoad()
        }
    }

    private fun showLocationProminentDisclosure(
        onAccepted: () -> Unit,
        onRejected: () -> Unit
    ) {
        activeDisclosureDialog?.dismiss()
        activeDisclosureDialog = AlertDialog.Builder(this)
            .setTitle("Uso de tu ubicación")
            .setMessage(
                "Minimal Weather Widget recopila datos de ubicación aproximada para mostrar la previsión meteorológica local y actualizar automáticamente el widget de la pantalla de inicio y los avisos meteorológicos y sísmicos, incluso cuando la aplicación está cerrada o no está en uso.\n\n" +
                    "Si aceptas, a continuación el sistema te pedirá permiso para acceder a tu ubicación. Si rechazas, podrás elegir cualquier localidad manualmente."
            )
            .setPositiveButton("Aceptar") { dialog, _ ->
                dialog.dismiss()
                activeDisclosureDialog = null
                onAccepted()
            }
            .setNegativeButton("Rechazar") { dialog, _ ->
                dialog.dismiss()
                activeDisclosureDialog = null
                onRejected()
            }
            .setCancelable(false)
            .show()
    }

    private fun checkAndRequestBackgroundLocationPermission(loadDataOnFinish: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (hasForegroundLocationPermission() && !hasBackgroundLocationPermission()) {
                val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                val askedBg = prefs.getBoolean("asked_background_location", false)
                if (!askedBg) {
                    activeDisclosureDialog?.dismiss()
                    activeDisclosureDialog = AlertDialog.Builder(this)
                        .setTitle("Ubicación en segundo plano")
                        .setMessage(
                            "Minimal Weather Widget recopila datos de ubicación aproximada para actualizar automáticamente el widget de la pantalla de inicio y los avisos meteorológicos y sísmicos cuando cambies de localidad, incluso cuando la aplicación está cerrada o no está en uso.\n\n" +
                                "Si aceptas, selecciona «Permitir todo el tiempo» en la siguiente pantalla."
                        )
                        .setPositiveButton("Aceptar") { dialog, _ ->
                            dialog.dismiss()
                            activeDisclosureDialog = null
                            prefs.edit().putBoolean("asked_background_location", true).apply()
                            waitingForBgPermissionResult = loadDataOnFinish
                            requestPermissions(
                                arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
                                REQ_CODE_BG_LOCATION
                            )
                        }
                        .setNegativeButton("Rechazar") { dialog, _ ->
                            dialog.dismiss()
                            activeDisclosureDialog = null
                            prefs.edit().putBoolean("asked_background_location", true).apply()
                            if (loadDataOnFinish) {
                                finishPermissionFlowAndLoad()
                            }
                        }
                        .setCancelable(false)
                        .show()
                    return
                }
            }
        }
        if (loadDataOnFinish) {
            finishPermissionFlowAndLoad()
        }
    }

    private fun requestGpsModeWithDisclosure(onReadyWithoutPrompt: () -> Unit) {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        if (hasForegroundLocationPermission()) {
            onReadyWithoutPrompt()
            return
        }
        showLocationProminentDisclosure(
            onAccepted = {
                prefs.edit()
                    .putBoolean("location_disclosure_responded", true)
                    .putBoolean("asked_background_location", false)
                    .putBoolean("manual_location", false)
                    .putLong("last_fetch_time", 0L)
                    .putLong("last_hourly_fetch_time", 0L)
                    .remove("cached_hourly_json")
                    .remove("cached_hourly_date")
                    .commit()
                pendingForceRefresh = true
                requestPermissionLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            },
            onRejected = {
                // El usuario rechazó la ubicación; se mantiene la localidad actual sin pedir permiso del sistema
            }
        )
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
        AppLang.refresh(this)
        appPalette = AppThemeHelper.getPalette(this)
        AppThemeHelper.applySystemBars(this)
        wasBgLocationGranted = hasBackgroundLocationPermission()

        WeatherNotificationHelper.scheduleOrCancelWorker(this)
        WeatherNotificationHelper.updatePersistentCurrentNotification(this)
        WeatherWidgetWorker.schedulePeriodicWork(this)
        LocationUpdateReceiver.syncLocationUpdates(this)

        if (savedInstanceState == null) {
            checkCurrentAlertsIntent(intent)
        }

        // Al abrir la app siempre empezamos arriba del todo, salvo notificación directa de sismo o aviso AEMET
        if (savedInstanceState == null) {
            intent?.removeExtra(WeatherWidgetProvider.EXTRA_TARGET_DAY_INDEX)
            if (intent?.getBooleanExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES, false) == true) {
                pendingOpenEarthquakes = true
                pendingScrollToTop = true
                intent?.removeExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES)
            } else if (intent?.getBooleanExtra(AemetWarningsHelper.EXTRA_OPEN_AEMET_WARNINGS, false) == true) {
                pendingOpenWarnings = true
                pendingScrollToTop = true
                intent?.removeExtra(AemetWarningsHelper.EXTRA_OPEN_AEMET_WARNINGS)
            } else {
                pendingScrollToTop = true
            }
        }

        // Al pulsar el widget respetamos la caché de 1 hora para evitar descargas innecesarias
        if (savedInstanceState == null &&
            intent?.getBooleanExtra(WeatherWidgetProvider.EXTRA_REFRESH_FROM_WIDGET, false) == true
        ) {
            intent?.removeExtra(WeatherWidgetProvider.EXTRA_REFRESH_FROM_WIDGET)
        }

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(appPalette.screenBg)
        }

        swipeRefreshLayout = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(
                appPalette.accentBlue,
                Color.parseColor("#3182CE")
            )
            setProgressBackgroundColorSchemeColor(appPalette.cardBg)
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

        stickyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(appPalette.stickyBg)
            setPadding(dp(16), dp(36), dp(16), dp(8))
            elevation = dp(4).toFloat()
        }

        // Fila 1 (Fija): Nombre de ubicación + Estrella favorita
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(2))
        }

        stickyTitle = TextView(this).apply {
            id = android.R.id.text1
            text = AppLang.tr(this@MainActivity, "Cargando...", "Loading...")
            textSize = 19f
            setTextColor(appPalette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }

        btnStarSticky = TextView(this).apply {
            text = "☆"
            textSize = 24f
            setTextColor(appPalette.textMuted)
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

        // Fila 2 (Fija): Hora de actualización + botón compartir + botón de refresco manual
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        stickyTimeView = TextView(this).apply {
            text = ""
            textSize = 12f
            setTextColor(appPalette.textMuted)
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1.0f
            )
        }

        val btnShareSticky = TextView(this).apply {
            text = "📤"
            contentDescription = AppLang.tr(this@MainActivity, "Compartir previsión", "Share forecast")
            textSize = 13f
            setTextColor(appPalette.accentBlue)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = GradientDrawable().apply {
                setColor(appPalette.accentBlueBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), appPalette.accentBlueBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val p = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                val lat = p.getFloat("lat", 36.4578f).toDouble()
                val lon = p.getFloat("lon", -5.9272f).toDouble()
                val city = currentCityName.ifBlank { p.getString("city", "Medina Sidonia") ?: "Medina Sidonia" }
                FavoritesCompareAndShareHelper.showShareForecastDialog(
                    activity = this@MainActivity,
                    palette = appPalette,
                    city = city,
                    lat = lat,
                    lon = lon,
                    hourlyItems = lastLoadedItems
                )
            }
        }

        btnRefreshSticky = TextView(this).apply {
            text = AppLang.tr(this@MainActivity, "🔄 Actualizar", "🔄 Refresh")
            textSize = 12f
            setTextColor(appPalette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(appPalette.accentBlueBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), appPalette.accentBlueBorder)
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
        row2.addView(btnShareSticky)
        row2.addView(btnRefreshSticky)

        // Barra horizontal de acceso rápido a ciudades favoritas (se inserta en la zona con scroll)
        favChipsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        favChipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 0, 0, dp(6))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(favChipsBar)
        }

        // Fila 3 (Fija): Barra rápida de días (Hoy + resto de días, sin botón F)
        dayNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        stickyHeaderDay = TextView(this).apply {
            text = ""
            textSize = 15f
            setTextColor(appPalette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, 0)
            visibility = TextView.GONE
        }

        stickyContainer.addView(row1)
        stickyContainer.addView(row2)
        stickyContainer.addView(dayNavBar)
        stickyContainer.addView(stickyHeaderDay)
        rebuildFavChipsBar()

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

        startLocationPermissionFlow()
    }

    // La app ya estaba abierta y el usuario pulsa el widget o una notificación
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        checkCurrentAlertsIntent(intent)
        intent.removeExtra(WeatherWidgetProvider.EXTRA_TARGET_DAY_INDEX)
        if (intent.getBooleanExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES, false)) {
            intent.removeExtra(EarthquakeHelper.EXTRA_OPEN_EARTHQUAKES)
            val openAction = openEarthquakesFichaAction
            if (openAction != null) {
                openAction.invoke()
            } else {
                pendingOpenEarthquakes = true
            }
        } else if (intent.getBooleanExtra(AemetWarningsHelper.EXTRA_OPEN_AEMET_WARNINGS, false)) {
            intent.removeExtra(AemetWarningsHelper.EXTRA_OPEN_AEMET_WARNINGS)
            val openAction = openWarningsFichaAction
            if (openAction != null) {
                openAction.invoke()
            } else {
                pendingOpenWarnings = true
            }
            if (permissionFlowDone) {
                checkCacheAndLoadData(forceRefresh = true)
            }
        } else {
            // Al abrir la app desde cualquier parte del widget o el icono, situarla arriba del todo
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
            val shouldFinishFlow = waitingForBgPermissionResult
            waitingForBgPermissionResult = false
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                wasBgLocationGranted = true
                LocationUpdateReceiver.syncLocationUpdates(this, forceReRegister = true)
                WeatherWidgetProvider.requestRefresh(this)
            }
            if (shouldFinishFlow || !permissionFlowDone) {
                finishPermissionFlowAndLoad()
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

    override fun onDestroy() {
        activeDisclosureDialog?.dismiss()
        activeDisclosureDialog = null
        activeFichaDialog?.dismiss()
        activeFichaDialog = null
        super.onDestroy()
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
        val starColor = if (isFav) Color.parseColor("#D69E2E") else appPalette.textMuted

        if (::btnStarSticky.isInitialized) {
            btnStarSticky.text = starText
            btnStarSticky.setTextColor(starColor)
        }
        rebuildFavChipsBar()
    }

    private fun rebuildFavChipsBar() {
        if (!::favChipsScroll.isInitialized || !::favChipsBar.isInitialized) return
        val favs = getFavoriteTowns()
        if (favs.isEmpty()) {
            favChipsScroll.visibility = View.GONE
            return
        }
        favChipsScroll.visibility = View.VISIBLE
        favChipsBar.removeAllViews()

        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val isManual = prefs.getBoolean("manual_location", false)

        fun addChip(label: String, isActive: Boolean, onClick: () -> Unit) {
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                setTextColor(if (isActive) appPalette.chipActiveText else appPalette.textSecondary)
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = GradientDrawable().apply {
                    setColor(if (isActive) appPalette.chipActiveBg else appPalette.chipBg)
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), if (isActive) appPalette.chipActiveBg else appPalette.chipBorder)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
            favChipsBar.addView(chip)
        }

        addChip("📍 GPS", !isManual) {
            requestGpsModeWithDisclosure {
                prefs.edit().putBoolean("manual_location", false).apply()
                LocationUpdateReceiver.syncLocationUpdates(this)
                checkCacheAndLoadData(forceRefresh = true)
            }
        }

        // Botón comparativo de todas las localidades (GPS + favoritos)
        val compareChip = TextView(this).apply {
            text = AppLang.tr(this@MainActivity, "📊 Comparar", "📊 Compare")
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            setTextColor(appPalette.accentBlue)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                setColor(appPalette.accentBlueBg)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), appPalette.accentBlueBorder)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val curLat = prefs.getFloat("lat", 36.4578f).toDouble()
                val curLon = prefs.getFloat("lon", -5.9272f).toDouble()
                FavoritesCompareAndShareHelper.showFavoritesComparisonDialog(
                    activity = this@MainActivity,
                    palette = appPalette,
                    currentCity = currentCityName,
                    currentLat = curLat,
                    currentLon = curLon,
                    isManualLocation = isManual,
                    favorites = favs,
                    onSelectTown = { target ->
                        if (target.isGps) {
                            requestGpsModeWithDisclosure {
                                prefs.edit().putBoolean("manual_location", false).apply()
                                LocationUpdateReceiver.syncLocationUpdates(this@MainActivity)
                                checkCacheAndLoadData(forceRefresh = true)
                            }
                        } else {
                            prefs.edit()
                                .putBoolean("manual_location", true)
                                .putString("city", target.name)
                                .putString("code", target.code)
                                .putFloat("lat", target.lat.toFloat())
                                .putFloat("lon", target.lon.toFloat())
                                .apply()
                            LocationUpdateReceiver.stopLocationUpdates(this@MainActivity)
                            WeatherWidgetProvider.syncHeaderFromApp(this@MainActivity, target.name, "--", 0, "--")
                            checkCacheAndLoadData(forceRefresh = true)
                        }
                    }
                )
            }
        }
        favChipsBar.addView(compareChip)

        for (fav in favs) {
            val active = isManual && currentCityName.equals(fav.name, ignoreCase = true)
            addChip("★ ${fav.name}", active) {
                prefs.edit()
                    .putBoolean("manual_location", true)
                    .putString("city", fav.name)
                    .putString("code", fav.code)
                    .putFloat("lat", fav.lat.toFloat())
                    .putFloat("lon", fav.lon.toFloat())
                    .apply()
                LocationUpdateReceiver.stopLocationUpdates(this)
                WeatherWidgetProvider.syncHeaderFromApp(this, fav.name, "--", 0, "--")
                checkCacheAndLoadData(forceRefresh = true)
            }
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
                        requestGpsModeWithDisclosure {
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

    private fun showHelpManualDialog() {
        var showingEn = AppLang.isEnglish(this)
        val hColor = if (appPalette.isDark) "#60A5FA" else "#2B6CB0"

        val htmlEs = """
            <h3>📖 MANUAL Y GUÍA DE USO</h3>
            <p><b>Minimal Weather Widget</b> combina previsión meteorológica de 7 días (Open-Meteo), radar de lluvia en vivo, calidad del aire y polen, mar y mareas, astronomía lunar avanzada con brújula, sismología global, comparador de favoritos, notificaciones inteligentes y <b>tres widgets personalizables</b>. Funciona en todo el mundo con zona horaria automática, idioma bilingüe (Español / English) y, en localidades de España, avisos oficiales de AEMET y estado de embalses.</p>

            <hr/>

            <h4 style="color:$hColor;">1. 📍 UBICACIÓN MUNDIAL, FAVORITOS Y COMPARTIR</h4>
            <ul>
              <li><b>GPS (📍) y búsqueda mundial</b>: Detecta tu ubicación automáticamente o busca cualquier ciudad del mundo con ajuste automático de su zona horaria.</li>
              <li><b>Favoritos (★) y cambio rápido</b>: Guarda tus localidades con ★ para alternar con un solo toque desde la cabecera entre GPS y tus ciudades favoritas.</li>
              <li><b>Comparar localidades (📊)</b>: Disponible en la barra de favoritos para comparar de un vistazo la previsión de <b>Hoy</b> o del <b>Fin de semana</b> entre todas tus ciudades guardadas.</li>
              <li><b>Compartir (📤) y Actualizar (🔄)</b>: Comparte el resumen de hoy, del fin de semana o la ficha lunar en un toque. Desliza hacia abajo o pulsa 🔄 para forzar una descarga inmediata (en uso normal se respeta una caché eficiente de 1 hora).</li>
            </ul>

            <h4 style="color:$hColor;">2. 📱 TRES WIDGETS PERSONALIZABLES</h4>
            <ul>
              <li><b>Widget 7 Días (4×2)</b>: Viento (medio o rachas máx.), Tª máx./mín., lluvia, 4.ª fila personalizable (<b>UV</b>, <b>Deporte</b> o <b>Ambos</b>) y cámara lunar 📷 filtrada por nubes.</li>
              <li><b>Widget «4 días + 24h» (4×2)</b>: Primeros 4 días y, al deslizar, previsión de las próximas 24 horas en columnas de 3 h (medias de viento, Tª, lluvia y UV).</li>
              <li><b>Widget «4 días Interactivo» (4×2)</b>: Muestra 4 días a la izquierda y permite <b>pulsar cualquier día</b> para desplegar a la derecha su previsión por tramos horarios (7 franjas: 0–3, 4–7, 8–10, 11–13, 14–16, 17–19 y 20–23 h).</li>
              <li><b>Instalación y estilo</b>: Añade cualquier widget desde ⚙️ Ajustes (<b>➕ Añadir widget a la pantalla de inicio</b>) y configura tema (Claro, Oscuro o Automático), opacidad del fondo (0%–100%), viento máximo y 4.ª fila.</li>
            </ul>

            <h4 style="color:$hColor;">3. 🗂️ PANEL DE FICHAS, RADAR, MAR Y AIRE</h4>
            <ul>
              <li><b>Radar en vivo y Mapas (🗺️)</b>: Radar de lluvia animado centrado en tu ubicación (RainViewer + OpenStreetMap) junto con mapas oficiales de AEMET e IGN.</li>
              <li><b>Detalle por horas y barra de 7 días</b>: Salta rápidamente entre días y toca cualquier hora para ver sensación térmica, rachas, humedad, punto de rocío, nubosidad por capas (bajas/medias/altas) y presión barométrica con tendencia.</li>
              <li><b>🌊 Costa y mar</b>: En localidades costeras muestra pleamares/bajamares, temperatura del agua del mar y altura/periodo del oleaje.</li>
              <li><b>🌫️ Aire, Calima y Polen</b>: Tarjeta plegable con ICA Europeo, polvo sahariano (calima actual y pico 24 h), PM10/PM2.5 y niveles de polen.</li>
              <li><b>⚠️ Avisos AEMET y 🏞️ Embalses (España)</b>: En ubicaciones de España se muestran automáticamente los avisos oficiales de AEMET, los embalses cercanos (MITECO) y el explorador nacional (🏞️). Fuera de España se ocultan automáticamente.</li>
            </ul>

            <h4 style="color:$hColor;">4. 🌙 FICHA LUNA, BRÚJULA Y 📷 FOTO LUNAR</h4>
            <ul>
              <li><b>🌙 Tarjeta Luna y pantalla completa</b>: Disco lunar realista con % exacto de iluminación y orientación, acimut/elevación actuales, gráfico de arco lunar y cuenta atrás (escaneo de 30 días) hacia la próxima ventana óptima.</li>
              <li><b>🧭 Brújula de horizonte</b>: Apunta el móvil hacia el horizonte para localizar en vivo la dirección de la Luna o su salida/puesta, con guía de calibración en ocho (∞).</li>
              <li><b>📷 Cámara lunar inteligente</b>: Cruza tu ventana solar/lunar configurable con la nubosidad prevista: <b>📷 ¡Óptima!</b> (&lt;40%), <b>📷⛅</b> (40–74%) o <b>📷☁️</b> (≥75%). Pulsa cualquier evento 📷 para ver nubes por capas, acimutes y crepúsculos.</li>
            </ul>

            <h4 style="color:$hColor;">5. 🏃 DEPORTE AL AIRE LIBRE Y 🌋 TERREMOTOS</h4>
            <ul>
              <li><b>Semáforo deportivo (🏃)</b>: Evalúa cada hora diurna según tus umbrales personales de temperatura, viento, lluvia y UV.</li>
              <li><b>🌋 Terremotos</b>: Sismos recientes (<b>Cercanos</b>, <b>España</b> y <b>Mundo</b> vía EMSC/USGS + IGN) con ficha detallada, mapa, avisos configurables e indicador discreto 🌋 en los widgets.</li>
            </ul>

            <h4 style="color:$hColor;">6. ⚙️ AJUSTES, IDIOMA, AVISOS Y VERSIÓN WEB</h4>
            <ul>
              <li><b>🎨 Apariencia e Idioma</b>: Configura el tema de la app (Claro / Oscuro / Automático) y el idioma (<b>Automático / Español / English</b>).</li>
              <li><b>📌 Notificaciones en tiempo real</b>: Notificación permanente (Tª actual y UV ≥ 3), aviso de <b>lluvia inminente</b> (1–24 h de antelación) y avisos oficiales AEMET al instante (en España).</li>
              <li><b>🔔 Avisos para mañana y silencio nocturno</b>: 11 condiciones configurables, hora exacta del resumen diario y horario silencioso nocturno.</li>
              <li><b>🌐 Versión Web</b>: Abre o comparte la versión Web / PWA directamente desde la cabecera.</li>
            </ul>
        """.trimIndent()

        val htmlEn = """
            <h3>📖 USER MANUAL &amp; GUIDE</h3>
            <p><b>Minimal Weather Widget</b> combines 7-day weather forecasts (Open-Meteo), live rain radar, air quality &amp; pollen, sea &amp; tides, advanced lunar astronomy with compass, global earthquakes, favorites comparison, smart notifications and <b>three customizable widgets</b>. Works worldwide with automatic time zones, bilingual support (English / Spanish), and official AEMET warnings &amp; reservoirs when viewing locations in Spain.</p>

            <hr/>

            <h4 style="color:$hColor;">1. 📍 WORLDWIDE LOCATION, FAVORITES &amp; SHARING</h4>
            <ul>
              <li><b>GPS (📍) &amp; global search</b>: Automatically uses your location or lets you search any city worldwide with automatic local time zone detection.</li>
              <li><b>Favorites (★) &amp; quick switch</b>: Star your favorite places to switch between GPS and saved cities in one tap from the header chips.</li>
              <li><b>Compare locations (📊)</b>: Available in the favorites bar to compare <b>Today</b> or <b>Weekend</b> weather across all your saved cities at a glance.</li>
              <li><b>Share (📤) &amp; Refresh (🔄)</b>: Share today's summary, weekend outlook or the Moon card in one tap. Pull down or tap 🔄 to force an immediate update (normal use respects an efficient 1-hour cache).</li>
            </ul>

            <h4 style="color:$hColor;">2. 📱 THREE CUSTOMIZABLE WIDGETS</h4>
            <ul>
              <li><b>7-Day Widget (4×2)</b>: Daily wind (average or max gusts), max/min temperature, rain, customizable 4th row (<b>UV</b>, <b>Sport</b> or <b>Both</b>) and cloud-filtered moon photo icon 📷.</li>
              <li><b>«4 Days + 24h» Widget (4×2)</b>: First 4 days plus a swipeable view of the next 24 hours in 3-hour columns (wind, temperature, rain and UV averages).</li>
              <li><b>«4 Days Interactive» Widget (4×2)</b>: Shows 4 days on the left; <b>tap any day</b> to expand its 7 time-slot hourly breakdown on the right (0–3, 4–7, 8–10, 11–13, 14–16, 17–19 and 20–23 h).</li>
              <li><b>Easy setup &amp; styling</b>: Add any widget directly from ⚙️ Settings (<b>➕ Add widget to home screen</b>) and customize theme (Light, Dark or Auto), background opacity (0%–100%), max wind gusts and 4th row.</li>
            </ul>

            <h4 style="color:$hColor;">3. 🗂️ INFO CARDS, RADAR, SEA &amp; AIR</h4>
            <ul>
              <li><b>Live Radar &amp; Maps (🗺️)</b>: Animated rain radar centered on your location (RainViewer + OpenStreetMap) plus official weather and seismic map links.</li>
              <li><b>Hourly detail &amp; 7-day bar</b>: Jump quickly between days and tap any hour to expand feels-like temperature, gusts, humidity, dew point, cloud layers (low/mid/high) and barometric pressure trend.</li>
              <li><b>🌊 Coast &amp; Sea</b>: In coastal locations shows high/low tides, sea water temperature and wave height/period.</li>
              <li><b>🌫️ Air Quality, Dust &amp; Pollen</b>: Collapsible card with European AQI, Saharan dust (current and 24 h peak), PM10/PM2.5 and pollen levels.</li>
              <li><b>⚠️ AEMET Warnings &amp; 🏞️ Reservoirs (Spain)</b>: Automatically shown for locations in Spain (official AEMET weather alerts, nearby MITECO reservoirs and the 🏞️ national reservoir explorer), and automatically hidden outside Spain.</li>
            </ul>

            <h4 style="color:$hColor;">4. 🌙 MOON CARD, COMPASS &amp; 📷 LUNAR PHOTO</h4>
            <ul>
              <li><b>🌙 Moon Card &amp; Fullscreen</b>: Realistic lunar disk with exact illumination % and orientation, current azimuth/elevation, elevation arc chart and a 30-day scan countdown to the next optimal photo window.</li>
              <li><b>🧭 Horizon Compass</b>: Point your phone toward the horizon to find the Moon's live position or rise/set azimuth, including a figure-8 (∞) calibration guide.</li>
              <li><b>📷 Smart Moon Camera</b>: Cross-checks your configurable sunrise/sunset window against forecast cloud cover: <b>📷 Optimal!</b> (&lt;40%), <b>📷⛅</b> (40–74%) or <b>📷☁️</b> (≥75%). Tap any 📷 event to inspect cloud layers, azimuths and twilights.</li>
            </ul>

            <h4 style="color:$hColor;">5. 🏃 OUTDOOR SPORTS &amp; 🌋 EARTHQUAKES</h4>
            <ul>
              <li><b>Outdoor Sports traffic light (🏃)</b>: Scores every daylight hour against your personal thresholds for temperature, wind, rain and UV.</li>
              <li><b>🌋 Earthquakes</b>: Recent seismic activity (<b>Nearby</b>, <b>Spain</b> and <b>World</b> via EMSC/USGS + IGN) with detail sheet, map link, custom alerts and a discreet 🌋 badge on widgets.</li>
            </ul>

            <h4 style="color:$hColor;">6. ⚙️ SETTINGS, LANGUAGE, NOTIFICATIONS &amp; WEB</h4>
            <ul>
              <li><b>🎨 Appearance &amp; Language</b>: Choose App theme (Light / Dark / Auto) and language (<b>Auto / Español / English</b>).</li>
              <li><b>📌 Real-time notifications</b>: Ongoing notification (current temp &amp; UV ≥ 3), <b>imminent rain alert</b> (1–24 h lead time) and instant official AEMET alerts (in Spain).</li>
              <li><b>🔔 Tomorrow's alerts &amp; quiet hours</b>: 11 configurable weather conditions, exact daily summary time and overnight quiet hours.</li>
              <li><b>🌐 Web Version</b>: Open or share the companion Web / PWA version directly from the header.</li>
            </ul>
        """.trimIndent()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(appPalette.cardBg)
        }

        val langBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
        }

        val btnEs = TextView(this).apply {
            text = "🇪🇸 Español"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        val btnEn = TextView(this).apply {
            text = "🇬🇧 English"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(7), dp(10), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        langBar.addView(btnEs)
        langBar.addView(btnEn)

        val container = ScrollView(this).apply {
            setPadding(dp(16), dp(6), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val content = TextView(this).apply {
            textSize = 13.5f
            setTextColor(appPalette.textPrimary)
            setLineSpacing(dp(2).toFloat(), 1.05f)
        }
        container.addView(content)
        root.addView(langBar)
        root.addView(container)

        val dialog = AlertDialog.Builder(this, AppThemeHelper.dialogThemeRes(this))
            .setTitle(if (showingEn) "📖 User Manual & Guide" else "📖 Manual y Guía de Uso")
            .setView(root)
            .setPositiveButton(if (showingEn) "Got it" else "Entendido", null)
            .create()

        fun styleLangBtn(btn: TextView, active: Boolean) {
            btn.setTextColor(if (active) Color.WHITE else appPalette.textPrimary)
            btn.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                if (active) {
                    setColor(appPalette.accentBlue)
                    setStroke(dp(1), appPalette.accentBlue)
                } else {
                    setColor(appPalette.chipBg)
                    setStroke(dp(1), appPalette.cardBorder)
                }
            }
        }

        fun applyManualLang(en: Boolean) {
            showingEn = en
            styleLangBtn(btnEs, !en)
            styleLangBtn(btnEn, en)
            content.text = android.text.Html.fromHtml(
                if (en) htmlEn else htmlEs,
                android.text.Html.FROM_HTML_MODE_LEGACY
            )
            container.scrollTo(0, 0)
            dialog.setTitle(if (en) "📖 User Manual & Guide" else "📖 Manual y Guía de Uso")
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.text = if (en) "Got it" else "Entendido"
        }

        btnEs.setOnClickListener { applyManualLang(false) }
        btnEn.setOnClickListener { applyManualLang(true) }

        dialog.setOnShowListener {
            applyManualLang(showingEn)
        }
        applyManualLang(showingEn)
        dialog.show()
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

            // Actualizar también el widget «4 días + 24h»
            val ids24h = manager.getAppWidgetIds(ComponentName(this, Weather4Days24hWidgetProvider::class.java))
            if (ids24h.isNotEmpty()) {
                val intent24h = Intent(this, Weather4Days24hWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids24h)
                }
                sendBroadcast(intent24h)
            }

            // Actualizar también el widget interactivo «4 días (por horas)»
            val idsInteractive = manager.getAppWidgetIds(ComponentName(this, WeatherInteractive4DaysWidgetProvider::class.java))
            if (idsInteractive.isNotEmpty()) {
                val intentInteractive = Intent(this, WeatherInteractive4DaysWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, idsInteractive)
                }
                sendBroadcast(intentInteractive)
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
                btnRefreshSticky.text = AppLang.tr(this, "⏳ Actualizando...", "⏳ Updating...")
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
                val currentHourlyVersion = 14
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
                if (fetchedDaysForSummary.isEmpty() && !WeatherWidgetProvider.isWidgetCacheFreshFor(this@MainActivity, city)) {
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
                    }
                }

                val shouldRefreshWidget = didFreshDownload || locationChanged
                lastLoadedItems = filteredItemsList

                withContext(Dispatchers.Main) {
                    stickyTimeView.text = "${AppLang.tr(this@MainActivity, "Act.:", "Upd.:")} $updateTimeStr"
                    renderTimeline(city, filteredItemsList, sourceUsed, municipioCode = code, forceRefreshWarnings = forceRefresh)
                    if (shouldRefreshWidget) {
                        // La caché del widget ya se acaba de guardar arriba; solo repinta sin volver a descargar
                        notifyWidgetsUpdate()
                    }
                }
            } finally {
                isLoading = false
                if (::btnRefreshSticky.isInitialized) {
                    btnRefreshSticky.post {
                        btnRefreshSticky.text = AppLang.tr(this@MainActivity, "🔄 Actualizar", "🔄 Refresh")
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
                put("apparentTemp", item.apparentTemp)
                put("windGust", item.windGust)
                put("humidity", item.humidity)
                put("dewPoint", item.dewPoint)
                put("cloudCover", item.cloudCover)
                put("cloudLow", item.cloudLow)
                put("cloudMid", item.cloudMid)
                put("cloudHigh", item.cloudHigh)
                put("pressureHpa", item.pressureHpa)
                put("pressureTrend", item.pressureTrend)
                put("marineSummary", item.marineSummary)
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
                        rainProb = obj.optInt("rainProb", -1),
                        apparentTemp = obj.optInt("apparentTemp", Int.MIN_VALUE),
                        windGust = obj.optInt("windGust", -1),
                        humidity = obj.optInt("humidity", -1),
                        dewPoint = obj.optInt("dewPoint", Int.MIN_VALUE),
                        cloudCover = obj.optInt("cloudCover", -1),
                        cloudLow = obj.optInt("cloudLow", -1),
                        cloudMid = obj.optInt("cloudMid", -1),
                        cloudHigh = obj.optInt("cloudHigh", -1),
                        pressureHpa = obj.optInt("pressureHpa", -1),
                        pressureTrend = obj.optString("pressureTrend", ""),
                        marineSummary = obj.optString("marineSummary", "")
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

    private fun showLunarPhotoDetailSheet(date: LocalDate, city: String, lat: Double, lon: Double) {
        val moon = MainActivityHelper.calculateAccurateMoonData(date, lat, lon)
        val sun = MainActivityHelper.calculateSunTimesStatic(date, lat, lon)
        val zone = ZoneId.systemDefault()
        val startOfDay = date.atStartOfDay(zone)

        val datePattern = if (AppLang.isEnglish(this)) "EEEE, MMMM d" else "EEEE, d 'de' MMMM"
        val formatDay = date.format(DateTimeFormatter.ofPattern(datePattern, AppLang.locale(this)))

        fun findCloudForHour(targetHour: Int): TimelineItem? {
            if (targetHour < 0) return null
            val dStr = date.toString()
            val hStr = String.format(Locale.US, "%02d", targetHour.coerceIn(0, 23))
            return lastLoadedItems.firstOrNull { !it.isAstroEvent && it.itemDate == dStr && it.hour == hStr }
        }

        val riseCloudItem = if (moon.riseTotalMins >= 0) findCloudForHour(moon.riseHour) else null
        val setCloudItem = if (moon.setTotalMins >= 0) findCloudForHour(moon.setHour) else null
        val bestCloudItem = riseCloudItem ?: setCloudItem

        val riseDetailsStr = if (moon.riseTotalMins >= 0) {
            val zdtRise = startOfDay.plusMinutes(moon.riseTotalMins.toLong())
            val (alt, az) = MainActivityHelper.getMoonAltAz(zdtRise, lat, lon)
            val altSign = if (alt >= 0) "+${alt.roundToInt()}°" else "${alt.roundToInt()}°"
            val azDeg = if (az.isNaN()) moon.riseAzimuth else az.roundToInt()
            val cloudBit = if (riseCloudItem != null && riseCloudItem.cloudCover >= 0) "  •  ☁️ ${riseCloudItem.cloudCover}%" else ""
            "${moon.riseTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: $altSign$cloudBit"
        } else {
            "No hay salida de la luna este día"
        }

        val setDetailsStr = if (moon.setTotalMins >= 0) {
            val zdtSet = startOfDay.plusMinutes(moon.setTotalMins.toLong())
            val (alt, az) = MainActivityHelper.getMoonAltAz(zdtSet, lat, lon)
            val altSign = if (alt >= 0) "+${alt.roundToInt()}°" else "${alt.roundToInt()}°"
            val azDeg = if (az.isNaN()) 270 else az.roundToInt()
            val cloudBit = if (setCloudItem != null && setCloudItem.cloudCover >= 0) "  •  ☁️ ${setCloudItem.cloudCover}%" else ""
            "${moon.setTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: $altSign$cloudBit"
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
                setColor(appPalette.cardBg)
                cornerRadii = floatArrayOf(
                    dp(20).toFloat(), dp(20).toFloat(),
                    dp(20).toFloat(), dp(20).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
        }

        val handle = View(this).apply {
            background = GradientDrawable().apply {
                setColor(appPalette.handleColor)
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
            setTextColor(appPalette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        }
        val tvHeaderSub = TextView(this).apply {
            text = formatDay.replaceFirstChar { it.uppercase() }
            textSize = 13f
            setTextColor(appPalette.textMuted)
            setPadding(0, dp(2), 0, dp(12))
        }
        container.addView(tvHeaderTitle)
        container.addView(tvHeaderSub)

        val phaseCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(appPalette.greenBg)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), appPalette.greenBorder)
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
            setTextColor(appPalette.greenText)
            typeface = Typeface.DEFAULT_BOLD
        }
        phaseCard.addView(tvPhaseEmoji)
        phaseCard.addView(tvPhaseText)
        container.addView(phaseCard)

        // Predicción de nubosidad en el momento del evento lunar
        if (bestCloudItem != null && bestCloudItem.cloudCover >= 0) {
            val cc = bestCloudItem.cloudCover
            val verdict = when {
                cc < 40 -> "✨ Cielo despejado — Condiciones óptimas para fotografiarla"
                cc < 75 -> "⛅ Parcialmente nuboso — Ventana aprovechable entre claros"
                else -> "☁️ Muy nuboso — Alta probabilidad de cielo cubierto"
            }
            val bgCol = when {
                cc < 40 -> appPalette.accentBlueBg
                cc < 75 -> appPalette.amberBg
                else -> appPalette.redBg
            }
            val borderCol = when {
                cc < 40 -> appPalette.accentBlueBorder
                cc < 75 -> appPalette.amberBorder
                else -> appPalette.redBorder
            }
            val txtCol = when {
                cc < 40 -> appPalette.accentBlue
                cc < 75 -> appPalette.amberText
                else -> appPalette.redText
            }
            val layers = if (bestCloudItem.cloudLow >= 0 && bestCloudItem.cloudMid >= 0 && bestCloudItem.cloudHigh >= 0) {
                "\nCapas: Bajas ${bestCloudItem.cloudLow}% · Medias ${bestCloudItem.cloudMid}% · Altas ${bestCloudItem.cloudHigh}%"
            } else ""
            val cloudCard = TextView(this).apply {
                text = "☁️ Nubosidad prevista (${bestCloudItem.hour}:00): $cc%\n$verdict$layers"
                textSize = 12.5f
                setTextColor(txtCol)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    setColor(bgCol)
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), borderCol)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            container.addView(cloudCard)
        }

        fun addDetailRow(icon: String, title: String, value: String) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val tvTitle = TextView(this).apply {
                text = "$icon $title"
                textSize = 13.5f
                setTextColor(appPalette.textPrimary)
                typeface = Typeface.DEFAULT_BOLD
            }
            val tvVal = TextView(this).apply {
                text = value
                textSize = 13f
                setTextColor(appPalette.textSecondary)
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
            setTextColor(appPalette.accentBlue)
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
            dp(126)
        }
        return measured + dp(4)
    }

    private fun scrollToDayIndex(index: Int) {
        if (index !in dayHeadersInfo.indices) return
        val targetY = if (index == 0) 0 else maxOf(0, dayHeadersInfo[index].topY - getStickyScrollOffset())
        pendingScrollToTop = false
        scrollView.post {
            scrollView.smoothScrollTo(0, targetY)
            updateDayNavHighlight(index)
        }
    }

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

    private fun showReservoirsCommunitiesDialog() {
        ReservoirHelper.showCommunitiesDialog(this, appPalette, CoroutineScope(Dispatchers.Main))
    }

    private fun makeCardCollapsible(
        prefKey: String,
        headerTitle: String,
        contentView: View,
        bgColorInt: Int = appPalette.cardBg,
        strokeColorInt: Int = appPalette.cardBorder,
        defaultOpen: Boolean = false
    ): View {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        var isOpen = prefs.getBoolean(prefKey, defaultOpen)

        val cardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(bgColorInt)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), strokeColorInt)
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(5), 0, dp(5))
            }
            layoutParams = lp
        }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            isClickable = true
            isFocusable = true
        }

        val tvTitle = TextView(this).apply {
            text = headerTitle
            textSize = 15.5f
            setTextColor(appPalette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }

        val tvArrow = TextView(this).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(appPalette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        }

        headerLayout.addView(tvTitle)
        headerLayout.addView(tvArrow)
        cardContainer.addView(headerLayout)

        contentView.setPadding(contentView.paddingLeft, dp(8), contentView.paddingRight, contentView.paddingBottom)
        contentView.visibility = if (isOpen) View.VISIBLE else View.GONE
        cardContainer.addView(contentView)

        headerLayout.setOnClickListener {
            isOpen = !isOpen
            prefs.edit().putBoolean(prefKey, isOpen).apply()
            contentView.visibility = if (isOpen) View.VISIBLE else View.GONE
            tvArrow.text = if (isOpen) "▼" else "▶"
        }

        return cardContainer
    }

    private data class DailySummaryCardData(
        val contentView: View,
        val bgColor: Int,
        val borderColor: Int,
        val severity: Int // 0 = verde/azul, 1 = amarillo (aviso viento/calor)
    )

    private fun getTopRelativeToContent(view: View): Int {
        var top = 0
        var cur: View? = view
        while (cur != null && cur !== contentLayout) {
            top += cur.top
            cur = cur.parent as? View
        }
        return top
    }

    private fun createDailySummaryCardData(
        list: List<TimelineItem>,
        prefs: android.content.SharedPreferences
    ): DailySummaryCardData? {
        val hourlyItems = list.filter { !it.isAstroEvent }
        if (hourlyItems.isEmpty()) return null

        val todayStr = LocalDate.now().toString()
        val todayHours = hourlyItems.filter { it.itemDate == todayStr }
        val scopeItems = if (todayHours.size >= 2) todayHours else hourlyItems.take(12)
        if (scopeItems.isEmpty()) return null

        val isNightOnly = todayHours.size < 2
        val windThreshold = prefs.getFloat("notif_wind_threshold", 35.0f).toInt()

        var minT = Int.MAX_VALUE
        var maxT = Int.MIN_VALUE
        var firstRainHour: Int? = null
        var firstRainIsNow = false
        var sumRain = 0.0
        var maxWind = 0
        var maxGust = 0
        var maxUv = 0
        var uvStartH: Int? = null
        var uvEndH: Int? = null

        scopeItems.forEachIndexed { idx, item ->
            val tVal = item.temp.replace("°", "").trim().toIntOrNull()
            if (tVal != null) {
                if (tVal < minT) minT = tVal
                if (tVal > maxT) maxT = tVal
            }

            val hNum = item.hour.substringBefore(":").toIntOrNull()
            val rainNum = item.rainLiters
                .replace("l", "", ignoreCase = true)
                .replace("mm", "", ignoreCase = true)
                .replace(",", ".")
                .trim()
                .toDoubleOrNull() ?: 0.0
            if (rainNum >= 0.2) {
                sumRain += rainNum
                if (firstRainHour == null && hNum != null) {
                    firstRainHour = hNum
                    firstRainIsNow = (idx == 0)
                }
            }

            val wSpeed = Regex("(\\d+)").find(item.wind)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            if (wSpeed > maxWind) maxWind = wSpeed
            if (item.windGust > maxGust) maxGust = item.windGust

            if (item.uv >= UV_MIN_TO_SHOW) {
                if (item.uv > maxUv) maxUv = item.uv
                if (hNum != null) {
                    if (uvStartH == null) uvStartH = hNum
                    uvEndH = hNum
                }
            }
        }

        val parts = mutableListOf<String>()
        var hasRainAlert = false
        var hasWarnAlert = false

        if (firstRainHour != null && sumRain >= 0.2) {
            hasRainAlert = true
            val rainFmt = if (sumRain >= 10.0) "${sumRain.roundToInt()} l" else String.format(Locale.US, "%.1f l", sumRain)
            if (firstRainIsNow) {
                parts.add("☔ Lluvia ahora ($rainFmt)")
            } else {
                parts.add("☔ Paraguas desde las ${firstRainHour}h ($rainFmt)")
            }
        }

        if (maxWind >= windThreshold) {
            hasWarnAlert = true
            parts.add("💨 Viento fuerte ($maxWind km/h)")
        } else if (maxGust >= windThreshold + 12) {
            hasWarnAlert = true
            parts.add("💨 Rachas de $maxGust km/h")
        }

        if (maxT != Int.MIN_VALUE && maxT >= 32) {
            hasWarnAlert = true
            parts.add("🥵 Calor intenso (${maxT}°)")
        } else if (minT != Int.MIN_VALUE && minT <= 8) {
            parts.add("🧥 Abrigo (mín ${minT}°)")
        }

        if (maxUv >= UV_MIN_TO_SHOW && uvStartH != null) {
            val uvRange = if (uvEndH != null && uvEndH != uvStartH) "${uvStartH}–${uvEndH}h" else "${uvStartH}h"
            parts.add("☀️ UV $maxUv ($uvRange)")
        }

        val tempRange = if (minT != Int.MAX_VALUE && maxT != Int.MIN_VALUE) {
            if (minT == maxT) "${maxT}°" else "${minT}°–${maxT}°"
        } else {
            ""
        }

        val summaryText = when {
            parts.isEmpty() -> {
                if (isNightOnly) {
                    "🌙 Noche tranquila${if (tempRange.isNotEmpty()) " ($tempRange)" else ""}, sin lluvia ni viento"
                } else {
                    "🟢 Día agradable${if (tempRange.isNotEmpty()) " ($tempRange)" else ""}, sin lluvia ni viento"
                }
            }
            !hasRainAlert && !hasWarnAlert && tempRange.isNotEmpty() -> {
                "🌤️ $tempRange · ${parts.joinToString(" · ")} · Sin lluvia"
            }
            else -> parts.joinToString(" · ")
        }

        val bgColor = when {
            hasWarnAlert -> appPalette.amberBg
            hasRainAlert -> appPalette.accentBlueBg
            else -> appPalette.greenBg
        }
        val borderColor = when {
            hasWarnAlert -> appPalette.amberBorder
            hasRainAlert -> appPalette.accentBlueBorder
            else -> appPalette.greenBorder
        }
        val textColor = when {
            hasWarnAlert -> appPalette.amberText
            hasRainAlert -> if (appPalette.isDark) Color.parseColor("#93C5FD") else Color.parseColor("#1E40AF")
            else -> appPalette.greenText
        }
        val severity = if (hasWarnAlert) 1 else 0

        val contentView = TextView(this).apply {
            text = summaryText
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }

        return DailySummaryCardData(contentView, bgColor, borderColor, severity)
    }

    private fun renderTimeline(
        city: String,
        list: List<TimelineItem>,
        sourceUsed: String,
        municipioCode: String = "",
        forceRefreshWarnings: Boolean = false
    ) {
        contentLayout.removeAllViews()
        openEarthquakesFichaAction = null
        openWarningsFichaAction = null

        stickyTitle.text = city
        updateStarUI()

        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val lat = prefs.getFloat("lat", 36.4578f).toDouble()
        val lon = prefs.getFloat("lon", -5.9272f).toDouble()
        val isInSpain = AemetWarningsHelper.isLocationInSpain(lat, lon)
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

        // ============================================================
        // ZONA SUPERIOR CON SCROLL: Favoritos + Cuadrícula de iconos grandes (acciones + fichas)
        // Desaparece suavemente hacia arriba al hacer scroll
        // ============================================================
        (favChipsScroll.parent as? ViewGroup)?.removeView(favChipsScroll)
        contentLayout.addView(favChipsScroll)

        WidgetPinHelper.createInlinePinBannerIfNeeded(this, appPalette)?.let { pinBanner ->
            contentLayout.addView(pinBanner)
        }

        // Helper para abrir cualquier ficha en un diálogo limpio ya desplegado
        fun showFichaDialog(dialogTitle: String, cardView: View) {
            if (isFinishing || isDestroyed) return
            activeFichaDialog?.dismiss()

            (cardView.parent as? ViewGroup)?.removeView(cardView)
            // Forzar la tarjeta desplegada y ocultar flecha de plegado dentro del diálogo
            if (cardView is LinearLayout && cardView.childCount >= 2) {
                val hdr = cardView.getChildAt(0)
                val body = cardView.getChildAt(1)
                hdr.isClickable = false
                hdr.isFocusable = false
                if (hdr is ViewGroup && hdr.childCount > 0) {
                    val lastChild = hdr.getChildAt(hdr.childCount - 1)
                    if (lastChild is TextView) {
                        val t = lastChild.text?.toString().orEmpty()
                        if (t == "▶" || t == "▼") {
                            lastChild.visibility = View.GONE
                        }
                    }
                }
                body.visibility = View.VISIBLE
            }
            cardView.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )

            val dialog = Dialog(this)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = GradientDrawable().apply {
                    setColor(appPalette.cardBg)
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), appPalette.cardBorder)
                }
            }

            val topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), dp(10))
            }
            topBar.addView(TextView(this).apply {
                text = dialogTitle
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(appPalette.textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            topBar.addView(TextView(this).apply {
                text = "✕"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(appPalette.textSecondary)
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    setColor(appPalette.surfaceMuted)
                    cornerRadius = dp(10).toFloat()
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss() }
            })
            container.addView(topBar)

            val scrollHost = ScrollView(this).apply {
                isVerticalScrollBarEnabled = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val cardSlot = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(cardView)
            }
            scrollHost.addView(cardSlot)
            container.addView(scrollHost)

            dialog.setContentView(container)
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                val maxW = (resources.displayMetrics.widthPixels * 0.94f).roundToInt()
                setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            dialog.setOnDismissListener {
                (cardView.parent as? ViewGroup)?.removeView(cardView)
                if (activeFichaDialog === dialog) activeFichaDialog = null
            }
            activeFichaDialog = dialog
            dialog.show()
        }

        // Constructor de iconos grandes para la cuadrícula superior (3 filas de 4)
        class IconTileHandle(
            val root: FrameLayout,
            val bg: GradientDrawable,
            val labelView: TextView,
            val statusDot: View
        ) {
            fun applySeverity(sev: Int, isInfo: Boolean = false) {
                when {
                    sev >= 2 -> {
                        bg.setColor(appPalette.redBg)
                        bg.setStroke(dp(1), appPalette.redBorder)
                        labelView.setTextColor(appPalette.redText)
                        statusDot.visibility = View.VISIBLE
                        (statusDot.background as? GradientDrawable)?.setColor(
                            if (appPalette.isDark) Color.parseColor("#F87171") else Color.parseColor("#E53E3E")
                        )
                    }
                    sev == 1 -> {
                        bg.setColor(appPalette.amberBg)
                        bg.setStroke(dp(1), appPalette.amberBorder)
                        labelView.setTextColor(appPalette.amberText)
                        statusDot.visibility = View.VISIBLE
                        (statusDot.background as? GradientDrawable)?.setColor(
                            if (appPalette.isDark) Color.parseColor("#FBBF24") else Color.parseColor("#D69E2E")
                        )
                    }
                    isInfo -> {
                        bg.setColor(appPalette.accentBlueBg)
                        bg.setStroke(dp(1), appPalette.accentBlueBorder)
                        labelView.setTextColor(appPalette.accentBlue)
                        statusDot.visibility = View.VISIBLE
                        (statusDot.background as? GradientDrawable)?.setColor(
                            if (appPalette.isDark) Color.parseColor("#60A5FA") else Color.parseColor("#3182CE")
                        )
                    }
                    else -> {
                        bg.setColor(appPalette.greenBg)
                        bg.setStroke(dp(1), appPalette.greenBorder)
                        labelView.setTextColor(appPalette.greenText)
                        statusDot.visibility = View.VISIBLE
                        (statusDot.background as? GradientDrawable)?.setColor(
                            if (appPalette.isDark) Color.parseColor("#4ADE80") else Color.parseColor("#38A169")
                        )
                    }
                }
            }
        }

        fun createMainIconTile(
            emoji: String,
            label: String,
            isFichaTile: Boolean = false,
            onClick: () -> Unit
        ): IconTileHandle {
            val tileBg = GradientDrawable().apply {
                setColor(if (isFichaTile) appPalette.greenBg else appPalette.accentBlueBg)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), if (isFichaTile) appPalette.greenBorder else appPalette.accentBlueBorder)
            }

            val root = FrameLayout(this).apply {
                background = tileBg
                minimumHeight = dp(66)
                isClickable = true
                isFocusable = true
                elevation = dp(1).toFloat()
                setOnClickListener { onClick() }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(7))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            }

            val tvEmoji = TextView(this).apply {
                text = emoji
                textSize = 24f
                gravity = Gravity.CENTER
                includeFontPadding = false
            }

            val tvLabel = TextView(this).apply {
                text = label
                textSize = 11f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isFichaTile) appPalette.greenText else appPalette.textPrimary)
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            }

            inner.addView(tvEmoji)
            inner.addView(tvLabel)
            root.addView(inner)

            val dot = View(this).apply {
                visibility = if (isFichaTile) View.VISIBLE else View.GONE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (appPalette.isDark) Color.parseColor("#4ADE80") else Color.parseColor("#38A169"))
                }
                layoutParams = FrameLayout.LayoutParams(dp(8), dp(8), Gravity.TOP or Gravity.END).apply {
                    setMargins(0, dp(7), dp(7), 0)
                }
            }
            root.addView(dot)

            return IconTileHandle(root, tileBg, tvLabel, dot)
        }

        val tilesList = mutableListOf<View>()

        // 1. Ubicación (primero, tal como se pidió)
        tilesList.add(
            createMainIconTile("📍", AppLang.tr(this, "Ubicación", "Location")) {
                showCitySelectorDialog()
            }.root
        )

        // 2. Radar y Mapas
        tilesList.add(
            createMainIconTile("🗺️", AppLang.tr(this, "Radar", "Radar")) {
                val p = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
                val pLat = p.getFloat("lat", 36.4578f).toDouble()
                val pLon = p.getFloat("lon", -5.9272f).toDouble()
                RadarMapsDialog.show(this@MainActivity, pLat, pLon, currentCityName.ifBlank { "Ubicación" })
            }.root
        )

        // 3. Deportes al aire libre
        tilesList.add(
            createMainIconTile("🏃", AppLang.tr(this, "Deportes", "Sports")) {
                showOutdoorSportsSettingsDialog()
            }.root
        )

        // 4. Versión Web
        tilesList.add(
            createMainIconTile("🌐", AppLang.tr(this, "Web", "Web")) {
                openWebVersion()
            }.root
        )

        // 5. Ficha convertida en icono: 📋 Resumen del día
        createDailySummaryCardData(list, prefs)?.let { summaryData ->
            val summaryCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(summaryData.bgColor)
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), summaryData.borderColor)
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                addView(summaryData.contentView)
            }
            val summaryTitle = AppLang.tr(this, "📋 Resumen del día", "📋 Daily Summary")
            val summaryTile = createMainIconTile(
                "📋",
                AppLang.tr(this, "Resumen", "Summary"),
                isFichaTile = true
            ) {
                showFichaDialog(summaryTitle, summaryCard)
            }
            val isRainInfo = summaryData.severity == 0 && summaryData.bgColor == appPalette.accentBlueBg
            summaryTile.applySeverity(summaryData.severity, isInfo = isRainInfo)
            tilesList.add(summaryTile.root)
        }

        // 6 y 7. Fichas exclusivas de España convertidas en iconos: ⚠️ AEMET y 💧 Embalses
        if (isInSpain) {
            val warningsTitle = AppLang.tr(this, "⚠️ Avisos AEMET", "⚠️ AEMET Warnings")
            var warningsCardRef: View? = null
            val warningsTile = createMainIconTile(
                "⚠️",
                AppLang.tr(this, "AEMET", "AEMET"),
                isFichaTile = true
            ) {
                warningsCardRef?.let { showFichaDialog(warningsTitle, it) }
            }
            val warningsCard = AemetWarningsHelper.createCollapsibleCard(
                context = this,
                palette = appPalette,
                municipioCode = municipioCode,
                city = city,
                lat = lat,
                lon = lon,
                scope = CoroutineScope(Dispatchers.Main),
                forceRefresh = forceRefreshWarnings,
                onSeverityChanged = { sev ->
                    warningsTile.applySeverity(sev)
                }
            )
            warningsCardRef = warningsCard
            openWarningsFichaAction = { showFichaDialog(warningsTitle, warningsCard) }
            tilesList.add(warningsTile.root)

            if (list.isNotEmpty()) {
                val reservoirsTitle = AppLang.tr(this, "💧 Embalses", "💧 Reservoirs")
                var reservoirsCardRef: View? = null
                val reservoirsTile = createMainIconTile(
                    "💧",
                    AppLang.tr(this, "Embalses", "Reservoirs"),
                    isFichaTile = true
                ) {
                    reservoirsCardRef?.let { showFichaDialog(reservoirsTitle, it) }
                }
                val reservoirsCard = ReservoirHelper.createCollapsibleCard(
                    context = this,
                    palette = appPalette,
                    city = city,
                    lat = lat,
                    lon = lon,
                    scope = CoroutineScope(Dispatchers.Main),
                    onSeverityChanged = { sev ->
                        reservoirsTile.applySeverity(sev)
                    }
                )
                reservoirsCardRef = reservoirsCard
                tilesList.add(reservoirsTile.root)
            }
        }

        // 8. Ficha convertida en icono: 🌫️ Aire, Calima y Polen
        val airTitle = AppLang.tr(this, "🌫️ Aire, Calima y Polen", "🌫️ Air Quality & Pollen")
        var airCardRef: View? = null
        val airTile = createMainIconTile(
            "🌫️",
            AppLang.tr(this, "Aire", "Air"),
            isFichaTile = true
        ) {
            airCardRef?.let { showFichaDialog(airTitle, it) }
        }
        val airQualityCard = AirQualityHelper.createCollapsibleCard(
            context = this,
            palette = appPalette,
            lat = lat,
            lon = lon,
            scope = CoroutineScope(Dispatchers.Main),
            onSeverityChanged = { sev ->
                airTile.applySeverity(sev)
            }
        )
        airCardRef = airQualityCard
        tilesList.add(airTile.root)

        // 9. Ficha convertida en icono: 🌋 Terremotos
        val quakesTitle = AppLang.tr(this, "🌋 Terremotos", "🌋 Earthquakes")
        var quakesCardRef: View? = null
        val quakesTile = createMainIconTile(
            "🌋",
            AppLang.tr(this, "Sismos", "Quakes"),
            isFichaTile = true
        ) {
            quakesCardRef?.let { showFichaDialog(quakesTitle, it) }
        }
        val quakesCard = createEarthquakesCollapsibleCard(lat, lon) { sev ->
            quakesTile.applySeverity(sev)
        }
        quakesCardRef = quakesCard
        earthquakesCardView = quakesCard
        openEarthquakesFichaAction = { showFichaDialog(quakesTitle, quakesCard) }
        tilesList.add(quakesTile.root)

        // 10. Ficha convertida en icono: 🌙 Luna (abre directamente en pantalla completa)
        val moonStatus = LunarCardHelper.getMoonTileStatus(this, lat, lon, list)
        val moonTile = createMainIconTile(
            "🌙",
            AppLang.tr(this, "Luna", "Moon"),
            isFichaTile = moonStatus.isInWindowToday
        ) {
            LunarCardHelper.openFullscreen(this, appPalette, lat, lon, list)
        }
        if (moonStatus.isInWindowToday) {
            moonTile.applySeverity(0)
        } else {
            moonTile.bg.setColor(appPalette.cardBg)
            moonTile.bg.setStroke(dp(1), appPalette.cardBorder)
            moonTile.labelView.setTextColor(appPalette.textPrimary)
            moonTile.statusDot.visibility = View.GONE
        }
        tilesList.add(moonTile.root)

        // 11. Manual y guía de uso
        tilesList.add(
            createMainIconTile("📖", AppLang.tr(this, "Manual", "Manual")) {
                showHelpManualDialog()
            }.root
        )

        // 12. Ajustes
        tilesList.add(
            createMainIconTile("⚙️", AppLang.tr(this, "Ajustes", "Settings")) {
                WeatherNotificationHelper.showNotificationSettingsDialog(
                    activity = this@MainActivity,
                    onRequestPermission = { checkAndRequestNotificationPermission() },
                    onLunarWindowChanged = { checkCacheAndLoadData(forceRefresh = true) },
                    onQuakeSettingsChanged = { earthquakesReloadTrigger?.invoke(true) },
                    onAppThemeChanged = { recreate() }
                )
            }.root
        )

        // Disponer los iconos en filas limpias de 4 columnas (2-3 filas) dentro de la zona con scroll
        val iconGridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(2), 0, dp(6))
            }
        }

        val colsPerRow = 4
        val rows = tilesList.chunked(colsPerRow)
        rows.forEachIndexed { rIdx, rowTiles ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, 0, if (rIdx == rows.lastIndex) 0 else dp(7))
                }
            }
            for (cIdx in 0 until colsPerRow) {
                val cellView = rowTiles.getOrNull(cIdx) ?: View(this)
                cellView.layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1.0f
                ).apply {
                    setMargins(0, 0, if (cIdx == colsPerRow - 1) 0 else dp(7), 0)
                }
                rowLayout.addView(cellView)
            }
            iconGridContainer.addView(rowLayout)
        }
        contentLayout.addView(iconGridContainer)

        dayHeadersInfo.clear()

        if (list.isEmpty()) {
            dayNavBar.visibility = View.GONE
            val err = TextView(this).apply {
                text = AppLang.tr(
                    this@MainActivity,
                    "No se pudieron cargar los datos. Comprueba tu conexión.",
                    "Could not load forecast data. Please check your connection."
                )
                textSize = 16f
                setTextColor(appPalette.textSecondary)
            }
            contentLayout.addView(err)
            return
        }

        // Título de Previsión por Horas con indicación en segunda línea
        val hourlyTitleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(10), dp(4), dp(2))
        }
        hourlyTitleBox.addView(TextView(this).apply {
            text = AppLang.tr(this@MainActivity, "⏱️ Previsión por Horas", "⏱️ Hourly Forecast")
            textSize = 15f
            setTextColor(appPalette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        })
        hourlyTitleBox.addView(TextView(this).apply {
            text = AppLang.tr(
                this@MainActivity,
                "(toca una hora para ver detalle)",
                "(tap an hour for details)"
            )
            textSize = 12f
            setTextColor(appPalette.textMuted)
            setPadding(0, dp(1), 0, 0)
        })
        contentLayout.addView(hourlyTitleBox)

        var currentDayHeader = ""

        for (item in list) {
            if (item.dayLabel != currentDayHeader) {
                currentDayHeader = item.dayLabel
                val dayHeader = TextView(this).apply {
                    text = currentDayHeader
                    tag = "DAY_HEADER_$currentDayHeader"
                    textSize = 17f
                    setTextColor(appPalette.accentBlue)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(4), dp(22), dp(4), dp(8))
                }
                contentLayout.addView(dayHeader)

                // Resumen marino costero (temperatura del agua del mar y oleaje) si existe para este día
                val dayMarine = list.firstOrNull { it.dayLabel == currentDayHeader && it.marineSummary.isNotBlank() }?.marineSummary
                if (!dayMarine.isNullOrBlank()) {
                    val tvMarine = TextView(this).apply {
                        text = dayMarine
                        textSize = 12.5f
                        setTextColor(appPalette.accentBlue)
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(dp(12), dp(7), dp(12), dp(7))
                        background = GradientDrawable().apply {
                            setColor(appPalette.accentBlueBg)
                            cornerRadius = dp(10).toFloat()
                            setStroke(dp(1), appPalette.accentBlueBorder)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(6) }
                    }
                    contentLayout.addView(tvMarine)
                }
            }

            if (item.isAstroEvent) {
                val isMoon = item.astroTitle.contains("Luna")
                val isTide = item.astroTitle.contains("Pleamar") || item.astroTitle.contains("Bajamar")
                val isSpecialGreen = isMoon || isTide

                val cardColor = when {
                    item.isGoodPhoto -> appPalette.accentBlueBg
                    isSpecialGreen -> appPalette.greenBg
                    else -> appPalette.astroNeutralBg
                }
                val borderColor = when {
                    item.isGoodPhoto -> appPalette.accentBlue
                    isSpecialGreen -> appPalette.greenBorder
                    else -> Color.TRANSPARENT
                }

                val astroBg = GradientDrawable().apply {
                    setColor(cardColor)
                    cornerRadius = dp(10).toFloat()
                    if (item.isGoodPhoto || isSpecialGreen) {
                        setStroke(dp(2), borderColor)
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
                    setTextColor(appPalette.textPrimary)
                    typeface = Typeface.DEFAULT_BOLD
                    isSingleLine = true
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
                }

                val tvDesc = TextView(this).apply {
                    text = "${item.iconEmoji} ${item.astroTitle}"
                    textSize = 13.5f
                    setTextColor(
                        when {
                            item.isGoodPhoto -> appPalette.accentBlue
                            isSpecialGreen -> appPalette.greenText
                            else -> appPalette.textPrimary
                        }
                    )
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.8f)
                }

                val tvAzimuth = TextView(this).apply {
                    text = item.astroDetails
                    textSize = 12f
                    setTextColor(appPalette.textSecondary)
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
                    setColor(appPalette.cardBg)
                    cornerRadius = dp(14).toFloat()
                    if (appPalette.isDark) setStroke(dp(1), appPalette.cardBorder)
                }

                val rowCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = cardBg
                    val params = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    params.setMargins(0, 0, 0, dp(6))
                    layoutParams = params
                }

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    isClickable = true
                    isFocusable = true
                }

                val tvHour = TextView(this).apply {
                    text = "${item.hour}:00"
                    textSize = 15f
                    setTextColor(appPalette.textPrimary)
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
                    tempVal <= 10 -> if (appPalette.isDark) Color.parseColor("#60A5FA") else Color.parseColor("#3182CE")
                    else -> appPalette.textPrimary
                }

                val tvTemp = TextView(this).apply {
                    text = "${item.temp}°"
                    textSize = 17f
                    setTextColor(tempColor)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f)
                }

                val windColor = if (item.wind.contains("|||")) Color.parseColor("#E53E3E") else appPalette.textMuted
                val tvWind = TextView(this).apply {
                    text = item.wind
                    textSize = 13f
                    setTextColor(windColor)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
                }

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
                    setTextColor(if (appPalette.isDark) Color.parseColor("#60A5FA") else Color.parseColor("#3182CE"))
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
                rowCard.addView(row)

                // Panel desplegable de detalle horario al tocar la fila
                val detailPanel = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    setPadding(dp(12), dp(8), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        setColor(appPalette.hourlyDetailBg)
                        cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(14).toFloat(), dp(14).toFloat(), dp(14).toFloat(), dp(14).toFloat())
                    }
                }

                fun addDetailLine(left: String, right: String) {
                    val dRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(2), 0, dp(2))
                    }
                    dRow.addView(TextView(this).apply {
                        text = left
                        textSize = 12f
                        setTextColor(appPalette.textSecondary)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    dRow.addView(TextView(this).apply {
                        text = right
                        textSize = 12f
                        setTextColor(appPalette.textSecondary)
                        gravity = Gravity.END
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    detailPanel.addView(dRow)
                }

                val feelsStr = if (item.apparentTemp != Int.MIN_VALUE) "🌡️ Sensación: ${item.apparentTemp}°" else "🌡️ Sensación: --"
                val gustStr = if (item.windGust >= 0) "💨 Rachas: ${item.windGust} km/h" else "💨 Rachas: --"
                addDetailLine(feelsStr, gustStr)

                val humStr = if (item.humidity >= 0) "💧 Humedad: ${item.humidity}%" else "💧 Humedad: --"
                val dewStr = if (item.dewPoint != Int.MIN_VALUE) "🌫️ P. rocío: ${item.dewPoint}°" else "🌫️ P. rocío: --"
                addDetailLine(humStr, dewStr)

                val pressStr = if (item.pressureHpa > 0) "🧭 Presión: ${item.pressureHpa} hPa ${item.pressureTrend}".trim() else "🧭 Presión: --"
                val probStr = if (item.rainProb >= 0) "☔ Prob. lluvia: ${item.rainProb}%" else "☔ Prob. lluvia: --"
                addDetailLine(pressStr, probStr)

                if (item.cloudCover >= 0) {
                    val layers = if (item.cloudLow >= 0 && item.cloudMid >= 0 && item.cloudHigh >= 0) {
                        " (B:${item.cloudLow}% · M:${item.cloudMid}% · A:${item.cloudHigh}%)"
                    } else ""
                    detailPanel.addView(TextView(this).apply {
                        text = "☁️ Nubosidad: ${item.cloudCover}%$layers"
                        textSize = 12f
                        setTextColor(appPalette.textSecondary)
                        setPadding(0, dp(2), 0, 0)
                    })
                }

                rowCard.addView(detailPanel)
                row.setOnClickListener {
                    detailPanel.visibility = if (detailPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }

                contentLayout.addView(rowCard)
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
            if (pendingScrollToTop) {
                pendingScrollToTop = false
                scrollView.scrollTo(0, 0)
                updateStickyHeader(0)
            } else {
                updateStickyHeader(scrollView.scrollY)
            }
            if (pendingOpenEarthquakes) {
                pendingOpenEarthquakes = false
                openEarthquakesFichaAction?.invoke()
            } else if (pendingOpenWarnings) {
                pendingOpenWarnings = false
                openWarningsFichaAction?.invoke()
            }
        }
    }

    private fun createEarthquakesCollapsibleCard(
        userLat: Double,
        userLon: Double,
        onSeverityChanged: ((Int) -> Unit)? = null
    ): View {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val prefKey = "card_open_earthquakes"
        var isOpen = prefs.getBoolean(prefKey, false)
        var currentScope = EarthquakeHelper.getSavedScope(this)

        val cardBg = GradientDrawable().apply {
            setColor(appPalette.greenBg)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), appPalette.greenBorder)
        }

        val cardContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(5), 0, dp(5))
            }
        }

        val headerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(24)
            isClickable = true
            isFocusable = true
        }

        val quakeLabel = AppLang.tr(this@MainActivity, "🌋 Terremotos", "🌋 Earthquakes")
        val tvTitle = TextView(this).apply {
            text = quakeLabel
            textSize = 15.5f
            setTextColor(appPalette.textPrimary)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }

        val tvArrow = TextView(this).apply {
            text = if (isOpen) "▼" else "▶"
            textSize = 14f
            setTextColor(appPalette.accentBlue)
            typeface = Typeface.DEFAULT_BOLD
        }

        headerLayout.addView(tvTitle)
        headerLayout.addView(tvArrow)
        cardContainer.addView(headerLayout)

        val bodyLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isOpen) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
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
            setTextColor(appPalette.accentBlue)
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
                btn.setTextColor(if (active) appPalette.chipActiveText else appPalette.textSecondary)
                btn.background = GradientDrawable().apply {
                    setColor(if (active) appPalette.chipActiveBg else appPalette.astroNeutralBg)
                    cornerRadius = dp(8).toFloat()
                }
            }
        }

        fun broadcastWidgetQuakeRefresh() {
            WeatherWidgetProvider.updateAllWidgetsFromCache(this)
        }

        fun loadScope(scope: EarthquakeHelper.Scope, forceRefresh: Boolean) {
            listContainer.removeAllViews()
            listContainer.addView(TextView(this).apply {
                text = "Consultando actividad sísmica..."
                textSize = 12.5f
                setTextColor(appPalette.textMuted)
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
                            val atWord = AppLang.tr(this@MainActivity, "a", "at")
                            tvTitle.text = String.format(
                                Locale.US,
                                "%s (M%.1f %s %d km)",
                                quakeLabel,
                                topRecent.magnitude,
                                atWord,
                                topRecent.distanceKm.roundToInt()
                            )
                            val isStrong = topRecent.magnitude >= 4.5
                            cardBg.setColor(if (isStrong) appPalette.redBg else appPalette.amberBg)
                            cardBg.setStroke(dp(1), if (isStrong) appPalette.redBorder else appPalette.amberBorder)
                            onSeverityChanged?.invoke(if (isStrong) 2 else 1)
                        } else {
                            tvTitle.text = quakeLabel
                            cardBg.setColor(appPalette.greenBg)
                            cardBg.setStroke(dp(1), appPalette.greenBorder)
                            onSeverityChanged?.invoke(0)
                        }
                    } else if (activeBadge != null) {
                        tvTitle.text = "$quakeLabel (${activeBadge.first})"
                        val isStrong = activeBadge.second >= 4.5
                        cardBg.setColor(if (isStrong) appPalette.redBg else appPalette.amberBg)
                        cardBg.setStroke(dp(1), if (isStrong) appPalette.redBorder else appPalette.amberBorder)
                        onSeverityChanged?.invoke(if (isStrong) 2 else 1)
                    } else {
                        tvTitle.text = quakeLabel
                        cardBg.setColor(appPalette.greenBg)
                        cardBg.setStroke(dp(1), appPalette.greenBorder)
                        onSeverityChanged?.invoke(0)
                    }

                    listContainer.removeAllViews()
                    val radiusKm = EarthquakeHelper.getRadiusKm(this@MainActivity)
                    val userMinMag = EarthquakeHelper.getMinMag(this@MainActivity).toDouble()
                    val minMagStr = String.format(Locale.US, "%.1f", userMinMag)
                    val worldMinMagStr = String.format(Locale.US, "%.1f", max(userMinMag, 4.5))
                    if (res.events.isEmpty()) {
                        val emptyMsg = when (scope) {
                            EarthquakeHelper.Scope.NEARBY -> "Sin terremotos M ≥ $minMagStr en los últimos 7 días en un radio de $radiusKm km."
                            EarthquakeHelper.Scope.SPAIN -> "Sin terremotos M ≥ $minMagStr registrados en España en los últimos 7 días."
                            EarthquakeHelper.Scope.WORLD -> "Sin terremotos M ≥ $worldMinMagStr disponibles en este momento."
                        }
                        listContainer.addView(TextView(this@MainActivity).apply {
                            text = emptyMsg
                            textSize = 12.5f
                            setTextColor(appPalette.textSecondary)
                            setPadding(dp(2), dp(6), dp(2), dp(6))
                        })
                    } else {
                        val subtitleText = when (scope) {
                            EarthquakeHelper.Scope.NEARBY -> "Últimos 7 días • M ≥ $minMagStr • Radio $radiusKm km • Fuente: ${res.sourceUsed}"
                            EarthquakeHelper.Scope.SPAIN -> "Últimos 7 días • M ≥ $minMagStr • España y entorno • Fuente: ${res.sourceUsed}"
                            EarthquakeHelper.Scope.WORLD -> "Últimos 7 días • Mundo (M ≥ $worldMinMagStr) • Fuente: ${res.sourceUsed}"
                        }
                        listContainer.addView(TextView(this@MainActivity).apply {
                            text = subtitleText
                            textSize = 11f
                            setTextColor(appPalette.textMuted)
                            setPadding(dp(2), 0, dp(2), dp(6))
                        })

                        res.events.take(12).forEach { ev ->
                            val style = EarthquakeHelper.magnitudeStyle(ev.magnitude)
                            val row = LinearLayout(this@MainActivity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(8), dp(7), dp(8), dp(7))
                                background = GradientDrawable().apply {
                                    setColor(appPalette.surfaceMuted)
                                    cornerRadius = dp(10).toFloat()
                                    setStroke(dp(1), appPalette.cardBorder)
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
                                setTextColor(appPalette.textPrimary)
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
                                setTextColor(appPalette.textMuted)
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
        if (clean.startsWith("Mañana", ignoreCase = true)) {
            val tomorrow = LocalDate.now().plusDays(1)
            val initial = when (tomorrow.dayOfWeek.value) {
                1 -> "L"
                2 -> "M"
                3 -> "X"
                4 -> "J"
                5 -> "V"
                6 -> "S"
                else -> "D"
            }
            return "$initial ${tomorrow.dayOfMonth}"
        }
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
                setPadding(dp(2), dp(6), dp(2), dp(6))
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
            chip.setTextColor(if (selected) appPalette.chipActiveText else appPalette.accentBlue)
            chip.background = GradientDrawable().apply {
                setColor(if (selected) appPalette.chipActiveBg else appPalette.astroNeutralBg)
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
        val dayIdx = dayHeadersInfo.indexOfLast { scrollY >= it.topY - threshold }
        val activeChip = if (dayIdx < 0) 0 else dayIdx
        updateDayNavHighlight(activeChip)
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

    private data class MarineFetchResult(
        val tides: Map<LocalDate, List<AstroEvent>>,
        val dailySummary: Map<LocalDate, String>
    )

    private fun fetchOpenMeteoMarine(lat: Double, lon: Double): MarineFetchResult {
        val tidesMap = mutableMapOf<LocalDate, MutableList<AstroEvent>>()
        val summaryMap = mutableMapOf<LocalDate, String>()
        val coast = getNearestCoastPoint(lat, lon) ?: return MarineFetchResult(tidesMap, summaryMap)
        try {
            val url = "https://marine-api.open-meteo.com/v1/marine?latitude=${coast.marineLat}&longitude=${coast.marineLon}" +
                "&hourly=sea_level_height_msl,wave_height,wave_period,sea_surface_temperature&timezone=auto&forecast_days=4"
            val resp = httpGet(url, Charset.forName("UTF-8")) ?: return MarineFetchResult(tidesMap, summaryMap)
            val hourly = JSONObject(resp).optJSONObject("hourly") ?: return MarineFetchResult(tidesMap, summaryMap)
            val times = hourly.getJSONArray("time")
            val levels = hourly.optJSONArray("sea_level_height_msl")
            val waveHeights = hourly.optJSONArray("wave_height")
            val wavePeriods = hourly.optJSONArray("wave_period")
            val waterTemps = hourly.optJSONArray("sea_surface_temperature")

            val n = times.length()

            // Resumen diario de agua del mar y oleaje
            val waterByDay = mutableMapOf<LocalDate, MutableList<Double>>()
            val waveByDay = mutableMapOf<LocalDate, MutableList<Double>>()
            val periodByDay = mutableMapOf<LocalDate, MutableList<Double>>()
            for (i in 0 until n) {
                val d = try { LocalDate.parse(times.getString(i).substring(0, 10)) } catch (_: Exception) { continue }
                val wt = waterTemps?.optDouble(i, Double.NaN) ?: Double.NaN
                val wh = waveHeights?.optDouble(i, Double.NaN) ?: Double.NaN
                val wp = wavePeriods?.optDouble(i, Double.NaN) ?: Double.NaN
                if (!wt.isNaN()) waterByDay.getOrPut(d) { mutableListOf() }.add(wt)
                if (!wh.isNaN()) waveByDay.getOrPut(d) { mutableListOf() }.add(wh)
                if (!wp.isNaN()) periodByDay.getOrPut(d) { mutableListOf() }.add(wp)
            }
            val allMarineDays = (waterByDay.keys + waveByDay.keys).toSet()
            for (d in allMarineDays) {
                val parts = mutableListOf<String>()
                val wList = waterByDay[d]
                if (!wList.isNullOrEmpty()) {
                    parts.add(String.format(Locale.US, "Agua %.1f°C", wList.average()))
                }
                val hList = waveByDay[d]
                if (!hList.isNullOrEmpty()) {
                    val maxWave = hList.maxOrNull() ?: 0.0
                    val pList = periodByDay[d]
                    val periodBit = if (!pList.isNullOrEmpty()) " (${pList.average().roundToInt()} s)" else ""
                    parts.add(String.format(Locale.US, "Oleaje %.1f m%s", maxWave, periodBit))
                }
                if (parts.isNotEmpty()) {
                    summaryMap[d] = "🌊 Mar (${coast.name}): ${parts.joinToString(" • ")}"
                }
            }

            if (levels != null) {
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

                        val dayList = tidesMap.getOrPut(eventDate) { mutableListOf() }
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
            }
        } catch (_: Exception) {}
        return MarineFetchResult(tidesMap, summaryMap)
    }

    private fun fetchOpenMeteoHourlyWithSunMoonAndTides(
        lat: Double,
        lon: Double,
        preloadedJson: String? = null
    ): List<TimelineItem> {
        return try {
            val resp = preloadedJson ?: run {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                        "&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability,weather_code," +
                        "wind_speed_10m,wind_gusts_10m,wind_direction_10m,uv_index,relative_humidity_2m,dew_point_2m," +
                        "cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high,surface_pressure" +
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
            val apparents = hourly.optJSONArray("apparent_temperature")
            val rains = hourly.getJSONArray("precipitation")
            val rainProbs = hourly.optJSONArray("precipitation_probability")
            val codes = hourly.getJSONArray("weather_code")
            val speeds = hourly.getJSONArray("wind_speed_10m")
            val gusts = hourly.optJSONArray("wind_gusts_10m")
            val dirs = hourly.optJSONArray("wind_direction_10m")
            val uvs = hourly.optJSONArray("uv_index")
            val humidities = hourly.optJSONArray("relative_humidity_2m")
            val dewPoints = hourly.optJSONArray("dew_point_2m")
            val clouds = hourly.optJSONArray("cloud_cover")
            val cloudsLow = hourly.optJSONArray("cloud_cover_low")
            val cloudsMid = hourly.optJSONArray("cloud_cover_mid")
            val cloudsHigh = hourly.optJSONArray("cloud_cover_high")
            val pressures = hourly.optJSONArray("surface_pressure")

            val result = mutableListOf<TimelineItem>()
            val nowDate = LocalDate.now()
            val maxDateExclusive = nowDate.plusDays(7)
            val nowHour = LocalTime.now().hour
            val diasSemana = listOf("Domingo", "Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado")
            val nearCoast = getNearestCoastPoint(lat, lon) != null
            val marineRes = if (nearCoast) fetchOpenMeteoMarine(lat, lon) else MarineFetchResult(emptyMap(), emptyMap())

            val mapByDate = mutableMapOf<LocalDate, MutableList<TimelineItem>>()
            val cloudByDateHour = mutableMapOf<String, Int>()

            for (i in 0 until times.length()) {
                val tStr = times.getString(i)
                val dateStr = tStr.substring(0, 10)
                val hourStr = tStr.substring(11, 13)
                val minStr = tStr.substring(14, 16)
                val hInt = hourStr.toIntOrNull() ?: 0
                val mInt = minStr.toIntOrNull() ?: 0

                val cValRaw = clouds?.optDouble(i, Double.NaN) ?: Double.NaN
                val cVal = if (cValRaw.isNaN()) -1 else cValRaw.roundToInt()
                if (cVal >= 0 && tStr.length >= 13) {
                    cloudByDateHour[tStr.substring(0, 13)] = cVal
                }

                val date = LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                if (date < nowDate || !date.isBefore(maxDateExclusive)) continue
                if (date == nowDate && hInt < nowHour) continue

                val dayLabel = when (date) {
                    nowDate -> "Hoy"
                    nowDate.plusDays(1) -> "Mañana (${diasSemana[date.dayOfWeek.value % 7]})"
                    else -> "${diasSemana[date.dayOfWeek.value % 7]} ${date.dayOfMonth}"
                }

                val temp = temps.optDouble(i, 0.0).roundToInt().toString()
                val appRaw = apparents?.optDouble(i, Double.NaN) ?: Double.NaN
                val appVal = if (appRaw.isNaN()) Int.MIN_VALUE else appRaw.roundToInt()
                val rainMm = rains.optDouble(i, 0.0)
                val rainLiters = formatLiters(rainMm.toString())
                val rainProbRaw = if (rainProbs != null && i < rainProbs.length()) rainProbs.optDouble(i, -1.0) else -1.0
                val rainProbVal = if (rainProbRaw >= 0.0 && !rainProbRaw.isNaN()) rainProbRaw.roundToInt() else -1
                val icon = wmoCodeToEmoji(codes.optInt(i, 0))
                val spd = speeds.optDouble(i, 0.0).roundToInt()
                val gustRaw = gusts?.optDouble(i, Double.NaN) ?: Double.NaN
                val gustVal = if (gustRaw.isNaN()) -1 else gustRaw.roundToInt()
                val deg = dirs?.optInt(i, 0) ?: 0
                val windStr = "${degreesToArrow(deg)} ${windSpeedToBars(spd)} $spd"
                val uvRaw = uvs?.optDouble(i, 0.0) ?: 0.0
                val uvVal = if (uvRaw.isNaN()) 0 else uvRaw.roundToInt()
                val humRaw = humidities?.optDouble(i, Double.NaN) ?: Double.NaN
                val humVal = if (humRaw.isNaN()) -1 else humRaw.roundToInt()
                val dewRaw = dewPoints?.optDouble(i, Double.NaN) ?: Double.NaN
                val dewVal = if (dewRaw.isNaN()) Int.MIN_VALUE else dewRaw.roundToInt()
                val cLowRaw = cloudsLow?.optDouble(i, Double.NaN) ?: Double.NaN
                val cMidRaw = cloudsMid?.optDouble(i, Double.NaN) ?: Double.NaN
                val cHighRaw = cloudsHigh?.optDouble(i, Double.NaN) ?: Double.NaN
                val cLowVal = if (cLowRaw.isNaN()) -1 else cLowRaw.roundToInt()
                val cMidVal = if (cMidRaw.isNaN()) -1 else cMidRaw.roundToInt()
                val cHighVal = if (cHighRaw.isNaN()) -1 else cHighRaw.roundToInt()
                val pRaw = pressures?.optDouble(i, Double.NaN) ?: Double.NaN
                val pVal = if (pRaw.isNaN()) -1 else pRaw.roundToInt()
                val pPrev = if (i >= 3) (pressures?.optDouble(i - 3, Double.NaN) ?: Double.NaN) else Double.NaN
                val pTrend = when {
                    pRaw.isNaN() || pPrev.isNaN() -> ""
                    (pRaw - pPrev) >= 1.2 -> "↗️"
                    (pRaw - pPrev) <= -1.2 -> "↘️"
                    else -> "→"
                }

                val listForDay = mapByDate.getOrPut(date) { mutableListOf() }
                val dayMarineStr = if (listForDay.isEmpty()) marineRes.dailySummary[date].orEmpty() else ""
                listForDay.add(
                    TimelineItem(
                        dayLabel = dayLabel, hour = hourStr, sortMinute = hInt * 60 + mInt, timeStr = "",
                        isAstroEvent = false, astroTitle = "", astroDetails = "", iconEmoji = "", isGoodPhoto = false,
                        icon = icon, temp = temp, wind = windStr, rainLiters = rainLiters,
                        uv = uvVal, itemDate = date.toString(), rainProb = rainProbVal,
                        apparentTemp = appVal, windGust = gustVal, humidity = humVal, dewPoint = dewVal,
                        cloudCover = cVal, cloudLow = cLowVal, cloudMid = cMidVal, cloudHigh = cHighVal,
                        pressureHpa = pVal, pressureTrend = pTrend, marineSummary = dayMarineStr
                    )
                )
            }

            for ((date, dayItems) in mapByDate) {
                if (date < nowDate) continue
                val astroEvents = buildAstroAndTideEventsForDay(
                    date, lat, lon, nearCoast,
                    sunMap[date],
                    marineRes.tides[date],
                    cloudByDateHour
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
        openMeteoTides: List<AstroEvent>?,
        cloudByDateHour: Map<String, Int> = emptyMap()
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
            val astroMatch = lunarWindow.isMoonriseGood(moonInfo.riseTotalMins, sun.sunsetTotalMins)
            val riseKey = String.format(Locale.US, "%sT%02d", date.toString(), moonInfo.riseHour.coerceIn(0, 23))
            val riseCloud = cloudByDateHour[riseKey] ?: -1
            val (titleStr, isGood) = when {
                !astroMatch -> "Salida de la Luna" to false
                riseCloud < 0 || riseCloud < 40 -> "Salida Luna (📷 ¡Óptima!)" to true
                riseCloud < 75 -> "Salida Luna (📷⛅ Nubes $riseCloud%)" to true
                else -> "Salida Luna (📷☁️ Nublado $riseCloud%)" to false
            }
            val cloudSuffix = if (riseCloud >= 0) " • ☁️ $riseCloud%" else ""
            list.add(
                AstroEvent(
                    hourInt = moonInfo.riseHour.coerceIn(0, 23),
                    exactMinute = moonInfo.riseTotalMins,
                    timeStr = moonInfo.riseTimeStr,
                    title = titleStr,
                    details = "Azimut: ${moonInfo.riseAzimuth}° • ${moonInfo.phaseName} (${moonInfo.illumination}%)$cloudSuffix",
                    iconEmoji = moonInfo.phaseEmoji,
                    isGoodPhoto = isGood
                )
            )
        }

        if (moonInfo.setTotalMins >= 0) {
            val astroMatch = lunarWindow.isMoonsetGood(moonInfo.setTotalMins, sun.sunriseTotalMins)
            val setKey = String.format(Locale.US, "%sT%02d", date.toString(), moonInfo.setHour.coerceIn(0, 23))
            val setCloud = cloudByDateHour[setKey] ?: -1
            val (titleStr, isGood) = when {
                !astroMatch -> "Puesta de la Luna" to false
                setCloud < 0 || setCloud < 40 -> "Puesta Luna (📷 ¡Óptima!)" to true
                setCloud < 75 -> "Puesta Luna (📷⛅ Nubes $setCloud%)" to true
                else -> "Puesta Luna (📷☁️ Nublado $setCloud%)" to false
            }
            val cloudSuffix = if (setCloud >= 0) " • ☁️ $setCloud%" else ""
            list.add(
                AstroEvent(
                    hourInt = moonInfo.setHour.coerceIn(0, 23),
                    exactMinute = moonInfo.setTotalMins,
                    timeStr = moonInfo.setTimeStr,
                    title = titleStr,
                    details = "Fase: ${moonInfo.phaseName} (${moonInfo.illumination}%)$cloudSuffix",
                    iconEmoji = moonInfo.phaseEmoji,
                    isGoodPhoto = isGood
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
        val rainProb: Int = -1,
        val apparentTemp: Int = Int.MIN_VALUE,
        val windGust: Int = -1,
        val humidity: Int = -1,
        val dewPoint: Int = Int.MIN_VALUE,
        val cloudCover: Int = -1,
        val cloudLow: Int = -1,
        val cloudMid: Int = -1,
        val cloudHigh: Int = -1,
        val pressureHpa: Int = -1,
        val pressureTrend: String = "",
        val marineSummary: String = ""
    )
}

object MainActivityHelper {
    const val PREF_LUNAR_SUNRISE_BEFORE_H = "lunar_sunrise_before_hours"
    const val PREF_LUNAR_SUNRISE_AFTER_H = "lunar_sunrise_after_hours"
    const val PREF_LUNAR_SUNSET_BEFORE_H = "lunar_sunset_before_hours"
    const val PREF_LUNAR_SUNSET_AFTER_H = "lunar_sunset_after_hours"
    const val DEFAULT_LUNAR_WINDOW_HOURS = 2.5f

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

        val zone = ZoneId.systemDefault()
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
        val zone = ZoneId.systemDefault()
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
        val en = AppLang.isEnglish()
        val (name, emoji) = when {
            illum < 3 -> Pair(if (en) "New Moon" else "Nueva", "🌑")
            phaseAngle < 180.0 && illum < 45 -> Pair(if (en) "Waxing Crescent" else "Creciente", "🌒")
            phaseAngle < 180.0 && illum in 45..55 -> Pair(if (en) "First Quarter" else "Cuarto Creciente", "🌓")
            phaseAngle < 180.0 -> Pair(if (en) "Waxing Gibbous" else "Gibosa Creciente", "🌔")
            illum > 97 -> Pair(if (en) "Full Moon" else "Llena", "🌕")
            phaseAngle >= 180.0 && illum > 55 -> Pair(if (en) "Waning Gibbous" else "Gibosa Menguante", "🌖")
            phaseAngle >= 180.0 && illum in 45..55 -> Pair(if (en) "Last Quarter" else "Cuarto Menguante", "🌗")
            else -> Pair(if (en) "Waning Crescent" else "Menguante", "🌘")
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

    /**
     * Calcula la altura (°) y acimut (° desde Norte en sentido horario) del Sol.
     */
    fun getSunAltAz(zdt: ZonedDateTime, lat: Double, lon: Double): Pair<Double, Double> {
        val d = toDaysJ2000(zdt)
        val g = Math.toRadians((357.529 + 0.98560028 * d) % 360.0)
        val q = (280.459 + 0.98564736 * d) % 360.0
        val L = Math.toRadians((q + 1.915 * sin(g) + 0.020 * sin(2.0 * g)) % 360.0)
        val e = Math.toRadians(23.439 - 0.00000036 * d)

        val ra = atan2(cos(e) * sin(L), cos(L))
        val dec = asin((sin(e) * sin(L)).coerceIn(-1.0, 1.0))

        val gmst = (280.46061837 + 360.98564736629 * d) % 360.0
        val lst = Math.toRadians((gmst + lon + 360.0) % 360.0)
        val ha = lst - ra

        val latRad = Math.toRadians(lat)
        val sinAlt = sin(latRad) * sin(dec) + cos(latRad) * cos(dec) * cos(ha)
        val alt = Math.toDegrees(asin(sinAlt.coerceIn(-1.0, 1.0)))

        val y = sin(ha)
        val x = cos(ha) * sin(latRad) - tan(dec) * cos(latRad)
        val az = (Math.toDegrees(atan2(y, x)) + 180.0 + 360.0) % 360.0

        return Pair(alt, az)
    }

    data class SunAzimuthInfo(
        val sunriseAzDeg: Double,
        val sunsetAzDeg: Double,
        val sunriseTimeStr: String,
        val sunsetTimeStr: String
    )

    fun calculateSunAzimuths(date: LocalDate, lat: Double, lon: Double): SunAzimuthInfo {
        val sun = calculateSunTimesStatic(date, lat, lon)
        val zone = ZoneId.systemDefault()
        val srZdt = date.atStartOfDay(zone).plusMinutes(sun.sunriseTotalMins.toLong())
        val ssZdt = date.atStartOfDay(zone).plusMinutes(sun.sunsetTotalMins.toLong())
        val srAz = getSunAltAz(srZdt, lat, lon).second
        val ssAz = getSunAltAz(ssZdt, lat, lon).second
        return SunAzimuthInfo(
            sunriseAzDeg = srAz,
            sunsetAzDeg = ssAz,
            sunriseTimeStr = String.format("%02d:%02d", sun.sunriseHour, sun.sunriseMin),
            sunsetTimeStr = String.format("%02d:%02d", sun.sunsetHour, sun.sunsetMin)
        )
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

    fun getMoonIlluminationAndPhase(zdt: ZonedDateTime): Pair<Int, Double> {
        val d = toDaysJ2000(zdt)
        val D = (297.850 + 12.190749 * d) % 360.0
        val normD = if (D < 0) D + 360.0 else D
        val rawIllum = (1.0 - cos(Math.toRadians(normD))) / 2.0 * 100.0
        val illum = if (rawIllum.isNaN()) 50 else rawIllum.roundToInt().coerceIn(0, 100)
        return Pair(illum, normD)
    }

    fun azimuthToCardinal(az: Int): String {
        val dirs = if (AppLang.isEnglish()) {
            arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        } else {
            arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSO", "SO", "OSO", "O", "ONO", "NO", "NNO")
        }
        val idx = (((az % 360) + 360) % 360 / 22.5).roundToInt() % 16
        return "${((az % 360) + 360) % 360}° ${dirs[idx]}"
    }
}