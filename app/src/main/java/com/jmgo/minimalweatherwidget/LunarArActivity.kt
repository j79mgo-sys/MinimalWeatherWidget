package com.jmgo.minimalweatherwidget

import android.Manifest
import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Visor de Realidad Aumentada (RA) Lunar y Solar estilo PhotoPills.
 *
 * Características:
 * - Cámara en vivo (CameraX) con soporte de zoom óptico + digital exacto:
 *   1x, 2x, 5x, 10x, 25x, 50x, 75x, 100x y 120x.
 * - Proyección 3D real mediante TYPE_ROTATION_VECTOR + declinación magnética (GeomagneticField)
 *   y FOV real leído del sensor de cámara del dispositivo.
 * - Calibración guiada apuntando al Sol real (o Luna real) + ajuste fino táctil.
 * - Modo "❄️ Congelar" que congela la imagen de cámara y la orientación para probar
 *   25x–120x y deslizar la hora/fecha sin temblor de pulso.
 * - Marco guía de encuadre opcional (25x / 50x / 75x / 100x / 120x) al apuntar en gran angular.
 */
class LunarArActivity : ComponentActivity(), SensorEventListener {

    companion object {
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LON = "extra_lon"
        const val EXTRA_DATE = "extra_date"
        const val EXTRA_MINUTE = "extra_minute"
        const val EXTRA_ZOOM_X = "extra_zoom_x"

        private const val PREF_CAL_AZ = "lunar_ar_cal_az_deg"
        private const val PREF_CAL_ALT = "lunar_ar_cal_alt_deg"
        private const val PREF_CAL_SOURCE = "lunar_ar_cal_source"
        private const val PREF_CAL_TS = "lunar_ar_cal_ts"
        private const val CAL_VALID_MS = 3 * 60 * 60 * 1000L // 3 horas

        private val ZOOM_PRESETS = floatArrayOf(1f, 2f, 5f, 10f, 25f, 50f, 75f, 100f, 120f)
        private val FRAME_GUIDE_PRESETS = floatArrayOf(0f, 25f, 50f, 75f, 100f, 120f)

        // Diámetros angulares reales (grados)
        private const val MOON_ANGULAR_DIAM_DEG = 0.518
        private const val SUN_ANGULAR_DIAM_DEG = 0.533

        fun launch(
            context: Context,
            lat: Double,
            lon: Double,
            date: LocalDate = LocalDate.now(),
            minuteOfDay: Int = -1,
            zoomX: Float = 1f
        ) {
            val intent = Intent(context, LunarArActivity::class.java).apply {
                putExtra(EXTRA_LAT, lat)
                putExtra(EXTRA_LON, lon)
                putExtra(EXTRA_DATE, date.toString())
                putExtra(EXTRA_MINUTE, minuteOfDay)
                putExtra(EXTRA_ZOOM_X, zoomX)
            }
            context.startActivity(intent)
        }
    }

    private enum class CalibrationMode {
        NONE,
        SUN,
        MOON
    }

    private data class SkyTrackPoint(
        val minuteOfDay: Int,
        val altDeg: Double,
        val azDeg: Double
    )

    private data class Projected(
        val sx: Float,
        val sy: Float,
        val xs: Double,
        val ys: Double,
        val forward: Double
    ) {
        val inFront: Boolean get() = forward > 0.05
    }

    private var lat: Double = 36.4578
    private var lon: Double = -5.9272
    private var selectedDate: LocalDate = LocalDate.now()
    private var selectedMinute: Int = 12 * 60
    private var currentZoomX: Float = 1f
    private var frameGuideZoomX: Float = 0f // 0 = sin marco guía
    private var showSunTrack: Boolean = true
    private var calibrationMode: CalibrationMode = CalibrationMode.NONE

    // Calibración de desvío angular (grados reales = sensor + offset)
    private var calAzOffsetDeg: Double = 0.0
    private var calAltOffsetDeg: Double = 0.0
    private var calSourceTag: String = ""

    // Modo Congelar (Freeze)
    private var isFrozen: Boolean = false
    private var frozenBitmap: Bitmap? = null
    private var frozenHwZoom: Float = 1f
    private val frozenScreenMatrix = FloatArray(9)

    // Cámara CameraX
    private lateinit var previewView: PreviewView
    private lateinit var frozenImageView: ImageView
    private lateinit var overlayView: SkyArOverlayView
    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private var hwMinZoom: Float = 1f
    private var hwMaxZoom: Float = 10f
    private var currentHwZoom: Float = 1f
    private var cameraPermissionGranted: Boolean = false

    // Geometría física del sensor de cámara (1x)
    private var camFocalMm: Float = 6.8f
    private var camSensorLongMm: Float = 9.8f
    private var camSensorShortMm: Float = 7.35f

    // Sensores
    private var sensorManager: SensorManager? = null
    private var rotationSensor: Sensor? = null
    private var declinationDeg: Float = 0f
    private var hasSensorData: Boolean = false
    private val smoothedQuat = FloatArray(4) { if (it == 3) 1f else 0f } // [x, y, z, w]
    private var quatInitialized = false
    private val rawRotMatrix = FloatArray(9)
    private val screenRotMatrix = FloatArray(9)
    private val activeScreenMatrix = FloatArray(9)

    // Referencias UI
    private lateinit var tvHudOrientation: TextView
    private lateinit var tvHudCalBadge: TextView
    private lateinit var tvZoomInfo: TextView
    private lateinit var tvDateLabel: TextView
    private lateinit var tvTimeLabel: TextView
    private lateinit var tvMoonMetrics: TextView
    private lateinit var tvLightBadge: TextView
    private lateinit var seekTime: SeekBar
    private lateinit var btnFreeze: TextView
    private lateinit var btnSunToggle: TextView
    private lateinit var btnFrameGuide: TextView
    private lateinit var btnEnableCam: TextView
    private lateinit var calBanner: LinearLayout
    private lateinit var tvCalTitle: TextView
    private lateinit var tvCalHint: TextView
    private lateinit var btnCalConfirm: TextView
    private lateinit var btnCalSwitchTarget: TextView
    private val zoomChipViews = LinkedHashMap<Float, TextView>()

    // Caché astronómica para el día seleccionado
    private var moonTrack: List<SkyTrackPoint> = emptyList()
    private var sunTrack: List<SkyTrackPoint> = emptyList()
    private var cachedMoonRiseMin: Int = -1
    private var cachedMoonSetMin: Int = -1
    private var cachedMoonRiseAz: Double = 90.0
    private var cachedMoonSetAz: Double = 270.0
    private var cachedSunRiseMin: Int = -1
    private var cachedSunSetMin: Int = -1

    private val localZone: ZoneId get() = ZoneId.systemDefault()

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        cameraPermissionGranted = granted
        if (granted) {
            btnEnableCam.visibility = View.GONE
            startCameraPreview()
        } else {
            btnEnableCam.visibility = View.VISIBLE
            Toast.makeText(
                this,
                AppLang.tr(
                    this,
                    "Sin permiso de cámara: usando modo cielo simulado con sensores.",
                    "Camera permission denied: running sensor sky simulation."
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        lat = intent.getDoubleExtra(EXTRA_LAT, 36.4578)
        lon = intent.getDoubleExtra(EXTRA_LON, -5.9272)
        val dateExtra = intent.getStringExtra(EXTRA_DATE)
        selectedDate = try {
            if (!dateExtra.isNullOrBlank()) LocalDate.parse(dateExtra) else LocalDate.now()
        } catch (_: Exception) {
            LocalDate.now()
        }
        val nowZdt = ZonedDateTime.now(localZone)
        val minExtra = intent.getIntExtra(EXTRA_MINUTE, -1)
        selectedMinute = if (minExtra in 0..1439) minExtra else (nowZdt.hour * 60 + nowZdt.minute)
        val zoomExtra = intent.getFloatExtra(EXTRA_ZOOM_X, 1f)
        currentZoomX = ZOOM_PRESETS.minByOrNull { abs(it - zoomExtra) } ?: 1f

        // Declinación magnética real para convertir Norte Magnético -> Norte Geográfico
        declinationDeg = try {
            GeomagneticField(lat.toFloat(), lon.toFloat(), 50f, System.currentTimeMillis()).declination
        } catch (_: Exception) {
            0f
        }

        // Recuperar calibración reciente si tiene menos de 3 h
        loadRecentCalibration()

        // Leer características ópticas reales del sensor trasero
        readRearCameraPhysicalSpecs()

        // Inicializar sensores
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        // Construir interfaz
        buildUi()

        // Precalcular arcos de Luna y Sol del día seleccionado
        recomputeDayTracks()
        updateBottomPanels()
        applyZoomLevel(currentZoomX)

        // Comprobar o solicitar permiso de cámara
        cameraPermissionGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        if (cameraPermissionGranted) {
            btnEnableCam.visibility = View.GONE
            startCameraPreview()
        } else {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        frozenBitmap?.recycle()
        frozenBitmap = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    private fun loadRecentCalibration() {
        val prefs = getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val ts = prefs.getLong(PREF_CAL_TS, 0L)
        if (ts > 0L && (System.currentTimeMillis() - ts) < CAL_VALID_MS) {
            calAzOffsetDeg = prefs.getFloat(PREF_CAL_AZ, 0f).toDouble()
            calAltOffsetDeg = prefs.getFloat(PREF_CAL_ALT, 0f).toDouble()
            calSourceTag = prefs.getString(PREF_CAL_SOURCE, "") ?: ""
        }
    }

    private fun saveCalibration(source: String) {
        calSourceTag = source
        getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE).edit()
            .putFloat(PREF_CAL_AZ, calAzOffsetDeg.toFloat())
            .putFloat(PREF_CAL_ALT, calAltOffsetDeg.toFloat())
            .putString(PREF_CAL_SOURCE, source)
            .putLong(PREF_CAL_TS, System.currentTimeMillis())
            .apply()
    }

    private fun resetCalibration() {
        calAzOffsetDeg = 0.0
        calAltOffsetDeg = 0.0
        calSourceTag = ""
        getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE).edit()
            .remove(PREF_CAL_AZ)
            .remove(PREF_CAL_ALT)
            .remove(PREF_CAL_SOURCE)
            .remove(PREF_CAL_TS)
            .apply()
        updateCalibrationBadge()
        overlayView.invalidate()
        Toast.makeText(
            this,
            AppLang.tr(this, "Calibración restablecida a brújula", "Calibration reset to compass"),
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun readRearCameraPhysicalSpecs() {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            for (camId in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(camId)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing != CameraCharacteristics.LENS_FACING_BACK) continue
                val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: continue
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: continue
                if (focals.isEmpty() || sensorSize.width <= 0f || sensorSize.height <= 0f) continue

                val longSide = max(sensorSize.width, sensorSize.height)
                val shortSide = min(sensorSize.width, sensorSize.height)
                val diag = hypot(longSide.toDouble(), shortSide.toDouble())
                // Elegir la focal cuya equivalencia en 35 mm sea más cercana a ~24 mm (lente 1x principal)
                val bestFocal = focals.minByOrNull { f ->
                    val eq35 = f * (43.27 / diag)
                    abs(eq35 - 24.5)
                } ?: focals[0]
                val eq35 = bestFocal * (43.27 / diag)
                if (eq35 in 18.0..34.0) {
                    camFocalMm = bestFocal
                    camSensorLongMm = longSide
                    camSensorShortMm = shortSide
                }
                break
            }
        } catch (_: Exception) {
        }
    }

    private fun startCameraPreview() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                provider.unbindAll()
                val camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
                activeCamera = camera
                val zs = camera.cameraInfo.zoomState.value
                if (zs != null) {
                    hwMinZoom = max(0.5f, zs.minZoomRatio)
                    hwMaxZoom = max(1f, zs.maxZoomRatio)
                }
                camera.cameraInfo.zoomState.observe(this) { state ->
                    if (state != null) {
                        hwMinZoom = max(0.5f, state.minZoomRatio)
                        hwMaxZoom = max(1f, state.maxZoomRatio)
                        updateZoomInfoLabel()
                    }
                }
                applyZoomLevel(currentZoomX)
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    AppLang.tr(this, "No se pudo iniciar la cámara: ${e.localizedMessage}", "Could not start camera: ${e.localizedMessage}"),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B1220"))
        }

        // Capa 0A: PreviewView de cámara en vivo (COMPATIBLE = TextureView para soportar scale + bitmap freeze)
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(previewView)

        // Capa 0B: Imagen congelada (modo ❄️ Congelar)
        frozenImageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(frozenImageView)

        // Capa 1: Overlay Canvas 3D de cielo, arco lunar, disco lunar/solar a escala real y diana
        overlayView = SkyArOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        var lastTouchX = 0f
        var lastTouchY = 0f
        var movedTouch = false
        overlayView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = ev.x
                    lastTouchY = ev.y
                    movedTouch = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - lastTouchX
                    val dy = ev.y - lastTouchY
                    if (hypot(dx.toDouble(), dy.toDouble()) > dpF(3f)) {
                        movedTouch = true
                        val fPx = computeFocalPx(overlayView.width, overlayView.height, currentZoomX)
                        if (fPx > 10f) {
                            // Arrastrar a la derecha desplaza el cielo hacia la derecha
                            val dAzDeg = Math.toDegrees(atan((dx / fPx).toDouble()))
                            val dAltDeg = Math.toDegrees(atan((-dy / fPx).toDouble()))
                            calAzOffsetDeg = normalizeAngle180(calAzOffsetDeg - dAzDeg)
                            calAltOffsetDeg = (calAltOffsetDeg - dAltDeg).coerceIn(-45.0, 45.0)
                            saveCalibration("manual")
                            updateCalibrationBadge()
                            overlayView.invalidate()
                        }
                        lastTouchX = ev.x
                        lastTouchY = ev.y
                    }
                    true
                }
                MotionEvent.ACTION_UP -> movedTouch
                else -> false
            }
        }
        root.addView(overlayView)

        // Capa 2: Barra superior translúcida
        val topContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(8))
            setBackgroundColor(Color.parseColor("#B30B1220"))
        }

        val btnClose = TextView(this).apply {
            text = "✕"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = pillDrawable("#CC1E293B", "#475569", 10)
            setOnClickListener { finish() }
        }

        val hudCenter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(6)
            }
        }
        tvHudOrientation = TextView(this).apply {
            text = "Az --° · Elev --°"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isSingleLine = true
        }
        tvHudCalBadge = TextView(this).apply {
            textSize = 10.5f
            setTextColor(Color.parseColor("#93C5FD"))
            isSingleLine = true
        }
        hudCenter.addView(tvHudOrientation)
        hudCenter.addView(tvHudCalBadge)

        fun makeTopChip(label: String, bgHex: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = pillDrawable(bgHex, "#64748B", 9)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5) }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

        val btnCalibrateSun = makeTopChip(
            AppLang.tr(this, "☀️ Calibrar", "☀️ Calibrate"),
            "#D97706"
        ) {
            if (calibrationMode == CalibrationMode.NONE) {
                enterCalibrationMode(CalibrationMode.SUN)
            } else {
                exitCalibrationMode()
            }
        }
        btnCalibrateSun.setOnLongClickListener {
            resetCalibration()
            true
        }

        btnSunToggle = makeTopChip("☀️", "#1E40AF") {
            showSunTrack = !showSunTrack
            btnSunToggle.background = pillDrawable(if (showSunTrack) "#1E40AF" else "#334155", "#64748B", 9)
            overlayView.invalidate()
        }

        btnFrameGuide = makeTopChip("📐", "#334155") {
            val curIdx = FRAME_GUIDE_PRESETS.indexOfFirst { abs(it - frameGuideZoomX) < 0.5f }
            val nextIdx = (curIdx + 1) % FRAME_GUIDE_PRESETS.size
            frameGuideZoomX = FRAME_GUIDE_PRESETS[nextIdx]
            btnFrameGuide.text = if (frameGuideZoomX > 0f) "📐${frameGuideZoomX.toInt()}x" else "📐"
            btnFrameGuide.background = pillDrawable(
                if (frameGuideZoomX > 0f) "#0F766E" else "#334155",
                "#64748B",
                9
            )
            overlayView.invalidate()
        }

        btnFreeze = makeTopChip("❄️", "#334155") {
            toggleFreezeMode()
        }

        topBar.addView(btnClose)
        topBar.addView(hudCenter)
        topBar.addView(btnCalibrateSun)
        topBar.addView(btnSunToggle)
        topBar.addView(btnFrameGuide)
        topBar.addView(btnFreeze)
        topContainer.addView(topBar)

        // Banner de calibración guiada con el Sol (o Luna real)
        calBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = pillDrawable("#E61E293B", "#F59E0B", 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(10), dp(8), dp(10), 0)
            }
        }
        tvCalTitle = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FDE68A"))
        }
        tvCalHint = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, dp(3), 0, dp(8))
        }
        val calBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        btnCalConfirm = TextView(this).apply {
            text = AppLang.tr(this@LunarArActivity, "✅ Fijar en la diana", "✅ Lock on target")
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = pillDrawable("#16A34A", "#4ADE80", 9)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { confirmActiveCalibration() }
        }
        btnCalSwitchTarget = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = pillDrawable("#334155", "#64748B", 9)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener {
                val next = if (calibrationMode == CalibrationMode.SUN) CalibrationMode.MOON else CalibrationMode.SUN
                enterCalibrationMode(next)
            }
        }
        val btnCalReset = TextView(this).apply {
            text = "↺"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = pillDrawable("#475569", "#64748B", 9)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener {
                resetCalibration()
                exitCalibrationMode()
            }
        }
        val btnCalCancel = TextView(this).apply {
            text = "✕"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = pillDrawable("#64748B", "#94A3B8", 9)
            setOnClickListener { exitCalibrationMode() }
        }
        calBtnRow.addView(btnCalConfirm)
        calBtnRow.addView(btnCalSwitchTarget)
        calBtnRow.addView(btnCalReset)
        calBtnRow.addView(btnCalCancel)
        calBanner.addView(tvCalTitle)
        calBanner.addView(tvCalHint)
        calBanner.addView(calBtnRow)
        topContainer.addView(calBanner)

        // Botón discreto para activar cámara si el usuario denegó permiso
        btnEnableCam = TextView(this).apply {
            text = AppLang.tr(this@LunarArActivity, "📷 Activar cámara", "📷 Enable camera")
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = pillDrawable("#CC2563EB", "#93C5FD", 18)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
            setOnClickListener { cameraPermLauncher.launch(Manifest.permission.CAMERA) }
        }
        topContainer.addView(btnEnableCam)

        root.addView(topContainer)

        // Capa 3: Panel inferior (Zoom 1x–120x + Máquina del Tiempo + métricas lunares)
        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(Color.parseColor("#CC0B1220"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        // Info del zoom y tamaño aparente de la Luna
        tvZoomInfo = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#93C5FD"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(5))
        }
        bottomPanel.addView(tvZoomInfo)

        // Tira horizontal de presets de Zoom: 1x 2x 5x 10x 25x 50x 75x 100x 120x
        val zoomScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        zoomChipViews.clear()
        for (z in ZOOM_PRESETS) {
            val chip = TextView(this).apply {
                text = "${z.toInt()}x"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(11), dp(6), dp(11), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                isClickable = true
                isFocusable = true
                setOnClickListener { applyZoomLevel(z) }
            }
            zoomChipViews[z] = chip
            zoomRow.addView(chip)
        }
        zoomScroll.addView(zoomRow)
        bottomPanel.addView(zoomScroll)

        // Fila fecha + botones rápidos (Salida / Puesta / Ahora)
        val dateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }

        fun makeMiniBtn(label: String, bgHex: String = "#1E293B", onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = pillDrawable(bgHex, "#475569", 8)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

        val btnPrevDay = makeMiniBtn("◀") { shiftDate(-1) }
        tvDateLabel = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = pillDrawable("#1E293B", "#475569", 8)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            setOnClickListener {
                DatePickerDialog(
                    this@LunarArActivity,
                    { _, y, m, d ->
                        selectedDate = LocalDate.of(y, m + 1, d)
                        recomputeDayTracks()
                        updateBottomPanels()
                        overlayView.invalidate()
                    },
                    selectedDate.year,
                    selectedDate.monthValue - 1,
                    selectedDate.dayOfMonth
                ).show()
            }
        }
        val btnNextDay = makeMiniBtn("▶") { shiftDate(1) }
        val btnNow = makeMiniBtn(AppLang.tr(this, "Ahora", "Now"), "#1D4ED8") {
            val now = ZonedDateTime.now(localZone)
            selectedDate = now.toLocalDate()
            selectedMinute = now.hour * 60 + now.minute
            recomputeDayTracks()
            updateBottomPanels()
            overlayView.invalidate()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5) }
        }
        val btnJumpRise = makeMiniBtn("🌙↑", "#065F46") {
            if (cachedMoonRiseMin in 0..1439) {
                selectedMinute = cachedMoonRiseMin
                updateBottomPanels()
                overlayView.invalidate()
            } else {
                Toast.makeText(this, AppLang.tr(this, "Sin salida lunar este día", "No moonrise this day"), Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        }
        val btnJumpSet = makeMiniBtn("🌙↓", "#881337") {
            if (cachedMoonSetMin in 0..1439) {
                selectedMinute = cachedMoonSetMin
                updateBottomPanels()
                overlayView.invalidate()
            } else {
                Toast.makeText(this, AppLang.tr(this, "Sin puesta lunar este día", "No moonset this day"), Toast.LENGTH_SHORT).show()
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        }

        dateRow.addView(btnPrevDay)
        dateRow.addView(tvDateLabel)
        dateRow.addView(btnNextDay)
        dateRow.addView(btnNow)
        dateRow.addView(btnJumpRise)
        dateRow.addView(btnJumpSet)
        bottomPanel.addView(dateRow)

        // Fila hora + estado lunar + fase de luz
        val timeInfoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(2) }
        }
        tvTimeLabel = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FDE68A"))
        }
        tvMoonMetrics = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
        }
        tvLightBadge = TextView(this).apply {
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(dp(7), dp(3), dp(7), dp(3))
        }
        timeInfoRow.addView(tvTimeLabel)
        timeInfoRow.addView(tvMoonMetrics)
        timeInfoRow.addView(tvLightBadge)
        bottomPanel.addView(timeInfoRow)

        // Deslizador de hora (00:00 – 23:59)
        seekTime = SeekBar(this).apply {
            max = 1439
            progress = selectedMinute
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        selectedMinute = progress.coerceIn(0, 1439)
                        updateBottomPanels(updateSeekBar = false)
                        overlayView.invalidate()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        bottomPanel.addView(seekTime)

        root.addView(bottomPanel)

        // Respetar barras de sistema (edge-to-edge)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(dp(10) + sys.left, dp(10) + sys.top, dp(10) + sys.right, dp(8))
            bottomPanel.setPadding(dp(10) + sys.left, dp(8), dp(10) + sys.right, dp(10) + sys.bottom)
            insets
        }

        setContentView(root)
        updateCalibrationBadge()
    }

    private fun pillDrawable(fillHex: String, strokeHex: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dpF(radiusDp.toFloat())
            setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun shiftDate(deltaDays: Long) {
        selectedDate = selectedDate.plusDays(deltaDays)
        recomputeDayTracks()
        updateBottomPanels()
        overlayView.invalidate()
    }

    private fun toggleFreezeMode() {
        if (!isFrozen) {
            val bmp = try {
                previewView.bitmap
            } catch (_: Exception) {
                null
            }
            if (bmp == null && cameraPermissionGranted) {
                Toast.makeText(
                    this,
                    AppLang.tr(this, "Esperando imagen de cámara...", "Waiting for camera frame..."),
                    Toast.LENGTH_SHORT
                ).show()
                return
            }
            isFrozen = true
            frozenBitmap?.recycle()
            frozenBitmap = bmp
            frozenHwZoom = currentHwZoom
            System.arraycopy(activeScreenMatrix, 0, frozenScreenMatrix, 0, 9)

            if (bmp != null) {
                frozenImageView.setImageBitmap(bmp)
                frozenImageView.visibility = View.VISIBLE
            }
            btnFreeze.text = "❄️ON"
            btnFreeze.background = pillDrawable("#0284C7", "#38BDF8", 9)
            applyZoomLevel(currentZoomX)
            Toast.makeText(
                this,
                AppLang.tr(
                    this,
                    "Encuadre congelado: ahora cambia entre 25x–120x y mueve la hora sin pulso.",
                    "Frame frozen: switch 25x–120x and slide time with zero shake."
                ),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            isFrozen = false
            frozenImageView.visibility = View.GONE
            frozenImageView.setImageDrawable(null)
            frozenBitmap?.recycle()
            frozenBitmap = null
            btnFreeze.text = "❄️"
            btnFreeze.background = pillDrawable("#334155", "#64748B", 9)
            applyZoomLevel(currentZoomX)
        }
        overlayView.invalidate()
    }

    private fun enterCalibrationMode(mode: CalibrationMode) {
        if (isFrozen) toggleFreezeMode()
        calibrationMode = mode
        calBanner.visibility = View.VISIBLE
        if (mode == CalibrationMode.SUN) {
            tvCalTitle.text = AppLang.tr(
                this,
                "☀️ Calibración con el Sol (en tiempo real)",
                "☀️ Sun Calibration (real-time)"
            )
            tvCalHint.text = AppLang.tr(
                this,
                "Sigue la flecha amarilla, centra el Sol real en la diana (sin mirarlo fijamente) y pulsa Fijar.",
                "Follow the amber arrow, center the real Sun on the crosshair (never stare directly) and tap Lock."
            )
            btnCalSwitchTarget.text = AppLang.tr(this, "🌙 Usar Luna", "🌙 Use Moon")
        } else {
            tvCalTitle.text = AppLang.tr(
                this,
                "🌙 Calibración con la Luna (en tiempo real)",
                "🌙 Moon Calibration (real-time)"
            )
            tvCalHint.text = AppLang.tr(
                this,
                "Sigue la flecha azul, centra la Luna real en la diana central y pulsa Fijar.",
                "Follow the blue arrow, center the real Moon on the crosshair and tap Lock."
            )
            btnCalSwitchTarget.text = AppLang.tr(this, "☀️ Usar Sol", "☀️ Use Sun")
        }
        // Bajar zoom a <= 5x para encontrar fácilmente el Sol/Luna al calibrar
        if (currentZoomX > 10f) {
            applyZoomLevel(5f)
        }
        overlayView.invalidate()
    }

    private fun exitCalibrationMode() {
        calibrationMode = CalibrationMode.NONE
        calBanner.visibility = View.GONE
        overlayView.invalidate()
    }

    private fun confirmActiveCalibration() {
        if (!hasSensorData) {
            Toast.makeText(this, AppLang.tr(this, "Esperando sensores...", "Waiting for sensors..."), Toast.LENGTH_SHORT).show()
            return
        }
        val nowZdt = ZonedDateTime.now(localZone)
        val (targetAlt, targetAz) = if (calibrationMode == CalibrationMode.SUN) {
            MainActivityHelper.getSunAltAz(nowZdt, lat, lon)
        } else {
            MainActivityHelper.getMoonAltAz(nowZdt, lat, lon)
        }
        val (rawAz, rawAlt) = getRawCameraCenterTrueAzAlt(activeScreenMatrix)
        calAzOffsetDeg = normalizeAngle180(targetAz - rawAz)
        calAltOffsetDeg = (targetAlt - rawAlt).coerceIn(-45.0, 45.0)
        val src = if (calibrationMode == CalibrationMode.SUN) "sun" else "moon"
        saveCalibration(src)
        updateCalibrationBadge()
        exitCalibrationMode()
        overlayView.invalidate()

        val msg = AppLang.tr(
            this,
            String.format(Locale.US, "✅ Calibrado con %s (ΔAz %+.1f°, ΔAlt %+.1f°)", if (src == "sun") "el Sol" else "la Luna", calAzOffsetDeg, calAltOffsetDeg),
            String.format(Locale.US, "✅ Calibrated with %s (ΔAz %+.1f°, ΔAlt %+.1f°)", if (src == "sun") "Sun" else "Moon", calAzOffsetDeg, calAltOffsetDeg)
        )
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun updateCalibrationBadge() {
        val hasCal = abs(calAzOffsetDeg) > 0.05 || abs(calAltOffsetDeg) > 0.05 || calSourceTag.isNotEmpty()
        if (!hasCal) {
            tvHudCalBadge.text = AppLang.tr(
                this,
                "🧭 Brújula · Pulsa ☀️ Calibrar para precisión máxima",
                "🧭 Compass · Tap ☀️ Calibrate for max accuracy"
            )
            tvHudCalBadge.setTextColor(Color.parseColor("#CBD5E1"))
        } else {
            val label = when (calSourceTag) {
                "sun" -> AppLang.tr(this, "✅ Calibrado con Sol", "✅ Sun-calibrated")
                "moon" -> AppLang.tr(this, "✅ Calibrado con Luna", "✅ Moon-calibrated")
                else -> AppLang.tr(this, "✋ Ajuste manual", "✋ Manual offset")
            }
            tvHudCalBadge.text = String.format(Locale.US, "%s (%+.1f° / %+.1f°)", label, calAzOffsetDeg, calAltOffsetDeg)
            tvHudCalBadge.setTextColor(Color.parseColor("#86EFAC"))
        }
    }

    private fun applyZoomLevel(zoomX: Float) {
        currentZoomX = zoomX.coerceIn(1f, 120f)

        if (isFrozen) {
            val scale = (currentZoomX / max(0.5f, frozenHwZoom)).coerceIn(0.5f, 60f)
            frozenImageView.scaleX = scale
            frozenImageView.scaleY = scale
        } else {
            val targetHw = currentZoomX.coerceIn(hwMinZoom, hwMaxZoom)
            currentHwZoom = targetHw
            try {
                activeCamera?.cameraControl?.setZoomRatio(targetHw)
            } catch (_: Exception) {
            }
            val digitalScale = (currentZoomX / max(0.5f, targetHw)).coerceIn(1f, 40f)
            previewView.scaleX = digitalScale
            previewView.scaleY = digitalScale
        }

        // Actualizar estilo de chips de zoom
        for ((z, chip) in zoomChipViews) {
            val active = abs(z - currentZoomX) < 0.25f
            chip.background = pillDrawable(
                if (active) "#2563EB" else "#1E293B",
                if (active) "#93C5FD" else "#475569",
                14
            )
            chip.setTextColor(if (active) Color.WHITE else Color.parseColor("#CBD5E1"))
        }

        updateZoomInfoLabel()
        overlayView.invalidate()
    }

    private fun updateZoomInfoLabel() {
        val w = if (overlayView.width > 0) overlayView.width else resources.displayMetrics.widthPixels
        val h = if (overlayView.height > 0) overlayView.height else resources.displayMetrics.heightPixels
        val focalPx = computeFocalPx(w, h, currentZoomX)
        val horizFovDeg = Math.toDegrees(2.0 * atan((w / 2.0) / focalPx))
        val moonPctWidth = ((MOON_ANGULAR_DIAM_DEG / max(0.05, horizFovDeg)) * 100.0).roundToInt()
        val eq35mm = (currentZoomX * 24f).roundToInt()
        val hwNote = if (isFrozen) {
            AppLang.tr(this, "❄️ Congelado", "❄️ Frozen")
        } else if (currentZoomX <= hwMaxZoom + 0.05f) {
            AppLang.tr(this, "Cámara ${currentZoomX.toInt()}x", "Cam ${currentZoomX.toInt()}x")
        } else {
            AppLang.tr(
                this,
                "Cám ${hwMaxZoom.toInt()}x + Dig ${(currentZoomX / hwMaxZoom).roundToInt()}x",
                "Cam ${hwMaxZoom.toInt()}x + Dig ${(currentZoomX / hwMaxZoom).roundToInt()}x"
            )
        }
        tvZoomInfo.text = String.format(
            Locale.US,
            "%dx (~%d mm) · FOV %.1f° · 🌙 ~%d%% %s · %s",
            currentZoomX.toInt(),
            eq35mm,
            horizFovDeg,
            moonPctWidth.coerceAtMost(999),
            AppLang.tr(this, "ancho", "width"),
            hwNote
        )
    }

    private fun recomputeDayTracks() {
        val mList = ArrayList<SkyTrackPoint>(97)
        val sList = ArrayList<SkyTrackPoint>(97)
        val dayStart = selectedDate.atStartOfDay(localZone)
        for (m in 0..1440 step 15) {
            val z = dayStart.plusMinutes(m.toLong())
            val (mAlt, mAz) = MainActivityHelper.getMoonAltAz(z, lat, lon)
            val (sAlt, sAz) = MainActivityHelper.getSunAltAz(z, lat, lon)
            mList.add(SkyTrackPoint(m, mAlt, mAz))
            sList.add(SkyTrackPoint(m, sAlt, sAz))
        }
        moonTrack = mList
        sunTrack = sList

        val moonDay = MainActivityHelper.calculateAccurateMoonData(selectedDate, lat, lon)
        cachedMoonRiseMin = moonDay.riseTotalMins
        cachedMoonSetMin = moonDay.setTotalMins
        cachedMoonRiseAz = if (cachedMoonRiseMin >= 0) {
            MainActivityHelper.getMoonAltAz(dayStart.plusMinutes(cachedMoonRiseMin.toLong()), lat, lon).second
        } else 90.0
        cachedMoonSetAz = if (cachedMoonSetMin >= 0) {
            MainActivityHelper.getMoonAltAz(dayStart.plusMinutes(cachedMoonSetMin.toLong()), lat, lon).second
        } else 270.0

        val sunDay = MainActivityHelper.calculateSunTimesStatic(selectedDate, lat, lon)
        cachedSunRiseMin = sunDay.sunriseTotalMins
        cachedSunSetMin = sunDay.sunsetTotalMins
    }

    private fun getSelectedZdt(): ZonedDateTime {
        return selectedDate.atStartOfDay(localZone).plusMinutes(selectedMinute.toLong())
    }

    private fun updateBottomPanels(updateSeekBar: Boolean = true) {
        val today = LocalDate.now(localZone)
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", AppLang.locale(this))
        val dateTxt = selectedDate.format(fmt).replaceFirstChar { it.uppercase() }
        tvDateLabel.text = when (selectedDate) {
            today -> "${AppLang.tr(this, "Hoy", "Today")} · $dateTxt"
            today.plusDays(1) -> "${AppLang.tr(this, "Mañana", "Tomorrow")} · $dateTxt"
            else -> "📅 $dateTxt"
        }

        val hh = selectedMinute / 60
        val mm = selectedMinute % 60
        tvTimeLabel.text = String.format(Locale.US, "%02d:%02d", hh, mm)
        if (updateSeekBar && seekTime.progress != selectedMinute) {
            seekTime.progress = selectedMinute
        }

        val zdt = getSelectedZdt()
        val (mAlt, mAz) = MainActivityHelper.getMoonAltAz(zdt, lat, lon)
        val (sAlt, _) = MainActivityHelper.getSunAltAz(zdt, lat, lon)
        val (illum, _) = MainActivityHelper.getMoonIlluminationAndPhase(zdt)
        val azCard = AppLang.azimuthToCardinal(((mAz.roundToInt() % 360) + 360) % 360, this)

        tvMoonMetrics.text = String.format(
            Locale.US,
            "🌙 %d%% · %s · %+.1f°",
            illum,
            azCard,
            mAlt
        )

        // Fase de luz solar (Día / Hora Dorada / Hora Azul / Noche)
        val (lightLabel, lightBg) = when {
            sAlt >= 6.0 -> AppLang.tr(this, "☀️ Día", "☀️ Day") to "#0369A1"
            sAlt >= -0.8 -> AppLang.tr(this, "🌅 Dorada", "🌅 Golden") to "#D97706"
            sAlt >= -6.0 -> AppLang.tr(this, "🌆 Azul", "🌆 Blue hr") to "#1D4ED8"
            sAlt >= -12.0 -> AppLang.tr(this, "🌌 Crepúsculo", "🌌 Twilight") to "#312E81"
            else -> AppLang.tr(this, "🌑 Noche", "🌑 Night") to "#1E293B"
        }
        tvLightBadge.text = lightLabel
        tvLightBadge.background = pillDrawable(lightBg, "#64748B", 8)
    }

    // =========================================================================
    // SENSORES (TYPE_ROTATION_VECTOR + SLERP anti-temblor)
    // =========================================================================
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return

        val q = FloatArray(4)
        SensorManager.getQuaternionFromVector(q, event.values)
        // Android devuelve [w, x, y, z]; lo guardamos como [x, y, z, w]
        val nx = q[1]
        val ny = q[2]
        val nz = q[3]
        val nw = q[0]

        if (!quatInitialized) {
            smoothedQuat[0] = nx
            smoothedQuat[1] = ny
            smoothedQuat[2] = nz
            smoothedQuat[3] = nw
            quatInitialized = true
        } else {
            var dot = smoothedQuat[0] * nx + smoothedQuat[1] * ny + smoothedQuat[2] * nz + smoothedQuat[3] * nw
            var tx = nx
            var ty = ny
            var tz = nz
            var tw = nw
            if (dot < 0f) {
                dot = -dot
                tx = -tx; ty = -ty; tz = -tz; tw = -tw
            }
            // Suavizado adaptativo: más estable al usar zoom alto y rápido al girar el móvil
            val baseAlpha = when {
                currentZoomX >= 50f -> 0.09f
                currentZoomX >= 25f -> 0.13f
                currentZoomX >= 10f -> 0.18f
                else -> 0.25f
            }
            val alpha = if (dot < 0.9985f) 0.42f else baseAlpha
            val rx = smoothedQuat[0] + alpha * (tx - smoothedQuat[0])
            val ry = smoothedQuat[1] + alpha * (ty - smoothedQuat[1])
            val rz = smoothedQuat[2] + alpha * (tz - smoothedQuat[2])
            val rw = smoothedQuat[3] + alpha * (tw - smoothedQuat[3])
            val invNorm = 1f / max(1e-6f, sqrt(rx * rx + ry * ry + rz * rz + rw * rw))
            smoothedQuat[0] = rx * invNorm
            smoothedQuat[1] = ry * invNorm
            smoothedQuat[2] = rz * invNorm
            smoothedQuat[3] = rw * invNorm
        }

        SensorManager.getRotationMatrixFromVector(rawRotMatrix, smoothedQuat)
        val displayRotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.rotation ?: Surface.ROTATION_0
        }
        val (axisX, axisY) = when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(rawRotMatrix, axisX, axisY, screenRotMatrix)
        hasSensorData = true

        if (!isFrozen) {
            System.arraycopy(screenRotMatrix, 0, activeScreenMatrix, 0, 9)
        }

        val mat = if (isFrozen) frozenScreenMatrix else activeScreenMatrix
        val (rawAz, rawAlt) = getRawCameraCenterTrueAzAlt(mat)
        val calAz = ((rawAz + calAzOffsetDeg) % 360.0 + 360.0) % 360.0
        val calAlt = (rawAlt + calAltOffsetDeg).coerceIn(-90.0, 90.0)
        val azCard = AppLang.azimuthToCardinal(calAz.roundToInt(), this)
        tvHudOrientation.text = String.format(Locale.US, "Az %s · Elev %+.1f°", azCard, calAlt)

        overlayView.invalidate()
    }

    /**
     * Devuelve (trueAzDeg, altDeg) hacia donde apunta el centro de la cámara trasera (-Z pantalla)
     * SIN aplicar todavía calAzOffsetDeg / calAltOffsetDeg.
     */
    private fun getRawCameraCenterTrueAzAlt(screenMat: FloatArray): Pair<Double, Double> {
        // La cámara trasera mira a lo largo de v_s = (0, 0, -1).
        // En mundo ENU: v_w = R_screen * (0, 0, -1) = (-r2, -r5, -r8)
        val wx = -screenMat[2].toDouble()
        val wy = -screenMat[5].toDouble()
        val wz = -screenMat[8].toDouble()
        val altDeg = Math.toDegrees(asin(wz.coerceIn(-1.0, 1.0)))
        val magAzDeg = (Math.toDegrees(atan2(wx, wy)) + 360.0) % 360.0
        val trueAzDeg = (magAzDeg + declinationDeg + 360.0) % 360.0
        return Pair(trueAzDeg, altDeg)
    }

    /**
     * Distancia focal efectiva en píxeles de pantalla para `PreviewView(FILL_CENTER)` al zoom `zoomX`.
     */
    private fun computeFocalPx(viewW: Int, viewH: Int, zoomX: Float): Float {
        if (viewW <= 0 || viewH <= 0) return 1600f * zoomX
        val isPortrait = viewH >= viewW
        val sensorW = if (isPortrait) camSensorShortMm else camSensorLongMm
        val sensorH = if (isPortrait) camSensorLongMm else camSensorShortMm
        val scalePxPerMm = max(viewW / sensorW, viewH / sensorH)
        return camFocalMm * scalePxPerMm * zoomX
    }

    private fun normalizeAngle180(deg: Double): Double {
        var a = (deg + 180.0) % 360.0
        if (a < 0) a += 360.0
        return a - 180.0
    }

    // =========================================================================
    // VISTA CANVAS 3D DE REALIDAD AUMENTADA
    // =========================================================================
    private inner class SkyArOverlayView(context: Context) : View(context) {

        private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9938BDF8")
            strokeWidth = dpF(1.4f)
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(dpF(8f), dpF(6f)), 0f)
        }
        private val cardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E0F2FE")
            textSize = dpF(12f)
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            setShadowLayer(dpF(3f), 0f, dpF(1f), Color.BLACK)
        }
        private val gridLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#99CBD5E1")
            textSize = dpF(10f)
            textAlign = Paint.Align.CENTER
            setShadowLayer(dpF(2f), 0f, dpF(1f), Color.BLACK)
        }
        private val moonArcAbovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC93C5FD")
            strokeWidth = dpF(2.2f)
            style = Paint.Style.STROKE
        }
        private val moonArcBelowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5594A3B8")
            strokeWidth = dpF(1.3f)
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(dpF(5f), dpF(5f)), 0f)
        }
        private val sunArcAbovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#BBFBBF24")
            strokeWidth = dpF(1.8f)
            style = Paint.Style.STROKE
        }
        private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CCFFFFFF")
            strokeWidth = dpF(1.4f)
            style = Paint.Style.STROKE
        }
        private val guideBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E62DD4BF")
            strokeWidth = dpF(1.8f)
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(dpF(7f), dpF(5f)), 0f)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.8f)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dpF(11.5f)
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            setShadowLayer(dpF(4f), 0f, dpF(1f), Color.BLACK)
        }
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC0F172A")
            style = Paint.Style.FILL
        }

        private fun projectSkyPoint(
            trueAzDeg: Double,
            altDeg: Double,
            mat: FloatArray,
            focalPx: Float,
            cx: Float,
            cy: Float
        ): Projected {
            // Descontamos calibración y declinación para pasar al marco magnético del sensor
            val adjAzDeg = trueAzDeg - calAzOffsetDeg - declinationDeg
            val adjAltDeg = (altDeg - calAltOffsetDeg).coerceIn(-89.9, 89.9)
            val azRad = Math.toRadians(adjAzDeg)
            val altRad = Math.toRadians(adjAltDeg)

            val cosAlt = cos(altRad)
            val wx = cosAlt * sin(azRad) // East
            val wy = cosAlt * cos(azRad) // North
            val wz = sin(altRad)         // Up

            // v_s = R_screen^T * v_w
            val xs = mat[0] * wx + mat[3] * wy + mat[6] * wz
            val ys = mat[1] * wx + mat[4] * wy + mat[7] * wz
            val zs = mat[2] * wx + mat[5] * wy + mat[8] * wz
            val forward = -zs

            val sx = if (forward > 0.05) (cx + (xs / forward) * focalPx).toFloat() else Float.NaN
            val sy = if (forward > 0.05) (cy - (ys / forward) * focalPx).toFloat() else Float.NaN
            return Projected(sx, sy, xs, ys, forward)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f

            if (!hasSensorData) {
                labelPaint.textSize = dpF(14f)
                canvas.drawText(
                    AppLang.tr(context, "Inicializando sensores de orientación...", "Initializing orientation sensors..."),
                    cx,
                    cy,
                    labelPaint
                )
                return
            }

            val mat = if (isFrozen) frozenScreenMatrix else activeScreenMatrix
            val focalPx = computeFocalPx(width, height, currentZoomX)

            // 1. Horizonte (0°) y puntos cardinales
            drawHorizonAndCardinals(canvas, mat, focalPx, cx, cy, w, h)

            // 2. Arco del Sol (si activado o en modo calibración solar)
            if (showSunTrack || calibrationMode == CalibrationMode.SUN) {
                drawTrackCurve(canvas, sunTrack, mat, focalPx, cx, cy, w, h, isSun = true)
            }

            // 3. Arco completo de la Luna del día seleccionado
            drawTrackCurve(canvas, moonTrack, mat, focalPx, cx, cy, w, h, isSun = false)

            // 4. Posición actual del Sol y la Luna
            val nowZdt = ZonedDateTime.now(localZone)
            val selZdt = getSelectedZdt()

            // Sol (en tiempo real si estamos calibrando con el Sol, o a la hora seleccionada)
            if (showSunTrack || calibrationMode == CalibrationMode.SUN) {
                val sunZdt = if (calibrationMode == CalibrationMode.SUN) nowZdt else selZdt
                val (sAlt, sAz) = MainActivityHelper.getSunAltAz(sunZdt, lat, lon)
                val sunProj = projectSkyPoint(sAz, sAlt, mat, focalPx, cx, cy)
                drawSunDisk(canvas, sunProj, focalPx, sAlt, sAz, isCalTarget = calibrationMode == CalibrationMode.SUN, w, h)
            }

            // Luna (en tiempo real si estamos calibrando con Luna, o a la fecha/hora elegida)
            val moonZdt = if (calibrationMode == CalibrationMode.MOON) nowZdt else selZdt
            val (mAlt, mAz) = MainActivityHelper.getMoonAltAz(moonZdt, lat, lon)
            val (illum, phaseAngle) = MainActivityHelper.getMoonIlluminationAndPhase(moonZdt)
            val moonProj = projectSkyPoint(mAz, mAlt, mat, focalPx, cx, cy)
            drawMoonDisk(
                canvas,
                moonProj,
                focalPx,
                mAlt,
                mAz,
                illum,
                phaseAngle,
                isCalTarget = calibrationMode == CalibrationMode.MOON,
                w,
                h
            )

            // 5. Marco guía de encuadre (25x / 50x / 75x / 100x / 120x) si el zoom actual es menor
            if (frameGuideZoomX > currentZoomX + 0.5f) {
                val ratio = currentZoomX / frameGuideZoomX
                val boxW = w * ratio
                val boxH = h * ratio
                if (boxW >= dpF(16f) && boxH >= dpF(16f)) {
                    val rect = RectF(cx - boxW / 2f, cy - boxH / 2f, cx + boxW / 2f, cy + boxH / 2f)
                    canvas.drawRect(rect, guideBoxPaint)
                    labelPaint.textSize = dpF(11f)
                    labelPaint.color = Color.parseColor("#5EEAD4")
                    canvas.drawText(
                        "${AppLang.tr(context, "Marco", "Frame")} ${frameGuideZoomX.toInt()}x",
                        cx,
                        rect.top - dpF(6f),
                        labelPaint
                    )
                    labelPaint.color = Color.WHITE
                }
            }

            // 6. Diana / Retícula central
            drawCenterCrosshair(canvas, cx, cy, focalPx)
        }

        private fun drawHorizonAndCardinals(
            canvas: Canvas,
            mat: FloatArray,
            focalPx: Float,
            cx: Float,
            cy: Float,
            w: Float,
            h: Float
        ) {
            val stepDeg = if (currentZoomX >= 25f) 1 else 4
            val path = Path()
            var started = false
            for (az in 0..360 step stepDeg) {
                val p = projectSkyPoint(az.toDouble(), 0.0, mat, focalPx, cx, cy)
                if (p.inFront && p.sx in (-w * 0.5f)..(w * 1.5f) && p.sy in (-h * 0.5f)..(h * 1.5f)) {
                    if (!started) {
                        path.moveTo(p.sx, p.sy)
                        started = true
                    } else {
                        path.lineTo(p.sx, p.sy)
                    }
                } else {
                    started = false
                }
            }
            canvas.drawPath(path, horizonPaint)

            // Etiquetas cardinales en el horizonte
            val cardinals = if (AppLang.isEnglish(context)) {
                arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
            } else {
                arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
            }
            for (i in cardinals.indices) {
                val az = i * 45.0
                val p = projectSkyPoint(az, 0.0, mat, focalPx, cx, cy)
                if (p.inFront && p.sx in dpF(14f)..(w - dpF(14f)) && p.sy in dpF(70f)..(h - dpF(140f))) {
                    canvas.drawText(cardinals[i], p.sx, p.sy - dpF(7f), cardinalPaint)
                }
            }

            // Marcas de elevación cada 5° en el centro aproximado si el zoom es moderado
            val (rawAz, _) = getRawCameraCenterTrueAzAlt(mat)
            val centerAz = ((rawAz + calAzOffsetDeg) % 360.0 + 360.0) % 360.0
            val altTicks = if (currentZoomX >= 25f) intArrayOf(1, 2, 3, 4, 5, 10, 15, 20) else intArrayOf(5, 10, 15, 20, 30, 45, 60)
            for (alt in altTicks) {
                val p = projectSkyPoint(centerAz, alt.toDouble(), mat, focalPx, cx, cy)
                if (p.inFront && p.sy in dpF(90f)..(h - dpF(170f))) {
                    canvas.drawLine(cx - dpF(14f), p.sy, cx + dpF(14f), p.sy, gridLabelPaint)
                    canvas.drawText("+${alt}°", cx + dpF(28f), p.sy + dpF(3.5f), gridLabelPaint)
                }
            }
        }

        private fun drawTrackCurve(
            canvas: Canvas,
            track: List<SkyTrackPoint>,
            mat: FloatArray,
            focalPx: Float,
            cx: Float,
            cy: Float,
            w: Float,
            h: Float,
            isSun: Boolean
        ) {
            if (track.size < 2) return
            val abovePath = Path()
            val belowPath = Path()
            var prevAbove = false
            var prevBelow = false

            for (pt in track) {
                val p = projectSkyPoint(pt.azDeg, pt.altDeg, mat, focalPx, cx, cy)
                val visible = p.inFront && p.sx in (-w * 0.6f)..(w * 1.6f) && p.sy in (-h * 0.6f)..(h * 1.6f)
                if (!visible) {
                    prevAbove = false
                    prevBelow = false
                    continue
                }
                if (pt.altDeg >= 0.0) {
                    if (!prevAbove) abovePath.moveTo(p.sx, p.sy) else abovePath.lineTo(p.sx, p.sy)
                    prevAbove = true
                    prevBelow = false
                } else {
                    if (!isSun) {
                        if (!prevBelow) belowPath.moveTo(p.sx, p.sy) else belowPath.lineTo(p.sx, p.sy)
                        prevBelow = true
                    }
                    prevAbove = false
                }
            }

            if (!isSun) canvas.drawPath(belowPath, moonArcBelowPaint)
            canvas.drawPath(abovePath, if (isSun) sunArcAbovePaint else moonArcAbovePaint)

            // Marcas horarias sobre el arco lunar
            if (!isSun) {
                val hourStep = when {
                    currentZoomX >= 25f -> 15
                    currentZoomX >= 5f -> 30
                    else -> 60
                }
                for (pt in track) {
                    if (pt.minuteOfDay % hourStep != 0 || pt.altDeg < -2.0) continue
                    val p = projectSkyPoint(pt.azDeg, pt.altDeg, mat, focalPx, cx, cy)
                    if (p.inFront && p.sx in dpF(20f)..(w - dpF(20f)) && p.sy in dpF(80f)..(h - dpF(170f))) {
                        dotPaint.color = Color.parseColor("#BFDBFE")
                        canvas.drawCircle(p.sx, p.sy, dpF(2.8f), dotPaint)
                        val hh = pt.minuteOfDay / 60
                        val mm = pt.minuteOfDay % 60
                        val lbl = if (mm == 0) String.format(Locale.US, "%02d:00", hh) else String.format(Locale.US, "%02d:%02d", hh, mm)
                        gridLabelPaint.color = Color.parseColor("#DBEAFE")
                        canvas.drawText(lbl, p.sx, p.sy - dpF(7f), gridLabelPaint)
                    }
                }
                // Marcadores de Salida y Puesta lunar
                if (cachedMoonRiseMin in 0..1439) {
                    val pr = projectSkyPoint(cachedMoonRiseAz, 0.0, mat, focalPx, cx, cy)
                    if (pr.inFront && pr.sx in dpF(24f)..(w - dpF(24f)) && pr.sy in dpF(80f)..(h - dpF(160f))) {
                        dotPaint.color = Color.parseColor("#34D399")
                        canvas.drawCircle(pr.sx, pr.sy, dpF(5f), dotPaint)
                        labelPaint.textSize = dpF(10.5f)
                        labelPaint.color = Color.parseColor("#6EE7B7")
                        canvas.drawText(
                            String.format(Locale.US, "🌙↑ %02d:%02d", cachedMoonRiseMin / 60, cachedMoonRiseMin % 60),
                            pr.sx,
                            pr.sy + dpF(15f),
                            labelPaint
                        )
                    }
                }
                if (cachedMoonSetMin in 0..1439) {
                    val ps = projectSkyPoint(cachedMoonSetAz, 0.0, mat, focalPx, cx, cy)
                    if (ps.inFront && ps.sx in dpF(24f)..(w - dpF(24f)) && ps.sy in dpF(80f)..(h - dpF(160f))) {
                        dotPaint.color = Color.parseColor("#FB7185")
                        canvas.drawCircle(ps.sx, ps.sy, dpF(5f), dotPaint)
                        labelPaint.textSize = dpF(10.5f)
                        labelPaint.color = Color.parseColor("#FDA4AF")
                        canvas.drawText(
                            String.format(Locale.US, "🌙↓ %02d:%02d", cachedMoonSetMin / 60, cachedMoonSetMin % 60),
                            ps.sx,
                            ps.sy + dpF(15f),
                            labelPaint
                        )
                    }
                }
                labelPaint.color = Color.WHITE
            }
        }

        private fun drawSunDisk(
            canvas: Canvas,
            proj: Projected,
            focalPx: Float,
            altDeg: Double,
            azDeg: Double,
            isCalTarget: Boolean,
            w: Float,
            h: Float
        ) {
            val trueR = (tan(Math.toRadians(SUN_ANGULAR_DIAM_DEG / 2.0)) * focalPx).toFloat().coerceAtLeast(dpF(3f))
            val onScreen = proj.inFront && proj.sx in (-trueR)..(w + trueR) && proj.sy in (-trueR)..(h + trueR)

            if (onScreen) {
                // Halo suave
                dotPaint.shader = RadialGradient(
                    proj.sx, proj.sy, max(trueR * 1.8f, dpF(18f)),
                    intArrayOf(Color.parseColor("#88FBBF24"), Color.TRANSPARENT),
                    floatArrayOf(0.4f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(proj.sx, proj.sy, max(trueR * 1.8f, dpF(18f)), dotPaint)
                dotPaint.shader = null

                // Disco solar a escala angular real (translúcido para ver el Sol real detrás al calibrar)
                dotPaint.color = if (isCalTarget) Color.parseColor("#55FDE047") else Color.parseColor("#99FBBF24")
                canvas.drawCircle(proj.sx, proj.sy, trueR, dotPaint)

                ringPaint.color = Color.parseColor("#FDE047")
                ringPaint.strokeWidth = dpF(if (isCalTarget) 2.4f else 1.5f)
                canvas.drawCircle(proj.sx, proj.sy, max(trueR, dpF(11f)), ringPaint)

                labelPaint.textSize = dpF(11f)
                labelPaint.color = Color.parseColor("#FEF08A")
                val lbl = String.format(Locale.US, "☀️ %.0f° · %+.1f°", azDeg, altDeg)
                canvas.drawText(lbl, proj.sx, proj.sy - max(trueR, dpF(12f)) - dpF(6f), labelPaint)
                labelPaint.color = Color.WHITE
            } else if (isCalTarget) {
                drawOffscreenGuide(
                    canvas,
                    proj,
                    w,
                    h,
                    colorHex = "#FBBF24",
                    icon = "☀️",
                    label = AppLang.tr(context, "Sol", "Sun")
                )
            }
        }

        private fun drawMoonDisk(
            canvas: Canvas,
            proj: Projected,
            focalPx: Float,
            altDeg: Double,
            azDeg: Double,
            illumPct: Int,
            phaseAngleDeg: Double,
            isCalTarget: Boolean,
            w: Float,
            h: Float
        ) {
            val trueR = (tan(Math.toRadians(MOON_ANGULAR_DIAM_DEG / 2.0)) * focalPx).toFloat()
            val drawR = trueR.coerceAtLeast(dpF(4f))
            val onScreen = proj.inFront && proj.sx in (-drawR * 1.1f)..(w + drawR * 1.1f) && proj.sy in (-drawR * 1.1f)..(h + drawR * 1.1f)

            if (onScreen) {
                // Resplandor sutil (más transparente a zoom alto para apreciar bien el monumento)
                val haloR = max(drawR * 1.35f, dpF(18f))
                dotPaint.shader = RadialGradient(
                    proj.sx, proj.sy, haloR,
                    intArrayOf(Color.parseColor("#44E2E8F0"), Color.TRANSPARENT),
                    floatArrayOf(0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(proj.sx, proj.sy, haloR, dotPaint)
                dotPaint.shader = null

                // Disco lunar a ESCALA ANGULAR REAL con fase realista
                val alphaMoon = if (currentZoomX >= 25f) 210 else 235
                dotPaint.color = Color.argb((alphaMoon * 0.55f).toInt(), 30, 41, 59)
                canvas.drawCircle(proj.sx, proj.sy, drawR, dotPaint)

                // Parte iluminada según fase
                val litPath = buildLitPhasePath(proj.sx, proj.sy, drawR, illumPct, phaseAngleDeg, lat < 0.0)
                dotPaint.color = Color.argb(alphaMoon, 248, 250, 252)
                canvas.drawPath(litPath, dotPaint)

                // Cráteres sutiles sobre la parte iluminada cuando el disco es grande (zoom >= 10x)
                if (drawR >= dpF(18f)) {
                    canvas.save()
                    canvas.clipPath(litPath)
                    dotPaint.color = Color.argb(42, 100, 116, 139)
                    canvas.drawCircle(proj.sx - drawR * 0.22f, proj.sy - drawR * 0.16f, drawR * 0.22f, dotPaint)
                    canvas.drawCircle(proj.sx + drawR * 0.20f, proj.sy - drawR * 0.22f, drawR * 0.16f, dotPaint)
                    canvas.drawCircle(proj.sx + drawR * 0.08f, proj.sy + drawR * 0.14f, drawR * 0.18f, dotPaint)
                    canvas.drawCircle(proj.sx - drawR * 0.28f, proj.sy + drawR * 0.20f, drawR * 0.13f, dotPaint)
                    canvas.restore()
                }

                // Contorno limpio del disco real
                ringPaint.color = if (isCalTarget) Color.parseColor("#38BDF8") else Color.parseColor("#DDE2E8F0")
                ringPaint.strokeWidth = dpF(if (isCalTarget) 2.2f else 1.2f)
                canvas.drawCircle(proj.sx, proj.sy, drawR, ringPaint)

                // Aro localizador exterior solo cuando el disco real es pequeño (< 16 dp)
                if (drawR < dpF(16f)) {
                    ringPaint.color = Color.parseColor("#8860A5FA")
                    ringPaint.strokeWidth = dpF(1.3f)
                    canvas.drawCircle(proj.sx, proj.sy, dpF(16f), ringPaint)
                }

                // Etiqueta informativa sobre o debajo del disco
                val lblY = (proj.sy - max(drawR, dpF(18f)) - dpF(8f)).coerceAtLeast(dpF(95f))
                labelPaint.textSize = dpF(11.5f)
                labelPaint.color = Color.parseColor("#E0F2FE")
                val hh = selectedMinute / 60
                val mm = selectedMinute % 60
                val timeBit = if (isCalTarget) AppLang.tr(context, "AHORA", "NOW") else String.format(Locale.US, "%02d:%02d", hh, mm)
                canvas.drawText(
                    String.format(Locale.US, "🌙 %s · %d%% · %.0f° · %+.1f°", timeBit, illumPct, azDeg, altDeg),
                    proj.sx.coerceIn(dpF(95f), w - dpF(95f)),
                    lblY,
                    labelPaint
                )
                labelPaint.color = Color.WHITE
            } else if (calibrationMode != CalibrationMode.SUN) {
                drawOffscreenGuide(
                    canvas,
                    proj,
                    w,
                    h,
                    colorHex = "#60A5FA",
                    icon = "🌙",
                    label = AppLang.tr(context, "Luna", "Moon")
                )
            }
        }

        private fun drawOffscreenGuide(
            canvas: Canvas,
            proj: Projected,
            w: Float,
            h: Float,
            colorHex: String,
            icon: String,
            label: String
        ) {
            // Dirección en el plano de pantalla (invierte Y porque pantalla Y baja)
            val vx = proj.xs.toFloat()
            val vy = (-proj.ys).toFloat()
            val norm = max(1e-4f, hypot(vx.toDouble(), vy.toDouble()).toFloat())
            val dx = vx / norm
            val dy = vy / norm

            // Distancia angular real desde el centro de cámara hasta el astro
            val angDeg = Math.toDegrees(acos(proj.forward.coerceIn(-1.0, 1.0))).roundToInt()

            val padX = dpF(56f)
            val padTop = dpF(140f)
            val padBottom = dpF(195f)
            val cx = w / 2f
            val cy = (padTop + (h - padBottom)) / 2f
            val rx = max(dpF(40f), w / 2f - padX)
            val ry = max(dpF(40f), (h - padBottom - padTop) / 2f)

            val scale = min(
                if (abs(dx) > 1e-4f) rx / abs(dx) else Float.MAX_VALUE,
                if (abs(dy) > 1e-4f) ry / abs(dy) else Float.MAX_VALUE
            )
            val gx = (cx + dx * scale).coerceIn(padX, w - padX)
            val gy = (cy + dy * scale).coerceIn(padTop, h - padBottom)

            val txt = "$icon $label · ${angDeg}°"
            labelPaint.textSize = dpF(11.5f)
            val tw = labelPaint.measureText(txt)
            val pillW = tw + dpF(24f)
            val pillH = dpF(28f)
            val rect = RectF(gx - pillW / 2f, gy - pillH / 2f, gx + pillW / 2f, gy + pillH / 2f)
            canvas.drawRoundRect(rect, dpF(14f), dpF(14f), pillBgPaint)
            ringPaint.color = Color.parseColor(colorHex)
            ringPaint.strokeWidth = dpF(1.6f)
            canvas.drawRoundRect(rect, dpF(14f), dpF(14f), ringPaint)

            // Flecha apuntando hacia afuera en dirección al astro
            val arrowAngle = atan2(dy.toDouble(), dx.toDouble())
            val tipX = gx + cos(arrowAngle).toFloat() * (pillW / 2f + dpF(8f))
            val tipY = gy + sin(arrowAngle).toFloat() * (pillH / 2f + dpF(8f))
            dotPaint.color = Color.parseColor(colorHex)
            val arrowPath = Path().apply {
                val len = dpF(9f)
                moveTo(tipX, tipY)
                lineTo(
                    tipX - cos(arrowAngle - 0.55).toFloat() * len,
                    tipY - sin(arrowAngle - 0.55).toFloat() * len
                )
                lineTo(
                    tipX - cos(arrowAngle + 0.55).toFloat() * len,
                    tipY - sin(arrowAngle + 0.55).toFloat() * len
                )
                close()
            }
            canvas.drawPath(arrowPath, dotPaint)

            labelPaint.color = Color.WHITE
            canvas.drawText(txt, gx, gy + dpF(4f), labelPaint)
        }

        private fun drawCenterCrosshair(canvas: Canvas, cx: Float, cy: Float, focalPx: Float) {
            val isCal = calibrationMode != CalibrationMode.NONE
            crosshairPaint.color = when (calibrationMode) {
                CalibrationMode.SUN -> Color.parseColor("#FDE047")
                CalibrationMode.MOON -> Color.parseColor("#38BDF8")
                CalibrationMode.NONE -> Color.parseColor("#AAFFFFFF")
            }
            crosshairPaint.strokeWidth = dpF(if (isCal) 2.2f else 1.2f)

            val r = if (isCal) {
                val bodyDeg = if (calibrationMode == CalibrationMode.SUN) SUN_ANGULAR_DIAM_DEG else MOON_ANGULAR_DIAM_DEG
                max(dpF(18f), (tan(Math.toRadians(bodyDeg / 2.0)) * focalPx).toFloat())
            } else {
                dpF(14f)
            }

            canvas.drawCircle(cx, cy, r, crosshairPaint)
            val arm = dpF(if (isCal) 14f else 8f)
            canvas.drawLine(cx - r - arm, cy, cx - r + dpF(3f), cy, crosshairPaint)
            canvas.drawLine(cx + r - dpF(3f), cy, cx + r + arm, cy, crosshairPaint)
            canvas.drawLine(cx, cy - r - arm, cx, cy - r + dpF(3f), crosshairPaint)
            canvas.drawLine(cx, cy + r - dpF(3f), cx, cy + r + arm, crosshairPaint)
        }

        private fun buildLitPhasePath(
            cx: Float,
            cy: Float,
            r: Float,
            illumPct: Int,
            phaseAngleDeg: Double,
            isSouthernHemisphere: Boolean
        ): Path {
            val path = Path()
            if (illumPct <= 1) return path
            if (illumPct >= 99) {
                path.addCircle(cx, cy, r, Path.Direction.CW)
                return path
            }
            val normPhase = ((phaseAngleDeg % 360.0) + 360.0) % 360.0
            val waxing = normPhase < 180.0
            val litRight = if (isSouthernHemisphere) !waxing else waxing
            val k = (1.0 - 2.0 * (illumPct.coerceIn(0, 100) / 100.0)).coerceIn(-1.0, 1.0)
            val steps = 40
            val sign = if (litRight) 1.0 else -1.0

            for (i in 0..steps) {
                val t = -PI / 2.0 + PI * (i.toDouble() / steps)
                val x = cx + (sign * r * cos(t)).toFloat()
                val y = cy + (r * sin(t)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            for (i in steps downTo 0) {
                val t = -PI / 2.0 + PI * (i.toDouble() / steps)
                val x = cx + (sign * r * k * cos(t)).toFloat()
                val y = cy + (r * sin(t)).toFloat()
                path.lineTo(x, y)
            }
            path.close()
            return path
        }
    }
}
