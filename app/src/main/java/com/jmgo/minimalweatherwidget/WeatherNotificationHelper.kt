package com.jmgo.minimalweatherwidget

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object WeatherNotificationHelper {

    const val EXTRA_SHOW_CURRENT_ALERTS = "extra_show_current_alerts"
    const val PREF_PERSISTENT_CURRENT_ENABLED = "notif_persistent_current_enabled"
    private const val WORK_TAG = "weather_notification_periodic_work"
    private const val LEGACY_PERSISTENT_CHANNEL_ID = "weather_persistent_current_channel"
    private const val PERSISTENT_CHANNEL_ID = "weather_persistent_live_channel_v2"
    private const val PERSISTENT_CHANNEL_NAME = "Tiempo actual (permanente)"
    private const val PERSISTENT_NOTIFICATION_ID = 2002

    private fun drawTextFitted(
        canvas: Canvas,
        text: String,
        topY: Float,
        boxHeight: Float,
        canvasWidth: Float,
        heightFillRatio: Float = 0.90f,
        weight: Int = 900,
        condensed: Boolean = false,
        letterSpacingEm: Float = 0f
    ) {
        val baseFamily = if (condensed) {
            Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        } else {
            Typeface.SANS_SERIF
        }
        val tf = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(baseFamily, weight, false)
        } else {
            Typeface.create(baseFamily, if (weight >= 700) Typeface.BOLD else Typeface.NORMAL)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = tf
            textAlign = Paint.Align.CENTER
            textSize = 100f
            letterSpacing = letterSpacingEm
        }
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        if (bounds.height() <= 0 || bounds.width() <= 0) return

        val targetH = boxHeight * heightFillRatio
        val sizeByH = 100f * (targetH / bounds.height().toFloat())
        paint.textSize = sizeByH
        paint.getTextBounds(text, 0, text.length, bounds)

        val maxW = canvasWidth * 0.98f
        if (bounds.width() > maxW) {
            val minScaleX = if (condensed) 0.72f else 0.85f
            val scaleX = (maxW / bounds.width().toFloat()).coerceAtLeast(minScaleX)
            paint.textScaleX = scaleX
            paint.getTextBounds(text, 0, text.length, bounds)
            if (bounds.width() > maxW) {
                paint.textSize *= (maxW / bounds.width().toFloat())
                paint.getTextBounds(text, 0, text.length, bounds)
            }
        }

        val x = canvasWidth / 2f
        val centerY = topY + boxHeight / 2f
        val baseline = centerY - (bounds.top + bounds.bottom) / 2f
        canvas.drawText(text, x, baseline, paint)
    }

    private fun createStatusTextSmallIcon(
        topText: String,
        topWeight: Int = 900,
        topHeightRatio: Float = 0.84f,
        topCondensed: Boolean = false,
        topLetterSpacing: Float = 0f,
        bottomText: String? = null,
        bottomWeight: Int = 400
    ): IconCompat? {
        if (topText.isBlank()) return null
        return try {
            val size = 96
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            if (!bottomText.isNullOrBlank()) {
                drawTextFitted(canvas, topText, topY = 0f, boxHeight = 54f, canvasWidth = size.toFloat(), heightFillRatio = 0.92f, weight = topWeight, condensed = topCondensed, letterSpacingEm = topLetterSpacing)
                drawTextFitted(canvas, bottomText, topY = 56f, boxHeight = 40f, canvasWidth = size.toFloat(), heightFillRatio = 0.92f, weight = bottomWeight, condensed = false, letterSpacingEm = 0.03f)
            } else {
                drawTextFitted(canvas, topText, topY = 0f, boxHeight = size.toFloat(), canvasWidth = size.toFloat(), heightFillRatio = topHeightRatio, weight = topWeight, condensed = topCondensed, letterSpacingEm = topLetterSpacing)
            }
            IconCompat.createWithBitmap(bitmap)
        } catch (_: Exception) {
            null
        }
    }

    private fun canPostPromoted(notificationManager: NotificationManager): Boolean {
        return if (Build.VERSION.SDK_INT >= 36) {
            try {
                notificationManager.canPostPromotedNotifications()
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }
    }

    /**
     * Muestra, actualiza o cancela la notificación permanente con la temperatura actual
     * y el índice UV actual (solo si UV >= 3), usando los últimos datos cacheados.
     * En Android 16+ usa Live Update Status Chip:
     * - Si UV >= 3: icono izquierdo = "UV3" en peso normal (400), texto derecho del chip = "17°" en negrita del sistema.
     * - Si UV < 3: icono izquierdo = "17°" en negrita extra (900), sin texto adicional.
     */
    @JvmStatic
    fun updatePersistentCurrentNotification(context: Context) {
        try {
            val appContext = context.applicationContext
            val notificationManager =
                appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val prefs = appContext.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(PREF_PERSISTENT_CURRENT_ENABLED, false)

            if (!enabled) {
                notificationManager.cancel(PERSISTENT_NOTIFICATION_ID)
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            try {
                notificationManager.deleteNotificationChannel(LEGACY_PERSISTENT_CHANNEL_ID)
            } catch (_: Exception) {}

            // IMPORTANCE_DEFAULT silencioso (sin sonido ni vibración) para ser elegible como chip en Android 16+
            val channel = NotificationChannel(
                PERSISTENT_CHANNEL_ID,
                PERSISTENT_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notificación permanente silenciosa con la temperatura actual y el UV (si es 3 o superior)"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            notificationManager.createNotificationChannel(channel)

            val city = prefs.getString("main_screen_location", null)?.trim()?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("widget_header_city_v2", null)?.trim()?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("city", "")?.trim().orEmpty()

            val rawTemp = prefs.getString("main_screen_temp", null)?.replace("°", "")?.trim()
                ?.takeIf { it.isNotEmpty() && it != "--" }
                ?: prefs.getString("widget_header_temp_v2", null)?.replace("°", "")?.trim()
                    ?.takeIf { it.isNotEmpty() && it != "--" }
                ?: prefs.getString("cached_temp", null)?.replace("°", "")?.trim()
                    ?.takeIf { it.isNotEmpty() && it != "--" }
                ?: "--"

            val uv = when {
                prefs.contains("main_screen_uv") -> prefs.getInt("main_screen_uv", 0)
                prefs.contains("widget_header_uv_v2") -> prefs.getInt("widget_header_uv_v2", 0)
                else -> prefs.getInt("cached_current_uv", 0)
            }

            val updateTime = prefs.getString("main_screen_update_time", null)
                ?.replace("Act.:", "", ignoreCase = true)
                ?.replace("Act:", "", ignoreCase = true)
                ?.trim()
                .orEmpty()

            val tempDisplay = if (rawTemp == "--") "--" else "$rawTemp°C"
            val title = if (uv >= 3) {
                "$tempDisplay · UV $uv"
            } else {
                tempDisplay
            }
            val contentText = buildString {
                if (city.isNotBlank()) append(city)
                if (updateTime.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(updateTime)
                }
            }

            val openIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                appContext,
                PERSISTENT_NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val promotedAllowed = canPostPromoted(notificationManager)
            val tempShort = if (rawTemp == "--") "--" else "$rawTemp°"

            // Android siempre dibuja shortCriticalText en negrita fuerte del sistema y solo deja controlar
            // el grosor en el icono izquierdo. Si UV >= 3 ponemos "Ux" (2 chars, grande y bien separado
            // en peso normal) en el icono y " 17°" en la negrita nativa del sistema a su derecha.
            val shortChipText = if (promotedAllowed && uv >= 3 && rawTemp != "--") "\u2009$tempShort" else ""

            val builder = NotificationCompat.Builder(appContext, PERSISTENT_CHANNEL_ID)
                .setContentTitle(title)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setAutoCancel(false)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setRequestPromotedOngoing(true)
                .setShortCriticalText(shortChipText)
                .setContentIntent(pendingIntent)

            if (contentText.isNotEmpty()) {
                builder.setContentText(contentText)
            }

            val statusIcon = when {
                rawTemp == "--" -> null
                promotedAllowed && uv >= 3 -> createStatusTextSmallIcon(
                    topText = "U$uv",
                    topWeight = 400,
                    topHeightRatio = 0.88f,
                    topCondensed = false,
                    topLetterSpacing = 0.04f
                )
                !promotedAllowed && uv >= 3 -> createStatusTextSmallIcon(
                    topText = tempShort,
                    topWeight = 900,
                    bottomText = "U$uv",
                    bottomWeight = 400
                )
                else -> createStatusTextSmallIcon(
                    topText = tempShort,
                    topWeight = 900,
                    topHeightRatio = 0.90f
                )
            }

            if (statusIcon != null) {
                builder.setSmallIcon(statusIcon)
            } else {
                builder.setSmallIcon(R.drawable.ic_weather_status_chip)
            }

            notificationManager.notify(PERSISTENT_NOTIFICATION_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    fun scheduleOrCancelWorker(context: Context, forceUpdate: Boolean = false) {
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val notifEnabled = prefs.getBoolean("notif_enabled", false)

        val workManager = try {
            WorkManager.getInstance(context)
        } catch (_: Exception) {
            try {
                WorkManager.initialize(context.applicationContext, androidx.work.Configuration.Builder().build())
                WorkManager.getInstance(context)
            } catch (_: Exception) {
                return
            }
        }

        if (notifEnabled) {
            WeatherNotificationWorker.createNotificationChannel(context)
            val workRequest = PeriodicWorkRequestBuilder<WeatherNotificationWorker>(12, TimeUnit.HOURS)
                .addTag(WORK_TAG)
                .build()

            workManager.enqueueUniquePeriodicWork(
                WORK_TAG,
                if (forceUpdate) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        } else {
            workManager.cancelUniqueWork(WORK_TAG)
        }
    }

    fun triggerImmediateCheck(context: Context) {
        WeatherNotificationWorker.createNotificationChannel(context)
        val workRequest = OneTimeWorkRequestBuilder<WeatherNotificationWorker>()
            .build()
        try {
            WorkManager.getInstance(context).enqueue(workRequest)
        } catch (_: Exception) {
            try {
                WorkManager.initialize(context.applicationContext, androidx.work.Configuration.Builder().build())
                WorkManager.getInstance(context).enqueue(workRequest)
            } catch (_: Exception) {}
        }
    }

    fun showCurrentAlertsDialog(activity: Activity) {
        val prefs = activity.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val notifEnabled = prefs.getBoolean("notif_enabled", false)

        val paddingPx = (16 * activity.resources.displayMetrics.density).toInt()
        val scrollView = ScrollView(activity)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(paddingPx, paddingPx, paddingPx, paddingPx)
        }
        scrollView.addView(container)

        val loadingView = TextView(activity).apply {
            text = "⏳ Consultando avisos para mañana..."
            textSize = 14f
            setTextColor(Color.parseColor("#4A5568"))
            setPadding(0, paddingPx, 0, paddingPx)
        }
        container.addView(loadingView)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("⚠️ Avisos Mañana")
            .setView(scrollView)
            .setPositiveButton("Entendido") { d, _ -> d.dismiss() }
            .setNeutralButton("⚙️ Configuración") { d, _ ->
                d.dismiss()
                showNotificationSettingsDialog(activity)
            }
            .create()

        dialog.show()

        CoroutineScope(Dispatchers.IO).launch {
            val loc = WeatherWidgetProvider.resolveLocationAndMunicipio(activity)
            val alerts = mutableListOf<String>()

            val windEnabled = prefs.getBoolean("notif_wind_enabled", false)
            val windThreshold = prefs.getFloat("notif_wind_threshold", 35.0f)
            val tempMaxEnabled = prefs.getBoolean("notif_temp_max_enabled", false)
            val tempMaxThreshold = prefs.getFloat("notif_temp_max_threshold", 35.0f)
            val tempMinEnabled = prefs.getBoolean("notif_temp_min_enabled", false)
            val tempMinThreshold = prefs.getFloat("notif_temp_min_threshold", 10.0f)
            val rainEnabled = prefs.getBoolean("notif_rain_enabled", false)
            val rainThreshold = prefs.getFloat("notif_rain_threshold", 1.0f)
            val uvEnabled = prefs.getBoolean("notif_uv_enabled", false)
            val uvThreshold = prefs.getFloat("notif_uv_threshold", 3.0f)
            val moonEnabled = prefs.getBoolean("notif_moon_enabled", false)
            val tempChangeEnabled = prefs.getBoolean("notif_temp_change_enabled", false)
            val tempChangeThreshold = prefs.getFloat("notif_temp_change_threshold", 6.0f)
            val stormEnabled = prefs.getBoolean("notif_storm_enabled", false)
            val fogEnabled = prefs.getBoolean("notif_fog_enabled", false)
            val tidesEnabled = prefs.getBoolean("notif_tides_enabled", false)
            val aemetWarningsEnabled = prefs.getBoolean("notif_aemet_warnings_enabled", false)

            val openMeteoData = WeatherWidgetProvider.fetchOpenMeteoFallbackAndCurrent(loc.lat, loc.lon, days = 3)
            val daysList = openMeteoData.second

            val today = daysList.firstOrNull()
            val tomorrow = if (daysList.size > 1) daysList[1] else null

            if (tomorrow != null) {
                if (windEnabled && tomorrow.windSpeedVal >= windThreshold) {
                    alerts.add("🌬️ Viento: ${tomorrow.windSpeedVal} km/h")
                }
                val maxT = tomorrow.maxTemp.toIntOrNull() ?: 0
                if (tempMaxEnabled && maxT >= tempMaxThreshold) {
                    alerts.add("🌡️ Tªmax: $maxT°C")
                }
                val minT = tomorrow.minTemp.toIntOrNull() ?: 0
                if (tempMinEnabled && minT <= tempMinThreshold) {
                    alerts.add("❄️ Tªmin: $minT°C")
                }
                val rainVal = WeatherWidgetProvider.stripRainIcon(tomorrow.rainStr).toDoubleOrNull() ?: 0.0
                if (rainEnabled && rainVal >= rainThreshold) {
                    alerts.add("🌧️ Lluvia: ${WeatherWidgetProvider.stripRainIcon(tomorrow.rainStr)} l")
                }
                if (uvEnabled && tomorrow.uvMax >= uvThreshold) {
                    alerts.add("☀️ UV ${tomorrow.uvMax}")
                }
                if (moonEnabled && tomorrow.hasGoodMoonPhoto) {
                    alerts.add("📷 Foto Luna")
                }
                if (tempChangeEnabled && today != null) {
                    val maxToday = today.maxTemp.toIntOrNull() ?: 0
                    val diff = kotlin.math.abs(maxT - maxToday)
                    if (diff >= tempChangeThreshold) {
                        val isDrop = maxT < maxToday
                        val icon = if (isDrop) "📉" else "📈"
                        val sign = if (isDrop) "-" else "+"
                        alerts.add("$icon Tª $sign$diff°C (máx $maxT°C)")
                    }
                }
                if (stormEnabled && tomorrow.icon == "⛈️") {
                    alerts.add("⚡ Tormenta / Granizo")
                }
                if (fogEnabled && (tomorrow.icon == "🌫️" || tomorrow.icon.contains("fog", ignoreCase = true))) {
                    alerts.add("🌫️ Niebla")
                }
                if (tidesEnabled) {
                    val coast = MainActivityHelper.getNearestCoastPoint(loc.lat, loc.lon)
                    if (coast != null) {
                        alerts.add("🌊 Pleamar (${coast.name})")
                    }
                }
                if (aemetWarningsEnabled) {
                    val exactDetails = fetchAemetExactWarnings(activity, loc.municipioCode)
                    if (exactDetails.isNotEmpty()) {
                        val headerText = "📢 AEMET:\n" + exactDetails.joinToString("\n")
                        alerts.add(headerText)
                    } else {
                        if (tomorrow.windSpeedVal >= 40 || rainVal >= 5.0 || tomorrow.icon == "⛈️") {
                            alerts.add("📢 AEMET: Viento ${tomorrow.windSpeedVal} km/h y lluvia")
                        }
                    }
                }
            }

            withContext(Dispatchers.Main) {
                container.removeAllViews()

                val locHeader = TextView(activity).apply {
                    text = "📍 Ubicación: ${loc.cityName}"
                    textSize = 15f
                    setTextColor(Color.parseColor("#1A202C"))
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, paddingPx / 2)
                }
                container.addView(locHeader)

                if (!notifEnabled) {
                    val disabledText = TextView(activity).apply {
                        text = "⚠️ Las notificaciones están desactivadas.\n\nPuedes activarlas abajo en '⚙️ Configuración'."
                        textSize = 13.5f
                        setTextColor(Color.parseColor("#DD6B20"))
                        setPadding(0, 8, 0, 8)
                    }
                    container.addView(disabledText)
                } else if (alerts.isEmpty()) {
                    val noAlertsText = TextView(activity).apply {
                        text = "✅ No hay avisos meteorológicos previstos para mañana según tus 10 condiciones configuradas."
                        textSize = 14f
                        setTextColor(Color.parseColor("#276749"))
                        setPadding(0, 8, 0, 8)
                    }
                    container.addView(noAlertsText)
                } else {
                    val alertsTitle = TextView(activity).apply {
                        text = "Avisos activos para mañana (${alerts.size}):"
                        textSize = 14f
                        setTextColor(Color.parseColor("#E53E3E"))
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, 4, 0, 8)
                    }
                    container.addView(alertsTitle)

                    for (alert in alerts) {
                        val card = TextView(activity).apply {
                            text = alert
                            textSize = 13.5f
                            setTextColor(Color.parseColor("#2D3748"))
                            setPadding(paddingPx, paddingPx * 3 / 4, paddingPx, paddingPx * 3 / 4)
                            background = GradientDrawable().apply {
                                setColor(Color.parseColor("#FFF5F5"))
                                cornerRadius = (8 * activity.resources.displayMetrics.density)
                                setStroke(2, Color.parseColor("#FEB2B2"))
                            }
                        }
                        val params = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = paddingPx / 2 }
                        container.addView(card, params)
                    }
                }
            }
        }
    }

    fun showNotificationSettingsDialog(activity: Activity, onRequestPermission: (() -> Unit)? = null) {
        val prefs = activity.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)

        val paddingPx = (16 * activity.resources.displayMetrics.density).toInt()
        val smallPaddingPx = (8 * activity.resources.displayMetrics.density).toInt()

        val scrollView = ScrollView(activity)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(paddingPx, paddingPx, paddingPx, paddingPx)
        }
        scrollView.addView(container)

        // Botón superior para ver avisos actuales de mañana
        val btnViewCurrentAlerts = TextView(activity).apply {
            text = "📋 VER AVISOS ACTUALES DE MAÑANA"
            textSize = 13.5f
            setTextColor(Color.parseColor("#FFFFFF"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, paddingPx, 0, paddingPx)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3182CE"))
                cornerRadius = (8 * activity.resources.displayMetrics.density)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showCurrentAlertsDialog(activity)
            }
        }
        val btnViewParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = paddingPx
        }
        container.addView(btnViewCurrentAlerts, btnViewParams)

        // Opción independiente: Notificación permanente con temperatura actual y UV (>= 3)
        val persistentBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(paddingPx * 3 / 4, smallPaddingPx, paddingPx * 3 / 4, smallPaddingPx)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EDF2F7"))
                cornerRadius = (8 * activity.resources.displayMetrics.density)
            }
        }
        val persistentSwitch = Switch(activity).apply {
            text = "📌 Notificación permanente (Tª actual y UV ≥ 3)"
            textSize = 14.5f
            isChecked = prefs.getBoolean(PREF_PERSISTENT_CURRENT_ENABLED, false)
        }
        persistentBox.addView(persistentSwitch)
        val persistentParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = paddingPx
        }
        container.addView(persistentBox, persistentParams)

        // Switch General
        val masterSwitch = Switch(activity).apply {
            text = "Activar avisos para el tiempo de mañana"
            textSize = 16f
            isChecked = prefs.getBoolean("notif_enabled", true)
            setPadding(0, 0, 0, smallPaddingPx)
        }
        container.addView(masterSwitch)

        val allSwitches = mutableListOf<Switch>()
        allSwitches.add(masterSwitch)

        val bulkButtonsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, paddingPx)
        }
        val btnEnableAll = Button(activity).apply {
            text = "✅ Activar todos"
            textSize = 12.5f
            setOnClickListener {
                allSwitches.forEach { it.isChecked = true }
            }
        }
        val btnDisableAll = Button(activity).apply {
            text = "❌ Desactivar todos"
            textSize = 12.5f
            setOnClickListener {
                allSwitches.forEach { it.isChecked = false }
            }
        }
        val bulkParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(4, 0, 4, 0)
        }
        bulkButtonsRow.addView(btnEnableAll, bulkParams)
        bulkButtonsRow.addView(btnDisableAll, bulkParams)
        container.addView(bulkButtonsRow)

        val subtitle = TextView(activity).apply {
            text = "Configura las 11 condiciones independientes. Se notificarán únicamente aquellas que estén activadas y se cumplan para mañana:"
            textSize = 13f
            setTextColor(Color.parseColor("#888888"))
            setPadding(0, 0, 0, paddingPx)
        }
        container.addView(subtitle)

        // Helper para crear fila de condición con valor numérico
        fun createThresholdConditionRow(
            title: String,
            unitLabel: String,
            prefKeyEnabled: String,
            prefKeyThreshold: String,
            defaultEnabled: Boolean = true,
            defaultThreshold: Float,
            isDecimal: Boolean = false
        ): Triple<LinearLayout, Switch, EditText> {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, smallPaddingPx, 0, smallPaddingPx)
            }

            val switchRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val sw = Switch(activity).apply {
                text = title
                textSize = 14f
                isChecked = prefs.getBoolean(prefKeyEnabled, defaultEnabled)
            }
            allSwitches.add(sw)

            switchRow.addView(sw, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(switchRow)

            val inputRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(paddingPx, 4, 0, 0)
                visibility = if (sw.isChecked) View.VISIBLE else View.GONE
            }

            val lblValue = TextView(activity).apply {
                text = "Valor umbral: "
                textSize = 13f
            }
            inputRow.addView(lblValue)

            val etValue = EditText(activity).apply {
                inputType = if (isDecimal) (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                else InputType.TYPE_CLASS_NUMBER
                val savedVal = prefs.getFloat(prefKeyThreshold, defaultThreshold)
                setText(if (isDecimal) savedVal.toString() else savedVal.toInt().toString())
                textSize = 14f
                setSelectAllOnFocus(true)
            }
            val etParams = LinearLayout.LayoutParams(180, LinearLayout.LayoutParams.WRAP_CONTENT)
            inputRow.addView(etValue, etParams)

            val lblUnit = TextView(activity).apply {
                text = " $unitLabel"
                textSize = 13f
            }
            inputRow.addView(lblUnit)

            row.addView(inputRow)

            sw.setOnCheckedChangeListener { _, isChecked ->
                inputRow.visibility = if (isChecked) View.VISIBLE else View.GONE
            }

            return Triple(row, sw, etValue)
        }

        // Helper para crear fila de condición simple On/Off
        fun createSimpleSwitchRow(title: String, prefKeyEnabled: String, defaultEnabled: Boolean = true): Switch {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, smallPaddingPx, 0, smallPaddingPx)
            }
            val sw = Switch(activity).apply {
                text = title
                textSize = 14f
                isChecked = prefs.getBoolean(prefKeyEnabled, defaultEnabled)
            }
            allSwitches.add(sw)
            row.addView(sw, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(row)
            return sw
        }

        // 1. Viento superior a 35 km/h
        val (rowWind, swWind, etWind) = createThresholdConditionRow(
            title = "1. 🌬️ Viento superior a:",
            unitLabel = "km/h",
            prefKeyEnabled = "notif_wind_enabled",
            prefKeyThreshold = "notif_wind_threshold",
            defaultEnabled = true,
            defaultThreshold = 35f,
            isDecimal = false
        )
        container.addView(rowWind)

        // 2. Temp Máxima superior a 35ºC
        val (rowTempMax, swTempMax, etTempMax) = createThresholdConditionRow(
            title = "2. 🌡️ Temp. Máxima superior a:",
            unitLabel = "ºC",
            prefKeyEnabled = "notif_temp_max_enabled",
            prefKeyThreshold = "notif_temp_max_threshold",
            defaultEnabled = true,
            defaultThreshold = 35f,
            isDecimal = false
        )
        container.addView(rowTempMax)

        // 3. Temp Mínima inferior a 10ºC
        val (rowTempMin, swTempMin, etTempMin) = createThresholdConditionRow(
            title = "3. ❄️ Temp. Mínima inferior a:",
            unitLabel = "ºC",
            prefKeyEnabled = "notif_temp_min_enabled",
            prefKeyThreshold = "notif_temp_min_threshold",
            defaultEnabled = true,
            defaultThreshold = 10f,
            isDecimal = false
        )
        container.addView(rowTempMin)

        // 4. Lluvia de 1l o más
        val (rowRain, swRain, etRain) = createThresholdConditionRow(
            title = "4. 🌧️ Previsión de lluvia de:",
            unitLabel = "l (mm) o más",
            prefKeyEnabled = "notif_rain_enabled",
            prefKeyThreshold = "notif_rain_threshold",
            defaultEnabled = true,
            defaultThreshold = 1f,
            isDecimal = true
        )
        container.addView(rowRain)

        // 5. Índice UV de 3 o superior
        val (rowUv, swUv, etUv) = createThresholdConditionRow(
            title = "5. ☀️ Índice UV de:",
            unitLabel = "o superior",
            prefKeyEnabled = "notif_uv_enabled",
            prefKeyThreshold = "notif_uv_threshold",
            defaultEnabled = true,
            defaultThreshold = 3f,
            isDecimal = false
        )
        container.addView(rowUv)

        // 6. Fotografiar la Luna (Ventana óptima)
        val swMoon = createSimpleSwitchRow(
            title = "6. 📷 🌕 Fotografiar la Luna (coincidencia Sol/Luna)",
            prefKeyEnabled = "notif_moon_enabled",
            defaultEnabled = true
        )

        // 7. Cambio brusco de temperatura respecto a hoy (ej. 6ºC)
        val (rowTempChange, swTempChange, etTempChange) = createThresholdConditionRow(
            title = "7. 📉 Cambio brusco temp. respecto a hoy:",
            unitLabel = "ºC de variación",
            prefKeyEnabled = "notif_temp_change_enabled",
            prefKeyThreshold = "notif_temp_change_threshold",
            defaultEnabled = true,
            defaultThreshold = 6f,
            isDecimal = false
        )
        container.addView(rowTempChange)

        // 8. Tormentas o Granizo
        val swStorm = createSimpleSwitchRow(
            title = "8. ⚡ Riesgo de Tormenta o Granizo",
            prefKeyEnabled = "notif_storm_enabled",
            defaultEnabled = true
        )

        // 9. Niebla o visibilidad reducida
        val swFog = createSimpleSwitchRow(
            title = "9. 🌫️ Niebla intensa o visibilidad reducida",
            prefKeyEnabled = "notif_fog_enabled",
            defaultEnabled = true
        )

        // 10. Mareas / Pleamar en costa
        val swTides = createSimpleSwitchRow(
            title = "10. 🌊 Pleamar / Marea alta (en zonas de costa)",
            prefKeyEnabled = "notif_tides_enabled",
            defaultEnabled = true
        )

        // 11. Avisos oficiales AEMET
        val swAemet = createSimpleSwitchRow(
            title = "11. 📢 Avisos oficiales AEMET (Fenómenos adversos)",
            prefKeyEnabled = "notif_aemet_warnings_enabled",
            defaultEnabled = true
        )

        val btnTest = Button(activity).apply {
            text = "🔔 PROBAR AVISOS AHORA"
            textSize = 13f
            setOnClickListener {
                onRequestPermission?.invoke()
                triggerImmediateCheck(activity)
                Toast.makeText(activity, "Comprobando avisos de mañana...", Toast.LENGTH_SHORT).show()
            }
        }
        val btnParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = paddingPx
        }
        container.addView(btnTest, btnParams)

        AlertDialog.Builder(activity)
            .setTitle("⚙️ Ajustes de Avisos para Mañana")
            .setView(scrollView)
            .setPositiveButton("Guardar") { dialog, _ ->
                val editor = prefs.edit()
                val mainEnabled = masterSwitch.isChecked
                val persistentEnabled = persistentSwitch.isChecked
                editor.putBoolean("notif_enabled", mainEnabled)
                editor.putBoolean(PREF_PERSISTENT_CURRENT_ENABLED, persistentEnabled)

                // 1. Viento
                editor.putBoolean("notif_wind_enabled", swWind.isChecked)
                editor.putFloat("notif_wind_threshold", etWind.text.toString().toFloatOrNull() ?: 35f)

                // 2. Temp Max
                editor.putBoolean("notif_temp_max_enabled", swTempMax.isChecked)
                editor.putFloat("notif_temp_max_threshold", etTempMax.text.toString().toFloatOrNull() ?: 35f)

                // 3. Temp Min
                editor.putBoolean("notif_temp_min_enabled", swTempMin.isChecked)
                editor.putFloat("notif_temp_min_threshold", etTempMin.text.toString().toFloatOrNull() ?: 10f)

                // 4. Lluvia
                editor.putBoolean("notif_rain_enabled", swRain.isChecked)
                editor.putFloat("notif_rain_threshold", etRain.text.toString().toFloatOrNull() ?: 1f)

                // 5. UV
                editor.putBoolean("notif_uv_enabled", swUv.isChecked)
                editor.putFloat("notif_uv_threshold", etUv.text.toString().toFloatOrNull() ?: 3f)

                // 6. Luna
                editor.putBoolean("notif_moon_enabled", swMoon.isChecked)

                // 7. Cambio de Temp
                editor.putBoolean("notif_temp_change_enabled", swTempChange.isChecked)
                editor.putFloat("notif_temp_change_threshold", etTempChange.text.toString().toFloatOrNull() ?: 6f)

                // 8. Tormenta
                editor.putBoolean("notif_storm_enabled", swStorm.isChecked)

                // 9. Niebla
                editor.putBoolean("notif_fog_enabled", swFog.isChecked)

                // 10. Mareas
                editor.putBoolean("notif_tides_enabled", swTides.isChecked)

                // 11. AEMET
                editor.putBoolean("notif_aemet_warnings_enabled", swAemet.isChecked)

                editor.apply()

                if (mainEnabled || persistentEnabled) {
                    onRequestPermission?.invoke()
                }

                scheduleOrCancelWorker(activity, forceUpdate = true)
                updatePersistentCurrentNotification(activity)

                // Repintar el widget desde caché para reflejar cambios de umbral (p. ej. viento) al instante
                try {
                    val manager = android.appwidget.AppWidgetManager.getInstance(activity)
                    val ids = manager.getAppWidgetIds(
                        android.content.ComponentName(activity, LightWeatherWidgetProvider::class.java)
                    )
                    if (ids.isNotEmpty()) {
                        val updateIntent = Intent(activity, LightWeatherWidgetProvider::class.java).apply {
                            action = android.appwidget.AppWidgetManager.ACTION_APPWIDGET_UPDATE
                            putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                        }
                        activity.sendBroadcast(updateIntent)
                    }
                } catch (_: Exception) {}

                Toast.makeText(activity, "Ajustes de notificaciones guardados", Toast.LENGTH_SHORT).show()
                dialog.dismiss()

                // En Android 16+, si activó la notificación permanente y no tiene activadas las
                // "Actualizaciones en directo", ofrecer abrir Ajustes en 1 toque para verla grande junto a la hora.
                if (persistentEnabled && Build.VERSION.SDK_INT >= 36) {
                    val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    if (!canPostPromoted(nm)) {
                        AlertDialog.Builder(activity)
                            .setTitle("Mostrar en grande en la barra superior")
                            .setMessage("Para ver la temperatura y el UV en grande junto a la hora en la barra de estado, activa «Actualizaciones en directo» en los ajustes de la app.")
                            .setPositiveButton("Abrir ajustes") { _, _ ->
                                try {
                                    val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                                    }
                                    activity.startActivity(settingsIntent)
                                } catch (_: Exception) {
                                    try {
                                        val fallbackIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                                        }
                                        activity.startActivity(fallbackIntent)
                                    } catch (_: Exception) {}
                                }
                            }
                            .setNegativeButton("Ahora no", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Cancelar") { dialog, _ ->
                dialog.dismiss()
            }
            .show()
    }

    fun fetchAemetExactWarnings(context: Context, municipioCode: String): List<String> {
        val apiKey = WeatherWidgetProvider.getAemetApiKey(context)
        if (municipioCode.isBlank() || apiKey.isBlank()) {
            return emptyList()
        }
        return try {
            val step1Url = "https://opendata.aemet.es/opendata/api/prediccion/especifica/municipio/diaria/$municipioCode/?api_key=${apiKey.trim()}"
            val step1Resp = httpGet(step1Url, java.nio.charset.Charset.forName("UTF-8")) ?: return emptyList()
            val step1Json = org.json.JSONObject(step1Resp)
            if (step1Json.optInt("estado") != 200) return emptyList()

            val datosUrl = step1Json.getString("datos")
            val step2Resp = httpGet(datosUrl, java.nio.charset.Charset.forName("ISO-8859-15")) ?: return emptyList()
            val rootArray = org.json.JSONArray(step2Resp)
            val diasArray = rootArray.getJSONObject(0)
                .getJSONObject("prediccion")
                .getJSONArray("dia")

            val tomorrowStr = java.time.LocalDate.now().plusDays(1).toString()
            var tomorrowObj: org.json.JSONObject? = null

            for (i in 0 until diasArray.length()) {
                val dObj = diasArray.getJSONObject(i)
                val fecha = dObj.optString("fecha", "").take(10)
                if (fecha == tomorrowStr) {
                    tomorrowObj = dObj
                    break
                }
            }

            if (tomorrowObj == null && diasArray.length() > 1) {
                tomorrowObj = diasArray.getJSONObject(1)
            }

            if (tomorrowObj == null) return emptyList()

            val details = mutableListOf<String>()

            // 1. Estado del cielo (descripción)
            val cieloArray = tomorrowObj.optJSONArray("estadoCielo")
            var skyDesc = ""
            if (cieloArray != null) {
                for (k in 0 until cieloArray.length()) {
                    val desc = cieloArray.optJSONObject(k)?.optString("descripcion", "")?.trim() ?: ""
                    if (desc.isNotBlank()) {
                        skyDesc = desc
                        break
                    }
                }
            }

            // 2. Probabilidad de precipitación máxima
            val probArray = tomorrowObj.optJSONArray("probPrecipitacion")
            var maxProb = 0
            if (probArray != null) {
                for (k in 0 until probArray.length()) {
                    val pVal = probArray.optJSONObject(k)?.optInt("value", 0) ?: 0
                    if (pVal > maxProb) maxProb = pVal
                }
            }

            // 3. Rachas máximas de viento
            val rachaArray = tomorrowObj.optJSONArray("rachaMax")
            var maxRacha = 0
            if (rachaArray != null) {
                for (k in 0 until rachaArray.length()) {
                    val rVal = rachaArray.optJSONObject(k)?.optInt("value", 0) ?: 0
                    if (rVal > maxRacha) maxRacha = rVal
                }
            }

            // 4. Cota de nieve
            val nieveArray = tomorrowObj.optJSONArray("cotaNieveProv")
            var nieveStr = ""
            if (nieveArray != null) {
                for (k in 0 until nieveArray.length()) {
                    val nVal = nieveArray.optJSONObject(k)?.optString("value", "") ?: ""
                    if (nVal.isNotBlank()) {
                        nieveStr = "$nVal m"
                        break
                    }
                }
            }

            if (skyDesc.isNotBlank()) {
                details.add("• Cielo: $skyDesc")
            }
            if (maxProb > 0) {
                details.add("• Lluvia: $maxProb%")
            }
            if (maxRacha > 0) {
                details.add("• Rachas: $maxRacha km/h")
            }
            if (nieveStr.isNotBlank()) {
                details.add("• Nieve: $nieveStr")
            }

            details
        } catch (e: Exception) {
            emptyList()
        }
    }

    data class AemetDayWarning(
        val dayLabel: String,
        val levelColor: String,
        val levelEmoji: String,
        val description: String,
        val date: java.time.LocalDate? = null
    )

    private const val AEMET_WARNINGS_CACHE_MILLIS = 59 * 60 * 1000L

    fun fetchAemetMultiDayWarnings(
        context: Context,
        municipioCode: String,
        lat: Double,
        lon: Double,
        dailySummaries: List<MainActivity.DailySummary> = emptyList(),
        forceRefresh: Boolean = false
    ): List<AemetDayWarning> {
        val warningsMap = mutableMapOf<java.time.LocalDate, AemetDayWarning>()
        val apiKey = WeatherWidgetProvider.getAemetApiKey(context)
        val provCode = if (municipioCode.length >= 2) municipioCode.substring(0, 2) else "11"

        // 1. Evaluamos directamente los 7 días procesados que se muestran en pantalla (dailySummaries)
        if (dailySummaries.isNotEmpty()) {
            for (d in dailySummaries) {
                val rainVal = WeatherWidgetProvider.stripRainIcon(d.rainStr).toDoubleOrNull() ?: 0.0
                val windVal = d.windSpeedVal

                var level = "VERDE"
                var emoji = "🟢"
                val descs = mutableListOf<String>()

                if (rainVal >= 40.0 || windVal >= 90) {
                    level = "ROJO"
                    emoji = "🔴"
                } else if (rainVal >= 25.0 || windVal >= 70) {
                    level = "NARANJA"
                    emoji = "🟠"
                } else if (rainVal >= 15.0 || windVal >= 50 || d.icon == "⛈️") {
                    level = "AMARILLO"
                    emoji = "🟡"
                }

                if (level != "VERDE") {
                    if (rainVal >= 25.0) {
                        descs.add("Lluvia muy intensa de ${rainVal.toInt()} mm (acumulaciones significativas)")
                    } else if (rainVal >= 15.0) {
                        descs.add("Lluvia de ${rainVal.toInt()} mm")
                    }

                    if (windVal >= 70) {
                        descs.add("Rachas de viento muy fuertes de $windVal km/h")
                    } else if (windVal >= 50) {
                        descs.add("Viento fuerte de $windVal km/h")
                    }

                    if (d.icon == "⛈️") {
                        descs.add("Riesgo de tormenta")
                    }

                    val dayDisplayLabel = when {
                        d.fullDayLabel.startsWith("Hoy", ignoreCase = true) -> "Hoy (${d.dayName})"
                        d.fullDayLabel.startsWith("Mañana", ignoreCase = true) -> "Mañana (${d.dayName})"
                        else -> "${d.dayName} (${d.date.dayOfMonth}/${d.date.monthValue})"
                    }

                    val finalDesc = if (descs.isNotEmpty()) descs.joinToString(", ") else "Previsión de fenómenos adversos"
                    warningsMap[d.date] = AemetDayWarning(dayDisplayLabel, level, emoji, finalDesc, date = d.date)
                }
            }
        }

        // 2. Avisos oficiales CAP y predicción municipal de AEMET con caché de 1 hora
        if (apiKey.isNotBlank() && (provCode.isNotBlank() || municipioCode.isNotBlank())) {
            val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val cacheKey = "${provCode}_${municipioCode}_${java.time.LocalDate.now()}"
            val savedKey = prefs.getString("aemet_remote_warnings_key", "") ?: ""
            val savedTime = prefs.getLong("aemet_remote_warnings_time", 0L)
            val savedJson = prefs.getString("aemet_remote_warnings_json", null)
            val isAemetCacheValid = !forceRefresh &&
                savedKey == cacheKey &&
                savedJson != null &&
                (now - savedTime) in 0L until AEMET_WARNINGS_CACHE_MILLIS

            if (isAemetCacheValid) {
                try {
                    val arr = org.json.JSONArray(savedJson)
                    for (idx in 0 until arr.length()) {
                        val obj = arr.getJSONObject(idx)
                        val dateStr = obj.optString("date", "")
                        val wDate = try {
                            if (dateStr.isNotBlank()) java.time.LocalDate.parse(dateStr) else null
                        } catch (_: Exception) { null } ?: continue
                        val cachedW = AemetDayWarning(
                            dayLabel = obj.optString("dayLabel", ""),
                            levelColor = obj.optString("levelColor", "AMARILLO"),
                            levelEmoji = obj.optString("levelEmoji", "🟡"),
                            description = obj.optString("description", ""),
                            date = wDate
                        )
                        val existing = warningsMap[wDate]
                        if (existing == null || isHigherLevel(cachedW.levelColor, existing.levelColor)) {
                            warningsMap[wDate] = cachedW
                        }
                    }
                } catch (_: Exception) {}
            } else {
                val remoteWarningsMap = mutableMapOf<java.time.LocalDate, AemetDayWarning>()
                var anyRemoteSuccess = false

                // 2a. Consultar Avisos Oficiales CAP de AEMET por provincia/zona
                if (provCode.isNotBlank()) {
                    try {
                        val capStep1Url = "https://opendata.aemet.es/opendata/api/avisos_cap/ultimoest/area/$provCode/?api_key=${apiKey.trim()}"
                        val capStep1Resp = httpGet(capStep1Url, java.nio.charset.Charset.forName("UTF-8"))
                        if (capStep1Resp != null) {
                            anyRemoteSuccess = true
                            val capStep1Json = org.json.JSONObject(capStep1Resp)
                            if (capStep1Json.optInt("estado") == 200) {
                                val datosUrl = capStep1Json.getString("datos")
                                val capXmlResp = httpGet(datosUrl, java.nio.charset.Charset.forName("UTF-8"))
                                    ?: httpGet(datosUrl, java.nio.charset.Charset.forName("ISO-8859-15"))
                                if (capXmlResp != null && capXmlResp.contains("<info>")) {
                                    val capParsed = parseAemetCapXml(capXmlResp)
                                    for (capW in capParsed) {
                                        val wDate = capW.date ?: continue
                                        val existingRemote = remoteWarningsMap[wDate]
                                        if (existingRemote == null || isHigherLevel(capW.levelColor, existingRemote.levelColor)) {
                                            remoteWarningsMap[wDate] = capW
                                        }
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                // 2b. Complementar con predicción municipal diaria de AEMET
                if (municipioCode.isNotBlank()) {
                    try {
                        val step1Url = "https://opendata.aemet.es/opendata/api/prediccion/especifica/municipio/diaria/$municipioCode/?api_key=${apiKey.trim()}"
                        val step1Resp = httpGet(step1Url, java.nio.charset.Charset.forName("UTF-8"))
                        if (step1Resp != null) {
                            anyRemoteSuccess = true
                            val step1Json = org.json.JSONObject(step1Resp)
                            if (step1Json.optInt("estado") == 200) {
                                val datosUrl = step1Json.getString("datos")
                                val step2Resp = httpGet(datosUrl, java.nio.charset.Charset.forName("ISO-8859-15"))
                                if (step2Resp != null) {
                                    val rootArray = org.json.JSONArray(step2Resp)
                                    val diasArray = rootArray.getJSONObject(0)
                                        .getJSONObject("prediccion")
                                        .getJSONArray("dia")

                                    val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")
                                    val nowDate = java.time.LocalDate.now()

                                    for (i in 0 until minOf(7, diasArray.length())) {
                                        val dObj = diasArray.getJSONObject(i)
                                        val fechaStr = dObj.optString("fecha", "").take(10)
                                        val date = try { java.time.LocalDate.parse(fechaStr) } catch (_: Exception) { nowDate.plusDays(i.toLong()) }

                                        val dayLabel = when (date) {
                                            nowDate -> "Hoy (${diasSemana[date.dayOfWeek.value % 7]})"
                                            nowDate.plusDays(1) -> "Mañana (${diasSemana[date.dayOfWeek.value % 7]})"
                                            else -> "${diasSemana[date.dayOfWeek.value % 7]} (${date.dayOfMonth}/${date.monthValue})"
                                        }

                                        val rachaArray = dObj.optJSONArray("rachaMax")
                                        var maxRacha = 0
                                        if (rachaArray != null) {
                                            for (k in 0 until rachaArray.length()) {
                                                val rVal = rachaArray.optJSONObject(k)?.optInt("value", 0) ?: 0
                                                if (rVal > maxRacha) maxRacha = rVal
                                            }
                                        }

                                        val rainMm = WeatherWidgetProvider.extractMaxDoubleFromPeriodArray(dObj.optJSONArray("precipitacion"))
                                        val cieloArray = dObj.optJSONArray("estadoCielo")
                                        val skyCode = WeatherWidgetProvider.extractFirstNonEmptyString(cieloArray, "value")
                                        var skyDesc = ""
                                        if (cieloArray != null) {
                                            for (k in 0 until cieloArray.length()) {
                                                val desc = cieloArray.optJSONObject(k)?.optString("descripcion", "")?.trim() ?: ""
                                                if (desc.isNotBlank()) {
                                                    skyDesc = desc
                                                    break
                                                }
                                            }
                                        }

                                        var level = "VERDE"
                                        var emoji = "🟢"
                                        val descs = mutableListOf<String>()

                                        if (maxRacha >= 120 || rainMm >= 60.0) {
                                            level = "ROJO"
                                            emoji = "🔴"
                                        } else if (maxRacha >= 90 || rainMm >= 25.0) {
                                            level = "NARANJA"
                                            emoji = "🟠"
                                        } else if (maxRacha >= 70 || rainMm >= 15.0 || skyCode.contains("87") || skyCode.contains("88") || skyCode.startsWith("3") || skyDesc.contains("tormenta", ignoreCase = true)) {
                                            level = "AMARILLO"
                                            emoji = "🟡"
                                        }

                                        if (level != "VERDE") {
                                            if (maxRacha >= 70) descs.add("Rachas de viento de $maxRacha km/h")
                                            if (rainMm >= 15.0) descs.add("Lluvia de ${rainMm.toInt()} mm")
                                            if (skyDesc.contains("tormenta", ignoreCase = true) || skyCode.startsWith("3")) descs.add(skyDesc)

                                            val finalDesc = if (descs.isNotEmpty()) descs.joinToString(", ") else skyDesc.ifBlank { "Fenómeno adverso AEMET" }
                                            val newW = AemetDayWarning(dayLabel, level, emoji, finalDesc, date = date)
                                            val existingRemote = remoteWarningsMap[date]
                                            if (existingRemote == null || isHigherLevel(level, existingRemote.levelColor)) {
                                                remoteWarningsMap[date] = newW
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                for ((wDate, remoteW) in remoteWarningsMap) {
                    val existing = warningsMap[wDate]
                    if (existing == null || isHigherLevel(remoteW.levelColor, existing.levelColor)) {
                        warningsMap[wDate] = remoteW
                    }
                }

                if (anyRemoteSuccess) {
                    try {
                        val arr = org.json.JSONArray()
                        for (w in remoteWarningsMap.values) {
                            val wDate = w.date ?: continue
                            arr.put(org.json.JSONObject().apply {
                                put("dayLabel", w.dayLabel)
                                put("levelColor", w.levelColor)
                                put("levelEmoji", w.levelEmoji)
                                put("description", w.description)
                                put("date", wDate.toString())
                            })
                        }
                        prefs.edit()
                            .putString("aemet_remote_warnings_key", cacheKey)
                            .putLong("aemet_remote_warnings_time", now)
                            .putString("aemet_remote_warnings_json", arr.toString())
                            .apply()
                    } catch (_: Exception) {}
                }
            }
        }

        // 3. Respaldar con Open-Meteo únicamente si no se proporcionaron dailySummaries ya descargados
        if (dailySummaries.isEmpty()) {
            try {
                val openMeteoData = WeatherWidgetProvider.fetchOpenMeteoFallbackAndCurrent(lat, lon, days = 7)
                val daysList = openMeteoData.second
                val nowDate = java.time.LocalDate.now()
                val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")

                for (i in 0 until daysList.size) {
                    val d = daysList[i]
                    val date = nowDate.plusDays(i.toLong())
                    val dayLabel = when (i) {
                        0 -> "Hoy (${diasSemana[date.dayOfWeek.value % 7]})"
                        1 -> "Mañana (${diasSemana[date.dayOfWeek.value % 7]})"
                        else -> "${diasSemana[date.dayOfWeek.value % 7]} (${date.dayOfMonth}/${date.monthValue})"
                    }

                    val rainVal = WeatherWidgetProvider.stripRainIcon(d.rainStr).toDoubleOrNull() ?: 0.0
                    var level = "VERDE"
                    var emoji = "🟢"
                    val descs = mutableListOf<String>()

                    if (d.windSpeedVal >= 90 || rainVal >= 60.0) {
                        level = "ROJO"
                        emoji = "🔴"
                    } else if (d.windSpeedVal >= 70 || rainVal >= 25.0) {
                        level = "NARANJA"
                        emoji = "🟠"
                    } else if (d.windSpeedVal >= 50 || rainVal >= 15.0 || d.icon == "⛈️") {
                        level = "AMARILLO"
                        emoji = "🟡"
                    }

                    if (level != "VERDE") {
                        if (d.windSpeedVal >= 50) descs.add("Viento de ${d.windSpeedVal} km/h")
                        if (rainVal >= 15.0) descs.add("Lluvia de $rainVal mm")
                        if (d.icon == "⛈️") descs.add("Riesgo de Tormenta")

                        val finalDesc = if (descs.isNotEmpty()) descs.joinToString(", ") else "Previsión de tiempo adverso"
                        val newW = AemetDayWarning(dayLabel, level, emoji, finalDesc, date = date)
                        val existing = warningsMap[date]
                        if (existing == null || isHigherLevel(level, existing.levelColor)) {
                            warningsMap[date] = newW
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        return warningsMap.values.sortedBy { it.date ?: java.time.LocalDate.now() }
    }

    private fun isHigherLevel(newLevel: String, oldLevel: String): Boolean {
        fun levelVal(l: String) = when (l.uppercase()) {
            "ROJO" -> 3
            "NARANJA" -> 2
            "AMARILLO" -> 1
            else -> 0
        }
        return levelVal(newLevel) > levelVal(oldLevel)
    }

    private fun parseAemetCapXml(xml: String): List<AemetDayWarning> {
        val warnings = mutableListOf<AemetDayWarning>()
        val blocks = xml.split("<info>")
        val nowDate = java.time.LocalDate.now()
        val diasSemana = listOf("D", "L", "M", "X", "J", "V", "S")

        for (block in blocks.drop(1)) {
            val severity = block.substringAfter("<severity>", "").substringBefore("</severity>").trim()
            val event = block.substringAfter("<event>", "").substringBefore("</event>").trim()
            val headline = block.substringAfter("<headline>", "").substringBefore("</headline>").trim()
            val description = block.substringAfter("<description>", "").substringBefore("</description>").trim()
            val onsetStr = block.substringAfter("<onset>", "").substringBefore("</onset>").trim()
            val areaDesc = block.substringAfter("<areaDesc>", "").substringBefore("</areaDesc>").trim()

            if (severity.isBlank() && event.isBlank() && headline.isBlank()) continue

            val date = try {
                if (onsetStr.length >= 10) java.time.LocalDate.parse(onsetStr.substring(0, 10)) else nowDate
            } catch (e: Exception) {
                nowDate
            }

            val dayLabel = when (date) {
                nowDate -> "Hoy (${diasSemana[date.dayOfWeek.value % 7]})"
                nowDate.plusDays(1) -> "Mañana (${diasSemana[date.dayOfWeek.value % 7]})"
                else -> "${diasSemana[date.dayOfWeek.value % 7]} (${date.dayOfMonth}/${date.monthValue})"
            }

            val (levelColor, levelEmoji) = when {
                severity.equals("Extreme", ignoreCase = true) || severity.contains("Rojo", ignoreCase = true) -> Pair("ROJO", "🔴")
                severity.equals("Severe", ignoreCase = true) || severity.contains("Naranja", ignoreCase = true) -> Pair("NARANJA", "🟠")
                else -> Pair("AMARILLO", "🟡")
            }

            val textSummary = when {
                headline.isNotBlank() -> headline
                event.isNotBlank() && description.isNotBlank() -> "$event: $description"
                description.isNotBlank() -> description
                else -> event
            }

            val zoneText = if (areaDesc.isNotBlank()) " [$areaDesc]" else ""
            warnings.add(AemetDayWarning(dayLabel, levelColor, levelEmoji, "$textSummary$zoneText"))
        }

        return warnings
    }

    private fun httpGet(urlStr: String, charset: java.nio.charset.Charset): String? {
        return try {
            val conn = (java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader(charset).use { it.readText() }
        } catch (e: Exception) {
            null
        }
    }
}
