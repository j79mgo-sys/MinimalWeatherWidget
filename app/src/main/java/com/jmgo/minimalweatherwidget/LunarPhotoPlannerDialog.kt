package com.jmgo.minimalweatherwidget

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.view.Gravity
import android.view.Window
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Planificador interactivo de alineación lunar en mapa (Leaflet Satélite/OSM, sin Google Cloud).
 * Modo automático guiado por fecha y barra horaria: sitúa el objetivo en el mapa, ajusta
 * fecha/hora, zoom (hasta 120x) y altura del sujeto para obtener la línea de disparo cada 250 m
 * hasta 2 km con relieve real (Open-Meteo Elevation API), abrir puntos en Google Maps y
 * exportar el mapa con toda la información a PDF.
 */
object LunarPhotoPlannerDialog {

    private const val PREF_PLANNER_ZOOM = "lunar_planner_zoom_x"
    private const val PREF_PLANNER_HEIGHT = "lunar_planner_subject_h_m"
    private const val PREF_SAVED_PLANS = "lunar_planner_saved_plans_json"

    @SuppressLint("SetJavaScriptEnabled")
    fun show(
        context: Context,
        lat: Double,
        lon: Double,
        initialDate: LocalDate,
        initialAzDeg: Double,
        initialAltDeg: Double
    ) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        val palette = AppThemeHelper.getPalette(context)
        val isEn = AppLang.isEnglish(context)
        val prefs = context.getSharedPreferences("minimal_widget_prefs", Context.MODE_PRIVATE)
        val savedZoom = prefs.getFloat(PREF_PLANNER_ZOOM, 5f).toDouble().coerceIn(1.0, 120.0)
        val savedHeight = prefs.getFloat(PREF_PLANNER_HEIGHT, 15f).toDouble().coerceIn(0.0, 500.0)

        try {
            val dialog = Dialog(
                context,
                if (palette.isDark) android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen
                else android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen
            )
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

            val rootLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(palette.screenBg)
            }

            val headerBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setBackgroundColor(if (palette.isDark) Color.parseColor("#1E3A8A") else Color.parseColor("#2B6CB0"))
            }

            ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { v, insets ->
                val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                headerBar.setPadding(
                    dp(12) + sys.left,
                    dp(10) + sys.top,
                    dp(12) + sys.right,
                    dp(10)
                )
                v.setPadding(0, 0, 0, sys.bottom)
                insets
            }

            val tvTitle = TextView(context).apply {
                text = AppLang.tr(
                    context,
                    "🗺️ Planificador",
                    "🗺️ Planner"
                )
                textSize = 14f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
            }

            lateinit var webView: WebView

            val btnPlansHeader = TextView(context).apply {
                text = AppLang.tr(context, "💾", "💾")
                textSize = 13f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#4338CA"))
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    try {
                        webView.evaluateJavascript("openSavedPlansModal()", null)
                    } catch (_: Exception) {
                    }
                }
            }

            val btnExportHeader = TextView(context).apply {
                text = AppLang.tr(context, "📄 PDF", "📄 PDF")
                textSize = 12.5f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0F766E"))
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    try {
                        webView.evaluateJavascript("triggerPdfExport()", null)
                    } catch (_: Exception) {
                    }
                }
            }

            val btnArHeader = TextView(context).apply {
                text = AppLang.tr(context, "📷 RA", "📷 AR")
                textSize = 12.5f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#7C3AED"))
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(4) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    try {
                        webView.evaluateJavascript("triggerArCamera()", null)
                    } catch (_: Exception) {
                    }
                }
            }

            val btnClose = TextView(context).apply {
                text = "✕"
                textSize = 13.5f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(9), dp(6), dp(9), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E40AF"))
                    cornerRadius = dp(8).toFloat()
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    try { webView.destroy() } catch (_: Exception) {}
                    try { dialog.dismiss() } catch (_: Exception) {}
                }
            }

            headerBar.addView(tvTitle)
            headerBar.addView(btnArHeader)
            headerBar.addView(btnPlansHeader)
            headerBar.addView(btnExportHeader)
            headerBar.addView(btnClose)
            rootLayout.addView(headerBar)

            webView = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                settings.setGeolocationEnabled(true)
                webChromeClient = object : WebChromeClient() {
                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String,
                        callback: GeolocationPermissions.Callback
                    ) {
                        callback.invoke(origin, true, false)
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val url = request?.url?.toString() ?: return false
                        if (url.startsWith("geo:") ||
                            url.contains("google.com/maps") ||
                            url.contains("maps.google.com")
                        ) {
                            openExternalUrl(context, url)
                            return true
                        }
                        return false
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            webView.addJavascriptInterface(
                PlannerJsBridge(context, prefs, webView, isEn),
                "AndroidPlanner"
            )

            rootLayout.addView(webView)
            dialog.setContentView(rootLayout)
            dialog.setOnDismissListener {
                try { webView.destroy() } catch (_: Exception) {}
            }
            dialog.show()

            val html = buildPlannerHtml(
                lat = lat,
                lon = lon,
                initialDateIso = initialDate.toString(),
                initialAzDeg = initialAzDeg,
                initialAltDeg = initialAltDeg,
                initialZoomX = savedZoom,
                initialSubjectHeightM = savedHeight,
                isDark = palette.isDark,
                isEn = isEn
            )

            webView.loadDataWithBaseURL(
                "https://api.open-meteo.com/",
                html,
                "text/html",
                "UTF-8",
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun openExternalUrl(context: Context, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private class PlannerJsBridge(
        private val context: Context,
        private val prefs: android.content.SharedPreferences,
        private val webView: WebView,
        private val isEn: Boolean
    ) {
        @JavascriptInterface
        fun openGoogleMaps(lat: Double, lon: Double, label: String) {
            val latStr = String.format(Locale.US, "%.6f", lat)
            val lonStr = String.format(Locale.US, "%.6f", lon)
            val encodedLabel = try {
                URLEncoder.encode(label, "UTF-8")
            } catch (_: Exception) {
                "Moon+Spot"
            }
            val geoUri = Uri.parse("geo:$latStr,$lonStr?q=$latStr,$lonStr($encodedLabel)")
            try {
                val mapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
                    setPackage("com.google.android.apps.maps")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(mapsIntent)
                return
            } catch (_: Exception) {
            }
            try {
                val genericIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(genericIntent)
                return
            } catch (_: Exception) {
            }
            val webUrl = "https://www.google.com/maps/search/?api=1&query=$latStr,$lonStr"
            openExternalUrl(context, webUrl)
        }

        @JavascriptInterface
        fun savePrefs(zoomX: Double, subjectHeightM: Double) {
            prefs.edit()
                .putFloat(PREF_PLANNER_ZOOM, zoomX.toFloat().coerceIn(1f, 120f))
                .putFloat(PREF_PLANNER_HEIGHT, subjectHeightM.toFloat().coerceIn(0f, 500f))
                .apply()
        }

        @JavascriptInterface
        fun getSavedPlans(): String {
            return prefs.getString(PREF_SAVED_PLANS, "[]") ?: "[]"
        }

        @JavascriptInterface
        fun setSavedPlans(plansJson: String) {
            prefs.edit()
                .putString(PREF_SAVED_PLANS, plansJson)
                .apply()
        }

        @JavascriptInterface
        fun openArCamera(lat: Double, lon: Double, dateStr: String, minuteOfDay: Int, zoomX: Double) {
            webView.post {
                val parsedDate = try {
                    LocalDate.parse(dateStr)
                } catch (_: Exception) {
                    LocalDate.now()
                }
                LunarArActivity.launch(
                    context = context,
                    lat = lat,
                    lon = lon,
                    date = parsedDate,
                    minuteOfDay = minuteOfDay.coerceIn(0, 1439),
                    zoomX = zoomX.toFloat().coerceIn(1f, 120f)
                )
            }
        }

        @JavascriptInterface
        fun exportPdf(payloadJson: String) {
            webView.post {
                var mapBitmap: Bitmap? = null
                try {
                    val data = JSONObject(payloadJson)
                    val mapRatio = data.optDouble("mapHeightRatio", 0.48).coerceIn(0.25, 0.85)
                    val w = webView.width
                    val h = (webView.height * mapRatio).roundToInt().coerceIn(120, webView.height.coerceAtLeast(120))
                    if (w > 0 && h > 0) {
                        mapBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        val c = Canvas(mapBitmap)
                        c.drawColor(Color.WHITE)
                        webView.draw(c)
                    }
                    try {
                        webView.evaluateJavascript("restoreAfterPdf()", null)
                    } catch (_: Exception) {
                    }

                    val pdfFile = generatePlannerPdfFile(context, data, mapBitmap, isEn)
                    showPdfExportedDialog(context, pdfFile, isEn)
                } catch (_: Exception) {
                    try {
                        webView.evaluateJavascript("restoreAfterPdf()", null)
                    } catch (_: Exception) {
                    }
                    Toast.makeText(
                        context,
                        if (isEn) "Error exporting PDF" else "Error al exportar el PDF",
                        Toast.LENGTH_SHORT
                    ).show()
                } finally {
                    try {
                        mapBitmap?.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun generatePlannerPdfFile(
        context: Context,
        data: JSONObject,
        mapBitmap: Bitmap?,
        isEn: Boolean
    ): File {
        val pageW = 595
        val pageH = 842
        val margin = 28f
        val contentW = pageW - margin * 2f

        val pdf = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
        val page = pdf.startPage(pageInfo)
        val canvas = page.canvas

        val bgPaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
        canvas.drawRect(0f, 0f, pageW.toFloat(), pageH.toFloat(), bgPaint)

        val dateStr = data.optString("dateStr", "")
        val timeStr = data.optString("timeStr", "")
        val moonAz = data.optDouble("moonAz", 0.0)
        val moonCard = data.optString("moonAzCardinal", "")
        val moonAlt = data.optDouble("moonAlt", 0.0)
        val backAz = data.optDouble("backAz", 180.0)
        val illumPct = data.optInt("moonIllumPct", 0)
        val phaseName = data.optString("moonPhaseName", "")
        val subjLat = data.optDouble("subjectLat", 0.0)
        val subjLon = data.optDouble("subjectLon", 0.0)
        val subjElevM = data.optDouble("subjectElevM", 0.0)
        val hasRealElev = data.optBoolean("hasRealElev", false)
        val zoomX = data.optDouble("zoomX", 5.0)
        val eqFocalMm = data.optInt("eqFocalMm", 120)
        val selectedIdx = data.optInt("selectedIdx", 0)
        val pointsArr = data.optJSONArray("points") ?: JSONArray()

        // 1. Cabecera superior
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1E3A8A") }
        val headerRect = RectF(margin, margin, pageW - margin, margin + 62f)
        canvas.drawRoundRect(headerRect, 8f, 8f, headerPaint)

        val pTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val pSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DBEAFE")
            textSize = 9.5f
        }
        val pHeaderRight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FEF08A")
            textSize = 10.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }

        val titleText = if (isEn) {
            "Minimal Weather Widget — Moon Photo Plan"
        } else {
            "Minimal Weather Widget — Plan Foto Luna"
        }
        canvas.drawText(titleText, margin + 12f, margin + 23f, pTitle)
        canvas.drawText(
            if (isEn) "$dateStr · $timeStr · $phaseName ($illumPct%)"
            else "$dateStr · $timeStr · $phaseName ($illumPct%)",
            margin + 12f,
            margin + 39f,
            pSub
        )
        val targetName = data.optString("targetName", "").trim()
        val targetShort = if (targetName.length > 26) targetName.take(25) + "…" else targetName
        val targetInfoLine = if (targetShort.isNotEmpty()) {
            String.format(
                Locale.US,
                if (isEn) "%s (%.4f, %.4f) · Elev: %.0fm · %sx (≈%dmm)"
                else "%s (%.4f, %.4f) · Cota: %.0fm · %sx (≈%dmm)",
                targetShort,
                subjLat,
                subjLon,
                data.optDouble("subjectElevM", 0.0),
                formatZoomStr(zoomX),
                eqFocalMm
            )
        } else {
            String.format(
                Locale.US,
                if (isEn) "Target: %.5f, %.5f · Elev: %.0fm · Zoom: %sx (≈%dmm)"
                else "Objetivo: %.5f, %.5f · Cota: %.0fm · Zoom: %sx (≈%dmm)",
                subjLat,
                subjLon,
                data.optDouble("subjectElevM", 0.0),
                formatZoomStr(zoomX),
                eqFocalMm
            )
        }
        canvas.drawText(
            targetInfoLine,
            margin + 12f,
            margin + 53f,
            pSub
        )
        canvas.drawText(
            String.format(Locale.US, "Az %.1f° %s · Elev %.1f°", moonAz, moonCard, moonAlt),
            pageW - margin - 12f,
            margin + 24f,
            pHeaderRight
        )
        canvas.drawText(
            String.format(
                Locale.US,
                if (isEn) "Line bearing: %.1f°" else "Línea disparo: %.1f°",
                backAz
            ),
            pageW - margin - 12f,
            margin + 40f,
            Paint(pSub).apply { textAlign = Paint.Align.RIGHT }
        )

        var curY = headerRect.bottom + 10f

        // 2. Mapa capturado
        val mapBoxH = 268f
        val mapRect = RectF(margin, curY, pageW - margin, curY + mapBoxH)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CBD5E1")
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        if (mapBitmap != null && !mapBitmap.isRecycled && mapBitmap.width > 0 && mapBitmap.height > 0) {
            val srcAspect = mapBitmap.width.toFloat() / mapBitmap.height.toFloat()
            val dstAspect = mapRect.width() / mapRect.height()
            val srcRect = if (srcAspect > dstAspect) {
                val cropW = (mapBitmap.height * dstAspect).roundToInt().coerceAtMost(mapBitmap.width)
                val left = (mapBitmap.width - cropW) / 2
                Rect(left, 0, left + cropW, mapBitmap.height)
            } else {
                val cropH = (mapBitmap.width / dstAspect).roundToInt().coerceAtMost(mapBitmap.height)
                val top = (mapBitmap.height - cropH) / 2
                Rect(0, top, mapBitmap.width, top + cropH)
            }
            val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            canvas.drawBitmap(mapBitmap, srcRect, mapRect, bmpPaint)
        } else {
            val phPaint = Paint().apply { color = Color.parseColor("#F1F5F9") }
            canvas.drawRect(mapRect, phPaint)
        }
        canvas.drawRect(mapRect, borderPaint)
        curY = mapRect.bottom + 11f

        // Leyenda debajo del mapa
        val pLegend = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 8.5f
        }
        drawStatusDot(canvas, margin + 5f, curY - 3f, "optimal")
        canvas.drawText(if (isEn) "Optimal (aligned)" else "Óptimo (alineado)", margin + 12f, curY, pLegend)
        drawStatusDot(canvas, margin + 115f, curY - 3f, "close")
        canvas.drawText(if (isEn) "Close (±1.5°)" else "Cercano (±1,5°)", margin + 122f, curY, pLegend)
        drawStatusDot(canvas, margin + 210f, curY - 3f, "off")
        canvas.drawText(if (isEn) "Off-angle" else "Desalineado", margin + 217f, curY, pLegend)
        val elevBadge = if (hasRealElev) {
            if (isEn) "Real terrain (Open-Meteo)" else "Relieve real (Open-Meteo)"
        } else {
            if (isEn) "Flat ground fallback" else "Terreno plano (sin conexión relieve)"
        }
        canvas.drawText(
            elevBadge,
            pageW - margin,
            curY,
            Paint(pLegend).apply { textAlign = Paint.Align.RIGHT }
        )
        curY += 10f

        // 3. Ficha del punto seleccionado
        val selObj = if (selectedIdx in 0 until pointsArr.length()) {
            pointsArr.optJSONObject(selectedIdx)
        } else {
            pointsArr.optJSONObject(0)
        }

        if (selObj != null) {
            val selStatus = selObj.optString("status", "off")
            val selDist = selObj.optInt("dist", 1000)
            val selLat = selObj.optDouble("lat", subjLat)
            val selLon = selObj.optDouble("lon", subjLon)
            val selPtElev = selObj.optDouble("ptElev", 0.0)
            val selAlphaBase = selObj.optDouble("alphaBase", 0.0)
            val selAlphaTop = selObj.optDouble("alphaTop", 0.0)
            val selMoonM = selObj.optDouble("moonApparentM", 9.0)
            val selSceneW = selObj.optDouble("sceneWidthM", 100.0)
            val selMoonPct = selObj.optDouble("moonPctFrame", 5.0)
            val selVerdict = selObj.optString("verdict", "")

            val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F8FAFC") }
            val cardRect = RectF(margin, curY, pageW - margin, curY + 96f)
            canvas.drawRoundRect(cardRect, 7f, 7f, cardBgPaint)
            canvas.drawRoundRect(cardRect, 7f, 7f, borderPaint)

            val pCardTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 11f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val pCardBody = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                textSize = 9f
            }
            val pCardBold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 9.2f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            val distTxt = formatDistLabel(selDist)
            drawStatusDot(canvas, margin + 12f, curY + 14f, selStatus, 4.5f)
            canvas.drawText(
                if (isEn) "Selected shooting spot: $distTxt (${statusLabel(selStatus, true)})"
                else "Punto seleccionado: $distTxt (${statusLabel(selStatus, false)})",
                margin + 22f,
                curY + 17.5f,
                pCardTitle
            )
            canvas.drawText(
                String.format(Locale.US, "GPS: %.5f, %.5f", selLat, selLon),
                pageW - margin - 10f,
                curY + 17.5f,
                Paint(pCardBold).apply { textAlign = Paint.Align.RIGHT; color = Color.parseColor("#1D4ED8") }
            )

            // Veredicto con ajuste de línea (máx 2 líneas)
            val verdictLines = wrapText(selVerdict, pCardBody, contentW - 22f, 2)
            var vy = curY + 32f
            verdictLines.forEach { ln ->
                canvas.drawText(ln, margin + 11f, vy, pCardBody)
                vy += 12f
            }

            val rowY1 = curY + 62f
            val rowY2 = curY + 76f
            val rowY3 = curY + 89f
            val col2X = margin + contentW * 0.50f

            canvas.drawText(
                String.format(
                    Locale.US,
                    if (isEn) "Target angles: %.1f°–%.1f°   |   Moon elev.: %.1f°"
                    else "Ángulo objetivo: %.1f°–%.1f°   |   Elev. Luna: %.1f°",
                    selAlphaBase,
                    selAlphaTop,
                    moonAlt
                ),
                margin + 11f,
                rowY1,
                pCardBold
            )
            canvas.drawText(
                String.format(
                    Locale.US,
                    if (isEn) "Moon at %sx (≈%d mm): ~%.1f m wide behind target"
                    else "Luna a %sx (≈%d mm): ~%.1f m detrás del objetivo",
                    formatZoomStr(zoomX),
                    eqFocalMm,
                    selMoonM
                ),
                col2X,
                rowY1,
                pCardBold
            )
            val elevDetail = if (hasRealElev) {
                if (isEn) "Terrain: ${selPtElev.roundToInt()} m → ${subjElevM.roundToInt()} m"
                else "Relieve: ${selPtElev.roundToInt()} m → ${subjElevM.roundToInt()} m"
            } else {
                if (isEn) "Terrain: flat ground"
                else "Relieve: terreno plano"
            }
            canvas.drawText(elevDetail, margin + 11f, rowY2, pCardBody)
            canvas.drawText(
                String.format(
                    Locale.US,
                    if (isEn) "Frame width: %d m  ·  Moon fills %.1f%% of frame"
                    else "Ancho encuadre: %d m  ·  La Luna ocupa %.1f%%",
                    selSceneW.roundToInt(),
                    selMoonPct
                ),
                col2X,
                rowY2,
                pCardBody
            )
            canvas.drawText(
                String.format(
                    Locale.US,
                    "Google Maps: https://maps.google.com/?q=%.6f,%.6f",
                    selLat,
                    selLon
                ),
                margin + 11f,
                rowY3,
                Paint(pCardBody).apply { color = Color.parseColor("#2563EB"); textSize = 8.2f }
            )

            curY = cardRect.bottom + 12f
        }

        // 4. Tabla completa de los 8 puntos (250 m – 2 km)
        val pSecTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 10.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(
            if (isEn) "All shooting spots along counter-azimuth (250 m – 2 km)"
            else "Todos los puntos de la línea de disparo (250 m – 2 km)",
            margin,
            curY + 9f,
            pSecTitle
        )
        curY += 16f

        val colX = floatArrayOf(
            margin + 6f,        // Dist
            margin + 60f,       // Estado
            margin + 135f,      // Alt terreno
            margin + 200f,      // Ang obj
            margin + 280f,      // Luna m
            margin + 345f,      // Encuadre %
            margin + 412f       // Coordenadas GPS
        )

        val tblHeaderBg = Paint().apply { color = Color.parseColor("#1E293B") }
        canvas.drawRoundRect(RectF(margin, curY, pageW - margin, curY + 20f), 4f, 4f, tblHeaderBg)

        val pTh = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 8.3f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val headers = if (isEn) {
            arrayOf("Dist.", "Alignment", "Elev.", "Target ang.", "Moon size", "Frame %", "GPS Coordinates")
        } else {
            arrayOf("Dist.", "Estado", "Cota", "Áng. obj.", "Luna (m)", "Encuadre", "Coordenadas GPS")
        }
        headers.forEachIndexed { idx, h ->
            canvas.drawText(h, colX[idx], curY + 13f, pTh)
        }
        curY += 20f

        val pTd = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            textSize = 8.3f
        }
        val pTdBold = Paint(pTd).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val rowH = 22f
        val rowLinePaint = Paint().apply {
            color = Color.parseColor("#E2E8F0")
            strokeWidth = 0.7f
        }

        for (i in 0 until pointsArr.length()) {
            val pt = pointsArr.optJSONObject(i) ?: continue
            val isSel = i == selectedIdx
            val rowBg = Paint().apply {
                color = when {
                    isSel -> Color.parseColor("#DBEAFE")
                    i % 2 == 1 -> Color.parseColor("#F8FAFC")
                    else -> Color.WHITE
                }
            }
            canvas.drawRect(margin, curY, pageW - margin, curY + rowH, rowBg)
            canvas.drawLine(margin, curY + rowH, pageW - margin, curY + rowH, rowLinePaint)

            val dist = pt.optInt("dist", 0)
            val status = pt.optString("status", "off")
            val ptElev = pt.optDouble("ptElev", 0.0)
            val aBase = pt.optDouble("alphaBase", 0.0)
            val aTop = pt.optDouble("alphaTop", 0.0)
            val moonM = pt.optDouble("moonApparentM", 0.0)
            val moonPct = pt.optDouble("moonPctFrame", 0.0)
            val ptLat = pt.optDouble("lat", 0.0)
            val ptLon = pt.optDouble("lon", 0.0)

            val textPaint = if (isSel) pTdBold else pTd
            val baseline = curY + 14f

            canvas.drawText(formatDistLabel(dist), colX[0], baseline, pTdBold)
            drawStatusDot(canvas, colX[1] + 3f, baseline - 3f, status, 3.2f)
            canvas.drawText(statusLabel(status, isEn), colX[1] + 10f, baseline, textPaint)
            canvas.drawText(
                if (hasRealElev) "${ptElev.roundToInt()} m" else "—",
                colX[2],
                baseline,
                textPaint
            )
            canvas.drawText(
                String.format(Locale.US, "%.1f°–%.1f°", aBase, aTop),
                colX[3],
                baseline,
                textPaint
            )
            canvas.drawText(
                String.format(Locale.US, "~%.1f m", moonM),
                colX[4],
                baseline,
                textPaint
            )
            canvas.drawText(
                String.format(Locale.US, "%.1f%%", moonPct),
                colX[5],
                baseline,
                textPaint
            )
            canvas.drawText(
                String.format(Locale.US, "%.5f, %.5f", ptLat, ptLon),
                colX[6],
                baseline,
                textPaint
            )

            curY += rowH
        }
        canvas.drawRect(margin, curY - pointsArr.length() * rowH - 20f, pageW - margin, curY, borderPaint)

        // 5. Pie de página
        val nowStamp = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        val pFooter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 8f
        }
        canvas.drawText(
            if (isEn) "Generated by Minimal Weather Widget · $nowStamp · Elevation: Open-Meteo · Map: Esri / OSM"
            else "Generado por Minimal Weather Widget · $nowStamp · Relieve: Open-Meteo · Mapa: Esri / OSM",
            margin,
            pageH - 18f,
            pFooter
        )

        pdf.finishPage(page)

        val dir = File(context.cacheDir, "pdfs")
        if (!dir.exists()) dir.mkdirs()
        val safeDate = dateStr.replace(Regex("[^0-9-]"), "").ifBlank { "plan" }
        val safeTime = timeStr.replace(":", "").replace(Regex("[^0-9]"), "").ifBlank { "0000" }
        val fileName = if (isEn) "Moon_Photo_Plan_${safeDate}_${safeTime}.pdf"
        else "Plan_Foto_Luna_${safeDate}_${safeTime}.pdf"
        val outFile = File(dir, fileName)
        FileOutputStream(outFile).use { fos ->
            pdf.writeTo(fos)
        }
        pdf.close()
        return outFile
    }

    private fun drawStatusDot(canvas: Canvas, cx: Float, cy: Float, status: String, radius: Float = 3.5f) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (status) {
                "optimal" -> Color.parseColor("#16A34A")
                "close" -> Color.parseColor("#D97706")
                else -> Color.parseColor("#64748B")
            }
        }
        canvas.drawCircle(cx, cy, radius, paint)
    }

    private fun statusLabel(status: String, isEn: Boolean): String = when (status) {
        "optimal" -> if (isEn) "Optimal" else "Óptimo"
        "close" -> if (isEn) "Close" else "Cercano"
        else -> if (isEn) "Off-angle" else "Desalineado"
    }

    private fun formatDistLabel(dist: Int): String = if (dist >= 1000) {
        val km = dist / 1000.0
        val txt = if (dist % 1000 == 0) String.format(Locale.US, "%.0f", km)
        else String.format(Locale.US, "%.2f", km).trimEnd('0')
        "$txt km"
    } else {
        "$dist m"
    }

    private fun formatZoomStr(zoom: Double): String {
        return String.format(Locale.US, "%.1f", zoom).removeSuffix(".0")
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var current = words[0]
        for (i in 1 until words.size) {
            val candidate = "$current ${words[i]}"
            if (paint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                lines.add(current)
                current = words[i]
                if (lines.size >= maxLines - 1) {
                    val rest = words.subList(i, words.size).joinToString(" ")
                    var trimmed = rest
                    while (trimmed.length > 4 && paint.measureText("$trimmed…") > maxWidth) {
                        trimmed = trimmed.dropLast(1)
                    }
                    lines.add(if (trimmed == rest) rest else "$trimmed…")
                    return lines
                }
            }
        }
        lines.add(current)
        return lines.take(min(maxLines, lines.size))
    }

    private fun showPdfExportedDialog(context: Context, pdfFile: File, isEn: Boolean) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            pdfFile
        )

        fun sharePdf() {
            try {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/pdf"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(
                        Intent.EXTRA_SUBJECT,
                        if (isEn) "Moon Photo Plan — ${pdfFile.name}" else "Plan Foto Luna — ${pdfFile.name}"
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(
                    shareIntent,
                    if (isEn) "Share or save PDF" else "Compartir o guardar PDF"
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    if (isEn) "Could not share PDF" else "No se pudo compartir el PDF",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        fun viewPdf() {
            try {
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/pdf")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(viewIntent)
            } catch (_: Exception) {
                sharePdf()
            }
        }

        AlertDialog.Builder(context, AppThemeHelper.dialogThemeRes(context))
            .setTitle(if (isEn) "📄 PDF Ready" else "📄 PDF generado")
            .setMessage(
                if (isEn) {
                    "Map and full shooting plan exported to:\n${pdfFile.name}"
                } else {
                    "Mapa y ficha completa exportados a:\n${pdfFile.name}"
                }
            )
            .setPositiveButton(if (isEn) "📤 Share / Save" else "📤 Compartir / Guardar") { _, _ ->
                sharePdf()
            }
            .setNeutralButton(if (isEn) "👁️ Open PDF" else "👁️ Abrir PDF") { _, _ ->
                viewPdf()
            }
            .setNegativeButton(if (isEn) "Close" else "Cerrar", null)
            .show()
    }

    private fun buildPlannerHtml(
        lat: Double,
        lon: Double,
        initialDateIso: String,
        initialAzDeg: Double,
        initialAltDeg: Double,
        initialZoomX: Double,
        @Suppress("UNUSED_PARAMETER") initialSubjectHeightM: Double,
        isDark: Boolean,
        isEn: Boolean
    ): String {
        val latStr = String.format(Locale.US, "%.6f", lat)
        val lonStr = String.format(Locale.US, "%.6f", lon)
        val azStr = String.format(Locale.US, "%.1f", ((initialAzDeg % 360.0) + 360.0) % 360.0)
        val altStr = String.format(Locale.US, "%.1f", initialAltDeg)
        val zoomStr = String.format(Locale.US, "%.1f", initialZoomX).removeSuffix(".0")

        val bg = if (isDark) "#0F172A" else "#F1F5F9"
        val cardBg = if (isDark) "#1E293B" else "#FFFFFF"
        val mutedBg = if (isDark) "#0F172A" else "#F8FAFC"
        val border = if (isDark) "#334155" else "#CBD5E1"
        val textPrimary = if (isDark) "#F1F5F9" else "#1E293B"
        val textMuted = if (isDark) "#94A3B8" else "#64748B"
        val accent = if (isDark) "#60A5FA" else "#2563EB"
        val inputBg = if (isDark) "#0B1220" else "#FFFFFF"
        val roBg = if (isDark) "#162033" else "#EFF6FF"

        return """
<!DOCTYPE html>
<html lang="${if (isEn) "en" else "es"}">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no"/>
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
<style>
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    background: $bg; color: $textPrimary;
    font-family: system-ui, -apple-system, sans-serif;
    overflow: hidden;
  }
  .layout {
    position: relative;
    width: 100%; height: 100%;
    overflow: hidden;
  }
  .map-wrap {
    position: relative;
    width: 100%;
    height: 100%;
  }
  #plannerMap { width: 100%; height: 100%; }
  .leaflet-top.leaflet-left { top: 48px !important; }
  .map-floating-top {
    position: absolute; top: 8px; left: 8px; right: 8px; z-index: 600;
    display: flex; justify-content: space-between; align-items: flex-start;
    pointer-events: none; gap: 6px;
  }
  .map-hint-pill {
    pointer-events: auto;
    background: rgba(15, 23, 42, 0.86); color: #F8FAFC;
    font-size: 11px; font-weight: 700;
    padding: 5px 8px; border-radius: 10px;
    border: 1px solid rgba(148,163,184,0.35);
    max-width: 44%;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .map-btn-stack {
    pointer-events: auto;
    display: flex; gap: 4px; flex-wrap: wrap; justify-content: flex-end;
  }
  .map-mini-btn {
    background: rgba(15, 23, 42, 0.88); color: #F8FAFC;
    border: 1px solid rgba(148,163,184,0.45);
    border-radius: 9px; padding: 6px 8px;
    font-size: 11.5px; font-weight: 700; cursor: pointer;
  }
  .map-mini-btn.search-active {
    background: #2563EB; border-color: #60A5FA;
  }
  .map-mini-btn.cfg-btn {
    background: #2563EB; border-color: #93C5FD; color: #FFFFFF;
  }
  .search-box-wrap {
    position: absolute; top: 44px; left: 8px; right: 8px; z-index: 650;
    background: rgba(15, 23, 42, 0.96);
    border: 1px solid rgba(96, 165, 250, 0.55);
    border-radius: 12px; padding: 7px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.45);
    display: none;
  }
  .search-box-wrap.open { display: block; }
  .search-input-row {
    display: flex; gap: 5px; align-items: center;
  }
  .search-input-row input {
    flex: 1; background: #0B1220; color: #F8FAFC;
    border: 1px solid #334155; border-radius: 8px;
    padding: 7px 9px; font-size: 12.5px; font-weight: 600;
    outline: none;
  }
  .search-input-row input:focus { border-color: #60A5FA; }
  .search-go-btn {
    background: #2563EB; color: #FFFFFF; border: none;
    border-radius: 8px; padding: 7px 10px; font-size: 12px; font-weight: 800; cursor: pointer;
  }
  .search-close-btn {
    background: #334155; color: #F8FAFC; border: none;
    border-radius: 8px; padding: 7px 9px; font-size: 12px; font-weight: 800; cursor: pointer;
  }
  .search-results {
    margin-top: 6px; max-height: 156px; overflow-y: auto;
    display: flex; flex-direction: column; gap: 4px;
  }
  .search-res-item {
    display: flex; align-items: center; gap: 6px;
    background: #1E293B; border: 1px solid #334155;
    border-radius: 8px; padding: 6px 8px;
  }
  .search-res-main {
    flex: 1; min-width: 0; cursor: pointer;
  }
  .search-res-name {
    font-size: 12px; font-weight: 800; color: #F8FAFC;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .search-res-sub {
    font-size: 10.5px; color: #94A3B8;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .search-res-fix {
    background: #16A34A; color: #FFFFFF; border: none;
    border-radius: 7px; padding: 5px 8px; font-size: 11px; font-weight: 800;
    cursor: pointer; flex-shrink: 0;
  }
  .search-status-msg {
    font-size: 11.5px; color: #CBD5E1; padding: 6px 4px; text-align: center;
  }
  .pending-pin-bar {
    position: absolute; bottom: 22px; left: 10px; right: 10px; z-index: 680;
    background: rgba(15, 23, 42, 0.96); color: #F8FAFC;
    border: 1.5px solid #38BDF8; border-radius: 14px;
    padding: 9px 10px; display: none;
    flex-direction: column; gap: 8px;
    box-shadow: 0 8px 24px rgba(0, 0, 0, 0.55);
  }
  .pending-pin-bar.open { display: flex; }
  .pending-pin-top {
    display: flex; align-items: center; gap: 8px;
  }
  .pending-pin-info {
    flex: 1; min-width: 0;
  }
  .pending-pin-title {
    font-size: 12px; font-weight: 800; color: #F8FAFC;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .pending-pin-coords {
    font-size: 10.5px; color: #93C5FD; font-weight: 600;
  }
  .pending-pin-actions {
    display: grid; grid-template-columns: 1fr 1fr; gap: 8px;
  }
  .btn-fix-target {
    background: #DC2626; color: #FFFFFF; border: 1px solid #FCA5A5;
    border-radius: 10px; padding: 9px 10px;
    font-size: 12.5px; font-weight: 800; cursor: pointer;
    text-align: center;
  }
  .btn-fix-photo {
    background: #0284C7; color: #FFFFFF; border: 1px solid #7DD3FC;
    border-radius: 10px; padding: 9px 10px;
    font-size: 12.5px; font-weight: 800; cursor: pointer;
    text-align: center;
  }
  .btn-cancel-pin {
    background: #334155; color: #F8FAFC; border: none;
    border-radius: 8px; padding: 6px 10px;
    font-size: 12px; font-weight: 800; cursor: pointer; flex-shrink: 0;
  }
  .map-bottom-hud {
    position: absolute; bottom: 22px; left: 10px; right: 10px; z-index: 620;
    background: rgba(15, 23, 42, 0.92); color: #F8FAFC;
    border: 1px solid rgba(148, 163, 184, 0.45); border-radius: 14px;
    padding: 8px 10px;
    box-shadow: 0 6px 20px rgba(0, 0, 0, 0.45);
    display: flex; flex-direction: column; gap: 6px;
  }
  .map-bottom-hud.hidden { display: none; }
  .hud-next-rise-row {
    display: flex; align-items: center; gap: 6px;
    background: rgba(20, 83, 45, 0.72);
    border: 1px solid rgba(74, 222, 128, 0.55);
    border-radius: 9px; padding: 5px 8px;
  }
  .hud-next-rise-row.none {
    background: rgba(51, 65, 85, 0.65);
    border-color: rgba(148, 163, 184, 0.4);
  }
  .hud-next-rise-text {
    flex: 1; min-width: 0; font-size: 11.5px; font-weight: 800; color: #DCFCE7;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .hud-next-rise-row.none .hud-next-rise-text { color: #CBD5E1; font-weight: 700; }
  .hud-next-go-btn {
    background: #16A34A; color: #FFFFFF; border: none;
    border-radius: 7px; padding: 3px 8px;
    font-size: 11px; font-weight: 800; cursor: pointer; flex-shrink: 0;
  }
  .hud-top-row {
    display: flex; align-items: center; gap: 6px;
  }
  .hud-status-text {
    flex: 1; min-width: 0; font-size: 11.5px; font-weight: 700; color: #F8FAFC;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .hud-pill-btn {
    background: #2563EB; color: #FFFFFF; border: 1px solid #93C5FD;
    border-radius: 9px; padding: 5px 9px;
    font-size: 11.5px; font-weight: 800; cursor: pointer; flex-shrink: 0;
  }
  .hud-pill-btn.find-btn {
    background: #0F766E; border-color: #5EEAD4;
  }
  .hud-pill-btn.clear-btn {
    background: #475569; border-color: #94A3B8; padding: 5px 7px;
  }
  .hud-slider-row {
    display: flex; align-items: center; gap: 7px;
  }
  .hud-time-val {
    font-size: 12px; font-weight: 800; color: #FDE68A; min-width: 40px;
  }
  .hud-slider-row input[type="range"] {
    flex: 1; accent-color: #38BDF8; margin: 0;
  }
  .config-sheet-backdrop {
    position: fixed; inset: 0; z-index: 1050;
    background: rgba(2, 6, 23, 0.58);
    display: none; align-items: flex-end; justify-content: center;
  }
  .config-sheet-backdrop.open { display: flex; }
  .config-sheet {
    width: 100%; max-width: 560px; max-height: 82vh;
    background: $bg; color: $textPrimary;
    border-top: 1.5px solid $border;
    border-radius: 18px 18px 0 0;
    display: flex; flex-direction: column; overflow: hidden;
    box-shadow: 0 -10px 30px rgba(0,0,0,0.45);
  }
  .config-sheet-head {
    display: flex; align-items: center; justify-content: space-between;
    padding: 10px 14px; background: $cardBg; border-bottom: 1px solid $border;
    flex-shrink: 0;
  }
  .config-sheet-head span {
    font-size: 14px; font-weight: 800; color: $textPrimary;
  }
  .config-sheet-close {
    background: #2563EB; color: #FFFFFF; border: none;
    border-radius: 9px; padding: 6px 12px; font-size: 12px; font-weight: 800; cursor: pointer;
  }
  .photo-pin-icon {
    background: #0284C7; color: #fff; border: 2px solid #fff;
    border-radius: 50%; width: 28px; height: 28px;
    display: flex; align-items: center; justify-content: center;
    font-size: 13px; box-shadow: 0 2px 8px rgba(0,0,0,0.5);
  }
  .sight-label-icon {
    background: rgba(15,23,42,0.92); color: #7DD3FC;
    border: 1px solid #38BDF8; border-radius: 999px;
    padding: 2px 7px; font-size: 10.5px; font-weight: 800; white-space: nowrap;
  }
  .sight-label-icon.aligned {
    color: #86EFAC; border-color: #22C55E;
  }
  .dual-card {
    border: 1.5px solid #0284C7 !important;
  }
  .align-item {
    display: flex; align-items: center; justify-content: space-between; gap: 8px;
    background: $mutedBg; border: 1px solid $border; border-radius: 10px; padding: 8px 10px;
  }
  .align-item-info { flex: 1; min-width: 0; }
  .align-item-title { font-size: 12.5px; font-weight: 800; color: $textPrimary; }
  .align-item-sub { font-size: 11px; color: $textMuted; margin-top: 2px; }
  .align-go-btn {
    background: #2563EB; color: #FFFFFF; border: none; border-radius: 8px;
    padding: 6px 10px; font-size: 11.5px; font-weight: 800; cursor: pointer; flex-shrink: 0;
  }
  .pending-pin-icon {
    background: #0284C7; color: #FFFFFF; border: 2px solid #FFFFFF;
    border-radius: 50%; width: 28px; height: 28px;
    display: flex; align-items: center; justify-content: center;
    font-size: 14px; box-shadow: 0 0 0 4px rgba(56, 189, 248, 0.35), 0 2px 8px rgba(0,0,0,0.5);
  }
  #plannerMap.hide-pt-labels .pt-label {
    display: none !important;
  }
  .plans-quick-bar {
    display: flex; align-items: center; justify-content: space-between; gap: 6px;
    margin-bottom: 7px; padding-bottom: 7px; border-bottom: 1px solid $border;
  }
  .target-name-lbl {
    flex: 1; min-width: 0; font-size: 11.5px; font-weight: 700; color: $textMuted;
    white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .plans-quick-btns {
    display: flex; gap: 5px; flex-shrink: 0;
  }
  .plan-mini-btn {
    background: $mutedBg; color: $accent;
    border: 1px solid $border; border-radius: 8px;
    padding: 4px 8px; font-size: 11px; font-weight: 800; cursor: pointer;
  }
  .plans-modal-backdrop {
    position: fixed; inset: 0; z-index: 1200;
    background: rgba(2, 6, 23, 0.72);
    display: none; align-items: center; justify-content: center; padding: 14px;
  }
  .plans-modal-backdrop.open { display: flex; }
  .plans-modal-card {
    width: 100%; max-width: 440px; max-height: 86vh;
    background: $cardBg; color: $textPrimary;
    border: 1px solid $border; border-radius: 14px;
    display: flex; flex-direction: column; overflow: hidden;
    box-shadow: 0 14px 36px rgba(0, 0, 0, 0.5);
  }
  .plans-modal-head {
    display: flex; justify-content: space-between; align-items: center;
    padding: 11px 13px; background: #1E3A8A; color: #FFFFFF;
  }
  .plans-modal-head span { font-size: 14px; font-weight: 800; }
  .plans-modal-head button {
    background: rgba(255,255,255,0.18); color: #FFFFFF; border: none;
    border-radius: 7px; padding: 4px 9px; font-weight: 800; cursor: pointer;
  }
  .plans-modal-body {
    padding: 11px 13px; overflow-y: auto; display: flex; flex-direction: column; gap: 10px;
  }
  .save-plan-box {
    background: $mutedBg; border: 1px solid $border; border-radius: 10px; padding: 9px;
  }
  .save-plan-box label {
    display: block; font-size: 11.5px; font-weight: 800; margin-bottom: 5px;
  }
  .save-plan-row {
    display: flex; gap: 6px;
  }
  .save-plan-row input {
    flex: 1; background: $inputBg; color: $textPrimary;
    border: 1px solid $border; border-radius: 8px;
    padding: 7px 8px; font-size: 12.5px; font-weight: 600;
  }
  .save-plan-btn {
    background: #2563EB; color: #FFFFFF; border: none;
    border-radius: 8px; padding: 7px 11px; font-size: 12px; font-weight: 800; cursor: pointer;
    flex-shrink: 0;
  }
  .save-plan-summary {
    font-size: 10.5px; color: $textMuted; margin-top: 5px;
  }
  .saved-plans-list {
    display: flex; flex-direction: column; gap: 7px;
  }
  .saved-plan-item {
    background: $mutedBg; border: 1px solid $border; border-radius: 10px; padding: 9px;
  }
  .saved-plan-top {
    display: flex; justify-content: space-between; align-items: flex-start; gap: 6px;
  }
  .saved-plan-name { font-size: 12.5px; font-weight: 800; color: $textPrimary; }
  .saved-plan-meta { font-size: 10.5px; color: $textMuted; margin-top: 3px; line-height: 1.35; }
  .saved-plan-actions {
    display: flex; gap: 6px; margin-top: 7px;
  }
  .btn-load-plan {
    flex: 1; background: #16A34A; color: #FFFFFF; border: none;
    border-radius: 8px; padding: 6px 8px; font-size: 11.5px; font-weight: 800; cursor: pointer;
  }
  .btn-del-plan {
    background: #DC2626; color: #FFFFFF; border: none;
    border-radius: 8px; padding: 6px 10px; font-size: 11.5px; font-weight: 800; cursor: pointer;
  }
  .toast-banner {
    position: fixed; bottom: 16px; left: 50%; transform: translateX(-50%);
    z-index: 1500; background: rgba(15, 23, 42, 0.94); color: #F8FAFC;
    border: 1px solid #38BDF8; border-radius: 999px;
    padding: 7px 14px; font-size: 12px; font-weight: 700;
    display: none; box-shadow: 0 6px 16px rgba(0,0,0,0.4); white-space: nowrap;
  }
  .toast-banner.show { display: block; }
  .panel {
    flex: 1; overflow-y: auto; -webkit-overflow-scrolling: touch;
    padding: 10px 12px 18px 12px;
    display: flex; flex-direction: column; gap: 9px;
  }
  .card {
    background: $cardBg; border: 1px solid $border;
    border-radius: 12px; padding: 10px;
  }
  .auto-header-row {
    display: flex; justify-content: space-between; align-items: center; gap: 6px;
    margin-bottom: 7px;
  }
  .auto-title { font-size: 12.5px; font-weight: 800; color: $textPrimary; }
  .moon-phase-pill {
    font-size: 11px; font-weight: 700; color: $accent;
    background: $roBg; border: 1px solid $border;
    border-radius: 999px; padding: 2px 8px;
  }
  .auto-row {
    display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin-bottom: 6px;
  }
  .auto-row input[type="date"], .auto-row input[type="time"] {
    flex: 1; min-width: 110px;
    background: $inputBg; color: $textPrimary;
    border: 1px solid $border; border-radius: 8px;
    padding: 5px 7px; font-size: 12.5px; font-weight: 600;
  }
  .slider-row {
    display: flex; align-items: center; gap: 8px; margin: 4px 0 7px 0;
  }
  .slider-row input[type="range"] { flex: 1; accent-color: #2563EB; }
  .preset-row {
    display: flex; gap: 5px; flex-wrap: wrap;
  }
  .chip-btn {
    background: $mutedBg; color: $accent;
    border: 1px solid $border; border-radius: 8px;
    padding: 4px 8px; font-size: 11.5px; font-weight: 700; cursor: pointer;
  }
  .chip-btn.active {
    background: #2563EB; border-color: #2563EB; color: #FFFFFF;
  }
  .inputs-grid {
    display: grid; grid-template-columns: repeat(3, 1fr); gap: 6px;
  }
  .field label {
    display: block; font-size: 10.5px; font-weight: 700; color: $textMuted;
    margin-bottom: 3px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
  }
  .field input {
    width: 100%; background: $inputBg; color: $textPrimary;
    border: 1px solid $border; border-radius: 8px;
    padding: 6px 4px; font-size: 12.5px; font-weight: 700; text-align: center;
  }
  .field input[readonly] {
    background: $roBg; color: $accent;
  }
  .zoom-pills {
    display: flex; gap: 5px; margin-top: 7px; flex-wrap: wrap; align-items: center;
  }
  .zoom-pills span { font-size: 11px; color: $textMuted; font-weight: 700; }
  .dist-strip {
    display: grid; grid-template-columns: repeat(4, 1fr); gap: 5px;
  }
  .dist-pill {
    display: flex; align-items: center; justify-content: center; gap: 4px;
    padding: 6px 4px; border-radius: 9px;
    border: 1px solid $border; background: $mutedBg; color: $textPrimary;
    font-size: 11.5px; font-weight: 700; cursor: pointer;
  }
  .dist-pill.selected {
    border-color: #2563EB; background: rgba(37, 99, 235, 0.16);
    box-shadow: 0 0 0 1px #2563EB inset;
  }
  .dot-ind {
    width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0;
  }
  .dot-optimal { background: #16A34A; }
  .dot-close { background: #D97706; }
  .dot-off { background: #64748B; }
  .detail-head {
    display: flex; justify-content: space-between; align-items: center; gap: 6px;
    margin-bottom: 6px;
  }
  .detail-title { font-size: 14px; font-weight: 800; }
  .fit-badge {
    font-size: 11px; font-weight: 800; padding: 3px 8px; border-radius: 999px;
  }
  .fit-optimal { background: rgba(22,163,74,0.18); color: #16A34A; border: 1px solid rgba(22,163,74,0.45); }
  .fit-close { background: rgba(217,119,6,0.18); color: #D97706; border: 1px solid rgba(217,119,6,0.45); }
  .fit-off { background: rgba(100,116,139,0.18); color: $textMuted; border: 1px solid rgba(100,116,139,0.4); }
  .detail-grid {
    display: grid; grid-template-columns: 1fr 1fr; gap: 6px; margin-bottom: 8px;
  }
  .metric-box {
    background: $mutedBg; border: 1px solid $border; border-radius: 9px; padding: 7px 8px;
  }
  .metric-lbl { font-size: 10.5px; color: $textMuted; font-weight: 700; }
  .metric-val { font-size: 12.5px; font-weight: 800; margin-top: 2px; }
  .metric-sub { font-size: 10.5px; color: $textMuted; margin-top: 2px; }
  .verdict-note {
    font-size: 11.5px; line-height: 1.4; color: $textPrimary;
    background: $mutedBg; border-left: 3px solid $accent;
    padding: 6px 8px; border-radius: 6px; margin-bottom: 8px;
  }
  .frame-bar-wrap {
    margin-bottom: 9px;
  }
  .frame-bar-lbl {
    display: flex; justify-content: space-between; font-size: 11px; color: $textMuted; font-weight: 700;
    margin-bottom: 4px;
  }
  .frame-preview {
    position: relative; height: 48px; border-radius: 8px;
    background: #0B1220; border: 1px solid $border;
    display: flex; align-items: center; justify-content: center; overflow: hidden;
  }
  .frame-moon-circle {
    border-radius: 50%;
    background: radial-gradient(circle at 35% 35%, #FEF9C3, #FACC15 65%, #CA8A04);
    box-shadow: 0 0 10px rgba(250, 204, 21, 0.7);
  }
  .action-btns-row {
    display: grid; grid-template-columns: 1fr 1fr; gap: 7px;
  }
  .gmaps-btn {
    width: 100%; background: #16A34A; color: #FFFFFF;
    border: none; border-radius: 10px; padding: 10px 8px;
    font-size: 12.5px; font-weight: 800; cursor: pointer;
    display: flex; align-items: center; justify-content: center; gap: 5px;
  }
  .pdf-btn {
    width: 100%; background: #0F766E; color: #FFFFFF;
    border: none; border-radius: 10px; padding: 10px 8px;
    font-size: 12.5px; font-weight: 800; cursor: pointer;
    display: flex; align-items: center; justify-content: center; gap: 5px;
  }
  .legend-row {
    display: flex; justify-content: space-between; gap: 6px; flex-wrap: wrap;
    font-size: 10.5px; color: $textMuted; padding: 0 2px;
  }
  .subj-pin-icon {
    background: #DC2626; color: #fff; border: 2px solid #fff;
    border-radius: 50%; width: 26px; height: 26px;
    display: flex; align-items: center; justify-content: center;
    font-size: 13px; box-shadow: 0 2px 6px rgba(0,0,0,0.45);
  }
  .moon-ray-icon {
    background: rgba(15,23,42,0.85); color: #FDE047;
    border: 1px solid #FACC15; border-radius: 999px;
    padding: 1px 6px; font-size: 11px; font-weight: 800; white-space: nowrap;
  }
  .pt-label {
    background: rgba(15, 23, 42, 0.85); color: #FFFFFF;
    border: 1px solid rgba(255,255,255,0.45);
    border-radius: 6px; padding: 1px 4px;
    font-size: 10px; font-weight: 800; white-space: nowrap;
    box-shadow: 0 1px 3px rgba(0,0,0,0.4);
  }
</style>
</head>
<body>
<div class="layout">
  <div class="map-wrap" id="mapWrap">
    <div id="plannerMap"></div>
    <div class="map-floating-top" id="mapFloatingTop">
      <div class="map-hint-pill" id="mapHintPill"></div>
      <div class="map-btn-stack">
        <button class="map-mini-btn" id="btnSearchToggle" onclick="toggleSearchBox()"></button>
        <button class="map-mini-btn" id="btnLayerToggle" onclick="toggleBaseLayer()"></button>
        <button class="map-mini-btn" id="btnRecenter" onclick="fitShootingLine()">🎯</button>
        <button class="map-mini-btn cfg-btn" id="btnOpenConfigTop" onclick="openConfigSheet()"></button>
      </div>
    </div>

    <div class="search-box-wrap" id="searchBoxWrap">
      <div class="search-input-row">
        <input type="text" id="inSearchPlace" autocomplete="off"/>
        <button class="search-go-btn" id="btnDoSearch" onclick="runPlaceSearch()">🔍</button>
        <button class="search-close-btn" onclick="closeSearchBox()">✕</button>
      </div>
      <div class="search-results" id="searchResults"></div>
    </div>

    <div class="pending-pin-bar" id="pendingPinBar">
      <div class="pending-pin-top">
        <div class="pending-pin-info">
          <div class="pending-pin-title" id="pendingPinTitle"></div>
          <div class="pending-pin-coords" id="pendingPinCoords"></div>
        </div>
        <button class="btn-cancel-pin" onclick="clearPendingTarget()">✕</button>
      </div>
      <div class="pending-pin-actions">
        <button class="btn-fix-target" id="btnFixTarget" onclick="confirmPendingAs('subject')"></button>
        <button class="btn-fix-photo" id="btnFixPhoto" onclick="confirmPendingAs('photographer')"></button>
      </div>
    </div>

    <div class="map-bottom-hud" id="mapBottomHud">
      <div class="hud-next-rise-row" id="hudNextRiseRow" style="display:none;">
        <div class="hud-next-rise-text" id="hudNextRiseText"></div>
        <button class="hud-next-go-btn" id="btnHudNextRiseGo" onclick="jumpToNextRiseMatch()"></button>
      </div>
      <div class="hud-top-row">
        <div class="hud-status-text" id="hudStatusText"></div>
        <button class="hud-pill-btn find-btn" id="btnHudFindAlign" style="display:none;" onclick="openAlignFinderModal()"></button>
        <button class="hud-pill-btn clear-btn" id="btnHudClearPhoto" style="display:none;" onclick="clearPhotographerPin()">✕📷</button>
        <button class="hud-pill-btn" id="btnHudConfig" onclick="openConfigSheet()"></button>
      </div>
      <div class="hud-slider-row">
        <span class="hud-time-val" id="hudTimeVal">21:00</span>
        <input type="range" id="hudTimeSlider" min="0" max="1439" step="1" value="1260"/>
      </div>
    </div>
  </div>
</div>

<div class="config-sheet-backdrop" id="configSheetBackdrop" onclick="if(event.target===this)closeConfigSheet()">
  <div class="config-sheet">
    <div class="config-sheet-head">
      <span id="lblConfigSheetTitle"></span>
      <button class="config-sheet-close" id="btnCloseConfigSheet" onclick="closeConfigSheet()"></button>
    </div>
    <div class="panel">
      <div class="card dual-card" id="dualPinCard" style="display:none;"></div>

      <div class="card">
        <div class="plans-quick-bar">
          <span class="target-name-lbl" id="lblCurrentTarget"></span>
          <div class="plans-quick-btns">
            <button class="plan-mini-btn" id="btnQuickSavePlan" onclick="openSavedPlansModal(true)"></button>
            <button class="plan-mini-btn" id="btnQuickLoadPlan" onclick="openSavedPlansModal(false)"></button>
          </div>
        </div>

        <div class="auto-header-row">
          <span class="auto-title" id="lblAutoTitle"></span>
          <span class="moon-phase-pill" id="moonPhasePill"></span>
        </div>

        <div class="auto-row">
          <input type="date" id="inDate" value="$initialDateIso"/>
          <input type="time" id="inTime" value="21:00"/>
        </div>
        <div class="slider-row">
          <span style="font-size:11px;font-weight:700;color:$textMuted;">00:00</span>
          <input type="range" id="inTimeSlider" min="0" max="1439" step="1" value="1260"/>
          <span style="font-size:11px;font-weight:700;color:$textMuted;">23:59</span>
        </div>
        <div class="preset-row">
          <button class="chip-btn" id="btnPresetNow" onclick="applyPreset('now')"></button>
          <button class="chip-btn" id="btnPresetRise" onclick="applyPreset('rise')"></button>
          <button class="chip-btn" id="btnPresetSet" onclick="applyPreset('set')"></button>
        </div>

        <div class="inputs-grid" style="margin-top:8px;">
          <div class="field">
            <label id="lblAz"></label>
            <input type="text" id="inAz" readonly value="$azStr"/>
          </div>
          <div class="field">
            <label id="lblAlt"></label>
            <input type="text" id="inAlt" readonly value="$altStr"/>
          </div>
          <div class="field">
            <label id="lblZoom"></label>
            <input type="number" id="inZoom" min="1" max="120" step="0.5" value="$zoomStr"/>
          </div>
        </div>

        <div class="zoom-pills" id="zoomPillsRow">
          <span id="lblQuickZoom"></span>
        </div>
      </div>

      <div class="card">
        <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:6px;">
          <span style="font-size:12px;font-weight:800;" id="lblLineTitle"></span>
          <span style="font-size:10.5px;color:$textMuted;" id="lblElevStatus"></span>
        </div>
        <div class="dist-strip" id="distStrip"></div>
        <div class="legend-row" style="margin-top:7px;" id="legendRow"></div>
      </div>

      <div class="card" id="detailCard"></div>
    </div>
  </div>
</div>

<div class="plans-modal-backdrop" id="alignFinderModal" onclick="if(event.target===this)closeAlignFinderModal()">
  <div class="plans-modal-card">
    <div class="plans-modal-head">
      <span id="lblAlignFinderTitle"></span>
      <button onclick="closeAlignFinderModal()">✕</button>
    </div>
    <div class="plans-modal-body">
      <div style="font-size:11.5px;color:$textMuted;" id="alignFinderSummary"></div>
      <div class="saved-plans-list" id="alignFinderList"></div>
    </div>
  </div>
</div>

<div class="plans-modal-backdrop" id="savedPlansModal" onclick="if(event.target===this)closeSavedPlansModal()">
  <div class="plans-modal-card">
    <div class="plans-modal-head">
      <span id="lblPlansModalTitle"></span>
      <button onclick="closeSavedPlansModal()">✕</button>
    </div>
    <div class="plans-modal-body">
      <div class="save-plan-box">
        <label for="inPlanName" id="lblSavePlanHeading"></label>
        <div class="save-plan-row">
          <input type="text" id="inPlanName" maxlength="80"/>
          <button class="save-plan-btn" id="btnConfirmSavePlan" onclick="saveCurrentPlan()"></button>
        </div>
        <div class="save-plan-summary" id="savePlanSummary"></div>
      </div>
      <div>
        <div style="font-size:12px;font-weight:800;margin-bottom:6px;" id="lblSavedListHeading"></div>
        <div class="saved-plans-list" id="savedPlansList"></div>
      </div>
    </div>
  </div>
</div>

<div class="toast-banner" id="toastBanner"></div>

<script>
const IS_EN = ${if (isEn) "true" else "false"};
const tr = (es, en) => IS_EN ? en : es;

const ORIGIN_LAT = $latStr;
const ORIGIN_LON = $lonStr;
const DISTANCES = [250, 500, 750, 1000, 1250, 1500, 1750, 2000];
const EARTH_R = 6371000.0;
const MOON_ANG_DIAM_DEG = 0.52;
const PLANS_LS_KEY = 'lunar_planner_saved_plans_v1';

let subjectLat = ORIGIN_LAT;
let subjectLon = ORIGIN_LON;
let targetName = '';
let hasPhotographer = false;
let photoLat = null;
let photoLon = null;
let photoName = '';
let photoElevM = null;
let pendingLat = null;
let pendingLon = null;
let pendingLabel = '';
let pendingMarker = null;
let lastSearchResults = [];
let selectedIdx = 3;
let userPickedPoint = false;
let isSatellite = true;
let elevFetchTimer = null;
let elevFetchSeq = 0;
let lastElevations = null;
let currentPoints = [];
let currentMoonAz = $azStr;
let currentMoonAlt = $altStr;
let currentMoonIllum = 50;
let currentMoonPhaseName = '';
let nextRiseMatch = null;
let autoJumpNextRisePending = true;
let toastTimer = null;

function escapeHtml(s) {
  return String(s || '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

function showToast(msg) {
  const el = document.getElementById('toastBanner');
  if (!el) return;
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), 2200);
}

document.getElementById('mapHintPill').textContent = tr(
  'Toca mapa: 🎯 Artefacto o 📷 Fotógrafo',
  'Tap map: 🎯 Subject or 📷 Photographer'
);
document.getElementById('btnSearchToggle').textContent = tr('🔍 Buscar', '🔍 Search');
document.getElementById('inSearchPlace').placeholder = tr(
  'Buscar monumento, calle, lugar...',
  'Search monument, street, place...'
);
document.getElementById('btnFixTarget').textContent = tr('🎯 Artefacto', '🎯 Subject');
document.getElementById('btnFixPhoto').textContent = tr('📷 Fotógrafo', '📷 Photographer');
document.getElementById('btnLayerToggle').textContent = tr('🗺️ Callejero', '🗺️ Street');
document.getElementById('btnOpenConfigTop').textContent = tr('⚙️ Config', '⚙️ Config');
document.getElementById('btnHudConfig').textContent = tr('⚙️ Config', '⚙️ Config');
document.getElementById('btnHudFindAlign').textContent = tr('🔍 Fechas', '🔍 Dates');
document.getElementById('btnHudNextRiseGo').textContent = tr('⚡ Ir', '⚡ Go');
document.getElementById('lblConfigSheetTitle').textContent = tr('⚙️ Configuración del Planificador', '⚙️ Planner Settings');
document.getElementById('btnCloseConfigSheet').textContent = tr('🗺️ Ver mapa', '🗺️ View map');
document.getElementById('lblAlignFinderTitle').textContent = tr('🔍 Próximas alineaciones (60 días)', '🔍 Upcoming alignments (60 days)');
document.getElementById('btnQuickSavePlan').textContent = tr('💾 Guardar', '💾 Save');
document.getElementById('lblPlansModalTitle').textContent = tr('💾 Planes guardados', '💾 Saved plans');
document.getElementById('lblSavePlanHeading').textContent = tr('Guardar configuración actual', 'Save current configuration');
document.getElementById('btnConfirmSavePlan').textContent = tr('💾 Guardar', '💾 Save');
document.getElementById('lblSavedListHeading').textContent = tr('Configuraciones guardadas', 'Saved configurations');
document.getElementById('lblAutoTitle').textContent = tr('🌙 Fecha y barra horaria', '🌙 Date & time slider');
document.getElementById('btnPresetNow').textContent = tr('⏱️ Ahora', '⏱️ Now');
document.getElementById('btnPresetRise').textContent = tr('🌔 Salida +10m', '🌔 Rise +10m');
document.getElementById('btnPresetSet').textContent = tr('🌘 Puesta -10m', '🌘 Set -10m');
document.getElementById('lblAz').textContent = tr('Azimut (°)', 'Azimuth (°)');
document.getElementById('lblAlt').textContent = tr('Elev. (°)', 'Elev. (°)');
document.getElementById('lblZoom').textContent = tr('Zoom (1–120x)', 'Zoom (1–120x)');
document.getElementById('lblQuickZoom').textContent = tr('Zoom:', 'Zoom:');
document.getElementById('lblLineTitle').textContent = tr('📍 Puntos de disparo (cada 250 m · máx. 2 km)', '📍 Shooting spots (every 250 m · max 2 km)');
document.getElementById('legendRow').innerHTML =
  '<span>🟢 ' + tr('Óptimo (relieve)', 'Optimal (terrain)') + '</span>' +
  '<span>🟡 ' + tr('Cercano (±1,8°)', 'Close (±1.8°)') + '</span>' +
  '<span>⚪ ' + tr('Desalineado', 'Off-angle') + '</span>';

function openConfigSheet() {
  closeSearchBox();
  document.getElementById('configSheetBackdrop').classList.add('open');
}

function closeConfigSheet() {
  document.getElementById('configSheetBackdrop').classList.remove('open');
}

const zoomPresets = [1, 2, 5, 10, 25, 50, 75, 100, 120];
const zoomPillsRow = document.getElementById('zoomPillsRow');
zoomPresets.forEach(z => {
  const b = document.createElement('button');
  b.className = 'chip-btn';
  b.textContent = z + 'x';
  b.dataset.zoom = z;
  b.onclick = () => {
    document.getElementById('inZoom').value = z;
    savePrefsNative();
    highlightZoomPills();
    renderDualPinCard();
    renderSelectedDetail();
  };
  zoomPillsRow.appendChild(b);
});

function highlightZoomPills() {
  const z = getClampedZoom();
  document.querySelectorAll('#zoomPillsRow .chip-btn').forEach(b => {
    b.classList.toggle('active', Math.abs(parseFloat(b.dataset.zoom) - z) < 0.01);
  });
}

function getClampedZoom() {
  const raw = parseFloat(document.getElementById('inZoom').value);
  if (isNaN(raw)) return 5;
  return Math.max(1, Math.min(120, raw));
}

// =========================================================================
// CÁLCULO ASTRONÓMICO LUNAR (idéntico al resto de la app)
// =========================================================================
function getMoonAltAz(epochSec, lat, lon) {
  const d = (epochSec - 946728000.0) / 86400.0;
  const toRad = Math.PI / 180.0;
  const toDeg = 180.0 / Math.PI;
  const L = ((218.316 + 13.176396 * d) % 360.0) * toRad;
  const M = ((134.963 + 13.064993 * d) % 360.0) * toRad;
  const F = ((93.272 + 13.229350 * d) % 360.0) * toRad;
  const D = ((297.850 + 12.190749 * d) % 360.0) * toRad;

  const lonEcl = L + (
    6.289 * Math.sin(M) +
    1.274 * Math.sin(2.0 * D - M) +
    0.658 * Math.sin(2.0 * D) +
    0.214 * Math.sin(2.0 * M) -
    0.186 * Math.sin(((357.529 + 0.98560028 * d) % 360.0) * toRad)
  ) * toRad;
  const latEcl = (5.128 * Math.sin(F) + 0.280 * Math.sin(M + F) + 0.277 * Math.sin(M - F)) * toRad;
  const e = (23.439 - 0.00000036 * d) * toRad;

  const ra = Math.atan2(Math.sin(lonEcl) * Math.cos(e) - Math.tan(latEcl) * Math.sin(e), Math.cos(lonEcl));
  const sinDec = Math.max(-1.0, Math.min(1.0, Math.sin(latEcl) * Math.cos(e) + Math.cos(latEcl) * Math.sin(e) * Math.sin(lonEcl)));
  const dec = Math.asin(sinDec);

  const gmst = (280.46061837 + 360.98564736629 * d) % 360.0;
  const lst = (((gmst + lon + 360.0) % 360.0 + 360.0) % 360.0) * toRad;
  const ha = lst - ra;
  const latRad = lat * toRad;
  const sinAlt = Math.max(-1.0, Math.min(1.0, Math.sin(latRad) * Math.sin(dec) + Math.cos(latRad) * Math.cos(dec) * Math.cos(ha)));
  const alt = Math.asin(sinAlt) * toDeg;
  const y = Math.sin(ha);
  const x = Math.cos(ha) * Math.sin(latRad) - Math.tan(dec) * Math.cos(latRad);
  const az = ((Math.atan2(y, x) * toDeg + 180.0) % 360.0 + 360.0) % 360.0;
  return { alt: alt - 0.125, az };
}

function getMoonPhaseInfo(epochSec) {
  const synodic = 29.53058867;
  const refNewMoon = 947182440; // 2000-01-06 18:14 UTC
  const ageDays = ((((epochSec - refNewMoon) / 86400.0) % synodic) + synodic) % synodic;
  const angle = (ageDays / synodic) * 360.0;
  const illum = Math.round(((1 - Math.cos(angle * Math.PI / 180.0)) / 2.0) * 100);
  let emoji = '🌕';
  let name = tr('Luna llena', 'Full Moon');
  if (angle < 15 || angle >= 345) { emoji = '🌑'; name = tr('Luna nueva', 'New Moon'); }
  else if (angle < 75) { emoji = '🌒'; name = tr('Creciente', 'Waxing Crescent'); }
  else if (angle < 105) { emoji = '🌓'; name = tr('Cuarto creciente', 'First Quarter'); }
  else if (angle < 165) { emoji = '🌔'; name = tr('Gibosa creciente', 'Waxing Gibbous'); }
  else if (angle < 195) { emoji = '🌕'; name = tr('Luna llena', 'Full Moon'); }
  else if (angle < 255) { emoji = '🌖'; name = tr('Gibosa menguante', 'Waning Gibbous'); }
  else if (angle < 285) { emoji = '🌗'; name = tr('Cuarto menguante', 'Last Quarter'); }
  else { emoji = '🌘'; name = tr('Menguante', 'Waning Crescent'); }
  return { illum, emoji, name };
}

function localDateTimeToEpochSec(dateStr, minsOfDay) {
  const [y, m, d] = dateStr.split('-').map(Number);
  const hh = Math.floor(minsOfDay / 60);
  const mm = minsOfDay % 60;
  const dt = new Date(y, m - 1, d, hh, mm, 0);
  return Math.floor(dt.getTime() / 1000);
}

function findMoonEventsForDate(dateStr, lat, lon) {
  let riseMins = -1;
  let setMins = -1;
  let prevAlt = getMoonAltAz(localDateTimeToEpochSec(dateStr, 0), lat, lon).alt;
  for (let m = 5; m <= 1440; m += 5) {
    const alt = getMoonAltAz(localDateTimeToEpochSec(dateStr, Math.min(1439, m)), lat, lon).alt;
    if (riseMins < 0 && prevAlt <= 0 && alt > 0) riseMins = m;
    if (setMins < 0 && prevAlt > 0 && alt <= 0) setMins = m;
    prevAlt = alt;
  }
  return { riseMins, setMins };
}

function fmtTime(mins) {
  const clamped = Math.max(0, Math.min(1439, Math.round(mins)));
  return String(Math.floor(clamped / 60)).padStart(2, '0') + ':' + String(clamped % 60).padStart(2, '0');
}

function toLocalDateStr(dt) {
  return dt.getFullYear() + '-' + String(dt.getMonth() + 1).padStart(2, '0') + '-' + String(dt.getDate()).padStart(2, '0');
}

function formatDateShort(dateStr) {
  const now = new Date();
  const todayStr = toLocalDateStr(now);
  const tom = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1);
  const tomStr = toLocalDateStr(tom);
  if (dateStr === todayStr) return tr('Hoy', 'Today');
  if (dateStr === tomStr) return tr('Mañana', 'Tomorrow');
  const p = String(dateStr || '').split('-');
  if (p.length === 3) return p[2] + '/' + p[1];
  return dateStr;
}

function findNextMoonriseFromNow(lat, lon) {
  const nowSec = Math.floor(Date.now() / 1000);
  let prevAlt = getMoonAltAz(nowSec, lat, lon).alt;
  for (let offMin = 5; offMin <= 72 * 60; offMin += 5) {
    const tSec = nowSec + offMin * 60;
    const pos = getMoonAltAz(tSec, lat, lon);
    if (prevAlt <= 0 && pos.alt > 0) {
      const dt = new Date((tSec + 300) * 1000);
      return { dateStr: toLocalDateStr(dt), mins: dt.getHours() * 60 + dt.getMinutes() };
    }
    prevAlt = pos.alt;
  }
  const now = new Date();
  return { dateStr: toLocalDateStr(now), mins: now.getHours() * 60 + now.getMinutes() };
}

function azToCardinal(az) {
  const dirs = IS_EN ? ['N','NE','E','SE','S','SW','W','NW'] : ['N','NE','E','SE','S','SO','O','NO'];
  const norm = ((az % 360) + 360) % 360;
  return dirs[Math.floor(((norm + 22.5) % 360) / 45)];
}

function norm180(deg) {
  let d = ((deg % 360) + 540) % 360 - 180;
  return d;
}

function distanceAndBearing(lat1, lon1, lat2, lon2) {
  const toRad = Math.PI / 180.0;
  const toDeg = 180.0 / Math.PI;
  const phi1 = lat1 * toRad;
  const phi2 = lat2 * toRad;
  const dPhi = (lat2 - lat1) * toRad;
  const dLam = (lon2 - lon1) * toRad;
  const a = Math.sin(dPhi / 2) * Math.sin(dPhi / 2) +
    Math.cos(phi1) * Math.cos(phi2) * Math.sin(dLam / 2) * Math.sin(dLam / 2);
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
  const distM = EARTH_R * c;
  const y = Math.sin(dLam) * Math.cos(phi2);
  const x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLam);
  const bearingDeg = ((Math.atan2(y, x) * toDeg) + 360.0) % 360.0;
  return { distM, bearingDeg };
}

function destinationPoint(lat, lon, distM, bearingDeg) {
  const toRad = Math.PI / 180.0;
  const toDeg = 180.0 / Math.PI;
  const phi1 = lat * toRad;
  const lam1 = lon * toRad;
  const brng = bearingDeg * toRad;
  const delta = distM / EARTH_R;
  const sinPhi2 = Math.sin(phi1) * Math.cos(delta) + Math.cos(phi1) * Math.sin(delta) * Math.cos(brng);
  const phi2 = Math.asin(Math.max(-1, Math.min(1, sinPhi2)));
  const lam2 = lam1 + Math.atan2(
    Math.sin(brng) * Math.sin(delta) * Math.cos(phi1),
    Math.cos(delta) - Math.sin(phi1) * Math.sin(phi2)
  );
  return { lat: phi2 * toDeg, lon: ((lam2 * toDeg + 540) % 360) - 180 };
}

function fmtDist(m) {
  if (m >= 1000) return (m / 1000).toFixed(2).replace(/\.?0+$/, '') + ' km';
  return Math.round(m) + ' m';
}

// =========================================================================
// MAPA LEAFLET (Satélite Esri + Etiquetas / OpenStreetMap) — PANTALLA COMPLETA
// =========================================================================
const map = L.map('plannerMap', { zoomControl: true }).setView([subjectLat, subjectLon], 14);

const esriSat = L.tileLayer(
  'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
  { maxZoom: 19, attribution: 'Esri Satellite' }
);
const esriLabels = L.tileLayer(
  'https://services.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}',
  { maxZoom: 19, opacity: 0.85 }
);
const osmLayer = L.tileLayer(
  'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
  { maxZoom: 19, attribution: '© OpenStreetMap' }
);

esriSat.addTo(map);
esriLabels.addTo(map);

// Evitar que clics en barras flotantes sobre el mapa disparen map.on('click')
['mapFloatingTop', 'searchBoxWrap', 'pendingPinBar', 'mapBottomHud'].forEach(id => {
  const el = document.getElementById(id);
  if (el) {
    L.DomEvent.disableClickPropagation(el);
    L.DomEvent.disableScrollPropagation(el);
  }
});

function setBaseLayerMode(sat) {
  isSatellite = !!sat;
  if (isSatellite) {
    if (map.hasLayer(osmLayer)) map.removeLayer(osmLayer);
    if (!map.hasLayer(esriSat)) esriSat.addTo(map);
    if (!map.hasLayer(esriLabels)) esriLabels.addTo(map);
    document.getElementById('btnLayerToggle').textContent = tr('🗺️ Callejero', '🗺️ Street');
  } else {
    if (map.hasLayer(esriSat)) map.removeLayer(esriSat);
    if (map.hasLayer(esriLabels)) map.removeLayer(esriLabels);
    if (!map.hasLayer(osmLayer)) osmLayer.addTo(map);
    document.getElementById('btnLayerToggle').textContent = tr('🛰️ Satélite', '🛰️ Satellite');
  }
}

function toggleBaseLayer() {
  setBaseLayerMode(!isSatellite);
}

function fitShootingLine() {
  const coords = [[subjectLat, subjectLon]];
  if (currentPoints.length) {
    currentPoints.forEach(p => coords.push([p.lat, p.lon]));
  }
  if (hasPhotographer && photoLat !== null && photoLon !== null) {
    coords.push([photoLat, photoLon]);
  }
  if (coords.length <= 1) {
    map.setView([subjectLat, subjectLon], 15);
    return;
  }
  map.fitBounds(L.latLngBounds(coords), { padding: [36, 90], maxZoom: 16 });
}

const subjectIcon = L.divIcon({
  className: '',
  html: '<div class="subj-pin-icon">🎯</div>',
  iconSize: [26, 26],
  iconAnchor: [13, 13]
});

const photoIcon = L.divIcon({
  className: '',
  html: '<div class="photo-pin-icon">📷</div>',
  iconSize: [28, 28],
  iconAnchor: [14, 14]
});

const pendingIcon = L.divIcon({
  className: '',
  html: '<div class="pending-pin-icon">📌</div>',
  iconSize: [28, 28],
  iconAnchor: [14, 14]
});

const subjectMarker = L.marker([subjectLat, subjectLon], {
  icon: subjectIcon,
  draggable: false,
  zIndexOffset: 1000
}).addTo(map);

let photoMarker = null;
let photoSightPolyline = null;
let photoSightLabel = null;

function updateTargetLabelUI() {
  const lbl = document.getElementById('lblCurrentTarget');
  if (lbl) {
    const subjStr = targetName
      ? ('🎯 ' + targetName)
      : ('🎯 ' + subjectLat.toFixed(4) + ', ' + subjectLon.toFixed(4));
    const photoStr = hasPhotographer
      ? (' · 📷 ' + (photoName || (photoLat.toFixed(4) + ', ' + photoLon.toFixed(4))))
      : '';
    lbl.textContent = subjStr + photoStr;
  }
  const plans = readSavedPlans();
  const btnLoad = document.getElementById('btnQuickLoadPlan');
  if (btnLoad) {
    btnLoad.textContent = tr('📂 Cargar', '📂 Load') + (plans.length > 0 ? ' (' + plans.length + ')' : '');
  }
}

function showPendingTarget(lat, lon, label) {
  pendingLat = lat;
  pendingLon = lon;
  pendingLabel = (label || '').trim();
  if (!pendingMarker) {
    pendingMarker = L.marker([lat, lon], { icon: pendingIcon, zIndexOffset: 1100 }).addTo(map);
  } else {
    pendingMarker.setLatLng([lat, lon]);
  }
  document.getElementById('pendingPinTitle').textContent = pendingLabel
    ? ('📌 ' + pendingLabel + ' — ' + tr('¿Qué es este punto?', 'Set this spot as:'))
    : tr('📌 ¿Qué es este punto?', '📌 Set this spot as:');
  document.getElementById('pendingPinCoords').textContent = lat.toFixed(5) + ', ' + lon.toFixed(5);
  document.getElementById('pendingPinBar').classList.add('open');
  document.getElementById('mapBottomHud').classList.add('hidden');
}

function clearPendingTarget() {
  pendingLat = null;
  pendingLon = null;
  pendingLabel = '';
  if (pendingMarker) {
    map.removeLayer(pendingMarker);
    pendingMarker = null;
  }
  document.getElementById('pendingPinBar').classList.remove('open');
  document.getElementById('mapBottomHud').classList.remove('hidden');
}

function applyFixedTarget(lat, lon, label, fitBounds) {
  subjectLat = lat;
  subjectLon = lon;
  targetName = (label || '').trim();
  subjectMarker.setLatLng([subjectLat, subjectLon]);
  clearPendingTarget();
  lastElevations = null;
  userPickedPoint = false;
  autoJumpNextRisePending = true;
  if (!hasPhotographer) {
    const nr = findNextMoonriseFromNow(subjectLat, subjectLon);
    document.getElementById('inDate').value = nr.dateStr;
    document.getElementById('inTimeSlider').value = Math.min(1439, nr.mins);
    document.getElementById('inTime').value = fmtTime(nr.mins);
  }
  updateTargetLabelUI();
  syncAutoMoonFromInputs();
  recalculateLine(fitBounds !== false);
  showToast(targetName ? ('🎯 ' + tr('Artefacto: ', 'Subject: ') + targetName) : tr('🎯 Artefacto fijado', '🎯 Subject set'));
}

function applyFixedPhotographer(lat, lon, label, fitBounds) {
  hasPhotographer = true;
  photoLat = lat;
  photoLon = lon;
  photoName = (label || '').trim();
  photoElevM = null;
  autoJumpNextRisePending = true;
  if (!photoMarker) {
    photoMarker = L.marker([photoLat, photoLon], { icon: photoIcon, zIndexOffset: 1050 }).addTo(map);
  } else {
    photoMarker.setLatLng([photoLat, photoLon]);
  }
  clearPendingTarget();
  updateTargetLabelUI();
  recalculateLine(fitBounds !== false);
  showToast(photoName ? ('📷 ' + tr('Fotógrafo: ', 'Photographer: ') + photoName) : tr('📷 Fotógrafo fijado', '📷 Photographer set'));
}

function clearPhotographerPin() {
  hasPhotographer = false;
  photoLat = null;
  photoLon = null;
  photoName = '';
  photoElevM = null;
  autoJumpNextRisePending = true;
  if (photoMarker) { map.removeLayer(photoMarker); photoMarker = null; }
  if (photoSightPolyline) { map.removeLayer(photoSightPolyline); photoSightPolyline = null; }
  if (photoSightLabel) { map.removeLayer(photoSightLabel); photoSightLabel = null; }
  updateTargetLabelUI();
  recalculateLine(false);
  showToast(tr('📷 Fotógrafo eliminado', '📷 Photographer cleared'));
}

function confirmPendingAs(role) {
  if (pendingLat === null || pendingLon === null) return;
  if (role === 'photographer') {
    applyFixedPhotographer(pendingLat, pendingLon, pendingLabel, true);
  } else {
    applyFixedTarget(pendingLat, pendingLon, pendingLabel, true);
  }
}

// Al pinchar en el mapa se coloca el marcador provisional y el usuario elige Artefacto o Fotógrafo
map.on('click', (e) => {
  closeSearchBox();
  showPendingTarget(e.latlng.lat, e.latlng.lng, '');
});

// =========================================================================
// BUSCADOR DE LUGARES, MONUMENTOS Y CALLES (Nominatim OSM + respaldo Photon)
// =========================================================================
function toggleSearchBox() {
  const box = document.getElementById('searchBoxWrap');
  const btn = document.getElementById('btnSearchToggle');
  const opening = !box.classList.contains('open');
  box.classList.toggle('open', opening);
  btn.classList.toggle('search-active', opening);
  if (opening) {
    setTimeout(() => document.getElementById('inSearchPlace').focus(), 60);
  }
}

function closeSearchBox() {
  const box = document.getElementById('searchBoxWrap');
  const btn = document.getElementById('btnSearchToggle');
  if (box) box.classList.remove('open');
  if (btn) btn.classList.remove('search-active');
}

async function runPlaceSearch() {
  const input = document.getElementById('inSearchPlace');
  const resBox = document.getElementById('searchResults');
  const q = (input.value || '').trim();
  if (q.length < 2) {
    resBox.innerHTML = '<div class="search-status-msg">' + tr('Escribe al menos 2 letras...', 'Type at least 2 characters...') + '</div>';
    return;
  }
  resBox.innerHTML = '<div class="search-status-msg">🔍 ' + tr('Buscando...', 'Searching...') + '</div>';
  let items = [];

  try {
    const lang = IS_EN ? 'en' : 'es';
    const nomUrl = 'https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6&addressdetails=1&accept-language=' + lang + '&q=' + encodeURIComponent(q);
    const resp = await fetch(nomUrl);
    if (resp.ok) {
      const data = await resp.json();
      if (Array.isArray(data)) {
        items = data.map(r => {
          const parts = (r.display_name || '').split(',').map(s => s.trim()).filter(Boolean);
          const name = (r.name && r.name.trim()) ? r.name.trim() : (parts[0] || q);
          const sub = parts.slice(1, 4).join(', ');
          return { name, sub, lat: parseFloat(r.lat), lon: parseFloat(r.lon) };
        }).filter(it => !isNaN(it.lat) && !isNaN(it.lon));
      }
    }
  } catch (_e) {}

  if (!items.length) {
    try {
      const phUrl = 'https://photon.komoot.io/api/?q=' + encodeURIComponent(q) + '&limit=6';
      const resp = await fetch(phUrl);
      if (resp.ok) {
        const data = await resp.json();
        const feats = Array.isArray(data.features) ? data.features : [];
        items = feats.map(f => {
          const p = f.properties || {};
          const coords = (f.geometry && f.geometry.coordinates) || [];
          const name = p.name || p.street || p.city || q;
          const subParts = [p.street, p.city || p.town || p.village, p.state, p.country].filter(Boolean);
          const sub = subParts.filter((v, i, a) => v !== name && a.indexOf(v) === i).slice(0, 3).join(', ');
          return { name, sub, lat: parseFloat(coords[1]), lon: parseFloat(coords[0]) };
        }).filter(it => !isNaN(it.lat) && !isNaN(it.lon));
      }
    } catch (_e) {}
  }

  lastSearchResults = items;
  if (!items.length) {
    resBox.innerHTML = '<div class="search-status-msg">' + tr('No se encontraron lugares para "', 'No places found for "') + escapeHtml(q) + '"</div>';
    return;
  }

  resBox.innerHTML = items.map((it, idx) =>
    '<div class="search-res-item">' +
      '<div class="search-res-main" onclick="previewSearchResult(' + idx + ')">' +
        '<div class="search-res-name">' + escapeHtml(it.name) + '</div>' +
        '<div class="search-res-sub">' + escapeHtml(it.sub || (it.lat.toFixed(4) + ', ' + it.lon.toFixed(4))) + '</div>' +
      '</div>' +
      '<button class="search-res-fix" style="background:#DC2626;" onclick="fixSearchResult(' + idx + ',\'subject\')" title="' + tr('Artefacto', 'Subject') + '">🎯</button>' +
      '<button class="search-res-fix" style="background:#0284C7;" onclick="fixSearchResult(' + idx + ',\'photographer\')" title="' + tr('Fotógrafo', 'Photographer') + '">📷</button>' +
    '</div>'
  ).join('');
}

function previewSearchResult(idx) {
  const it = lastSearchResults[idx];
  if (!it) return;
  closeSearchBox();
  map.setView([it.lat, it.lon], 16, { animate: true });
  showPendingTarget(it.lat, it.lon, it.name);
}

function fixSearchResult(idx, role) {
  const it = lastSearchResults[idx];
  if (!it) return;
  closeSearchBox();
  if (role === 'photographer') {
    applyFixedPhotographer(it.lat, it.lon, it.name, true);
  } else {
    applyFixedTarget(it.lat, it.lon, it.name, true);
  }
}

// =========================================================================
// GUARDAR Y CARGAR CONFIGURACIONES / PLANES
// =========================================================================
function readSavedPlans() {
  try {
    let raw = null;
    if (window.AndroidPlanner && window.AndroidPlanner.getSavedPlans) {
      raw = window.AndroidPlanner.getSavedPlans();
    } else {
      raw = localStorage.getItem(PLANS_LS_KEY);
    }
    const arr = raw ? JSON.parse(raw) : [];
    return Array.isArray(arr) ? arr : [];
  } catch (_e) {
    return [];
  }
}

function writeSavedPlans(plans) {
  const raw = JSON.stringify(plans);
  try {
    if (window.AndroidPlanner && window.AndroidPlanner.setSavedPlans) {
      window.AndroidPlanner.setSavedPlans(raw);
    }
  } catch (_e) {}
  try { localStorage.setItem(PLANS_LS_KEY, raw); } catch (_e) {}
  updateTargetLabelUI();
}

function openSavedPlansModal(focusNameInput) {
  const dateStr = document.getElementById('inDate').value || '$initialDateIso';
  const timeStr = document.getElementById('inTime').value || '21:00';
  const zoomX = getClampedZoom();
  const elevTxt = (lastElevations && lastElevations.length > 0) ? (' · ⛰️ ' + Math.round(lastElevations[0]) + ' m') : '';
  const defaultName = (targetName ? (targetName + ' · ') : tr('Luna ', 'Moon ')) + dateStr + ' ' + timeStr;
  document.getElementById('inPlanName').value = defaultName;
  document.getElementById('savePlanSummary').textContent =
    '🎯 ' + (targetName || (subjectLat.toFixed(4) + ', ' + subjectLon.toFixed(4))) +
    (hasPhotographer ? (' · 📷 ' + (photoName || (photoLat.toFixed(4) + ', ' + photoLon.toFixed(4)))) : '') +
    ' · 📅 ' + dateStr + ' ' + timeStr +
    ' · 🔭 ' + zoomX + 'x' + elevTxt;
  renderSavedPlansList();
  document.getElementById('savedPlansModal').classList.add('open');
  if (focusNameInput) {
    setTimeout(() => {
      const inp = document.getElementById('inPlanName');
      inp.focus();
      inp.select();
    }, 60);
  }
}

function closeSavedPlansModal() {
  document.getElementById('savedPlansModal').classList.remove('open');
}

function saveCurrentPlan() {
  const nameInp = document.getElementById('inPlanName');
  const dateStr = document.getElementById('inDate').value || '$initialDateIso';
  const timeStr = document.getElementById('inTime').value || '21:00';
  const timeMins = parseInt(document.getElementById('inTimeSlider').value, 10) || 0;
  const zoomX = getClampedZoom();
  const selPt = currentPoints[selectedIdx];
  const name = (nameInp.value || '').trim() || ((targetName ? targetName + ' · ' : tr('Luna ', 'Moon ')) + dateStr + ' ' + timeStr);

  const plan = {
    id: String(Date.now()),
    name,
    targetName,
    subjectLat,
    subjectLon,
    hasPhotographer,
    photoLat: hasPhotographer ? photoLat : null,
    photoLon: hasPhotographer ? photoLon : null,
    photoName: hasPhotographer ? photoName : '',
    dateStr,
    timeStr,
    timeMins,
    zoomX,
    selectedDist: selPt ? selPt.dist : 1000,
    isSatellite,
    moonAz: Number(currentMoonAz.toFixed(1)),
    moonAlt: Number(currentMoonAlt.toFixed(1)),
    moonIllum: currentMoonIllum,
    savedAt: new Date().toISOString()
  };

  const plans = readSavedPlans();
  plans.unshift(plan);
  if (plans.length > 40) plans.length = 40;
  writeSavedPlans(plans);
  renderSavedPlansList();
  showToast('💾 ' + tr('Configuración guardada', 'Plan saved'));
}

function renderSavedPlansList() {
  const listEl = document.getElementById('savedPlansList');
  const plans = readSavedPlans();
  if (!plans.length) {
    listEl.innerHTML = '<div style="font-size:11.5px;color:$textMuted;padding:8px 2px;">' +
      tr('Aún no has guardado ninguna configuración. Fija un artefacto (y opcionalmente fotógrafo), ajusta la hora y pulsa Guardar.',
         'No saved plans yet. Set a subject (and optional photographer), pick date/time and tap Save.') +
      '</div>';
    return;
  }
  listEl.innerHTML = plans.map(pl => {
    const placeLine = pl.targetName
      ? ('🎯 ' + escapeHtml(pl.targetName) + ' (' + Number(pl.subjectLat).toFixed(4) + ', ' + Number(pl.subjectLon).toFixed(4) + ')')
      : ('🎯 ' + Number(pl.subjectLat).toFixed(5) + ', ' + Number(pl.subjectLon).toFixed(5));
    const photoLine = (pl.hasPhotographer && pl.photoLat != null && pl.photoLon != null)
      ? ('<br/>📷 ' + (pl.photoName ? escapeHtml(pl.photoName) + ' (' : '') + Number(pl.photoLat).toFixed(4) + ', ' + Number(pl.photoLon).toFixed(4) + (pl.photoName ? ')' : ''))
      : '';
    const distTxt = pl.selectedDist >= 1000 ? (pl.selectedDist / 1000) + ' km' : (pl.selectedDist || 1000) + ' m';
    return '<div class="saved-plan-item">' +
      '<div class="saved-plan-top">' +
        '<div class="saved-plan-name">' + escapeHtml(pl.name) + '</div>' +
      '</div>' +
      '<div class="saved-plan-meta">' +
        '📅 ' + escapeHtml(pl.dateStr) + ' · 🕒 ' + escapeHtml(pl.timeStr) +
        ' · 🌙 ' + (pl.moonIllum != null ? pl.moonIllum + '%' : '') +
        (pl.moonAz != null ? (' · Az ' + pl.moonAz + '° / ' + pl.moonAlt + '°') : '') + '<br/>' +
        placeLine + photoLine + '<br/>' +
        '🔭 ' + pl.zoomX + 'x · 📍 ' + distTxt +
      '</div>' +
      '<div class="saved-plan-actions">' +
        '<button class="btn-load-plan" onclick="loadSavedPlan(\'' + escapeHtml(pl.id) + '\')">📂 ' + tr('Cargar', 'Load') + '</button>' +
        '<button class="btn-del-plan" onclick="deleteSavedPlan(\'' + escapeHtml(pl.id) + '\')">🗑️</button>' +
      '</div>' +
    '</div>';
  }).join('');
}

function loadSavedPlan(planId) {
  const plans = readSavedPlans();
  const pl = plans.find(x => String(x.id) === String(planId));
  if (!pl) return;

  clearPendingTarget();
  closeSearchBox();
  autoJumpNextRisePending = false;
  subjectLat = Number(pl.subjectLat) || ORIGIN_LAT;
  subjectLon = Number(pl.subjectLon) || ORIGIN_LON;
  targetName = pl.targetName || '';
  subjectMarker.setLatLng([subjectLat, subjectLon]);

  if (pl.hasPhotographer && pl.photoLat != null && pl.photoLon != null) {
    hasPhotographer = true;
    photoLat = Number(pl.photoLat);
    photoLon = Number(pl.photoLon);
    photoName = pl.photoName || '';
    photoElevM = null;
    if (!photoMarker) {
      photoMarker = L.marker([photoLat, photoLon], { icon: photoIcon, zIndexOffset: 1050 }).addTo(map);
    } else {
      photoMarker.setLatLng([photoLat, photoLon]);
    }
  } else {
    hasPhotographer = false;
    photoLat = null;
    photoLon = null;
    photoName = '';
    photoElevM = null;
    if (photoMarker) { map.removeLayer(photoMarker); photoMarker = null; }
    if (photoSightPolyline) { map.removeLayer(photoSightPolyline); photoSightPolyline = null; }
    if (photoSightLabel) { map.removeLayer(photoSightLabel); photoSightLabel = null; }
  }

  if (pl.dateStr) document.getElementById('inDate').value = pl.dateStr;
  const mins = typeof pl.timeMins === 'number' ? pl.timeMins : (function() {
    const parts = (pl.timeStr || '21:00').split(':').map(Number);
    return (parts[0] || 0) * 60 + (parts[1] || 0);
  })();
  const clampedMins = Math.max(0, Math.min(1439, mins));
  document.getElementById('inTimeSlider').value = clampedMins;
  document.getElementById('inTime').value = pl.timeStr || fmtTime(clampedMins);

  const z = Math.max(1, Math.min(120, Number(pl.zoomX) || 5));
  document.getElementById('inZoom').value = z;
  savePrefsNative();
  highlightZoomPills();

  if (typeof pl.isSatellite === 'boolean') {
    setBaseLayerMode(pl.isSatellite);
  }

  const distIdx = DISTANCES.indexOf(Number(pl.selectedDist));
  if (distIdx >= 0) {
    selectedIdx = distIdx;
    userPickedPoint = true;
  } else {
    userPickedPoint = false;
  }

  lastElevations = null;
  updateTargetLabelUI();
  syncAutoMoonFromInputs();
  recalculateLine(true);
  closeSavedPlansModal();
  closeConfigSheet();
  showToast('📂 ' + tr('Plan cargado: ', 'Loaded: ') + pl.name);
}

function deleteSavedPlan(planId) {
  const plans = readSavedPlans().filter(x => String(x.id) !== String(planId));
  writeSavedPlans(plans);
  renderSavedPlansList();
}

map.on('zoomend moveend', updatePointLabelsVisibility);

let shootingPolyline = null;
let moonRayPolyline = null;
let moonRayMarker = null;
let pointMarkers = [];

function syncAutoMoonFromInputs() {
  const dateStr = document.getElementById('inDate').value || '$initialDateIso';
  const tVal = document.getElementById('inTime').value || '';
  let mins = parseInt(document.getElementById('inTimeSlider').value, 10) || 0;
  if (/^\d{1,2}:\d{2}/.test(tVal)) {
    const p = tVal.split(':').map(Number);
    if (!isNaN(p[0]) && !isNaN(p[1])) mins = Math.max(0, Math.min(1439, p[0] * 60 + p[1]));
  }
  const epoch = localDateTimeToEpochSec(dateStr, mins);
  const obsLat = hasPhotographer && photoLat !== null ? photoLat : subjectLat;
  const obsLon = hasPhotographer && photoLon !== null ? photoLon : subjectLon;
  const pos = getMoonAltAz(epoch, obsLat, obsLon);
  const ph = getMoonPhaseInfo(epoch);
  currentMoonAz = ((pos.az % 360) + 360) % 360;
  currentMoonAlt = pos.alt;
  currentMoonIllum = ph.illum;
  currentMoonPhaseName = ph.name;
  document.getElementById('inAz').value = currentMoonAz.toFixed(1) + '° ' + azToCardinal(currentMoonAz);
  document.getElementById('inAlt').value = currentMoonAlt.toFixed(1) + '°';
  document.getElementById('moonPhasePill').textContent = ph.emoji + ' ' + ph.illum + '%';
  const hudSlider = document.getElementById('hudTimeSlider');
  const hudVal = document.getElementById('hudTimeVal');
  if (hudSlider) hudSlider.value = Math.max(0, Math.min(1439, Math.round(mins)));
  if (hudVal) hudVal.textContent = fmtTime(mins);
}

function applyPreset(kind) {
  autoJumpNextRisePending = false;
  const now = new Date();
  let dateStr = document.getElementById('inDate').value || '$initialDateIso';
  let mins = now.getHours() * 60 + now.getMinutes();

  if (kind === 'now') {
    dateStr = toLocalDateStr(now);
    document.getElementById('inDate').value = dateStr;
  } else {
    const ev = findMoonEventsForDate(dateStr, subjectLat, subjectLon);
    if (kind === 'rise' && ev.riseMins >= 0) {
      mins = Math.min(1439, ev.riseMins + 10);
    } else if (kind === 'set' && ev.setMins >= 0) {
      mins = Math.max(0, ev.setMins - 10);
    }
  }
  const clamped = Math.max(0, Math.min(1439, Math.round(mins)));
  document.getElementById('inTimeSlider').value = clamped;
  document.getElementById('inTime').value = fmtTime(clamped);
  syncAutoMoonFromInputs();
  userPickedPoint = false;
  recalculateLine(false);
}

function savePrefsNative() {
  const z = getClampedZoom();
  if (window.AndroidPlanner && window.AndroidPlanner.savePrefs) {
    try { window.AndroidPlanner.savePrefs(z, 0); } catch (_e) {}
  }
}

// =========================================================================
// CÁLCULO DE ALINEACIÓN DUAL (📷 FOTÓGRAFO → 🎯 ARTEFACTO) CON RELIEVE REAL
// =========================================================================
function evaluatePhotographerAlignment() {
  if (!hasPhotographer || photoLat === null || photoLon === null) return null;
  const db = distanceAndBearing(photoLat, photoLon, subjectLat, subjectLon);
  const distM = Math.max(1, db.distM);
  const bearingDeg = db.bearingDeg;
  const azDiff = norm180(currentMoonAz - bearingDeg);
  const absAzDiff = Math.abs(azDiff);
  const hasElev = (photoElevM !== null && lastElevations && lastElevations.length >= DISTANCES.length + 1);
  const hSubj = hasElev ? lastElevations[0] : 0;
  const hPhoto = hasElev ? photoElevM : 0;
  const curvDrop = 0.87 * (distM * distM) / (2 * EARTH_R);
  const alphaTerrain = Math.atan((hSubj - curvDrop - (hPhoto + 1.6)) / distM) * 180.0 / Math.PI;

  // Margen de anticipación sobre el relieve del punto: -0.35° (empieza a asomar) a +0.85° (tras la cima)
  const altLow = alphaTerrain - 0.35;
  const altHigh = alphaTerrain + 0.85;
  const altGap = currentMoonAlt < alphaTerrain ? (alphaTerrain - currentMoonAlt) : (currentMoonAlt > altHigh ? (currentMoonAlt - altHigh) : 0);

  let status = 'off';
  let verdict = '';
  if (currentMoonAlt < -0.5) {
    status = 'off';
    verdict = tr('La Luna está bajo el horizonte a esta hora. Pulsa "⚡ Ir" o "🔍 Fechas" para ver cuándo sale tras el artefacto.',
                 'Moon is below the horizon now. Tap "⚡ Go" or "🔍 Dates" to jump to the next rise behind the subject.');
  } else if (absAzDiff <= 0.8 && currentMoonAlt >= altLow && currentMoonAlt <= altHigh) {
    status = 'optimal';
    verdict = tr('¡ALINEACIÓN EXACTA! La Luna asoma justo por detrás del relieve del artefacto desde el fotógrafo.',
                 'EXACT ALIGNMENT! The Moon rises right behind the subject terrain from the photographer spot.');
  } else if (absAzDiff <= 2.5 && altGap <= 1.8) {
    status = 'close';
    verdict = tr('Muy cerca de alinear (ΔAz ' + (azDiff >= 0 ? '+' : '') + azDiff.toFixed(1) + '°, ΔAlt ' + altGap.toFixed(1) + '°). Ajusta unos minutos.',
                 'Close alignment (ΔAz ' + (azDiff >= 0 ? '+' : '') + azDiff.toFixed(1) + '°, ΔAlt ' + altGap.toFixed(1) + '°). Tweak a few minutes.');
  } else {
    status = 'off';
    verdict = tr('Desalineado ahora (ΔAz ' + (azDiff >= 0 ? '+' : '') + azDiff.toFixed(1) + '°). Pulsa "⚡ Ir" o "🔍 Fechas" para ver la próxima salida tras el artefacto.',
                 'Off-axis right now (ΔAz ' + (azDiff >= 0 ? '+' : '') + azDiff.toFixed(1) + '°). Tap "⚡ Go" or "🔍 Dates" to scan the next 60 days.');
  }
  const opt = computeOptics(distM, getClampedZoom());
  return { distM, bearingDeg, azDiff, absAzDiff, alphaTerrain, alphaBase: alphaTerrain, alphaTop: alphaTerrain, altGap, status, verdict, hSubj, hPhoto, hasElev, opt };
}

function renderDualPinCard() {
  const card = document.getElementById('dualPinCard');
  if (!card) return;
  const dual = evaluatePhotographerAlignment();
  if (!dual) {
    card.style.display = 'none';
    return;
  }
  card.style.display = 'block';
  const zoomX = getClampedZoom();
  const badgeText = dual.status === 'optimal'
    ? tr('🟢 ¡ALINEADO!', '🟢 ALIGNED!')
    : (dual.status === 'close' ? tr('🟡 Cercano', '🟡 Close') : tr('⚪ Sin alinear', '⚪ Off-axis'));
  const elevTxt = dual.hasElev
    ? Math.round(dual.hPhoto) + ' m → ' + Math.round(dual.hSubj) + ' m'
    : tr('Terreno plano', 'Flat ground');

  card.innerHTML =
    '<div class="detail-head">' +
      '<div class="detail-title">📷 ' + tr('Fotógrafo → 🎯 Artefacto', 'Photographer → 🎯 Subject') + '</div>' +
      '<span class="fit-badge fit-' + dual.status + '">' + badgeText + '</span>' +
    '</div>' +
    '<div class="verdict-note">' + dual.verdict + '</div>' +
    '<div class="detail-grid">' +
      '<div class="metric-box">' +
        '<div class="metric-lbl">' + tr('Distancia y Rumbo', 'Distance & Bearing') + '</div>' +
        '<div class="metric-val">' + fmtDist(dual.distM) + ' · ' + dual.bearingDeg.toFixed(1) + '° ' + azToCardinal(dual.bearingDeg) + '</div>' +
        '<div class="metric-sub">🌙 Az ' + currentMoonAz.toFixed(1) + '° (Δ ' + (dual.azDiff >= 0 ? '+' : '') + dual.azDiff.toFixed(1) + '°)</div>' +
      '</div>' +
      '<div class="metric-box">' +
        '<div class="metric-lbl">' + tr('Relieve vs Luna', 'Terrain vs Moon') + '</div>' +
        '<div class="metric-val">' + dual.alphaTerrain.toFixed(1) + '° · 🌙 ' + currentMoonAlt.toFixed(1) + '°</div>' +
        '<div class="metric-sub">⛰️ ' + elevTxt + '</div>' +
      '</div>' +
    '</div>' +
    '<div style="font-size:11px;color:$textMuted;margin-bottom:8px;">🌕 ' +
      tr('Tamaño aparente tras el artefacto (' + zoomX + 'x): ', 'Apparent size behind subject (' + zoomX + 'x): ') +
      '<b>~' + dual.opt.moonApparentM.toFixed(1) + ' m</b> (' + dual.opt.moonPctFrame.toFixed(1) + '% ' + tr('encuadre', 'frame') + ')' +
    '</div>' +
    '<div class="action-btns-row">' +
      '<button class="pdf-btn" onclick="openAlignFinderModal()">🔍 ' + tr('Buscar fechas (60d)', 'Find dates (60d)') + '</button>' +
      '<button class="gmaps-btn" onclick="openPhotographerInGoogleMaps()">📍 ' + tr('Ir al fotógrafo', 'Go to spot') + '</button>' +
    '</div>' +
    '<button class="chip-btn" style="width:100%;margin-top:7px;text-align:center;" onclick="clearPhotographerPin()">✕ ' +
      tr('Quitar punto de fotógrafo', 'Clear photographer pin') +
    '</button>';
}

function openPhotographerInGoogleMaps() {
  if (!hasPhotographer || photoLat === null || photoLon === null) return;
  const lbl = photoName || tr('Fotógrafo Luna', 'Moon Photographer');
  if (window.AndroidPlanner && window.AndroidPlanner.openGoogleMaps) {
    window.AndroidPlanner.openGoogleMaps(photoLat, photoLon, lbl);
  } else {
    window.open('https://www.google.com/maps/search/?api=1&query=' + photoLat.toFixed(6) + ',' + photoLon.toFixed(6), '_blank');
  }
}

function updateBottomHud() {
  const statusEl = document.getElementById('hudStatusText');
  const findBtn = document.getElementById('btnHudFindAlign');
  const clearBtn = document.getElementById('btnHudClearPhoto');
  if (!statusEl) return;

  const dual = evaluatePhotographerAlignment();
  if (dual) {
    if (findBtn) findBtn.style.display = 'inline-block';
    if (clearBtn) clearBtn.style.display = 'inline-block';
    const dot = dual.status === 'optimal' ? '🟢' : (dual.status === 'close' ? '🟡' : '📷→🎯');
    const altTxt = currentMoonAlt < -0.5
      ? tr('Bajo horiz.', 'Below horiz.')
      : ('ΔAz ' + (dual.azDiff >= 0 ? '+' : '') + dual.azDiff.toFixed(1) + '° · 🌙 ' + currentMoonAlt.toFixed(1) + '°');
    statusEl.textContent = dot + ' ' + fmtDist(dual.distM) + ' · ' + altTxt;
  } else {
    if (findBtn) findBtn.style.display = 'none';
    if (clearBtn) clearBtn.style.display = 'none';
    const p = currentPoints[selectedIdx];
    const dot = p ? (p.fit.status === 'optimal' ? '🟢' : (p.fit.status === 'close' ? '🟡' : '⚪')) : '🌙';
    const dStr = p ? (' · ' + fmtDist(p.dist)) : '';
    statusEl.textContent = dot + ' 🌙 ' + currentMoonIllum + '% · Az ' + currentMoonAz.toFixed(0) + '° · Alt ' + currentMoonAlt.toFixed(1) + '°' + dStr;
  }
}

// =========================================================================
// PRÓXIMA SALIDA DE LA LUNA TRAS EL 🎯 ARTEFACTO (RELIEVE REAL + ANTICIPACIÓN)
// =========================================================================
function computeNextRiseBehindTarget() {
  const nowSec = Math.floor(Date.now() / 1000);
  const dual = evaluatePhotographerAlignment();

  if (dual && photoLat !== null && photoLon !== null) {
    // Modo dual (📷 Fotógrafo → 🎯 Artefacto): buscar el primer instante desde AHORA (hasta 60 días)
    const minAlt = Math.max(-0.35, dual.alphaTerrain - 0.35);
    const maxAlt = dual.alphaTerrain + 0.95;
    let found = null;
    const totalMins = 60 * 1440;
    for (let offM = 0; offM <= totalMins && !found; offM += 10) {
      const tSec = nowSec + offM * 60;
      const pos = getMoonAltAz(tSec, photoLat, photoLon);
      if (pos.alt < minAlt - 2.0 || pos.alt > maxAlt + 3.0) continue;
      if (Math.abs(norm180(pos.az - dual.bearingDeg)) <= 3.5) {
        let bestLocal = null;
        const startM = Math.max(0, offM - 10);
        const endM = Math.min(totalMins, offM + 10);
        for (let rm = startM; rm <= endM; rm += 1) {
          const rSec = nowSec + rm * 60;
          const rPos = getMoonAltAz(rSec, photoLat, photoLon);
          const rDiff = norm180(rPos.az - dual.bearingDeg);
          if (Math.abs(rDiff) <= 1.2 && rPos.alt >= minAlt && rPos.alt <= maxAlt) {
            const altErr = Math.abs(rPos.alt - dual.alphaTerrain);
            const score = Math.abs(rDiff) * 2.0 + altErr;
            if (!bestLocal || score < bestLocal.score) {
              const dt = new Date(rSec * 1000);
              const ph = getMoonPhaseInfo(rSec);
              const posAfter = getMoonAltAz(rSec + 300, photoLat, photoLon);
              bestLocal = {
                mode: 'dual',
                dateStr: toLocalDateStr(dt),
                mins: dt.getHours() * 60 + dt.getMinutes(),
                az: rPos.az,
                alt: rPos.alt,
                illum: ph.illum,
                emoji: ph.emoji,
                rising: posAfter.alt >= rPos.alt,
                distM: dual.distM,
                alphaTerrain: dual.alphaTerrain,
                score
              };
            }
          }
        }
        if (bestLocal) found = bestLocal;
      }
    }
    nextRiseMatch = found;
    return found;
  }

  // Modo 1 pin (solo 🎯 Artefacto): usar el ángulo real de relieve del punto seleccionado (o el de menor ángulo ≥ 0)
  if (!currentPoints || !currentPoints.length) {
    nextRiseMatch = null;
    return null;
  }
  let refIdx = selectedIdx;
  if (!userPickedPoint) {
    let bestIdx = currentPoints.length - 1;
    let bestAlpha = 9999;
    currentPoints.forEach((p, idx) => {
      const a = p.fit ? p.fit.alphaTerrain : 0;
      const eff = Math.max(0, a);
      if (eff < bestAlpha || (Math.abs(eff - bestAlpha) < 0.05 && idx > bestIdx)) {
        bestAlpha = eff;
        bestIdx = idx;
      }
    });
    refIdx = bestIdx;
  }
  const refPt = currentPoints[refIdx] || currentPoints[0];
  const refAlpha = refPt.fit ? refPt.fit.alphaTerrain : 0;
  // Margen de anticipación (-0.25° sobre el relieve del punto; mínimo 0.1° sobre horizonte)
  const targetAlt = Math.max(0.1, refAlpha - 0.25);

  let foundSingle = null;
  let prevAlt = getMoonAltAz(nowSec, subjectLat, subjectLon).alt;
  const nowAfter = getMoonAltAz(nowSec + 300, subjectLat, subjectLon).alt;
  // Si justo ahora ya está asomando en la ventana óptima y subiendo
  if (nowAfter > prevAlt && prevAlt >= targetAlt - 0.2 && prevAlt <= targetAlt + 0.9) {
    const dtNow = new Date(nowSec * 1000);
    const phNow = getMoonPhaseInfo(nowSec);
    const posNow = getMoonAltAz(nowSec, subjectLat, subjectLon);
    foundSingle = {
      mode: 'single',
      dateStr: toLocalDateStr(dtNow),
      mins: dtNow.getHours() * 60 + dtNow.getMinutes(),
      az: posNow.az,
      alt: posNow.alt,
      illum: phNow.illum,
      emoji: phNow.emoji,
      rising: true,
      distM: refPt.dist,
      pointIdx: refIdx,
      alphaTerrain: refAlpha
    };
  } else {
    for (let offM = 5; offM <= 72 * 60 && !foundSingle; offM += 5) {
      const tSec = nowSec + offM * 60;
      const pos = getMoonAltAz(tSec, subjectLat, subjectLon);
      if (prevAlt < targetAlt && pos.alt >= targetAlt) {
        // Refinar al minuto exacto de cruce
        let exactM = offM;
        for (let rm = Math.max(1, offM - 5); rm <= offM; rm++) {
          if (getMoonAltAz(nowSec + rm * 60, subjectLat, subjectLon).alt >= targetAlt) {
            exactM = rm;
            break;
          }
        }
        const exactSec = nowSec + exactM * 60;
        const exactPos = getMoonAltAz(exactSec, subjectLat, subjectLon);
        const dt = new Date(exactSec * 1000);
        const ph = getMoonPhaseInfo(exactSec);
        foundSingle = {
          mode: 'single',
          dateStr: toLocalDateStr(dt),
          mins: dt.getHours() * 60 + dt.getMinutes(),
          az: exactPos.az,
          alt: exactPos.alt,
          illum: ph.illum,
          emoji: ph.emoji,
          rising: true,
          distM: refPt.dist,
          pointIdx: refIdx,
          alphaTerrain: refAlpha
        };
      }
      prevAlt = pos.alt;
    }
  }
  nextRiseMatch = foundSingle;
  return foundSingle;
}

function renderNextRiseHud() {
  const row = document.getElementById('hudNextRiseRow');
  const txt = document.getElementById('hudNextRiseText');
  const btn = document.getElementById('btnHudNextRiseGo');
  if (!row || !txt || !btn) return;

  if (nextRiseMatch) {
    row.style.display = 'flex';
    btn.style.display = 'inline-block';
    const dayLbl = formatDateShort(nextRiseMatch.dateStr);
    const tStr = fmtTime(nextRiseMatch.mins);
    const verb = nextRiseMatch.rising
      ? tr('Sale tras 🎯', 'Rises behind 🎯')
      : tr('Pasa tras 🎯', 'Behind 🎯');
    const distTag = nextRiseMatch.mode === 'single' ? (' (' + fmtDist(nextRiseMatch.distM) + ')') : '';
    txt.textContent = '🌙 ' + verb + ': ' + dayLbl + ' ' + tStr + distTag + ' · ' + nextRiseMatch.illum + '%';
  } else if (hasPhotographer) {
    const dual = evaluatePhotographerAlignment();
    row.style.display = 'flex';
    btn.style.display = 'none';
    const bStr = dual ? (dual.bearingDeg.toFixed(0) + '°') : '';
    txt.textContent = tr('⚠️ Sin paso lunar tras 🎯 en 60d (' + bStr + ')', '⚠️ No Moon pass behind 🎯 in 60d (' + bStr + ')');
  } else {
    row.style.display = 'none';
  }
}

function jumpToNextRiseMatch() {
  if (!nextRiseMatch) return;
  autoJumpNextRisePending = false;
  document.getElementById('inDate').value = nextRiseMatch.dateStr;
  const clamped = Math.max(0, Math.min(1439, nextRiseMatch.mins));
  document.getElementById('inTimeSlider').value = clamped;
  document.getElementById('inTime').value = fmtTime(clamped);
  if (nextRiseMatch.mode === 'single' && typeof nextRiseMatch.pointIdx === 'number' && !userPickedPoint) {
    selectedIdx = nextRiseMatch.pointIdx;
  }
  syncAutoMoonFromInputs();
  recalculateLine(true);
  showToast('🌙 ' + formatDateShort(nextRiseMatch.dateStr) + ' ' + fmtTime(clamped));
}

// =========================================================================
// BUSCADOR DE ALINEACIONES (60 DÍAS) ENTRE 📷 FOTÓGRAFO Y 🎯 ARTEFACTO
// =========================================================================
function openAlignFinderModal() {
  const dual = evaluatePhotographerAlignment();
  if (!dual) {
    showToast(tr('Primero fija un 📷 Fotógrafo tocando el mapa', 'First set a 📷 Photographer by tapping the map'));
    return;
  }
  const summaryEl = document.getElementById('alignFinderSummary');
  const listEl = document.getElementById('alignFinderList');
  summaryEl.textContent = '📷→🎯 ' + fmtDist(dual.distM) + ' · ' + tr('Rumbo ', 'Bearing ') +
    dual.bearingDeg.toFixed(1) + '° ' + azToCardinal(dual.bearingDeg) +
    ' · ' + tr('Relieve ', 'Terrain ') + dual.alphaTerrain.toFixed(1) + '°';
  listEl.innerHTML = '<div style="font-size:12px;color:$textMuted;padding:8px 0;">🔍 ' +
    tr('Buscando alineaciones en los próximos 60 días...', 'Scanning alignments over the next 60 days...') + '</div>';
  document.getElementById('alignFinderModal').classList.add('open');

  setTimeout(() => {
    const matches = findUpcomingAlignments(dual, 60);
    if (!matches.length) {
      listEl.innerHTML = '<div style="font-size:12px;color:$textMuted;padding:10px 4px;line-height:1.45;">' +
        tr('No se han encontrado alineaciones exactas en los próximos 60 días para este rumbo (' + dual.bearingDeg.toFixed(0) + '°). La Luna solo pasa por ciertos rangos de azimut (Este/Oeste ±35° aprox.). Prueba recolocar al fotógrafo.',
           'No exact alignments found in the next 60 days for this bearing (' + dual.bearingDeg.toFixed(0) + '°). The Moon only rises/sets within certain azimuth bands. Try repositioning the photographer.') +
        '</div>';
      return;
    }
    listEl.innerHTML = matches.map(m =>
      '<div class="align-item">' +
        '<div class="align-item-info">' +
          '<div class="align-item-title">' + m.emoji + ' ' + m.dateStr + ' · ' + fmtTime(m.mins) + ' (' + m.illum + '%)</div>' +
          '<div class="align-item-sub">🌙 Az ' + m.az.toFixed(1) + '° (Δ' + (m.azDiff >= 0 ? '+' : '') + m.azDiff.toFixed(1) + '°) · Alt ' + m.alt.toFixed(1) + '°</div>' +
        '</div>' +
        '<button class="align-go-btn" onclick="jumpToAlignment(\'' + m.dateStr + '\',' + m.mins + ')">⚡ ' + tr('Ir', 'Go') + '</button>' +
      '</div>'
    ).join('');
  }, 40);
}

function closeAlignFinderModal() {
  document.getElementById('alignFinderModal').classList.remove('open');
}

function findUpcomingAlignments(dual, daysAhead) {
  const results = [];
  const baseDateStr = document.getElementById('inDate').value || '$initialDateIso';
  const [by, bm, bd] = baseDateStr.split('-').map(Number);
  const startDt = new Date(by, bm - 1, bd, 0, 0, 0);
  const minAlt = Math.max(-0.35, dual.alphaTerrain - 0.55);
  const maxAlt = dual.alphaTerrain + 2.2;

  for (let dayOff = 0; dayOff < daysAhead && results.length < 20; dayOff++) {
    const dt = new Date(startDt.getTime() + dayOff * 86400000);
    const dStr = toLocalDateStr(dt);
    const dayEpoch0 = Math.floor(dt.getTime() / 1000);

    let bestForDay = null;
    for (let m = 0; m < 1440; m += 10) {
      const pos = getMoonAltAz(dayEpoch0 + m * 60, photoLat, photoLon);
      if (pos.alt < minAlt - 2.0 || pos.alt > maxAlt + 3.0) continue;
      const diff = norm180(pos.az - dual.bearingDeg);
      if (Math.abs(diff) <= 3.5) {
        for (let rm = Math.max(0, m - 10); rm <= Math.min(1439, m + 10); rm += 2) {
          const rPos = getMoonAltAz(dayEpoch0 + rm * 60, photoLat, photoLon);
          const rDiff = norm180(rPos.az - dual.bearingDeg);
          if (Math.abs(rDiff) <= 1.2 && rPos.alt >= minAlt && rPos.alt <= maxAlt) {
            const altErr = Math.abs(rPos.alt - dual.alphaTerrain);
            const score = Math.abs(rDiff) * 2.0 + altErr;
            if (!bestForDay || score < bestForDay.score) {
              const ph = getMoonPhaseInfo(dayEpoch0 + rm * 60);
              bestForDay = {
                dateStr: dStr,
                mins: rm,
                az: rPos.az,
                alt: rPos.alt,
                azDiff: rDiff,
                illum: ph.illum,
                emoji: ph.emoji,
                score
              };
            }
          }
        }
      }
    }
    if (bestForDay) results.push(bestForDay);
  }
  return results;
}

function jumpToAlignment(dateStr, mins) {
  autoJumpNextRisePending = false;
  document.getElementById('inDate').value = dateStr;
  const clamped = Math.max(0, Math.min(1439, Math.round(mins)));
  document.getElementById('inTimeSlider').value = clamped;
  document.getElementById('inTime').value = fmtTime(clamped);
  syncAutoMoonFromInputs();
  recalculateLine(true);
  closeAlignFinderModal();
  closeConfigSheet();
  showToast('⚡ ' + dateStr + ' ' + fmtTime(clamped));
}

// =========================================================================
// CÁLCULO DE LA LÍNEA 250 m – 2 km + ELEVACIÓN OPEN-METEO (SOLO RELIEVE REAL)
// =========================================================================
function evaluatePointFit(pt, moonAlt) {
  const hSubjTerrain = pt.subjElev;
  const hPtTerrain = pt.ptElev;
  const curvDrop = 0.87 * (pt.dist * pt.dist) / (2 * EARTH_R);
  const hCam = hPtTerrain + 1.6;
  const hBase = hSubjTerrain - curvDrop;
  const alphaTerrain = Math.atan((hBase - hCam) / pt.dist) * 180.0 / Math.PI;

  if (moonAlt < -0.5) {
    return {
      status: 'off',
      alphaTerrain,
      alphaBase: alphaTerrain,
      alphaTop: alphaTerrain,
      gapDeg: Math.abs(moonAlt - alphaTerrain),
      verdict: tr('La Luna está por debajo del horizonte a esa hora.', 'The Moon is below the horizon at this time.')
    };
  }

  // Margen de anticipación natural usando la cota real del punto (-0.35° a +0.85°)
  const lowBound = alphaTerrain - 0.35;
  const highBound = alphaTerrain + 0.85;

  if (moonAlt >= lowBound && moonAlt <= highBound) {
    return {
      status: 'optimal',
      alphaTerrain,
      alphaBase: alphaTerrain,
      alphaTop: alphaTerrain,
      gapDeg: 0,
      verdict: tr(
        '¡Punto óptimo! La Luna asoma justo por detrás de la cota del artefacto con margen de anticipación.',
        'Optimal spot! The Moon emerges right behind the subject terrain with advance margin.'
      )
    };
  }
  const diffAbove = moonAlt - highBound;
  const diffBelow = lowBound - moonAlt;
  const gapDeg = moonAlt > highBound ? diffAbove : diffBelow;

  if (gapDeg <= 1.8) {
    const dirTxt = moonAlt > highBound
      ? tr('unos ' + (moonAlt - alphaTerrain).toFixed(1) + '° sobre el relieve', 'about ' + (moonAlt - alphaTerrain).toFixed(1) + '° above the terrain')
      : tr('unos ' + (alphaTerrain - moonAlt).toFixed(1) + '° aún tras el relieve', 'about ' + (alphaTerrain - moonAlt).toFixed(1) + '° still behind terrain');
    return {
      status: 'close',
      alphaTerrain,
      alphaBase: alphaTerrain,
      alphaTop: alphaTerrain,
      gapDeg,
      verdict: tr(
        'Alineación cercana: la Luna quedará ' + dirTxt + ' del artefacto.',
        'Close alignment: the Moon will appear ' + dirTxt + ' of the subject.'
      )
    };
  }
  const farTxt = moonAlt > highBound
    ? tr('demasiado alta (+' + (moonAlt - alphaTerrain).toFixed(1) + '° sobre el relieve). Pulsa "⚡ Ir" o mueve la barra horaria.', 'too high (+' + (moonAlt - alphaTerrain).toFixed(1) + '° above terrain). Tap "⚡ Go" or adjust time.')
    : tr('aún oculta (-' + (alphaTerrain - moonAlt).toFixed(1) + '° tras el relieve). Pulsa "⚡ Ir" para ver cuándo sale.', 'still hidden (-' + (alphaTerrain - moonAlt).toFixed(1) + '° behind terrain). Tap "⚡ Go" for next rise.');
  return {
    status: 'off',
    alphaTerrain,
    alphaBase: alphaTerrain,
    alphaTop: alphaTerrain,
    gapDeg,
    verdict: tr('Luna ', 'Moon ') + farTxt
  };
}

function recalculateLine(fitMapBounds) {
  const moonAz = currentMoonAz;
  const safeAlt = currentMoonAlt;
  const backAz = (moonAz + 180.0) % 360.0;

  currentPoints = DISTANCES.map((dist, idx) => {
    const dest = destinationPoint(subjectLat, subjectLon, dist, backAz);
    const subjElev = (lastElevations && lastElevations.length === DISTANCES.length + 1) ? lastElevations[0] : 0;
    const ptElev = (lastElevations && lastElevations.length === DISTANCES.length + 1) ? lastElevations[idx + 1] : 0;
    const pt = { idx, dist, lat: dest.lat, lon: dest.lon, subjElev, ptElev, hasRealElev: !!lastElevations };
    pt.fit = evaluatePointFit(pt, safeAlt);
    return pt;
  });

  if (!userPickedPoint) {
    let bestIdx = 0;
    let bestScore = 99999;
    currentPoints.forEach((p, idx) => {
      const rank = p.fit.status === 'optimal' ? 0 : (p.fit.status === 'close' ? 100 : 1000);
      const score = rank + p.fit.gapDeg;
      if (score < bestScore) { bestScore = score; bestIdx = idx; }
    });
    selectedIdx = bestIdx;
  }

  drawMapOverlays(moonAz, fitMapBounds);
  renderDistStrip();
  renderDualPinCard();
  renderSelectedDetail();
  updateBottomHud();
  scheduleElevationFetch();
}

function drawMapOverlays(moonAz, fitMapBounds) {
  if (shootingPolyline) map.removeLayer(shootingPolyline);
  if (moonRayPolyline) map.removeLayer(moonRayPolyline);
  if (moonRayMarker) map.removeLayer(moonRayMarker);
  if (photoSightPolyline) { map.removeLayer(photoSightPolyline); photoSightPolyline = null; }
  if (photoSightLabel) { map.removeLayer(photoSightLabel); photoSightLabel = null; }
  pointMarkers.forEach(m => map.removeLayer(m));
  pointMarkers = [];

  const lineCoords = [[subjectLat, subjectLon], ...currentPoints.map(p => [p.lat, p.lon])];
  shootingPolyline = L.polyline(lineCoords, {
    color: '#38BDF8',
    weight: 3,
    dashArray: '7, 7',
    opacity: hasPhotographer ? 0.55 : 0.92
  }).addTo(map);

  const moonTip = destinationPoint(subjectLat, subjectLon, 450, moonAz);
  moonRayPolyline = L.polyline([[subjectLat, subjectLon], [moonTip.lat, moonTip.lon]], {
    color: '#FACC15',
    weight: 2.5,
    dashArray: '4, 6',
    opacity: 0.92
  }).addTo(map);

  moonRayMarker = L.marker([moonTip.lat, moonTip.lon], {
    interactive: false,
    icon: L.divIcon({
      className: '',
      html: '<div class="moon-ray-icon">🌙 ' + moonAz.toFixed(0) + '° ' + azToCardinal(moonAz) + '</div>',
      iconSize: [76, 20],
      iconAnchor: [38, 10]
    })
  }).addTo(map);

  // Línea de visión entre 📷 Fotógrafo y 🎯 Artefacto
  const dual = evaluatePhotographerAlignment();
  if (dual && photoLat !== null && photoLon !== null) {
    const sightColor = dual.status === 'optimal' ? '#22C55E' : (dual.status === 'close' ? '#F59E0B' : '#38BDF8');
    photoSightPolyline = L.polyline([[photoLat, photoLon], [subjectLat, subjectLon]], {
      color: sightColor,
      weight: 4,
      opacity: 0.95
    }).addTo(map);

    const midLat = (photoLat + subjectLat) / 2.0;
    const midLon = (photoLon + subjectLon) / 2.0;
    const badgeCls = dual.status === 'optimal' ? 'sight-label-icon aligned' : 'sight-label-icon';
    photoSightLabel = L.marker([midLat, midLon], {
      interactive: false,
      icon: L.divIcon({
        className: '',
        html: '<div class="' + badgeCls + '">📷→🎯 ' + fmtDist(dual.distM) + ' · ' + dual.bearingDeg.toFixed(0) + '°</div>',
        iconSize: [130, 22],
        iconAnchor: [65, 11]
      })
    }).addTo(map);
  }

  currentPoints.forEach((p, idx) => {
    const col = p.fit.status === 'optimal' ? '#16A34A' : (p.fit.status === 'close' ? '#D97706' : '#64748B');
    const isSel = idx === selectedIdx;
    const cm = L.circleMarker([p.lat, p.lon], {
      radius: isSel ? 9 : 6.5,
      color: isSel ? '#FFFFFF' : '#0F172A',
      weight: isSel ? 3 : 1.5,
      fillColor: col,
      fillOpacity: 0.95
    }).addTo(map);

    const lblText = p.dist >= 1000 ? (p.dist / 1000) + 'km' : p.dist + 'm';
    cm.bindTooltip(lblText, {
      permanent: true,
      direction: 'right',
      offset: [8, 0],
      className: 'pt-label'
    });

    cm.on('click', (ev) => {
      L.DomEvent.stopPropagation(ev);
      selectedIdx = idx;
      userPickedPoint = true;
      drawMapOverlays(moonAz, false);
      renderDistStrip();
      renderSelectedDetail();
      updateBottomHud();
      computeNextRiseBehindTarget();
      renderNextRiseHud();
    });
    pointMarkers.push(cm);
  });

  if (fitMapBounds) {
    const allCoords = hasPhotographer && photoLat !== null ? [...lineCoords, [photoLat, photoLon]] : lineCoords;
    const bounds = L.latLngBounds(allCoords);
    map.fitBounds(bounds, { padding: [36, 90], maxZoom: 16 });
  }
  updatePointLabelsVisibility();
}

function updatePointLabelsVisibility() {
  const container = map.getContainer();
  if (!container) return;
  if (!currentPoints || currentPoints.length < 2) {
    container.classList.add('hide-pt-labels');
    return;
  }
  const pt0 = map.latLngToContainerPoint([currentPoints[0].lat, currentPoints[0].lon]);
  const pt1 = map.latLngToContainerPoint([currentPoints[1].lat, currentPoints[1].lon]);
  const dx = Math.abs(pt1.x - pt0.x);
  const dy = Math.abs(pt1.y - pt0.y);
  const distPx = Math.hypot(dx, dy);
  const hasSpace = distPx >= 28 && (dx >= 50 || dy >= 20);
  container.classList.toggle('hide-pt-labels', !hasSpace);
}

function scheduleElevationFetch() {
  clearTimeout(elevFetchTimer);
  document.getElementById('lblElevStatus').textContent = tr('⛰️ Consultando relieve...', '⛰️ Fetching terrain...');
  elevFetchTimer = setTimeout(fetchRealElevations, 320);
}

async function fetchRealElevations() {
  const seq = ++elevFetchSeq;
  const includePhoto = hasPhotographer && photoLat !== null && photoLon !== null;
  const latList = [subjectLat, ...currentPoints.map(p => p.lat)];
  const lonList = [subjectLon, ...currentPoints.map(p => p.lon)];
  if (includePhoto) {
    latList.push(photoLat);
    lonList.push(photoLon);
  }
  const lats = latList.map(v => v.toFixed(5)).join(',');
  const lons = lonList.map(v => v.toFixed(5)).join(',');
  const expectedLen = DISTANCES.length + 1 + (includePhoto ? 1 : 0);
  try {
    const resp = await fetch('https://api.open-meteo.com/v1/elevation?latitude=' + lats + '&longitude=' + lons);
    if (!resp.ok) throw new Error('HTTP ' + resp.status);
    const json = await resp.json();
    if (seq !== elevFetchSeq) return;
    if (Array.isArray(json.elevation) && json.elevation.length === expectedLen) {
      lastElevations = json.elevation.slice(0, DISTANCES.length + 1).map(v => Number(v) || 0);
      if (includePhoto) {
        photoElevM = Number(json.elevation[DISTANCES.length + 1]) || 0;
      }
      document.getElementById('lblElevStatus').textContent = tr('⛰️ Relieve real (Open-Meteo)', '⛰️ Real terrain (Open-Meteo)');
      applyElevationsAndRedraw();
      return;
    }
    throw new Error('Bad format');
  } catch (_e) {
    if (seq !== elevFetchSeq) return;
    lastElevations = null;
    photoElevM = null;
    document.getElementById('lblElevStatus').textContent = tr('⚠️ Sin relieve (terreno plano)', '⚠️ No terrain (flat ground)');
    computeNextRiseBehindTarget();
    renderNextRiseHud();
    if (autoJumpNextRisePending) {
      autoJumpNextRisePending = false;
      if (nextRiseMatch) {
        const curDate = document.getElementById('inDate').value || '';
        const curMins = parseInt(document.getElementById('inTimeSlider').value, 10) || 0;
        if (curDate !== nextRiseMatch.dateStr || Math.abs(curMins - nextRiseMatch.mins) > 1) {
          jumpToNextRiseMatch();
        }
      }
    }
  }
}

function applyElevationsAndRedraw() {
  currentPoints.forEach((p, idx) => {
    p.subjElev = lastElevations[0];
    p.ptElev = lastElevations[idx + 1];
    p.hasRealElev = true;
    p.fit = evaluatePointFit(p, currentMoonAlt);
  });

  if (!userPickedPoint) {
    let bestIdx = 0;
    let bestScore = 99999;
    currentPoints.forEach((p, idx) => {
      const rank = p.fit.status === 'optimal' ? 0 : (p.fit.status === 'close' ? 100 : 1000);
      const score = rank + p.fit.gapDeg;
      if (score < bestScore) { bestScore = score; bestIdx = idx; }
    });
    selectedIdx = bestIdx;
  }

  drawMapOverlays(currentMoonAz, false);
  renderDistStrip();
  renderDualPinCard();
  renderSelectedDetail();
  updateBottomHud();

  computeNextRiseBehindTarget();
  renderNextRiseHud();

  if (autoJumpNextRisePending) {
    autoJumpNextRisePending = false;
    if (nextRiseMatch) {
      const curDate = document.getElementById('inDate').value || '';
      const curMins = parseInt(document.getElementById('inTimeSlider').value, 10) || 0;
      if (curDate !== nextRiseMatch.dateStr || Math.abs(curMins - nextRiseMatch.mins) > 1) {
        jumpToNextRiseMatch();
      }
    }
  }
}

function renderDistStrip() {
  const strip = document.getElementById('distStrip');
  strip.innerHTML = '';
  currentPoints.forEach((p, idx) => {
    const btn = document.createElement('button');
    btn.className = 'dist-pill' + (idx === selectedIdx ? ' selected' : '');
    const lbl = p.dist >= 1000 ? (p.dist / 1000).toFixed(p.dist % 1000 === 0 ? 0 : 2).replace(/0$/, '') + ' km' : p.dist + ' m';
    btn.innerHTML = '<span class="dot-ind dot-' + p.fit.status + '"></span><span>' + lbl + '</span>';
    btn.onclick = () => {
      selectedIdx = idx;
      userPickedPoint = true;
      drawMapOverlays(currentMoonAz, false);
      renderDistStrip();
      renderSelectedDetail();
      updateBottomHud();
      computeNextRiseBehindTarget();
      renderNextRiseHud();
      map.panTo([p.lat, p.lon], { animate: true });
    };
    strip.appendChild(btn);
  });
}

function computeOptics(dist, zoomX) {
  const eqFocalMm = Math.round(zoomX * 24);
  const fovHDeg = 2.0 * Math.atan(36.0 / (2.0 * eqFocalMm)) * 180.0 / Math.PI;
  const moonApparentM = 2.0 * dist * Math.tan((MOON_ANG_DIAM_DEG / 2.0) * Math.PI / 180.0);
  const sceneWidthM = 2.0 * dist * Math.tan((fovHDeg / 2.0) * Math.PI / 180.0);
  const moonPctFrame = Math.min(100, (MOON_ANG_DIAM_DEG / fovHDeg) * 100.0);
  return { eqFocalMm, fovHDeg, moonApparentM, sceneWidthM, moonPctFrame };
}

function renderSelectedDetail() {
  const p = currentPoints[selectedIdx];
  if (!p) return;
  const zoomX = getClampedZoom();
  const opt = computeOptics(p.dist, zoomX);
  const previewDiamPx = Math.max(5, Math.min(42, Math.round((opt.moonPctFrame / 100.0) * 58)));

  const distLabel = p.dist >= 1000
    ? (p.dist / 1000).toFixed(p.dist % 1000 === 0 ? 0 : 2).replace(/0$/, '') + ' km (' + p.dist + ' m)'
    : p.dist + ' m';

  const fitText = p.fit.status === 'optimal'
    ? tr('🟢 Óptimo', '🟢 Optimal')
    : (p.fit.status === 'close' ? tr('🟡 Cercano', '🟡 Close') : tr('⚪ Desalineado', '⚪ Off-angle'));

  const elevTxt = p.hasRealElev
    ? Math.round(p.ptElev) + ' m → ' + Math.round(p.subjElev) + ' m'
    : tr('Terreno plano', 'Flat ground');

  const coordsStr = p.lat.toFixed(5) + ', ' + p.lon.toFixed(5);
  const pinLabel = tr('Punto Luna ', 'Moon Spot ') + p.dist + 'm';

  document.getElementById('detailCard').innerHTML =
    '<div class="detail-head">' +
      '<div class="detail-title">📍 ' + distLabel + '</div>' +
      '<span class="fit-badge fit-' + p.fit.status + '">' + fitText + '</span>' +
    '</div>' +
    '<div class="verdict-note">' + p.fit.verdict + '</div>' +
    '<div class="detail-grid">' +
      '<div class="metric-box">' +
        '<div class="metric-lbl">' + tr('Relieve vs Luna', 'Terrain vs Moon') + '</div>' +
        '<div class="metric-val">' + p.fit.alphaTerrain.toFixed(1) + '° · 🌙 ' + currentMoonAlt.toFixed(1) + '°</div>' +
        '<div class="metric-sub">⛰️ ' + elevTxt + '</div>' +
      '</div>' +
      '<div class="metric-box">' +
        '<div class="metric-lbl">' + tr('Luna con Zoom ', 'Moon at Zoom ') + zoomX + 'x (≈' + opt.eqFocalMm + ' mm)</div>' +
        '<div class="metric-val">🌕 ~' + opt.moonApparentM.toFixed(1) + ' m ' + tr('detrás', 'behind') + '</div>' +
        '<div class="metric-sub">' + tr('Encuadre: ', 'Frame: ') + Math.round(opt.sceneWidthM) + ' m (' + opt.moonPctFrame.toFixed(1) + '%)</div>' +
      '</div>' +
    '</div>' +
    '<div class="frame-bar-wrap">' +
      '<div class="frame-bar-lbl">' +
        '<span>' + tr('Proporción de la Luna en el encuadre (' + zoomX + 'x)', 'Moon scale in frame (' + zoomX + 'x)') + '</span>' +
        '<span>' + opt.moonPctFrame.toFixed(1) + '% · Az ' + currentMoonAz.toFixed(1) + '°</span>' +
      '</div>' +
      '<div class="frame-preview"><div class="frame-moon-circle" style="width:' + previewDiamPx + 'px;height:' + previewDiamPx + 'px;"></div></div>' +
    '</div>' +
    '<div style="font-size:11px;color:$textMuted;text-align:center;margin-bottom:7px;">GPS: ' + coordsStr + '</div>' +
    '<div class="action-btns-row">' +
      '<button class="gmaps-btn" onclick="openSelectedInGoogleMaps(\'' + pinLabel.replace(/'/g, '') + '\')">📍 ' +
        tr('Google Maps', 'Google Maps') +
      '</button>' +
      '<button class="pdf-btn" onclick="triggerPdfExport()">📄 ' +
        tr('Exportar PDF', 'Export PDF') +
      '</button>' +
    '</div>';
}

function openSelectedInGoogleMaps(label) {
  const p = currentPoints[selectedIdx];
  if (!p) return;
  if (window.AndroidPlanner && window.AndroidPlanner.openGoogleMaps) {
    window.AndroidPlanner.openGoogleMaps(p.lat, p.lon, label);
  } else {
    window.open('https://www.google.com/maps/search/?api=1&query=' + p.lat.toFixed(6) + ',' + p.lon.toFixed(6), '_blank');
  }
}

function triggerPdfExport() {
  closeSearchBox();
  closeSavedPlansModal();
  closeAlignFinderModal();
  closeConfigSheet();
  const floating = document.getElementById('mapFloatingTop');
  const pendingBar = document.getElementById('pendingPinBar');
  const hud = document.getElementById('mapBottomHud');
  const zoomCtrl = document.querySelector('.leaflet-control-zoom');
  if (floating) floating.style.visibility = 'hidden';
  if (pendingBar) pendingBar.style.visibility = 'hidden';
  if (hud) hud.style.visibility = 'hidden';
  if (zoomCtrl) zoomCtrl.style.visibility = 'hidden';

  const zoomX = getClampedZoom();
  const optRef = computeOptics(1000, zoomX);
  const mapHeightRatio = 0.56;

  const payload = {
    mapHeightRatio,
    targetName,
    dateStr: document.getElementById('inDate').value || '$initialDateIso',
    timeStr: document.getElementById('inTime').value || '21:00',
    moonAz: currentMoonAz,
    moonAzCardinal: azToCardinal(currentMoonAz),
    moonAlt: currentMoonAlt,
    backAz: (currentMoonAz + 180.0) % 360.0,
    moonIllumPct: currentMoonIllum,
    moonPhaseName: currentMoonPhaseName,
    subjectLat,
    subjectLon,
    subjectElevM: (lastElevations && lastElevations.length > 0) ? lastElevations[0] : 0,
    hasRealElev: !!lastElevations,
    zoomX,
    eqFocalMm: optRef.eqFocalMm,
    fovHDeg: optRef.fovHDeg,
    selectedIdx,
    points: currentPoints.map(p => {
      const opt = computeOptics(p.dist, zoomX);
      return {
        dist: p.dist,
        lat: p.lat,
        lon: p.lon,
        ptElev: p.ptElev,
        status: p.fit.status,
        alphaBase: p.fit.alphaTerrain,
        alphaTop: p.fit.alphaTerrain,
        verdict: p.fit.verdict,
        moonApparentM: opt.moonApparentM,
        sceneWidthM: opt.sceneWidthM,
        moonPctFrame: opt.moonPctFrame
      };
    })
  };

  requestAnimationFrame(() => {
    requestAnimationFrame(() => {
      if (window.AndroidPlanner && window.AndroidPlanner.exportPdf) {
        window.AndroidPlanner.exportPdf(JSON.stringify(payload));
      } else {
        restoreAfterPdf();
      }
    });
  });
}

function restoreAfterPdf() {
  const floating = document.getElementById('mapFloatingTop');
  const pendingBar = document.getElementById('pendingPinBar');
  const hud = document.getElementById('mapBottomHud');
  const zoomCtrl = document.querySelector('.leaflet-control-zoom');
  if (floating) floating.style.visibility = 'visible';
  if (pendingBar) pendingBar.style.visibility = 'visible';
  if (hud) hud.style.visibility = 'visible';
  if (zoomCtrl) zoomCtrl.style.visibility = 'visible';
}

function triggerArCamera() {
  const dStr = document.getElementById('inDate').value || '$initialDateIso';
  const tStr = document.getElementById('inTime').value || '21:00';
  const parts = tStr.split(':');
  const mins = ((parseInt(parts[0], 10) || 0) * 60) + (parseInt(parts[1], 10) || 0);
  const z = getClampedZoom();
  const arLat = (hasPhotographer && photoLat !== null) ? photoLat : subjectLat;
  const arLon = (hasPhotographer && photoLon !== null) ? photoLon : subjectLon;
  if (window.AndroidPlanner && typeof window.AndroidPlanner.openArCamera === 'function') {
    window.AndroidPlanner.openArCamera(arLat, arLon, dStr, mins, z);
  }
}

// Listeners de controles (modo Auto con barra horaria en Config y HUD del mapa)
document.getElementById('inSearchPlace').addEventListener('keydown', (e) => {
  if (e.key === 'Enter') { e.preventDefault(); runPlaceSearch(); }
});
document.getElementById('inPlanName').addEventListener('keydown', (e) => {
  if (e.key === 'Enter') { e.preventDefault(); saveCurrentPlan(); }
});
document.getElementById('inDate').addEventListener('change', () => {
  autoJumpNextRisePending = false;
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('inTime').addEventListener('change', (e) => {
  autoJumpNextRisePending = false;
  const parts = (e.target.value || '21:00').split(':').map(Number);
  const mins = (parts[0] || 0) * 60 + (parts[1] || 0);
  document.getElementById('inTimeSlider').value = Math.min(1439, mins);
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('inTimeSlider').addEventListener('input', (e) => {
  autoJumpNextRisePending = false;
  const mins = parseInt(e.target.value, 10) || 0;
  document.getElementById('inTime').value = fmtTime(mins);
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('hudTimeSlider').addEventListener('input', (e) => {
  autoJumpNextRisePending = false;
  const mins = parseInt(e.target.value, 10) || 0;
  document.getElementById('inTimeSlider').value = mins;
  document.getElementById('inTime').value = fmtTime(mins);
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('inZoom').addEventListener('input', () => {
  savePrefsNative();
  highlightZoomPills();
  renderDualPinCard();
  renderSelectedDetail();
});

(function initPlanner() {
  highlightZoomPills();
  updateTargetLabelUI();
  autoJumpNextRisePending = true;
  const nr = findNextMoonriseFromNow(subjectLat, subjectLon);
  document.getElementById('inDate').value = nr.dateStr;
  document.getElementById('inTimeSlider').value = Math.min(1439, nr.mins);
  document.getElementById('inTime').value = fmtTime(nr.mins);
  syncAutoMoonFromInputs();
  recalculateLine(true);
})();
</script>
</body>
</html>
        """.trimIndent()
    }
}
