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
                    "🗺️ Planificador Foto Luna",
                    "🗺️ Moon Photo Planner"
                )
                textSize = 15.5f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }

            lateinit var webView: WebView

            val btnExportHeader = TextView(context).apply {
                text = AppLang.tr(context, "📄 PDF", "📄 PDF")
                textSize = 13.5f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0F766E"))
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    try {
                        webView.evaluateJavascript("triggerPdfExport()", null)
                    } catch (_: Exception) {
                    }
                }
            }

            val btnClose = TextView(context).apply {
                text = AppLang.tr(context, "✕ Cerrar", "✕ Close")
                textSize = 13.5f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(10), dp(6), dp(10), dp(6))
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
        val subjHeightM = data.optDouble("subjectHeightM", 15.0)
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
        canvas.drawText(
            String.format(
                Locale.US,
                if (isEn) "Target: %.5f, %.5f · Obj H: %.0fm · Zoom: %sx (≈%dmm)"
                else "Objetivo: %.5f, %.5f · Alt. obj: %.0fm · Zoom: %sx (≈%dmm)",
                subjLat,
                subjLon,
                subjHeightM,
                formatZoomStr(zoomX),
                eqFocalMm
            ),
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
                if (isEn) "Terrain: ${selPtElev.roundToInt()} m → ${subjElevM.roundToInt()} m (+${subjHeightM.roundToInt()} m)"
                else "Relieve: ${selPtElev.roundToInt()} m → ${subjElevM.roundToInt()} m (+${subjHeightM.roundToInt()} m)"
            } else {
                if (isEn) "Terrain: flat ground (+${subjHeightM.roundToInt()} m target)"
                else "Relieve: terreno plano (+${subjHeightM.roundToInt()} m objetivo)"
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
        initialSubjectHeightM: Double,
        isDark: Boolean,
        isEn: Boolean
    ): String {
        val latStr = String.format(Locale.US, "%.6f", lat)
        val lonStr = String.format(Locale.US, "%.6f", lon)
        val azStr = String.format(Locale.US, "%.1f", ((initialAzDeg % 360.0) + 360.0) % 360.0)
        val altStr = String.format(Locale.US, "%.1f", initialAltDeg)
        val zoomStr = String.format(Locale.US, "%.1f", initialZoomX).removeSuffix(".0")
        val heightStr = String.format(Locale.US, "%.0f", initialSubjectHeightM)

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
    display: flex; flex-direction: column;
    width: 100%; height: 100%;
  }
  .map-wrap {
    position: relative;
    height: 46%;
    min-height: 220px;
    transition: height 0.2s ease;
    border-bottom: 1px solid $border;
    flex-shrink: 0;
  }
  .map-wrap.expanded { height: 70%; }
  #plannerMap { width: 100%; height: 100%; }
  .map-floating-top {
    position: absolute; top: 8px; left: 8px; right: 8px; z-index: 600;
    display: flex; justify-content: space-between; align-items: flex-start;
    pointer-events: none; gap: 6px;
  }
  .map-hint-pill {
    pointer-events: auto;
    background: rgba(15, 23, 42, 0.84); color: #F8FAFC;
    font-size: 11px; font-weight: 600;
    padding: 5px 9px; border-radius: 10px;
    border: 1px solid rgba(148,163,184,0.35);
    max-width: 68%;
  }
  .map-btn-stack {
    pointer-events: auto;
    display: flex; gap: 5px;
  }
  .map-mini-btn {
    background: rgba(15, 23, 42, 0.88); color: #F8FAFC;
    border: 1px solid rgba(148,163,184,0.45);
    border-radius: 9px; padding: 5px 8px;
    font-size: 11px; font-weight: 700; cursor: pointer;
  }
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
    display: grid; grid-template-columns: repeat(4, 1fr); gap: 6px;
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
        <button class="map-mini-btn" id="btnLayerToggle" onclick="toggleBaseLayer()"></button>
        <button class="map-mini-btn" id="btnRecenter" onclick="recenterToOriginal()">📍</button>
        <button class="map-mini-btn" id="btnExpandMap" onclick="toggleMapExpand()">⤢</button>
      </div>
    </div>
  </div>

  <div class="panel">
    <div class="card">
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
        <input type="range" id="inTimeSlider" min="0" max="1435" step="5" value="1260"/>
        <span style="font-size:11px;font-weight:700;color:$textMuted;">23:55</span>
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
        <div class="field">
          <label id="lblHeight"></label>
          <input type="number" id="inHeight" min="0" max="500" step="1" value="$heightStr"/>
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

<script>
const IS_EN = ${if (isEn) "true" else "false"};
const tr = (es, en) => IS_EN ? en : es;

const ORIGIN_LAT = $latStr;
const ORIGIN_LON = $lonStr;
const DISTANCES = [250, 500, 750, 1000, 1250, 1500, 1750, 2000];
const EARTH_R = 6371000.0;
const MOON_ANG_DIAM_DEG = 0.52;

let subjectLat = ORIGIN_LAT;
let subjectLon = ORIGIN_LON;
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

document.getElementById('mapHintPill').textContent = tr(
  'Toca el mapa o arrastra 🎯 para situar el objetivo',
  'Tap map or drag 🎯 to place target subject'
);
document.getElementById('btnLayerToggle').textContent = tr('🗺️ Callejero', '🗺️ Street');
document.getElementById('lblAutoTitle').textContent = tr('🌙 Fecha y barra horaria', '🌙 Date & time slider');
document.getElementById('btnPresetNow').textContent = tr('⏱️ Ahora', '⏱️ Now');
document.getElementById('btnPresetRise').textContent = tr('🌔 Salida +10m', '🌔 Rise +10m');
document.getElementById('btnPresetSet').textContent = tr('🌘 Puesta -10m', '🌘 Set -10m');
document.getElementById('lblAz').textContent = tr('Azimut (°)', 'Azimuth (°)');
document.getElementById('lblAlt').textContent = tr('Elev. (°)', 'Elev. (°)');
document.getElementById('lblZoom').textContent = tr('Zoom (1–120x)', 'Zoom (1–120x)');
document.getElementById('lblHeight').textContent = tr('Alt. obj (m)', 'Obj H (m)');
document.getElementById('lblQuickZoom').textContent = tr('Zoom:', 'Zoom:');
document.getElementById('lblLineTitle').textContent = tr('📍 Puntos de disparo (cada 250 m · máx. 2 km)', '📍 Shooting spots (every 250 m · max 2 km)');
document.getElementById('legendRow').innerHTML =
  '<span>🟢 ' + tr('Óptimo (alineado)', 'Optimal (aligned)') + '</span>' +
  '<span>🟡 ' + tr('Cercano (±1,5°)', 'Close (±1.5°)') + '</span>' +
  '<span>⚪ ' + tr('Desalineado', 'Off-angle') + '</span>';

const zoomPresets = [1, 3, 5, 10, 20, 30, 50, 100, 120];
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

function azToCardinal(az) {
  const dirs = IS_EN ? ['N','NE','E','SE','S','SW','W','NW'] : ['N','NE','E','SE','S','SO','O','NO'];
  const norm = ((az % 360) + 360) % 360;
  return dirs[Math.floor(((norm + 22.5) % 360) / 45)];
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

// =========================================================================
// MAPA LEAFLET (Satélite Esri + Etiquetas / OpenStreetMap)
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

function toggleBaseLayer() {
  isSatellite = !isSatellite;
  if (isSatellite) {
    map.removeLayer(osmLayer);
    esriSat.addTo(map);
    esriLabels.addTo(map);
    document.getElementById('btnLayerToggle').textContent = tr('🗺️ Callejero', '🗺️ Street');
  } else {
    map.removeLayer(esriSat);
    map.removeLayer(esriLabels);
    osmLayer.addTo(map);
    document.getElementById('btnLayerToggle').textContent = tr('🛰️ Satélite', '🛰️ Satellite');
  }
}

function toggleMapExpand() {
  const wrap = document.getElementById('mapWrap');
  wrap.classList.toggle('expanded');
  setTimeout(() => map.invalidateSize(), 230);
}

function recenterToOriginal() {
  subjectLat = ORIGIN_LAT;
  subjectLon = ORIGIN_LON;
  subjectMarker.setLatLng([subjectLat, subjectLon]);
  userPickedPoint = false;
  syncAutoMoonFromInputs();
  recalculateLine(true);
}

const subjectIcon = L.divIcon({
  className: '',
  html: '<div class="subj-pin-icon">🎯</div>',
  iconSize: [26, 26],
  iconAnchor: [13, 13]
});

const subjectMarker = L.marker([subjectLat, subjectLon], {
  icon: subjectIcon,
  draggable: true,
  zIndexOffset: 1000
}).addTo(map);

subjectMarker.on('dragend', () => {
  const ll = subjectMarker.getLatLng();
  subjectLat = ll.lat;
  subjectLon = ll.lng;
  userPickedPoint = false;
  syncAutoMoonFromInputs();
  recalculateLine(true);
});

map.on('click', (e) => {
  subjectLat = e.latlng.lat;
  subjectLon = e.latlng.lng;
  subjectMarker.setLatLng([subjectLat, subjectLon]);
  userPickedPoint = false;
  syncAutoMoonFromInputs();
  recalculateLine(true);
});

let shootingPolyline = null;
let moonRayPolyline = null;
let moonRayMarker = null;
let pointMarkers = [];

function syncAutoMoonFromInputs() {
  const dateStr = document.getElementById('inDate').value || '$initialDateIso';
  const mins = parseInt(document.getElementById('inTimeSlider').value, 10) || 0;
  const epoch = localDateTimeToEpochSec(dateStr, mins);
  const pos = getMoonAltAz(epoch, subjectLat, subjectLon);
  const ph = getMoonPhaseInfo(epoch);
  currentMoonAz = ((pos.az % 360) + 360) % 360;
  currentMoonAlt = pos.alt;
  currentMoonIllum = ph.illum;
  currentMoonPhaseName = ph.name;
  document.getElementById('inAz').value = currentMoonAz.toFixed(1) + '° ' + azToCardinal(currentMoonAz);
  document.getElementById('inAlt').value = currentMoonAlt.toFixed(1) + '°';
  document.getElementById('moonPhasePill').textContent = ph.emoji + ' ' + ph.illum + '%';
}

function applyPreset(kind) {
  const now = new Date();
  let dateStr = document.getElementById('inDate').value || '$initialDateIso';
  let mins = now.getHours() * 60 + now.getMinutes();

  if (kind === 'now') {
    dateStr = now.getFullYear() + '-' + String(now.getMonth() + 1).padStart(2, '0') + '-' + String(now.getDate()).padStart(2, '0');
    document.getElementById('inDate').value = dateStr;
  } else {
    const ev = findMoonEventsForDate(dateStr, subjectLat, subjectLon);
    if (kind === 'rise' && ev.riseMins >= 0) {
      mins = Math.min(1435, ev.riseMins + 10);
    } else if (kind === 'set' && ev.setMins >= 0) {
      mins = Math.max(0, ev.setMins - 10);
    }
  }
  const rounded = Math.round(mins / 5) * 5;
  document.getElementById('inTimeSlider').value = Math.min(1435, rounded);
  document.getElementById('inTime').value = fmtTime(rounded);
  syncAutoMoonFromInputs();
  userPickedPoint = false;
  recalculateLine(false);
}

function savePrefsNative() {
  const z = getClampedZoom();
  const h = Math.max(0, Math.min(500, parseFloat(document.getElementById('inHeight').value) || 0));
  if (window.AndroidPlanner && window.AndroidPlanner.savePrefs) {
    try { window.AndroidPlanner.savePrefs(z, h); } catch (_e) {}
  }
}

// =========================================================================
// CÁLCULO DE LA LÍNEA 250 m – 2 km + ELEVACIÓN OPEN-METEO
// =========================================================================
function evaluatePointFit(pt, moonAlt, subjectHeightM) {
  if (moonAlt < -0.5) {
    return {
      status: 'off',
      alphaBase: 0,
      alphaTop: 0,
      gapDeg: Math.abs(moonAlt),
      verdict: tr('La Luna está por debajo del horizonte a esa hora.', 'The Moon is below the horizon at this time.')
    };
  }
  const hSubjTerrain = pt.subjElev;
  const hPtTerrain = pt.ptElev;
  const curvDrop = 0.87 * (pt.dist * pt.dist) / (2 * EARTH_R);
  const hCam = hPtTerrain + 1.6;
  const hBase = hSubjTerrain - curvDrop;
  const hTop = hSubjTerrain + subjectHeightM - curvDrop;

  const alphaBase = Math.atan((hBase - hCam) / pt.dist) * 180.0 / Math.PI;
  const alphaTop = Math.atan((hTop - hCam) / pt.dist) * 180.0 / Math.PI;

  const lowBound = alphaBase - 0.26;
  const highBound = alphaTop + 0.35;

  if (moonAlt >= lowBound && moonAlt <= highBound) {
    return {
      status: 'optimal',
      alphaBase,
      alphaTop,
      gapDeg: 0,
      verdict: tr(
        '¡Punto óptimo! La Luna quedará justo detrás o rozando la parte superior del objetivo.',
        'Optimal spot! The Moon will sit directly behind or touching the top of your subject.'
      )
    };
  }
  const diffAbove = moonAlt - alphaTop;
  const diffBelow = alphaBase - moonAlt;
  const gapDeg = moonAlt > alphaTop ? diffAbove : diffBelow;

  if (gapDeg <= 1.5) {
    const dirTxt = moonAlt > alphaTop
      ? tr('unos ' + diffAbove.toFixed(1) + '° por encima de la cima', 'about ' + diffAbove.toFixed(1) + '° above the top')
      : tr('unos ' + diffBelow.toFixed(1) + '° por debajo de la base', 'about ' + diffBelow.toFixed(1) + '° below the base');
    return {
      status: 'close',
      alphaBase,
      alphaTop,
      gapDeg,
      verdict: tr(
        'Alineación cercana: la Luna quedará ' + dirTxt + ' del objetivo.',
        'Close alignment: the Moon will appear ' + dirTxt + ' of the subject.'
      )
    };
  }
  const farTxt = moonAlt > alphaTop
    ? tr('demasiado alta (+' + diffAbove.toFixed(1) + '° sobre la cima). Mueve la barra horaria o acércate.', 'too high (+' + diffAbove.toFixed(1) + '° above top). Adjust the time slider or move closer.')
    : tr('demasiado baja (-' + diffBelow.toFixed(1) + '° bajo la base). Mueve la barra horaria o aléjate.', 'too low (-' + diffBelow.toFixed(1) + '° below base). Adjust the time slider or move farther.');
  return {
    status: 'off',
    alphaBase,
    alphaTop,
    gapDeg,
    verdict: tr('Luna ', 'Moon ') + farTxt
  };
}

function recalculateLine(fitMapBounds) {
  const moonAz = currentMoonAz;
  const safeAlt = currentMoonAlt;
  const subjectHeightM = Math.max(0, parseFloat(document.getElementById('inHeight').value) || 0);
  const backAz = (moonAz + 180.0) % 360.0;

  currentPoints = DISTANCES.map((dist, idx) => {
    const dest = destinationPoint(subjectLat, subjectLon, dist, backAz);
    const subjElev = (lastElevations && lastElevations.length === DISTANCES.length + 1) ? lastElevations[0] : 0;
    const ptElev = (lastElevations && lastElevations.length === DISTANCES.length + 1) ? lastElevations[idx + 1] : 0;
    const pt = { idx, dist, lat: dest.lat, lon: dest.lon, subjElev, ptElev, hasRealElev: !!lastElevations };
    pt.fit = evaluatePointFit(pt, safeAlt, subjectHeightM);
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
  renderSelectedDetail();
  scheduleElevationFetch();
}

function drawMapOverlays(moonAz, fitMapBounds) {
  if (shootingPolyline) map.removeLayer(shootingPolyline);
  if (moonRayPolyline) map.removeLayer(moonRayPolyline);
  if (moonRayMarker) map.removeLayer(moonRayMarker);
  pointMarkers.forEach(m => map.removeLayer(m));
  pointMarkers = [];

  const lineCoords = [[subjectLat, subjectLon], ...currentPoints.map(p => [p.lat, p.lon])];
  shootingPolyline = L.polyline(lineCoords, {
    color: '#38BDF8',
    weight: 3,
    dashArray: '7, 7',
    opacity: 0.92
  }).addTo(map);

  const moonTip = destinationPoint(subjectLat, subjectLon, 450, moonAz);
  moonRayPolyline = L.polyline([[subjectLat, subjectLon], [moonTip.lat, moonTip.lon]], {
    color: '#FACC15',
    weight: 2.5,
    dashArray: '4, 6',
    opacity: 0.9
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
    });
    pointMarkers.push(cm);
  });

  if (fitMapBounds) {
    const bounds = L.latLngBounds(lineCoords);
    map.fitBounds(bounds, { padding: [26, 26], maxZoom: 15 });
  }
}

function scheduleElevationFetch() {
  clearTimeout(elevFetchTimer);
  document.getElementById('lblElevStatus').textContent = tr('⛰️ Consultando relieve...', '⛰️ Fetching terrain...');
  elevFetchTimer = setTimeout(fetchRealElevations, 320);
}

async function fetchRealElevations() {
  const seq = ++elevFetchSeq;
  const lats = [subjectLat, ...currentPoints.map(p => p.lat)].map(v => v.toFixed(5)).join(',');
  const lons = [subjectLon, ...currentPoints.map(p => p.lon)].map(v => v.toFixed(5)).join(',');
  try {
    const resp = await fetch('https://api.open-meteo.com/v1/elevation?latitude=' + lats + '&longitude=' + lons);
    if (!resp.ok) throw new Error('HTTP ' + resp.status);
    const json = await resp.json();
    if (seq !== elevFetchSeq) return;
    if (Array.isArray(json.elevation) && json.elevation.length === DISTANCES.length + 1) {
      lastElevations = json.elevation.map(v => Number(v) || 0);
      document.getElementById('lblElevStatus').textContent = tr('⛰️ Relieve real (Open-Meteo)', '⛰️ Real terrain (Open-Meteo)');
      applyElevationsAndRedraw();
      return;
    }
    throw new Error('Bad format');
  } catch (_e) {
    if (seq !== elevFetchSeq) return;
    lastElevations = null;
    document.getElementById('lblElevStatus').textContent = tr('⚠️ Sin relieve (terreno plano)', '⚠️ No terrain (flat ground)');
  }
}

function applyElevationsAndRedraw() {
  const subjectHeightM = Math.max(0, parseFloat(document.getElementById('inHeight').value) || 0);

  currentPoints.forEach((p, idx) => {
    p.subjElev = lastElevations[0];
    p.ptElev = lastElevations[idx + 1];
    p.hasRealElev = true;
    p.fit = evaluatePointFit(p, currentMoonAlt, subjectHeightM);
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
  renderSelectedDetail();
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
  const subjectHeightM = Math.max(0, parseFloat(document.getElementById('inHeight').value) || 0);
  const opt = computeOptics(p.dist, zoomX);
  const previewDiamPx = Math.max(5, Math.min(42, Math.round((opt.moonPctFrame / 100.0) * 58)));

  const distLabel = p.dist >= 1000
    ? (p.dist / 1000).toFixed(p.dist % 1000 === 0 ? 0 : 2).replace(/0$/, '') + ' km (' + p.dist + ' m)'
    : p.dist + ' m';

  const fitText = p.fit.status === 'optimal'
    ? tr('🟢 Óptimo', '🟢 Optimal')
    : (p.fit.status === 'close' ? tr('🟡 Cercano', '🟡 Close') : tr('⚪ Desalineado', '⚪ Off-angle'));

  const elevTxt = p.hasRealElev
    ? Math.round(p.ptElev) + ' m → ' + Math.round(p.subjElev) + ' m (+' + Math.round(subjectHeightM) + ' m)'
    : tr('Terreno plano (+', 'Flat ground (+') + Math.round(subjectHeightM) + ' m)';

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
        '<div class="metric-lbl">' + tr('Ángulo al objetivo vs Luna', 'Target angle vs Moon') + '</div>' +
        '<div class="metric-val">' + p.fit.alphaBase.toFixed(1) + '°–' + p.fit.alphaTop.toFixed(1) + '° · 🌙 ' + currentMoonAlt.toFixed(1) + '°</div>' +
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
  const floating = document.getElementById('mapFloatingTop');
  const zoomCtrl = document.querySelector('.leaflet-control-zoom');
  if (floating) floating.style.visibility = 'hidden';
  if (zoomCtrl) zoomCtrl.style.visibility = 'hidden';

  const zoomX = getClampedZoom();
  const subjectHeightM = Math.max(0, parseFloat(document.getElementById('inHeight').value) || 0);
  const optRef = computeOptics(1000, zoomX);
  const mapWrap = document.getElementById('mapWrap');
  const mapHeightRatio = (mapWrap && window.innerHeight > 0)
    ? (mapWrap.getBoundingClientRect().height / window.innerHeight)
    : 0.46;

  const payload = {
    mapHeightRatio,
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
    subjectHeightM,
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
        alphaBase: p.fit.alphaBase,
        alphaTop: p.fit.alphaTop,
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
  const zoomCtrl = document.querySelector('.leaflet-control-zoom');
  if (floating) floating.style.visibility = 'visible';
  if (zoomCtrl) zoomCtrl.style.visibility = 'visible';
}

// Listeners de controles (modo Auto con barra horaria)
document.getElementById('inDate').addEventListener('change', () => {
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('inTime').addEventListener('change', (e) => {
  const parts = (e.target.value || '21:00').split(':').map(Number);
  const mins = (parts[0] || 0) * 60 + (parts[1] || 0);
  document.getElementById('inTimeSlider').value = Math.min(1435, mins);
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('inTimeSlider').addEventListener('input', (e) => {
  const mins = parseInt(e.target.value, 10) || 0;
  document.getElementById('inTime').value = fmtTime(mins);
  syncAutoMoonFromInputs();
  recalculateLine(false);
});
document.getElementById('inZoom').addEventListener('input', () => {
  savePrefsNative();
  highlightZoomPills();
  renderSelectedDetail();
});
document.getElementById('inHeight').addEventListener('input', () => {
  savePrefsNative();
  userPickedPoint = false;
  recalculateLine(false);
});

(function initPlanner() {
  highlightZoomPills();
  const now = new Date();
  const nowMins = Math.min(1435, Math.round((now.getHours() * 60 + now.getMinutes()) / 5) * 5);
  const ev = findMoonEventsForDate('$initialDateIso', subjectLat, subjectLon);
  const initAlt = parseFloat('$altStr');
  if (!isNaN(initAlt) && initAlt >= 0.2) {
    document.getElementById('inTimeSlider').value = nowMins;
    document.getElementById('inTime').value = fmtTime(nowMins);
  } else if (ev.riseMins >= 0) {
    const m = Math.min(1435, Math.round((ev.riseMins + 10) / 5) * 5);
    document.getElementById('inTimeSlider').value = m;
    document.getElementById('inTime').value = fmtTime(m);
  } else {
    document.getElementById('inTimeSlider').value = nowMins;
    document.getElementById('inTime').value = fmtTime(nowMins);
  }
  syncAutoMoonFromInputs();
  recalculateLine(true);
})();
</script>
</body>
</html>
        """.trimIndent()
    }
}
