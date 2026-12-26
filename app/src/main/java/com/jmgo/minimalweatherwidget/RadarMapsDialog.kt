package com.jmgo.minimalweatherwidget

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * Diálogo a pantalla completa con Radar de lluvia en tiempo real (RainViewer + Leaflet)
 * centrado en las coordenadas actuales, más mapas oficiales de AEMET e IGN.
 */
object RadarMapsDialog {

    private data class MapTab(val label: String, val url: String?, val isLiveRadar: Boolean = false)

    @SuppressLint("SetJavaScriptEnabled")
    fun show(activity: Activity, lat: Double, lon: Double, cityName: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val palette = AppThemeHelper.getPalette(activity)

        try {
            val dialog = Dialog(
                activity,
                if (palette.isDark) android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen
                else android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen
            )

            val rootLayout = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(palette.screenBg)
            }

            // Barra superior
            val headerBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setBackgroundColor(if (palette.isDark) Color.parseColor("#1E3A8A") else Color.parseColor("#2B6CB0"))
            }

            val tvTitle = TextView(activity).apply {
                text = "🗺️ Radar y Mapas — $cityName"
                textSize = 16f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val webView = WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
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
                webViewClient = WebViewClient()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val btnClose = TextView(activity).apply {
                text = AppLang.tr(activity, "✕ Cerrar", "✕ Close")
                textSize = 14f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(6), dp(12), dp(6))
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
            headerBar.addView(btnClose)
            rootLayout.addView(headerBar)

            val tabsScroll = HorizontalScrollView(activity).apply {
                isHorizontalScrollBarEnabled = false
                setBackgroundColor(if (palette.isDark) Color.parseColor("#1E293B") else Color.parseColor("#EDF2F7"))
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }

            val tabsLayout = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val mapTabs = listOf(
                MapTab("🌧️ Radar en vivo", null, isLiveRadar = true),
                MapTab("⚠️ Avisos AEMET", "https://www.aemet.es/es/eltiempo/prediccion/avisos"),
                MapTab("📡 Radar AEMET", "https://www.aemet.es/es/eltiempo/observacion/radar"),
                MapTab("🏖️ Playas", "https://www.aemet.es/es/eltiempo/prediccion/playas"),
                MapTab("🛰️ Satélite", "https://www.aemet.es/es/eltiempo/observacion/satelite"),
                MapTab("🌡️ Municipios", "https://www.aemet.es/es/eltiempo/prediccion/municipios"),
                MapTab("🔥 Incendios", "https://www.aemet.es/es/eltiempo/prediccion/incendios"),
                MapTab("⚡ Rayos", "https://www.aemet.es/es/eltiempo/observacion/rayos"),
                MapTab("🌋 Terremotos IGN", EarthquakeHelper.IGN_EARTHQUAKES_URL)
            )

            var selectedTabBtn: TextView? = null
            val inactiveBgColor = if (palette.isDark) Color.parseColor("#334155") else Color.parseColor("#E2E8F0")
            val inactiveTextColor = if (palette.isDark) Color.parseColor("#E2E8F0") else Color.parseColor("#2D3748")
            val activeBgColor = if (palette.isDark) Color.parseColor("#2563EB") else Color.parseColor("#2B6CB0")

            mapTabs.forEachIndexed { index, tab ->
                val btnTab = TextView(activity).apply {
                    text = tab.label
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    minHeight = dp(36)
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, dp(6), 0) }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        selectedTabBtn?.apply {
                            setTextColor(inactiveTextColor)
                            background = GradientDrawable().apply {
                                setColor(inactiveBgColor)
                                cornerRadius = dp(8).toFloat()
                            }
                        }
                        selectedTabBtn = this
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            setColor(activeBgColor)
                            cornerRadius = dp(8).toFloat()
                        }
                        if (tab.isLiveRadar) {
                            webView.loadDataWithBaseURL(
                                "https://tilecache.rainviewer.com/",
                                buildLiveRadarHtml(lat, lon, cityName, palette.isDark),
                                "text/html",
                                "UTF-8",
                                null
                            )
                        } else if (!tab.url.isNullOrBlank()) {
                            webView.loadUrl(tab.url)
                        }
                    }
                }

                if (index == 0) {
                    selectedTabBtn = btnTab
                    btnTab.setTextColor(Color.WHITE)
                    btnTab.background = GradientDrawable().apply {
                        setColor(activeBgColor)
                        cornerRadius = dp(8).toFloat()
                    }
                } else {
                    btnTab.setTextColor(inactiveTextColor)
                    btnTab.background = GradientDrawable().apply {
                        setColor(inactiveBgColor)
                        cornerRadius = dp(8).toFloat()
                    }
                }
                tabsLayout.addView(btnTab)
            }

            tabsScroll.addView(tabsLayout)
            rootLayout.addView(tabsScroll)
            rootLayout.addView(webView)

            dialog.setContentView(rootLayout)
            dialog.setOnDismissListener {
                try { webView.destroy() } catch (_: Exception) {}
            }
            dialog.show()

            webView.loadDataWithBaseURL(
                "https://tilecache.rainviewer.com/",
                buildLiveRadarHtml(lat, lon, cityName, palette.isDark),
                "text/html",
                "UTF-8",
                null
            )
        } catch (_: Exception) {}
    }

    fun buildLiveRadarHtml(lat: Double, lon: Double, cityName: String, isDark: Boolean): String {
        val safeCity = cityName.replace("'", "\\'").replace("<", "").replace(">", "")
        val tileUrl = if (isDark) {
            "https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png"
        } else {
            "https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
        }
        val bg = if (isDark) "#0F172A" else "#F7FAFC"
        val panelBg = if (isDark) "rgba(30,41,59,0.95)" else "rgba(255,255,255,0.95)"
        val textCol = if (isDark) "#F1F5F9" else "#1A202C"
        val latStr = String.format(Locale.US, "%.4f", lat)
        val lonStr = String.format(Locale.US, "%.4f", lon)

        return """
<!DOCTYPE html>
<html lang="es">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0"/>
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
<style>
  html, body { margin:0; padding:0; width:100%; height:100%; background:$bg; font-family: system-ui, sans-serif; color:$textCol; overflow:hidden; }
  #map { position:absolute; top:0; bottom:66px; left:0; right:0; }
  #controls {
    position:absolute; bottom:0; left:0; right:0; height:66px;
    background:$panelBg; display:flex; align-items:center; gap:10px;
    padding:0 14px; box-sizing:border-box; border-top:1px solid rgba(148,163,184,0.3);
  }
  #btnPlay {
    background:#2563EB; color:#fff; border:none; border-radius:10px;
    padding:8px 14px; font-weight:700; font-size:14px; cursor:pointer; flex-shrink:0;
  }
  #sliderWrap { flex:1; display:flex; flex-direction:column; gap:2px; }
  #timeLabel { font-size:12px; font-weight:700; display:flex; justify-content:space-between; }
  #frameSlider { width:100%; accent-color:#2563EB; }
  .badge-now { color:#2563EB; }
  .badge-fcst { color:#DD6B20; }
</style>
</head>
<body>
<div id="map"></div>
<div id="controls">
  <button id="btnPlay" onclick="togglePlay()">⏸</button>
  <div id="sliderWrap">
    <div id="timeLabel"><span id="tsText">Cargando radar...</span><span id="typeTag"></span></div>
    <input type="range" id="frameSlider" min="0" max="0" value="0" oninput="onSlide(this.value)"/>
  </div>
</div>
<script>
  const map = L.map('map', { zoomControl: true }).setView([$latStr, $lonStr], 6);
  L.tileLayer('$tileUrl', {
    maxZoom: 12,
    attribution: '&copy; OpenStreetMap · RainViewer'
  }).addTo(map);

  L.circleMarker([$latStr, $lonStr], {
    radius: 7, fillColor: '#2563EB', color: '#FFFFFF', weight: 2, opacity: 1, fillOpacity: 0.95
  }).addTo(map).bindPopup('<b>$safeCity</b>');

  let frames = [];
  let layers = {};
  let currentIdx = 0;
  let host = 'https://tilecache.rainviewer.com';
  let timer = null;
  let playing = true;

  function fmtTime(sec) {
    const d = new Date(sec * 1000);
    return d.toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit' });
  }

  function showFrame(idx) {
    if (!frames.length) return;
    currentIdx = ((idx % frames.length) + frames.length) % frames.length;
    const f = frames[currentIdx];
    Object.keys(layers).forEach(k => layers[k].setOpacity(0));
    if (!layers[f.path]) {
      layers[f.path] = L.tileLayer(host + f.path + '/256/{z}/{x}/{y}/2/1_1.png', {
        tileSize: 256, opacity: 0.72, zIndex: 10, maxNativeZoom: 7, maxZoom: 12
      }).addTo(map);
    } else {
      layers[f.path].setOpacity(0.72);
    }
    document.getElementById('frameSlider').value = currentIdx;
    document.getElementById('tsText').textContent = '🌧️ ' + fmtTime(f.time);
    const tag = document.getElementById('typeTag');
    if (f.isForecast) {
      tag.textContent = 'Previsión';
      tag.className = 'badge-fcst';
    } else {
      tag.textContent = 'Radar real';
      tag.className = 'badge-now';
    }
  }

  function startLoop() {
    if (timer) clearInterval(timer);
    timer = setInterval(() => {
      if (playing && frames.length) showFrame(currentIdx + 1);
    }, 650);
  }

  function togglePlay() {
    playing = !playing;
    document.getElementById('btnPlay').textContent = playing ? '⏸' : '▶';
  }

  function onSlide(v) {
    playing = false;
    document.getElementById('btnPlay').textContent = '▶';
    showFrame(parseInt(v, 10));
  }

  fetch('https://api.rainviewer.com/public/weather-maps.json')
    .then(r => r.json())
    .then(data => {
      host = data.host || host;
      const past = (data.radar && data.radar.past) ? data.radar.past.map(f => ({ ...f, isForecast: false })) : [];
      const nowcast = (data.radar && data.radar.nowcast) ? data.radar.nowcast.map(f => ({ ...f, isForecast: true })) : [];
      frames = [...past.slice(-10), ...nowcast];
      if (!frames.length) {
        document.getElementById('tsText').textContent = 'Sin datos de radar ahora';
        return;
      }
      const sl = document.getElementById('frameSlider');
      sl.max = frames.length - 1;
      showFrame(past.length > 0 ? Math.min(past.length - 1, frames.length - 1) : 0);
      startLoop();
    })
    .catch(() => {
      document.getElementById('tsText').textContent = 'No se pudo cargar RainViewer';
    });
</script>
</body>
</html>
        """.trimIndent()
    }
}
