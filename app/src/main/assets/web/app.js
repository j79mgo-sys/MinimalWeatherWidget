// =========================================================================
// Minimal Weather Widget — Clon Web 1:1 de la App Android
// =========================================================================

const CACHE_MILLIS = 59 * 60 * 1000;
const UV_MIN_TO_SHOW = 3;
const DEFAULT_LUNAR_WINDOW_HOURS = 2.5;
const DEFAULT_WIDGET_BG_ALPHA = 95;
const DEFAULT_IMMINENT_RAIN_ENABLED = true;
const DEFAULT_IMMINENT_RAIN_HOURS = 5;

let currentCity = localStorage.getItem('cfg_city') || '';
let currentLat = parseFloat(localStorage.getItem('cfg_lat'));
let currentLon = parseFloat(localStorage.getItem('cfg_lon'));
if (Number.isNaN(currentLat)) currentLat = null;
if (Number.isNaN(currentLon)) currentLon = null;

let lastSearchResults = [];
let lastWeatherData = null;
let lastMarineData = { tides: {}, dailySummary: {} };
let lastWidgetDays = [];
let dayHeaderIds = [];
let isLoading = false;
let currentWidgetViewMode = localStorage.getItem('widget_view_mode') || '7d';
let interactiveSelectedDayIdx = -1;
let airQualityLoadedOnce = false;

// =========================================================================
// UTILIDADES DE PREFERENCIAS Y UI
// =========================================================================
function getNumCfg(key, defaultVal) {
  const v = localStorage.getItem(key);
  if (v === null || v === '') return defaultVal;
  const parsed = parseFloat(String(v).replace(',', '.'));
  return Number.isNaN(parsed) ? defaultVal : parsed;
}

function getBoolCfg(key, defaultVal) {
  const v = localStorage.getItem(key);
  if (v === null) return defaultVal;
  return v === 'true';
}

function getStrCfg(key, defaultVal) {
  const v = localStorage.getItem(key);
  return v !== null ? v : defaultVal;
}

// =========================================================================
// IDIOMA AUTOMÁTICO (ESPAÑOL / INGLÉS) + SELECTOR MANUAL
// =========================================================================
function getAppLangMode() {
  const v = localStorage.getItem('app_lang_mode');
  return (v === 'es' || v === 'en' || v === 'auto') ? v : 'auto';
}

function isWebEnglish() {
  const mode = getAppLangMode();
  if (mode === 'en') return true;
  if (mode === 'es') return false;
  const sysLang = (navigator.language || 'es').toLowerCase();
  return !sysLang.startsWith('es');
}

function tr(es, en) {
  return isWebEnglish() ? en : es;
}

function getWebLocale() {
  return isWebEnglish() ? 'en-US' : 'es-ES';
}

function applyWebStaticLanguage() {
  const en = isWebEnglish();
  document.documentElement.lang = en ? 'en' : 'es';

  const setText = (id, esTxt, enTxt) => {
    const el = document.getElementById(id);
    if (el) el.textContent = en ? enTxt : esTxt;
  };
  const setSel = (sel, esTxt, enTxt) => {
    const el = document.querySelector(sel);
    if (el) el.textContent = en ? enTxt : esTxt;
  };

  setText('btnRefreshSticky', '🔄 Actualizar', '🔄 Refresh');
  const shareBtn = document.getElementById('btnShareSticky');
  if (shareBtn) {
    shareBtn.title = tr('Compartir previsión', 'Share forecast');
    shareBtn.setAttribute('aria-label', shareBtn.title);
  }
  setText('btnWidgetMode7d', '📅 7 días', '📅 7 days');
  setText('btnWidgetMode24h', '⏱️ 4 días + 24h', '⏱️ 4 days + 24h');
  setText('btnWidgetModeInteractive', '👆 4 días (horas)', '👆 4 days (hourly)');
  setSel('#cardDailySummary .collapsible-title', '📋 Resumen del día', '📋 Daily Summary');
  setText('moonCardTitle', '🌙 Luna', '🌙 Moon');
  setSel('.moon-fs-title', '🌙 Luna', '🌙 Moon');
  setSel('.moon-fs-close', '✕ Cerrar', '✕ Close');
  setSel('.section-hourly-title > div:first-child', '⏱️ Previsión por Horas', '⏱️ Hourly Forecast');
  setSel('.section-hourly-subtitle', '(toca una hora para ver detalle)', '(tap an hour for details)');
  setText('secTitleAppAppearance', '🎨 APARIENCIA DE LA APP', '🎨 APP APPEARANCE');
  setText('lblCfgAppTheme', 'Tema de la aplicación:', 'App theme:');
  setText('lblCfgAppLang', 'Idioma / Language:', 'Language / Idioma:');
  setText('favCompareModalTitle', '📊 Comparar localidades', '📊 Compare locations');
  setText('btnCompareTabToday', '☀️ Hoy', '☀️ Today');
  setText('btnCompareTabWeekend', '🗓️ Fin de semana', '🗓️ Weekend');
  setText('favCompareHint', 'Toca cualquier localidad para ver su previsión completa.', 'Tap any location to view its full forecast.');
  setText('shareModalTitle', '📤 Compartir previsión', '📤 Share forecast');
  setSel('#modalSettings .modal-title', '⚙️ Ajustes', '⚙️ Settings');

  const helpBtn = document.getElementById('btnHelpHeader');
  if (helpBtn) helpBtn.title = tr('Manual y Guía de Uso', 'User Manual & Guide');
  setWebHelpManualLang(en);

  document.querySelectorAll('[data-es][data-en]').forEach(el => {
    el.textContent = en ? el.getAttribute('data-en') : el.getAttribute('data-es');
  });
}

function setWebHelpManualLang(en) {
  const titleEl = document.getElementById('modalHelpTitle');
  if (titleEl) titleEl.textContent = en ? '📖 User Manual & Guide' : '📖 Manual y Guía de Uso';
  const confirmEl = document.getElementById('btnHelpConfirm');
  if (confirmEl) confirmEl.textContent = en ? 'Got it' : 'Entendido';
  const btnEs = document.getElementById('btnHelpLangEs');
  const btnEn = document.getElementById('btnHelpLangEn');
  if (btnEs) btnEs.classList.toggle('active', !en);
  if (btnEn) btnEn.classList.toggle('active', !!en);
  renderWebHelpManual(!!en);
  const bodyEl = document.getElementById('helpManualBody');
  if (bodyEl) bodyEl.scrollTop = 0;
}

function renderWebHelpManual(en) {
  const el = document.getElementById('helpManualBody');
  if (!el) return;
  el.innerHTML = en ? `
    <p><b>Minimal Weather Widget</b> combines 7-day weather forecasts (Open-Meteo), live rain radar, air quality &amp; pollen, sea &amp; tides, advanced lunar astronomy with compass, global earthquakes, favorites comparison, sharing and <b>three customizable widget views</b>. Works worldwide with automatic time zones, bilingual support (English / Spanish), and official AEMET warnings &amp; reservoirs when viewing locations in Spain.</p>
    <hr/>
    <h4>1. 📍 WORLDWIDE LOCATION, FAVORITES &amp; SHARING</h4>
    <ul>
      <li><b>GPS (📍) &amp; global search</b>: Automatically uses your location or lets you search any city worldwide with automatic local time zone detection.</li>
      <li><b>Favorites (★) &amp; quick switch</b>: Star your favorite places to switch instantly between GPS and saved cities from the header.</li>
      <li><b>Compare locations (📊)</b>: Available in the favorites bar to compare <b>Today</b> or <b>Weekend</b> weather across all your saved cities at a glance.</li>
      <li><b>Share (📤) &amp; Refresh (🔄)</b>: Share today's summary, weekend outlook or the Moon card in one tap. Tap 🔄 to force an immediate update (normal use respects an efficient 1-hour cache).</li>
    </ul>

    <h4>2. 📱 THREE CUSTOMIZABLE WIDGET VIEWS</h4>
    <ul>
      <li><b>📅 7 Days</b>: Daily wind (average or max gusts), max/min temperature, rain, customizable 4th row (<b>UV</b>, <b>Sport</b> or <b>Both</b>) and cloud-filtered moon photo icon 📷.</li>
      <li><b>⏱️ 4 days + 24h</b>: First 4 days plus the next 24 hours in 3-hour columns with wind, temperature, rain and UV averages.</li>
      <li><b>👆 4 days (hourly) — Interactive</b>: Shows 4 days on the left; <b>tap any day</b> to inspect its 7 hourly time slots on the right (0–3, 4–7, 8–10, 11–13, 14–16, 17–19 and 20–23 h).</li>
      <li><b>Custom styling</b>: Configure app and widget theme (Light, Dark or Auto), background opacity, max wind gusts and 4th row in ⚙️ Settings.</li>
    </ul>

    <h4>3. 🧩 INFO ICONS, RADAR, SEA &amp; AIR</h4>
    <ul>
      <li><b>Scrollable icon grid with live status dots</b>: Below the sticky day bar you'll find quick-access icons (they scroll away smoothly). <b>📋 Summary</b>, <b>⚠️ AEMET</b>, <b>💧 Reservoirs</b>, <b>🌫️ Air</b> and <b>🌋 Quakes</b> show a live status dot (🟢 ok, 🔵 rain, 🟡 warning/pre-alert, 🔴 alert) and open instantly on tap.</li>
      <li><b>Live Radar &amp; Maps (🗺️)</b>: Animated rain radar centered on your location (RainViewer + OpenStreetMap) plus official AEMET and IGN map links.</li>
      <li><b>Hourly detail &amp; 7-day bar</b>: Jump quickly between <b>Today</b> and the remaining days and tap any hour to expand feels-like temperature, gusts, humidity, dew point, cloud layers (low/mid/high) and barometric pressure trend.</li>
      <li><b>🌊 Coast &amp; Sea</b>: In coastal locations shows high/low tides, sea water temperature and wave height/period.</li>
      <li><b>🌫️ Air Quality, Dust &amp; Pollen</b>: European AQI, Saharan dust (current and 24 h peak), PM10/PM2.5 and pollen levels.</li>
      <li><b>⚠️ AEMET Warnings &amp; 💧 Reservoirs (Spain)</b>: Automatically shown for locations in Spain (official AEMET alerts, provincial MITECO reservoirs with ≤ 40% pre-alert and ≤ 25% drought alerts based on provincial average, and the 🏞️ national explorer), and hidden outside Spain.</li>
    </ul>

    <h4>4. 🌙 MOON, 🗺️ PLANNER &amp; 📷 AR</h4>
    <ul>
      <li><b>🗺️ Fullscreen Top Planner</b>: Opening <b>🌙 Moon</b> puts the <b>Planner</b> button right at the top. The map fills the entire screen: <b>tap any spot</b> (or search with 🔍) and choose <b>🎯 Subject</b> or <b>📷 Photographer</b>. It uses <b>real terrain elevation</b> with an advance anticipation margin —no manual object height— and automatically calculates and jumps to the <b>next time the Moon rises behind the subject</b> (<b>🌙 Rises behind 🎯 · ⚡ Go</b>), plus <b>🔍 Dates (60 days)</b>. Tap <b>⚙️ Config</b> for date/time, <b>1x–120x</b> zoom, saved plans and <b>PDF</b> export (Android also includes live <b>📷 AR</b> with Sun calibration &amp; Freeze).</li>
      <li><b>🌙 Fullscreen Moon View</b>: Realistic lunar disk with exact illumination % and orientation, current azimuth/elevation, elevation arc chart and a 30-day scan countdown to the next optimal photo window.</li>
      <li><b>🧭 Horizon Compass</b>: Point your phone toward the horizon to find the Moon's live position or rise/set azimuth, including a figure-8 (∞) calibration guide.</li>
      <li><b>📷 Smart Moon Camera</b>: Cross-checks your configurable sunrise/sunset window against forecast cloud cover: <b>📷 Optimal!</b> (&lt;40%), <b>📷⛅</b> (40–74%) or <b>📷☁️</b> (≥75%). Tap any 📷 event to inspect cloud layers, azimuths and twilights.</li>
    </ul>

    <h4>5. 🏃 OUTDOOR SPORTS &amp; 🌋 EARTHQUAKES</h4>
    <ul>
      <li><b>Automatic Outdoor Sports traffic light (🏃)</b>: Automatically scores every daylight hour (🟢 optimal, 🟡 moderate, 🔴 unfavorable) using standard criteria for temperature (10–24 °C), rain (0 mm), wind (≤ 25 km/h) and UV (≤ 5). You can also display optimal sport hours on the widget's 4th row from ⚙️ Settings.</li>
      <li><b>🌋 Earthquakes</b>: Recent seismic activity (<b>Nearby</b>, <b>Spain</b> and <b>World</b> via EMSC/USGS + IGN) with detail sheet, map link, custom alerts and a discreet 🌋 badge on widgets.</li>
    </ul>

    <h4>6. ⚙️ SETTINGS, LANGUAGE &amp; ALERTS</h4>
    <ul>
      <li><b>🎨 Appearance &amp; Language</b>: Choose App theme (Light / Dark / Auto) and language (<b>Auto / Español / English</b>).</li>
      <li><b>🔔 Alerts &amp; PWA</b>: Configure imminent rain (1–24 h), 11 tomorrow alert conditions, daily summary time and quiet hours. You can also install this web app as a PWA on your device.</li>
    </ul>
  ` : `
    <p><b>Minimal Weather Widget</b> combina previsión meteorológica de 7 días (Open-Meteo), radar de lluvia en vivo, calidad del aire y polen, mar y mareas, astronomía lunar avanzada con brújula y planificador en mapa, sismología global, comparador de favoritos, exportación/compartición y <b>tres modos de widget personalizables</b>. Funciona en todo el mundo con zona horaria automática, idioma bilingüe (Español / English) y, en localidades de España, avisos oficiales de AEMET y estado de embalses.</p>
    <hr/>
    <h4>1. 📍 UBICACIÓN MUNDIAL, FAVORITOS Y COMPARTIR</h4>
    <ul>
      <li><b>GPS (📍) y búsqueda mundial</b>: Detecta tu ubicación automáticamente o busca cualquier ciudad del mundo con ajuste automático de su zona horaria.</li>
      <li><b>Favoritos (★) y cambio rápido</b>: Guarda tus localidades con ★ para alternar al instante entre GPS y tus ciudades favoritas desde la barra de favoritos.</li>
      <li><b>Comparar localidades (📊)</b>: Disponible en la barra de favoritos para comparar de un vistazo la previsión de <b>Hoy</b> o del <b>Fin de semana</b> entre todas tus ciudades guardadas.</li>
      <li><b>Compartir (📤) y Actualizar (🔄)</b>: Comparte el resumen de hoy, del fin de semana o la ficha lunar en un toque. Pulsa 🔄 para forzar una descarga inmediata (en uso normal se respeta una caché eficiente de 1 hora).</li>
    </ul>

    <h4>2. 📱 TRES MODOS DE WIDGET PERSONALIZABLES</h4>
    <ul>
      <li><b>📅 7 Días</b>: Viento (medio o rachas máx.), temperatura máx./mín., lluvia, 4.ª fila personalizable (<b>UV</b>, <b>Deporte</b> o <b>Ambos</b>) y cámara lunar 📷 filtrada por nubes.</li>
      <li><b>⏱️ 4 días + 24h</b>: Primeros 4 días y previsión de las próximas 24 horas en columnas de 3 h con medias de viento, temperatura, lluvia y UV.</li>
      <li><b>👆 4 días (horas) — Interactivo</b>: Muestra 4 días a la izquierda y permite <b>pulsar cualquier día</b> para ver a la derecha sus 7 tramos horarios (0–3, 4–7, 8–10, 11–13, 14–16, 17–19 y 20–23 h).</li>
      <li><b>Estilo personalizable</b>: Configura el tema de la app y del widget (Claro, Oscuro o Automático), opacidad de fondo, viento máximo y 4.ª fila en ⚙️ Ajustes.</li>
    </ul>

    <h4>3. 🧩 ICONOS DE FICHAS, RADAR, MAR Y AIRE</h4>
    <ul>
      <li><b>Cuadrícula de iconos con semáforo en vivo</b>: Debajo de la barra fija de días encontrarás los accesos directos (desaparecen al hacer scroll). Las fichas <b>📋 Resumen</b>, <b>⚠️ AEMET</b>, <b>💧 Embalses</b>, <b>🌫️ Aire</b> y <b>🌋 Sismos</b> muestran un punto de color en tiempo real (🟢 normal, 🔵 lluvia, 🟡 aviso/prealerta, 🔴 alerta) y se abren al instante al tocarlas.</li>
      <li><b>Radar en vivo y Mapas (🗺️)</b>: Radar de lluvia animado centrado en tu ubicación (RainViewer + OpenStreetMap) junto con accesos a mapas de AEMET e IGN.</li>
      <li><b>Detalle por horas y barra de 7 días</b>: Salta rápidamente entre <b>Hoy</b> y el resto de días y toca cualquier hora para ver sensación térmica, rachas, humedad, punto de rocío, nubosidad por capas (bajas/medias/altas) y presión barométrica con tendencia.</li>
      <li><b>🌊 Costa y mar</b>: En localidades costeras muestra pleamares/bajamares, temperatura del agua del mar y altura/periodo del oleaje.</li>
      <li><b>🌫️ Aire, Calima y Polen</b>: Ficha con ICA Europeo, polvo sahariano (calima actual y pico 24 h), PM10/PM2.5 y niveles de polen.</li>
      <li><b>⚠️ Avisos AEMET y 💧 Embalses (España)</b>: En ubicaciones de España se muestran automáticamente los avisos oficiales de AEMET, los embalses provinciales (con prealerta ≤ 40% y sequía ≤ 25% según la media provincial) y el explorador nacional (🏞️). Fuera de España se ocultan automáticamente.</li>
    </ul>

    <h4>4. 🌙 LUNA, 🗺️ PLANIFICADOR Y 📷 RA</h4>
    <ul>
      <li><b>🗺️ Planificador a pantalla completa arriba del todo</b>: Nada más abrir <b>🌙 Luna</b> tienes el botón <b>Planificador</b> en la parte superior. El mapa ocupa toda la pantalla: <b>toca cualquier sitio</b> (o búscalo con 🔍) y elige <b>🎯 Artefacto</b> o <b>📷 Fotógrafo</b>. Usa la <b>cota real del terreno</b> con margen de anticipación —sin altura manual— y calcula y salta automáticamente al <b>próximo momento en que la Luna sale por detrás del artefacto</b> (<b>🌙 Sale tras 🎯 · ⚡ Ir</b>), además de buscar <b>🔍 Fechas (60 días)</b>. Pulsa <b>⚙️ Config</b> para abrir fecha/hora, zoom <b>1x–120x</b>, planes guardados y exportación <b>PDF</b> (en Android además incluye cámara <b>📷 RA</b> con calibración solar y Congelar).</li>
      <li><b>🌙 Vista Luna a pantalla completa</b>: Disco lunar realista con % exacto de iluminación y orientación, acimut/elevación actuales, gráfico de arco lunar y cuenta atrás (escaneo de 30 días) hacia la próxima ventana óptima.</li>
      <li><b>🧭 Brújula de horizonte</b>: Apunta con el móvil hacia el horizonte para localizar en vivo la dirección de la Luna o su salida/puesta, con guía de calibración en ocho (∞).</li>
      <li><b>📷 Cámara lunar inteligente</b>: Cruza tu ventana solar/lunar configurable con la nubosidad prevista: <b>📷 ¡Óptima!</b> (&lt;40%), <b>📷⛅</b> (40–74%) o <b>📷☁️</b> (≥75%). Pulsa cualquier evento 📷 para ver nubes por capas, acimutes y crepúsculos.</li>
    </ul>

    <h4>5. 🏃 DEPORTE AL AIRE LIBRE Y 🌋 TERREMOTOS</h4>
    <ul>
      <li><b>Semáforo deportivo automático (🏃)</b>: Evalúa automáticamente cada hora diurna (🟢 óptimo, 🟡 moderado, 🔴 desfavorable) con criterios estándar de temperatura (10–24 °C), lluvia (0 mm), viento (≤ 25 km/h) y UV (≤ 5). También puedes mostrar las horas óptimas en la 4.ª fila del widget desde ⚙️ Ajustes.</li>
      <li><b>🌋 Terremotos</b>: Sismos recientes (<b>Cercanos</b>, <b>España</b> y <b>Mundo</b> vía EMSC/USGS + IGN) con ficha detallada, enlace al mapa, avisos configurables e indicador discreto 🌋 en los widgets.</li>
    </ul>

    <h4>6. ⚙️ AJUSTES, IDIOMA Y AVISOS</h4>
    <ul>
      <li><b>🎨 Apariencia e Idioma</b>: Configura el tema de la app (Claro / Oscuro / Automático) y el idioma (<b>Automático / Español / English</b>).</li>
      <li><b>🔔 Avisos y PWA</b>: Configura lluvia inminente (1–24 h), 11 condiciones de aviso para mañana, hora del resumen y horario silencioso. Además puedes instalar la web como PWA en tu dispositivo.</li>
    </ul>
  `;
}

function showToast(msg) {
  const el = document.getElementById('toastBanner');
  if (!el) return;
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(showToast._timer);
  showToast._timer = setTimeout(() => el.classList.remove('show'), 2600);
}

function openModal(id) {
  const el = document.getElementById(id);
  if (el) el.style.display = 'flex';
}

function closeModal(id) {
  if (id === 'modalFicha') {
    closeFichaModal();
    return;
  }
  const el = document.getElementById(id);
  if (el) el.style.display = 'none';
}

// Cerrar modales al pulsar fuera del contenido
document.addEventListener('click', (e) => {
  if (e.target && e.target.classList && e.target.classList.contains('modal')) {
    if (e.target.id === 'modalFicha') {
      closeFichaModal();
    } else {
      e.target.style.display = 'none';
    }
  }
});

// =========================================================================
// ZONA HORARIA AUTOMÁTICA (Ubicación activa / dispositivo, compatible mundial)
// =========================================================================
let currentLocationTimeZone = null;

function getActiveTimeZone() {
  if (currentLocationTimeZone) return currentLocationTimeZone;
  try {
    const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
    if (tz) return tz;
  } catch (_e) {}
  return 'Europe/Madrid';
}

function getMadridOffsetHours(year, month, day) {
  const activeTz = getActiveTimeZone();
  try {
    const probe = new Date(Date.UTC(year, month - 1, day, 12, 0, 0));
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone: activeTz,
      timeZoneName: 'shortOffset'
    }).formatToParts(probe);
    const tzPart = parts.find(p => p.type === 'timeZoneName')?.value || 'GMT+0';
    if (/^(GMT|UTC)$/i.test(tzPart.trim())) return 0;
    const m = tzPart.match(/(?:GMT|UTC)([+-]\d+)(?::(\d+))?/i);
    if (m) {
      const h = parseInt(m[1], 10);
      const mins = m[2] ? parseInt(m[2], 10) : 0;
      return h >= 0 ? h + mins / 60 : h - mins / 60;
    }
  } catch (_e) {}
  return -new Date(year, month - 1, day, 12, 0, 0).getTimezoneOffset() / 60;
}

function getMadridNowParts() {
  const now = new Date();
  const fmt = new Intl.DateTimeFormat('en-CA', {
    timeZone: getActiveTimeZone(),
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  });
  const parts = {};
  fmt.formatToParts(now).forEach(p => { parts[p.type] = p.value; });
  const year = parseInt(parts.year, 10);
  const month = parseInt(parts.month, 10);
  const day = parseInt(parts.day, 10);
  let hour = parseInt(parts.hour, 10);
  if (hour === 24) hour = 0;
  const minute = parseInt(parts.minute, 10);
  const dateStr = `${parts.year}-${parts.month}-${parts.day}`;
  return { year, month, day, hour, minute, dateStr };
}

function getDayOfYear(year, month, day) {
  const start = Date.UTC(year, 0, 0);
  const cur = Date.UTC(year, month - 1, day);
  return Math.floor((cur - start) / 86400000);
}

function parseYmd(dateStr) {
  const [y, m, d] = dateStr.split('-').map(Number);
  return { year: y, month: m, day: d };
}

function addDaysYmd(dateStr, delta) {
  const { year, month, day } = parseYmd(dateStr);
  const dt = new Date(Date.UTC(year, month - 1, day + delta));
  return `${dt.getUTCFullYear()}-${String(dt.getUTCMonth() + 1).padStart(2, '0')}-${String(dt.getUTCDate()).padStart(2, '0')}`;
}

function fmtMins(m) {
  const norm = ((m % 1440) + 1440) % 1440;
  return `${String(Math.floor(norm / 60)).padStart(2, '0')}:${String(norm % 60).padStart(2, '0')}`;
}

// =========================================================================
// CÁLCULOS ASTRONÓMICOS 100% IDÉNTICOS A MainActivityHelper (Kotlin)
// =========================================================================
function calculateSunTimesStatic(dateStr, lat, lon) {
  const { year, month, day } = parseYmd(dateStr);
  const latRad = lat * Math.PI / 180.0;
  const dayOfYear = getDayOfYear(year, month, day);
  const declination = 23.44 * Math.sin((360.0 * (284 + dayOfYear) / 365.0) * Math.PI / 180.0);
  const declRad = declination * Math.PI / 180.0;
  const cosHourAngle = Math.max(-1.0, Math.min(1.0, -Math.tan(latRad) * Math.tan(declRad)));
  const hourAngle = Math.acos(cosHourAngle) * 180.0 / Math.PI;
  const solarNoonUtc = 12.0 - (lon / 15.0);
  const tzOffset = getMadridOffsetHours(year, month, day);

  const sunriseDecimal = solarNoonUtc - (hourAngle / 15.0) + tzOffset;
  const sunsetDecimal = solarNoonUtc + (hourAngle / 15.0) + tzOffset;

  const srH = Math.max(0, Math.min(23, Math.trunc(sunriseDecimal)));
  const srM = Math.max(0, Math.min(59, Math.trunc((sunriseDecimal - srH) * 60)));
  const ssH = Math.max(0, Math.min(23, Math.trunc(sunsetDecimal)));
  const ssM = Math.max(0, Math.min(59, Math.trunc((sunsetDecimal - ssH) * 60)));

  return {
    sunriseHour: srH,
    sunriseMin: srM,
    sunriseTotalMins: srH * 60 + srM,
    sunsetHour: ssH,
    sunsetMin: ssM,
    sunsetTotalMins: ssH * 60 + ssM
  };
}

function toDaysJ2000(epochSec) {
  return (epochSec - 946728000.0) / 86400.0;
}

function getMoonAltAz(epochSec, lat, lon) {
  const d = toDaysJ2000(epochSec);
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

function getMoonIlluminationAndPhase(epochSec) {
  const d = toDaysJ2000(epochSec);
  const D = (297.850 + 12.190749 * d) % 360.0;
  const normD = D < 0 ? D + 360.0 : D;
  const rawIllum = (1.0 - Math.cos(normD * Math.PI / 180.0)) / 2.0 * 100.0;
  const illum = Number.isNaN(rawIllum) ? 50 : Math.max(0, Math.min(100, Math.round(rawIllum)));
  return { illum, phaseAngle: normD };
}

function calculateAccurateMoonData(dateStr, lat, lon) {
  const { year, month, day } = parseYmd(dateStr);
  const tzOffset = getMadridOffsetHours(year, month, day);
  const startOfDayEpochSec = Date.UTC(year, month - 1, day, 0, 0, 0) / 1000.0 - tzOffset * 3600.0;

  let riseMins = -1;
  let setMins = -1;
  let riseAz = 90;

  let prevAlt = getMoonAltAz(startOfDayEpochSec, lat, lon).alt;
  const stepMins = 5;
  for (let m = stepMins; m <= 24 * 60; m += stepMins) {
    const tSec = startOfDayEpochSec + m * 60;
    const { alt, az } = getMoonAltAz(tSec, lat, lon);
    if (prevAlt <= 0.0 && alt > 0.0 && riseMins === -1) {
      const denom = alt - prevAlt;
      const frac = Math.abs(denom) > 1e-6 ? Math.max(0.0, Math.min(1.0, -prevAlt / denom)) : 0.0;
      riseMins = Math.round((m - stepMins) + frac * stepMins);
      riseAz = Number.isNaN(az) ? 90 : Math.round(az);
    }
    if (prevAlt >= 0.0 && alt < 0.0 && setMins === -1) {
      const denom = prevAlt - alt;
      const frac = Math.abs(denom) > 1e-6 ? Math.max(0.0, Math.min(1.0, prevAlt / denom)) : 0.0;
      setMins = Math.round((m - stepMins) + frac * stepMins);
    }
    prevAlt = alt;
  }

  const midDaySec = startOfDayEpochSec + 12 * 3600;
  const { illum, phaseAngle } = getMoonIlluminationAndPhase(midDaySec);

  let phaseName, phaseEmoji;
  if (illum < 3) { phaseName = 'Nueva'; phaseEmoji = '🌑'; }
  else if (phaseAngle < 180.0 && illum < 45) { phaseName = 'Creciente'; phaseEmoji = '🌒'; }
  else if (phaseAngle < 180.0 && illum >= 45 && illum <= 55) { phaseName = 'Cuarto Creciente'; phaseEmoji = '🌓'; }
  else if (phaseAngle < 180.0) { phaseName = 'Gibosa Creciente'; phaseEmoji = '🌔'; }
  else if (illum > 97) { phaseName = 'Llena'; phaseEmoji = '🌕'; }
  else if (phaseAngle >= 180.0 && illum > 55) { phaseName = 'Gibosa Menguante'; phaseEmoji = '🌖'; }
  else if (phaseAngle >= 180.0 && illum >= 45 && illum <= 55) { phaseName = 'Cuarto Menguante'; phaseEmoji = '🌗'; }
  else { phaseName = 'Menguante'; phaseEmoji = '🌘'; }

  const rH = riseMins >= 0 ? Math.max(0, Math.min(23, Math.floor(riseMins / 60))) : 0;
  const rM = riseMins >= 0 ? Math.max(0, Math.min(59, riseMins % 60)) : 0;
  const sH = setMins >= 0 ? Math.max(0, Math.min(23, Math.floor(setMins / 60))) : 0;
  const sM = setMins >= 0 ? Math.max(0, Math.min(59, setMins % 60)) : 0;

  return {
    phaseName,
    phaseEmoji,
    illumination: illum,
    riseHour: rH,
    riseMin: rM,
    riseTotalMins: riseMins,
    riseTimeStr: riseMins >= 0 ? `${String(rH).padStart(2, '0')}:${String(rM).padStart(2, '0')}` : '--:--',
    riseAzimuth: riseAz,
    setHour: sH,
    setMin: sM,
    setTotalMins: setMins,
    setTimeStr: setMins >= 0 ? `${String(sH).padStart(2, '0')}:${String(sM).padStart(2, '0')}` : '--:--',
    startOfDayEpochSec
  };
}

function azimuthToCardinal(az) {
  const dirs = isWebEnglish()
    ? ['N', 'NNE', 'NE', 'ENE', 'E', 'ESE', 'SE', 'SSE', 'S', 'SSW', 'SW', 'WSW', 'W', 'WNW', 'NW', 'NNW']
    : ['N', 'NNE', 'NE', 'ENE', 'E', 'ESE', 'SE', 'SSE', 'S', 'SSO', 'SO', 'OSO', 'O', 'ONO', 'NO', 'NNO'];
  let idx = Math.round((az % 360) / 22.5) % 16;
  if (idx < 0) idx += 16;
  return `${az}° ${dirs[idx]}`;
}

function getSunAltAzWeb(epochSec, lat, lon) {
  const d = (epochSec / 86400.0) - 10957.5;
  const rad = Math.PI / 180.0;
  const deg = 180.0 / Math.PI;
  const g = (357.529 + 0.98560028 * d) * rad;
  const q = 280.459 + 0.98564736 * d;
  const L = (q + 1.915 * Math.sin(g) + 0.020 * Math.sin(2.0 * g)) * rad;
  const e = (23.439 - 0.00000036 * d) * rad;
  const ra = Math.atan2(Math.cos(e) * Math.sin(L), Math.cos(L));
  const dec = Math.asin(Math.sin(e) * Math.sin(L));
  const gmst = (280.46061837 + 360.98564736629 * d) * rad;
  const H = gmst + lon * rad - ra;
  const latRad = lat * rad;
  const sinAlt = Math.sin(latRad) * Math.sin(dec) + Math.cos(latRad) * Math.cos(dec) * Math.cos(H);
  const alt = Math.asin(Math.max(-1.0, Math.min(1.0, sinAlt))) * deg;
  const y = Math.sin(H);
  const x = Math.cos(H) * Math.sin(latRad) - Math.tan(dec) * Math.cos(latRad);
  const az = ((Math.atan2(y, x) * deg) + 180.0 + 360.0) % 360.0;
  return { alt, az };
}

function calculateSunAzimuthsWeb(dateStr, lat, lon) {
  const sun = calculateSunTimesStatic(dateStr, lat, lon);
  const { year, month, day } = parseYmd(dateStr);
  const tzOffset = getMadridOffsetHours(year, month, day);
  const startSec = Date.UTC(year, month - 1, day, 0, 0, 0) / 1000.0 - tzOffset * 3600.0;
  const srAz = sun.sunriseTotalMins >= 0 ? getSunAltAzWeb(startSec + sun.sunriseTotalMins * 60, lat, lon).az : null;
  const ssAz = sun.sunsetTotalMins >= 0 ? getSunAltAzWeb(startSec + sun.sunsetTotalMins * 60, lat, lon).az : null;
  return {
    sunriseAzDeg: srAz,
    sunsetAzDeg: ssAz,
    sunriseTimeStr: fmtMins(sun.sunriseTotalMins),
    sunsetTimeStr: fmtMins(sun.sunsetTotalMins)
  };
}

// =========================================================================
// VENTANA CONFIGURABLE DE FOTO LUNAR (100% igual a MainActivityHelper)
// =========================================================================
function getLunarPhotoWindow() {
  const srBeforeH = Math.max(0, Math.min(12, getNumCfg('lunar_sunrise_before_hours', DEFAULT_LUNAR_WINDOW_HOURS)));
  const srAfterH = Math.max(0, Math.min(12, getNumCfg('lunar_sunrise_after_hours', DEFAULT_LUNAR_WINDOW_HOURS)));
  const ssBeforeH = Math.max(0, Math.min(12, getNumCfg('lunar_sunset_before_hours', DEFAULT_LUNAR_WINDOW_HOURS)));
  const ssAfterH = Math.max(0, Math.min(12, getNumCfg('lunar_sunset_after_hours', DEFAULT_LUNAR_WINDOW_HOURS)));
  return {
    sunriseBeforeMins: Math.round(srBeforeH * 60),
    sunriseAfterMins: Math.round(srAfterH * 60),
    sunsetBeforeMins: Math.round(ssBeforeH * 60),
    sunsetAfterMins: Math.round(ssAfterH * 60),
    isMoonriseGood(riseMins, sunsetMins) {
      if (riseMins < 0) return false;
      let diff = riseMins - sunsetMins;
      if (diff < -720) diff += 1440;
      else if (diff > 720) diff -= 1440;
      return diff >= -this.sunsetBeforeMins && diff <= this.sunsetAfterMins;
    },
    isMoonsetGood(setMins, sunriseMins) {
      if (setMins < 0) return false;
      let diff = setMins - sunriseMins;
      if (diff < -720) diff += 1440;
      else if (diff > 720) diff -= 1440;
      return diff >= -this.sunriseBeforeMins && diff <= this.sunriseAfterMins;
    }
  };
}

// =========================================================================
// MAREAS 100% IDÉNTICAS A MainActivity.kt (API Marina + Interpolación + Fallback)
// =========================================================================
const COAST_POINTS = [
  { name: 'Cádiz / San Fernando / Chiclana', lat: 36.4600, lon: -6.1800, marineLat: 36.4500, marineLon: -6.2800 },
  { name: 'Bahía de Algeciras', lat: 36.1400, lon: -5.4500, marineLat: 36.1200, marineLon: -5.4000 },
  { name: 'Costa de la Luz (Tarifa/Zahara)', lat: 36.0100, lon: -5.6000, marineLat: 36.0000, marineLon: -5.6500 },
  { name: 'Costa Noroeste (Sanlúcar/Rota)', lat: 36.7800, lon: -6.3500, marineLat: 36.7500, marineLon: -6.4200 }
];

function getNearestCoastPoint(lat, lon) {
  const R = 6371.0;
  const toRad = Math.PI / 180.0;
  for (const cp of COAST_POINTS) {
    const dLat = (cp.lat - lat) * toRad;
    const dLon = (cp.lon - lon) * toRad;
    const a = Math.sin(dLat / 2) ** 2 + Math.cos(lat * toRad) * Math.cos(cp.lat * toRad) * Math.sin(dLon / 2) ** 2;
    const dist = 2.0 * R * Math.asin(Math.sqrt(a));
    if (dist <= 15.0) return cp;
  }
  return null;
}

async function fetchOpenMeteoMarine(lat, lon) {
  const tides = {};
  const dailySummary = {};
  const coast = getNearestCoastPoint(lat, lon);
  if (!coast) return { tides, dailySummary };

  try {
    const url = `https://marine-api.open-meteo.com/v1/marine?latitude=${coast.marineLat}&longitude=${coast.marineLon}&hourly=sea_level_height_msl,wave_height,wave_period,sea_surface_temperature&timezone=auto&forecast_days=4`;
    const resp = await fetch(url);
    if (!resp.ok) return { tides, dailySummary };
    const json = await resp.json();
    const hourly = json.hourly;
    if (!hourly || !hourly.time) return { tides, dailySummary };

    const times = hourly.time;
    const heights = hourly.sea_level_height_msl;
    const waves = hourly.wave_height;
    const periods = hourly.wave_period;
    const waterTemps = hourly.sea_surface_temperature;
    const n = times.length;

    const waterByDay = {};
    const waveByDay = {};
    const periodByDay = {};
    for (let i = 0; i < n; i++) {
      const d = times[i].substring(0, 10);
      if (waterTemps && waterTemps[i] != null && !Number.isNaN(waterTemps[i])) {
        (waterByDay[d] = waterByDay[d] || []).push(waterTemps[i]);
      }
      if (waves && waves[i] != null && !Number.isNaN(waves[i])) {
        (waveByDay[d] = waveByDay[d] || []).push(waves[i]);
      }
      if (periods && periods[i] != null && !Number.isNaN(periods[i])) {
        (periodByDay[d] = periodByDay[d] || []).push(periods[i]);
      }
    }
    const allDays = new Set([...Object.keys(waterByDay), ...Object.keys(waveByDay)]);
    for (const d of allDays) {
      const parts = [];
      if (waterByDay[d] && waterByDay[d].length) {
        const avgW = waterByDay[d].reduce((a, b) => a + b, 0) / waterByDay[d].length;
        parts.push(`Agua ${avgW.toFixed(1)}°C`);
      }
      if (waveByDay[d] && waveByDay[d].length) {
        const maxH = Math.max(...waveByDay[d]);
        const pArr = periodByDay[d];
        const pBit = (pArr && pArr.length) ? ` (${Math.round(pArr.reduce((a, b) => a + b, 0) / pArr.length)} s)` : '';
        parts.push(`Oleaje ${maxH.toFixed(1)} m${pBit}`);
      }
      if (parts.length) {
        dailySummary[d] = `🌊 Mar (${coast.name}): ${parts.join(' • ')}`;
      }
    }

    if (heights) {
      for (let i = 1; i < n - 1; i++) {
        const y1 = heights[i - 1];
        const y2 = heights[i];
        const y3 = heights[i + 1];
        if (y1 == null || y2 == null || y3 == null || Number.isNaN(y1) || Number.isNaN(y2) || Number.isNaN(y3)) continue;

        const isHigh = (y2 > y1 && y2 >= y3) || (y2 >= y1 && y2 > y3);
        const isLow = (y2 < y1 && y2 <= y3) || (y2 <= y1 && y2 < y3);
        if (!isHigh && !isLow) continue;

        const denom = (y1 - 2.0 * y2 + y3);
        const deltaHours = Math.abs(denom) > 1e-5 ? Math.max(-0.5, Math.min(0.5, 0.5 * (y1 - y3) / denom)) : 0.0;
        const peakVal = y2 - 0.25 * (y1 - y3) * deltaHours;

        const tStr = times[i];
        let eventDate = tStr.substring(0, 10);
        const baseHour = parseInt(tStr.substring(11, 13), 10) || 0;
        const baseMin = parseInt(tStr.substring(14, 16), 10) || 0;

        let exactMins = baseHour * 60 + baseMin + Math.round(deltaHours * 60.0);
        if (exactMins < 0) {
          exactMins += 1440;
          eventDate = addDaysYmd(eventDate, -1);
        } else if (exactMins >= 1440) {
          exactMins -= 1440;
          eventDate = addDaysYmd(eventDate, 1);
        }

        const fH = Math.max(0, Math.min(23, Math.floor(exactMins / 60)));
        const fM = Math.max(0, Math.min(59, exactMins % 60));
        const title = isHigh ? 'Pleamar' : 'Bajamar';
        const sign = peakVal >= 0 ? '+' : '';
        const heightFormatted = `${sign}${peakVal.toFixed(2)} m`;

        if (!tides[eventDate]) tides[eventDate] = [];
        const dup = tides[eventDate].some(it => Math.abs(it.sortMinute - exactMins) < 120 && it.title === title);
        if (!dup) {
          tides[eventDate].push({
            sortMinute: exactMins,
            timeStr: `${String(fH).padStart(2, '0')}:${String(fM).padStart(2, '0')}`,
            title,
            details: `Nivel: ${heightFormatted}`,
            iconEmoji: isHigh ? '🌊' : '🏖️',
            isAstro: true,
            isTide: true,
            isMoon: false,
            isGoodPhoto: false
          });
        }
      }
    }
  } catch (_e) {}
  return { tides, dailySummary };
}

function buildFallbackTidesForDay(dateStr) {
  const { year, month, day } = parseYmd(dateStr);
  const dayOfYear = getDayOfYear(year, month, day);
  const tideShift = (dayOfYear * 50) % 720;
  const pleamar1 = (330 + tideShift) % 1440;
  const bajamar1 = (pleamar1 + 372) % 1440;
  const pleamar2 = (bajamar1 + 372) % 1440;
  const bajamar2 = (pleamar2 + 372) % 1440;

  return [
    { sortMinute: pleamar1, timeStr: fmtMins(pleamar1), title: 'Pleamar', details: '', iconEmoji: '🌊', isAstro: true, isTide: true, isMoon: false, isGoodPhoto: false },
    { sortMinute: bajamar1, timeStr: fmtMins(bajamar1), title: 'Bajamar', details: '', iconEmoji: '🏖️', isAstro: true, isTide: true, isMoon: false, isGoodPhoto: false },
    { sortMinute: pleamar2, timeStr: fmtMins(pleamar2), title: 'Pleamar', details: '', iconEmoji: '🌊', isAstro: true, isTide: true, isMoon: false, isGoodPhoto: false },
    { sortMinute: bajamar2, timeStr: fmtMins(bajamar2), title: 'Bajamar', details: '', iconEmoji: '🏖️', isAstro: true, isTide: true, isMoon: false, isGoodPhoto: false }
  ];
}

// =========================================================================
// EMBALSES DE ESPAÑA (Boletín Hidrológico Semanal oficial del MITECO)
// =========================================================================
const MITECO_CACHE_KEY = 'miteco_embalses_cache_v1';
let mitecoReservoirsData = null;
let mitecoReservoirsPromise = null;

const PROVINCE_GEO_INDEX = [
  { provinceName: 'Almería', lat: 36.84, lon: -2.46, aliases: [] },
  { provinceName: 'Cádiz', lat: 36.53, lon: -5.85, aliases: ['medina', 'sidonia', 'jerez', 'chiclana', 'san fernando', 'tarifa', 'algeciras', 'puerto de santa maria', 'puerto real', 'rota', 'sanlucar', 'ubrique', 'conil', 'barbate', 'arcos', 'vejer', 'la linea', 'chipiona'] },
  { provinceName: 'Córdoba', lat: 37.88, lon: -4.78, aliases: ['lucena', 'puente genil', 'montilla'] },
  { provinceName: 'Granada', lat: 37.18, lon: -3.60, aliases: ['motril', 'almunecar', 'baza', 'guadix'] },
  { provinceName: 'Huelva', lat: 37.26, lon: -6.94, aliases: ['lepe', 'almonte', 'ayamonte', 'aracena'] },
  { provinceName: 'Jaén', lat: 37.77, lon: -3.79, aliases: ['linares', 'ubeda', 'andujar', 'baeza', 'cazorla'] },
  { provinceName: 'Málaga', lat: 36.72, lon: -4.42, aliases: ['marbella', 'fuengirola', 'torremolinos', 'estepona', 'ronda', 'antequera', 'velez'] },
  { provinceName: 'Sevilla', lat: 37.39, lon: -5.98, aliases: ['dos hermanas', 'alcala de guadaira', 'utrera', 'ecija', 'carmona'] },
  { provinceName: 'Huesca', lat: 42.14, lon: -0.41, aliases: ['jaca', 'barbastro', 'monzon'] },
  { provinceName: 'Teruel', lat: 40.35, lon: -1.11, aliases: ['alcaniz'] },
  { provinceName: 'Zaragoza', lat: 41.65, lon: -0.89, aliases: ['calatayud', 'caspe'] },
  { provinceName: 'Asturias', lat: 43.36, lon: -5.85, aliases: ['oviedo', 'gijon', 'aviles'] },
  { provinceName: 'Cantabria', lat: 43.18, lon: -4.03, aliases: ['santander', 'torrelavega', 'laredo'] },
  { provinceName: 'Ávila', lat: 40.66, lon: -4.70, aliases: [] },
  { provinceName: 'Burgos', lat: 42.34, lon: -3.70, aliases: ['aranda de duero', 'miranda de ebro'] },
  { provinceName: 'León', lat: 42.60, lon: -5.57, aliases: ['ponferrada', 'astorga'] },
  { provinceName: 'Palencia', lat: 42.01, lon: -4.53, aliases: [] },
  { provinceName: 'Salamanca', lat: 40.97, lon: -5.66, aliases: ['bejar', 'ciudad rodrigo'] },
  { provinceName: 'Segovia', lat: 40.95, lon: -4.12, aliases: [] },
  { provinceName: 'Soria', lat: 41.76, lon: -2.47, aliases: [] },
  { provinceName: 'Valladolid', lat: 41.65, lon: -4.72, aliases: [] },
  { provinceName: 'Zamora', lat: 41.50, lon: -5.74, aliases: ['benavente'] },
  { provinceName: 'Albacete', lat: 38.99, lon: -1.86, aliases: ['hellin', 'almansa'] },
  { provinceName: 'Ciudad Real', lat: 38.99, lon: -3.93, aliases: ['puertollano', 'tomelloso', 'valdepenas'] },
  { provinceName: 'Cuenca', lat: 40.07, lon: -2.14, aliases: ['tarancon'] },
  { provinceName: 'Guadalajara', lat: 40.63, lon: -3.16, aliases: [] },
  { provinceName: 'Toledo', lat: 39.86, lon: -4.02, aliases: ['talavera'] },
  { provinceName: 'Barcelona', lat: 41.39, lon: 2.17, aliases: ['sabadell', 'terrassa', 'badalona', 'mataro', 'manresa', 'vic'] },
  { provinceName: 'Girona', lat: 41.98, lon: 2.82, aliases: ['gerona', 'figueres', 'blanes'] },
  { provinceName: 'Lleida', lat: 41.62, lon: 0.62, aliases: ['lerida'] },
  { provinceName: 'Tarragona', lat: 41.12, lon: 1.25, aliases: ['reus', 'tortosa'] },
  { provinceName: 'Madrid', lat: 40.42, lon: -3.70, aliases: ['mostoles', 'alcala de henares', 'fuenlabrada', 'leganes', 'getafe', 'alcorcon', 'torrejon', 'aranjuez'] },
  { provinceName: 'Alicante', lat: 38.35, lon: -0.48, aliases: ['javea', 'xabia', 'denia', 'benidorm', 'calpe', 'altea', 'elche', 'elx', 'torrevieja', 'orihuela', 'alcoy'] },
  { provinceName: 'Castellón', lat: 39.99, lon: -0.05, aliases: ['castello', 'vila real', 'vinaros'] },
  { provinceName: 'Valencia', lat: 39.47, lon: -0.38, aliases: ['gandia', 'sagunto', 'paterna', 'torrent', 'xativa'] },
  { provinceName: 'Badajoz', lat: 38.88, lon: -6.97, aliases: ['merida', 'don benito', 'almendralejo', 'zafra'] },
  { provinceName: 'Cáceres', lat: 39.48, lon: -6.37, aliases: ['plasencia', 'navalmoral', 'trujillo'] },
  { provinceName: 'A Coruña', lat: 43.37, lon: -8.40, aliases: ['la coruna', 'coruna', 'santiago de compostela', 'ferrol'] },
  { provinceName: 'Lugo', lat: 43.01, lon: -7.56, aliases: ['monforte'] },
  { provinceName: 'Ourense', lat: 42.34, lon: -7.86, aliases: ['orense'] },
  { provinceName: 'Pontevedra', lat: 42.43, lon: -8.64, aliases: ['vigo', 'vilagarcia'] },
  { provinceName: 'La Rioja', lat: 42.47, lon: -2.45, aliases: ['logrono', 'calahorra', 'haro'] },
  { provinceName: 'Navarra', lat: 42.82, lon: -1.64, aliases: ['pamplona', 'iruna', 'tudela'] },
  { provinceName: 'Álava', lat: 42.85, lon: -2.67, aliases: ['araba', 'vitoria', 'gasteiz'] },
  { provinceName: 'Guipúzcoa', lat: 43.32, lon: -1.98, aliases: ['gipuzkoa', 'san sebastian', 'donostia', 'irun', 'bilbao', 'vizcaya', 'bizkaia'] },
  { provinceName: 'Murcia', lat: 37.99, lon: -1.13, aliases: ['cartagena', 'lorca', 'molina de segura', 'cieza'] }
];

function normalizeText(str) {
  return (str || '').toLowerCase().trim().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
}

function formatHm3(val) {
  const n = Number(val) || 0;
  return Number.isInteger(n) ? String(n) : n.toFixed(1).replace('.', ',');
}

function formatPctEs(val) {
  const n = Number(val) || 0;
  return `${n.toFixed(1).replace('.', ',')}%`;
}

function getReservoirPct(res) {
  return res.capacityHm3 > 0 ? Math.max(0, Math.min(100, Math.round((res.storedHm3 / res.capacityHm3) * 100))) : 0;
}

function getReservoirStatus(pct) {
  if (pct > 70) return 'Normal / Abundante';
  if (pct > 40) return 'Normal / Estable';
  if (pct > 20) return 'Reserva Baja';
  return 'Pre Alerta / Sequía';
}

function getReservoirBarColor(pct) {
  if (pct <= 20) return '#E53E3E';
  if (pct <= 40) return '#DD6B20';
  return '#3182CE';
}

async function ensureMitecoReservoirsLoaded(forceRefresh = false) {
  if (!forceRefresh && mitecoReservoirsData) return mitecoReservoirsData;
  if (!forceRefresh && mitecoReservoirsPromise) return mitecoReservoirsPromise;

  const url = forceRefresh ? `./embalses.json?t=${Date.now()}` : './embalses.json';
  const task = (async () => {
    try {
      const resp = await fetch(url, { cache: 'no-cache' });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const json = await resp.json();
      if (json && Array.isArray(json.communities) && json.communities.length > 0) {
        mitecoReservoirsData = json;
        try { localStorage.setItem(MITECO_CACHE_KEY, JSON.stringify(json)); } catch (_) {}
        return json;
      }
    } catch (_) {
      // Fallback a caché local si no hay conexión
      try {
        const cached = localStorage.getItem(MITECO_CACHE_KEY);
        if (cached) {
          const parsed = JSON.parse(cached);
          if (parsed && Array.isArray(parsed.communities)) {
            mitecoReservoirsData = parsed;
            return parsed;
          }
        }
      } catch (_) {}
    }
    return mitecoReservoirsData;
  })();

  mitecoReservoirsPromise = task;
  const res = await task;
  if (mitecoReservoirsPromise === task) mitecoReservoirsPromise = null;
  return res;
}

function resolveProvinceNameForLocation(city, lat, lon) {
  const cleanCity = normalizeText(city);
  if (cleanCity) {
    for (const p of PROVINCE_GEO_INDEX) {
      const cleanProv = normalizeText(p.provinceName);
      if (cleanCity === cleanProv || cleanCity.includes(cleanProv)) return p.provinceName;
    }
    for (const p of PROVINCE_GEO_INDEX) {
      if (p.aliases.some(a => cleanCity === a || cleanCity.includes(a))) return p.provinceName;
    }
  }
  const latNum = Number(lat);
  const lonNum = Number(lon);
  if (!Number.isNaN(latNum) && !Number.isNaN(lonNum) && latNum >= 35.0 && latNum <= 44.5 && lonNum >= -10.5 && lonNum <= 5.0) {
    const cosLat = Math.cos((latNum * Math.PI) / 180);
    let best = null;
    let bestDist = Infinity;
    for (const p of PROVINCE_GEO_INDEX) {
      const dLat = p.lat - latNum;
      const dLon = (p.lon - lonNum) * cosLat;
      const d = Math.hypot(dLat, dLon);
      if (d < bestDist) {
        bestDist = d;
        best = p.provinceName;
      }
    }
    if (best) return best;
  }
  return 'Cádiz';
}

function findProvinceDataForCity(city, lat = currentLat, lon = currentLon) {
  if (!mitecoReservoirsData || !Array.isArray(mitecoReservoirsData.communities)) return null;
  const targetName = normalizeText(resolveProvinceNameForLocation(city, lat, lon));
  for (const comm of mitecoReservoirsData.communities) {
    for (const prov of comm.provinces) {
      if (normalizeText(prov.provinceName) === targetName) return prov;
    }
  }
  return mitecoReservoirsData.communities[0]?.provinces?.[0] || null;
}

const FICHA_TILE_MAP = {
  cardDailySummary: 'tileSummary',
  cardWarnings: 'tileWarnings',
  cardEmbalses: 'tileEmbalses',
  cardAirQuality: 'tileAirQuality',
  cardEarthquakes: 'tileEarthquakes'
};

let activeFichaCardId = null;

function restoreActiveFichaCard() {
  if (!activeFichaCardId) return;
  const host = document.getElementById('fichasDataHost');
  const card = document.getElementById(activeFichaCardId);
  if (host && card) {
    host.appendChild(card);
  }
  activeFichaCardId = null;
}

function openFichaModal(cardId) {
  restoreActiveFichaCard();
  const card = document.getElementById(cardId);
  const slot = document.getElementById('modalFichaSlot');
  const titleEl = document.getElementById('modalFichaTitle');
  if (!card || !slot) return;

  const titleByCard = {
    cardDailySummary: tr('📋 Resumen del día', '📋 Daily Summary'),
    cardWarnings: tr('⚠️ Avisos AEMET', '⚠️ AEMET Warnings'),
    cardEmbalses: tr('💧 Embalses', '💧 Reservoirs'),
    cardAirQuality: tr('🌫️ Aire, Calima y Polen', '🌫️ Air Quality & Pollen'),
    cardEarthquakes: tr('🌋 Terremotos', '🌋 Earthquakes')
  };
  if (titleEl) {
    titleEl.textContent = titleByCard[cardId] || card.querySelector('.collapsible-title')?.textContent || tr('Ficha', 'Details');
  }
  const body = card.querySelector('.collapsible-body');
  if (body) body.style.display = 'block';

  slot.innerHTML = '';
  slot.appendChild(card);
  activeFichaCardId = cardId;
  openModal('modalFicha');

  if (cardId === 'cardAirQuality' && !airQualityLoadedOnce) {
    loadAirQualityForCurrentLocation(false);
  }
}

function closeFichaModal() {
  restoreActiveFichaCard();
  const modal = document.getElementById('modalFicha');
  if (modal) modal.style.display = 'none';
}

function setCardStatusColor(cardId, level) {
  const el = document.getElementById(cardId);
  if (el) {
    el.classList.remove(
      'card-status-ok', 'card-status-warn', 'card-status-alert', 'card-status-info',
      'card-warnings-ok', 'card-warnings-alert',
      'card-quakes-warn', 'card-quakes-alert'
    );
    if (level === 'alert') el.classList.add('card-status-alert');
    else if (level === 'warn') el.classList.add('card-status-warn');
    else if (level === 'info') el.classList.add('card-status-info');
    else el.classList.add('card-status-ok');
  }

  const tileId = FICHA_TILE_MAP[cardId];
  const tileEl = tileId ? document.getElementById(tileId) : null;
  if (tileEl) {
    tileEl.classList.remove('tile-status-ok', 'tile-status-warn', 'tile-status-alert', 'tile-status-info');
    if (level === 'alert') tileEl.classList.add('tile-status-alert');
    else if (level === 'warn') tileEl.classList.add('tile-status-warn');
    else if (level === 'info') tileEl.classList.add('tile-status-info');
    else tileEl.classList.add('tile-status-ok');
  }
}

async function renderProvinceReservoirsCard(city, forceRefresh = false) {
  const titleEl = document.getElementById('embalsesCardTitle');
  const bodyEl = document.getElementById('embalsesBody');
  const provNameGuess = resolveProvinceNameForLocation(city, currentLat, currentLon);

  if (!mitecoReservoirsData || forceRefresh) {
    if (titleEl) titleEl.textContent = `💧 Embalses (${provNameGuess})`;
    if (bodyEl) {
      bodyEl.innerHTML = `<div class="reservoir-status" style="margin-left:0;">Cargando boletín oficial MITECO...</div>`;
    }
    await ensureMitecoReservoirsLoaded(forceRefresh);
  }

  const prov = findProvinceDataForCity(city, currentLat, currentLon);
  if (!prov || !Array.isArray(prov.reservoirs) || prov.reservoirs.length === 0) {
    setCardStatusColor('cardEmbalses', 'ok');
    if (bodyEl) {
      bodyEl.innerHTML = `<div class="reservoir-status" style="margin-left:0;">No se pudieron cargar los datos de embalses del MITECO.</div>`;
    }
    return;
  }

  const provPct = typeof prov.percentage === 'number'
    ? prov.percentage
    : (prov.capacityHm3 > 0 ? (prov.storedHm3 / prov.capacityHm3) * 100 : 0);
  // Referencia Planes Especiales de Sequía / ACA (media provincial): <= 25% Sequía (rojo), <= 40% Prealerta (ámbar)
  const isDrought = provPct <= 25;
  const isPrealert = !isDrought && provPct <= 40;

  setCardStatusColor('cardEmbalses', isDrought ? 'alert' : (isPrealert ? 'warn' : 'ok'));
  const pctLabel = formatPctEs(provPct);
  if (titleEl) {
    const resLabel = tr('💧 Embalses', '💧 Reservoirs');
    if (isDrought) {
      titleEl.textContent = `${resLabel} (${prov.provinceName}) • ${tr('Sequía', 'Drought')} (${pctLabel})`;
    } else if (isPrealert) {
      titleEl.textContent = `${resLabel} (${prov.provinceName}) • ${tr('Prealerta', 'Drought watch')} (${pctLabel})`;
    } else {
      titleEl.textContent = `${resLabel} (${prov.provinceName}) • ${pctLabel}`;
    }
  }
  if (!bodyEl) return;

  const updatedDate = mitecoReservoirsData?.updatedDate || 'Sin fecha';
  const sourceLabel = mitecoReservoirsData?.source || 'MITECO';

  let html = `
    <div class="reservoir-summary-box">
      <div class="reservoir-summary-total">Total ${prov.provinceName}: ${formatHm3(prov.storedHm3)} / ${formatHm3(prov.capacityHm3)} hm³ (${pctLabel})</div>
      <div class="reservoir-summary-date">📅 Datos actualizados: ${updatedDate} · ${sourceLabel}</div>
    </div>
  `;

  for (const res of prov.reservoirs) {
    const pct = getReservoirPct(res);
    const status = getReservoirStatus(pct);
    const barColor = getReservoirBarColor(pct);
    html += `
      <div class="reservoir-item">
        <div class="reservoir-title">• ${res.name}: ${formatHm3(res.storedHm3)} hm³ (${pct}%)</div>
        <div class="reservoir-status">${status} (Capacidad: ${formatHm3(res.capacityHm3)} hm³)</div>
        <div class="reservoir-bar-track"><div class="reservoir-bar-fill" style="width:${pct}%; background:${barColor};"></div></div>
      </div>
    `;
  }

  html += `
    <div class="reservoir-footer-actions">
      <button type="button" class="reservoir-link-btn" onclick="openReservoirsExplorer()">🏞️ Ver otras provincias</button>
      <button type="button" class="reservoir-link-btn" onclick="renderProvinceReservoirsCard(currentCity, true)">🔄 Actualizar</button>
    </div>
  `;

  bodyEl.innerHTML = html;
}

async function openReservoirsExplorer() {
  openModal('modalEmbalses');
  if (!mitecoReservoirsData) {
    document.getElementById('embalsesModalTitle').textContent = '💧 Embalses de España';
    document.getElementById('embalsesModalBody').innerHTML = '<div style="padding:12px; color:#64748B;">Cargando boletín oficial del MITECO...</div>';
    await ensureMitecoReservoirsLoaded(false);
  }
  renderReservoirsCommunities();
}

function renderReservoirsCommunities() {
  document.getElementById('embalsesModalTitle').textContent = '💧 Selecciona Comunidad Autónoma';
  const body = document.getElementById('embalsesModalBody');
  const communities = mitecoReservoirsData?.communities || [];
  if (!communities.length) {
    body.innerHTML = '<div style="padding:10px; color:#64748B;">No se pudieron cargar los datos de embalses del MITECO.</div>';
    return;
  }
  const nat = mitecoReservoirsData.national;
  const updatedDate = mitecoReservoirsData.updatedDate || '';
  const sourceLabel = mitecoReservoirsData.source || 'MITECO';
  let headerHtml = '';
  if (nat) {
    headerHtml = `
      <div class="reservoir-summary-box" style="margin-bottom:10px;">
        <div class="reservoir-summary-total">España (${nat.reservoirCount || 375} embalses): ${formatHm3(nat.storedHm3)} / ${formatHm3(nat.capacityHm3)} hm³ (${formatPctEs(nat.percentage)})</div>
        <div class="reservoir-summary-date">📅 Datos actualizados: ${updatedDate} · ${sourceLabel}</div>
      </div>
    `;
  }
  body.innerHTML = headerHtml + communities.map((c, idx) => `
    <button class="btn-secondary" style="text-align:left;" onclick="renderReservoirsProvinces(${idx})">
      🗺️ ${c.communityName} (${c.provinces.length} ${c.provinces.length === 1 ? 'provincia' : 'provincias'})
    </button>
  `).join('');
}

function renderReservoirsProvinces(commIdx) {
  const communities = mitecoReservoirsData?.communities || [];
  const comm = communities[commIdx];
  if (!comm) return;
  if (comm.provinces.length === 1) {
    renderReservoirsList(commIdx, 0, true);
    return;
  }
  document.getElementById('embalsesModalTitle').textContent = `📍 ${comm.communityName} - Provincia`;
  const body = document.getElementById('embalsesModalBody');
  body.innerHTML = comm.provinces.map((p, pIdx) => `
    <button class="btn-secondary" style="text-align:left; display:flex; justify-content:space-between; align-items:center;" onclick="renderReservoirsList(${commIdx}, ${pIdx})">
      <span>💧 ${p.provinceName}</span>
      <span style="font-weight:700; opacity:0.85;">${formatPctEs(p.percentage)}</span>
    </button>
  `).join('') + `<button class="btn-submit" style="margin-top:6px;" onclick="renderReservoirsCommunities()">← Volver</button>`;
}

function renderReservoirsList(commIdx, provIdx, backToCommunities = false) {
  const communities = mitecoReservoirsData?.communities || [];
  const comm = communities[commIdx];
  if (!comm) return;
  const prov = comm.provinces[provIdx];
  if (!prov) return;
  const dark = isAppDarkTheme();
  const updatedDate = mitecoReservoirsData?.updatedDate || '';
  const sourceLabel = mitecoReservoirsData?.source || 'MITECO';

  document.getElementById('embalsesModalTitle').textContent = `🌊 Embalses en ${prov.provinceName}`;
  const body = document.getElementById('embalsesModalBody');

  let html = `
    <div class="reservoir-summary-box" style="margin-bottom:10px;">
      <div class="reservoir-summary-total">Total provincial: ${formatHm3(prov.storedHm3)} / ${formatHm3(prov.capacityHm3)} hm³ (${formatPctEs(prov.percentage)})</div>
      <div class="reservoir-summary-date">📅 Datos actualizados: ${updatedDate} · ${sourceLabel}</div>
    </div>
  `;

  for (const res of prov.reservoirs) {
    const pct = getReservoirPct(res);
    const status = getReservoirStatus(pct);
    const barColor = getReservoirBarColor(pct);
    html += `
      <div class="settings-card">
        <div style="font-weight:700; color:${dark ? '#F1F5F9' : '#1A202C'};">🌊 ${res.name}</div>
        <div style="font-size:0.8rem; color:${dark ? '#94A3B8' : '#4A5568'};">Agua: ${formatHm3(res.storedHm3)} hm³ / ${formatHm3(res.capacityHm3)} hm³ (${pct}%) • ${status}</div>
        <div class="reservoir-bar-track" style="margin-left:0; height:10px;">
          <div class="reservoir-bar-fill" style="width:${pct}%; background:${barColor};"></div>
        </div>
      </div>
    `;
  }
  const backAction = backToCommunities ? 'renderReservoirsCommunities()' : `renderReservoirsProvinces(${commIdx})`;
  html += `<button class="btn-submit" style="margin-top:6px;" onclick="${backAction}">← Volver</button>`;
  body.innerHTML = html;
}

// =========================================================================
// TARJETAS PLEGABLES (Estado guardado igual que en MainActivity.kt)
// =========================================================================
function initCollapsibleCards() {
  const bodies = ['dailySummaryBody', 'warningsBody', 'embalsesBody', 'airQualityBody', 'earthquakesBody', 'moonBody'];
  for (const bodyId of bodies) {
    const bodyEl = document.getElementById(bodyId);
    if (bodyEl) bodyEl.style.display = 'block';
  }
}

function isAppDarkTheme() {
  const mode = getStrCfg('app_theme_mode', 'system');
  if (mode === 'dark') return true;
  if (mode === 'light') return false;
  return window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function applyAppTheme() {
  const dark = isAppDarkTheme();
  document.body.classList.toggle('dark-theme', dark);
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute('content', dark ? '#111827' : '#2B6CB0');
}

function setWidgetViewMode(mode) {
  if (mode === '24h' || mode === 'slots') {
    currentWidgetViewMode = '24h';
  } else if (mode === 'interactive') {
    currentWidgetViewMode = 'interactive';
  } else {
    currentWidgetViewMode = '7d';
  }
  interactiveSelectedDayIdx = -1;
  localStorage.setItem('widget_view_mode', currentWidgetViewMode);
  const b7 = document.getElementById('btnWidgetMode7d');
  const b24 = document.getElementById('btnWidgetMode24h');
  const bInt = document.getElementById('btnWidgetModeInteractive');
  if (b7) b7.classList.toggle('active', currentWidgetViewMode === '7d');
  if (b24) b24.classList.toggle('active', currentWidgetViewMode === '24h');
  if (bInt) bInt.classList.toggle('active', currentWidgetViewMode === 'interactive');
  const row1 = document.getElementById('widgetRow1');
  const row2 = document.getElementById('widgetRow2');
  const grid24 = document.getElementById('widget24hGrid');
  const detailBox = document.getElementById('widgetInteractiveDetail');
  if (row1) row1.style.display = 'grid';
  if (row2) row2.style.display = currentWidgetViewMode === '7d' ? 'grid' : 'none';
  if (grid24) grid24.style.display = currentWidgetViewMode === '24h' ? 'flex' : 'none';
  if (detailBox) detailBox.style.display = 'none';
  if (lastWeatherData) renderWidgetScrollable(lastWeatherData);
}

function selectInteractiveWidgetDay(dayIdx, evt) {
  if (evt) evt.stopPropagation();
  if (currentWidgetViewMode !== 'interactive') return;
  interactiveSelectedDayIdx = dayIdx;
  if (lastWeatherData) renderWidgetScrollable(lastWeatherData);
}

function closeInteractiveWidgetDay(evt) {
  if (evt) evt.stopPropagation();
  interactiveSelectedDayIdx = -1;
  if (lastWeatherData) renderWidgetScrollable(lastWeatherData);
}

function toggleCollapsibleCard(prefKey, bodyId, arrowId) {
  const bodyEl = document.getElementById(bodyId);
  const arrowEl = document.getElementById(arrowId);
  if (!bodyEl) return;
  const willOpen = bodyEl.style.display === 'none';
  bodyEl.style.display = willOpen ? 'block' : 'none';
  if (arrowEl) arrowEl.textContent = willOpen ? '▼' : '▶';
  localStorage.setItem(prefKey, String(willOpen));
}

// =========================================================================
// PALETA Y ESTILO DEL WIDGET (Clon exacto de WidgetStyleHelper.kt)
// =========================================================================
function isWidgetDarkTheme() {
  const mode = getStrCfg('widget_theme_mode', 'light');
  if (mode === 'dark') return true;
  if (mode === 'system') {
    return window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
  }
  return false;
}

function getWidgetPalette() {
  const dark = isWidgetDarkTheme();
  if (dark) {
    return {
      isDark: true,
      bg: '#1A202C',
      bgBorder: '#2D3748',
      weekendBg: '#2C221E',
      dayPillBg: '#3B3420',
      weekendPillBg: '#4A2E20',
      moonPillBg: '#1E344A',
      headerCity: '#63B3ED',
      headerTime: '#A0AEC0',
      dayText: '#F6E05E',
      weekendText: '#F6AD55',
      green: '#68D391',
      red: '#FC8181',
      blue: '#63B3ED',
      rainBlue: '#63B3ED',
      orange: '#F6AD55',
      muted: '#A0AEC0'
    };
  }
  return {
    isDark: false,
    bg: '#FFFFFF',
    bgBorder: '#E2E8F0',
    weekendBg: '#FDE7D4',
    dayPillBg: '#EFE6C4',
    weekendPillBg: '#F5D6BA',
    moonPillBg: '#E0EEFB',
    headerCity: '#1565C0',
    headerTime: '#718096',
    dayText: '#D69E2E',
    weekendText: '#DD6B20',
    green: '#2E7D32',
    red: '#E53E3E',
    blue: '#3182CE',
    rainBlue: '#1D4ED8',
    orange: '#DD6B20',
    muted: '#718096'
  };
}

function renderWindArrowSvg(arrow, color) {
  const rotMap = { '↑': 0, '↗': 45, '→': 90, '↘': 135, '↓': 180, '↙': 225, '←': 270, '↖': 315 };
  const deg = rotMap[arrow] ?? 0;
  return `<svg class="widget-svg-icon" width="12" height="12" viewBox="0 0 24 24" style="transform:rotate(${deg}deg);"><path d="M12 4L12 20M12 4L7 9M12 4L17 9" fill="none" stroke="${color}" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
}

function renderThermometerSvg(color) {
  return `<svg class="widget-svg-icon" width="11" height="13" viewBox="0 0 24 24"><path d="M14 14.76V5a2 2 0 0 0-4 0v9.76a4 4 0 1 0 4 0z" fill="none" stroke="${color}" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/><circle cx="12" cy="18" r="2.2" fill="${color}"/><line x1="12" y1="10" x2="12" y2="16" stroke="${color}" stroke-width="2.2" stroke-linecap="round"/></svg>`;
}

function renderClockSvg(color) {
  return `<svg class="widget-svg-icon" width="13" height="13" viewBox="0 0 24 24"><circle cx="12" cy="12" r="9.2" fill="none" stroke="${color}" stroke-width="2.2"/><path d="M12 7v5l3.5 2" fill="none" stroke="${color}" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
}

function renderWindIconSvg(color) {
  return `<svg class="widget-svg-icon" width="13" height="13" viewBox="0 0 24 24"><path d="M3 8h11.5c1.7 0 3-1.3 3-2.8S16.2 2.5 14.5 2.5c-1.3 0-2.4.7-2.8 1.8M3 12.5h16c1.4 0 2.5 1.1 2.5 2.5s-1.1 2.5-2.5 2.5c-1.2 0-2.1-.7-2.4-1.7M3 17h8.5c1.4 0 2.5 1.1 2.5 2.4s-1.1 2.3-2.5 2.3c-1.1 0-2-.6-2.3-1.5" fill="none" stroke="${color}" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
}

function renderUmbrellaSvg(color) {
  return `<svg class="widget-svg-icon" width="13" height="13" viewBox="0 0 24 24"><path d="M12,2.2 L12,4.6 M12,11.8 L12,18.7 C12,20.3 13.3,21.6 14.9,21.6 C16.5,21.6 17.8,20.3 17.8,18.7" fill="none" stroke="${color}" stroke-width="1.9" stroke-linecap="round"/><path d="M12,4 C6.2,4 2,8.1 2,13.2 Q5.3,11.2 8.7,13.2 Q12,11.2 15.3,13.2 Q18.7,11.2 22,13.2 C22,8.1 17.8,4 12,4 Z" fill="#2563EB"/><path d="M12,4 C9.8,6.6 8.7,9.8 8.7,13.2 Q12,11.2 15.3,13.2 C15.3,9.8 14.2,6.6 12,4 Z" fill="#60A5FA"/></svg>`;
}

function formatUvRange12h(startStr, endStr) {
  if (!startStr || !endStr) return '';
  const s = parseInt(startStr, 10);
  const e = parseInt(endStr, 10);
  if (Number.isNaN(s) || Number.isNaN(e)) return '';
  const to12 = (h) => {
    const h24 = h % 24;
    if (h24 === 0) return 12;
    return h24 > 12 ? h24 - 12 : h24;
  };
  return `${to12(s)}-${to12(e)}`;
}

// =========================================================================
// INICIALIZACIÓN Y CARGA DE DATOS (Caché 1h + Open-Meteo + Mareas)
// =========================================================================
if ('scrollRestoration' in history) {
  history.scrollRestoration = 'manual';
}

let initialScrollResetDone = false;

document.addEventListener('DOMContentLoaded', () => {
  window.scrollTo(0, 0);
  applyAppTheme();
  applyWebStaticLanguage();
  setWidgetViewMode(currentWidgetViewMode);
  initApp();
  window.addEventListener('scroll', onWindowScrollHighlightDay, { passive: true });
  if (window.matchMedia) {
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
      applyAppTheme();
      if (lastWeatherData) {
        renderAllFromData(lastWeatherData, lastMarineData);
      }
    });
  }
});

function initApp() {
  initCollapsibleCards();
  updateStarIconState();
  renderFavoritesListInModal();
  rebuildFavChipsBar();

  const isAuto = localStorage.getItem('cfg_auto_location') !== 'false';
  if (isAuto) {
    triggerGpsLocation(false);
  } else if (currentCity && currentLat !== null && currentLon !== null) {
    document.getElementById('currentCityLabel').textContent = currentCity;
    refreshData(false);
  } else {
    showNoLocationState();
  }
}

function showNoLocationState() {
  document.getElementById('currentCityLabel').textContent = 'Selecciona ubicación';
  document.getElementById('wHeaderLeft').textContent = 'Pulsa 📍 para buscar tu localidad';
  document.getElementById('headerTime').textContent = 'Act.: --:--';
  document.getElementById('wTime').textContent = '--:--';
  document.getElementById('dayNavBar').style.display = 'none';
  updateStarIconState();
}

function setLoadingState(loading) {
  isLoading = loading;
  const btn = document.getElementById('btnRefreshSticky');
  if (btn) {
    btn.disabled = loading;
    btn.textContent = loading ? '⏳ Actualizando...' : '🔄 Actualizar';
  }
}

async function refreshData(forceRefresh = false) {
  if (!currentCity || currentLat === null || currentLon === null) {
    showNoLocationState();
    return;
  }
  if (isLoading) return;

  const cacheKey = `om_cache_v2_${currentLat.toFixed(3)}_${currentLon.toFixed(3)}`;
  const cacheTime = parseInt(localStorage.getItem('om_cache_time') || '0', 10);
  const cacheLoc = localStorage.getItem('om_cache_key') || '';
  const nowMs = Date.now();

  if (!forceRefresh && cacheLoc === cacheKey && (nowMs - cacheTime) < CACHE_MILLIS) {
    try {
      const cachedData = JSON.parse(localStorage.getItem('om_cache_json') || 'null');
      const cachedMarine = JSON.parse(localStorage.getItem('om_cache_marine') || 'null');
      const cachedTimeStr = localStorage.getItem('om_cache_time_str') || '--:--';
      if (cachedData && cachedData.hourly && cachedData.daily && cachedData.hourly.cloud_cover) {
        document.getElementById('headerTime').textContent = `Act.: ${cachedTimeStr}`;
        document.getElementById('wTime').textContent = cachedTimeStr;
        lastWeatherData = cachedData;
        lastMarineData = cachedMarine || { tides: {}, dailySummary: {} };
        renderAllFromData(cachedData, lastMarineData);
        return;
      }
    } catch (_e) {}
  }

  setLoadingState(true);
  try {
    const url = `https://api.open-meteo.com/v1/forecast?latitude=${currentLat}&longitude=${currentLon}&current=temperature_2m,weather_code,uv_index,precipitation&hourly=temperature_2m,apparent_temperature,precipitation,precipitation_probability,weather_code,wind_speed_10m,wind_gusts_10m,wind_direction_10m,uv_index,relative_humidity_2m,dew_point_2m,cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high,surface_pressure&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,sunrise,sunset,uv_index_max&timezone=auto&forecast_days=7`;
    const [resWeather, marineData] = await Promise.all([
      fetch(url),
      fetchOpenMeteoMarine(currentLat, currentLon)
    ]);
    const data = await resWeather.json();
    if (!data || !data.hourly || !data.daily) {
      throw new Error('Respuesta incompleta de Open-Meteo');
    }

    const nowStr = new Date().toLocaleTimeString(isWebEnglish() ? 'en-GB' : 'es-ES', { hour: '2-digit', minute: '2-digit' });
    localStorage.setItem('om_cache_key', cacheKey);
    localStorage.setItem('om_cache_time', String(Date.now()));
    localStorage.setItem('om_cache_time_str', nowStr);
    localStorage.setItem('om_cache_json', JSON.stringify(data));
    localStorage.setItem('om_cache_marine', JSON.stringify(marineData));

    document.getElementById('headerTime').textContent = `Act.: ${nowStr}`;
    document.getElementById('wTime').textContent = nowStr;

    lastWeatherData = data;
    lastMarineData = marineData;
    renderAllFromData(data, marineData, forceRefresh);
    checkImminentRainWeb(data);
  } catch (e) {
    console.error('Error al cargar datos:', e);
    showToast('Error al actualizar los datos meteorológicos');
  } finally {
    setLoadingState(false);
  }
}

function renderAllFromData(data, marineData, forceRefresh = false) {
  currentLocationTimeZone = (data && data.timezone) ? data.timezone : null;
  const inSpain = isCoordsInSpain(currentLat, currentLon);
  const btnEmb = document.getElementById('btnEmbalsesHeader');
  const tileWarn = document.getElementById('tileWarnings');
  const tileEmb = document.getElementById('tileEmbalses');
  const cardWarn = document.getElementById('cardWarnings');
  const cardEmb = document.getElementById('cardEmbalses');
  if (btnEmb) btnEmb.style.display = inSpain ? '' : 'none';
  if (tileWarn) tileWarn.style.display = inSpain ? '' : 'none';
  if (tileEmb) tileEmb.style.display = inSpain ? '' : 'none';
  if (cardWarn) cardWarn.style.display = inSpain ? '' : 'none';
  if (cardEmb) cardEmb.style.display = inSpain ? '' : 'none';

  document.getElementById('currentCityLabel').textContent = currentCity;
  updateStarIconState();
  rebuildFavChipsBar();
  try { renderWidgetScrollable(data); } catch (e) { console.error('Error widget:', e); }
  try { renderSmartDailySummary(data); } catch (e) { console.error('Error resumen:', e); }
  if (inSpain) {
    loadOfficialAemetWarningsCard(forceRefresh);
    renderProvinceReservoirsCard(currentCity);
  } else {
    setCardStatusColor('cardWarnings', 'ok');
    setCardStatusColor('cardEmbalses', 'ok');
  }
  loadAirQualityForCurrentLocation(false);
  loadEarthquakesForCurrentLocation(false);
  try { renderMoonCard(data); } catch (e) { console.error('Error ficha luna:', e); }
  render168HoursTimeline(data, marineData || { tides: {}, dailySummary: {} });
  if (!initialScrollResetDone) {
    initialScrollResetDone = true;
    window.scrollTo(0, 0);
  }
}

// =========================================================================
// 1. RENDER WIDGET 4×2 (Clon exacto de WeatherWidgetProvider + Weather7DaysWidgetService)
// =========================================================================
function renderWidgetScrollable(data) {
  const palette = getWidgetPalette();
  const alphaPct = Math.max(0, Math.min(100, getNumCfg('widget_bg_alpha_pct', DEFAULT_WIDGET_BG_ALPHA)));
  const showWindGust = getBoolCfg('widget_show_wind_gust', true);
  const row4Mode = getStrCfg('widget_row4_mode', 'both');
  const lunarWindow = getLunarPhotoWindow();

  const bgLayer = document.getElementById('widgetBgLayer');
  if (bgLayer) {
    bgLayer.style.background = palette.bg;
    bgLayer.style.borderColor = palette.bgBorder;
    bgLayer.style.opacity = String(alphaPct / 100);
  }

  // Cabecera del widget
  const nowParts = getMadridNowParts();
  const currentTempNum = data.current ? Math.round(data.current.temperature_2m) : null;
  const currentUvNum = data.current ? Math.round(data.current.uv_index || 0) : 0;
  const tempHdrColor = currentTempNum === null
    ? palette.green
    : (currentTempNum >= 30 ? palette.red : (currentTempNum <= 10 ? palette.blue : palette.green));

  const daysLetters = ['D', 'L', 'M', 'X', 'J', 'V', 'S'];
  const headerLeft = document.getElementById('wHeaderLeft');
  if (headerLeft) {
    const tempHtml = currentTempNum !== null
      ? ` <span style="color:${tempHdrColor};">${currentTempNum}°</span>`
      : '';
    const uvHtml = currentUvNum >= UV_MIN_TO_SHOW
      ? ` <span style="color:${palette.red};">UV ${currentUvNum}</span>`
      : '';
    headerLeft.innerHTML = `<span style="color:${palette.headerCity};">${escapeHtml(currentCity)}</span>${tempHtml}${uvHtml}`;
  }
  const wTimeEl = document.getElementById('wTime');
  if (wTimeEl) wTimeEl.style.color = palette.headerTime;

  const daily = data.daily;
  const hourly = data.hourly;
  const nowHour = nowParts.hour;
  const nowMins = nowParts.hour * 60 + nowParts.minute;

  const optMinT = 10;
  const optMaxT = 24;
  const rainOptMax = 0;
  const windOptMax = 25;
  const uvOptMax = 5;

  lastWidgetDays = [];
  const dayInnerHtmls = [];
  let row1Html = '';
  let row2Html = '';

  const totalDays = Math.min(7, daily.time.length);
  for (let d = 0; d < totalDays; d++) {
    const fechaStr = daily.time[d];
    const { year, month, day } = parseYmd(fechaStr);
    const dow = new Date(Date.UTC(year, month - 1, day)).getUTCDay();
    const dayLetter = daysLetters[dow];
    const isWeekend = (dow === 0 || dow === 6);

    let maxT = Math.round(daily.temperature_2m_max[d] ?? 0);
    let minT = Math.round(daily.temperature_2m_min[d] ?? 0);
    let rainMm = daily.precipitation_sum[d] ?? 0;
    let wSpeed = Math.round(daily.wind_speed_10m_max ? (daily.wind_speed_10m_max[d] ?? 0) : 0);
    let wGust = Math.round(daily.wind_gusts_10m_max ? (daily.wind_gusts_10m_max[d] ?? 0) : 0);
    let wDeg = Math.round(daily.wind_direction_10m_dominant ? (daily.wind_direction_10m_dominant[d] ?? 0) : 0);
    let uvMax = Math.max(0, Math.round(daily.uv_index_max ? (daily.uv_index_max[d] ?? 0) : 0));
    let weatherCode = daily.weather_code[d] ?? 0;

    // Para hoy (d === 0): solo considerar horas restantes desde nowHour en adelante (igual que WeatherWidgetProvider)
    if (d === 0 && hourly && hourly.time) {
      const remTemps = [];
      let remRain = 0;
      let remWind = 0;
      let remGust = 0;
      let remFirstCode = null;
      let remUvMax = 0;

      for (let k = 0; k < hourly.time.length; k++) {
        const tStr = hourly.time[k];
        if (!tStr.startsWith(fechaStr)) continue;
        const h = parseInt(tStr.substring(11, 13), 10) || 0;
        if (h < nowHour) continue;
        if (hourly.temperature_2m[k] != null) remTemps.push(hourly.temperature_2m[k]);
        if (hourly.precipitation[k] != null) remRain += hourly.precipitation[k];
        if (hourly.wind_speed_10m[k] != null) remWind = Math.max(remWind, hourly.wind_speed_10m[k]);
        if (hourly.wind_gusts_10m && hourly.wind_gusts_10m[k] != null) remGust = Math.max(remGust, hourly.wind_gusts_10m[k]);
        if (hourly.uv_index && hourly.uv_index[k] != null) remUvMax = Math.max(remUvMax, hourly.uv_index[k]);
        if (remFirstCode === null && hourly.weather_code[k] != null) remFirstCode = hourly.weather_code[k];
      }
      if (remTemps.length > 0) {
        maxT = Math.round(Math.max(...remTemps));
        minT = Math.round(Math.min(...remTemps));
      }
      rainMm = remRain;
      if (remWind > 0) wSpeed = Math.round(remWind);
      if (remGust > 0) wGust = Math.round(remGust);
      if (remUvMax > 0) uvMax = Math.round(remUvMax);
      if (remFirstCode !== null) weatherCode = remFirstCode;
    }

    const icon = wmoToEmoji(weatherCode);
    const arrow = degToArrow(wDeg);

    // Franja horaria UV >= 2.95 (igual que WeatherWidgetProvider)
    let uvStart = '';
    let uvEnd = '';
    if (hourly && hourly.time && hourly.uv_index) {
      let firstH = -1;
      let lastH = -1;
      const minH = d === 0 ? nowHour : 0;
      for (let k = 0; k < hourly.time.length; k++) {
        const tStr = hourly.time[k];
        if (!tStr.startsWith(fechaStr)) continue;
        const h = parseInt(tStr.substring(11, 13), 10) || 0;
        if (h >= minH && (hourly.uv_index[k] ?? 0) >= 2.95) {
          if (firstH === -1) firstH = h;
          lastH = h;
        }
      }
      if (firstH !== -1 && lastH !== -1) {
        uvStart = String(firstH);
        uvEnd = String(lastH + 1);
      }
    }
    const uvFormatted = formatUvRange12h(uvStart, uvEnd);

    // Sol + Luna + Ventana foto lunar (exacta a WeatherWidgetProvider)
    const sunData = calculateSunTimesStatic(fechaStr, currentLat, currentLon);
    let sunsetMins = sunData.sunsetTotalMins;
    if (daily.sunset && daily.sunset[d] && daily.sunset[d].length >= 16) {
      const sh = parseInt(daily.sunset[d].substring(11, 13), 10);
      const sm = parseInt(daily.sunset[d].substring(14, 16), 10);
      if (!Number.isNaN(sh) && !Number.isNaN(sm)) sunsetMins = sh * 60 + sm;
    }
    const sunriseMins = sunData.sunriseTotalMins;
    const moonData = calculateAccurateMoonData(fechaStr, currentLat, currentLon);

    const riseGood = lunarWindow.isMoonriseGood(moonData.riseTotalMins, sunsetMins);
    const setGood = lunarWindow.isMoonsetGood(moonData.setTotalMins, sunriseMins);
    const getCloudAtHour = (hr) => {
      if (!hourly || !hourly.time || !hourly.cloud_cover) return -1;
      const key = `${fechaStr}T${String(Math.max(0, Math.min(23, hr))).padStart(2, '0')}`;
      const idx = hourly.time.findIndex(t => t && t.startsWith(key));
      return (idx >= 0 && hourly.cloud_cover[idx] != null) ? Math.round(hourly.cloud_cover[idx]) : -1;
    };
    const riseClear = riseGood && (getCloudAtHour(moonData.riseHour) < 65);
    const setClear = setGood && (getCloudAtHour(moonData.setHour) < 65);
    const rawGoodMoon = riseClear || setClear;
    const isGoodMoon = (d === 0 && rawGoodMoon)
      ? ((riseClear && moonData.riseTotalMins >= nowMins) || (setClear && moonData.setTotalMins >= nowMins))
      : rawGoodMoon;

    // Horas deporte verde (sunriseH..sunsetH)
    let greenCount = 0;
    const startH = d === 0 ? Math.max(sunData.sunriseHour, nowHour) : sunData.sunriseHour;
    if (hourly && hourly.time) {
      for (let k = 0; k < hourly.time.length; k++) {
        const tStr = hourly.time[k];
        if (!tStr.startsWith(fechaStr)) continue;
        const h = parseInt(tStr.substring(11, 13), 10) || 0;
        if (h >= startH && h <= sunData.sunsetHour) {
          const t = hourly.temperature_2m[k] ?? 20;
          const r = hourly.precipitation[k] ?? 0;
          const w = hourly.wind_speed_10m[k] ?? 10;
          const uv = hourly.uv_index ? (hourly.uv_index[k] ?? 0) : 0;
          if (t >= optMinT && t <= optMaxT && r <= rainOptMax && w <= windOptMax && uv <= uvOptMax) {
            greenCount++;
          }
        }
      }
    }

    lastWidgetDays.push({
      dateStr: fechaStr, maxT, minT, rainMm, wSpeed, wGust, uvMax, weatherCode, icon, isGoodMoon, greenCount
    });

    // Fila 1: Viento (flecha SVG centrada + media + racha opcional)
    const speedColor = wSpeed >= 30 ? palette.red : palette.green;
    const gustColor = wGust >= 30 ? palette.red : palette.green;
    const windHtml = (showWindGust && wGust > wSpeed && wGust > 0)
      ? `${renderWindArrowSvg(arrow, speedColor)}<span style="color:${speedColor};">${wSpeed}</span> <span style="color:${gustColor};">(${wGust})</span>`
      : `${renderWindArrowSvg(arrow, speedColor)}<span style="color:${speedColor};">${wSpeed}</span>`;

    // Fila 2: Temperatura (termómetro SVG + max / min)
    const tempColor = maxT >= 30 ? palette.red : (minT <= 10 ? palette.blue : palette.green);
    const tempHtml = `${renderThermometerSvg(tempColor)}<span style="color:${tempColor};">${maxT} / ${minT}</span>`;

    // Fila 3: Lluvia (en modo interactivo, muestra también "0" si 0 < rainMm < 0,5 para coincidir con las horas)
    const isInteractiveMode = (currentWidgetViewMode === 'interactive');
    const roundedRain = Math.round(rainMm);
    let rainHtml = '&nbsp;';
    if (isInteractiveMode && d < 4) {
      if (rainMm > 0.0001) {
        const rainLbl = rainMm < 0.5 ? '0' : String(roundedRain);
        rainHtml = `${renderUmbrellaSvg(palette.rainBlue)}<span style="color:${palette.rainBlue};">${rainLbl}</span>`;
      }
    } else if (roundedRain >= 1) {
      rainHtml = `${renderUmbrellaSvg(palette.rainBlue)}<span style="color:${palette.rainBlue};">${roundedRain}</span>`;
    }

    // Fila 4: Personalizable (UV / Deporte / Ambos)
    const hoursColor = greenCount > 0 ? palette.green : palette.muted;
    const hoursText = `${greenCount}h`;
    let row4Html = '&nbsp;';
    if (row4Mode === 'uv') {
      row4Html = uvFormatted
        ? `<span style="color:${palette.orange};">UV</span> <span style="color:${palette.red};">${uvFormatted}</span>`
        : '&nbsp;';
    } else if (row4Mode === 'outdoor') {
      row4Html = `<span style="color:${hoursColor};">${hoursText}</span>`;
    } else {
      // both: U rojo + horas verde (sin muñeco)
      row4Html = uvFormatted
        ? `<span style="color:${palette.red};">U${uvFormatted}</span> <span style="color:${hoursColor};">${hoursText}</span>`
        : `<span style="color:${hoursColor};">${hoursText}</span>`;
    }

    const colBgStyle = isWeekend ? `background:${palette.weekendBg};` : '';
    const dayPillBg = isWeekend ? palette.weekendPillBg : palette.dayPillBg;
    const dayPillColor = isWeekend ? palette.weekendText : palette.dayText;

    const innerHtml = `
        <div class="widget-col-top">
          <div class="widget-pills-col">
            <div class="widget-day-pill" style="background:${dayPillBg}; color:${dayPillColor};">${dayLetter}</div>
            <div class="widget-moon-pill" style="background:${palette.moonPillBg}; visibility:${isGoodMoon ? 'visible' : 'hidden'};">📷</div>
          </div>
          <div class="widget-weather-icon">${icon}</div>
        </div>
        <div class="widget-data-row widget-wind-row">${windHtml}</div>
        <div class="widget-data-row widget-temp-row">${tempHtml}</div>
        <div class="widget-data-row widget-rain-row">${rainHtml}</div>
        <div class="widget-data-row widget-row4">${row4Html}</div>
    `;
    dayInnerHtmls.push(innerHtml);

    const interactiveAttr = (d < 4 && isInteractiveMode)
      ? ` onclick="selectInteractiveWidgetDay(${d}, event)" title="${tr('Ver previsión por horas', 'View hourly forecast')}"`
      : ` title="${tr('Ir arriba del todo', 'Scroll to top')}"`;

    const colHtml = `
      <div class="widget-col" style="${colBgStyle}"${interactiveAttr}>
        ${innerHtml}
      </div>
    `;

    if (d < 4) row1Html += colHtml;
    else row2Html += colHtml;
  }

  row2Html += `<div class="widget-col" style="visibility:hidden; pointer-events:none;"></div>`;
  const row1El = document.getElementById('widgetRow1');
  const row2El = document.getElementById('widgetRow2');
  const detailEl = document.getElementById('widgetInteractiveDetail');
  if (row1El) row1El.innerHTML = row1Html;
  if (row2El) row2El.innerHTML = row2Html;

  // Renderizar también la 2.ª fila del widget «4 días + 24h» (8 columnas × 3h = 24h con medias)
  render24hGridWidgetWeb(data, palette);

  // Vista interactiva: si hay un día pulsado, mostrar resumen izquierda + 7 franjas horarias
  if (currentWidgetViewMode === 'interactive' && interactiveSelectedDayIdx >= 0 && interactiveSelectedDayIdx < Math.min(4, dayInnerHtmls.length)) {
    if (row1El) row1El.style.display = 'none';
    if (detailEl) {
      detailEl.style.display = 'grid';
      renderInteractiveDayDetailWeb(
        data,
        palette,
        interactiveSelectedDayIdx,
        dayInnerHtmls[interactiveSelectedDayIdx]
      );
    }
  } else {
    if (row1El) row1El.style.display = 'grid';
    if (detailEl) detailEl.style.display = 'none';
  }
}

function render24hGridWidgetWeb(data, palette) {
  const container = document.getElementById('widget24hGrid');
  if (!container || !data || !data.hourly || !data.hourly.time) return;

  const hourly = data.hourly;
  const keyToIndex = {};
  for (let i = 0; i < hourly.time.length; i++) {
    const ts = hourly.time[i];
    if (ts && ts.length >= 13) keyToIndex[ts.substring(0, 13)] = i;
  }

  const nowParts = getMadridNowParts();
  const { year, month, day } = parseYmd(nowParts.dateStr);
  const startUtcMs = Date.UTC(year, month - 1, day, nowParts.hour, 0, 0);
  const windThreshold = parseFloat(localStorage.getItem('notif_wind_threshold') || '35');
  const subtleDash = palette.isDark ? '#4A5568' : '#CBD5E1';

  const buckets = [];
  for (let b = 0; b < 8; b++) {
    const bMs = startUtcMs + b * 3 * 3600 * 1000;
    const bDate = new Date(bMs);
    const bHour = bDate.getUTCHours();
    const hourLabel = `${bHour}h`;
    const isNight = bHour >= 0 && bHour <= 5;

    let tempSum = 0, tempCnt = 0;
    let windSum = 0, windCnt = 0;
    let sinSum = 0, cosSum = 0, dirCnt = 0;
    let rainSum = 0, rainCnt = 0;
    let uvSum = 0, uvCnt = 0;

    for (let hOff = 0; hOff < 3; hOff++) {
      const hDate = new Date(bMs + hOff * 3600 * 1000);
      const key = `${hDate.getUTCFullYear()}-${String(hDate.getUTCMonth() + 1).padStart(2, '0')}-${String(hDate.getUTCDate()).padStart(2, '0')}T${String(hDate.getUTCHours()).padStart(2, '0')}`;
      const idx = keyToIndex[key];
      if (idx == null) continue;

      const tVal = hourly.temperature_2m ? hourly.temperature_2m[idx] : null;
      if (tVal != null && !Number.isNaN(tVal)) { tempSum += tVal; tempCnt++; }

      let curWind = 1;
      const wVal = hourly.wind_speed_10m ? hourly.wind_speed_10m[idx] : null;
      if (wVal != null && !Number.isNaN(wVal)) {
        windSum += wVal;
        windCnt++;
        curWind = Math.max(0.5, wVal);
      }

      const dVal = hourly.wind_direction_10m ? hourly.wind_direction_10m[idx] : null;
      if (dVal != null && !Number.isNaN(dVal)) {
        const rad = (dVal * Math.PI) / 180;
        sinSum += Math.sin(rad) * curWind;
        cosSum += Math.cos(rad) * curWind;
        dirCnt++;
      }

      const rVal = hourly.precipitation ? hourly.precipitation[idx] : null;
      if (rVal != null && !Number.isNaN(rVal)) { rainSum += Math.max(0, rVal); rainCnt++; }

      const uVal = hourly.uv_index ? hourly.uv_index[idx] : null;
      if (uVal != null && !Number.isNaN(uVal)) { uvSum += Math.max(0, uVal); uvCnt++; }
    }

    const avgDeg = dirCnt > 0
      ? Math.round((((Math.atan2(sinSum, cosSum) * 180) / Math.PI) % 360 + 360) % 360)
      : 0;
    buckets.push({
      hourLabel,
      isNight,
      avgTemp: tempCnt > 0 ? Math.round(tempSum / tempCnt) : null,
      avgWind: windCnt > 0 ? Math.round(windSum / windCnt) : null,
      avgWindDeg: avgDeg,
      avgRain: rainCnt > 0 ? (rainSum / rainCnt) : 0,
      avgUv: uvCnt > 0 ? Math.round(uvSum / uvCnt) : 0
    });
  }

  const nightBg = palette.isDark ? 'rgba(99, 179, 237, 0.14)' : 'rgba(43, 108, 176, 0.09)';
  const cellBgBorder = (idx) => {
    const b = buckets[idx];
    // Línea gruesa tanto al abrir el bloque nocturno como al cerrarlo al pasar a la mañana
    const isNightBoundary = idx > 0 && (b.isNight !== buckets[idx - 1].isNight);
    const bg = b.isNight ? `background:${nightBg};` : '';
    const border = isNightBoundary ? `border-left:2.5px solid ${palette.headerCity};` : '';
    return bg + border;
  };

  const formatRainCell = (r) => {
    if (r < 0.05) return '-';
    if (r >= 9.95) return `${Math.round(r)}`;
    const s = r.toFixed(1);
    return s.endsWith('.0') ? s.slice(0, -2) : s;
  };

  const rowTime = `
    <div class="widget-24h-row">
      <div class="widget-24h-icon-cell" title="Hora (24h)">${renderClockSvg(palette.headerCity)}</div>
      ${buckets.map((b, i) => `<div class="widget-24h-cell" style="color:${palette.headerCity};${cellBgBorder(i)}">${b.hourLabel}</div>`).join('')}
    </div>`;

  const rowWind = `
    <div class="widget-24h-row">
      <div class="widget-24h-icon-cell" title="Viento medio (km/h)">${renderWindIconSvg(palette.green)}</div>
      ${buckets.map((b, i) => {
        if (b.avgWind === null) return `<div class="widget-24h-cell" style="color:${subtleDash};${cellBgBorder(i)}">-</div>`;
        const col = b.avgWind >= windThreshold ? palette.red : palette.green;
        const arr = degToArrow(b.avgWindDeg);
        return `<div class="widget-24h-cell widget-24h-wind-cell" style="color:${col};${cellBgBorder(i)}">${renderWindArrowSvg(arr, col)}<span>${b.avgWind}</span></div>`;
      }).join('')}
    </div>`;

  const rowTemp = `
    <div class="widget-24h-row">
      <div class="widget-24h-icon-cell" title="Temperatura media">${renderThermometerSvg(palette.orange)}</div>
      ${buckets.map((b, i) => {
        if (b.avgTemp === null) return `<div class="widget-24h-cell" style="color:${subtleDash};${cellBgBorder(i)}">--</div>`;
        const col = b.avgTemp >= 30 ? palette.red : (b.avgTemp <= 10 ? palette.blue : palette.green);
        return `<div class="widget-24h-cell" style="color:${col};${cellBgBorder(i)}">${b.avgTemp}°</div>`;
      }).join('')}
    </div>`;

  const rowRain = `
    <div class="widget-24h-row">
      <div class="widget-24h-icon-cell" title="Lluvia media (l/m²)">${renderUmbrellaSvg(palette.rainBlue)}</div>
      ${buckets.map((b, i) => {
        const txt = formatRainCell(b.avgRain);
        const col = txt === '-' ? subtleDash : palette.rainBlue;
        return `<div class="widget-24h-cell" style="color:${col};${cellBgBorder(i)}">${txt}</div>`;
      }).join('')}
    </div>`;

  const rowUv = `
    <div class="widget-24h-row">
      <div class="widget-24h-icon-cell" style="color:${palette.orange};" title="Índice UV medio (≥ 3)">UV</div>
      ${buckets.map((b, i) => {
        if (b.avgUv >= 3) return `<div class="widget-24h-cell" style="color:${palette.red};${cellBgBorder(i)}">${b.avgUv}</div>`;
        return `<div class="widget-24h-cell" style="${cellBgBorder(i)}">&nbsp;</div>`;
      }).join('')}
    </div>`;

  container.innerHTML = rowTime + rowWind + rowTemp + rowRain + rowUv;
}

function pickInteractiveSlotEmojiWeb(codes, rainTotal, isNight) {
  if (!codes || codes.length === 0) {
    if (rainTotal > 0.0001) return '🌧️';
    return isNight ? '🌙' : '⛅';
  }
  if (rainTotal > 0.0001) {
    if (codes.some(c => c >= 95 && c <= 99)) return '⛈️';
    if (codes.some(c => c >= 71 && c <= 77)) return '❄️';
    return '🌧️';
  }
  if (isNight) {
    let clearCnt = 0, cloudyCnt = 0;
    for (const c of codes) {
      if (c === 0 || c === 1) clearCnt++;
      else cloudyCnt++;
    }
    return clearCnt >= cloudyCnt ? '🌙' : '☁️';
  }
  let overcastCnt = 0, partlyCnt = 0, clearCnt = 0;
  for (const c of codes) {
    if (c === 0) clearCnt++;
    else if (c === 1 || c === 2) partlyCnt++;
    else overcastCnt++;
  }
  if (overcastCnt >= partlyCnt && overcastCnt >= clearCnt) return '☁️';
  if (partlyCnt >= clearCnt) return '⛅';
  return '☀️';
}

function renderInteractiveDayDetailWeb(data, palette, dayIdx, selectedCardInnerHtml) {
  const container = document.getElementById('widgetInteractiveDetail');
  if (!container || !data || !data.daily || !data.hourly || !data.hourly.time) return;

  const targetDateStr = data.daily.time[dayIdx];
  if (!targetDateStr) return;

  const nowParts = getMadridNowParts();
  const minHour = (dayIdx === 0 && targetDateStr === nowParts.dateStr) ? nowParts.hour : 0;

  const hourly = data.hourly;
  const hourToIdx = {};
  for (let i = 0; i < hourly.time.length; i++) {
    const ts = hourly.time[i];
    if (ts && ts.length >= 13 && ts.startsWith(targetDateStr)) {
      const hh = parseInt(ts.substring(11, 13), 10);
      if (!Number.isNaN(hh)) hourToIdx[hh] = i;
    }
  }

  const slotSpecs = [
    { label: '0-3', hours: [0, 1, 2, 3], isNight: true },
    { label: '4-7', hours: [4, 5, 6, 7], isNight: true },
    { label: '8-10', hours: [8, 9, 10], isNight: false },
    { label: '11-13', hours: [11, 12, 13], isNight: false },
    { label: '14-16', hours: [14, 15, 16], isNight: false },
    { label: '17-19', hours: [17, 18, 19], isNight: false },
    { label: '20-23', hours: [20, 21, 22, 23], isNight: false }
  ];

  const windThreshold = parseFloat(localStorage.getItem('notif_wind_threshold') || '35');
  const nightBg = palette.isDark ? 'rgba(99, 179, 237, 0.14)' : 'rgba(43, 108, 176, 0.09)';
  const sunsetBg = palette.isDark ? 'rgba(246, 173, 85, 0.16)' : 'rgba(237, 137, 54, 0.14)';
  const timeColor = palette.isDark ? '#CBD5E1' : '#4A5568';
  const pastTimeColor = palette.isDark ? '#64748B' : '#A0AEC0';

  let sunsetHour = -1;
  if (data.daily.sunset && data.daily.sunset[dayIdx] && data.daily.sunset[dayIdx].length >= 13) {
    const parsedSunsetH = parseInt(data.daily.sunset[dayIdx].substring(11, 13), 10);
    if (!Number.isNaN(parsedSunsetH)) sunsetHour = parsedSunsetH;
  }
  if (sunsetHour < 0 && currentLat !== null && currentLon !== null) {
    sunsetHour = calculateSunTimesStatic(targetDateStr, currentLat, currentLon).sunsetHour;
  }

  const colsHtml = slotSpecs.map((spec, sIdx) => {
    let windSum = 0, windCnt = 0;
    let sinSum = 0, cosSum = 0, dirCnt = 0;
    let tempSum = 0, tempCnt = 0;
    let rainTotal = 0;
    let slotMaxUv = 0;
    let validHours = 0;
    const slotCodes = [];

    for (const h of spec.hours) {
      if (h < minHour) continue;
      const idx = hourToIdx[h];
      if (idx == null) continue;
      validHours++;

      let curWind = 1;
      const wVal = hourly.wind_speed_10m ? hourly.wind_speed_10m[idx] : null;
      if (wVal != null && !Number.isNaN(wVal)) {
        windSum += wVal;
        windCnt++;
        curWind = Math.max(0.5, wVal);
      }

      const dVal = hourly.wind_direction_10m ? hourly.wind_direction_10m[idx] : null;
      if (dVal != null && !Number.isNaN(dVal)) {
        const rad = (dVal * Math.PI) / 180;
        sinSum += Math.sin(rad) * curWind;
        cosSum += Math.cos(rad) * curWind;
        dirCnt++;
      }

      const tVal = hourly.temperature_2m ? hourly.temperature_2m[idx] : null;
      if (tVal != null && !Number.isNaN(tVal)) {
        tempSum += tVal;
        tempCnt++;
      }

      const rVal = hourly.precipitation ? hourly.precipitation[idx] : null;
      if (rVal != null && !Number.isNaN(rVal) && rVal > 0) {
        rainTotal += rVal;
      }

      const uVal = hourly.uv_index ? hourly.uv_index[idx] : null;
      if (uVal != null && !Number.isNaN(uVal)) {
        slotMaxUv = Math.max(slotMaxUv, uVal);
      }

      const cVal = hourly.weather_code ? hourly.weather_code[idx] : null;
      if (cVal != null && !Number.isNaN(cVal)) {
        slotCodes.push(cVal);
      }
    }

    const isPast = validHours === 0;
    const isSunset = sunsetHour >= 0 && spec.hours.includes(sunsetHour);
    const isNightSlot = spec.isNight || (sunsetHour >= 0 && spec.hours[0] > sunsetHour);
    const bgStyle = isSunset ? `background:${sunsetBg};` : (isNightSlot ? `background:${nightBg};` : '');
    const splitClass = sIdx === 2 ? ' night-split' : '';

    if (isPast) {
      return `
        <div class="widget-ih-col${splitClass}" style="${bgStyle}">
          <div class="widget-ih-top">
            <div class="widget-ih-time" style="color:${pastTimeColor};">${spec.label}</div>
            <div class="widget-ih-icon">&nbsp;</div>
          </div>
          <div class="widget-ih-cell widget-ih-wind">&nbsp;</div>
          <div class="widget-ih-cell widget-ih-temp">&nbsp;</div>
          <div class="widget-ih-cell widget-ih-rain">&nbsp;</div>
          <div class="widget-ih-cell widget-ih-uv">&nbsp;</div>
        </div>
      `;
    }

    const slotIcon = pickInteractiveSlotEmojiWeb(slotCodes, rainTotal, isNightSlot);
    const avgWind = windCnt > 0 ? Math.round(windSum / windCnt) : null;
    const avgDeg = dirCnt > 0
      ? Math.round((((Math.atan2(sinSum, cosSum) * 180) / Math.PI) % 360 + 360) % 360)
      : 0;
    const avgTemp = tempCnt > 0 ? Math.round(tempSum / tempCnt) : null;

    // 1.º Viento (media)
    let windCellHtml = '&nbsp;';
    if (avgWind !== null) {
      const wCol = avgWind >= windThreshold ? palette.red : palette.green;
      const arr = degToArrow(avgDeg);
      windCellHtml = `${renderWindArrowSvg(arr, wCol)}<span style="color:${wCol};">${avgWind}</span>`;
    }

    // 2.º Temperatura (media)
    let tempCellHtml = '&nbsp;';
    if (avgTemp !== null) {
      const tCol = avgTemp >= 30 ? palette.red : (avgTemp <= 10 ? palette.blue : palette.green);
      tempCellHtml = `<span style="color:${tCol};">${avgTemp}°</span>`;
    }

    // 3.º Lluvia (total del rango SIN paraguas: nada si 0, "0" si >0 y <0.5, redondeo si >=0.5)
    let rainCellHtml = '&nbsp;';
    if (rainTotal > 0.0001) {
      const rainLabel = rainTotal < 0.5 ? '0' : String(Math.round(rainTotal));
      rainCellHtml = `<span style="color:${palette.rainBlue};">${rainLabel}</span>`;
    }

    // 4.º UV (solo si >= 2.95, igual que la previsión del día)
    let uvCellHtml = '&nbsp;';
    if (slotMaxUv >= 2.95) {
      const uvDisp = Math.max(3, Math.round(slotMaxUv));
      const uvCol = uvDisp >= 6 ? palette.red : palette.orange;
      uvCellHtml = `<span style="color:${uvCol};">${uvDisp}</span>`;
    }

    return `
      <div class="widget-ih-col${splitClass}" style="${bgStyle}">
        <div class="widget-ih-top">
          <div class="widget-ih-time" style="color:${timeColor};">${spec.label}</div>
          <div class="widget-ih-icon">${slotIcon}</div>
        </div>
        <div class="widget-ih-cell widget-ih-wind">${windCellHtml}</div>
        <div class="widget-ih-cell widget-ih-temp">${tempCellHtml}</div>
        <div class="widget-ih-cell widget-ih-rain">${rainCellHtml}</div>
        <div class="widget-ih-cell widget-ih-uv">${uvCellHtml}</div>
      </div>
    `;
  }).join('');

  const darkClass = palette.isDark ? ' dark' : '';
  const backTitle = tr('Volver a la previsión de 4 días', 'Back to 4-day forecast');
  container.innerHTML = `
    <div class="widget-selected-day-card${darkClass}" onclick="closeInteractiveWidgetDay(event)" title="${backTitle}">
      ${selectedCardInnerHtml}
    </div>
    <div class="widget-interactive-hourly" onclick="event.stopPropagation()">
      ${colsHtml}
    </div>
  `;
}

// =========================================================================
// 1B. RESUMEN INTELIGENTE DEL DÍA («DE UN VISTAZO»)
// =========================================================================
function renderSmartDailySummary(data) {
  const pill = document.getElementById('smartSummaryPill');
  if (!pill || !data || !data.hourly || !data.hourly.time) return;

  const hourly = data.hourly;
  const nowParts = getMadridNowParts();
  const todayStr = nowParts.dateStr;
  const nowKey = `${todayStr}T${String(nowParts.hour).padStart(2, '0')}`;

  const futureToday = [];
  const next12 = [];
  for (let i = 0; i < hourly.time.length; i++) {
    const ts = hourly.time[i];
    if (!ts || ts.substring(0, 13) < nowKey) continue;
    if (next12.length < 12) next12.push(i);
    if (ts.startsWith(todayStr)) futureToday.push(i);
  }

  const scope = futureToday.length >= 2 ? futureToday : next12;
  const summaryCard = document.getElementById('cardDailySummary');
  if (scope.length === 0) {
    if (summaryCard) summaryCard.style.display = 'none';
    setCardStatusColor('cardDailySummary', 'ok');
    return;
  }

  const isNightOnly = futureToday.length < 2;
  const windThreshold = parseFloat(localStorage.getItem('notif_wind_threshold') || '35');

  let minT = Infinity, maxT = -Infinity;
  let firstRainHour = null, firstRainIsNow = false, sumRain = 0;
  let maxWind = 0, maxGust = 0;
  let maxUv = 0, uvStartH = null, uvEndH = null;

  scope.forEach((idx, pos) => {
    const ts = hourly.time[idx] || '';
    const hNum = parseInt(ts.substring(11, 13), 10);
    const tVal = hourly.temperature_2m ? hourly.temperature_2m[idx] : null;
    if (tVal != null && !Number.isNaN(tVal)) {
      const rT = Math.round(tVal);
      if (rT < minT) minT = rT;
      if (rT > maxT) maxT = rT;
    }

    const rVal = hourly.precipitation ? (hourly.precipitation[idx] ?? 0) : 0;
    if (rVal >= 0.2) {
      sumRain += rVal;
      if (firstRainHour === null && !Number.isNaN(hNum)) {
        firstRainHour = hNum;
        firstRainIsNow = (pos === 0);
      }
    }

    const wVal = hourly.wind_speed_10m ? Math.round(hourly.wind_speed_10m[idx] ?? 0) : 0;
    const gVal = hourly.wind_gusts_10m ? Math.round(hourly.wind_gusts_10m[idx] ?? 0) : 0;
    if (wVal > maxWind) maxWind = wVal;
    if (gVal > maxGust) maxGust = gVal;

    const uVal = hourly.uv_index ? Math.round(hourly.uv_index[idx] ?? 0) : 0;
    if (uVal >= 3) {
      if (uVal > maxUv) maxUv = uVal;
      if (!Number.isNaN(hNum)) {
        if (uvStartH === null) uvStartH = hNum;
        uvEndH = hNum;
      }
    }
  });

  const parts = [];
  let hasRainAlert = false;
  let hasWarnAlert = false;

  if (firstRainHour !== null && sumRain >= 0.2) {
    hasRainAlert = true;
    const rainFmt = sumRain >= 10 ? `${Math.round(sumRain)} l` : `${sumRain.toFixed(1)} l`;
    parts.push(firstRainIsNow ? `☔ Lluvia ahora (${rainFmt})` : `☔ Paraguas desde las ${firstRainHour}h (${rainFmt})`);
  }

  if (maxWind >= windThreshold) {
    hasWarnAlert = true;
    parts.push(`💨 Viento fuerte (${maxWind} km/h)`);
  } else if (maxGust >= windThreshold + 12) {
    hasWarnAlert = true;
    parts.push(`💨 Rachas de ${maxGust} km/h`);
  }

  if (maxT !== -Infinity && maxT >= 32) {
    hasWarnAlert = true;
    parts.push(`🥵 Calor intenso (${maxT}°)`);
  } else if (minT !== Infinity && minT <= 8) {
    parts.push(`🧥 Abrigo (mín ${minT}°)`);
  }

  if (maxUv >= 3 && uvStartH !== null) {
    const uvRange = (uvEndH !== null && uvEndH !== uvStartH) ? `${uvStartH}–${uvEndH}h` : `${uvStartH}h`;
    parts.push(`☀️ UV ${maxUv} (${uvRange})`);
  }

  const tempRange = (minT !== Infinity && maxT !== -Infinity)
    ? (minT === maxT ? `${maxT}°` : `${minT}°–${maxT}°`)
    : '';

  let summaryText = '';
  if (parts.length === 0) {
    summaryText = isNightOnly
      ? `🌙 Noche tranquila${tempRange ? ` (${tempRange})` : ''}, sin lluvia ni viento`
      : `🟢 Día agradable${tempRange ? ` (${tempRange})` : ''}, sin lluvia ni viento`;
  } else if (!hasRainAlert && !hasWarnAlert && tempRange) {
    summaryText = `🌤️ ${tempRange} · ${parts.join(' · ')} · Sin lluvia`;
  } else {
    summaryText = parts.join(' · ');
  }

  if (summaryCard) summaryCard.style.display = 'block';
  pill.classList.remove('tone-rain', 'tone-warn');
  if (hasWarnAlert) {
    pill.classList.add('tone-warn');
    setCardStatusColor('cardDailySummary', 'warn');
  } else if (hasRainAlert) {
    pill.classList.add('tone-rain');
    setCardStatusColor('cardDailySummary', 'info');
  } else {
    setCardStatusColor('cardDailySummary', 'ok');
  }
  pill.textContent = summaryText;
}

// =========================================================================
// 2. TARJETA DE AVISOS OFICIALES AEMET (www.aemet.es - Plan Meteoalerta)
//    Solo avisos oficiales vigentes (hoy – pasado mañana), sin inventar avisos.
// =========================================================================
const AEMET_WARNINGS_CACHE_TTL_MS = 20 * 60 * 1000;
let aemetWarningsLoadSeq = 0;

const AEMET_PROVINCES_INDEX = [
  // Andalucía (61)
  { ine: '04', ccaa: '61', name: 'Almería', lat: 36.84, lon: -2.46 },
  { ine: '11', ccaa: '61', name: 'Cádiz', lat: 36.53, lon: -5.85 },
  { ine: '14', ccaa: '61', name: 'Córdoba', lat: 37.88, lon: -4.78 },
  { ine: '18', ccaa: '61', name: 'Granada', lat: 37.18, lon: -3.60 },
  { ine: '21', ccaa: '61', name: 'Huelva', lat: 37.26, lon: -6.94 },
  { ine: '23', ccaa: '61', name: 'Jaén', lat: 37.77, lon: -3.79 },
  { ine: '29', ccaa: '61', name: 'Málaga', lat: 36.72, lon: -4.42 },
  { ine: '41', ccaa: '61', name: 'Sevilla', lat: 37.39, lon: -5.98 },
  // Aragón (62)
  { ine: '22', ccaa: '62', name: 'Huesca', lat: 42.14, lon: -0.41 },
  { ine: '44', ccaa: '62', name: 'Teruel', lat: 40.35, lon: -1.11 },
  { ine: '50', ccaa: '62', name: 'Zaragoza', lat: 41.65, lon: -0.89 },
  // Asturias (63)
  { ine: '33', ccaa: '63', name: 'Asturias', lat: 43.36, lon: -5.85 },
  // Illes Balears (64) -> Feed CCAA
  { ine: '07', ccaa: '64', name: 'Illes Balears', lat: 39.57, lon: 2.65, useCcaa: true },
  // Canarias (65) -> Feed CCAA filtrado por isla
  { ine: '35', ccaa: '65', name: 'Las Palmas', lat: 28.12, lon: -15.43, useCcaa: true, islands: ['gran canaria', 'lanzarote', 'fuerteventura', 'la graciosa', 'las palmas'] },
  { ine: '38', ccaa: '65', name: 'Santa Cruz de Tenerife', lat: 28.47, lon: -16.25, useCcaa: true, islands: ['tenerife', 'la palma', 'la gomera', 'el hierro'] },
  // Cantabria (66)
  { ine: '39', ccaa: '66', name: 'Cantabria', lat: 43.46, lon: -3.81 },
  // Castilla y León (67)
  { ine: '05', ccaa: '67', name: 'Ávila', lat: 40.66, lon: -4.70 },
  { ine: '09', ccaa: '67', name: 'Burgos', lat: 42.34, lon: -3.70 },
  { ine: '24', ccaa: '67', name: 'León', lat: 42.60, lon: -5.57 },
  { ine: '34', ccaa: '67', name: 'Palencia', lat: 42.01, lon: -4.53 },
  { ine: '37', ccaa: '67', name: 'Salamanca', lat: 40.97, lon: -5.66 },
  { ine: '40', ccaa: '67', name: 'Segovia', lat: 40.95, lon: -4.12 },
  { ine: '42', ccaa: '67', name: 'Soria', lat: 41.76, lon: -2.47 },
  { ine: '47', ccaa: '67', name: 'Valladolid', lat: 41.65, lon: -4.72 },
  { ine: '49', ccaa: '67', name: 'Zamora', lat: 41.50, lon: -5.74 },
  // Castilla-La Mancha (68)
  { ine: '02', ccaa: '68', name: 'Albacete', lat: 38.99, lon: -1.86 },
  { ine: '13', ccaa: '68', name: 'Ciudad Real', lat: 38.99, lon: -3.93 },
  { ine: '16', ccaa: '68', name: 'Cuenca', lat: 40.07, lon: -2.14 },
  { ine: '19', ccaa: '68', name: 'Guadalajara', lat: 40.63, lon: -3.16 },
  { ine: '45', ccaa: '68', name: 'Toledo', lat: 39.86, lon: -4.02 },
  // Cataluña (69)
  { ine: '08', ccaa: '69', name: 'Barcelona', lat: 41.39, lon: 2.17 },
  { ine: '17', ccaa: '69', name: 'Girona', lat: 41.98, lon: 2.82 },
  { ine: '25', ccaa: '69', name: 'Lleida', lat: 41.62, lon: 0.62 },
  { ine: '43', ccaa: '69', name: 'Tarragona', lat: 41.12, lon: 1.24 },
  // Extremadura (70)
  { ine: '06', ccaa: '70', name: 'Badajoz', lat: 38.88, lon: -6.97 },
  { ine: '10', ccaa: '70', name: 'Cáceres', lat: 39.48, lon: -6.37 },
  // Galicia (71)
  { ine: '15', ccaa: '71', name: 'A Coruña', lat: 43.36, lon: -8.41 },
  { ine: '27', ccaa: '71', name: 'Lugo', lat: 43.01, lon: -7.56 },
  { ine: '32', ccaa: '71', name: 'Ourense', lat: 42.34, lon: -7.86 },
  { ine: '36', ccaa: '71', name: 'Pontevedra', lat: 42.43, lon: -8.64 },
  // Comunidad de Madrid (72)
  { ine: '28', ccaa: '72', name: 'Madrid', lat: 40.42, lon: -3.70 },
  // Región de Murcia (73)
  { ine: '30', ccaa: '73', name: 'Murcia', lat: 37.99, lon: -1.13 },
  // Comunidad Foral de Navarra (74)
  { ine: '31', ccaa: '74', name: 'Navarra', lat: 42.81, lon: -1.64 },
  // País Vasco (75)
  { ine: '01', ccaa: '75', name: 'Araba/Álava', lat: 42.85, lon: -2.67 },
  { ine: '48', ccaa: '75', name: 'Bizkaia', lat: 43.26, lon: -2.93 },
  { ine: '20', ccaa: '75', name: 'Gipuzkoa', lat: 43.32, lon: -1.98 },
  // La Rioja (76)
  { ine: '26', ccaa: '76', name: 'La Rioja', lat: 42.46, lon: -2.45 },
  // Comunitat Valenciana (77)
  { ine: '03', ccaa: '77', name: 'Alicante', lat: 38.35, lon: -0.49 },
  { ine: '12', ccaa: '77', name: 'Castellón', lat: 39.99, lon: -0.05 },
  { ine: '46', ccaa: '77', name: 'Valencia', lat: 39.47, lon: -0.38 },
  // Ceuta (78) & Melilla (79) -> Feed CCAA
  { ine: '51', ccaa: '78', name: 'Ceuta', lat: 35.89, lon: -5.32, useCcaa: true },
  { ine: '52', ccaa: '79', name: 'Melilla', lat: 35.29, lon: -2.94, useCcaa: true }
];

const AEMET_CITY_ALIASES = {
  'palma': '07', 'mallorca': '07', 'menorca': '07', 'ibiza': '07', 'eivissa': '07', 'formentera': '07', 'baleares': '07',
  'las palmas': '35', 'gran canaria': '35', 'lanzarote': '35', 'fuerteventura': '35', 'arrecife': '35', 'puerto del rosario': '35',
  'tenerife': '38', 'santa cruz de tenerife': '38', 'la laguna': '38', 'la palma': '38', 'la gomera': '38', 'el hierro': '38',
  'oviedo': '33', 'gijon': '33', 'aviles': '33',
  'santander': '39', 'torrelavega': '39',
  'pamplona': '31', 'iruna': '31', 'tudela': '31',
  'logrono': '26', 'calahorra': '26',
  'bilbao': '48', 'barakaldo': '48', 'getxo': '48', 'vizcaya': '48',
  'san sebastian': '20', 'donostia': '20', 'irun': '20', 'guipuzcoa': '20',
  'vitoria': '01', 'gasteiz': '01', 'alava': '01',
  'vigo': '36', 'santiago de compostela': '15', 'la coruna': '15', 'coruna': '15', 'orense': '32',
  'gerona': '17', 'lerida': '25', 'alacant': '03', 'castello': '12',
  'jerez': '11', 'algeciras': '11', 'chiclana': '11', 'san fernando': '11', 'conil': '11', 'tarifa': '11', 'rota': '11',
  'marbella': '29', 'cartagena': '30', 'elche': '03', 'benidorm': '03'
};

function normalizeAemetText(str) {
  return String(str || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .trim();
}

function isCoordsInSpain(lat, lon) {
  if (typeof lat !== 'number' || typeof lon !== 'number' || Number.isNaN(lat) || Number.isNaN(lon)) return false;
  const inPeninsulaOrBalears = (lat >= 35.0 && lat <= 44.2 && lon >= -10.0 && lon <= 4.8);
  const inCanarias = (lat >= 27.4 && lat <= 29.6 && lon >= -18.5 && lon <= -13.2);
  return inPeninsulaOrBalears || inCanarias;
}

function resolveAemetProvince(city, lat, lon) {
  if (lat !== null && lon !== null && !isCoordsInSpain(lat, lon)) return null;

  const cleanCity = normalizeAemetText(city);
  if (cleanCity) {
    for (const [alias, ine] of Object.entries(AEMET_CITY_ALIASES)) {
      if (cleanCity === alias || cleanCity.includes(alias)) {
        const found = AEMET_PROVINCES_INDEX.find(p => p.ine === ine);
        if (found) return found;
      }
    }
    for (const p of AEMET_PROVINCES_INDEX) {
      const variants = p.name.split('/').map(v => normalizeAemetText(v)).filter(Boolean);
      if (variants.some(v => cleanCity === v || cleanCity.includes(v))) {
        return p;
      }
    }
  }

  if (typeof lat === 'number' && typeof lon === 'number' && !Number.isNaN(lat) && !Number.isNaN(lon)) {
    let best = null;
    let bestKm = Infinity;
    for (const p of AEMET_PROVINCES_INDEX) {
      const dLat = (lat - p.lat) * 111.0;
      const dLon = (lon - p.lon) * 111.0 * Math.cos(((lat + p.lat) / 2) * Math.PI / 180);
      const km = Math.sqrt(dLat * dLat + dLon * dLon);
      if (km < bestKm) {
        bestKm = km;
        best = p;
      }
    }
    if (best && bestKm <= 165) return best;
  }
  return null;
}

function getAemetRssUrl(prov) {
  return prov.useCcaa
    ? `https://www.aemet.es/documentos_d/eltiempo/prediccion/avisos/rss/CAP_AFAC${prov.ccaa}_RSS.xml`
    : `https://www.aemet.es/documentos_d/eltiempo/prediccion/avisos/rss/CAP_AFAP${prov.ccaa}${prov.ine}_RSS.xml`;
}

function getAemetWebUrl(prov) {
  return prov.useCcaa
    ? `https://www.aemet.es/es/eltiempo/prediccion/avisos?w=hoy&a=a${prov.ccaa}`
    : `https://www.aemet.es/es/eltiempo/prediccion/avisos?w=hoy&p=${prov.ccaa}${prov.ine}`;
}

function parseAemetDateTimeRangeMs(description) {
  // Ej.: "de 00:00 12-12-2026 CET (UTC+1) a 05:59 12-12-2026 CET (UTC+1)."
  const re = /(\d{2}):(\d{2})\s+(\d{2})-(\d{2})-(\d{4})\s+([A-Z]+)(?:\s*\(UTC([+-]\d+)?\))?/g;
  const matches = [];
  let m;
  while ((m = re.exec(description || '')) !== null) {
    const hour = parseInt(m[1], 10);
    const min = parseInt(m[2], 10);
    const day = parseInt(m[3], 10);
    const month = parseInt(m[4], 10);
    const year = parseInt(m[5], 10);
    const tzAbbr = m[6] || '';
    const utcOffRaw = m[7];
    let offsetHours = 0;
    if (utcOffRaw) {
      offsetHours = parseInt(utcOffRaw, 10) || 0;
    } else if (tzAbbr === 'CEST') {
      offsetHours = 2;
    } else if (tzAbbr === 'CET' || tzAbbr === 'WEST') {
      offsetHours = 1;
    } else {
      offsetHours = 0;
    }
    const ms = Date.UTC(year, month - 1, day, hour - offsetHours, min, 0);
    matches.push(ms);
  }
  return {
    startMs: matches.length >= 1 ? matches[0] : 0,
    endMs: matches.length >= 2 ? matches[1] : 0
  };
}

function formatAemetScheduleLabel(startMs, endMs, timeZone) {
  if (!startMs || !endMs) return 'Vigente según AEMET';
  const dayFmt = new Intl.DateTimeFormat('en-CA', { timeZone, year: 'numeric', month: '2-digit', day: '2-digit' });
  const hmFmt = new Intl.DateTimeFormat('es-ES', { timeZone, hour: '2-digit', minute: '2-digit', hour12: false });
  const weekdayFmt = new Intl.DateTimeFormat('es-ES', { timeZone, weekday: 'short', day: 'numeric' });

  const now = Date.now();
  const todayStr = dayFmt.format(new Date(now));
  const tomorrowStr = dayFmt.format(new Date(now + 24 * 3600 * 1000));
  const dayAfterStr = dayFmt.format(new Date(now + 48 * 3600 * 1000));

  const labelForDay = (ms) => {
    const ymd = dayFmt.format(new Date(ms));
    if (ymd === todayStr) return 'Hoy';
    if (ymd === tomorrowStr) return 'Mañana';
    if (ymd === dayAfterStr) return 'Pasado mañana';
    const raw = weekdayFmt.format(new Date(ms));
    return raw.charAt(0).toUpperCase() + raw.slice(1);
  };

  const sDay = dayFmt.format(new Date(startMs));
  const eDay = dayFmt.format(new Date(endMs));
  const sHm = hmFmt.format(new Date(startMs));
  const eHm = hmFmt.format(new Date(endMs));

  if (sDay === eDay) {
    return `${labelForDay(startMs)} · ${sHm} – ${eHm}`;
  }
  return `${labelForDay(startMs)} ${sHm} – ${labelForDay(endMs)} ${eHm}`;
}

function parseAemetOfficialRssItems(items, prov) {
  const nowMs = Date.now();
  const timeZone = prov.ccaa === '65' ? 'Atlantic/Canary' : 'Europe/Madrid';
  const parsed = [];

  for (const item of (items || [])) {
    const title = String(item.title || '').trim();
    const link = String(item.link || '').trim();
    const rawDesc = String(item.description || '').replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim();
    if (!title) continue;

    const lowerTitle = normalizeAemetText(title);
    if (lowerTitle.includes('estado completo') || link.toLowerCase().endsWith('.tar.gz')) {
      continue;
    }

    const levelSource = `${lowerTitle} ${normalizeAemetText(rawDesc)}`;
    let level = null;
    if (levelSource.includes('nivel rojo')) level = 'ROJO';
    else if (levelSource.includes('nivel naranja')) level = 'NARANJA';
    else if (levelSource.includes('nivel amarillo')) level = 'AMARILLO';
    if (!level) continue;

    const parts = title.split('.').map(s => s.trim()).filter(Boolean);
    const phenomenon = parts.length >= 3 ? parts[2] : 'Fenómeno adverso';
    const zone = parts.length >= 4 ? parts.slice(3).join('. ') : prov.name;

    // En Canarias el RSS es autonómico: filtrar por las islas de la provincia
    if (prov.islands && prov.islands.length > 0) {
      const hay = normalizeAemetText(`${zone} ${title} ${rawDesc}`);
      if (!prov.islands.some(k => hay.includes(k))) continue;
    }

    const { startMs, endMs } = parseAemetDateTimeRangeMs(rawDesc);
    // Descartar avisos cuya hora oficial de fin ya ha pasado
    if (endMs > 0 && endMs < nowMs) continue;

    const levelEmoji = level === 'ROJO' ? '🔴' : (level === 'NARANJA' ? '🟠' : '🟡');
    const isActiveNow = startMs > 0 && endMs > 0 && nowMs >= startMs && nowMs <= endMs;

    parsed.push({
      level,
      levelEmoji,
      phenomenon,
      zone,
      description: rawDesc,
      startMs,
      endMs,
      isActiveNow,
      scheduleLabel: formatAemetScheduleLabel(startMs, endMs, timeZone)
    });
  }

  // Deduplicar y ordenar por gravedad, vigencia inmediata y hora de inicio
  const seen = new Set();
  const unique = [];
  for (const w of parsed) {
    const k = `${w.level}|${w.phenomenon}|${w.zone}|${w.startMs}|${w.endMs}`;
    if (!seen.has(k)) {
      seen.add(k);
      unique.push(w);
    }
  }
  const rank = { ROJO: 3, NARANJA: 2, AMARILLO: 1 };
  unique.sort((a, b) => {
    const rDiff = (rank[b.level] || 0) - (rank[a.level] || 0);
    if (rDiff !== 0) return rDiff;
    if (a.isActiveNow !== b.isActiveNow) return a.isActiveNow ? -1 : 1;
    return (a.startMs || 0) - (b.startMs || 0);
  });
  return unique;
}

function renderOfficialAemetWarningsUI(prov, warnings, checkedTimeLabel, fetchOk) {
  const titleEl = document.getElementById('warningsCardTitle');
  const body = document.getElementById('warningsBody');
  if (!body) return;

  if (!prov) {
    if (titleEl) titleEl.textContent = '⚠️ Avisos AEMET';
    setCardStatusColor('cardWarnings', 'ok');
    body.innerHTML = `
      <div class="aemet-warning-sub">Los avisos oficiales de AEMET (Plan Meteoalerta) solo están disponibles para ubicaciones de España.</div>
    `;
    return;
  }

  const webUrl = getAemetWebUrl(prov);
  const nowMs = Date.now();
  const activeWarnings = (warnings || []).filter(w => !(w.endMs > 0 && w.endMs < nowMs));
  const timeZone = prov.ccaa === '65' ? 'Atlantic/Canary' : 'Europe/Madrid';

  if (!fetchOk) {
    if (titleEl) titleEl.textContent = `⚠️ Avisos AEMET (${prov.name})`;
    setCardStatusColor('cardWarnings', 'ok');
    body.innerHTML = `
      <div class="aemet-warning-sub" style="font-weight:700; margin-bottom:4px;">No se ha podido consultar el canal oficial de avisos de AEMET ahora mismo.</div>
      <div class="aemet-warning-sub">No se muestran avisos estimados para evitar falsas alertas. Puedes reintentar o abrir la web oficial de AEMET.</div>
      <div class="aemet-warning-footer">
        <div class="aemet-warning-actions">
          <a class="aemet-warning-btn" href="${webUrl}" target="_blank" rel="noopener noreferrer">🌐 Ver en aemet.es</a>
          <button type="button" class="aemet-warning-btn" onclick="loadOfficialAemetWarningsCard(true)">🔄 Reintentar</button>
        </div>
      </div>
    `;
    return;
  }

  const hasSevere = activeWarnings.some(w => w.level === 'ROJO' || w.level === 'NARANJA');
  const sev = activeWarnings.length === 0 ? 'ok' : (hasSevere ? 'alert' : 'warn');
  setCardStatusColor('cardWarnings', sev);

  if (titleEl) {
    const badge = activeWarnings.length > 0
      ? ` · ${activeWarnings.length} ${activeWarnings.length === 1 ? 'activo' : 'activos'}`
      : '';
    titleEl.textContent = `⚠️ Avisos AEMET (${prov.name})${badge}`;
  }

  let contentHtml = '';
  if (activeWarnings.length === 0) {
    contentHtml = `
      <div class="aemet-warning-ok-title">🟢 Sin avisos oficiales activos en ${escapeHtml(prov.name)}</div>
      <div class="aemet-warning-sub">No hay avisos amarillos, naranjas ni rojos vigentes publicados por AEMET (hoy – pasado mañana) para esta provincia.</div>
    `;
  } else {
    contentHtml = activeWarnings.map(w => {
      const lvlClass = w.level === 'ROJO' ? 'level-rojo' : (w.level === 'NARANJA' ? 'level-naranja' : 'level-amarillo');
      const isNow = w.startMs > 0 && w.endMs > 0 && nowMs >= w.startMs && nowMs <= w.endMs;
      const statusTag = isNow ? ' · EN VIGOR' : '';
      const sched = formatAemetScheduleLabel(w.startMs, w.endMs, timeZone);
      return `
        <div class="aemet-warning-card ${lvlClass}">
          <div class="aemet-warning-title ${lvlClass}">${w.levelEmoji} ${escapeHtml(w.phenomenon)} · Aviso ${w.level}${statusTag}</div>
          <div class="aemet-warning-meta">📍 ${escapeHtml(w.zone)} · 🕒 ${escapeHtml(sched)}</div>
          ${w.description ? `<div class="aemet-warning-desc">${escapeHtml(w.description)}</div>` : ''}
        </div>
      `;
    }).join('');
  }

  body.innerHTML = `
    ${contentHtml}
    <div class="aemet-warning-footer">
      <div class="aemet-warning-source">Fuente oficial: AEMET Meteoalerta (www.aemet.es) · Consultado ${escapeHtml(checkedTimeLabel || '--:--')}</div>
      <div class="aemet-warning-actions">
        <a class="aemet-warning-btn" href="${webUrl}" target="_blank" rel="noopener noreferrer">🌐 Ver en aemet.es</a>
        <button type="button" class="aemet-warning-btn" onclick="loadOfficialAemetWarningsCard(true)">🔄 Actualizar</button>
      </div>
    </div>
  `;
}

async function loadOfficialAemetWarningsCard(forceRefresh = false) {
  const body = document.getElementById('warningsBody');
  const titleEl = document.getElementById('warningsCardTitle');
  if (!body) return;

  const mySeq = ++aemetWarningsLoadSeq;
  const prov = resolveAemetProvince(currentCity, currentLat, currentLon);
  if (!prov) {
    renderOfficialAemetWarningsUI(null, [], '', true);
    return;
  }

  const cacheKey = `aemet_official_rss_v1_${prov.ccaa}_${prov.ine}`;
  if (!forceRefresh) {
    try {
      const cachedRaw = localStorage.getItem(cacheKey);
      if (cachedRaw) {
        const cached = JSON.parse(cachedRaw);
        if (cached && (Date.now() - cached.ts) < AEMET_WARNINGS_CACHE_TTL_MS && Array.isArray(cached.warnings)) {
          renderOfficialAemetWarningsUI(prov, cached.warnings, cached.checkedTime || '--:--', true);
          return;
        }
      }
    } catch (_e) {}
  }

  if (titleEl) titleEl.textContent = `⚠️ Avisos AEMET (${prov.name})`;
  body.innerHTML = `<div class="aemet-warning-sub">Consultando avisos oficiales de AEMET para ${escapeHtml(prov.name)}...</div>`;

  const rssUrl = getAemetRssUrl(prov);
  const proxyUrl = `https://api.rss2json.com/v1/api.json?rss_url=${encodeURIComponent(rssUrl)}`;

  try {
    const resp = await fetch(proxyUrl, { cache: 'no-cache' });
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
    const json = await resp.json();
    if (!json || json.status !== 'ok' || !Array.isArray(json.items)) {
      throw new Error('Respuesta RSS inválida');
    }
    if (mySeq !== aemetWarningsLoadSeq) return;

    const warnings = parseAemetOfficialRssItems(json.items, prov);
    const checkedTime = new Date().toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit' });
    try {
      localStorage.setItem(cacheKey, JSON.stringify({
        ts: Date.now(),
        checkedTime,
        warnings
      }));
    } catch (_e) {}

    renderOfficialAemetWarningsUI(prov, warnings, checkedTime, true);
  } catch (err) {
    if (mySeq !== aemetWarningsLoadSeq) return;
    console.warn('Error consultando avisos oficiales AEMET:', err);
    renderOfficialAemetWarningsUI(prov, [], '', false);
  }
}

// =========================================================================
// 3. TIMELINE HORARIA + SOL + LUNA + MAREAS + BARRA RÁPIDA DE 7 DÍAS
// =========================================================================
function formatLiters(rainMm) {
  if (!rainMm || rainMm < 0.05) return '';
  if (rainMm >= 10) return `${Math.round(rainMm)} l`;
  if (Math.abs(rainMm - Math.round(rainMm)) < 0.05) return `${Math.round(rainMm)} l`;
  return `${rainMm.toFixed(1)} l`;
}

function render168HoursTimeline(data, marineData) {
  const tidesMap = (marineData && marineData.tides) ? marineData.tides : {};
  const marineSummaries = (marineData && marineData.dailySummary) ? marineData.dailySummary : {};
  const hourly = data.hourly;
  const daily = data.daily;
  const daysFull = ['Domingo', 'Lunes', 'Martes', 'Miércoles', 'Jueves', 'Viernes', 'Sábado'];
  const nowParts = getMadridNowParts();
  const todayDateStr = nowParts.dateStr;
  const tomorrowDateStr = addDaysYmd(todayDateStr, 1);
  const currentMinuteOfDay = nowParts.hour * 60 + nowParts.minute;
  const nearCoast = getNearestCoastPoint(currentLat, currentLon) !== null;
  const lunarWindow = getLunarPhotoWindow();

  const cloudByDateHour = {};
  const mapByDay = {};
  for (let i = 0; i < hourly.time.length; i++) {
    const tStr = hourly.time[i];
    if (!tStr) continue;
    const dateStr = tStr.substring(0, 10);
    const hr = parseInt(tStr.substring(11, 13), 10) || 0;
    const cRaw = hourly.cloud_cover ? hourly.cloud_cover[i] : null;
    if (cRaw != null && !Number.isNaN(cRaw)) {
      cloudByDateHour[tStr.substring(0, 13)] = Math.round(cRaw);
    }

    if (dateStr < todayDateStr) continue;
    if (dateStr === todayDateStr && hr < nowParts.hour) continue;

    if (!mapByDay[dateStr]) mapByDay[dateStr] = [];

    const temp = Math.round(hourly.temperature_2m[i] ?? 0);
    const appTemp = (hourly.apparent_temperature && hourly.apparent_temperature[i] != null) ? Math.round(hourly.apparent_temperature[i]) : null;
    const rain = hourly.precipitation[i] ?? 0;
    const rainProb = (hourly.precipitation_probability && hourly.precipitation_probability[i] != null) ? Math.round(hourly.precipitation_probability[i]) : null;
    const wind = Math.round(hourly.wind_speed_10m[i] ?? 0);
    const gust = (hourly.wind_gusts_10m && hourly.wind_gusts_10m[i] != null) ? Math.round(hourly.wind_gusts_10m[i]) : null;
    const windDir = hourly.wind_direction_10m ? (hourly.wind_direction_10m[i] ?? 0) : 0;
    const uv = Math.round(hourly.uv_index ? (hourly.uv_index[i] ?? 0) : 0);
    const humidity = (hourly.relative_humidity_2m && hourly.relative_humidity_2m[i] != null) ? Math.round(hourly.relative_humidity_2m[i]) : null;
    const dewPoint = (hourly.dew_point_2m && hourly.dew_point_2m[i] != null) ? Math.round(hourly.dew_point_2m[i]) : null;
    const cloudCover = cRaw != null ? Math.round(cRaw) : null;
    const cloudLow = (hourly.cloud_cover_low && hourly.cloud_cover_low[i] != null) ? Math.round(hourly.cloud_cover_low[i]) : null;
    const cloudMid = (hourly.cloud_cover_mid && hourly.cloud_cover_mid[i] != null) ? Math.round(hourly.cloud_cover_mid[i]) : null;
    const cloudHigh = (hourly.cloud_cover_high && hourly.cloud_cover_high[i] != null) ? Math.round(hourly.cloud_cover_high[i]) : null;
    const pNow = (hourly.surface_pressure && hourly.surface_pressure[i] != null) ? hourly.surface_pressure[i] : null;
    const pPrev = (i >= 3 && hourly.surface_pressure && hourly.surface_pressure[i - 3] != null) ? hourly.surface_pressure[i - 3] : null;
    const pressureHpa = pNow != null ? Math.round(pNow) : null;
    let pressureTrend = '';
    if (pNow != null && pPrev != null) {
      if (pNow - pPrev >= 1.2) pressureTrend = '↗️';
      else if (pNow - pPrev <= -1.2) pressureTrend = '↘️';
      else pressureTrend = '→';
    }

    const icon = wmoToEmoji(hourly.weather_code[i] ?? 0);
    const arrow = degToArrow(windDir);
    const bars = windBars(wind);

    const sunStatic = calculateSunTimesStatic(dateStr, currentLat, currentLon);
    const isDaylight = hr >= sunStatic.sunriseHour && hr <= sunStatic.sunsetHour;
    const outdoorBadge = isDaylight ? `🏃${evaluateSportsTrafficLight(temp, wind, rain, uv)}` : '';

    const isDark = isAppDarkTheme();
    const tempColor = temp >= 35 ? '#E53E3E' : (temp <= 10 ? (isDark ? '#60A5FA' : '#3182CE') : (isDark ? '#F1F5F9' : '#2D3748'));
    const windColor = bars.includes('|||') ? '#E53E3E' : (isDark ? '#94A3B8' : '#718096');

    mapByDay[dateStr].push({
      sortMinute: hr * 60,
      isAstro: false,
      timeStr: `${String(hr).padStart(2, '0')}:00`,
      icon,
      temp,
      tempColor,
      windStr: `${arrow} ${bars} ${wind}`,
      windColor,
      uv,
      rainLiters: formatLiters(rain),
      outdoorBadge,
      appTemp,
      gust,
      humidity,
      dewPoint,
      cloudCover,
      cloudLow,
      cloudMid,
      cloudHigh,
      pressureHpa,
      pressureTrend,
      rainProb
    });
  }

  const daysKeys = Object.keys(mapByDay).sort();
  let html = '';
  dayHeaderIds = [];
  const navDays = [];

  for (let idx = 0; idx < daysKeys.length; idx++) {
    const dateStr = daysKeys[idx];
    const items = mapByDay[dateStr];
    const { year, month, day } = parseYmd(dateStr);
    const dow = new Date(Date.UTC(year, month - 1, day)).getUTCDay();
    const dIdx = daily && daily.time ? daily.time.indexOf(dateStr) : idx;

    const dayLabel = dateStr === todayDateStr
      ? 'Hoy'
      : (dateStr === tomorrowDateStr ? `Mañana (${daysFull[dow]})` : `${daysFull[dow]} ${day}`);

    const sunStatic = calculateSunTimesStatic(dateStr, currentLat, currentLon);
    let srH = sunStatic.sunriseHour, srM = sunStatic.sunriseMin;
    let ssH = sunStatic.sunsetHour, ssM = sunStatic.sunsetMin;
    if (dIdx >= 0 && daily.sunrise && daily.sunrise[dIdx] && daily.sunrise[dIdx].length >= 16) {
      srH = parseInt(daily.sunrise[dIdx].substring(11, 13), 10);
      srM = parseInt(daily.sunrise[dIdx].substring(14, 16), 10);
    }
    if (dIdx >= 0 && daily.sunset && daily.sunset[dIdx] && daily.sunset[dIdx].length >= 16) {
      ssH = parseInt(daily.sunset[dIdx].substring(11, 13), 10);
      ssM = parseInt(daily.sunset[dIdx].substring(14, 16), 10);
    }
    const sunriseMins = srH * 60 + srM;
    const sunsetMins = ssH * 60 + ssM;

    items.push({
      sortMinute: sunriseMins, isAstro: true, isMoon: false, isTide: false, isGoodPhoto: false,
      timeStr: fmtMins(sunriseMins), iconEmoji: '🌅', title: 'Salida del Sol', details: ''
    });
    items.push({
      sortMinute: sunsetMins, isAstro: true, isMoon: false, isTide: false, isGoodPhoto: false,
      timeStr: fmtMins(sunsetMins), iconEmoji: '🌇', title: 'Puesta del Sol', details: ''
    });

    // 2. Luna filtrada por nubosidad horaria
    const moon = calculateAccurateMoonData(dateStr, currentLat, currentLon);
    if (moon.riseTotalMins >= 0) {
      const astroMatch = lunarWindow.isMoonriseGood(moon.riseTotalMins, sunsetMins);
      const rKey = `${dateStr}T${String(moon.riseHour).padStart(2, '0')}`;
      const rCloud = cloudByDateHour[rKey] != null ? cloudByDateHour[rKey] : -1;
      let rTitle = 'Salida de la Luna', rGood = false;
      if (astroMatch) {
        if (rCloud < 0 || rCloud < 40) { rTitle = 'Salida Luna (📷 ¡Óptima!)'; rGood = true; }
        else if (rCloud < 75) { rTitle = `Salida Luna (📷⛅ Nubes ${rCloud}%)`; rGood = true; }
        else { rTitle = `Salida Luna (📷☁️ Nublado ${rCloud}%)`; rGood = false; }
      }
      const cloudBit = rCloud >= 0 ? ` • ☁️ ${rCloud}%` : '';
      items.push({
        sortMinute: moon.riseTotalMins, isAstro: true, isMoon: true, isTide: false, isGoodPhoto: rGood,
        dateStr, timeStr: moon.riseTimeStr, iconEmoji: moon.phaseEmoji,
        title: rTitle,
        details: `Azimut: ${moon.riseAzimuth}° • ${moon.phaseName} (${moon.illumination}%)${cloudBit}`
      });
    }
    if (moon.setTotalMins >= 0) {
      const astroMatch = lunarWindow.isMoonsetGood(moon.setTotalMins, sunriseMins);
      const sKey = `${dateStr}T${String(moon.setHour).padStart(2, '0')}`;
      const sCloud = cloudByDateHour[sKey] != null ? cloudByDateHour[sKey] : -1;
      let sTitle = 'Puesta de la Luna', sGood = false;
      if (astroMatch) {
        if (sCloud < 0 || sCloud < 40) { sTitle = 'Puesta Luna (📷 ¡Óptima!)'; sGood = true; }
        else if (sCloud < 75) { sTitle = `Puesta Luna (📷⛅ Nubes ${sCloud}%)`; sGood = true; }
        else { sTitle = `Puesta Luna (📷☁️ Nublado ${sCloud}%)`; sGood = false; }
      }
      const cloudBit = sCloud >= 0 ? ` • ☁️ ${sCloud}%` : '';
      items.push({
        sortMinute: moon.setTotalMins, isAstro: true, isMoon: true, isTide: false, isGoodPhoto: sGood,
        dateStr, timeStr: moon.setTimeStr, iconEmoji: moon.phaseEmoji,
        title: sTitle,
        details: `Fase: ${moon.phaseName} (${moon.illumination}%)${cloudBit}`
      });
    }

    if (nearCoast) {
      const dayTides = (tidesMap && tidesMap[dateStr] && tidesMap[dateStr].length > 0)
        ? tidesMap[dateStr]
        : buildFallbackTidesForDay(dateStr);
      items.push(...dayTides);
    }

    const visibleItems = (dateStr === todayDateStr
      ? items.filter(it => it.isAstro ? it.sortMinute >= currentMinuteOfDay : it.sortMinute >= nowParts.hour * 60)
      : items
    ).sort((a, b) => a.sortMinute - b.sortMinute);

    if (visibleItems.length === 0) continue;

    const headerId = `dayHeader_${dayHeaderIds.length}`;
    dayHeaderIds.push(headerId);
    navDays.push({ idx: dayHeaderIds.length - 1, dayLabel });

    html += `<div class="day-divider" id="${headerId}">${dayLabel}</div>`;
    if (marineSummaries[dateStr]) {
      html += `<div class="marine-day-strip">${escapeHtml(marineSummaries[dateStr])}</div>`;
    }

    const isDark = isAppDarkTheme();
    for (const it of visibleItems) {
      if (it.isAstro) {
        const cls = it.isGoodPhoto ? 'good-photo' : ((it.isMoon || it.isTide) ? 'special-green' : '');
        const titleColor = it.isGoodPhoto
          ? (isDark ? '#60A5FA' : '#2B6CB0')
          : ((it.isMoon || it.isTide) ? (isDark ? '#86EFAC' : '#276749') : (isDark ? '#F1F5F9' : '#2D3748'));
        const clickAttr = it.isMoon ? `onclick="showLunarPhotoDetailModal('${it.dateStr}')"` : '';
        const clickCls = it.isMoon ? 'clickable' : '';
        html += `
          <div class="astro-row ${cls} ${clickCls}" ${clickAttr}>
            <div class="astro-time">${it.timeStr}</div>
            <div class="astro-title" style="color:${titleColor};">${it.iconEmoji} ${it.title}</div>
            <div class="astro-details">${it.details || ''}</div>
          </div>
        `;
      } else {
        const feelsStr = it.appTemp != null ? `🌡️ Sensación: ${it.appTemp}°` : '🌡️ Sensación: --';
        const gustStr = it.gust != null ? `💨 Rachas: ${it.gust} km/h` : '💨 Rachas: --';
        const humStr = it.humidity != null ? `💧 Humedad: ${it.humidity}%` : '💧 Humedad: --';
        const dewStr = it.dewPoint != null ? `🌫️ P. rocío: ${it.dewPoint}°` : '🌫️ P. rocío: --';
        const pressStr = it.pressureHpa != null ? `🧭 Presión: ${it.pressureHpa} hPa ${it.pressureTrend}` : '🧭 Presión: --';
        const probStr = it.rainProb != null ? `☔ Prob. lluvia: ${it.rainProb}%` : '☔ Prob. lluvia: --';
        const cloudLayers = (it.cloudLow != null && it.cloudMid != null && it.cloudHigh != null)
          ? ` (B:${it.cloudLow}% · M:${it.cloudMid}% · A:${it.cloudHigh}%)`
          : '';
        const cloudLine = it.cloudCover != null
          ? `<div class="tl-detail-full">☁️ Nubosidad: ${it.cloudCover}%${cloudLayers}</div>`
          : '';

        html += `
          <div class="timeline-card" onclick="this.classList.toggle('open')">
            <div class="timeline-row">
              <div class="tl-hour">${it.timeStr}</div>
              <div class="tl-icon">${it.icon}</div>
              <div class="tl-temp" style="color:${it.tempColor};">${it.temp}°</div>
              <div class="tl-wind" style="color:${it.windColor};">${it.windStr}</div>
              <div class="tl-uv">${it.uv >= UV_MIN_TO_SHOW ? 'UV' + it.uv : ''}</div>
              <div class="tl-rain">${it.rainLiters}</div>
              <div class="tl-outdoor">${it.outdoorBadge}</div>
            </div>
            <div class="timeline-detail">
              <div class="tl-detail-grid">
                <div>${feelsStr}</div>
                <div style="text-align:right;">${gustStr}</div>
                <div>${humStr}</div>
                <div style="text-align:right;">${dewStr}</div>
                <div>${pressStr}</div>
                <div style="text-align:right;">${probStr}</div>
                ${cloudLine}
              </div>
            </div>
          </div>
        `;
      }
    }
  }

  document.getElementById('hourlyTimeline').innerHTML = html;
  rebuildDayNavBar(navDays);
}

function formatShortDayChipLabel(dayLabel) {
  const clean = (dayLabel || '').trim();
  if (clean.toLowerCase() === 'hoy') return 'Hoy';
  if (clean.toLowerCase().startsWith('mañana')) {
    const tomStr = addDaysYmd(getMadridNowParts().dateStr, 1);
    const { year, month, day } = parseYmd(tomStr);
    const dow = new Date(Date.UTC(year, month - 1, day)).getUTCDay();
    const initials = ['D', 'L', 'M', 'X', 'J', 'V', 'S'];
    return `${initials[dow]} ${day}`;
  }
  const parts = clean.split(' ');
  const dName = (parts[0] || '').toLowerCase();
  const dNum = parts[1] || '';
  let initial = clean.slice(0, 1).toUpperCase();
  if (dName.startsWith('lun')) initial = 'L';
  else if (dName.startsWith('mar')) initial = 'M';
  else if (dName.startsWith('mié') || dName.startsWith('mie')) initial = 'X';
  else if (dName.startsWith('jue')) initial = 'J';
  else if (dName.startsWith('vie')) initial = 'V';
  else if (dName.startsWith('sáb') || dName.startsWith('sab')) initial = 'S';
  else if (dName.startsWith('dom')) initial = 'D';
  return dNum ? `${initial} ${dNum}` : initial;
}

function rebuildDayNavBar(navDays) {
  const bar = document.getElementById('dayNavBar');
  if (!bar) return;
  const visible = navDays.slice(0, 7);
  if (visible.length === 0) {
    bar.style.display = 'none';
    return;
  }
  bar.style.display = 'grid';
  bar.style.gridTemplateColumns = `repeat(${visible.length}, 1fr)`;
  bar.innerHTML = visible.map((d, i) => `
    <button class="day-nav-chip${i === 0 ? ' active' : ''}" id="dayChip_${i}" onclick="scrollToDayIndex(${i})">
      ${formatShortDayChipLabel(d.dayLabel)}
    </button>
  `).join('');
}

function highlightDayChip(activeIdx) {
  const clamped = Math.max(0, activeIdx);
  for (let i = 0; i < dayHeaderIds.length; i++) {
    const chip = document.getElementById(`dayChip_${i}`);
    if (chip) chip.classList.toggle('active', i === clamped);
  }
}

function scrollToDayIndex(idx) {
  if (idx === 0) {
    window.scrollTo({ top: 0, behavior: 'smooth' });
    highlightDayChip(0);
    return;
  }
  const targetId = dayHeaderIds[idx];
  if (!targetId) return;
  const el = document.getElementById(targetId);
  if (!el) return;
  const stickyH = (document.getElementById('stickyHeader')?.offsetHeight || 115) + 6;
  const topY = el.getBoundingClientRect().top + window.scrollY - stickyH;
  window.scrollTo({ top: Math.max(0, topY), behavior: 'smooth' });
  highlightDayChip(idx);
}

function onWindowScrollHighlightDay() {
  if (dayHeaderIds.length === 0) return;
  const stickyH = (document.getElementById('stickyHeader')?.offsetHeight || 115) + 18;
  let active = 0;
  for (let i = 0; i < dayHeaderIds.length; i++) {
    const el = document.getElementById(dayHeaderIds[i]);
    if (el && el.getBoundingClientRect().top <= stickyH) active = i;
  }
  highlightDayChip(active);
}

// =========================================================================
// 5. DETALLE FOTOGRAFÍA LUNAR (Clon de showLunarPhotoDetailSheet)
// =========================================================================
function showLunarPhotoDetailModal(dateStr) {
  if (currentLat === null || currentLon === null) return;
  const { year, month, day } = parseYmd(dateStr);
  const dObj = new Date(Date.UTC(year, month - 1, day, 12));
  const formattedDay = new Intl.DateTimeFormat('es-ES', {
    weekday: 'long', day: 'numeric', month: 'long', timeZone: 'UTC'
  }).format(dObj);

  const moon = calculateAccurateMoonData(dateStr, currentLat, currentLon);
  const sun = calculateSunTimesStatic(dateStr, currentLat, currentLon);

  const findHourlyCloud = (hr) => {
    if (!lastWeatherData || !lastWeatherData.hourly || !lastWeatherData.hourly.time) return null;
    const h = lastWeatherData.hourly;
    const key = `${dateStr}T${String(Math.max(0, Math.min(23, hr))).padStart(2, '0')}`;
    const idx = h.time.findIndex(t => t && t.startsWith(key));
    if (idx < 0 || !h.cloud_cover || h.cloud_cover[idx] == null) return null;
    return {
      hour: String(hr).padStart(2, '0'),
      total: Math.round(h.cloud_cover[idx]),
      low: h.cloud_cover_low && h.cloud_cover_low[idx] != null ? Math.round(h.cloud_cover_low[idx]) : null,
      mid: h.cloud_cover_mid && h.cloud_cover_mid[idx] != null ? Math.round(h.cloud_cover_mid[idx]) : null,
      high: h.cloud_cover_high && h.cloud_cover_high[idx] != null ? Math.round(h.cloud_cover_high[idx]) : null
    };
  };

  const riseCloud = moon.riseTotalMins >= 0 ? findHourlyCloud(moon.riseHour) : null;
  const setCloud = moon.setTotalMins >= 0 ? findHourlyCloud(moon.setHour) : null;
  const bestCloud = riseCloud || setCloud;

  let riseDetailsStr = 'No hay salida de la luna este día';
  if (moon.riseTotalMins >= 0) {
    const sec = moon.startOfDayEpochSec + moon.riseTotalMins * 60;
    const { alt, az } = getMoonAltAz(sec, currentLat, currentLon);
    const altSign = alt >= 0 ? `+${Math.round(alt)}°` : `${Math.round(alt)}°`;
    const azDeg = Number.isNaN(az) ? 90 : Math.round(az);
    const cBit = riseCloud ? `  •  ☁️ ${riseCloud.total}%` : '';
    riseDetailsStr = `${moon.riseTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: ${altSign}${cBit}`;
  }

  let setDetailsStr = 'No hay puesta de la luna este día';
  if (moon.setTotalMins >= 0) {
    const sec = moon.startOfDayEpochSec + moon.setTotalMins * 60;
    const { alt, az } = getMoonAltAz(sec, currentLat, currentLon);
    const altSign = alt >= 0 ? `+${Math.round(alt)}°` : `${Math.round(alt)}°`;
    const azDeg = Number.isNaN(az) ? 270 : Math.round(az);
    const cBit = setCloud ? `  •  ☁️ ${setCloud.total}%` : '';
    setDetailsStr = `${moon.setTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: ${altSign}${cBit}`;
  }

  const civilDusk = (sun.sunsetTotalMins + 30) % 1440;
  const nauticalDusk = (sun.sunsetTotalMins + 60) % 1440;
  const civilDawn = (sun.sunriseTotalMins - 30 + 1440) % 1440;
  const nauticalDawn = (sun.sunriseTotalMins - 60 + 1440) % 1440;

  let cloudCardHtml = '';
  if (bestCloud) {
    const cc = bestCloud.total;
    const cls = cc < 40 ? '' : (cc < 75 ? 'cloudy-mid' : 'cloudy-high');
    const verdict = cc < 40
      ? '✨ Cielo despejado — Condiciones óptimas para fotografiarla'
      : (cc < 75 ? '⛅ Parcialmente nuboso — Ventana aprovechable entre claros' : '☁️ Muy nuboso — Alta probabilidad de cielo cubierto');
    const layers = (bestCloud.low != null && bestCloud.mid != null && bestCloud.high != null)
      ? `<div style="font-weight:500; margin-top:3px;">Capas: Bajas ${bestCloud.low}% · Medias ${bestCloud.mid}% · Altas ${bestCloud.high}%</div>`
      : '';
    cloudCardHtml = `<div class="lunar-cloud-card ${cls}">☁️ Nubosidad prevista (${bestCloud.hour}:00): ${cc}%<br/>${verdict}${layers}</div>`;
  }

  document.getElementById('lunarModalTitle').textContent = `📷 Detalle Fotografía Lunar — ${currentCity}`;
  document.getElementById('lunarModalBody').innerHTML = `
    <div style="font-size:0.84rem; color:#718096; margin-bottom:10px; text-transform:capitalize;">${formattedDay}</div>
    <div class="lunar-phase-card">
      <div style="font-size:2rem;">${moon.phaseEmoji}</div>
      <div style="font-size:0.95rem; font-weight:700; color:${isAppDarkTheme() ? '#86EFAC' : '#276749'};">${moon.phaseName} — ${moon.illumination}% Iluminada</div>
    </div>
    ${cloudCardHtml}
    <div class="lunar-detail-block">
      <div class="lunar-detail-title">🌅 Salida de la Luna (Moonrise)</div>
      <div class="lunar-detail-val">${riseDetailsStr}</div>
    </div>
    <div class="lunar-detail-block">
      <div class="lunar-detail-title">🌇 Puesta de la Luna (Moonset)</div>
      <div class="lunar-detail-val">${setDetailsStr}</div>
    </div>
    <div style="font-size:0.88rem; font-weight:700; color:${isAppDarkTheme() ? '#60A5FA' : '#2B6CB0'}; margin:10px 0 6px 0;">✨ Ventanas Óptimas de Luz Ambiente (Crepúsculos)</div>
    <div class="lunar-detail-block">
      <div class="lunar-detail-title">🌆 Atardecer — Crepúsculo Civil / Náutico</div>
      <div class="lunar-detail-val">${fmtMins(civilDusk)} (Civil)  •  ${fmtMins(nauticalDusk)} (Náutico)</div>
    </div>
    <div class="lunar-detail-block">
      <div class="lunar-detail-title">🌄 Amanecer — Crepúsculo Civil / Náutico</div>
      <div class="lunar-detail-val">${fmtMins(civilDawn)} (Civil)  •  ${fmtMins(nauticalDawn)} (Náutico)</div>
    </div>
  `;
  openModal('modalLunar');
}

// =========================================================================
// 6. AJUSTES UNIFICADOS (⚙️) — Clon 1:1 de AppSettingsDialog.kt
// =========================================================================
function openSettingsModal() {
  // Sección 0: Apariencia e Idioma
  const appTheme = getStrCfg('app_theme_mode', 'system');
  document.querySelectorAll('input[name="cfgAppTheme"]').forEach(r => { r.checked = (r.value === appTheme); });
  const appLang = getAppLangMode();
  document.querySelectorAll('input[name="cfgAppLang"]').forEach(r => { r.checked = (r.value === appLang); });

  // Sección 1: Widget
  document.getElementById('cfgWidgetWindGust').checked = getBoolCfg('widget_show_wind_gust', true);
  const theme = getStrCfg('widget_theme_mode', 'light');
  document.querySelectorAll('input[name="cfgWidgetTheme"]').forEach(r => { r.checked = (r.value === theme); });
  const alpha = Math.round(getNumCfg('widget_bg_alpha_pct', DEFAULT_WIDGET_BG_ALPHA));
  document.getElementById('cfgWidgetAlpha').value = alpha;
  document.getElementById('lblCfgWidgetAlpha').textContent = `Opacidad del fondo: ${alpha}%`;
  const row4 = getStrCfg('widget_row4_mode', 'both');
  document.querySelectorAll('input[name="cfgWidgetRow4"]').forEach(r => { r.checked = (r.value === row4); });

  // Sección 2: Ventana Foto Luna
  document.getElementById('cfgLunarSrBefore').value = getNumCfg('lunar_sunrise_before_hours', DEFAULT_LUNAR_WINDOW_HOURS);
  document.getElementById('cfgLunarSrAfter').value = getNumCfg('lunar_sunrise_after_hours', DEFAULT_LUNAR_WINDOW_HOURS);
  document.getElementById('cfgLunarSsBefore').value = getNumCfg('lunar_sunset_before_hours', DEFAULT_LUNAR_WINDOW_HOURS);
  document.getElementById('cfgLunarSsAfter').value = getNumCfg('lunar_sunset_after_hours', DEFAULT_LUNAR_WINDOW_HOURS);

  // Sección 3: Tiempo real
  document.getElementById('cfgImminentRain').checked = getBoolCfg('notif_imminent_rain_enabled', DEFAULT_IMMINENT_RAIN_ENABLED);
  document.getElementById('cfgImminentRainHours').value = Math.max(1, Math.min(24, Math.round(getNumCfg('notif_imminent_rain_hours', DEFAULT_IMMINENT_RAIN_HOURS))));

  // Sección 4: Terremotos
  document.getElementById('cfgQuakeNotif').checked = getBoolCfg('notif_quake_enabled', true);
  document.getElementById('cfgQuakeWidgetBadge').checked = getBoolCfg('widget_quake_badge_enabled', true);
  document.getElementById('cfgQuakeMinMag').value = getNumCfg('notif_quake_min_mag', 3.5);
  document.getElementById('cfgQuakeRadiusKm').value = Math.round(getNumCfg('notif_quake_radius_km', 300));

  // Sección 5: Avisos mañana
  const schedH = String(Math.round(getNumCfg('notif_schedule_hour', 20))).padStart(2, '0');
  const schedM = String(Math.round(getNumCfg('notif_schedule_minute', 0))).padStart(2, '0');
  document.getElementById('cfgNotifTime').value = `${schedH}:${schedM}`;
  document.getElementById('cfgQuietEnabled').checked = getBoolCfg('notif_quiet_hours_enabled', true);
  document.getElementById('cfgQuietStart').value = Math.round(getNumCfg('notif_quiet_start_hour', 23));
  document.getElementById('cfgQuietEnd').value = Math.round(getNumCfg('notif_quiet_end_hour', 8));

  document.getElementById('cfgNotifMainEnabled').checked = getBoolCfg('notif_enabled', false);
  document.getElementById('cfgNotifWind').checked = getBoolCfg('notif_wind_enabled', false);
  document.getElementById('cfgNotifWindThr').value = getNumCfg('notif_wind_threshold', 35);
  document.getElementById('cfgNotifTempMax').checked = getBoolCfg('notif_temp_max_enabled', false);
  document.getElementById('cfgNotifTempMaxThr').value = getNumCfg('notif_temp_max_threshold', 35);
  document.getElementById('cfgNotifTempMin').checked = getBoolCfg('notif_temp_min_enabled', false);
  document.getElementById('cfgNotifTempMinThr').value = getNumCfg('notif_temp_min_threshold', 10);
  document.getElementById('cfgNotifRain').checked = getBoolCfg('notif_rain_enabled', false);
  document.getElementById('cfgNotifRainThr').value = getNumCfg('notif_rain_threshold', 1);
  document.getElementById('cfgNotifUv').checked = getBoolCfg('notif_uv_enabled', false);
  document.getElementById('cfgNotifUvThr').value = getNumCfg('notif_uv_threshold', 3);
  document.getElementById('cfgNotifMoon').checked = getBoolCfg('notif_moon_enabled', false);
  document.getElementById('cfgNotifTempChange').checked = getBoolCfg('notif_temp_change_enabled', false);
  document.getElementById('cfgNotifTempChangeThr').value = getNumCfg('notif_temp_change_threshold', 6);
  document.getElementById('cfgNotifStorm').checked = getBoolCfg('notif_storm_enabled', false);
  document.getElementById('cfgNotifFog').checked = getBoolCfg('notif_fog_enabled', false);
  document.getElementById('cfgNotifTides').checked = getBoolCfg('notif_tides_enabled', false);
  document.getElementById('cfgNotifAemet').checked = getBoolCfg('notif_aemet_warnings_enabled', false);

  openModal('modalSettings');
}

function saveSettingsModal() {
  // Sección 0: Apariencia e Idioma
  const appThemeRadio = document.querySelector('input[name="cfgAppTheme"]:checked');
  localStorage.setItem('app_theme_mode', appThemeRadio ? appThemeRadio.value : 'system');
  const appLangRadio = document.querySelector('input[name="cfgAppLang"]:checked');
  localStorage.setItem('app_lang_mode', appLangRadio ? appLangRadio.value : 'auto');
  applyAppTheme();
  applyWebStaticLanguage();
  rebuildFavChipsBar();

  // Sección 1: Widget
  localStorage.setItem('widget_show_wind_gust', String(document.getElementById('cfgWidgetWindGust').checked));
  const themeRadio = document.querySelector('input[name="cfgWidgetTheme"]:checked');
  localStorage.setItem('widget_theme_mode', themeRadio ? themeRadio.value : 'light');
  localStorage.setItem('widget_bg_alpha_pct', String(document.getElementById('cfgWidgetAlpha').value));
  const row4Radio = document.querySelector('input[name="cfgWidgetRow4"]:checked');
  localStorage.setItem('widget_row4_mode', row4Radio ? row4Radio.value : 'both');

  // Sección 2: Ventana Foto Luna
  const clampH = (id) => {
    const raw = parseFloat(String(document.getElementById(id).value).replace(',', '.'));
    return Number.isNaN(raw) ? DEFAULT_LUNAR_WINDOW_HOURS : Math.max(0, Math.min(12, raw));
  };
  localStorage.setItem('lunar_sunrise_before_hours', String(clampH('cfgLunarSrBefore')));
  localStorage.setItem('lunar_sunrise_after_hours', String(clampH('cfgLunarSrAfter')));
  localStorage.setItem('lunar_sunset_before_hours', String(clampH('cfgLunarSsBefore')));
  localStorage.setItem('lunar_sunset_after_hours', String(clampH('cfgLunarSsAfter')));

  // Sección 3: Tiempo real
  const imminentRain = document.getElementById('cfgImminentRain').checked;
  const oldRainHours = Math.max(1, Math.min(24, Math.round(getNumCfg('notif_imminent_rain_hours', DEFAULT_IMMINENT_RAIN_HOURS))));
  const rawRainH = parseInt(document.getElementById('cfgImminentRainHours').value, 10);
  const newRainHours = Number.isNaN(rawRainH) ? DEFAULT_IMMINENT_RAIN_HOURS : Math.max(1, Math.min(24, rawRainH));
  localStorage.setItem('notif_imminent_rain_enabled', String(imminentRain));
  localStorage.setItem('notif_imminent_rain_hours', String(newRainHours));
  if (newRainHours !== oldRainHours) {
    localStorage.removeItem('imminent_rain_last_ms');
  }

  // Sección 4: Terremotos
  const quakeNotif = document.getElementById('cfgQuakeNotif').checked;
  const quakeBadge = document.getElementById('cfgQuakeWidgetBadge').checked;
  const oldQuakeMinMag = getNumCfg('notif_quake_min_mag', 3.5);
  const oldQuakeRadius = Math.round(getNumCfg('notif_quake_radius_km', 300));
  const rawQMag = parseFloat(String(document.getElementById('cfgQuakeMinMag').value).replace(',', '.'));
  const newQuakeMinMag = Number.isNaN(rawQMag) ? 3.5 : Math.max(1.0, Math.min(9.0, rawQMag));
  const rawQRad = parseInt(document.getElementById('cfgQuakeRadiusKm').value, 10);
  const newQuakeRadius = Number.isNaN(rawQRad) ? 300 : Math.max(25, Math.min(2000, rawQRad));

  localStorage.setItem('notif_quake_enabled', String(quakeNotif));
  localStorage.setItem('widget_quake_badge_enabled', String(quakeBadge));
  localStorage.setItem('notif_quake_min_mag', String(newQuakeMinMag));
  localStorage.setItem('notif_quake_radius_km', String(newQuakeRadius));
  if (newQuakeMinMag !== oldQuakeMinMag || newQuakeRadius !== oldQuakeRadius) {
    clearQuakeCacheWeb();
  }

  // Sección 5: Avisos mañana
  const timeParts = (document.getElementById('cfgNotifTime').value || '20:00').split(':');
  localStorage.setItem('notif_schedule_hour', String(parseInt(timeParts[0], 10) || 20));
  localStorage.setItem('notif_schedule_minute', String(parseInt(timeParts[1], 10) || 0));
  localStorage.setItem('notif_quiet_hours_enabled', String(document.getElementById('cfgQuietEnabled').checked));
  localStorage.setItem('notif_quiet_start_hour', String(parseInt(document.getElementById('cfgQuietStart').value, 10) || 23));
  localStorage.setItem('notif_quiet_end_hour', String(parseInt(document.getElementById('cfgQuietEnd').value, 10) || 8));

  const mainEnabled = document.getElementById('cfgNotifMainEnabled').checked;
  localStorage.setItem('notif_enabled', String(mainEnabled));
  localStorage.setItem('notif_wind_enabled', String(document.getElementById('cfgNotifWind').checked));
  localStorage.setItem('notif_wind_threshold', String(document.getElementById('cfgNotifWindThr').value || 35));
  localStorage.setItem('notif_temp_max_enabled', String(document.getElementById('cfgNotifTempMax').checked));
  localStorage.setItem('notif_temp_max_threshold', String(document.getElementById('cfgNotifTempMaxThr').value || 35));
  localStorage.setItem('notif_temp_min_enabled', String(document.getElementById('cfgNotifTempMin').checked));
  localStorage.setItem('notif_temp_min_threshold', String(document.getElementById('cfgNotifTempMinThr').value || 10));
  localStorage.setItem('notif_rain_enabled', String(document.getElementById('cfgNotifRain').checked));
  localStorage.setItem('notif_rain_threshold', String(document.getElementById('cfgNotifRainThr').value || 1));
  localStorage.setItem('notif_uv_enabled', String(document.getElementById('cfgNotifUv').checked));
  localStorage.setItem('notif_uv_threshold', String(document.getElementById('cfgNotifUvThr').value || 3));
  localStorage.setItem('notif_moon_enabled', String(document.getElementById('cfgNotifMoon').checked));
  localStorage.setItem('notif_temp_change_enabled', String(document.getElementById('cfgNotifTempChange').checked));
  localStorage.setItem('notif_temp_change_threshold', String(document.getElementById('cfgNotifTempChangeThr').value || 6));
  localStorage.setItem('notif_storm_enabled', String(document.getElementById('cfgNotifStorm').checked));
  localStorage.setItem('notif_fog_enabled', String(document.getElementById('cfgNotifFog').checked));
  localStorage.setItem('notif_tides_enabled', String(document.getElementById('cfgNotifTides').checked));
  localStorage.setItem('notif_aemet_warnings_enabled', String(document.getElementById('cfgNotifAemet').checked));

  if ((mainEnabled || imminentRain || quakeNotif) && 'Notification' in window && Notification.permission === 'default') {
    try { Notification.requestPermission(); } catch (_e) {}
  }

  closeModal('modalSettings');
  if (lastWeatherData) {
    renderAllFromData(lastWeatherData, lastMarineData);
  } else {
    loadEarthquakesForCurrentLocation(true);
  }
  showToast('Ajustes guardados');
}

// =========================================================================
// EVALUACIÓN DE AVISOS PARA MAÑANA Y LLUVIA INMINENTE
// =========================================================================
function isInQuietHoursWeb() {
  if (!getBoolCfg('notif_quiet_hours_enabled', true)) return false;
  const startH = Math.round(getNumCfg('notif_quiet_start_hour', 23));
  const endH = Math.round(getNumCfg('notif_quiet_end_hour', 8));
  if (startH === endH) return false;
  const nowH = getMadridNowParts().hour;
  return startH < endH ? (nowH >= startH && nowH < endH) : (nowH >= startH || nowH < endH);
}

function evaluateTomorrowAlerts(ignoreEnabledFlags = false) {
  const alerts = [];
  if (!lastWidgetDays || lastWidgetDays.length < 2) return alerts;
  const today = lastWidgetDays[0];
  const tomorrow = lastWidgetDays[1];

  const useAll = ignoreEnabledFlags;
  if ((useAll || getBoolCfg('notif_wind_enabled', false)) && tomorrow.wSpeed >= getNumCfg('notif_wind_threshold', 35)) {
    alerts.push(`🌬️ Viento: ${tomorrow.wSpeed} km/h`);
  }
  if ((useAll || getBoolCfg('notif_temp_max_enabled', false)) && tomorrow.maxT >= getNumCfg('notif_temp_max_threshold', 35)) {
    alerts.push(`🌡️ Tªmax: ${tomorrow.maxT}°C`);
  }
  if ((useAll || getBoolCfg('notif_temp_min_enabled', false)) && tomorrow.minT <= getNumCfg('notif_temp_min_threshold', 10)) {
    alerts.push(`❄️ Tªmin: ${tomorrow.minT}°C`);
  }
  if ((useAll || getBoolCfg('notif_rain_enabled', false)) && tomorrow.rainMm >= getNumCfg('notif_rain_threshold', 1)) {
    alerts.push(`🌧️ Lluvia: ${tomorrow.rainMm.toFixed(1)} l`);
  }
  if ((useAll || getBoolCfg('notif_uv_enabled', false)) && tomorrow.uvMax >= getNumCfg('notif_uv_threshold', 3)) {
    alerts.push(`☀️ UV ${tomorrow.uvMax}`);
  }
  if ((useAll || getBoolCfg('notif_moon_enabled', false)) && tomorrow.isGoodMoon) {
    alerts.push(`📷 Foto Luna`);
  }
  if (useAll || getBoolCfg('notif_temp_change_enabled', false)) {
    const diff = Math.abs(tomorrow.maxT - today.maxT);
    if (diff >= getNumCfg('notif_temp_change_threshold', 6)) {
      const isDrop = tomorrow.maxT < today.maxT;
      alerts.push(`${isDrop ? '📉' : '📈'} Tª ${isDrop ? '-' : '+'}${diff}°C (máx ${tomorrow.maxT}°C)`);
    }
  }
  if ((useAll || getBoolCfg('notif_storm_enabled', false)) && [95, 96, 99].includes(tomorrow.weatherCode)) {
    alerts.push(`⚡ Tormenta / Granizo`);
  }
  if ((useAll || getBoolCfg('notif_fog_enabled', false)) && [45, 48].includes(tomorrow.weatherCode)) {
    alerts.push(`🌫️ Niebla`);
  }
  if (useAll || getBoolCfg('notif_tides_enabled', false)) {
    const coast = getNearestCoastPoint(currentLat, currentLon);
    if (coast) alerts.push(`🌊 Pleamar (${coast.name})`);
  }
  if (useAll || getBoolCfg('notif_aemet_warnings_enabled', false)) {
    if (tomorrow.wSpeed >= 40 || tomorrow.rainMm >= 5.0 || tomorrow.weatherCode >= 95) {
      alerts.push(`📢 Fenómenos adversos: viento ${tomorrow.wSpeed} km/h / lluvia ${tomorrow.rainMm.toFixed(1)} l`);
    }
  }
  return alerts;
}

function showCurrentTomorrowAlertsModal() {
  const alerts = evaluateTomorrowAlerts(false);
  const dark = isAppDarkTheme();
  document.getElementById('tomorrowAlertsTitle').textContent = `📋 Avisos para Mañana (${currentCity || 'Sin ubicación'})`;
  const body = document.getElementById('tomorrowAlertsBody');
  body.style.color = dark ? '#F1F5F9' : '#2D3748';
  if (alerts.length === 0) {
    body.innerHTML = `<div style="color:${dark ? '#86EFAC' : '#276749'}; font-weight:600;">✅ No se activa ninguno de tus avisos configurados para mañana.</div>`;
  } else {
    body.innerHTML = alerts.map(a => `<div style="padding:4px 0;">• ${a}</div>`).join('');
  }
  openModal('modalTomorrowAlerts');
}

function testTomorrowAlertsNow() {
  saveSettingsModal();
  const alerts = evaluateTomorrowAlerts(false);
  const text = alerts.length > 0 ? alerts.join(' • ') : 'Sin avisos activos para mañana con tus umbrales actuales.';
  if ('Notification' in window && Notification.permission === 'granted') {
    try { new Notification(`Avisos para mañana (${currentCity})`, { body: text }); } catch (_e) {}
  }
  showCurrentTomorrowAlertsModal();
}

function checkImminentRainWeb(data) {
  if (!getBoolCfg('notif_imminent_rain_enabled', DEFAULT_IMMINENT_RAIN_ENABLED)) return;
  if (isInQuietHoursWeb()) return;
  const hoursAhead = Math.max(1, Math.min(24, Math.round(getNumCfg('notif_imminent_rain_hours', DEFAULT_IMMINENT_RAIN_HOURS))));
  const cooldownMs = (hoursAhead <= 1 ? 2 : 3) * 60 * 60 * 1000;
  const lastMs = parseInt(localStorage.getItem('imminent_rain_last_ms') || '0', 10);
  if (Date.now() - lastMs < cooldownMs) return;

  const nowParts = getMadridNowParts();
  let maxRain = 0;
  let bestProb = -1;
  let bestTimeLabel = null;
  for (let delta = 1; delta <= hoursAhead; delta++) {
    const rawH = nowParts.hour + delta;
    const dayOffset = Math.floor(rawH / 24);
    const targetH = rawH % 24;
    const targetDate = dayOffset > 0 ? addDaysYmd(nowParts.dateStr, dayOffset) : nowParts.dateStr;
    const prefix = `${targetDate}T${String(targetH).padStart(2, '0')}:`;
    const idx = data.hourly.time.findIndex(t => t.startsWith(prefix));
    if (idx >= 0) {
      const r = data.hourly.precipitation[idx] ?? 0;
      const prob = (data.hourly.precipitation_probability && data.hourly.precipitation_probability[idx] != null)
        ? data.hourly.precipitation_probability[idx]
        : -1;
      if (r > maxRain) {
        maxRain = r;
        bestProb = prob;
        bestTimeLabel = `${String(targetH).padStart(2, '0')}:00`;
      }
    }
  }
  if (bestTimeLabel !== null && (maxRain >= 0.4 || (maxRain >= 0.2 && bestProb >= 50))) {
    localStorage.setItem('imminent_rain_last_ms', String(Date.now()));
    const probPart = bestProb >= 0 ? ` (${bestProb}%)` : '';
    const hoursLabel = hoursAhead === 1 ? 'próxima 1 h' : `próximas ${hoursAhead} h`;
    const msg = `☔ Lluvia inminente en ${currentCity}: ${maxRain.toFixed(1)} l/m²${probPart} sobre las ${bestTimeLabel} (${hoursLabel})`;
    showToast(msg);
    if ('Notification' in window && Notification.permission === 'granted') {
      try {
        new Notification(`☔ Lluvia inminente en ${currentCity}`, {
          body: `Se esperan ${maxRain.toFixed(1)} l/m²${probPart} sobre las ${bestTimeLabel} (${hoursLabel})`
        });
      } catch (_e) {}
    }
  }
}

// =========================================================================
// 7. SEMÁFORO DEPORTE AL AIRE LIBRE (🏃) — Parámetros estándar fijos
// =========================================================================
function evaluateSportsTrafficLight(temp, wind, rain, uv) {
  const optMinT = 10;
  const optMaxT = 24;
  const redMinT = 4;
  const redMaxT = 31;
  const windOptMax = 25;
  const windRedMax = 40;
  const rainOptMax = 0;
  const rainRedMax = 1.5;
  const uvOptMax = 5;
  const uvRedMax = 8;

  const tLvl = (temp >= optMinT && temp <= optMaxT) ? 2 : ((temp >= redMinT && temp <= redMaxT) ? 1 : 0);
  const rLvl = (rain <= rainOptMax) ? 2 : ((rain <= rainRedMax) ? 1 : 0);
  const wLvl = (wind <= windOptMax) ? 2 : ((wind <= windRedMax) ? 1 : 0);
  const uvLvl = (uv <= uvOptMax) ? 2 : ((uv < uvRedMax) ? 1 : 0);

  const minLvl = Math.min(tLvl, rLvl, wLvl, uvLvl);
  if (minLvl === 2) return '🟢';
  if (minLvl === 1) return '🟡';
  return '🔴';
}

// =========================================================================
// 8. GESTIÓN DE UBICACIONES, GPS Y FAVORITOS (📍)
// =========================================================================
function openCityModal() {
  renderFavoritesListInModal();
  const inp = document.getElementById('inputCitySearch');
  if (inp) inp.value = '';
  lastSearchResults = [];
  const sr = document.getElementById('searchResultsList');
  if (sr) sr.innerHTML = '';
  openModal('modalCity');
}

function getFavoriteTowns() {
  try {
    const arr = JSON.parse(localStorage.getItem('cfg_favorite_towns') || '[]');
    return Array.isArray(arr) ? arr : [];
  } catch (_e) { return []; }
}

function saveFavoriteTowns(list) {
  localStorage.setItem('cfg_favorite_towns', JSON.stringify(list));
  updateStarIconState();
  rebuildFavChipsBar();
  renderFavoritesListInModal();
  if (lastSearchResults.length > 0) renderSearchResultsList(lastSearchResults);
}

function rebuildFavChipsBar() {
  const bar = document.getElementById('favChipsBar');
  if (!bar) return;
  const favs = getFavoriteTowns();
  if (!favs || favs.length === 0) {
    bar.style.display = 'none';
    bar.innerHTML = '';
    return;
  }
  bar.style.display = 'flex';
  const isAuto = localStorage.getItem('cfg_auto_location') !== 'false';
  let html = `<button class="fav-chip ${isAuto ? 'active' : ''}" onclick="triggerGpsLocation(true)">📍 GPS</button>`;
  html += `<button class="fav-chip compare-chip" onclick="openFavCompareModal()">${tr('📊 Comparar', '📊 Compare')}</button>`;
  for (const fav of favs) {
    const active = !isAuto && currentCity && fav.name.toLowerCase().trim() === currentCity.toLowerCase().trim();
    const objStr = JSON.stringify(fav).replace(/"/g, '&quot;');
    html += `<button class="fav-chip ${active ? 'active' : ''}" onclick="selectTown(${objStr})">★ ${escapeHtml(fav.name)}</button>`;
  }
  bar.innerHTML = html;
}

function isTownFavorite(name) {
  if (!name) return false;
  return getFavoriteTowns().some(t => t.name.toLowerCase().trim() === name.toLowerCase().trim());
}

function updateStarIconState() {
  const starEl = document.getElementById('starIcon');
  if (!starEl) return;
  if (!currentCity || currentLat === null || currentLon === null) {
    starEl.textContent = '☆';
    starEl.classList.remove('is-fav');
    return;
  }
  const fav = isTownFavorite(currentCity);
  starEl.textContent = fav ? '★' : '☆';
  starEl.classList.toggle('is-fav', fav);
  starEl.title = fav ? 'Quitar de Favoritos' : 'Guardar en Favoritos';
}

function toggleFavoriteCurrentCity() {
  if (!currentCity || currentLat === null || currentLon === null) {
    openCityModal();
    return;
  }
  toggleFavoriteTown({ name: currentCity, lat: currentLat, lon: currentLon });
}

function toggleFavoriteTown(town) {
  if (!town || !town.name) return;
  const list = getFavoriteTowns();
  const idx = list.findIndex(t => t.name.toLowerCase().trim() === town.name.toLowerCase().trim());
  if (idx >= 0) list.splice(idx, 1);
  else list.unshift({ name: town.name, lat: town.lat, lon: town.lon });
  saveFavoriteTowns(list);
}

function deleteFavoriteTown(name) {
  saveFavoriteTowns(getFavoriteTowns().filter(t => t.name.toLowerCase().trim() !== name.toLowerCase().trim()));
}

function selectTown(town) {
  localStorage.setItem('cfg_auto_location', 'false');
  currentCity = town.name;
  currentLat = town.lat;
  currentLon = town.lon;
  localStorage.setItem('cfg_city', currentCity);
  localStorage.setItem('cfg_lat', String(currentLat));
  localStorage.setItem('cfg_lon', String(currentLon));
  document.getElementById('currentCityLabel').textContent = currentCity;
  updateStarIconState();
  closeModal('modalCity');
  refreshData(true);
}

function triggerGpsLocation(userTriggered = false) {
  if (userTriggered) localStorage.setItem('cfg_auto_location', 'true');
  if (!navigator.geolocation) {
    if (userTriggered) showToast('La geolocalización no está disponible en tu navegador.');
    fallbackAfterGpsError();
    return;
  }
  document.getElementById('currentCityLabel').textContent = 'Buscando GPS...';
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      const lat = pos.coords.latitude;
      const lon = pos.coords.longitude;
      let detectedName = null;
      try {
        const res = await fetch(`https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${lat}&longitude=${lon}&localityLanguage=es`);
        const json = await res.json();
        detectedName = json.locality || json.city || json.principalSubdivision;
      } catch (_e) {}

      currentCity = detectedName || 'Ubicación GPS';
      currentLat = lat;
      currentLon = lon;
      localStorage.setItem('cfg_city', currentCity);
      localStorage.setItem('cfg_lat', String(currentLat));
      localStorage.setItem('cfg_lon', String(currentLon));
      document.getElementById('currentCityLabel').textContent = currentCity;
      updateStarIconState();
      if (userTriggered) closeModal('modalCity');
      refreshData(userTriggered);
    },
    () => {
      localStorage.setItem('cfg_auto_location', 'false');
      fallbackAfterGpsError();
    },
    { timeout: 8000, enableHighAccuracy: false, maximumAge: 600000 }
  );
}

function fallbackAfterGpsError() {
  if (currentCity && currentLat !== null && currentLon !== null) {
    document.getElementById('currentCityLabel').textContent = currentCity;
    updateStarIconState();
    refreshData(false);
    return;
  }
  const favs = getFavoriteTowns();
  if (favs.length > 0) {
    selectTown(favs[0]);
  } else {
    showNoLocationState();
  }
}

let searchDebounceTimer = null;
function onSearchInputDebounced(query) {
  clearTimeout(searchDebounceTimer);
  const q = query.trim();
  if (q.length < 2) {
    lastSearchResults = [];
    document.getElementById('searchResultsList').innerHTML = '';
    return;
  }
  searchDebounceTimer = setTimeout(async () => {
    try {
      const url = `https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(q)}&count=20&language=es&format=json`;
      const res = await fetch(url);
      const json = await res.json();
      const raw = json.results || [];
      const isSpain = r => (r.country_code && r.country_code.toLowerCase() === 'es') || (r.country && r.country.toLowerCase() === 'españa');
      lastSearchResults = [...raw.filter(isSpain), ...raw.filter(r => !isSpain(r))];
      renderSearchResultsList(lastSearchResults);
    } catch (e) {
      console.error('Error buscando municipio:', e);
    }
  }, 300);
}

function renderSearchResultsList(results) {
  const container = document.getElementById('searchResultsList');
  const dark = isAppDarkTheme();
  if (!results || results.length === 0) {
    container.innerHTML = `<div style="font-size:0.84rem; color:${dark ? '#94A3B8' : '#718096'}; padding:4px;">No se encontraron municipios.</div>`;
    return;
  }
  container.innerHTML = results.map(r => {
    const admin1 = r.admin1 ? `, ${r.admin1}` : '';
    const country = r.country ? ` (${r.country})` : '';
    const fav = isTownFavorite(r.name);
    const objStr = JSON.stringify({ name: r.name, lat: r.latitude, lon: r.longitude }).replace(/"/g, '&quot;');
    const bg = dark ? '#0F172A' : '#F7FAFC';
    const bdr = dark ? '#334155' : '#E2E8F0';
    const nameCol = dark ? '#60A5FA' : '#2B6CB0';
    const subCol = dark ? '#94A3B8' : '#718096';
    return `
      <div style="display:flex; justify-content:space-between; align-items:center; gap:8px; padding:8px 10px; background:${bg}; border:1px solid ${bdr}; border-radius:8px; cursor:pointer;" onclick="selectTown(${objStr})">
        <div style="flex:1; min-width:0;">
          <span style="font-weight:700; color:${nameCol};">${escapeHtml(r.name)}</span>
          <span style="font-size:0.78rem; color:${subCol};">${escapeHtml(admin1 + country)}</span>
        </div>
        <button style="background:none; border:none; cursor:pointer; font-size:1.15rem;" onclick="event.stopPropagation(); toggleFavoriteTown(${objStr})">${fav ? '⭐' : '☆'}</button>
      </div>
    `;
  }).join('');
}

function renderFavoritesListInModal() {
  const container = document.getElementById('favoritesList');
  if (!container) return;
  const dark = isAppDarkTheme();
  const list = getFavoriteTowns();
  if (list.length === 0) {
    container.innerHTML = `<div style="font-size:0.84rem; color:${dark ? '#94A3B8' : '#718096'};">No tienes ubicaciones favoritas guardadas.</div>`;
    return;
  }
  container.innerHTML = list.map(t => {
    const isCur = t.name.toLowerCase().trim() === currentCity.toLowerCase().trim();
    const objStr = JSON.stringify(t).replace(/"/g, '&quot;');
    const safeName = t.name.replace(/'/g, "\\'");
    const bg = isCur ? (dark ? '#172554' : '#EBF8FF') : (dark ? '#0F172A' : '#FFFFFF');
    const bdr = isCur ? (dark ? '#1D4ED8' : '#BEE3F8') : (dark ? '#334155' : '#E2E8F0');
    const txt = isCur ? (dark ? '#60A5FA' : '#2B6CB0') : (dark ? '#F1F5F9' : '#2D3748');
    return `
      <div style="display:flex; justify-content:space-between; align-items:center; padding:8px 10px; background:${bg}; border:1px solid ${bdr}; border-radius:8px;">
        <div style="cursor:pointer; flex:1; font-weight:700; color:${txt};" onclick="selectTown(${objStr})">⭐ ${escapeHtml(t.name)}</div>
        <button style="background:none; border:none; cursor:pointer; color:#E53E3E; font-weight:700; padding:2px 6px;" onclick="event.stopPropagation(); deleteFavoriteTown('${safeName}')">✕</button>
      </div>
    `;
  }).join('');
}

// =========================================================================
// HELPERS METEOROLÓGICOS
// =========================================================================
function windBars(speed) {
  if (speed >= 30) return '|||';
  if (speed >= 15) return '||';
  return '|';
}

function degToArrow(deg) {
  const arrows = ['↓', '↙', '←', '↖', '↑', '↗', '→', '↘'];
  const idx = Math.floor(((deg + 22) % 360) / 45);
  return arrows[idx] || '•';
}

function wmoToEmoji(code) {
  if (code === 0) return '☀️';
  if (code === 1 || code === 2) return '⛅';
  if (code === 3 || code === 45 || code === 48) return '☁️';
  if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return '🌧️';
  if (code >= 71 && code <= 77) return '❄️';
  if (code >= 95 && code <= 99) return '⛈️';
  return '⛅';
}

function escapeHtml(str) {
  return String(str || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

// =========================================================================
// 9. TERREMOTOS (🌋 EMSC primario + USGS respaldo + badge discreto widget)
// =========================================================================
const QUAKE_CACHE_TTL_MS = 15 * 60 * 1000;
const QUAKE_BADGE_WINDOW_MS = 24 * 60 * 60 * 1000;
const QUAKE_NOTIF_WINDOW_MS = 6 * 60 * 60 * 1000;
let lastRenderedQuakes = [];

function clearQuakeCacheWeb() {
  ['nearby', 'spain', 'world'].forEach(sc => {
    localStorage.removeItem(`quake_cache_${sc}`);
    localStorage.removeItem(`quake_cache_time_${sc}`);
    localStorage.removeItem(`quake_cache_meta_${sc}`);
  });
}

function haversineKmWeb(lat1, lon1, lat2, lon2) {
  const R = 6371.0;
  const dLat = (lat2 - lat1) * Math.PI / 180;
  const dLon = (lon2 - lon1) * Math.PI / 180;
  const a = Math.sin(dLat / 2) ** 2 +
    Math.cos(lat1 * Math.PI / 180) * Math.cos(lat2 * Math.PI / 180) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(a)));
}

function formatQuakePlaceWeb(raw) {
  const trimmed = String(raw || '').trim();
  if (!trimmed) return 'Región desconocida';
  if (trimmed === trimmed.toUpperCase()) {
    const minor = new Set(['of', 'de', 'del', 'la', 'el', 'en', 'y', 'near', 'coast']);
    const out = trimmed.toLowerCase().split(' ').map(w =>
      minor.has(w) ? w : (w.charAt(0).toUpperCase() + w.slice(1))
    ).join(' ');
    return out.charAt(0).toUpperCase() + out.slice(1);
  }
  return trimmed;
}

function getQuakeMagStyleWeb(mag) {
  if (mag >= 5.5) return { text: '#C53030', bg: '#FFF5F5', border: '#FEB2B2', label: 'Fuerte' };
  if (mag >= 4.5) return { text: '#C05621', bg: '#FFEDD5', border: '#FBD38D', label: 'Moderado' };
  if (mag >= 3.0) return { text: '#B7791F', bg: '#FEFCBF', border: '#F6E05E', label: 'Ligero' };
  return { text: '#2F855A', bg: '#F0FFF4', border: '#C6F6D5', label: 'Menor' };
}

function formatQuakeRelativeWeb(timeMs) {
  const diffSec = Math.max(0, Math.floor((Date.now() - timeMs) / 1000));
  if (diffSec < 60) return 'hace unos seg.';
  if (diffSec < 3600) return `hace ${Math.floor(diffSec / 60)} min`;
  if (diffSec < 86400) return `hace ${Math.floor(diffSec / 3600)} h`;
  return `hace ${Math.floor(diffSec / 86400)} d`;
}

function formatQuakeLocalTimeWeb(timeMs) {
  try {
    return new Intl.DateTimeFormat('es-ES', {
      day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false
    }).format(new Date(timeMs));
  } catch (_e) {
    return '--:--';
  }
}

async function fetchQuakesFromEmscWeb(scope, lat, lon, radiusKm, minMag) {
  const startIso = new Date(Date.now() - 7 * 86400 * 1000).toISOString().split('.')[0];
  let url = `https://www.seismicportal.eu/fdsnws/event/1/query?format=json&limit=35&orderby=time&start=${encodeURIComponent(startIso)}`;
  if (scope === 'nearby') {
    const deg = (Math.max(0.5, radiusKm / 111.0) + 0.1).toFixed(3);
    url += `&lat=${lat.toFixed(4)}&lon=${lon.toFixed(4)}&maxradius=${deg}&minmag=${minMag.toFixed(1)}`;
  } else if (scope === 'spain') {
    url += `&minlat=27.0&maxlat=44.5&minlon=-19.0&maxlon=5.0&minmag=${minMag.toFixed(1)}`;
  } else {
    url += `&minmag=${minMag.toFixed(1)}`;
  }
  const res = await fetch(url);
  if (res.status === 204) return { events: [], source: 'EMSC' };
  if (!res.ok) throw new Error(`EMSC HTTP ${res.status}`);
  const data = await res.json();
  const feats = Array.isArray(data.features) ? data.features : [];
  const events = [];
  for (const f of feats) {
    const p = f.properties || {};
    const coords = (f.geometry && f.geometry.coordinates) || [];
    const mag = Number(p.mag);
    const eLon = p.lon != null ? Number(p.lon) : Number(coords[0]);
    const eLat = p.lat != null ? Number(p.lat) : Number(coords[1]);
    if (Number.isNaN(mag) || mag < minMag || Number.isNaN(eLat) || Number.isNaN(eLon)) continue;
    const depthKm = p.depth != null ? Math.abs(Number(p.depth)) : Math.abs(Number(coords[2] || 0));
    const tStr = String(p.time || '');
    const tMs = Date.parse(tStr.endsWith('Z') || tStr.includes('+') ? tStr : `${tStr}Z`);
    if (Number.isNaN(tMs)) continue;
    const dist = haversineKmWeb(lat, lon, eLat, eLon);
    if (scope === 'nearby' && dist > radiusKm) continue;
    events.push({
      id: String(f.id || p.unid || `emsc_${tMs}`),
      magnitude: mag,
      place: formatQuakePlaceWeb(p.flynn_region),
      timeMillis: tMs,
      depthKm,
      lat: eLat,
      lon: eLon,
      distanceKm: dist,
      source: 'EMSC'
    });
  }
  events.sort((a, b) => b.timeMillis - a.timeMillis);
  return { events, source: 'EMSC' };
}

async function fetchQuakesFromUsgsWeb(scope, lat, lon, radiusKm, minMag) {
  const startIso = new Date(Date.now() - 7 * 86400 * 1000).toISOString().split('.')[0];
  let url = `https://earthquake.usgs.gov/fdsnws/event/1/query?format=geojson&limit=35&orderby=time&starttime=${encodeURIComponent(startIso)}`;
  if (scope === 'nearby') {
    url += `&latitude=${lat.toFixed(4)}&longitude=${lon.toFixed(4)}&maxradiuskm=${radiusKm}&minmagnitude=${minMag.toFixed(1)}`;
  } else if (scope === 'spain') {
    url += `&minlatitude=27.0&maxlatitude=44.5&minlongitude=-19.0&maxlongitude=5.0&minmagnitude=${minMag.toFixed(1)}`;
  } else {
    url += `&minmagnitude=${minMag.toFixed(1)}`;
  }
  const res = await fetch(url);
  if (!res.ok) throw new Error(`USGS HTTP ${res.status}`);
  const data = await res.json();
  const feats = Array.isArray(data.features) ? data.features : [];
  const events = [];
  for (const f of feats) {
    const p = f.properties || {};
    const coords = (f.geometry && f.geometry.coordinates) || [];
    const mag = Number(p.mag);
    const eLon = Number(coords[0]);
    const eLat = Number(coords[1]);
    const depthKm = Math.abs(Number(coords[2] || 0));
    const tMs = Number(p.time);
    if (Number.isNaN(mag) || mag < minMag || Number.isNaN(eLat) || Number.isNaN(eLon) || Number.isNaN(tMs)) continue;
    const dist = haversineKmWeb(lat, lon, eLat, eLon);
    if (scope === 'nearby' && dist > radiusKm) continue;
    events.push({
      id: String(f.id || `usgs_${tMs}`),
      magnitude: mag,
      place: String(p.place || 'Región desconocida'),
      timeMillis: tMs,
      depthKm,
      lat: eLat,
      lon: eLon,
      distanceKm: dist,
      source: 'USGS'
    });
  }
  events.sort((a, b) => b.timeMillis - a.timeMillis);
  return { events, source: 'USGS' };
}

async function fetchEarthquakesWeb(scope, lat, lon, forceRefresh = false) {
  const radiusKm = Math.round(getNumCfg('notif_quake_radius_km', 300));
  const userMinMag = Math.max(1.0, Math.min(9.0, getNumCfg('notif_quake_min_mag', 3.5)));
  const effectiveMinMag = scope === 'world' ? Math.max(userMinMag, 4.5) : userMinMag;
  const metaSig = `${scope}_${radiusKm}_${effectiveMinMag.toFixed(1)}_${lat.toFixed(1)}_${lon.toFixed(1)}`;
  if (!forceRefresh) {
    const cTime = parseInt(localStorage.getItem(`quake_cache_time_${scope}`) || '0', 10);
    const cMeta = localStorage.getItem(`quake_cache_meta_${scope}`) || '';
    const cJson = localStorage.getItem(`quake_cache_${scope}`);
    if (cMeta === metaSig && cJson && (Date.now() - cTime) < QUAKE_CACHE_TTL_MS) {
      try { return JSON.parse(cJson); } catch (_e) {}
    }
  }
  let result;
  try {
    result = await fetchQuakesFromEmscWeb(scope, lat, lon, radiusKm, effectiveMinMag);
  } catch (_emscErr) {
    try {
      result = await fetchQuakesFromUsgsWeb(scope, lat, lon, radiusKm, effectiveMinMag);
    } catch (_usgsErr) {
      return { events: [], source: 'Sin conexión' };
    }
  }
  localStorage.setItem(`quake_cache_${scope}`, JSON.stringify(result));
  localStorage.setItem(`quake_cache_time_${scope}`, String(Date.now()));
  localStorage.setItem(`quake_cache_meta_${scope}`, metaSig);
  return result;
}

function updateQuakeScopeButtonsUI(scope) {
  const map = { nearby: 'quakeScopeNearby', spain: 'quakeScopeSpain', world: 'quakeScopeWorld' };
  Object.entries(map).forEach(([k, id]) => {
    const el = document.getElementById(id);
    if (el) el.classList.toggle('active', k === scope);
  });
}

function selectQuakeScope(scope) {
  localStorage.setItem('quake_card_scope', scope);
  updateQuakeScopeButtonsUI(scope);
  loadEarthquakesForCurrentLocation(false);
}

function updateWebWidgetQuakeBadge(nearbyEvents) {
  const badgeEl = document.getElementById('wHeaderQuake');
  const cardEl = document.getElementById('cardEarthquakes');
  const titleEl = document.getElementById('earthquakesCardTitle');
  const enabled = getBoolCfg('widget_quake_badge_enabled', true);
  const minMag = getNumCfg('notif_quake_min_mag', 3.5);
  const radiusKm = getNumCfg('notif_quake_radius_km', 300);
  const nowMs = Date.now();

  const recentStrong = (nearbyEvents || [])
    .filter(ev => ev.magnitude >= minMag && ev.distanceKm <= radiusKm && (nowMs - ev.timeMillis) >= 0 && (nowMs - ev.timeMillis) <= QUAKE_BADGE_WINDOW_MS)
    .sort((a, b) => (b.magnitude - a.magnitude) || (b.timeMillis - a.timeMillis))[0] || null;

  if (badgeEl) {
    if (enabled && recentStrong) {
      badgeEl.style.display = 'inline-block';
      badgeEl.textContent = `🌋${recentStrong.magnitude.toFixed(1)}`;
      badgeEl.style.color = recentStrong.magnitude >= 4.5 ? '#E53E3E' : '#DD6B20';
    } else {
      badgeEl.style.display = 'none';
      badgeEl.textContent = '';
    }
  }

  if (cardEl && titleEl) {
    cardEl.classList.remove('card-quakes-warn', 'card-quakes-alert');
    if (recentStrong) {
      titleEl.textContent = `🌋 Terremotos (M${recentStrong.magnitude.toFixed(1)} a ${Math.round(recentStrong.distanceKm)} km)`;
      cardEl.classList.add(recentStrong.magnitude >= 4.5 ? 'card-quakes-alert' : 'card-quakes-warn');
    } else {
      titleEl.textContent = '🌋 Terremotos';
    }
  }
}

function checkNearbyQuakeNotifWeb(nearbyEvents) {
  if (!getBoolCfg('notif_quake_enabled', true)) return;
  const minMag = getNumCfg('notif_quake_min_mag', 3.5);
  const radiusKm = getNumCfg('notif_quake_radius_km', 300);
  const nowMs = Date.now();
  const inQuiet = isInQuietHoursWeb();

  let notified = [];
  try { notified = JSON.parse(localStorage.getItem('notified_quake_ids_web') || '[]'); } catch (_e) {}
  const notifiedSet = new Set(Array.isArray(notified) ? notified : []);

  const candidates = (nearbyEvents || []).filter(ev =>
    ev.magnitude >= minMag &&
    ev.distanceKm <= radiusKm &&
    (nowMs - ev.timeMillis) >= 0 &&
    (nowMs - ev.timeMillis) <= QUAKE_NOTIF_WINDOW_MS &&
    !notifiedSet.has(ev.id) &&
    (!inQuiet || ev.magnitude >= 5.0)
  ).sort((a, b) => b.magnitude - a.magnitude);

  if (candidates.length === 0) return;

  const top = candidates[0];
  const title = `🌋 Terremoto M${top.magnitude.toFixed(1)} a ${Math.round(top.distanceKm)} km`;
  const body = `${top.place} • ${formatQuakeLocalTimeWeb(top.timeMillis)} • Prof. ${Math.round(top.depthKm)} km`;
  showToast(`${title} — ${top.place}`);
  if ('Notification' in window && Notification.permission === 'granted') {
    try { new Notification(title, { body }); } catch (_e) {}
  }

  candidates.forEach(c => notifiedSet.add(c.id));
  localStorage.setItem('notified_quake_ids_web', JSON.stringify([...notifiedSet].slice(-50)));
}

async function loadEarthquakesForCurrentLocation(forceRefresh = false) {
  if (currentLat === null || currentLon === null) return;
  const scope = getStrCfg('quake_card_scope', 'nearby');
  updateQuakeScopeButtonsUI(scope);

  const listEl = document.getElementById('earthquakesList');
  if (listEl) {
    listEl.innerHTML = `<div style="font-size:0.82rem; color:#718096; padding:4px 2px;">Consultando actividad sísmica...</div>`;
  }

  const res = await fetchEarthquakesWeb(scope, currentLat, currentLon, forceRefresh);

  // Actualizar indicador discreto del widget, color semáforo de la ficha y avisos con eventos cercanos
  let nearbyEvents = res.events;
  if (scope === 'nearby') {
    updateWebWidgetQuakeBadge(res.events);
    checkNearbyQuakeNotifWeb(res.events);
  } else {
    const nearbyRes = await fetchEarthquakesWeb('nearby', currentLat, currentLon, forceRefresh);
    nearbyEvents = nearbyRes.events;
    updateWebWidgetQuakeBadge(nearbyRes.events);
    checkNearbyQuakeNotifWeb(nearbyRes.events);
  }

  const nowMsQ = Date.now();
  const radiusKmQ = Math.round(getNumCfg('notif_quake_radius_km', 300));
  const minMagQ = Math.max(1.0, Math.min(9.0, getNumCfg('notif_quake_min_mag', 3.5)));
  const recentNearby = (nearbyEvents || []).filter(
    ev => ev.magnitude >= minMagQ && ev.distanceKm <= radiusKmQ && (nowMsQ - ev.timeMillis) <= 24 * 3600 * 1000
  );
  recentNearby.sort((a, b) => b.magnitude - a.magnitude);
  const quakeTitleEl = document.getElementById('earthquakesCardTitle');
  if (recentNearby.length > 0) {
    const topQ = recentNearby[0];
    setCardStatusColor('cardEarthquakes', topQ.magnitude >= 4.5 ? 'alert' : 'warn');
    if (quakeTitleEl) quakeTitleEl.textContent = `🌋 Terremotos (M${topQ.magnitude.toFixed(1)} a ${Math.round(topQ.distanceKm)} km)`;
  } else {
    setCardStatusColor('cardEarthquakes', 'ok');
    if (quakeTitleEl) quakeTitleEl.textContent = '🌋 Terremotos';
  }

  if (!listEl) return;
  const radiusKm = Math.round(getNumCfg('notif_quake_radius_km', 300));
  const userMinMag = Math.max(1.0, Math.min(9.0, getNumCfg('notif_quake_min_mag', 3.5)));
  const minMagStr = userMinMag.toFixed(1);
  const worldMinMagStr = Math.max(userMinMag, 4.5).toFixed(1);
  if (!res.events || res.events.length === 0) {
    const msg = scope === 'nearby'
      ? `Sin terremotos M ≥ ${minMagStr} en los últimos 7 días en un radio de ${radiusKm} km.`
      : (scope === 'spain'
        ? `Sin terremotos M ≥ ${minMagStr} registrados en España en los últimos 7 días.`
        : `Sin terremotos M ≥ ${worldMinMagStr} disponibles en este momento.`);
    listEl.innerHTML = `<div style="font-size:0.82rem; color:#4A5568; padding:4px 2px;">${msg}</div>`;
    return;
  }

  const sub = scope === 'nearby'
    ? `Últimos 7 días • M ≥ ${minMagStr} • Radio ${radiusKm} km • Fuente: ${res.source}`
    : (scope === 'spain'
      ? `Últimos 7 días • M ≥ ${minMagStr} • España y entorno • Fuente: ${res.source}`
      : `Últimos 7 días • Mundo (M ≥ ${worldMinMagStr}) • Fuente: ${res.source}`);

  lastRenderedQuakes = res.events.slice(0, 12);
  let html = `<div style="font-size:0.72rem; color:#718096; margin-bottom:6px;">${escapeHtml(sub)}</div>`;
  lastRenderedQuakes.forEach((ev, idx) => {
    const st = getQuakeMagStyleWeb(ev.magnitude);
    const meta = `${formatQuakeRelativeWeb(ev.timeMillis)} (${formatQuakeLocalTimeWeb(ev.timeMillis)}) • a ${Math.round(ev.distanceKm)} km • Prof. ${Math.round(ev.depthKm)} km`;
    html += `
      <div class="quake-row" onclick="showQuakeDetailModal(${idx})">
        <div class="quake-mag-badge" style="color:${st.text}; background:${st.bg}; border-color:${st.border};">${ev.magnitude.toFixed(1)}</div>
        <div class="quake-info">
          <div class="quake-place">${escapeHtml(ev.place)}</div>
          <div class="quake-meta">${escapeHtml(meta)}</div>
        </div>
      </div>
    `;
  });
  listEl.innerHTML = html;
}

function openEarthquakesCard() {
  openFichaModal('cardEarthquakes');
}

function showQuakeDetailModal(index) {
  const ev = lastRenderedQuakes[index];
  if (!ev) return;
  const st = getQuakeMagStyleWeb(ev.magnitude);
  const magStr = ev.magnitude.toFixed(1);
  document.getElementById('quakeDetailTitle').textContent = `🌋 Terremoto M ${magStr}`;
  document.getElementById('quakeDetailBody').innerHTML = `
    <div><b>📍 Lugar:</b> ${escapeHtml(ev.place)}</div>
    <div><b>📊 Magnitud:</b> M ${magStr} (${st.label})</div>
    <div><b>🕒 Fecha y hora:</b> ${formatQuakeLocalTimeWeb(ev.timeMillis)} (${formatQuakeRelativeWeb(ev.timeMillis)})</div>
    <div><b>📏 Distancia desde aquí:</b> ${Math.round(ev.distanceKm)} km</div>
    <div><b>⬇️ Profundidad:</b> ${Math.round(ev.depthKm)} km</div>
    <div><b>🌐 Epicentro:</b> ${ev.lat.toFixed(4)}, ${ev.lon.toFixed(4)}</div>
    <div><b>📡 Fuente:</b> ${escapeHtml(ev.source)}</div>
  `;
  const btnMap = document.getElementById('btnQuakeOpenMap');
  if (btnMap) {
    btnMap.onclick = () => {
      window.open(`https://maps.google.com/?q=${ev.lat.toFixed(5)},${ev.lon.toFixed(5)}`, '_blank');
    };
  }
  openModal('modalQuakeDetail');
}

// =========================================================================
// 10. CALIDAD DEL AIRE, CALIMA (POLVO SAHARIANO) Y POLEN (Open-Meteo CAMS)
// =========================================================================
const AIR_CACHE_TTL_MS = 30 * 60 * 1000;

function toggleAirQualityCard() {
  toggleCollapsibleCard('card_open_air_quality', 'airQualityBody', 'airQualityArrow');
  const bodyEl = document.getElementById('airQualityBody');
  if (bodyEl && bodyEl.style.display !== 'none' && !airQualityLoadedOnce) {
    loadAirQualityForCurrentLocation(false);
  }
}

async function loadAirQualityForCurrentLocation(forceRefresh = false) {
  if (currentLat === null || currentLon === null) return;
  const bodyEl = document.getElementById('airQualityBody');
  const titleEl = document.getElementById('airQualityCardTitle');
  const metaSig = `${currentLat.toFixed(2)}_${currentLon.toFixed(2)}`;
  const nowMs = Date.now();

  let json = null;
  if (!forceRefresh) {
    const cMeta = localStorage.getItem('air_cache_meta') || '';
    const cTime = parseInt(localStorage.getItem('air_cache_time') || '0', 10);
    const cRaw = localStorage.getItem('air_cache_json');
    if (cMeta === metaSig && cRaw && (nowMs - cTime) < AIR_CACHE_TTL_MS) {
      try { json = JSON.parse(cRaw); } catch (_e) {}
    }
  }

  if (!json) {
    try {
      const url = `https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${currentLat.toFixed(4)}&longitude=${currentLon.toFixed(4)}&current=european_aqi,pm10,pm2_5,dust,alder_pollen,birch_pollen,grass_pollen,mugwort_pollen,olive_pollen,ragweed_pollen&hourly=dust,european_aqi&timezone=auto&forecast_days=2`;
      const res = await fetch(url);
      if (res.ok) {
        json = await res.json();
        localStorage.setItem('air_cache_meta', metaSig);
        localStorage.setItem('air_cache_time', String(nowMs));
        localStorage.setItem('air_cache_json', JSON.stringify(json));
      }
    } catch (_e) {}
  }

  airQualityLoadedOnce = true;
  if (!json || !json.current) {
    if (bodyEl) bodyEl.innerHTML = `<div style="font-size:0.82rem; color:#718096;">No se pudieron cargar los datos de calidad del aire.</div>`;
    return;
  }

  const c = json.current;
  const aqi = Math.round(c.european_aqi || 0);
  const pm10 = Number(c.pm10 || 0);
  const pm25 = Number(c.pm2_5 || 0);
  const dust = Number(c.dust || 0);
  let maxDust24 = dust;
  if (json.hourly && Array.isArray(json.hourly.dust)) {
    for (let i = 0; i < Math.min(24, json.hourly.dust.length); i++) {
      const v = Number(json.hourly.dust[i] || 0);
      if (v > maxDust24) maxDust24 = v;
    }
  }

  const [aqiLabel, aqiCol] = aqi <= 20 ? ['Buena', '#2F855A']
    : (aqi <= 40 ? ['Razonable', '#38A169']
      : (aqi <= 60 ? ['Moderada', '#D69E2E']
        : (aqi <= 80 ? ['Mala', '#DD6B20']
          : (aqi <= 100 ? ['Muy mala', '#E53E3E'] : ['Extrema', '#9B2C2C']))));

  const [dustLabel, dustCol] = dust < 20 ? ['Sin calima', '#2F855A']
    : (dust < 50 ? ['Calima ligera', '#D69E2E']
      : (dust < 100 ? ['Calima moderada', '#DD6B20'] : ['Calima intensa', '#E53E3E']));

  const pollens = [
    ['Olivo', Number(c.olive_pollen || 0)],
    ['Gramíneas', Number(c.grass_pollen || 0)],
    ['Abedul', Number(c.birch_pollen || 0)],
    ['Aliso', Number(c.alder_pollen || 0)],
    ['Artemisa', Number(c.mugwort_pollen || 0)],
    ['Ambrosía', Number(c.ragweed_pollen || 0)]
  ].filter(([, v]) => v >= 1).sort((a, b) => b[1] - a[1]);

  const hasHighPollen = pollens.some(([, v]) => v >= 80);
  const hasModPollen = pollens.some(([, v]) => v >= 20);
  const airSev = (aqi > 60 || dust >= 100 || hasHighPollen)
    ? 'alert'
    : ((aqi > 40 || dust >= 20 || hasModPollen) ? 'warn' : 'ok');
  setCardStatusColor('cardAirQuality', airSev);

  if (titleEl) {
    if (dust >= 50) titleEl.textContent = `🌫️ Aire, Calima y Polen • ${dustLabel}`;
    else if (aqi > 60) titleEl.textContent = `🌫️ Aire, Calima y Polen • ICA ${aqiLabel}`;
    else if (hasHighPollen) titleEl.textContent = '🌫️ Aire, Calima y Polen • Polen alto';
    else if (airSev === 'warn' && dust >= 20) titleEl.textContent = `🌫️ Aire, Calima y Polen • ${dustLabel}`;
    else if (airSev === 'warn' && aqi > 40) titleEl.textContent = `🌫️ Aire, Calima y Polen • ICA ${aqiLabel}`;
    else if (airSev === 'warn' && hasModPollen) titleEl.textContent = '🌫️ Aire, Calima y Polen • Polen moderado';
    else titleEl.textContent = '🌫️ Aire, Calima y Polen';
  }

  let pollenHtml = '';
  if (pollens.length === 0) {
    pollenHtml = `<div style="font-size:0.78rem; color:#718096;">Sin concentraciones relevantes de polen hoy.</div>`;
  } else {
    pollenHtml = pollens.map(([name, val]) => {
      const [lvl, col] = val < 20 ? ['Bajo', '#2F855A'] : (val < 80 ? ['Moderado', '#D69E2E'] : ['Alto', '#E53E3E']);
      return `<div class="pollen-row"><span><b>${name}</b></span><span style="color:${col}; font-weight:700;">${lvl} (${Math.round(val)} gr/m³)</span></div>`;
    }).join('');
  }

  if (bodyEl) {
    bodyEl.innerHTML = `
      <div class="air-metrics-grid">
        <div class="air-metric-box">
          <div class="air-metric-k">ICA Europeo</div>
          <div class="air-metric-v" style="color:${aqiCol};">${aqi} · ${aqiLabel}</div>
          <div class="air-metric-s">PM10: ${Math.round(pm10)} · PM2.5: ${Math.round(pm25)}</div>
        </div>
        <div class="air-metric-box">
          <div class="air-metric-k">Calima (Polvo)</div>
          <div class="air-metric-v" style="color:${dustCol};">${dustLabel}</div>
          <div class="air-metric-s">Ahora ${Math.round(dust)} · Máx ${Math.round(maxDust24)} µg/m³</div>
        </div>
      </div>
      <div style="font-size:0.8rem; font-weight:700; margin-bottom:4px;">🌼 Niveles de polen</div>
      ${pollenHtml}
      <div style="display:flex; justify-content:space-between; align-items:center; margin-top:6px;">
        <span style="font-size:0.7rem; color:#718096;">Fuente: Open-Meteo Air Quality (CAMS)</span>
        <button class="btn-refresh-pill" style="font-size:0.72rem; padding:3px 8px;" onclick="loadAirQualityForCurrentLocation(true)">🔄 Actualizar</button>
      </div>
    `;
  }
}

// =========================================================================
// 11. RADAR DE LLUVIA EN TIEMPO REAL (RainViewer + Leaflet)
// =========================================================================
let radarMap = null;
let radarFrames = [];
let radarLayers = {};
let radarIdx = 0;
let radarPlaying = true;
let radarTimer = null;
let radarHost = 'https://tilecache.rainviewer.com';
let radarBaseLayer = null;
let radarMarker = null;

function openMapsModal() {
  const titleEl = document.getElementById('mapsModalTitle');
  if (titleEl) titleEl.textContent = `🗺️ Radar en vivo — ${currentCity || 'Ubicación'}`;
  openModal('modalMaps');
  setTimeout(() => initOrRefreshLiveRadar(), 80);
}

function closeMapsModal() {
  if (radarTimer) { clearInterval(radarTimer); radarTimer = null; }
  closeModal('modalMaps');
}

function initOrRefreshLiveRadar() {
  if (typeof L === 'undefined') return;
  const lat = currentLat != null ? currentLat : 36.4578;
  const lon = currentLon != null ? currentLon : -5.9272;
  const dark = isAppDarkTheme();
  const tileUrl = dark
    ? 'https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png'
    : 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png';

  if (!radarMap) {
    radarMap = L.map('radarMapBox', { zoomControl: true }).setView([lat, lon], 6);
    radarBaseLayer = L.tileLayer(tileUrl, { maxZoom: 12, attribution: '&copy; OSM & RainViewer' }).addTo(radarMap);
    radarMarker = L.circleMarker([lat, lon], {
      radius: 7, color: '#FFFFFF', weight: 2, fillColor: '#2563EB', fillOpacity: 1
    }).addTo(radarMap);
  } else {
    radarMap.invalidateSize();
    radarMap.setView([lat, lon], 6);
    if (radarMarker) radarMarker.setLatLng([lat, lon]);
    if (radarBaseLayer) radarMap.removeLayer(radarBaseLayer);
    radarBaseLayer = L.tileLayer(tileUrl, { maxZoom: 12, attribution: '&copy; OSM & RainViewer' }).addTo(radarMap);
  }

  Object.values(radarLayers).forEach(l => { try { radarMap.removeLayer(l); } catch (_e) {} });
  radarLayers = {};
  radarFrames = [];

  fetch('https://api.rainviewer.com/public/weather-maps.json')
    .then(r => r.json())
    .then(d => {
      if (d.host) radarHost = d.host;
      const past = (d.radar && d.radar.past) ? d.radar.past : [];
      const nowcast = (d.radar && d.radar.nowcast) ? d.radar.nowcast : [];
      radarFrames = [...past, ...nowcast];
      if (!radarFrames.length) {
        const lbl = document.getElementById('radarTimeLabel');
        if (lbl) lbl.textContent = 'Sin datos';
        return;
      }
      const slider = document.getElementById('radarSlider');
      if (slider) slider.max = String(radarFrames.length - 1);
      showRadarFrame(Math.max(0, past.length - 1));
      radarPlaying = true;
      const btn = document.getElementById('btnRadarPlay');
      if (btn) btn.textContent = '⏸ Pausa';
      if (radarTimer) clearInterval(radarTimer);
      radarTimer = setInterval(() => {
        if (!radarPlaying || !radarFrames.length) return;
        showRadarFrame((radarIdx + 1) % radarFrames.length);
      }, 750);
    })
    .catch(() => {
      const lbl = document.getElementById('radarTimeLabel');
      if (lbl) lbl.textContent = 'Sin conexión';
    });
}

function showRadarFrame(idx) {
  if (!radarMap || !radarFrames.length) return;
  radarIdx = Math.max(0, Math.min(radarFrames.length - 1, idx));
  const f = radarFrames[radarIdx];
  Object.values(radarLayers).forEach(l => l.setOpacity(0));
  if (!radarLayers[f.path]) {
    radarLayers[f.path] = L.tileLayer(`${radarHost}${f.path}/256/{z}/{x}/{y}/2/1_1.png`, {
      tileSize: 256, opacity: 0.72, zIndex: 10, maxNativeZoom: 7, maxZoom: 12
    }).addTo(radarMap);
  } else {
    radarLayers[f.path].setOpacity(0.72);
  }
  const slider = document.getElementById('radarSlider');
  if (slider) slider.value = String(radarIdx);
  const dt = new Date(f.time * 1000);
  const hm = dt.toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit' });
  const isFut = f.time * 1000 > Date.now();
  const lbl = document.getElementById('radarTimeLabel');
  if (lbl) lbl.textContent = isFut ? `Prev. ${hm}` : hm;
}

function onRadarSliderInput(val) {
  radarPlaying = false;
  const btn = document.getElementById('btnRadarPlay');
  if (btn) btn.textContent = '▶ Play';
  showRadarFrame(parseInt(val, 10) || 0);
}

function toggleRadarAnimation() {
  radarPlaying = !radarPlaying;
  const btn = document.getElementById('btnRadarPlay');
  if (btn) btn.textContent = radarPlaying ? '⏸ Pausa' : '▶ Play';
}

// =========================================================================
// TARJETA PLEGABLE: LUNA (Clon exacto de LunarCardHelper.kt)
// =========================================================================
function classifyMoonPhaseFull(illum, phaseAngle) {
  if (illum < 3) return { name: 'Luna Nueva', emoji: '🌑' };
  if (phaseAngle < 180.0 && illum < 45) return { name: 'Creciente', emoji: '🌒' };
  if (phaseAngle < 180.0 && illum >= 45 && illum <= 55) return { name: 'Cuarto Creciente', emoji: '🌓' };
  if (phaseAngle < 180.0) return { name: 'Gibosa Creciente', emoji: '🌔' };
  if (illum > 97) return { name: 'Luna Llena', emoji: '🌕' };
  if (phaseAngle >= 180.0 && illum > 55) return { name: 'Gibosa Menguante', emoji: '🌖' };
  if (phaseAngle >= 180.0 && illum >= 45 && illum <= 55) return { name: 'Cuarto Menguante', emoji: '🌗' };
  return { name: 'Menguante', emoji: '🌘' };
}

function normalizeDiffMinsWeb(rawDiff) {
  let d = rawDiff;
  if (d < -720) d += 1440;
  else if (d > 720) d -= 1440;
  return d;
}

function fmtDurationWeb(absMins) {
  const m = Math.abs(Math.round(absMins));
  const h = Math.floor(m / 60);
  const rem = m % 60;
  if (h === 0) return `${rem}m`;
  if (rem === 0) return `${h}h`;
  return `${h}h ${rem}m`;
}

function fmtSignedOffsetWeb(diffMins) {
  return `${diffMins >= 0 ? '+' : '-'}${fmtDurationWeb(Math.abs(diffMins))}`;
}

function fmtHoursCompactWeb(mins) {
  const h = mins / 60.0;
  return Math.abs(h - Math.round(h)) < 0.05 ? `${Math.round(h)}h` : `${h.toFixed(1).replace('.', ',')}h`;
}

function fmtEpochMadridHm(epochSec) {
  return new Date(epochSec * 1000).toLocaleTimeString(isWebEnglish() ? 'en-GB' : 'es-ES', {
    timeZone: getActiveTimeZone(),
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  });
}

function buildMoonLitPolygonPoints(cx, cy, r, phaseAngleDeg, isSouthern) {
  const normD = ((phaseAngleDeg % 360) + 360) % 360;
  const cosD = Math.cos(normD * Math.PI / 180.0);
  const waxing = normD < 180.0;
  const rightLit = isSouthern ? !waxing : waxing;
  const steps = 40;
  const pts = [];
  for (let i = 0; i <= steps; i++) {
    const t = -1 + (2 * i) / steps;
    const y = cy + t * r;
    const w = Math.sqrt(Math.max(0, 1 - t * t)) * r;
    const xOuter = rightLit ? cx + w : cx - w;
    pts.push(`${xOuter.toFixed(2)},${y.toFixed(2)}`);
  }
  for (let i = steps; i >= 0; i--) {
    const t = -1 + (2 * i) / steps;
    const y = cy + t * r;
    const w = Math.sqrt(Math.max(0, 1 - t * t)) * r;
    const xTerm = rightLit ? cx + cosD * w : cx - cosD * w;
    pts.push(`${xTerm.toFixed(2)},${y.toFixed(2)}`);
  }
  return pts.join(' ');
}

function buildMoonDiscSvg(illumPct, phaseAngleDeg, isSouthern, isDark) {
  const cx = 44, cy = 44, r = 32;
  const glowOpacity = Math.max(0.14, Math.min(0.42, (30 + illumPct * 0.55) / 255)).toFixed(2);
  const dark1 = isDark ? '#2B364F' : '#334155';
  const dark2 = isDark ? '#0F172A' : '#1E293B';
  const rimCol = isDark ? 'rgba(226,232,240,0.45)' : 'rgba(100,116,139,0.38)';
  const polyPts = illumPct > 0 ? buildMoonLitPolygonPoints(cx, cy, r, phaseAngleDeg, isSouthern) : '';
  return `
    <svg viewBox="0 0 88 88" width="80" height="80" aria-label="Luna ${illumPct}%">
      <defs>
        <radialGradient id="moonGlowGrad" cx="50%" cy="50%" r="50%">
          <stop offset="70%" stop-color="#FDE68A" stop-opacity="${glowOpacity}"/>
          <stop offset="100%" stop-color="#FDE68A" stop-opacity="0"/>
        </radialGradient>
        <radialGradient id="moonDarkGrad" cx="35%" cy="35%" r="70%">
          <stop offset="0%" stop-color="${dark1}"/>
          <stop offset="100%" stop-color="${dark2}"/>
        </radialGradient>
        <radialGradient id="moonLitGrad" cx="38%" cy="36%" r="68%">
          <stop offset="0%" stop-color="#FFFDF5"/>
          <stop offset="58%" stop-color="#FEF3C7"/>
          <stop offset="100%" stop-color="#E5D5A3"/>
        </radialGradient>
        <clipPath id="moonDiscClip"><circle cx="${cx}" cy="${cy}" r="${r}"/></clipPath>
        <clipPath id="moonLitClip"><polygon points="${polyPts}"/></clipPath>
      </defs>
      <circle cx="${cx}" cy="${cy}" r="${(r * 1.25).toFixed(1)}" fill="url(#moonGlowGrad)"/>
      <circle cx="${cx}" cy="${cy}" r="${r}" fill="url(#moonDarkGrad)"/>
      ${illumPct > 0 ? `
        <g clip-path="url(#moonDiscClip)">
          <polygon points="${polyPts}" fill="url(#moonLitGrad)"/>
          <g clip-path="url(#moonLitClip)">
            <circle cx="${cx - r * 0.24}" cy="${cy - r * 0.14}" r="${r * 0.26}" fill="rgba(100,116,139,0.17)"/>
            <circle cx="${cx + r * 0.22}" cy="${cy - r * 0.18}" r="${r * 0.20}" fill="rgba(100,116,139,0.16)"/>
            <circle cx="${cx + r * 0.10}" cy="${cy + r * 0.12}" r="${r * 0.17}" fill="rgba(100,116,139,0.15)"/>
            <circle cx="${cx - r * 0.08}" cy="${cy + r * 0.34}" r="${r * 0.13}" fill="rgba(71,85,105,0.12)"/>
            <circle cx="${cx + r * 0.34}" cy="${cy + r * 0.08}" r="${r * 0.12}" fill="rgba(71,85,105,0.12)"/>
          </g>
        </g>` : ''}
      <circle cx="${cx}" cy="${cy}" r="${r}" fill="none" stroke="${rimCol}" stroke-width="1.3"/>
    </svg>`;
}

function computeMoonArcWeb(nowSec, selectedDateStr, lat, lon) {
  const todayStr = getMadridNowParts().dateStr;
  const isLiveToday = !selectedDateStr || selectedDateStr === todayStr;
  const { year, month, day } = parseYmd(isLiveToday ? todayStr : selectedDateStr);
  const tzOffset = getMadridOffsetHours(year, month, day);
  const dayStartSec = Math.round(Date.UTC(year, month - 1, day, 0, 0, 0) / 1000.0 - tzOffset * 3600.0);
  const dayEndSec = dayStartSec + 24 * 3600;

  const stepSec = 600;
  const scanStart = isLiveToday ? (nowSec - 16 * 3600) : (dayStartSec - 6 * 3600);
  const scanEnd = isLiveToday ? (nowSec + 26 * 3600) : (dayStartSec + 36 * 3600);
  const rises = [];
  const sets = [];
  let prevSec = scanStart;
  let prevAlt = getMoonAltAz(prevSec, lat, lon).alt;
  for (let t = scanStart + stepSec; t <= scanEnd; t += stepSec) {
    const cur = getMoonAltAz(t, lat, lon);
    if (prevAlt <= 0 && cur.alt > 0) {
      const denom = cur.alt - prevAlt;
      const frac = Math.abs(denom) > 1e-6 ? Math.max(0, Math.min(1, -prevAlt / denom)) : 0.5;
      const cs = Math.round(prevSec + frac * stepSec);
      const cp = getMoonAltAz(cs, lat, lon);
      rises.push({ epochSec: cs, alt: cp.alt, az: cp.az, timeLabel: fmtEpochMadridHm(cs) });
    } else if (prevAlt >= 0 && cur.alt < 0) {
      const denom = prevAlt - cur.alt;
      const frac = Math.abs(denom) > 1e-6 ? Math.max(0, Math.min(1, prevAlt / denom)) : 0.5;
      const cs = Math.round(prevSec + frac * stepSec);
      const cp = getMoonAltAz(cs, lat, lon);
      sets.push({ epochSec: cs, alt: cp.alt, az: cp.az, timeLabel: fmtEpochMadridHm(cs) });
    }
    prevSec = t;
    prevAlt = cur.alt;
  }

  let selectedRise = null;
  let selectedSet = null;
  let spanStart, spanEnd, refSec;

  if (isLiveToday) {
    refSec = nowSec;
    const nowPos = getMoonAltAz(nowSec, lat, lon);
    if (nowPos.alt >= 0) {
      for (const r of rises) if (r.epochSec <= refSec) selectedRise = r;
      selectedSet = sets.find(s => s.epochSec >= refSec) || null;
      if (selectedRise && selectedSet && selectedSet.epochSec > selectedRise.epochSec) {
        const pad = Math.max(3600, Math.min(7200, Math.round((selectedSet.epochSec - selectedRise.epochSec) * 0.14)));
        spanStart = selectedRise.epochSec - pad;
        spanEnd = selectedSet.epochSec + pad;
      } else {
        spanStart = refSec - 10 * 3600;
        spanEnd = refSec + 10 * 3600;
      }
    } else {
      selectedRise = rises.find(r => r.epochSec > refSec) || null;
      selectedSet = selectedRise ? (sets.find(s => s.epochSec > selectedRise.epochSec) || null) : null;
      if (selectedRise && selectedSet) {
        spanStart = Math.min(refSec - 3600, selectedRise.epochSec - 5400);
        spanEnd = selectedSet.epochSec + 3600;
        if (spanEnd - spanStart > 26 * 3600) {
          spanStart = refSec - 1800;
          spanEnd = Math.min(spanEnd, spanStart + 25 * 3600);
        }
      } else {
        spanStart = refSec - 12 * 3600;
        spanEnd = refSec + 12 * 3600;
      }
    }
  } else {
    selectedRise = rises.find(r => r.epochSec >= dayStartSec && r.epochSec <= dayEndSec)
      || [...rises].reverse().find(r => r.epochSec < dayStartSec) || null;
    selectedSet = selectedRise
      ? (sets.find(s => s.epochSec > selectedRise.epochSec) || null)
      : (sets.find(s => s.epochSec >= dayStartSec && s.epochSec <= dayEndSec) || null);
    if (selectedRise && selectedSet && selectedSet.epochSec > selectedRise.epochSec) {
      const pad = Math.max(3600, Math.min(7200, Math.round((selectedSet.epochSec - selectedRise.epochSec) * 0.16)));
      spanStart = selectedRise.epochSec - pad;
      spanEnd = selectedSet.epochSec + pad;
      refSec = Math.min(selectedRise.epochSec + 3600, Math.round((selectedRise.epochSec + selectedSet.epochSec) / 2));
    } else {
      spanStart = dayStartSec;
      spanEnd = dayEndSec;
      refSec = dayStartSec + 22 * 3600;
    }
  }

  const refPos = getMoonAltAz(refSec, lat, lon);
  const referenceLabel = isLiveToday ? tr('Ahora', 'Now') : fmtEpochMadridHm(refSec);

  const samples = 72;
  const points = [];
  let peak = null;
  for (let i = 0; i <= samples; i++) {
    const sec = Math.round(spanStart + ((spanEnd - spanStart) * i) / samples);
    const p = getMoonAltAz(sec, lat, lon);
    const pt = { epochSec: sec, alt: p.alt, az: p.az };
    points.push(pt);
    if (p.alt > 0 && (!peak || p.alt > peak.alt)) {
      peak = { ...pt, timeLabel: fmtEpochMadridHm(sec) };
    }
  }

  return {
    points,
    startSec: spanStart,
    endSec: spanEnd,
    nowSec: refSec,
    nowAlt: refPos.alt,
    nowAz: refPos.az,
    riseEvent: selectedRise && selectedRise.epochSec >= spanStart && selectedRise.epochSec <= spanEnd ? selectedRise : null,
    setEvent: selectedSet && selectedSet.epochSec >= spanStart && selectedSet.epochSec <= spanEnd ? selectedSet : null,
    peakEvent: peak,
    isLiveToday,
    referenceLabel
  };
}

function buildMoonArcSvg(arc, phaseAngleDeg, isSouthern, isDark) {
  const W = 380, H = 200;
  const padL = 48, padR = 14, padT = 4, padB = 56;
  const cW = W - padL - padR;
  const cH = H - padT - padB;

  const maxPt = Math.max(...arc.points.map(p => p.alt));
  const minPt = Math.min(...arc.points.map(p => p.alt));
  const maxAlt = Math.min(98, Math.max(56, maxPt + 22));
  const minAlt = Math.max(-95, Math.min(-18, minPt - 8));
  const span = Math.max(1, arc.endSec - arc.startSec);

  const xOf = (s) => padL + Math.max(0, Math.min(1, (s - arc.startSec) / span)) * cW;
  const yOf = (a) => padT + (1 - Math.max(0, Math.min(1, (a - minAlt) / (maxAlt - minAlt)))) * cH;
  const yH = yOf(0);

  const sky1 = isDark ? '#1E2B4D' : '#EBF4FF';
  const sky2 = isDark ? '#131C33' : '#F8FAFF';
  const groundCol = isDark ? '#0B1120' : '#EDF2F7';
  const gridCol = isDark ? 'rgba(148,163,184,0.24)' : 'rgba(100,116,139,0.26)';
  const horizonCol = isDark ? '#475569' : '#94A3B8';
  const aboveCol = isDark ? '#FBBF24' : '#D97706';
  const belowCol = isDark ? '#64748B' : '#94A3B8';
  const mutedTxt = isDark ? '#94A3B8' : '#718096';
  const primaryTxt = isDark ? '#F1F5F9' : '#1A202C';
  const riseCol = isDark ? '#34D399' : '#059669';
  const setCol = isDark ? '#F87171' : '#DC2626';
  const peakCol = isDark ? '#FDE68A' : '#B45309';

  // Relleno bajo el arco sobre el horizonte
  let fillD = '';
  let inFill = false;
  let lastAx = padL;
  for (const p of arc.points) {
    const px = xOf(p.epochSec), py = yOf(p.alt);
    if (p.alt >= 0) {
      if (!inFill) {
        fillD += `M ${px.toFixed(1)} ${yH.toFixed(1)} L ${px.toFixed(1)} ${py.toFixed(1)} `;
        inFill = true;
      } else {
        fillD += `L ${px.toFixed(1)} ${py.toFixed(1)} `;
      }
      lastAx = px;
    } else if (inFill) {
      fillD += `L ${lastAx.toFixed(1)} ${yH.toFixed(1)} Z `;
      inFill = false;
    }
  }
  if (inFill) fillD += `L ${lastAx.toFixed(1)} ${yH.toFixed(1)} Z `;

  // Segmentos de curva sobre/bajo horizonte
  let aboveD = '';
  let belowD = '';
  for (let i = 0; i < arc.points.length - 1; i++) {
    const p1 = arc.points[i], p2 = arc.points[i + 1];
    const x1 = xOf(p1.epochSec), y1 = yOf(p1.alt);
    const x2 = xOf(p2.epochSec), y2 = yOf(p2.alt);
    if (p1.alt >= 0 && p2.alt >= 0) {
      aboveD += `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)} `;
    } else if (p1.alt < 0 && p2.alt < 0) {
      belowD += `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)} `;
    } else {
      const f = Math.max(0, Math.min(1, -p1.alt / (p2.alt - p1.alt)));
      const xm = x1 + (x2 - x1) * f;
      if (p1.alt >= 0) {
        aboveD += `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${xm.toFixed(1)} ${yH.toFixed(1)} `;
        belowD += `M ${xm.toFixed(1)} ${yH.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)} `;
      } else {
        belowD += `M ${x1.toFixed(1)} ${y1.toFixed(1)} L ${xm.toFixed(1)} ${yH.toFixed(1)} `;
        aboveD += `M ${xm.toFixed(1)} ${yH.toFixed(1)} L ${x2.toFixed(1)} ${y2.toFixed(1)} `;
      }
    }
  }

  let gridHtml = '';
  for (const deg of [30, 60]) {
    if (deg < maxAlt - 4) {
      const yg = yOf(deg);
      gridHtml += `<line x1="${padL}" y1="${yg.toFixed(1)}" x2="${W - padR}" y2="${yg.toFixed(1)}" stroke="${gridCol}" stroke-width="0.9" stroke-dasharray="4 4"/>`;
      gridHtml += `<text x="${padL - 5}" y="${(yg + 6).toFixed(1)}" text-anchor="end" font-size="18" fill="${mutedTxt}">${deg}°</text>`;
    }
  }

  let markersHtml = '';
  let riseLabelRight = -1;
  if (arc.riseEvent) {
    const ex = xOf(arc.riseEvent.epochSec);
    const azInt = ((Math.round(arc.riseEvent.az) % 360) + 360) % 360;
    const azTxt = azimuthToCardinal(azInt);
    const halfW = Math.max(46, azTxt.length * 5.2);
    const drawX = Math.max(padL + halfW, Math.min(W - padR - halfW, ex));
    riseLabelRight = drawX + halfW;
    markersHtml += `<circle cx="${ex.toFixed(1)}" cy="${yH.toFixed(1)}" r="4.5" fill="${riseCol}"/>`;
    markersHtml += `<text x="${drawX.toFixed(1)}" y="${H - padB + 23}" text-anchor="middle" font-size="19.5" font-weight="700" fill="${riseCol}">↗ ${arc.riseEvent.timeLabel}</text>`;
    markersHtml += `<text x="${drawX.toFixed(1)}" y="${H - padB + 46}" text-anchor="middle" font-size="18" fill="${mutedTxt}">${azTxt}</text>`;
  }
  if (arc.setEvent) {
    const ex = xOf(arc.setEvent.epochSec);
    const azInt = ((Math.round(arc.setEvent.az) % 360) + 360) % 360;
    const azTxt = azimuthToCardinal(azInt);
    const halfW = Math.max(46, azTxt.length * 5.2);
    const drawX = Math.max(padL + halfW, Math.min(W - padR - halfW, ex));
    const overlapsRise = riseLabelRight > 0 && (drawX - halfW) < (riseLabelRight + 8);
    markersHtml += `<circle cx="${ex.toFixed(1)}" cy="${yH.toFixed(1)}" r="4.5" fill="${setCol}"/>`;
    if (!overlapsRise) {
      markersHtml += `<text x="${drawX.toFixed(1)}" y="${H - padB + 23}" text-anchor="middle" font-size="19.5" font-weight="700" fill="${setCol}">↘ ${arc.setEvent.timeLabel}</text>`;
      markersHtml += `<text x="${drawX.toFixed(1)}" y="${H - padB + 46}" text-anchor="middle" font-size="18" fill="${mutedTxt}">${azTxt}</text>`;
    }
  }

  const nowX = xOf(arc.nowSec);
  const nowY = yOf(arc.nowAlt);

  if (arc.peakEvent) {
    const px = xOf(arc.peakEvent.epochSec);
    const py = yOf(arc.peakEvent.alt);
    markersHtml += `<circle cx="${px.toFixed(1)}" cy="${py.toFixed(1)}" r="3.5" fill="${peakCol}"/>`;
    if (Math.abs(px - nowX) > 118 || Math.abs(py - nowY) > 48) {
      const pkTxt = `${tr('Máx', 'Max')} +${Math.round(arc.peakEvent.alt)}° · ${arc.peakEvent.timeLabel}`;
      const pkHalfW = Math.max(72, pkTxt.length * 5.1);
      const lx = Math.max(padL + pkHalfW, Math.min(W - padR - pkHalfW, px));
      const ly = Math.max(padT + 18, py - 10);
      markersHtml += `<text x="${lx.toFixed(1)}" y="${ly.toFixed(1)}" text-anchor="middle" font-size="18" fill="${mutedTxt}">${pkTxt}</text>`;
    }
  }

  // Mini luna en posición de referencia + pastilla flotante
  const moonR = 9;
  const miniPts = buildMoonLitPolygonPoints(nowX, nowY, moonR, phaseAngleDeg, isSouthern);
  const nowAzInt = ((Math.round(arc.nowAz) % 360) + 360) % 360;
  const altSign = arc.nowAlt >= 0 ? '+' : '';
  const pillTxt = `${arc.referenceLabel || tr('Ahora', 'Now')} · ${azimuthToCardinal(nowAzInt)} · ${altSign}${Math.round(arc.nowAlt)}°`;
  let pillFont = 18.5;
  let pillW = pillTxt.length * 10.2 + 24;
  if (pillW > cW - 4) {
    const scale = Math.max(0.76, (cW - 24) / (pillTxt.length * 10.2));
    pillFont = +(pillFont * scale).toFixed(1);
    pillW = cW - 4;
  }
  const pillH = 32;
  const pillCx = Math.max(padL + pillW / 2, Math.min(W - padR - pillW / 2, nowX));
  const placeAbove = (nowY - moonR - 7 - pillH) >= (padT + 2);
  const pillTop = placeAbove ? (nowY - moonR - 7 - pillH) : Math.min(H - padB - pillH - 2, nowY + moonR + 7);
  const pillBg = isDark ? '#0F172A' : '#FFFFFF';
  const pillStroke = arc.nowAlt >= 0 ? aboveCol : (isDark ? '#475569' : '#CBD5E0');
  const dropCol = arc.nowAlt >= 0
    ? (isDark ? 'rgba(253,224,71,0.6)' : 'rgba(217,119,6,0.55)')
    : 'rgba(148,163,184,0.55)';

  return `
    <svg class="moon-arc-svg" viewBox="0 0 ${W} ${H}">
      <defs>
        <linearGradient id="moonSkyGrad" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stop-color="${sky1}"/>
          <stop offset="100%" stop-color="${sky2}"/>
        </linearGradient>
        <linearGradient id="moonArcFillGrad" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stop-color="${aboveCol}" stop-opacity="${isDark ? '0.35' : '0.28'}"/>
          <stop offset="100%" stop-color="${aboveCol}" stop-opacity="0.03"/>
        </linearGradient>
        <clipPath id="miniMoonClip"><circle cx="${nowX.toFixed(1)}" cy="${nowY.toFixed(1)}" r="${moonR}"/></clipPath>
      </defs>
      <rect x="${padL}" y="${padT}" width="${cW}" height="${Math.max(0, yH - padT).toFixed(1)}" rx="6" fill="url(#moonSkyGrad)"/>
      <rect x="${padL}" y="${yH.toFixed(1)}" width="${cW}" height="${Math.max(0, H - padB - yH).toFixed(1)}" fill="${groundCol}"/>
      ${gridHtml}
      <text x="${padL - 5}" y="${(yH + 6).toFixed(1)}" text-anchor="end" font-size="18" fill="${mutedTxt}">0°</text>
      <line x1="${padL}" y1="${yH.toFixed(1)}" x2="${W - padR}" y2="${yH.toFixed(1)}" stroke="${horizonCol}" stroke-width="1.3"/>
      ${fillD ? `<path d="${fillD}" fill="url(#moonArcFillGrad)"/>` : ''}
      ${belowD ? `<path d="${belowD}" fill="none" stroke="${belowCol}" stroke-width="1.7" stroke-dasharray="5 4"/>` : ''}
      ${aboveD ? `<path d="${aboveD}" fill="none" stroke="${aboveCol}" stroke-width="2.5" stroke-linecap="round"/>` : ''}
      ${markersHtml}
      <line x1="${nowX.toFixed(1)}" y1="${nowY.toFixed(1)}" x2="${nowX.toFixed(1)}" y2="${yH.toFixed(1)}" stroke="${dropCol}" stroke-width="1.1" stroke-dasharray="3 3"/>
      <circle cx="${nowX.toFixed(1)}" cy="${nowY.toFixed(1)}" r="${(moonR * 1.55).toFixed(1)}" fill="${arc.nowAlt >= 0 ? 'rgba(253,224,71,0.28)' : 'rgba(148,163,184,0.24)'}"/>
      <circle cx="${nowX.toFixed(1)}" cy="${nowY.toFixed(1)}" r="${moonR}" fill="#1E293B"/>
      <g clip-path="url(#miniMoonClip)"><polygon points="${miniPts}" fill="#FEF3C7"/></g>
      <circle cx="${nowX.toFixed(1)}" cy="${nowY.toFixed(1)}" r="${moonR}" fill="none" stroke="${arc.nowAlt >= 0 ? '#F59E0B' : '#94A3B8'}" stroke-width="1"/>
      <rect x="${(pillCx - pillW / 2).toFixed(1)}" y="${pillTop.toFixed(1)}" width="${pillW.toFixed(1)}" height="${pillH}" rx="14" fill="${pillBg}" stroke="${pillStroke}" stroke-width="1.1"/>
      <text x="${pillCx.toFixed(1)}" y="${(pillTop + pillH / 2 + 1).toFixed(1)}" text-anchor="middle" dominant-baseline="central" font-size="${pillFont}" font-weight="700" fill="${primaryTxt}">${pillTxt}</text>
    </svg>`;
}

function findFastMoonRiseSetMinsWeb(dateStr, lat, lon) {
  const { year, month, day } = parseYmd(dateStr);
  const tzOffset = getMadridOffsetHours(year, month, day);
  const startSec = Date.UTC(year, month - 1, day, 0, 0, 0) / 1000.0 - tzOffset * 3600.0;
  let riseMins = -1, setMins = -1;
  let prevAlt = getMoonAltAz(startSec, lat, lon).alt;
  const step = 20;
  for (let m = step; m <= 1440; m += step) {
    const alt = getMoonAltAz(startSec + m * 60, lat, lon).alt;
    if (prevAlt <= 0 && alt > 0 && riseMins === -1) {
      const denom = alt - prevAlt;
      const frac = Math.abs(denom) > 1e-6 ? Math.max(0, Math.min(1, -prevAlt / denom)) : 0.5;
      riseMins = Math.round((m - step) + frac * step);
    }
    if (prevAlt >= 0 && alt < 0 && setMins === -1) {
      const denom = prevAlt - alt;
      const frac = Math.abs(denom) > 1e-6 ? Math.max(0, Math.min(1, prevAlt / denom)) : 0.5;
      setMins = Math.round((m - step) + frac * step);
    }
    prevAlt = alt;
  }
  return { riseMins, setMins, startSec };
}

function evaluateWindowEventWeb(isRise, moonMins, moonTimeStr, sunMins, sunTimeStr, beforeMins, afterMins, cloudCover) {
  if (moonMins < 0) {
    return {
      isRise, moonTimeStr: '--:--', sunTimeStr, moonMins: -1, sunMins,
      diffMins: 0, beforeMarginMins: beforeMins, afterMarginMins: afterMins,
      distanceOutsideMins: 999999, isInside: false, isAvailable: false, cloudCover: -1
    };
  }
  const diff = normalizeDiffMinsWeb(moonMins - sunMins);
  const distOutside = diff < -beforeMins ? (-beforeMins) - diff : (diff > afterMins ? diff - afterMins : 0);
  return {
    isRise, moonTimeStr, sunTimeStr, moonMins, sunMins,
    diffMins: diff, beforeMarginMins: beforeMins, afterMarginMins: afterMins,
    distanceOutsideMins: distOutside, isInside: distOutside === 0, isAvailable: true, cloudCover
  };
}

function findNextOptimalWindowWeb(todayStr, nowMinsToday, lat, lon, windowCfg) {
  for (let d = 0; d <= 30; d++) {
    const dateStr = addDaysYmd(todayStr, d);
    const sun = calculateSunTimesStatic(dateStr, lat, lon);
    const { riseMins, setMins, startSec } = findFastMoonRiseSetMinsWeb(dateStr, lat, lon);
    const candidates = [];

    if (riseMins >= 0 && windowCfg.isMoonriseGood(riseMins, sun.sunsetTotalMins)) {
      const minsUntil = d === 0 ? riseMins - nowMinsToday : -1;
      if (d > 0 || minsUntil >= -15) {
        const { illum, phaseAngle } = getMoonIlluminationAndPhase(startSec + 12 * 3600);
        const cls = classifyMoonPhaseFull(illum, phaseAngle);
        candidates.push({
          daysAhead: d, dateStr, isRise: true,
          moonTimeStr: fmtMins(riseMins), sunTimeStr: fmtMins(sun.sunsetTotalMins),
          diffMins: normalizeDiffMinsWeb(riseMins - sun.sunsetTotalMins),
          illumination: illum, phaseEmoji: cls.emoji,
          minutesUntilEvent: Math.max(0, minsUntil)
        });
      }
    }
    if (setMins >= 0 && windowCfg.isMoonsetGood(setMins, sun.sunriseTotalMins)) {
      const minsUntil = d === 0 ? setMins - nowMinsToday : -1;
      if (d > 0 || minsUntil >= -15) {
        const { illum, phaseAngle } = getMoonIlluminationAndPhase(startSec + 12 * 3600);
        const cls = classifyMoonPhaseFull(illum, phaseAngle);
        candidates.push({
          daysAhead: d, dateStr, isRise: false,
          moonTimeStr: fmtMins(setMins), sunTimeStr: fmtMins(sun.sunriseTotalMins),
          diffMins: normalizeDiffMinsWeb(setMins - sun.sunriseTotalMins),
          illumination: illum, phaseEmoji: cls.emoji,
          minutesUntilEvent: Math.max(0, minsUntil)
        });
      }
    }
    if (candidates.length) {
      candidates.sort((a, b) => Math.abs(a.diffMins) - Math.abs(b.diffMins));
      return candidates[0];
    }
  }
  return null;
}

function shiftMoonSelectedDate(deltaDays) {
  const base = window._moonSelectedDateStr || getMadridNowParts().dateStr;
  window._moonSelectedDateStr = addDaysYmd(base, deltaDays);
  renderMoonCard(lastWeatherData);
}

function setMoonSelectedDate(dateStr) {
  if (!dateStr) return;
  window._moonSelectedDateStr = dateStr;
  renderMoonCard(lastWeatherData);
}

function toggleMoonCompassSun() {
  const cur = getBoolCfg('moon_compass_show_sun', true);
  localStorage.setItem('moon_compass_show_sun', String(!cur));
  renderMoonCard(lastWeatherData);
}

function evaluateNightSkyWeb(dateStr, lat, lon, data) {
  const nextStr = addDaysYmd(dateStr, 1);
  const nightClouds = [];
  const nightHigh = [];
  const nightLow = [];
  let hasRain = false;
  let maxRainProb = 0;

  if (data && data.hourly && data.hourly.time) {
    const times = data.hourly.time;
    const cc = data.hourly.cloud_cover || [];
    const ch = data.hourly.cloud_cover_high || [];
    const cl = data.hourly.cloud_cover_low || [];
    const pr = data.hourly.precipitation || [];
    const pp = data.hourly.precipitation_probability || [];

    for (let i = 0; i < times.length; i++) {
      const t = times[i] || '';
      const dPart = t.slice(0, 10);
      const hPart = parseInt(t.slice(11, 13), 10);
      if ((dPart === dateStr && hPart >= 21) || (dPart === nextStr && hPart <= 5)) {
        if (cc[i] != null) nightClouds.push(Number(cc[i]));
        if (ch[i] != null) nightHigh.push(Number(ch[i]));
        if (cl[i] != null) nightLow.push(Number(cl[i]));
        const rainMm = Number(pr[i] || 0);
        const rainP = Number(pp[i] || 0);
        if (rainP > maxRainProb) maxRainProb = rainP;
        if (rainMm >= 0.2 || rainP >= 55) hasRain = true;
      }
    }
  }

  const { year, month, day } = parseYmd(dateStr);
  const tzOffset = getMadridOffsetHours(year, month, day);
  const nightStartSec = Math.round(Date.UTC(year, month - 1, day, 22, 0, 0) / 1000.0 - tzOffset * 3600.0);
  const moonAlts = [];
  for (let i = 0; i <= 6; i++) {
    moonAlts.push(getMoonAltAz(nightStartSec + i * 3600, lat, lon).alt);
  }
  const midnightSec = nightStartSec + 2 * 3600;
  const { illum: moonIllum } = getMoonIlluminationAndPhase(midnightSec);
  const maxMoonAlt = Math.max(...moonAlts);
  const moonAboveCount = moonAlts.filter(a => a > 2).length;
  const moonAboveAtNight = moonAboveCount > 0;

  const darkSlots = [];
  moonAlts.forEach((a, idx) => { if (a <= 2) darkSlots.push((22 + idx) % 24); });
  let darkWindowText = tr('Luna presente toda la noche', 'Moon up all night');
  if (moonIllum <= 15 || darkSlots.length >= 6) {
    darkWindowText = tr('Toda la noche oscura', 'Dark all night');
  } else if (darkSlots.length > 0) {
    const hS = `${String(darkSlots[0]).padStart(2, '0')}:00`;
    const hE = `${String((darkSlots[darkSlots.length - 1] + 1) % 24).padStart(2, '0')}:00`;
    darkWindowText = tr(`Sin Luna: ${hS}–${hE}`, `Moon-free: ${hS}–${hE}`);
  }

  const avgCloud = nightClouds.length ? Math.round(nightClouds.reduce((a, b) => a + b, 0) / nightClouds.length) : null;
  const highAvg = nightHigh.length ? Math.round(nightHigh.reduce((a, b) => a + b, 0) / nightHigh.length) : null;
  const lowAvg = nightLow.length ? Math.round(nightLow.reduce((a, b) => a + b, 0) / nightLow.length) : null;

  let moonPenalty = 0;
  if (moonAboveAtNight) {
    const glare = (moonIllum / 100) * 32 * (moonAboveCount / 7);
    moonPenalty = Math.round(maxMoonAlt > 15 ? glare : glare * 0.65);
  }

  let score;
  if (avgCloud !== null) {
    const rainPen = hasRain ? 35 : (maxRainProb >= 30 ? 12 : 0);
    score = Math.max(0, Math.min(100, 100 - Math.round(avgCloud * 0.85) - rainPen - moonPenalty));
  } else {
    score = Math.max(35, Math.min(100, 100 - moonPenalty));
  }

  let level = 3;
  if (!(avgCloud !== null && (avgCloud >= 75 || hasRain))) {
    if (score >= 74) level = 0;
    else if (score >= 52) level = 1;
    else if (score >= 30) level = 2;
  }

  const badges = [
    tr('🌌 Excelente', '🌌 Excellent'),
    tr('✨ Bueno', '✨ Good'),
    tr('⛅ Regular', '⛅ Fair'),
    tr('☁️ Desfavorable', '☁️ Poor')
  ];

  let headline;
  if (avgCloud === null) {
    if (moonIllum <= 20 || !moonAboveAtNight) headline = tr('Oscuridad lunar ideal para Vía Láctea', 'Ideal dark Moon phase for Milky Way');
    else if (moonIllum <= 55) headline = tr('Buena fase lunar para estrellas', 'Good lunar phase for stargazing');
    else headline = tr(`Luna brillante esa noche (${moonIllum}%)`, `Bright Moon that night (${moonIllum}%)`);
  } else if (level === 0) {
    headline = tr('Cielo limpio y oscuro · Ideal para Vía Láctea', 'Clear dark sky · Ideal for Milky Way');
  } else if (level === 1) {
    headline = tr('Buen cielo para estrellas y constelaciones', 'Good sky for stars & constellations');
  } else if (level === 2) {
    headline = tr('Nubes parciales o brillo lunar moderado', 'Partial clouds or moderate moonlight');
  } else {
    headline = hasRain
      ? tr('Lluvia o cielo cubierto esta noche', 'Rain or overcast sky tonight')
      : tr('Cielo muy cubierto esta noche', 'Heavily overcast sky tonight');
  }

  let advice;
  if (avgCloud === null) {
    advice = tr(`La previsión de nubes está disponible hasta 7 días vista. ${darkWindowText}.`, `Cloud cover forecast is available within 7 days. ${darkWindowText}.`);
  } else if (hasRain) {
    advice = tr(`Posibilidad de precipitación nocturna (máx. ${Math.round(maxRainProb)}%). No recomendado para equipo óptico.`, `Chance of overnight rain (max ${Math.round(maxRainProb)}%). Not recommended for optics.`);
  } else if (highAvg !== null && lowAvg !== null && highAvg >= 45 && lowAvg <= 20 && avgCloud <= 55) {
    advice = tr(`Predominan nubes altas (${highAvg}%): las estrellas brillantes serán visibles entre velos.`, `Mostly high cirrus clouds (${highAvg}%): bright stars will peek through thin haze.`);
  } else if (level === 0) {
    advice = tr(`Condiciones óptimas para astrofotografía y cielo profundo. ${darkWindowText}.`, `Optimal conditions for astrophotography and deep sky. ${darkWindowText}.`);
  } else if (level === 1 && moonIllum >= 50 && moonAboveAtNight) {
    advice = tr(`Cielo despejado, pero la Luna (${moonIllum}%) lavará la Vía Láctea. ${darkWindowText}.`, `Clear sky, but moonlight (${moonIllum}%) will wash out the Milky Way. ${darkWindowText}.`);
  } else if (level === 1) {
    advice = tr(`Aléjate de luces urbanas para aprovechar los claros. ${darkWindowText}.`, `Head away from city lights to enjoy clear intervals. ${darkWindowText}.`);
  } else {
    advice = tr(`Media nocturna de ${avgCloud}% de nubes. ${darkWindowText}.`, `Night average cloud cover ${avgCloud}%. ${darkWindowText}.`);
  }

  return { level, badge: badges[level], headline, avgCloud, moonIllum, advice };
}

function renderMoonCard(data) {
  const container = document.getElementById('moonCardContent');
  const previewEl = document.getElementById('moonHeaderPreview');
  if (!container) return;

  const isDark = isAppDarkTheme();
  const nowSec = Math.floor(Date.now() / 1000);
  const nowParts = getMadridNowParts();
  const todayStr = nowParts.dateStr;
  const nowMinsToday = nowParts.hour * 60 + nowParts.minute;

  const selectedDateStr = window._moonSelectedDateStr || todayStr;
  const isToday = selectedDateStr === todayStr;
  const showSun = getBoolCfg('moon_compass_show_sun', true);

  const nowPos = getMoonAltAz(nowSec, currentLat, currentLon);
  const { illum: illumNow } = getMoonIlluminationAndPhase(nowSec);
  const todayMoon = calculateAccurateMoonData(todayStr, currentLat, currentLon);
  const todaySun = calculateSunTimesStatic(todayStr, currentLat, currentLon);
  const windowCfg = getLunarPhotoWindow();

  const arcData = computeMoonArcWeb(nowSec, selectedDateStr, currentLat, currentLon);
  const { illum: selIllum, phaseAngle: selPhaseAngle } = getMoonIlluminationAndPhase(arcData.nowSec);
  const selMoon = isToday ? todayMoon : calculateAccurateMoonData(selectedDateStr, currentLat, currentLon);
  const selSun = isToday ? todaySun : calculateSunTimesStatic(selectedDateStr, currentLat, currentLon);
  const sunAz = calculateSunAzimuthsWeb(selectedDateStr, currentLat, currentLon);

  const nowAzInt = ((Math.round(nowPos.az) % 360) + 360) % 360;
  const nowAzLabel = azimuthToCardinal(nowAzInt);
  const selAzInt = ((Math.round(arcData.nowAz) % 360) + 360) % 360;
  const selAzLabel = azimuthToCardinal(selAzInt);

  const findHourlyCloud = (dStr, hour) => {
    if (!data || !data.hourly || !data.hourly.time || !data.hourly.cloud_cover) return -1;
    const prefix = `${dStr}T${String(hour).padStart(2, '0')}`;
    const idx = data.hourly.time.findIndex(t => t && t.startsWith(prefix));
    return idx >= 0 && data.hourly.cloud_cover[idx] != null ? Math.round(data.hourly.cloud_cover[idx]) : -1;
  };

  const todayRiseEval = evaluateWindowEventWeb(
    true, todayMoon.riseTotalMins, todayMoon.riseTimeStr,
    todaySun.sunsetTotalMins, fmtMins(todaySun.sunsetTotalMins),
    windowCfg.sunsetBeforeMins, windowCfg.sunsetAfterMins,
    todayMoon.riseTotalMins >= 0 ? findHourlyCloud(todayStr, todayMoon.riseHour) : -1
  );
  const todaySetEval = evaluateWindowEventWeb(
    false, todayMoon.setTotalMins, todayMoon.setTimeStr,
    todaySun.sunriseTotalMins, fmtMins(todaySun.sunriseTotalMins),
    windowCfg.sunriseBeforeMins, windowCfg.sunriseAfterMins,
    todayMoon.setTotalMins >= 0 ? findHourlyCloud(todayStr, todayMoon.setHour) : -1
  );

  const riseEval = isToday ? todayRiseEval : evaluateWindowEventWeb(
    true, selMoon.riseTotalMins, selMoon.riseTimeStr,
    selSun.sunsetTotalMins, fmtMins(selSun.sunsetTotalMins),
    windowCfg.sunsetBeforeMins, windowCfg.sunsetAfterMins,
    selMoon.riseTotalMins >= 0 ? findHourlyCloud(selectedDateStr, selMoon.riseHour) : -1
  );
  const setEval = isToday ? todaySetEval : evaluateWindowEventWeb(
    false, selMoon.setTotalMins, selMoon.setTimeStr,
    selSun.sunriseTotalMins, fmtMins(selSun.sunriseTotalMins),
    windowCfg.sunriseBeforeMins, windowCfg.sunriseAfterMins,
    selMoon.setTotalMins >= 0 ? findHourlyCloud(selectedDateStr, selMoon.setHour) : -1
  );

  const nextOptimal = findNextOptimalWindowWeb(todayStr, nowMinsToday, currentLat, currentLon, windowCfg);

  const inWin = todayRiseEval.isInside || todaySetEval.isInside;
  if (previewEl) {
    previewEl.classList.toggle('in-window', inWin);
    previewEl.textContent = inWin
      ? tr('📷 En ventana', '📷 In window')
      : (nextOptimal && nextOptimal.daysAhead === 1 ? tr('📷 Mañana', '📷 Tomorrow') : `${illumNow}% · ${nowAzLabel}`);
  }
  const moonTileEl = document.getElementById('tileMoon');
  if (moonTileEl) {
    moonTileEl.classList.toggle('tile-status-ok', inWin);
    moonTileEl.classList.toggle('tile-moon', !inWin);
  }

  const fmtDateShort = (dStr) => {
    const { year, month, day } = parseYmd(dStr);
    const dt = new Date(Date.UTC(year, month - 1, day, 12, 0, 0));
    const s = dt.toLocaleDateString(getWebLocale(), { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' });
    return s.charAt(0).toUpperCase() + s.slice(1);
  };
  const selDateDisplay = isToday
    ? `${tr('Hoy', 'Today')} · ${fmtDateShort(selectedDateStr)}`
    : (selectedDateStr === addDaysYmd(todayStr, 1)
      ? `${tr('Mañana', 'Tomorrow')} · ${fmtDateShort(selectedDateStr)}`
      : fmtDateShort(selectedDateStr));

  const avail = [riseEval, setEval].filter(e => e.isAvailable);
  avail.sort((a, b) => a.distanceOutsideMins - b.distanceOutsideMins);
  const closest = avail[0] || null;

  let bannerClass = '';
  let bannerClickAttr = '';
  let bannerRowsHtml = '';
  if (closest && closest.isInside) {
    bannerClass = 'status-good';
    const cdBit = (isToday && nextOptimal && nextOptimal.daysAhead === 0 && nextOptimal.minutesUntilEvent > 0)
      ? ` · ${tr('En', 'In')} ${fmtDurationWeb(nextOptimal.minutesUntilEvent)}` : '';
    const evIcon = closest.isRise ? tr('🌇 Salida lunar', '🌇 Moonrise') : tr('🌅 Puesta lunar', '🌅 Moonset');
    const sunName = closest.isRise ? tr('atardecer', 'sunset') : tr('amanecer', 'sunrise');
    let cloudRow = '';
    if (closest.cloudCover >= 0 && closest.cloudCover <= 34) cloudRow = `<div class="moon-verdict-sub">☀️ ${closest.cloudCover}% ${tr('nubes (cielo despejado)', 'clouds (clear sky)')}</div>`;
    else if (closest.cloudCover >= 35 && closest.cloudCover <= 64) cloudRow = `<div class="moon-verdict-sub">⛅ ${closest.cloudCover}% ${tr('nubes (aprovechable)', 'clouds (partly cloudy)')}</div>`;
    else if (closest.cloudCover >= 65) cloudRow = `<div class="moon-verdict-sub">☁️ ${closest.cloudCover}% ${tr('nubes (muy nuboso)', 'clouds (mostly cloudy)')}</div>`;
    const winHead = isToday
      ? tr('✅ ¡En ventana hoy!', '✅ In photo window today!')
      : tr(`✅ ¡En ventana (${fmtDateShort(selectedDateStr)})!`, `✅ In window (${fmtDateShort(selectedDateStr)})!`);
    bannerRowsHtml = `
      <div class="moon-verdict-title">${winHead}${cdBit}</div>
      <div class="moon-verdict-row">${evIcon} ${closest.moonTimeStr} (${fmtSignedOffsetWeb(closest.diffMins)} vs ${sunName})</div>
      ${cloudRow}`;
  } else {
    if (closest && closest.distanceOutsideMins <= 90) bannerClass = 'status-close';
    if (nextOptimal) {
      let whenHeadline = tr(`📅 Próxima ventana: En ${nextOptimal.daysAhead} días`, `📅 Next window: In ${nextOptimal.daysAhead} days`);
      if (nextOptimal.daysAhead === 0) whenHeadline = tr('📅 Próxima ventana: Hoy', '📅 Next window: Today');
      else if (nextOptimal.daysAhead === 1) whenHeadline = tr('📅 Próxima ventana: Mañana', '📅 Next window: Tomorrow');

      const dateStr = fmtDateShort(nextOptimal.dateStr);
      const evIcon = nextOptimal.isRise ? tr('🌇 Salida', '🌇 Rise') : tr('🌅 Puesta', '🌅 Set');
      const sunName = nextOptimal.isRise ? tr('atardecer', 'sunset') : tr('amanecer', 'sunrise');
      const jumpHtml = nextOptimal.dateStr !== selectedDateStr
        ? `<div class="moon-verdict-jump">${tr('🧭 Toca aquí para simular la brújula ese día →', '🧭 Tap here to preview compass for that day →')}</div>`
        : '';
      if (nextOptimal.dateStr !== selectedDateStr) {
        bannerClass += ' clickable';
        bannerClickAttr = `onclick="setMoonSelectedDate('${nextOptimal.dateStr}')"`;
      }

      bannerRowsHtml = `
        <div class="moon-verdict-title">${whenHeadline}</div>
        <div class="moon-verdict-row">📆 ${dateStr} &nbsp;·&nbsp; ${nextOptimal.phaseEmoji} ${nextOptimal.illumination}%</div>
        <div class="moon-verdict-sub">${evIcon} ${nextOptimal.moonTimeStr} (${fmtSignedOffsetWeb(nextOptimal.diffMins)} vs ${sunName})</div>
        ${jumpHtml}`;
    } else {
      bannerRowsHtml = `
        <div class="moon-verdict-title">${tr('📅 Sin ventana en los próximos 30 días', '📅 No window in the next 30 days')}</div>
        <div class="moon-verdict-sub">${tr('Puedes ampliar el margen en ⚙️ Ajustes.', 'You can widen the margin in ⚙️ Settings.')}</div>`;
    }
  }

  const nightEval = evaluateNightSkyWeb(selectedDateStr, currentLat, currentLon, data);
  const nightTitle = isToday
    ? tr('🌌 Cielo nocturno / Estrellas', '🌌 Night Sky / Stargazing')
    : tr(`🌌 Estrellas (${fmtDateShort(selectedDateStr)})`, `🌌 Stargazing (${fmtDateShort(selectedDateStr)})`);
  const nightCloudTxt = nightEval.avgCloud !== null
    ? tr(`☁️ Nubes noche: ${nightEval.avgCloud}%`, `☁️ Night clouds: ${nightEval.avgCloud}%`)
    : tr('☁️ Nubes: >7 días', '☁️ Clouds: >7 days');
  const nightMoonTxt = tr(`🌙 Luna: ${nightEval.moonIllum}%`, `🌙 Moon: ${nightEval.moonIllum}%`);

  const marginLbl = `${tr('Margen', 'Margin')}: 🌅-${fmtHoursCompactWeb(windowCfg.sunriseBeforeMins)}/+${fmtHoursCompactWeb(windowCfg.sunriseAfterMins)} · 🌇-${fmtHoursCompactWeb(windowCfg.sunsetBeforeMins)}/+${fmtHoursCompactWeb(windowCfg.sunsetAfterMins)}`;

  const fsBadge = document.getElementById('moonFsBadge');
  if (fsBadge && previewEl) {
    fsBadge.textContent = previewEl.textContent;
    fsBadge.classList.toggle('in-window', previewEl.classList.contains('in-window'));
  }

  window._moonCompassMeta = {
    nowAz: arcData.nowAz,
    nowAlt: arcData.nowAlt,
    nowAzLabel: selAzLabel,
    riseAz: arcData.riseEvent ? arcData.riseEvent.az : null,
    riseTime: arcData.riseEvent ? arcData.riseEvent.timeLabel : '',
    isDark
  };

  const selPhase = classifyMoonPhaseFull(selIllum, selPhaseAngle);
  const todayBtnHtml = !isToday
    ? `<button type="button" class="moon-date-today-btn" onclick="setMoonSelectedDate('${todayStr}')">${tr('Hoy', 'Today')}</button>`
    : '';

  container.innerHTML = `
    <button type="button" class="moon-top-planner-btn" onclick="openMoonPhotoPlanner('${selectedDateStr}', ${(arcData.nowAz ?? 0).toFixed(1)}, ${(arcData.nowAlt ?? 0).toFixed(1)})">
      ${tr('🗺️ Planificador', '🗺️ Planner')}
    </button>

    <div class="moon-box">
      <div class="moon-date-bar">
        <button type="button" class="moon-date-nav-btn" onclick="shiftMoonSelectedDate(-1)" aria-label="Previous day">◀</button>
        <label class="moon-date-picker-wrap ${isToday ? '' : 'simulated'}">
          <span>📅 ${selDateDisplay}</span>
          <input type="date" class="moon-date-native-input" value="${selectedDateStr}" onchange="if(this.value) setMoonSelectedDate(this.value)">
        </label>
        <button type="button" class="moon-date-nav-btn" onclick="shiftMoonSelectedDate(1)" aria-label="Next day">▶</button>
        ${todayBtnHtml}
      </div>

      <div class="moon-arc-header">
        <div>
          <div class="moon-section-title moon-elev-title" style="margin-bottom:0;">${tr('📈 Elevación', '📈 Elevation')}</div>
          <div style="font-size:0.74rem; color:#718096;">${selPhase.emoji} ${selIllum}%</div>
        </div>
        <div class="moon-disc-mini">${buildMoonDiscSvg(selIllum, selPhaseAngle, currentLat < 0, isDark)}</div>
      </div>
      ${buildMoonArcSvg(arcData, selPhaseAngle, currentLat < 0, isDark)}
      <div class="moon-compass-divider"></div>
      <div class="moon-compass-wrap" onclick="requestWebMoonCompassFromGesture()">
        <div class="moon-compass-aim-pill state-live" id="moonCompassAimPill">${tr('🧭 Activando brújula en vivo...', '🧭 Activating live compass...')}</div>
        ${buildMoonCompassSvg(arcData, selIllum, selPhaseAngle, currentLat < 0, isDark, sunAz, showSun)}
        <div class="moon-compass-actions">
          <button type="button" class="moon-sun-toggle-btn ${showSun ? 'active' : ''}" onclick="event.stopPropagation(); toggleMoonCompassSun();">${showSun ? tr('☀️ Sol: Sí', '☀️ Sun: On') : tr('☀️ Sol: No', '☀️ Sun: Off')}</button>
          <button type="button" class="moon-compass-cal-btn" onclick="event.stopPropagation(); openCompassCalibrateModal();">${tr('♾️ Calibrar brújula', '♾️ Calibrate compass')}</button>
        </div>
      </div>
    </div>

    <div class="moon-box">
      <div class="moon-photo-header">
        <span class="moon-section-title" style="margin-bottom:0;">${tr('📷 Ventana Foto Luna', '📷 Moon Photo Window')}</span>
        <span class="moon-photo-margin-lbl">${marginLbl}</span>
      </div>
      <div class="moon-verdict-banner ${bannerClass}" ${bannerClickAttr} style="margin-bottom:0;">
        ${bannerRowsHtml}
      </div>
    </div>

    <div class="moon-box" style="margin-bottom:0;">
      <div class="moon-night-header">
        <span class="moon-section-title" style="margin-bottom:0;">${nightTitle}</span>
        <span class="moon-night-badge lvl-${nightEval.level}">${nightEval.badge}</span>
      </div>
      <div class="moon-night-card lvl-${nightEval.level}">
        <div class="moon-night-headline">${nightEval.headline}</div>
        <div class="moon-night-metrics">${nightCloudTxt} &nbsp;·&nbsp; ${nightMoonTxt}</div>
        <div class="moon-night-advice">${nightEval.advice}</div>
      </div>
    </div>`;

  ensureWebMoonCompassAutoStart();
}

function openMoonFullscreen() {
  const overlay = document.getElementById('modalMoonFullscreen');
  const slot = document.getElementById('moonFullscreenSlot');
  const content = document.getElementById('moonCardContent');
  const previewEl = document.getElementById('moonHeaderPreview');
  const fsBadge = document.getElementById('moonFsBadge');
  if (!overlay || !slot || !content) return;

  if (fsBadge && previewEl) {
    fsBadge.textContent = previewEl.textContent;
    fsBadge.classList.toggle('in-window', previewEl.classList.contains('in-window'));
  }
  slot.appendChild(content);
  overlay.style.display = 'flex';
  document.body.style.overflow = 'hidden';
  ensureWebMoonCompassAutoStart();
}

function closeMoonFullscreen() {
  const overlay = document.getElementById('modalMoonFullscreen');
  const moonBody = document.getElementById('moonBody');
  const content = document.getElementById('moonCardContent');
  if (moonBody && content) {
    moonBody.appendChild(content);
  }
  if (overlay) {
    overlay.style.display = 'none';
  }
  document.body.style.overflow = '';
}

function openCompassCalibrateModal() {
  openModal('modalCompassCalibrate');
}

const webMoonCompassState = {
  listening: false,
  hasReading: false,
  needsPermissionGesture: false,
  sensorUnsupported: false,
  smoothedHeading: 0,
  lastPillUpdateMs: 0,
  fallbackTimer: null,
  handlerAbs: null,
  handlerStd: null
};

function angularDistanceDegWeb(a, b) {
  return Math.abs((((a - b + 540) % 360) + 360) % 360 - 180);
}

function syncWebMoonCompassUI() {
  const pill = document.getElementById('moonCompassAimPill');
  const sightG = document.getElementById('moonCompassSightGroup');
  const dialG = document.getElementById('moonCompassDialGroup');
  const meta = window._moonCompassMeta;

  if (webMoonCompassState.sensorUnsupported) {
    if (sightG) sightG.style.display = 'none';
    if (pill) {
      pill.className = 'moon-compass-aim-pill';
      pill.textContent = tr('🧭 Sin sensor magnético en este dispositivo (Norte arriba)', '🧭 No magnetic sensor on this device (North up)');
    }
    return;
  }

  if (webMoonCompassState.needsPermissionGesture && !webMoonCompassState.hasReading) {
    if (sightG) sightG.style.display = 'none';
    if (pill) {
      pill.className = 'moon-compass-aim-pill state-live';
      pill.textContent = tr('🧭 Toca la brújula para activar el sensor en vivo', '🧭 Tap the compass to enable live sensor');
    }
    return;
  }

  if (!webMoonCompassState.hasReading) {
    if (pill) {
      pill.className = 'moon-compass-aim-pill state-live';
      pill.textContent = tr('🧭 Calibrando brújula... mueve suavemente el móvil', '🧭 Calibrating compass... gently move device');
    }
    return;
  }

  const h = webMoonCompassState.smoothedHeading;
  const cx = dialG ? Number(dialG.dataset.cx || 140) : 140;
  const cy = dialG ? Number(dialG.dataset.cy || 132) : 132;
  if (dialG) {
    dialG.setAttribute('transform', `rotate(${(-h).toFixed(1)} ${cx} ${cy})`);
    dialG.querySelectorAll('.mc-upright').forEach(el => {
      el.setAttribute('transform', `rotate(${h.toFixed(1)} ${el.dataset.x} ${el.dataset.y})`);
    });
  }
  if (sightG) sightG.style.display = '';

  const nowMs = Date.now();
  if (nowMs - webMoonCompassState.lastPillUpdateMs < 90 && pill && pill.dataset.hasInit === '1') {
    return;
  }
  webMoonCompassState.lastPillUpdateMs = nowMs;
  if (pill) pill.dataset.hasInit = '1';

  const hInt = ((Math.round(h) % 360) + 360) % 360;
  const hLabel = azimuthToCardinal(hInt);
  const alignedRise = meta && meta.riseAz !== null && angularDistanceDegWeb(h, meta.riseAz) <= 8;
  const alignedMoon = meta && meta.nowAlt >= 0 && angularDistanceDegWeb(h, meta.nowAz) <= 8;

  const isDark = meta ? meta.isDark : isAppDarkTheme();
  const sightCol = alignedRise
    ? (isDark ? '#34D399' : '#059669')
    : (alignedMoon ? (isDark ? '#FBBF24' : '#D97706') : (isDark ? '#60A5FA' : '#2B6CB0'));
  const sightLine = document.getElementById('moonCompassSightLine');
  const sightArrow = document.getElementById('moonCompassSightArrow');
  if (sightLine) sightLine.setAttribute('stroke', sightCol);
  if (sightArrow) sightArrow.setAttribute('fill', sightCol);

  if (pill) {
    if (alignedRise) {
      const rInt = ((Math.round(meta.riseAz) % 360) + 360) % 360;
      pill.className = 'moon-compass-aim-pill state-rise';
      pill.textContent = tr(
        `🎯 ¡Apuntas a la salida lunar! (${azimuthToCardinal(rInt)} · ${meta.riseTime})`,
        `🎯 Aiming at moonrise! (${azimuthToCardinal(rInt)} · ${meta.riseTime})`
      );
    } else if (alignedMoon) {
      pill.className = 'moon-compass-aim-pill state-moon';
      pill.textContent = tr(
        `🎯 ¡Apuntas a la Luna! (${meta.nowAzLabel})`,
        `🎯 Aiming at the Moon! (${meta.nowAzLabel})`
      );
    } else if (meta && meta.riseAz !== null) {
      pill.className = 'moon-compass-aim-pill state-live';
      pill.textContent = tr(
        `📱 Apuntas: ${hLabel} · Gira hacia ↗ Salida (${meta.riseTime})`,
        `📱 Aiming: ${hLabel} · Turn toward ↗ Rise (${meta.riseTime})`
      );
    } else {
      pill.className = 'moon-compass-aim-pill state-live';
      pill.textContent = tr(`📱 Apuntas: ${hLabel}`, `📱 Aiming: ${hLabel}`);
    }
  }
}

function handleWebCompassEvent(ev, isAbsoluteSource) {
  let heading = null;
  if (typeof ev.webkitCompassHeading === 'number' && !Number.isNaN(ev.webkitCompassHeading)) {
    heading = ev.webkitCompassHeading;
  } else if (typeof ev.alpha === 'number' && !Number.isNaN(ev.alpha) && (isAbsoluteSource || ev.absolute === true)) {
    const screenAngle = (screen.orientation && typeof screen.orientation.angle === 'number')
      ? screen.orientation.angle
      : (typeof window.orientation === 'number' ? window.orientation : 0);
    heading = (360 - ev.alpha + screenAngle) % 360;
  }
  if (heading === null) return;
  heading = ((heading % 360) + 360) % 360;

  webMoonCompassState.sensorUnsupported = false;
  webMoonCompassState.needsPermissionGesture = false;
  if (webMoonCompassState.fallbackTimer) {
    clearTimeout(webMoonCompassState.fallbackTimer);
    webMoonCompassState.fallbackTimer = null;
  }

  if (!webMoonCompassState.hasReading) {
    webMoonCompassState.smoothedHeading = heading;
    webMoonCompassState.hasReading = true;
  } else {
    const diff = ((((heading - webMoonCompassState.smoothedHeading) + 540) % 360) + 360) % 360 - 180;
    if (Math.abs(diff) < 0.25) return;
    webMoonCompassState.smoothedHeading = (webMoonCompassState.smoothedHeading + diff * 0.24 + 360) % 360;
  }
  syncWebMoonCompassUI();
}

function attachWebCompassListeners() {
  if (webMoonCompassState.listening) {
    syncWebMoonCompassUI();
    return;
  }
  webMoonCompassState.listening = true;
  webMoonCompassState.handlerAbs = (e) => handleWebCompassEvent(e, true);
  webMoonCompassState.handlerStd = (e) => handleWebCompassEvent(e, false);
  window.addEventListener('deviceorientationabsolute', webMoonCompassState.handlerAbs, true);
  window.addEventListener('deviceorientation', webMoonCompassState.handlerStd, true);
  syncWebMoonCompassUI();

  if (webMoonCompassState.fallbackTimer) clearTimeout(webMoonCompassState.fallbackTimer);
  webMoonCompassState.fallbackTimer = setTimeout(() => {
    if (!webMoonCompassState.hasReading) {
      webMoonCompassState.sensorUnsupported = true;
      syncWebMoonCompassUI();
    }
  }, 2200);
}

function ensureWebMoonCompassAutoStart() {
  if (typeof window.DeviceOrientationEvent === 'undefined') {
    webMoonCompassState.sensorUnsupported = true;
    syncWebMoonCompassUI();
    return;
  }
  if (typeof DeviceOrientationEvent.requestPermission === 'function' && !webMoonCompassState.listening) {
    webMoonCompassState.needsPermissionGesture = true;
    syncWebMoonCompassUI();
    return;
  }
  attachWebCompassListeners();
}

async function requestWebMoonCompassFromGesture() {
  if (webMoonCompassState.listening) return;
  if (typeof DeviceOrientationEvent !== 'undefined' && typeof DeviceOrientationEvent.requestPermission === 'function') {
    try {
      const res = await DeviceOrientationEvent.requestPermission();
      if (res === 'granted') {
        webMoonCompassState.needsPermissionGesture = false;
        attachWebCompassListeners();
      }
    } catch (_e) {}
  } else {
    ensureWebMoonCompassAutoStart();
  }
}

function buildMoonCompassSvg(arc, illuminationPct, phaseAngleDeg, isSouthern, isDark, sunAz, showSun) {
  const W = 280, H = 250;
  const cx = W / 2;
  const cy = H / 2 + 7;
  const R = 82;

  const dialInner = isDark ? '#1B2A4A' : '#FFFFFF';
  const dialOuter = isDark ? '#0B1326' : '#EBF4FF';
  const ringCol = isDark ? '#475569' : '#94A3B8';
  const innerRingCol = isDark ? 'rgba(148,163,184,0.28)' : 'rgba(100,116,139,0.34)';
  const northRed = isDark ? '#F87171' : '#DC2626';
  const primaryTxt = isDark ? '#F1F5F9' : '#1A202C';
  const mutedTxt = isDark ? '#94A3B8' : '#718096';
  const accentBlue = isDark ? '#60A5FA' : '#2B6CB0';
  const riseCol = isDark ? '#34D399' : '#059669';
  const riseBg = isDark ? 'rgba(6,78,59,0.9)' : 'rgba(236,253,245,0.94)';
  const setCol = isDark ? '#F87171' : '#DC2626';

  let ticksHtml = '';
  for (let deg = 0; deg < 360; deg += 15) {
    const rad = ((deg - 90) * Math.PI) / 180;
    const isMajor = deg % 90 === 0;
    const isInter = deg % 45 === 0;
    const len = isMajor ? 7 : (isInter ? 5 : 3);
    const sw = isMajor ? 1.6 : 1.0;
    const col = deg === 0 ? northRed : (isDark ? 'rgba(148,163,184,0.52)' : 'rgba(100,116,139,0.58)');
    const x1 = cx + (R - len) * Math.cos(rad);
    const y1 = cy + (R - len) * Math.sin(rad);
    const x2 = cx + R * Math.cos(rad);
    const y2 = cy + R * Math.sin(rad);
    ticksHtml += `<line x1="${x1.toFixed(1)}" y1="${y1.toFixed(1)}" x2="${x2.toFixed(1)}" y2="${y2.toFixed(1)}" stroke="${col}" stroke-width="${sw}" stroke-linecap="round"/>`;
  }

  let interHtml = '';
  const interR = R + 13.5;
  const interPairs = isWebEnglish()
    ? [[45, 'NE'], [135, 'SE'], [225, 'SW'], [315, 'NW']]
    : [[45, 'NE'], [135, 'SE'], [225, 'SO'], [315, 'NO']];
  for (const [deg, lbl] of interPairs) {
    const rad = ((deg - 90) * Math.PI) / 180;
    const ix = (cx + interR * Math.cos(rad)).toFixed(1);
    const iy = (cy + interR * Math.sin(rad)).toFixed(1);
    interHtml += `<text class="mc-upright" data-x="${ix}" data-y="${iy}" x="${ix}" y="${iy}" text-anchor="middle" dominant-baseline="central" font-size="9.5" font-weight="700" fill="${mutedTxt}">${lbl}</text>`;
  }

  let sunHtml = '';
  if (showSun && sunAz) {
    if (sunAz.sunriseAzDeg != null) {
      const srCol = isDark ? '#FBBF24' : '#D97706';
      const srBg = isDark ? 'rgba(120,53,15,0.88)' : 'rgba(254,243,199,0.92)';
      const rad = ((sunAz.sunriseAzDeg - 90) * Math.PI) / 180;
      const sx = cx + R * Math.cos(rad);
      const sy = cy + R * Math.sin(rad);
      const lx = (cx + R * 0.56 * Math.cos(rad)).toFixed(1);
      const ly = (cy + R * 0.56 * Math.sin(rad)).toFixed(1);
      sunHtml += `
        <line x1="${cx}" y1="${cy}" x2="${sx.toFixed(1)}" y2="${sy.toFixed(1)}" stroke="${isDark ? 'rgba(251,191,36,0.48)' : 'rgba(217,119,6,0.48)'}" stroke-width="1.5" stroke-dasharray="3.5 3.5"/>
        <circle cx="${sx.toFixed(1)}" cy="${sy.toFixed(1)}" r="4.4" fill="${srCol}"/>
        <g class="mc-upright" data-x="${lx}" data-y="${ly}">
          <rect x="${(Number(lx) - 24).toFixed(1)}" y="${(Number(ly) - 7.5).toFixed(1)}" width="48" height="15" rx="7" fill="${srBg}"/>
          <text x="${lx}" y="${ly}" text-anchor="middle" dominant-baseline="central" font-size="9" font-weight="800" fill="${srCol}">🌅 ${sunAz.sunriseTimeStr}</text>
        </g>`;
    }
    if (sunAz.sunsetAzDeg != null) {
      const ssCol = isDark ? '#FB923C' : '#EA580C';
      const ssBg = isDark ? 'rgba(124,45,18,0.88)' : 'rgba(255,237,213,0.92)';
      const rad = ((sunAz.sunsetAzDeg - 90) * Math.PI) / 180;
      const sx = cx + R * Math.cos(rad);
      const sy = cy + R * Math.sin(rad);
      const lx = (cx + R * 0.56 * Math.cos(rad)).toFixed(1);
      const ly = (cy + R * 0.56 * Math.sin(rad)).toFixed(1);
      sunHtml += `
        <line x1="${cx}" y1="${cy}" x2="${sx.toFixed(1)}" y2="${sy.toFixed(1)}" stroke="${isDark ? 'rgba(251,146,60,0.48)' : 'rgba(234,88,12,0.48)'}" stroke-width="1.5" stroke-dasharray="3.5 3.5"/>
        <circle cx="${sx.toFixed(1)}" cy="${sy.toFixed(1)}" r="4.4" fill="${ssCol}"/>
        <g class="mc-upright" data-x="${lx}" data-y="${ly}">
          <rect x="${(Number(lx) - 24).toFixed(1)}" y="${(Number(ly) - 7.5).toFixed(1)}" width="48" height="15" rx="7" fill="${ssBg}"/>
          <text x="${lx}" y="${ly}" text-anchor="middle" dominant-baseline="central" font-size="9" font-weight="800" fill="${ssCol}">🌇 ${sunAz.sunsetTimeStr}</text>
        </g>`;
    }
  }

  let riseHtml = '';
  if (arc.riseEvent) {
    const rRad = ((arc.riseEvent.az - 90) * Math.PI) / 180;
    const rx = cx + R * Math.cos(rRad);
    const ry = cy + R * Math.sin(rRad);
    const lx = (cx + R * 0.72 * Math.cos(rRad)).toFixed(1);
    const ly = (cy + R * 0.72 * Math.sin(rRad)).toFixed(1);
    const riseLbl = tr('↗ Salida', '↗ Rise');
    riseHtml = `
      <line x1="${cx}" y1="${cy}" x2="${rx.toFixed(1)}" y2="${ry.toFixed(1)}" stroke="${riseCol}" stroke-width="2.2" stroke-dasharray="5 3.5" stroke-linecap="round"/>
      <circle cx="${rx.toFixed(1)}" cy="${ry.toFixed(1)}" r="8" fill="${isDark ? 'rgba(52,211,153,0.28)' : 'rgba(5,150,105,0.24)'}"/>
      <circle cx="${rx.toFixed(1)}" cy="${ry.toFixed(1)}" r="4.8" fill="${riseCol}"/>
      <g class="mc-upright" data-x="${lx}" data-y="${ly}">
        <rect x="${(Number(lx) - 27).toFixed(1)}" y="${(Number(ly) - 8.5).toFixed(1)}" width="54" height="17" rx="8" fill="${riseBg}"/>
        <text x="${lx}" y="${ly}" text-anchor="middle" dominant-baseline="central" font-size="10" font-weight="800" fill="${riseCol}">${riseLbl}</text>
      </g>`;
  }

  let setHtml = '';
  if (arc.setEvent) {
    const sRad = ((arc.setEvent.az - 90) * Math.PI) / 180;
    const sx = cx + R * Math.cos(sRad);
    const sy = cy + R * Math.sin(sRad);
    setHtml = `
      <line x1="${cx}" y1="${cy}" x2="${sx.toFixed(1)}" y2="${sy.toFixed(1)}" stroke="${isDark ? 'rgba(248,113,113,0.48)' : 'rgba(220,38,38,0.48)'}" stroke-width="1.3" stroke-dasharray="3.5 4"/>
      <circle cx="${sx.toFixed(1)}" cy="${sy.toFixed(1)}" r="4.2" fill="${setCol}"/>`;
  }

  const aboveHorizon = arc.nowAlt >= 0;
  const azRad = ((arc.nowAz - 90) * Math.PI) / 180;
  const clampedAlt = Math.max(0, Math.min(90, arc.nowAlt));
  const orbitFrac = aboveHorizon ? (0.80 - 0.48 * (clampedAlt / 90)) : 0.84;
  const moonX = cx + R * orbitFrac * Math.cos(azRad);
  const moonY = cy + R * orbitFrac * Math.sin(azRad);
  const rimX = cx + R * Math.cos(azRad);
  const rimY = cy + R * Math.sin(azRad);

  const rayCol = aboveHorizon ? (isDark ? '#FBBF24' : '#D97706') : (isDark ? '#94A3B8' : '#64748B');
  const rayExtCol = aboveHorizon
    ? (isDark ? 'rgba(251,191,36,0.58)' : 'rgba(217,119,6,0.58)')
    : (isDark ? 'rgba(148,163,184,0.48)' : 'rgba(100,116,139,0.52)');
  const haloCol = aboveHorizon
    ? (isDark ? 'rgba(253,224,71,0.28)' : 'rgba(245,158,11,0.26)')
    : 'rgba(148,163,184,0.22)';

  const moonR = 15.5;
  const litPts = illuminationPct > 0
    ? buildMoonLitPolygonPoints(moonX, moonY, moonR, phaseAngleDeg, isSouthern)
    : '';
  const litHtml = illuminationPct > 0 ? `
    <g clip-path="url(#compassMoonClip)">
      <polygon points="${litPts}" fill="url(#compassMoonLitGrad)"/>
      <g clip-path="url(#compassMoonLitClip)">
        <circle cx="${(moonX - moonR * 0.24).toFixed(1)}" cy="${(moonY - moonR * 0.14).toFixed(1)}" r="${(moonR * 0.26).toFixed(1)}" fill="rgba(100,116,139,0.18)"/>
        <circle cx="${(moonX + moonR * 0.22).toFixed(1)}" cy="${(moonY - moonR * 0.18).toFixed(1)}" r="${(moonR * 0.20).toFixed(1)}" fill="rgba(100,116,139,0.16)"/>
        <circle cx="${(moonX + moonR * 0.10).toFixed(1)}" cy="${(moonY + moonR * 0.12).toFixed(1)}" r="${(moonR * 0.17).toFixed(1)}" fill="rgba(100,116,139,0.14)"/>
      </g>
    </g>` : '';

  const northTri = `${cx},${(cy - R - 6.5).toFixed(1)} ${(cx - 4.8).toFixed(1)},${(cy - R + 2).toFixed(1)} ${(cx + 4.8).toFixed(1)},${(cy - R + 2).toFixed(1)}`;
  const tipY = cy - R - 30;
  const sightTri = `${cx},${tipY.toFixed(1)} ${(cx - 6).toFixed(1)},${(tipY + 9).toFixed(1)} ${(cx + 6).toFixed(1)},${(tipY + 9).toFixed(1)}`;
  const cardR = R + 15;
  const westChar = isWebEnglish() ? 'W' : 'O';

  return `
    <svg class="moon-compass-svg" viewBox="0 0 ${W} ${H}">
      <defs>
        <radialGradient id="compassDialGrad" cx="50%" cy="50%" r="50%">
          <stop offset="0%" stop-color="${dialInner}"/>
          <stop offset="100%" stop-color="${dialOuter}"/>
        </radialGradient>
        <radialGradient id="compassMoonLitGrad" cx="40%" cy="40%" r="65%">
          <stop offset="0%" stop-color="#FFFDF5"/>
          <stop offset="58%" stop-color="#FEF3C7"/>
          <stop offset="100%" stop-color="#E5D5A3"/>
        </radialGradient>
        <clipPath id="compassMoonClip"><circle cx="${moonX.toFixed(1)}" cy="${moonY.toFixed(1)}" r="${moonR}"/></clipPath>
        <clipPath id="compassMoonLitClip"><polygon points="${litPts}"/></clipPath>
      </defs>

      <circle cx="${cx}" cy="${cy}" r="${R}" fill="url(#compassDialGrad)"/>
      <circle cx="${cx}" cy="${cy}" r="${(R * 0.66).toFixed(1)}" fill="none" stroke="${innerRingCol}" stroke-width="0.9" stroke-dasharray="3.5 3.5"/>
      <circle cx="${cx}" cy="${cy}" r="${(R * 0.33).toFixed(1)}" fill="none" stroke="${innerRingCol}" stroke-width="0.9" stroke-dasharray="3.5 3.5"/>
      <circle cx="${cx}" cy="${cy}" r="${R}" fill="none" stroke="${ringCol}" stroke-width="1.5"/>

      <g id="moonCompassDialGroup" data-cx="${cx}" data-cy="${cy}">
        <line x1="${cx}" y1="${cy - R + 4}" x2="${cx}" y2="${cy + R - 4}" stroke="${innerRingCol}" stroke-width="0.9" stroke-dasharray="3.5 3.5"/>
        <line x1="${cx - R + 4}" y1="${cy}" x2="${cx + R - 4}" y2="${cy}" stroke="${innerRingCol}" stroke-width="0.9" stroke-dasharray="3.5 3.5"/>
        ${ticksHtml}
        <polygon points="${northTri}" fill="${northRed}"/>

        <text class="mc-upright" data-x="${cx}" data-y="${(cy - cardR).toFixed(1)}" x="${cx}" y="${(cy - cardR).toFixed(1)}" text-anchor="middle" dominant-baseline="central" font-size="13.5" font-weight="800" fill="${northRed}">N</text>
        <text class="mc-upright" data-x="${cx}" data-y="${(cy + cardR).toFixed(1)}" x="${cx}" y="${(cy + cardR).toFixed(1)}" text-anchor="middle" dominant-baseline="central" font-size="13.5" font-weight="800" fill="${primaryTxt}">S</text>
        <text class="mc-upright" data-x="${(cx + cardR).toFixed(1)}" data-y="${cy}" x="${(cx + cardR).toFixed(1)}" y="${cy}" text-anchor="middle" dominant-baseline="central" font-size="13.5" font-weight="800" fill="${primaryTxt}">E</text>
        <text class="mc-upright" data-x="${(cx - cardR).toFixed(1)}" data-y="${cy}" x="${(cx - cardR).toFixed(1)}" y="${cy}" text-anchor="middle" dominant-baseline="central" font-size="13.5" font-weight="800" fill="${primaryTxt}">${westChar}</text>
        ${interHtml}

        ${sunHtml}
        ${riseHtml}
        ${setHtml}

        <line x1="${moonX.toFixed(1)}" y1="${moonY.toFixed(1)}" x2="${rimX.toFixed(1)}" y2="${rimY.toFixed(1)}" stroke="${rayExtCol}" stroke-width="1.2" stroke-dasharray="3 3"/>
        <line x1="${cx}" y1="${cy}" x2="${moonX.toFixed(1)}" y2="${moonY.toFixed(1)}" stroke="${rayCol}" stroke-width="2.2" stroke-linecap="round"${aboveHorizon ? '' : ' stroke-dasharray="5 4"'}/>

        <g class="mc-upright" data-x="${moonX.toFixed(1)}" data-y="${moonY.toFixed(1)}">
          <circle cx="${moonX.toFixed(1)}" cy="${moonY.toFixed(1)}" r="${(moonR * 1.38).toFixed(1)}" fill="${haloCol}"/>
          <circle cx="${moonX.toFixed(1)}" cy="${moonY.toFixed(1)}" r="${moonR}" fill="#1E293B"/>
          ${litHtml}
          <circle cx="${moonX.toFixed(1)}" cy="${moonY.toFixed(1)}" r="${moonR}" fill="none" stroke="${aboveHorizon ? '#F59E0B' : '#94A3B8'}" stroke-width="1.2"${aboveHorizon ? '' : ' stroke-dasharray="3 2.5"'}/>
        </g>
      </g>

      <g id="moonCompassSightGroup" style="display:none;">
        <line id="moonCompassSightLine" x1="${cx}" y1="${cy - 5}" x2="${cx}" y2="${(cy - R - 20).toFixed(1)}" stroke="${accentBlue}" stroke-width="1.4" stroke-dasharray="3 3" opacity="0.65"/>
        <polygon id="moonCompassSightArrow" points="${sightTri}" fill="${accentBlue}"/>
      </g>

      <circle cx="${cx}" cy="${cy}" r="3.8" fill="${accentBlue}"/>
      <circle cx="${cx}" cy="${cy}" r="1.6" fill="${isDark ? '#0F172A' : '#FFFFFF'}"/>
    </svg>`;
}

// =========================================================================
// VISTA COMPARATIVA DE LOCALIDADES FAVORITAS (📊)
// =========================================================================
const _favCompareCache = {};
let _favCompareMode = 'today';
let _favCompareResults = [];

function _wmoCodeToEmojiShort(code) {
  if (code === 0) return '☀️';
  if (code === 1 || code === 2) return '⛅';
  if (code === 3) return '☁️';
  if (code === 45 || code === 48) return '🌫️';
  if ([51, 53, 55, 56, 57].includes(code)) return '🌦️';
  if ([61, 63, 65, 66, 67, 80, 81, 82].includes(code)) return '🌧️';
  if ([71, 73, 75, 77, 85, 86].includes(code)) return '❄️';
  if ([95, 96, 99].includes(code)) return '⛈️';
  return '🌤️';
}

function _getUpcomingSaturdayYmd() {
  const todayStr = getMadridNowParts().dateStr;
  for (let i = 0; i < 7; i++) {
    const dStr = addDaysYmd(todayStr, i);
    const { year, month, day } = parseYmd(dStr);
    const dow = new Date(Date.UTC(year, month - 1, day, 12, 0, 0)).getUTCDay();
    if (dow === 6) return dStr;
  }
  return todayStr;
}

async function _fetchCompareSnapWeb(lat, lon) {
  const key = `${lat.toFixed(3)},${lon.toFixed(3)}`;
  const now = Date.now();
  if (_favCompareCache[key] && (now - _favCompareCache[key].fetchedAtMs) < 10 * 60 * 1000) {
    return _favCompareCache[key];
  }
  try {
    const url = `https://api.open-meteo.com/v1/forecast?latitude=${lat.toFixed(4)}&longitude=${lon.toFixed(4)}&current=temperature_2m,weather_code,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,wind_speed_10m_max&timezone=auto&forecast_days=8`;
    const resp = await fetch(url);
    if (!resp.ok) return null;
    const j = await resp.json();
    const d = j.daily || {};
    const times = d.time || [];
    const days = times.map((iso, i) => ({
      dateIso: iso,
      code: (d.weather_code || [])[i] || 0,
      tMax: Math.round((d.temperature_2m_max || [])[i] || 0),
      tMin: Math.round((d.temperature_2m_min || [])[i] || 0),
      precipMm: Number((d.precipitation_sum || [])[i] || 0),
      precipProb: Math.round((d.precipitation_probability_max || [])[i] || 0),
      windMax: Math.round((d.wind_speed_10m_max || [])[i] || 0)
    }));
    const snap = {
      fetchedAtMs: now,
      curTemp: Math.round(j.current && j.current.temperature_2m != null ? j.current.temperature_2m : (days[0] ? days[0].tMax : 0)),
      curCode: j.current && j.current.weather_code != null ? j.current.weather_code : (days[0] ? days[0].code : 0),
      days
    };
    _favCompareCache[key] = snap;
    return snap;
  } catch (_e) {
    return null;
  }
}

function setFavCompareTab(mode) {
  _favCompareMode = mode;
  const bT = document.getElementById('btnCompareTabToday');
  const bW = document.getElementById('btnCompareTabWeekend');
  if (bT) bT.classList.toggle('active', mode === 'today');
  if (bW) bW.classList.toggle('active', mode === 'weekend');
  renderFavCompareRows();
}

function renderFavCompareRows() {
  const listEl = document.getElementById('favCompareList');
  if (!listEl) return;
  if (!_favCompareResults.length) {
    listEl.innerHTML = `<div style="text-align:center; padding:18px; font-size:0.84rem; color:#718096;">${tr('⏳ Cargando previsión de tus localidades...', '⏳ Loading your locations\' forecasts...')}</div>`;
    return;
  }
  const todayIso = getMadridNowParts().dateStr;
  const satIso = _getUpcomingSaturdayYmd();
  const friIso = addDaysYmd(satIso, -1);
  const sunIso = addDaysYmd(satIso, 1);
  const includeFri = friIso >= todayIso;
  const friLbl = tr('Vie', 'Fri');
  const satLbl = tr('Sáb', 'Sat');
  const sunLbl = tr('Dom', 'Sun');

  listEl.innerHTML = _favCompareResults.map(({ target, snap }) => {
    const isCurrent = currentCity && target.name.toLowerCase().trim() === currentCity.toLowerCase().trim();
    const prefix = target.isGps ? '📍 ' : '★ ';
    const clickFn = target.isGps
      ? `closeModal('modalFavCompare'); triggerGpsLocation(true);`
      : `closeModal('modalFavCompare'); selectTown(${JSON.stringify({ name: target.name, lat: target.lat, lon: target.lon }).replace(/"/g, '&quot;')});`;

    if (!snap) {
      return `<div class="compare-city-card ${isCurrent ? 'current' : ''}" onclick="${clickFn}">
        <div class="compare-city-top"><span class="compare-city-name">${prefix}${escapeHtml(target.name)}</span><span class="compare-city-meta">${tr('Sin datos', 'No data')}</span></div>
      </div>`;
    }

    if (_favCompareMode === 'today') {
      const todayD = snap.days[0];
      const em = _wmoCodeToEmojiShort(snap.curCode);
      const rainStr = todayD && todayD.precipMm >= 0.1
        ? `💧 ${todayD.precipMm.toFixed(1)} mm`
        : '💧 0 mm';
      const meta = todayD ? `⬆️ ${todayD.tMax}° ⬇️ ${todayD.tMin}° &nbsp;·&nbsp; ${rainStr} &nbsp;·&nbsp; 💨 ${todayD.windMax} km/h` : '';
      return `<div class="compare-city-card ${isCurrent ? 'current' : ''}" onclick="${clickFn}">
        <div class="compare-city-top">
          <span class="compare-city-name">${prefix}${escapeHtml(target.name)}</span>
          <span class="compare-city-now">${em} ${snap.curTemp}°</span>
        </div>
        <div class="compare-city-meta">${meta}</div>
      </div>`;
    } else {
      const weekendDays = [];
      if (includeFri) weekendDays.push({ lbl: friLbl, d: snap.days.find(x => x.dateIso === friIso) });
      weekendDays.push({ lbl: satLbl, d: snap.days.find(x => x.dateIso === satIso) });
      weekendDays.push({ lbl: sunLbl, d: snap.days.find(x => x.dateIso === sunIso) });

      const linesHtml = weekendDays.map(({ lbl, d }) => {
        if (!d) {
          return `<div class="compare-weekend-line"><span class="compare-weekend-day">${lbl}</span><span class="compare-city-meta">--</span></div>`;
        }
        const rainStr = d.precipMm >= 0.1
          ? `${d.precipMm.toFixed(1)} mm`
          : '0 mm';
        return `<div class="compare-weekend-line"><span class="compare-weekend-day">${lbl}</span><span class="compare-city-meta">${d.tMax}°/${d.tMin}° · ${rainStr} · ${d.windMax} km/h</span></div>`;
      }).join('');

      return `<div class="compare-city-card ${isCurrent ? 'current' : ''}" onclick="${clickFn}">
        <div class="compare-city-top"><span class="compare-city-name">${prefix}${escapeHtml(target.name)}</span></div>
        <div class="compare-weekend-list">${linesHtml}</div>
      </div>`;
    }
  }).join('');
}

async function openFavCompareModal() {
  const favs = getFavoriteTowns();
  const isAuto = localStorage.getItem('cfg_auto_location') !== 'false';
  const targets = [];
  if (isAuto && currentCity && currentLat !== null && currentLon !== null) {
    targets.push({ name: currentCity, lat: currentLat, lon: currentLon, isGps: true });
  }
  for (const f of favs) {
    if (!targets.some(t => t.name.toLowerCase().trim() === f.name.toLowerCase().trim())) {
      targets.push({ name: f.name, lat: f.lat, lon: f.lon, isGps: false });
    }
  }
  if (!isAuto && currentCity && currentLat !== null && currentLon !== null &&
    !targets.some(t => t.name.toLowerCase().trim() === currentCity.toLowerCase().trim())) {
    targets.unshift({ name: currentCity, lat: currentLat, lon: currentLon, isGps: false });
  }

  _favCompareResults = [];
  setFavCompareTab('today');
  openModal('modalFavCompare');

  const snaps = await Promise.all(targets.map(async t => ({ target: t, snap: await _fetchCompareSnapWeb(t.lat, t.lon) })));
  _favCompareResults = snaps;
  renderFavCompareRows();
}

// =========================================================================
// COMPARTIR PREVISIÓN (📤)
// =========================================================================
function openShareForecastModal() {
  const listEl = document.getElementById('shareOptionsList');
  if (!listEl) return;
  const city = currentCity || 'Medina Sidonia';
  listEl.innerHTML = `
    <button type="button" class="share-option-card" onclick="shareWebForecastType('today')">
      <div class="share-option-title">${tr('☀️ Resumen de hoy', '☀️ Today\'s summary')}</div>
      <div class="share-option-sub">${tr(`Temperatura actual, máx/mín, lluvia, viento y sol en ${escapeHtml(city)}`, `Current temp, high/low, rain, wind & sun in ${escapeHtml(city)}`)}</div>
    </button>
    <button type="button" class="share-option-card" onclick="shareWebForecastType('weekend')">
      <div class="share-option-title">${tr('🗓️ Previsión del fin de semana', '🗓️ Weekend forecast')}</div>
      <div class="share-option-sub">${tr(`Sábado y domingo resumidos para ${escapeHtml(city)}`, `Saturday & Sunday summary for ${escapeHtml(city)}`)}</div>
    </button>
    <button type="button" class="share-option-card" onclick="shareWebForecastType('moon')">
      <div class="share-option-title">${tr('🌙 Ficha Luna y Foto lunar', '🌙 Moon & Lunar Photo')}</div>
      <div class="share-option-sub">${tr('Fase, iluminación, salida/puesta, azimut y ventana fotográfica', 'Phase, illumination, rise/set, azimuth & photo window')}</div>
    </button>`;
  openModal('modalShareForecast');
}

function _buildShareTextWeb(kind) {
  const city = currentCity || 'Medina Sidonia';
  const todayStr = getMadridNowParts().dateStr;
  const fmtD = (dStr) => {
    const { year, month, day } = parseYmd(dStr);
    const dt = new Date(Date.UTC(year, month - 1, day, 12, 0, 0));
    const s = dt.toLocaleDateString(getWebLocale(), { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' });
    return s.charAt(0).toUpperCase() + s.slice(1);
  };

  if (kind === 'moon') {
    const moon = calculateAccurateMoonData(todayStr, currentLat, currentLon);
    const sun = calculateSunTimesStatic(todayStr, currentLat, currentLon);
    const win = getLunarPhotoWindow();
    const { year, month, day } = parseYmd(todayStr);
    const tzOffset = getMadridOffsetHours(year, month, day);
    const dayStartSec = Math.round(Date.UTC(year, month - 1, day, 0, 0, 0) / 1000.0 - tzOffset * 3600.0);
    const rAz = moon.riseTotalMins >= 0 ? ` (${azimuthToCardinal(((Math.round(getMoonAltAz(dayStartSec + moon.riseTotalMins * 60, currentLat, currentLon).az) % 360) + 360) % 360)})` : '';
    const sAz = moon.setTotalMins >= 0 ? ` (${azimuthToCardinal(((Math.round(getMoonAltAz(dayStartSec + moon.setTotalMins * 60, currentLat, currentLon).az) % 360) + 360) % 360)})` : '';
    const good = (moon.riseTotalMins >= 0 && win.isMoonriseGood(moon.riseTotalMins, sun.sunsetTotalMins))
      || (moon.setTotalMins >= 0 && win.isMoonsetGood(moon.setTotalMins, sun.sunriseTotalMins));
    let txt = `🌙 ${tr('Luna en', 'Moon in')} ${city} (${fmtD(todayStr)})\n`;
    txt += `${moon.phaseEmoji} ${moon.phaseName} (${moon.illumination}%)\n`;
    txt += `↗ ${tr('Salida lunar', 'Moonrise')}: ${moon.riseTimeStr}${rAz}\n`;
    txt += `↘ ${tr('Puesta lunar', 'Moonset')}: ${moon.setTimeStr}${sAz}\n`;
    txt += `🌅 ${tr('Amanecer', 'Sunrise')}: ${fmtMins(sun.sunriseTotalMins)} · 🌇 ${tr('Atardecer', 'Sunset')}: ${fmtMins(sun.sunsetTotalMins)}\n`;
    if (good) txt += `📷 ${tr('¡Hoy en ventana óptima para Foto Luna!', 'Today is in an optimal Moon Photo window!')}\n`;
    return txt + '— Minimal Weather Widget';
  }

  const d = lastWeatherData && lastWeatherData.daily ? lastWeatherData.daily : null;
  if (kind === 'weekend') {
    const satIso = _getUpcomingSaturdayYmd();
    const sunIso = addDaysYmd(satIso, 1);
    const lineFor = (iso) => {
      const idx = d && d.time ? d.time.indexOf(iso) : -1;
      if (idx < 0) return `• ${fmtD(iso)}: ${tr('sin datos', 'no data')}`;
      const em = _wmoCodeToEmojiShort((d.weather_code || [])[idx] || 0);
      const tMax = Math.round((d.temperature_2m_max || [])[idx] || 0);
      const tMin = Math.round((d.temperature_2m_min || [])[idx] || 0);
      const pSum = Number((d.precipitation_sum || [])[idx] || 0);
      const pProb = Math.round((d.precipitation_probability_max || [])[idx] || 0);
      const wMax = Math.round((d.wind_speed_10m_max || [])[idx] || 0);
      const rain = (pSum >= 0.1 || pProb >= 20) ? `💧 ${pSum.toFixed(1)} mm (${pProb}%)` : '💧 0 mm';
      return `• ${fmtD(iso)}: ${em} ${tMax}°/${tMin}° · ${rain} · 💨 ${wMax} km/h`;
    };
    return `🗓️ ${tr('Fin de semana en', 'Weekend in')} ${city}\n${lineFor(satIso)}\n${lineFor(sunIso)}\n— Minimal Weather Widget`;
  }

  const cur = lastWeatherData && lastWeatherData.current ? lastWeatherData.current : null;
  const sun = calculateSunTimesStatic(todayStr, currentLat, currentLon);
  const idx0 = d && d.time ? Math.max(0, d.time.indexOf(todayStr)) : 0;
  let txt = `🌤️ ${tr('El tiempo en', 'Weather in')} ${city} (${fmtD(todayStr)})\n`;
  if (cur && cur.temperature_2m != null) {
    txt += `${_wmoCodeToEmojiShort(cur.weather_code || 0)} ${tr('Ahora', 'Now')}: ${Math.round(cur.temperature_2m)}°C\n`;
  }
  if (d && d.temperature_2m_max && d.temperature_2m_max[idx0] != null) {
    txt += `🌡️ ${tr('Máx/Mín', 'High/Low')}: ${Math.round(d.temperature_2m_max[idx0])}° / ${Math.round(d.temperature_2m_min[idx0])}°\n`;
    const pSum = Number((d.precipitation_sum || [])[idx0] || 0);
    const pProb = Math.round((d.precipitation_probability_max || [])[idx0] || 0);
    txt += `💧 ${tr('Lluvia', 'Rain')}: ${(pSum >= 0.1 || pProb >= 20) ? `${pSum.toFixed(1)} mm (${pProb}%)` : tr('Sin lluvia (0 mm)', 'No rain (0 mm)')}\n`;
    const wMax = Math.round((d.wind_speed_10m_max || [])[idx0] || 0);
    if (wMax > 0) txt += `💨 ${tr('Viento máx.', 'Max wind')}: ${wMax} km/h\n`;
    const uvMax = Math.round((d.uv_index_max || [])[idx0] || 0);
    if (uvMax > 0) txt += `☀️ UV máx.: ${uvMax}\n`;
  }
  txt += `🌅 ${fmtMins(sun.sunriseTotalMins)} · 🌇 ${fmtMins(sun.sunsetTotalMins)}\n`;
  return txt + '— Minimal Weather Widget';
}

async function shareWebForecastType(kind) {
  closeModal('modalShareForecast');
  const text = _buildShareTextWeb(kind);
  if (navigator.share) {
    try {
      await navigator.share({ title: `Minimal Weather Widget — ${currentCity || ''}`, text });
      return;
    } catch (err) {
      if (err && err.name === 'AbortError') return;
    }
  }
  try {
    await navigator.clipboard.writeText(text);
    showToast(tr('📋 Previsión copiada al portapapeles', '📋 Forecast copied to clipboard'));
  } catch (_e) {
    window.prompt(tr('Copia la previsión:', 'Copy forecast:'), text);
  }
}

// =========================================================================
// PLANIFICADOR FOTO LUNA EN MAPA (250 m – 2 km, Auto + Zoom 120x + PDF)
// =========================================================================
const MP_DISTANCES = [250, 500, 750, 1000, 1250, 1500, 1750, 2000];
const MP_EARTH_R = 6371000.0;
const MP_MOON_ANG_DEG = 0.52;
const MP_PLANS_LS_KEY = 'lunar_planner_saved_plans_v1';

const mpState = {
  map: null,
  esriSat: null,
  esriLabels: null,
  osmLayer: null,
  isSatellite: true,
  subjectMarker: null,
  hasPhotographer: false,
  photoLat: null,
  photoLon: null,
  photoName: '',
  photoElevM: null,
  photoMarker: null,
  photoSightPolyline: null,
  photoSightLabel: null,
  pendingMarker: null,
  pendingLat: null,
  pendingLon: null,
  pendingLabel: '',
  targetName: '',
  lastSearchResults: [],
  toastTimer: null,
  shootingPolyline: null,
  moonRayPolyline: null,
  moonRayMarker: null,
  pointMarkers: [],
  originLat: 36.4578,
  originLon: -5.9272,
  subjectLat: 36.4578,
  subjectLon: -5.9272,
  moonAz: 90,
  moonAlt: 2,
  moonIllum: 50,
  moonPhaseName: '',
  selectedIdx: 3,
  userPickedPoint: false,
  elevTimer: null,
  elevSeq: 0,
  lastElevations: null,
  points: [],
  nextRiseMatch: null,
  autoJumpNextRisePending: true
};

function _mpEsc(s) {
  return String(s || '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

function _mpShowToast(msg) {
  const el = document.getElementById('mpToastBanner');
  if (!el) return;
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(mpState.toastTimer);
  mpState.toastTimer = setTimeout(() => el.classList.remove('show'), 2200);
}

function _mpNorm180(deg) {
  return ((deg % 360) + 540) % 360 - 180;
}

function _mpDistAndBearing(lat1, lon1, lat2, lon2) {
  const toRad = Math.PI / 180.0;
  const toDeg = 180.0 / Math.PI;
  const phi1 = lat1 * toRad;
  const phi2 = lat2 * toRad;
  const dPhi = (lat2 - lat1) * toRad;
  const dLam = (lon2 - lon1) * toRad;
  const a = Math.sin(dPhi / 2) * Math.sin(dPhi / 2) +
    Math.cos(phi1) * Math.cos(phi2) * Math.sin(dLam / 2) * Math.sin(dLam / 2);
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
  const distM = MP_EARTH_R * c;
  const y = Math.sin(dLam) * Math.cos(phi2);
  const x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLam);
  const bearingDeg = ((Math.atan2(y, x) * toDeg) + 360.0) % 360.0;
  return { distM, bearingDeg };
}

function _mpFmtDist(m) {
  if (m >= 1000) return (m / 1000).toFixed(2).replace(/\.?0+$/, '') + ' km';
  return Math.round(m) + ' m';
}

function _mpDestPoint(lat, lon, distM, bearingDeg) {
  const toRad = Math.PI / 180.0;
  const toDeg = 180.0 / Math.PI;
  const phi1 = lat * toRad;
  const lam1 = lon * toRad;
  const brng = bearingDeg * toRad;
  const delta = distM / MP_EARTH_R;
  const sinPhi2 = Math.sin(phi1) * Math.cos(delta) + Math.cos(phi1) * Math.sin(delta) * Math.cos(brng);
  const phi2 = Math.asin(Math.max(-1, Math.min(1, sinPhi2)));
  const lam2 = lam1 + Math.atan2(
    Math.sin(brng) * Math.sin(delta) * Math.cos(phi1),
    Math.cos(delta) - Math.sin(phi1) * Math.sin(phi2)
  );
  return { lat: phi2 * toDeg, lon: ((lam2 * toDeg + 540) % 360) - 180 };
}

function _mpLocalToEpoch(dateStr, minsOfDay) {
  const [y, m, d] = dateStr.split('-').map(Number);
  const hh = Math.floor(minsOfDay / 60);
  const mm = minsOfDay % 60;
  const tzOffset = getMadridOffsetHours(y, m, d);
  return Math.floor((Date.UTC(y, m - 1, d, hh, mm, 0) - tzOffset * 3600000) / 1000);
}

function _mpEpochToDateAndMins(epochSec) {
  const probe = new Date(epochSec * 1000);
  const offH = getMadridOffsetHours(probe.getUTCFullYear(), probe.getUTCMonth() + 1, probe.getUTCDate());
  const mDt = new Date((epochSec + offH * 3600) * 1000);
  const dateStr = `${mDt.getUTCFullYear()}-${String(mDt.getUTCMonth() + 1).padStart(2, '0')}-${String(mDt.getUTCDate()).padStart(2, '0')}`;
  const mins = mDt.getUTCHours() * 60 + mDt.getUTCMinutes();
  return { dateStr, mins };
}

function _mpFormatDateShort(dateStr) {
  const todayStr = getMadridNowParts().dateStr;
  const [ty, tm, td] = todayStr.split('-').map(Number);
  const tomDt = new Date(Date.UTC(ty, tm - 1, td + 1));
  const tomStr = `${tomDt.getUTCFullYear()}-${String(tomDt.getUTCMonth() + 1).padStart(2, '0')}-${String(tomDt.getUTCDate()).padStart(2, '0')}`;
  if (dateStr === todayStr) return tr('Hoy', 'Today');
  if (dateStr === tomStr) return tr('Mañana', 'Tomorrow');
  const p = String(dateStr || '').split('-');
  if (p.length === 3) return `${p[2]}/${p[1]}`;
  return dateStr;
}

function _mpFindNextMoonriseFromNow(lat, lon) {
  const nowSec = Math.floor(Date.now() / 1000);
  let prevAlt = getMoonAltAz(nowSec, lat, lon).alt;
  for (let offMin = 5; offMin <= 72 * 60; offMin += 5) {
    const tSec = nowSec + offMin * 60;
    const pos = getMoonAltAz(tSec, lat, lon);
    if (prevAlt <= 0 && pos.alt > 0) {
      return _mpEpochToDateAndMins(tSec + 300);
    }
    prevAlt = pos.alt;
  }
  const nowParts = getMadridNowParts();
  return { dateStr: nowParts.dateStr, mins: nowParts.hour * 60 + nowParts.minute };
}

function _mpFindMoonEvents(dateStr, lat, lon) {
  let riseMins = -1;
  let setMins = -1;
  let prevAlt = getMoonAltAz(_mpLocalToEpoch(dateStr, 0), lat, lon).alt;
  for (let m = 5; m <= 1440; m += 5) {
    const alt = getMoonAltAz(_mpLocalToEpoch(dateStr, Math.min(1439, m)), lat, lon).alt;
    if (riseMins < 0 && prevAlt <= 0 && alt > 0) riseMins = m;
    if (setMins < 0 && prevAlt > 0 && alt <= 0) setMins = m;
    prevAlt = alt;
  }
  return { riseMins, setMins };
}

function _mpAzToCardinal(az) {
  const dirs = isWebEnglish() ? ['N','NE','E','SE','S','SW','W','NW'] : ['N','NE','E','SE','S','SO','O','NO'];
  const norm = ((az % 360) + 360) % 360;
  return dirs[Math.floor(((norm + 22.5) % 360) / 45)];
}

function _mpMoonPhaseInfo(epochSec) {
  const synodic = 29.53058867;
  const refNewMoon = 947182440;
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

function _mpGetClampedZoom() {
  const raw = parseFloat(document.getElementById('mpInZoom')?.value);
  if (isNaN(raw)) return 5;
  return Math.max(1, Math.min(120, raw));
}

function _mpComputeOptics(dist, zoomX) {
  const eqFocalMm = Math.round(zoomX * 24);
  const fovHDeg = 2.0 * Math.atan(36.0 / (2.0 * eqFocalMm)) * 180.0 / Math.PI;
  const moonApparentM = 2.0 * dist * Math.tan((MP_MOON_ANG_DEG / 2.0) * Math.PI / 180.0);
  const sceneWidthM = 2.0 * dist * Math.tan((fovHDeg / 2.0) * Math.PI / 180.0);
  const moonPctFrame = Math.min(100, (MP_MOON_ANG_DEG / fovHDeg) * 100.0);
  return { eqFocalMm, fovHDeg, moonApparentM, sceneWidthM, moonPctFrame };
}

function openMpConfigSheet() {
  closeMpSearchBox();
  document.getElementById('mpConfigSheetBackdrop')?.classList.add('open');
}

function closeMpConfigSheet() {
  document.getElementById('mpConfigSheetBackdrop')?.classList.remove('open');
}

function _mpInitStaticLabels() {
  const setTxt = (id, es, en) => { const el = document.getElementById(id); if (el) el.textContent = tr(es, en); };
  setTxt('mpHeaderTitle', '🗺️ Planificador Foto Luna', '🗺️ Moon Photo Planner');
  setTxt('mpPlansHeaderBtn', '💾 Planes', '💾 Plans');
  setTxt('mpPdfHeaderBtn', '📄 PDF', '📄 PDF');
  setTxt('mpCloseBtn', '✕', '✕');
  setTxt('mpHintPill', 'Toca mapa: 🎯 Artefacto o 📷 Fotógrafo', 'Tap map: 🎯 Subject or 📷 Photographer');
  setTxt('mpSearchToggleBtn', '🔍 Buscar', '🔍 Search');
  setTxt('mpFixTargetBtn', '🎯 Artefacto', '🎯 Subject');
  setTxt('mpFixPhotoBtn', '📷 Fotógrafo', '📷 Photographer');
  setTxt('mpLayerBtn', mpState.isSatellite ? '🗺️ Callejero' : '🛰️ Satélite', mpState.isSatellite ? '🗺️ Street' : '🛰️ Satellite');
  setTxt('mpOpenConfigTopBtn', '⚙️ Config', '⚙️ Config');
  setTxt('mpHudConfigBtn', '⚙️ Config', '⚙️ Config');
  setTxt('mpHudFindAlignBtn', '🔍 Fechas', '🔍 Dates');
  setTxt('mpHudNextRiseGoBtn', '⚡ Ir', '⚡ Go');
  setTxt('mpConfigSheetTitle', '⚙️ Configuración del Planificador', '⚙️ Planner Settings');
  setTxt('mpCloseConfigSheetBtn', '🗺️ Ver mapa', '🗺️ View map');
  setTxt('mpAlignFinderTitle', '🔍 Próximas alineaciones (60 días)', '🔍 Upcoming alignments (60 days)');
  setTxt('mpQuickSaveBtn', '💾 Guardar', '💾 Save');
  setTxt('mpPlansModalTitle', '💾 Planes guardados', '💾 Saved plans');
  setTxt('mpSavePlanHeading', 'Guardar configuración actual', 'Save current configuration');
  setTxt('mpConfirmSaveBtn', '💾 Guardar', '💾 Save');
  setTxt('mpSavedListHeading', 'Configuraciones guardadas', 'Saved configurations');
  setTxt('mpAutoTitle', '🌙 Fecha y barra horaria', '🌙 Date & time slider');
  setTxt('mpPresetNow', '⏱️ Ahora', '⏱️ Now');
  setTxt('mpPresetRise', '🌔 Salida +10m', '🌔 Rise +10m');
  setTxt('mpPresetSet', '🌘 Puesta -10m', '🌘 Set -10m');
  setTxt('mpLblAz', 'Azimut (°)', 'Azimuth (°)');
  setTxt('mpLblAlt', 'Elev. (°)', 'Elev. (°)');
  setTxt('mpLblZoom', 'Zoom (1–120x)', 'Zoom (1–120x)');
  setTxt('mpLineTitle', '📍 Puntos de disparo (cada 250 m · máx. 2 km)', '📍 Shooting spots (every 250 m · max 2 km)');
  const srchInp = document.getElementById('mpSearchInput');
  if (srchInp) srchInp.placeholder = tr('Buscar monumento, calle, lugar...', 'Search monument, street, place...');
  const leg = document.getElementById('mpLegendRow');
  if (leg) {
    leg.innerHTML =
      `<span>🟢 ${tr('Óptimo (relieve)', 'Optimal (terrain)')}</span>` +
      `<span>🟡 ${tr('Cercano (±1,8°)', 'Close (±1.8°)')}</span>` +
      `<span>⚪ ${tr('Desalineado', 'Off-angle')}</span>`;
  }
  const pillsWrap = document.getElementById('mpZoomPills');
  if (pillsWrap) {
    pillsWrap.innerHTML = `<span>${tr('Zoom:', 'Zoom:')}</span>`;
    [1, 2, 5, 10, 25, 50, 75, 100, 120].forEach(z => {
      const b = document.createElement('button');
      b.type = 'button';
      b.className = 'mp-chip-btn';
      b.textContent = z + 'x';
      b.dataset.zoom = z;
      b.onclick = () => {
        document.getElementById('mpInZoom').value = z;
        onMpZoomOrHeightChanged(false);
      };
      pillsWrap.appendChild(b);
    });
  }
  _mpHighlightZoomPills();
  _mpUpdateTargetLabelUI();
}

function _mpHighlightZoomPills() {
  const z = _mpGetClampedZoom();
  document.querySelectorAll('#mpZoomPills .mp-chip-btn').forEach(b => {
    b.classList.toggle('active', Math.abs(parseFloat(b.dataset.zoom) - z) < 0.01);
  });
}

function _mpReadSavedPlans() {
  try {
    const raw = localStorage.getItem(MP_PLANS_LS_KEY);
    const arr = raw ? JSON.parse(raw) : [];
    return Array.isArray(arr) ? arr : [];
  } catch (_e) {
    return [];
  }
}

function _mpWriteSavedPlans(plans) {
  try { localStorage.setItem(MP_PLANS_LS_KEY, JSON.stringify(plans)); } catch (_e) {}
  _mpUpdateTargetLabelUI();
}

function _mpUpdateTargetLabelUI() {
  const lbl = document.getElementById('mpCurrentTargetLbl');
  if (lbl) {
    const subjStr = mpState.targetName
      ? `🎯 ${mpState.targetName}`
      : `🎯 ${mpState.subjectLat.toFixed(4)}, ${mpState.subjectLon.toFixed(4)}`;
    const photoStr = mpState.hasPhotographer && mpState.photoLat !== null
      ? ` · 📷 ${mpState.photoName || `${mpState.photoLat.toFixed(4)}, ${mpState.photoLon.toFixed(4)}`}`
      : '';
    lbl.textContent = subjStr + photoStr;
  }
  const plans = _mpReadSavedPlans();
  const btnLoad = document.getElementById('mpQuickLoadBtn');
  if (btnLoad) {
    btnLoad.textContent = tr('📂 Cargar', '📂 Load') + (plans.length > 0 ? ` (${plans.length})` : '');
  }
}

function _mpSetBaseLayerMode(sat) {
  if (!mpState.map) return;
  mpState.isSatellite = !!sat;
  if (mpState.isSatellite) {
    if (mpState.map.hasLayer(mpState.osmLayer)) mpState.map.removeLayer(mpState.osmLayer);
    if (!mpState.map.hasLayer(mpState.esriSat)) mpState.esriSat.addTo(mpState.map);
    if (!mpState.map.hasLayer(mpState.esriLabels)) mpState.esriLabels.addTo(mpState.map);
  } else {
    if (mpState.map.hasLayer(mpState.esriSat)) mpState.map.removeLayer(mpState.esriSat);
    if (mpState.map.hasLayer(mpState.esriLabels)) mpState.map.removeLayer(mpState.esriLabels);
    if (!mpState.map.hasLayer(mpState.osmLayer)) mpState.osmLayer.addTo(mpState.map);
  }
  const btn = document.getElementById('mpLayerBtn');
  if (btn) btn.textContent = mpState.isSatellite ? tr('🗺️ Callejero', '🗺️ Street') : tr('🛰️ Satélite', '🛰️ Satellite');
}

function showMpPendingTarget(lat, lon, label) {
  if (!mpState.map || typeof L === 'undefined') return;
  mpState.pendingLat = lat;
  mpState.pendingLon = lon;
  mpState.pendingLabel = (label || '').trim();
  const pendingIcon = L.divIcon({
    className: '',
    html: '<div class="mp-pending-pin">📌</div>',
    iconSize: [28, 28],
    iconAnchor: [14, 14]
  });
  if (!mpState.pendingMarker) {
    mpState.pendingMarker = L.marker([lat, lon], { icon: pendingIcon, zIndexOffset: 1100 }).addTo(mpState.map);
  } else {
    mpState.pendingMarker.setLatLng([lat, lon]);
  }
  const titleEl = document.getElementById('mpPendingTitle');
  const coordsEl = document.getElementById('mpPendingCoords');
  const barEl = document.getElementById('mpPendingBar');
  const hudEl = document.getElementById('mpBottomHud');
  if (titleEl) {
    titleEl.textContent = mpState.pendingLabel
      ? `📌 ${mpState.pendingLabel} — ${tr('¿Qué es este punto?', 'Set this spot as:')}`
      : tr('📌 ¿Qué es este punto?', '📌 Set this spot as:');
  }
  if (coordsEl) coordsEl.textContent = `${lat.toFixed(5)}, ${lon.toFixed(5)}`;
  if (barEl) barEl.classList.add('open');
  if (hudEl) hudEl.classList.add('hidden');
}

function clearMpPendingTarget() {
  mpState.pendingLat = null;
  mpState.pendingLon = null;
  mpState.pendingLabel = '';
  if (mpState.pendingMarker && mpState.map) {
    mpState.map.removeLayer(mpState.pendingMarker);
    mpState.pendingMarker = null;
  }
  document.getElementById('mpPendingBar')?.classList.remove('open');
  document.getElementById('mpBottomHud')?.classList.remove('hidden');
}

function _mpApplyFixedTarget(lat, lon, label, fitBounds = true) {
  mpState.subjectLat = lat;
  mpState.subjectLon = lon;
  mpState.targetName = (label || '').trim();
  if (mpState.subjectMarker) mpState.subjectMarker.setLatLng([lat, lon]);
  clearMpPendingTarget();
  mpState.lastElevations = null;
  mpState.userPickedPoint = false;
  mpState.autoJumpNextRisePending = true;
  if (!mpState.hasPhotographer) {
    const nr = _mpFindNextMoonriseFromNow(lat, lon);
    document.getElementById('mpInDate').value = nr.dateStr;
    document.getElementById('mpInTimeSlider').value = Math.min(1439, nr.mins);
    document.getElementById('mpInTime').value = fmtMins(nr.mins);
  }
  _mpUpdateTargetLabelUI();
  _mpSyncAutoFromInputs();
  _mpRecalculate(fitBounds);
  _mpShowToast(mpState.targetName ? `🎯 ${tr('Artefacto: ', 'Subject: ')}${mpState.targetName}` : tr('🎯 Artefacto fijado', '🎯 Subject set'));
}

function _mpApplyFixedPhotographer(lat, lon, label, fitBounds = true) {
  mpState.hasPhotographer = true;
  mpState.photoLat = lat;
  mpState.photoLon = lon;
  mpState.photoName = (label || '').trim();
  mpState.photoElevM = null;
  mpState.autoJumpNextRisePending = true;
  if (mpState.map && typeof L !== 'undefined') {
    const photoIcon = L.divIcon({
      className: '',
      html: '<div class="mp-photo-pin">📷</div>',
      iconSize: [28, 28],
      iconAnchor: [14, 14]
    });
    if (!mpState.photoMarker) {
      mpState.photoMarker = L.marker([lat, lon], { icon: photoIcon, zIndexOffset: 1050 }).addTo(mpState.map);
    } else {
      mpState.photoMarker.setLatLng([lat, lon]);
    }
  }
  clearMpPendingTarget();
  _mpUpdateTargetLabelUI();
  _mpSyncAutoFromInputs();
  _mpRecalculate(fitBounds);
  _mpShowToast(mpState.photoName ? `📷 ${tr('Fotógrafo: ', 'Photographer: ')}${mpState.photoName}` : tr('📷 Fotógrafo fijado', '📷 Photographer set'));
}

function clearMpPhotographerPin() {
  mpState.hasPhotographer = false;
  mpState.photoLat = null;
  mpState.photoLon = null;
  mpState.photoName = '';
  mpState.photoElevM = null;
  mpState.autoJumpNextRisePending = true;
  if (mpState.map) {
    if (mpState.photoMarker) { mpState.map.removeLayer(mpState.photoMarker); mpState.photoMarker = null; }
    if (mpState.photoSightPolyline) { mpState.map.removeLayer(mpState.photoSightPolyline); mpState.photoSightPolyline = null; }
    if (mpState.photoSightLabel) { mpState.map.removeLayer(mpState.photoSightLabel); mpState.photoSightLabel = null; }
  }
  _mpUpdateTargetLabelUI();
  _mpRecalculate(false);
  _mpShowToast(tr('📷 Fotógrafo eliminado', '📷 Photographer cleared'));
}

function confirmMpPendingAs(role) {
  if (mpState.pendingLat === null || mpState.pendingLon === null) return;
  if (role === 'photographer') {
    _mpApplyFixedPhotographer(mpState.pendingLat, mpState.pendingLon, mpState.pendingLabel, true);
  } else {
    _mpApplyFixedTarget(mpState.pendingLat, mpState.pendingLon, mpState.pendingLabel, true);
  }
}

function toggleMpSearchBox() {
  const box = document.getElementById('mpSearchBox');
  const btn = document.getElementById('mpSearchToggleBtn');
  if (!box) return;
  const opening = !box.classList.contains('open');
  box.classList.toggle('open', opening);
  if (btn) btn.classList.toggle('search-active', opening);
  if (opening) {
    setTimeout(() => document.getElementById('mpSearchInput')?.focus(), 60);
  }
}

function closeMpSearchBox() {
  document.getElementById('mpSearchBox')?.classList.remove('open');
  document.getElementById('mpSearchToggleBtn')?.classList.remove('search-active');
}

async function runMpPlaceSearch() {
  const input = document.getElementById('mpSearchInput');
  const resBox = document.getElementById('mpSearchResults');
  if (!input || !resBox) return;
  const q = (input.value || '').trim();
  if (q.length < 2) {
    resBox.innerHTML = `<div class="mp-search-status">${tr('Escribe al menos 2 letras...', 'Type at least 2 characters...')}</div>`;
    return;
  }
  resBox.innerHTML = `<div class="mp-search-status">🔍 ${tr('Buscando...', 'Searching...')}</div>`;
  let items = [];

  try {
    const lang = isWebEnglish() ? 'en' : 'es';
    const resp = await fetch(`https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6&addressdetails=1&accept-language=${lang}&q=${encodeURIComponent(q)}`);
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
      const resp = await fetch(`https://photon.komoot.io/api/?q=${encodeURIComponent(q)}&limit=6`);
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

  mpState.lastSearchResults = items;
  if (!items.length) {
    resBox.innerHTML = `<div class="mp-search-status">${tr('No se encontraron lugares para "', 'No places found for "')}${_mpEsc(q)}"</div>`;
    return;
  }

  resBox.innerHTML = items.map((it, idx) => `
    <div class="mp-search-res-item">
      <div class="mp-search-res-main" onclick="previewMpSearchResult(${idx})">
        <div class="mp-search-res-name">${_mpEsc(it.name)}</div>
        <div class="mp-search-res-sub">${_mpEsc(it.sub || `${it.lat.toFixed(4)}, ${it.lon.toFixed(4)}`)}</div>
      </div>
      <button type="button" class="mp-search-res-fix" style="background:#DC2626;" onclick="fixMpSearchResult(${idx},'subject')" title="${tr('Artefacto', 'Subject')}">🎯</button>
      <button type="button" class="mp-search-res-fix" style="background:#0284C7;" onclick="fixMpSearchResult(${idx},'photographer')" title="${tr('Fotógrafo', 'Photographer')}">📷</button>
    </div>
  `).join('');
}

function previewMpSearchResult(idx) {
  const it = mpState.lastSearchResults[idx];
  if (!it) return;
  closeMpSearchBox();
  if (mpState.map) mpState.map.setView([it.lat, it.lon], 16, { animate: true });
  showMpPendingTarget(it.lat, it.lon, it.name);
}

function fixMpSearchResult(idx, role) {
  const it = mpState.lastSearchResults[idx];
  if (!it) return;
  closeMpSearchBox();
  if (role === 'photographer') {
    _mpApplyFixedPhotographer(it.lat, it.lon, it.name, true);
  } else {
    _mpApplyFixedTarget(it.lat, it.lon, it.name, true);
  }
}

function openMpSavedPlansModal(focusNameInput = false) {
  const dateStr = document.getElementById('mpInDate')?.value || getMadridNowParts().dateStr;
  const timeStr = document.getElementById('mpInTime')?.value || '21:00';
  const zoomX = _mpGetClampedZoom();
  const elevTxt = (mpState.lastElevations && mpState.lastElevations.length > 0) ? ` · ⛰️ ${Math.round(mpState.lastElevations[0])} m` : '';
  const defaultName = `${mpState.targetName ? mpState.targetName + ' · ' : tr('Luna ', 'Moon ')}${dateStr} ${timeStr}`;
  const inp = document.getElementById('mpInPlanName');
  const sum = document.getElementById('mpSavePlanSummary');
  if (inp) inp.value = defaultName;
  if (sum) {
    const photoTxt = mpState.hasPhotographer && mpState.photoLat !== null
      ? ` · 📷 ${mpState.photoName || `${mpState.photoLat.toFixed(4)}, ${mpState.photoLon.toFixed(4)}`}`
      : '';
    sum.textContent = `🎯 ${mpState.targetName || `${mpState.subjectLat.toFixed(4)}, ${mpState.subjectLon.toFixed(4)}`}${photoTxt} · 📅 ${dateStr} ${timeStr} · 🔭 ${zoomX}x${elevTxt}`;
  }
  renderMpSavedPlansList();
  document.getElementById('mpSavedPlansModal')?.classList.add('open');
  if (focusNameInput && inp) {
    setTimeout(() => { inp.focus(); inp.select(); }, 60);
  }
}

function closeMpSavedPlansModal() {
  document.getElementById('mpSavedPlansModal')?.classList.remove('open');
}

function saveCurrentMpPlan() {
  const inp = document.getElementById('mpInPlanName');
  const dateStr = document.getElementById('mpInDate')?.value || getMadridNowParts().dateStr;
  const timeStr = document.getElementById('mpInTime')?.value || '21:00';
  const timeMins = parseInt(document.getElementById('mpInTimeSlider')?.value, 10) || 0;
  const zoomX = _mpGetClampedZoom();
  const selPt = mpState.points[mpState.selectedIdx];
  const name = (inp?.value || '').trim() || `${mpState.targetName ? mpState.targetName + ' · ' : tr('Luna ', 'Moon ')}${dateStr} ${timeStr}`;

  const plan = {
    id: String(Date.now()),
    name,
    targetName: mpState.targetName,
    subjectLat: mpState.subjectLat,
    subjectLon: mpState.subjectLon,
    hasPhotographer: mpState.hasPhotographer,
    photoLat: mpState.hasPhotographer ? mpState.photoLat : null,
    photoLon: mpState.hasPhotographer ? mpState.photoLon : null,
    photoName: mpState.hasPhotographer ? mpState.photoName : '',
    dateStr,
    timeStr,
    timeMins,
    zoomX,
    selectedDist: selPt ? selPt.dist : 1000,
    isSatellite: mpState.isSatellite,
    moonAz: Number(mpState.moonAz.toFixed(1)),
    moonAlt: Number(mpState.moonAlt.toFixed(1)),
    moonIllum: mpState.moonIllum,
    savedAt: new Date().toISOString()
  };
  const plans = _mpReadSavedPlans();
  plans.unshift(plan);
  if (plans.length > 40) plans.length = 40;
  _mpWriteSavedPlans(plans);
  renderMpSavedPlansList();
  _mpShowToast(`💾 ${tr('Configuración guardada', 'Plan saved')}`);
}

function renderMpSavedPlansList() {
  const listEl = document.getElementById('mpSavedPlansList');
  if (!listEl) return;
  const plans = _mpReadSavedPlans();
  if (!plans.length) {
    listEl.innerHTML = `<div style="font-size:0.74rem;color:#64748B;padding:8px 2px;">${tr(
      'Aún no has guardado ninguna configuración. Fija un artefacto (y opcionalmente fotógrafo), ajusta la hora y pulsa Guardar.',
      'No saved plans yet. Set a subject (and optional photographer), pick date/time and tap Save.'
    )}</div>`;
    return;
  }
  listEl.innerHTML = plans.map(pl => {
    const placeLine = pl.targetName
      ? `🎯 ${_mpEsc(pl.targetName)} (${Number(pl.subjectLat).toFixed(4)}, ${Number(pl.subjectLon).toFixed(4)})`
      : `🎯 ${Number(pl.subjectLat).toFixed(5)}, ${Number(pl.subjectLon).toFixed(5)}`;
    const photoLine = (pl.hasPhotographer && pl.photoLat != null && pl.photoLon != null)
      ? `<br/>📷 ${pl.photoName ? `${_mpEsc(pl.photoName)} (` : ''}${Number(pl.photoLat).toFixed(4)}, ${Number(pl.photoLon).toFixed(4)}${pl.photoName ? ')' : ''}`
      : '';
    const distTxt = pl.selectedDist >= 1000 ? `${pl.selectedDist / 1000} km` : `${pl.selectedDist || 1000} m`;
    return `
      <div class="mp-saved-plan-item">
        <div class="mp-saved-plan-name">${_mpEsc(pl.name)}</div>
        <div class="mp-saved-plan-meta">
          📅 ${_mpEsc(pl.dateStr)} · 🕒 ${_mpEsc(pl.timeStr)}${pl.moonIllum != null ? ` · 🌙 ${pl.moonIllum}%` : ''}${pl.moonAz != null ? ` · Az ${pl.moonAz}° / ${pl.moonAlt}°` : ''}<br/>
          ${placeLine}${photoLine}<br/>
          🔭 ${pl.zoomX}x · 📍 ${distTxt}
        </div>
        <div class="mp-saved-plan-actions">
          <button type="button" class="mp-btn-load-plan" onclick="loadMpSavedPlan('${_mpEsc(pl.id)}')">📂 ${tr('Cargar', 'Load')}</button>
          <button type="button" class="mp-btn-del-plan" onclick="deleteMpSavedPlan('${_mpEsc(pl.id)}')">🗑️</button>
        </div>
      </div>
    `;
  }).join('');
}

function loadMpSavedPlan(planId) {
  const pl = _mpReadSavedPlans().find(x => String(x.id) === String(planId));
  if (!pl) return;

  clearMpPendingTarget();
  closeMpSearchBox();
  mpState.autoJumpNextRisePending = false;
  mpState.subjectLat = Number(pl.subjectLat) || mpState.originLat;
  mpState.subjectLon = Number(pl.subjectLon) || mpState.originLon;
  mpState.targetName = pl.targetName || '';
  if (mpState.subjectMarker) mpState.subjectMarker.setLatLng([mpState.subjectLat, mpState.subjectLon]);

  if (pl.hasPhotographer && pl.photoLat != null && pl.photoLon != null) {
    mpState.hasPhotographer = true;
    mpState.photoLat = Number(pl.photoLat);
    mpState.photoLon = Number(pl.photoLon);
    mpState.photoName = pl.photoName || '';
    mpState.photoElevM = null;
    if (mpState.map && typeof L !== 'undefined') {
      const photoIcon = L.divIcon({
        className: '',
        html: '<div class="mp-photo-pin">📷</div>',
        iconSize: [28, 28],
        iconAnchor: [14, 14]
      });
      if (!mpState.photoMarker) {
        mpState.photoMarker = L.marker([mpState.photoLat, mpState.photoLon], { icon: photoIcon, zIndexOffset: 1050 }).addTo(mpState.map);
      } else {
        mpState.photoMarker.setLatLng([mpState.photoLat, mpState.photoLon]);
      }
    }
  } else {
    mpState.hasPhotographer = false;
    mpState.photoLat = null;
    mpState.photoLon = null;
    mpState.photoName = '';
    mpState.photoElevM = null;
    if (mpState.map) {
      if (mpState.photoMarker) { mpState.map.removeLayer(mpState.photoMarker); mpState.photoMarker = null; }
      if (mpState.photoSightPolyline) { mpState.map.removeLayer(mpState.photoSightPolyline); mpState.photoSightPolyline = null; }
      if (mpState.photoSightLabel) { mpState.map.removeLayer(mpState.photoSightLabel); mpState.photoSightLabel = null; }
    }
  }

  if (pl.dateStr) document.getElementById('mpInDate').value = pl.dateStr;
  const mins = typeof pl.timeMins === 'number' ? pl.timeMins : (() => {
    const parts = (pl.timeStr || '21:00').split(':').map(Number);
    return (parts[0] || 0) * 60 + (parts[1] || 0);
  })();
  const clampedMins = Math.max(0, Math.min(1439, mins));
  document.getElementById('mpInTimeSlider').value = clampedMins;
  document.getElementById('mpInTime').value = pl.timeStr || fmtMins(clampedMins);

  const z = Math.max(1, Math.min(120, Number(pl.zoomX) || 5));
  document.getElementById('mpInZoom').value = z;
  try {
    localStorage.setItem('lunar_planner_zoom_x', String(z));
  } catch (_e) {}
  _mpHighlightZoomPills();

  if (typeof pl.isSatellite === 'boolean') _mpSetBaseLayerMode(pl.isSatellite);

  const distIdx = MP_DISTANCES.indexOf(Number(pl.selectedDist));
  if (distIdx >= 0) {
    mpState.selectedIdx = distIdx;
    mpState.userPickedPoint = true;
  } else {
    mpState.userPickedPoint = false;
  }

  mpState.lastElevations = null;
  _mpUpdateTargetLabelUI();
  _mpSyncAutoFromInputs();
  _mpRecalculate(true);
  closeMpSavedPlansModal();
  closeMpConfigSheet();
  _mpShowToast(`📂 ${tr('Plan cargado: ', 'Loaded: ')}${pl.name}`);
}

function deleteMpSavedPlan(planId) {
  const next = _mpReadSavedPlans().filter(x => String(x.id) !== String(planId));
  _mpWriteSavedPlans(next);
  renderMpSavedPlansList();
}

function _mpUpdatePointLabelsVisibility() {
  if (!mpState.map) return;
  const container = mpState.map.getContainer();
  if (!container) return;
  if (!mpState.points || mpState.points.length < 2) {
    container.classList.add('hide-pt-labels');
    return;
  }
  const pt0 = mpState.map.latLngToContainerPoint([mpState.points[0].lat, mpState.points[0].lon]);
  const pt1 = mpState.map.latLngToContainerPoint([mpState.points[1].lat, mpState.points[1].lon]);
  const dx = Math.abs(pt1.x - pt0.x);
  const dy = Math.abs(pt1.y - pt0.y);
  const distPx = Math.hypot(dx, dy);
  const hasSpace = distPx >= 28 && (dx >= 50 || dy >= 20);
  container.classList.toggle('hide-pt-labels', !hasSpace);
}

function openMoonPhotoPlanner(dateStr, _initAz, initAlt) {
  const overlay = document.getElementById('modalMoonPlanner');
  if (!overlay) return;

  mpState.originLat = Number(currentLat) || 36.4578;
  mpState.originLon = Number(currentLon) || -5.9272;
  mpState.subjectLat = mpState.originLat;
  mpState.subjectLon = mpState.originLon;
  mpState.targetName = currentCity || '';
  mpState.userPickedPoint = false;
  mpState.lastElevations = null;
  mpState.hasPhotographer = false;
  mpState.photoLat = null;
  mpState.photoLon = null;
  mpState.photoName = '';
  mpState.photoElevM = null;
  if (mpState.map) {
    if (mpState.photoMarker) { mpState.map.removeLayer(mpState.photoMarker); mpState.photoMarker = null; }
    if (mpState.photoSightPolyline) { mpState.map.removeLayer(mpState.photoSightPolyline); mpState.photoSightPolyline = null; }
    if (mpState.photoSightLabel) { mpState.map.removeLayer(mpState.photoSightLabel); mpState.photoSightLabel = null; }
  }
  clearMpPendingTarget();
  closeMpSearchBox();
  closeMpSavedPlansModal();
  closeMpAlignFinderModal();
  closeMpConfigSheet();

  const savedZoom = parseFloat(localStorage.getItem('lunar_planner_zoom_x')) || 5;
  document.getElementById('mpInZoom').value = Math.max(1, Math.min(120, savedZoom));

  overlay.style.display = 'flex';
  document.body.style.overflow = 'hidden';
  _mpInitStaticLabels();

  if (!mpState.map && typeof L !== 'undefined') {
    mpState.map = L.map('moonPlannerMap', { zoomControl: true }).setView([mpState.subjectLat, mpState.subjectLon], 14);
    mpState.esriSat = L.tileLayer(
      'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
      { maxZoom: 19, attribution: 'Esri Satellite' }
    );
    mpState.esriLabels = L.tileLayer(
      'https://services.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}',
      { maxZoom: 19, opacity: 0.85 }
    );
    mpState.osmLayer = L.tileLayer(
      'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
      { maxZoom: 19, attribution: '© OpenStreetMap' }
    );
    mpState.esriSat.addTo(mpState.map);
    mpState.esriLabels.addTo(mpState.map);

    ['mpMapFloating', 'mpSearchBox', 'mpPendingBar', 'mpBottomHud'].forEach(id => {
      const el = document.getElementById(id);
      if (el) {
        L.DomEvent.disableClickPropagation(el);
        L.DomEvent.disableScrollPropagation(el);
      }
    });

    const subjIcon = L.divIcon({
      className: '',
      html: '<div class="mp-subj-pin">🎯</div>',
      iconSize: [26, 26],
      iconAnchor: [13, 13]
    });
    mpState.subjectMarker = L.marker([mpState.subjectLat, mpState.subjectLon], {
      icon: subjIcon,
      draggable: false,
      zIndexOffset: 1000
    }).addTo(mpState.map);

    mpState.map.on('click', (e) => {
      closeMpSearchBox();
      showMpPendingTarget(e.latlng.lat, e.latlng.lng, '');
    });

    mpState.map.on('zoomend moveend', _mpUpdatePointLabelsVisibility);
  } else if (mpState.subjectMarker) {
    mpState.subjectMarker.setLatLng([mpState.subjectLat, mpState.subjectLon]);
  }

  mpState.autoJumpNextRisePending = true;
  const nr = _mpFindNextMoonriseFromNow(mpState.subjectLat, mpState.subjectLon);
  document.getElementById('mpInDate').value = nr.dateStr;
  document.getElementById('mpInTimeSlider').value = Math.min(1439, nr.mins);
  document.getElementById('mpInTime').value = fmtMins(nr.mins);
  _mpSyncAutoFromInputs();

  setTimeout(() => {
    if (mpState.map) mpState.map.invalidateSize();
    _mpRecalculate(true);
  }, 80);
}

function closeMoonPhotoPlanner() {
  closeMpConfigSheet();
  closeMpAlignFinderModal();
  const overlay = document.getElementById('modalMoonPlanner');
  if (overlay) overlay.style.display = 'none';
  const moonFs = document.getElementById('modalMoonFullscreen');
  if (!moonFs || moonFs.style.display === 'none') {
    document.body.style.overflow = '';
  }
}

function toggleMpBaseLayer() {
  _mpSetBaseLayerMode(!mpState.isSatellite);
}

function fitMpShootingLine() {
  if (!mpState.map) return;
  const coords = [[mpState.subjectLat, mpState.subjectLon]];
  if (mpState.points.length) mpState.points.forEach(p => coords.push([p.lat, p.lon]));
  if (mpState.hasPhotographer && mpState.photoLat !== null) coords.push([mpState.photoLat, mpState.photoLon]);
  if (coords.length <= 1) {
    mpState.map.setView([mpState.subjectLat, mpState.subjectLon], 15);
    return;
  }
  mpState.map.fitBounds(L.latLngBounds(coords), { padding: [36, 90], maxZoom: 16 });
}

function _mpSyncAutoFromInputs() {
  const dateStr = document.getElementById('mpInDate')?.value || getMadridNowParts().dateStr;
  const tVal = document.getElementById('mpInTime')?.value || '';
  let mins = parseInt(document.getElementById('mpInTimeSlider')?.value, 10) || 0;
  if (/^\d{1,2}:\d{2}/.test(tVal)) {
    const p = tVal.split(':').map(Number);
    if (!isNaN(p[0]) && !isNaN(p[1])) mins = Math.max(0, Math.min(1439, p[0] * 60 + p[1]));
  }
  const epoch = _mpLocalToEpoch(dateStr, mins);
  const obsLat = mpState.hasPhotographer && mpState.photoLat !== null ? mpState.photoLat : mpState.subjectLat;
  const obsLon = mpState.hasPhotographer && mpState.photoLon !== null ? mpState.photoLon : mpState.subjectLon;
  const pos = getMoonAltAz(epoch, obsLat, obsLon);
  const ph = _mpMoonPhaseInfo(epoch);
  mpState.moonAz = ((pos.az % 360) + 360) % 360;
  mpState.moonAlt = pos.alt;
  mpState.moonIllum = ph.illum;
  mpState.moonPhaseName = ph.name;
  document.getElementById('mpInAz').value = `${mpState.moonAz.toFixed(1)}° ${_mpAzToCardinal(mpState.moonAz)}`;
  document.getElementById('mpInAlt').value = `${mpState.moonAlt.toFixed(1)}°`;
  const pill = document.getElementById('mpPhasePill');
  if (pill) pill.textContent = `${ph.emoji} ${ph.illum}%`;
  const hudSlider = document.getElementById('mpHudTimeSlider');
  const hudVal = document.getElementById('mpHudTimeVal');
  if (hudSlider) hudSlider.value = Math.max(0, Math.min(1439, Math.round(mins)));
  if (hudVal) hudVal.textContent = fmtMins(mins);
}

function onMpAutoChanged() {
  mpState.autoJumpNextRisePending = false;
  _mpSyncAutoFromInputs();
  _mpRecalculate(false);
}

function onMpTimeInputChanged(val) {
  mpState.autoJumpNextRisePending = false;
  const parts = (val || '21:00').split(':').map(Number);
  const mins = Math.min(1439, (parts[0] || 0) * 60 + (parts[1] || 0));
  document.getElementById('mpInTimeSlider').value = mins;
  _mpSyncAutoFromInputs();
  _mpRecalculate(false);
}

function onMpSliderChanged(val) {
  mpState.autoJumpNextRisePending = false;
  const mins = parseInt(val, 10) || 0;
  document.getElementById('mpInTime').value = fmtMins(mins);
  _mpSyncAutoFromInputs();
  _mpRecalculate(false);
}

function onMpHudSliderChanged(val) {
  mpState.autoJumpNextRisePending = false;
  const mins = parseInt(val, 10) || 0;
  document.getElementById('mpInTimeSlider').value = mins;
  document.getElementById('mpInTime').value = fmtMins(mins);
  _mpSyncAutoFromInputs();
  _mpRecalculate(false);
}

function applyMpPreset(kind) {
  mpState.autoJumpNextRisePending = false;
  const nowParts = getMadridNowParts();
  let dateStr = document.getElementById('mpInDate').value || nowParts.dateStr;
  let mins = nowParts.hour * 60 + nowParts.minute;
  if (kind === 'now') {
    dateStr = nowParts.dateStr;
    document.getElementById('mpInDate').value = dateStr;
  } else {
    const ev = _mpFindMoonEvents(dateStr, mpState.subjectLat, mpState.subjectLon);
    if (kind === 'rise' && ev.riseMins >= 0) mins = Math.min(1439, ev.riseMins + 10);
    else if (kind === 'set' && ev.setMins >= 0) mins = Math.max(0, ev.setMins - 10);
  }
  const clamped = Math.max(0, Math.min(1439, Math.round(mins)));
  document.getElementById('mpInTimeSlider').value = clamped;
  document.getElementById('mpInTime').value = fmtMins(clamped);
  _mpSyncAutoFromInputs();
  mpState.userPickedPoint = false;
  _mpRecalculate(false);
}

function onMpZoomOrHeightChanged(_recalcLine) {
  const z = _mpGetClampedZoom();
  try {
    localStorage.setItem('lunar_planner_zoom_x', String(z));
  } catch (_e) {}
  _mpHighlightZoomPills();
  _mpRenderDualPinCard();
  _mpRenderDetail();
}

// =========================================================================
// ALINEACIÓN DUAL (📷 FOTÓGRAFO → 🎯 ARTEFACTO) CON RELIEVE REAL + PRÓXIMA SALIDA
// =========================================================================
function _mpEvalPhotographerAlignment() {
  if (!mpState.hasPhotographer || mpState.photoLat === null || mpState.photoLon === null) return null;
  const db = _mpDistAndBearing(mpState.photoLat, mpState.photoLon, mpState.subjectLat, mpState.subjectLon);
  const distM = Math.max(1, db.distM);
  const bearingDeg = db.bearingDeg;
  const azDiff = _mpNorm180(mpState.moonAz - bearingDeg);
  const absAzDiff = Math.abs(azDiff);
  const hasElev = (mpState.photoElevM !== null && mpState.lastElevations && mpState.lastElevations.length >= MP_DISTANCES.length + 1);
  const hSubj = hasElev ? mpState.lastElevations[0] : 0;
  const hPhoto = hasElev ? mpState.photoElevM : 0;
  const curvDrop = 0.87 * (distM * distM) / (2 * MP_EARTH_R);
  const alphaTerrain = Math.atan((hSubj - curvDrop - (hPhoto + 1.6)) / distM) * 180.0 / Math.PI;

  const altLow = alphaTerrain - 0.35;
  const altHigh = alphaTerrain + 0.85;
  const altGap = mpState.moonAlt < alphaTerrain ? (alphaTerrain - mpState.moonAlt) : (mpState.moonAlt > altHigh ? (mpState.moonAlt - altHigh) : 0);

  let status = 'off';
  let verdict = '';
  if (mpState.moonAlt < -0.5) {
    verdict = tr('La Luna está bajo el horizonte a esta hora. Pulsa "⚡ Ir" o "🔍 Fechas" para ver cuándo sale tras el artefacto.',
                 'Moon is below the horizon now. Tap "⚡ Go" or "🔍 Dates" to jump to the next rise behind the subject.');
  } else if (absAzDiff <= 0.8 && mpState.moonAlt >= altLow && mpState.moonAlt <= altHigh) {
    status = 'optimal';
    verdict = tr('¡ALINEACIÓN EXACTA! La Luna asoma justo por detrás del relieve del artefacto desde el fotógrafo.',
                 'EXACT ALIGNMENT! The Moon rises right behind the subject terrain from the photographer spot.');
  } else if (absAzDiff <= 2.5 && altGap <= 1.8) {
    status = 'close';
    verdict = tr(`Muy cerca de alinear (ΔAz ${azDiff >= 0 ? '+' : ''}${azDiff.toFixed(1)}°, ΔAlt ${altGap.toFixed(1)}°). Ajusta unos minutos.`,
                 `Close alignment (ΔAz ${azDiff >= 0 ? '+' : ''}${azDiff.toFixed(1)}°, ΔAlt ${altGap.toFixed(1)}°). Tweak a few minutes.`);
  } else {
    verdict = tr(`Desalineado ahora (ΔAz ${azDiff >= 0 ? '+' : ''}${azDiff.toFixed(1)}°). Pulsa "⚡ Ir" o "🔍 Fechas" para ver la próxima salida tras el artefacto.`,
                 `Off-axis right now (ΔAz ${azDiff >= 0 ? '+' : ''}${azDiff.toFixed(1)}°). Tap "⚡ Go" or "🔍 Dates" to scan the next 60 days.`);
  }
  const opt = _mpComputeOptics(distM, _mpGetClampedZoom());
  return { distM, bearingDeg, azDiff, absAzDiff, alphaTerrain, alphaBase: alphaTerrain, alphaTop: alphaTerrain, altGap, status, verdict, hSubj, hPhoto, hasElev, opt };
}

function _mpRenderDualPinCard() {
  const card = document.getElementById('mpDualPinCard');
  if (!card) return;
  const dual = _mpEvalPhotographerAlignment();
  if (!dual) {
    card.style.display = 'none';
    return;
  }
  card.style.display = 'block';
  const zoomX = _mpGetClampedZoom();
  const badgeText = dual.status === 'optimal'
    ? tr('🟢 ¡ALINEADO!', '🟢 ALIGNED!')
    : (dual.status === 'close' ? tr('🟡 Cercano', '🟡 Close') : tr('⚪ Sin alinear', '⚪ Off-axis'));
  const elevTxt = dual.hasElev
    ? `${Math.round(dual.hPhoto)} m → ${Math.round(dual.hSubj)} m`
    : tr('Terreno plano', 'Flat ground');
  const photoMapsUrl = `https://www.google.com/maps/search/?api=1&query=${mpState.photoLat.toFixed(6)},${mpState.photoLon.toFixed(6)}`;

  card.innerHTML = `
    <div class="mp-detail-head">
      <div class="mp-detail-title">📷 ${tr('Fotógrafo → 🎯 Artefacto', 'Photographer → 🎯 Subject')}</div>
      <span class="mp-fit-badge mp-fit-${dual.status}">${badgeText}</span>
    </div>
    <div class="mp-verdict-note">${dual.verdict}</div>
    <div class="mp-detail-grid">
      <div class="mp-metric-box">
        <div class="mp-metric-lbl">${tr('Distancia y Rumbo', 'Distance & Bearing')}</div>
        <div class="mp-metric-val">${_mpFmtDist(dual.distM)} · ${dual.bearingDeg.toFixed(1)}° ${_mpAzToCardinal(dual.bearingDeg)}</div>
        <div class="mp-metric-sub">🌙 Az ${mpState.moonAz.toFixed(1)}° (Δ ${dual.azDiff >= 0 ? '+' : ''}${dual.azDiff.toFixed(1)}°)</div>
      </div>
      <div class="mp-metric-box">
        <div class="mp-metric-lbl">${tr('Relieve vs Luna', 'Terrain vs Moon')}</div>
        <div class="mp-metric-val">${dual.alphaTerrain.toFixed(1)}° · 🌙 ${mpState.moonAlt.toFixed(1)}°</div>
        <div class="mp-metric-sub">⛰️ ${elevTxt}</div>
      </div>
    </div>
    <div style="font-size:0.72rem;color:#64748B;margin-bottom:8px;">🌕 ${tr(`Tamaño aparente tras el artefacto (${zoomX}x): `, `Apparent size behind subject (${zoomX}x): `)}<b>~${dual.opt.moonApparentM.toFixed(1)} m</b> (${dual.opt.moonPctFrame.toFixed(1)}% ${tr('encuadre', 'frame')})</div>
    <div class="mp-actions-row">
      <button type="button" class="mp-pdf-btn" onclick="openMpAlignFinderModal()">🔍 ${tr('Buscar fechas (60d)', 'Find dates (60d)')}</button>
      <button type="button" class="mp-gmaps-btn" onclick="window.open('${photoMapsUrl}', '_blank')">📍 ${tr('Ir al fotógrafo', 'Go to spot')}</button>
    </div>
    <button type="button" class="mp-chip-btn" style="width:100%;margin-top:7px;text-align:center;" onclick="clearMpPhotographerPin()">✕ ${tr('Quitar punto de fotógrafo', 'Clear photographer pin')}</button>
  `;
}

function _mpUpdateBottomHud() {
  const statusEl = document.getElementById('mpHudStatusText');
  const findBtn = document.getElementById('mpHudFindAlignBtn');
  const clearBtn = document.getElementById('mpHudClearPhotoBtn');
  if (!statusEl) return;

  const dual = _mpEvalPhotographerAlignment();
  if (dual) {
    if (findBtn) findBtn.style.display = 'inline-block';
    if (clearBtn) clearBtn.style.display = 'inline-block';
    const dot = dual.status === 'optimal' ? '🟢' : (dual.status === 'close' ? '🟡' : '📷→🎯');
    const altTxt = mpState.moonAlt < -0.5
      ? tr('Bajo horiz.', 'Below horiz.')
      : `ΔAz ${dual.azDiff >= 0 ? '+' : ''}${dual.azDiff.toFixed(1)}° · 🌙 ${mpState.moonAlt.toFixed(1)}°`;
    statusEl.textContent = `${dot} ${_mpFmtDist(dual.distM)} · ${altTxt}`;
  } else {
    if (findBtn) findBtn.style.display = 'none';
    if (clearBtn) clearBtn.style.display = 'none';
    const p = mpState.points[mpState.selectedIdx];
    const dot = p ? (p.fit.status === 'optimal' ? '🟢' : (p.fit.status === 'close' ? '🟡' : '⚪')) : '🌙';
    const dStr = p ? ` · ${_mpFmtDist(p.dist)}` : '';
    statusEl.textContent = `${dot} 🌙 ${mpState.moonIllum}% · Az ${mpState.moonAz.toFixed(0)}° · Alt ${mpState.moonAlt.toFixed(1)}°${dStr}`;
  }
}

function _mpComputeNextRiseBehindTarget() {
  const nowSec = Math.floor(Date.now() / 1000);
  const dual = _mpEvalPhotographerAlignment();

  if (dual && mpState.photoLat !== null && mpState.photoLon !== null) {
    const minAlt = Math.max(-0.35, dual.alphaTerrain - 0.35);
    const maxAlt = dual.alphaTerrain + 0.95;
    let found = null;
    const totalMins = 60 * 1440;
    for (let offM = 0; offM <= totalMins && !found; offM += 10) {
      const tSec = nowSec + offM * 60;
      const pos = getMoonAltAz(tSec, mpState.photoLat, mpState.photoLon);
      if (pos.alt < minAlt - 2.0 || pos.alt > maxAlt + 3.0) continue;
      if (Math.abs(_mpNorm180(pos.az - dual.bearingDeg)) <= 3.5) {
        let bestLocal = null;
        const startM = Math.max(0, offM - 10);
        const endM = Math.min(totalMins, offM + 10);
        for (let rm = startM; rm <= endM; rm += 1) {
          const rSec = nowSec + rm * 60;
          const rPos = getMoonAltAz(rSec, mpState.photoLat, mpState.photoLon);
          const rDiff = _mpNorm180(rPos.az - dual.bearingDeg);
          if (Math.abs(rDiff) <= 1.2 && rPos.alt >= minAlt && rPos.alt <= maxAlt) {
            const altErr = Math.abs(rPos.alt - dual.alphaTerrain);
            const score = Math.abs(rDiff) * 2.0 + altErr;
            if (!bestLocal || score < bestLocal.score) {
              const dm = _mpEpochToDateAndMins(rSec);
              const ph = _mpMoonPhaseInfo(rSec);
              const posAfter = getMoonAltAz(rSec + 300, mpState.photoLat, mpState.photoLon);
              bestLocal = {
                mode: 'dual',
                dateStr: dm.dateStr,
                mins: dm.mins,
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
    mpState.nextRiseMatch = found;
    return found;
  }

  if (!mpState.points || !mpState.points.length) {
    mpState.nextRiseMatch = null;
    return null;
  }
  let refIdx = mpState.selectedIdx;
  if (!mpState.userPickedPoint) {
    let bestIdx = mpState.points.length - 1;
    let bestAlpha = 9999;
    mpState.points.forEach((p, idx) => {
      const a = p.fit ? p.fit.alphaTerrain : 0;
      const eff = Math.max(0, a);
      if (eff < bestAlpha || (Math.abs(eff - bestAlpha) < 0.05 && idx > bestIdx)) {
        bestAlpha = eff;
        bestIdx = idx;
      }
    });
    refIdx = bestIdx;
  }
  const refPt = mpState.points[refIdx] || mpState.points[0];
  const refAlpha = refPt.fit ? refPt.fit.alphaTerrain : 0;
  const targetAlt = Math.max(0.1, refAlpha - 0.25);

  let foundSingle = null;
  let prevAlt = getMoonAltAz(nowSec, mpState.subjectLat, mpState.subjectLon).alt;
  const nowAfter = getMoonAltAz(nowSec + 300, mpState.subjectLat, mpState.subjectLon).alt;
  if (nowAfter > prevAlt && prevAlt >= targetAlt - 0.2 && prevAlt <= targetAlt + 0.9) {
    const dmNow = _mpEpochToDateAndMins(nowSec);
    const phNow = _mpMoonPhaseInfo(nowSec);
    const posNow = getMoonAltAz(nowSec, mpState.subjectLat, mpState.subjectLon);
    foundSingle = {
      mode: 'single',
      dateStr: dmNow.dateStr,
      mins: dmNow.mins,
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
      const pos = getMoonAltAz(tSec, mpState.subjectLat, mpState.subjectLon);
      if (prevAlt < targetAlt && pos.alt >= targetAlt) {
        let exactM = offM;
        for (let rm = Math.max(1, offM - 5); rm <= offM; rm++) {
          if (getMoonAltAz(nowSec + rm * 60, mpState.subjectLat, mpState.subjectLon).alt >= targetAlt) {
            exactM = rm;
            break;
          }
        }
        const exactSec = nowSec + exactM * 60;
        const exactPos = getMoonAltAz(exactSec, mpState.subjectLat, mpState.subjectLon);
        const dm = _mpEpochToDateAndMins(exactSec);
        const ph = _mpMoonPhaseInfo(exactSec);
        foundSingle = {
          mode: 'single',
          dateStr: dm.dateStr,
          mins: dm.mins,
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
  mpState.nextRiseMatch = foundSingle;
  return foundSingle;
}

function _mpRenderNextRiseHud() {
  const row = document.getElementById('mpHudNextRiseRow');
  const txt = document.getElementById('mpHudNextRiseText');
  const btn = document.getElementById('mpHudNextRiseGoBtn');
  if (!row || !txt || !btn) return;

  const m = mpState.nextRiseMatch;
  if (m) {
    row.style.display = 'flex';
    btn.style.display = 'inline-block';
    const dayLbl = _mpFormatDateShort(m.dateStr);
    const tStr = fmtMins(m.mins);
    const verb = m.rising ? tr('Sale tras 🎯', 'Rises behind 🎯') : tr('Pasa tras 🎯', 'Behind 🎯');
    const distTag = m.mode === 'single' ? ` (${_mpFmtDist(m.distM)})` : '';
    txt.textContent = `🌙 ${verb}: ${dayLbl} ${tStr}${distTag} · ${m.illum}%`;
  } else if (mpState.hasPhotographer) {
    const dual = _mpEvalPhotographerAlignment();
    row.style.display = 'flex';
    btn.style.display = 'none';
    const bStr = dual ? `${dual.bearingDeg.toFixed(0)}°` : '';
    txt.textContent = tr(`⚠️ Sin paso lunar tras 🎯 en 60d (${bStr})`, `⚠️ No Moon pass behind 🎯 in 60d (${bStr})`);
  } else {
    row.style.display = 'none';
  }
}

function jumpToMpNextRiseMatch() {
  const m = mpState.nextRiseMatch;
  if (!m) return;
  mpState.autoJumpNextRisePending = false;
  document.getElementById('mpInDate').value = m.dateStr;
  const clamped = Math.max(0, Math.min(1439, m.mins));
  document.getElementById('mpInTimeSlider').value = clamped;
  document.getElementById('mpInTime').value = fmtMins(clamped);
  if (m.mode === 'single' && typeof m.pointIdx === 'number' && !mpState.userPickedPoint) {
    mpState.selectedIdx = m.pointIdx;
  }
  _mpSyncAutoFromInputs();
  _mpRecalculate(true);
  _mpShowToast(`🌙 ${_mpFormatDateShort(m.dateStr)} ${fmtMins(clamped)}`);
}

function openMpAlignFinderModal() {
  const dual = _mpEvalPhotographerAlignment();
  if (!dual) {
    _mpShowToast(tr('Primero fija un 📷 Fotógrafo tocando el mapa', 'First set a 📷 Photographer by tapping the map'));
    return;
  }
  const summaryEl = document.getElementById('mpAlignFinderSummary');
  const listEl = document.getElementById('mpAlignFinderList');
  if (summaryEl) {
    summaryEl.textContent = `📷→🎯 ${_mpFmtDist(dual.distM)} · ${tr('Rumbo ', 'Bearing ')}${dual.bearingDeg.toFixed(1)}° ${_mpAzToCardinal(dual.bearingDeg)} · ${tr('Relieve ', 'Terrain ')}${dual.alphaTerrain.toFixed(1)}°`;
  }
  if (listEl) {
    listEl.innerHTML = `<div style="font-size:0.75rem;color:#64748B;padding:8px 0;">🔍 ${tr('Buscando alineaciones en los próximos 60 días...', 'Scanning alignments over the next 60 days...')}</div>`;
  }
  document.getElementById('mpAlignFinderModal')?.classList.add('open');

  setTimeout(() => {
    const matches = _mpFindUpcomingAlignments(dual, 60);
    if (!listEl) return;
    if (!matches.length) {
      listEl.innerHTML = `<div style="font-size:0.75rem;color:#64748B;padding:10px 4px;line-height:1.45;">${tr(
        `No se han encontrado alineaciones exactas en los próximos 60 días para este rumbo (${dual.bearingDeg.toFixed(0)}°). La Luna solo pasa por ciertos rangos de azimut. Prueba recolocar al fotógrafo.`,
        `No exact alignments found in the next 60 days for this bearing (${dual.bearingDeg.toFixed(0)}°). Try repositioning the photographer.`
      )}</div>`;
      return;
    }
    listEl.innerHTML = matches.map(m => `
      <div class="mp-align-item">
        <div class="mp-align-item-info">
          <div class="mp-align-item-title">${m.emoji} ${m.dateStr} · ${fmtMins(m.mins)} (${m.illum}%)</div>
          <div class="mp-align-item-sub">🌙 Az ${m.az.toFixed(1)}° (Δ${m.azDiff >= 0 ? '+' : ''}${m.azDiff.toFixed(1)}°) · Alt ${m.alt.toFixed(1)}°</div>
        </div>
        <button type="button" class="mp-align-go-btn" onclick="jumpToMpAlignment('${m.dateStr}',${m.mins})">⚡ ${tr('Ir', 'Go')}</button>
      </div>
    `).join('');
  }, 40);
}

function closeMpAlignFinderModal() {
  document.getElementById('mpAlignFinderModal')?.classList.remove('open');
}

function _mpFindUpcomingAlignments(dual, daysAhead) {
  const results = [];
  const baseDateStr = document.getElementById('mpInDate')?.value || getMadridNowParts().dateStr;
  const [by, bm, bd] = baseDateStr.split('-').map(Number);
  const startDt = new Date(Date.UTC(by, bm - 1, bd, 12, 0, 0));
  const minAlt = Math.max(-0.35, dual.alphaTerrain - 0.55);
  const maxAlt = dual.alphaTerrain + 2.2;

  for (let dayOff = 0; dayOff < daysAhead && results.length < 20; dayOff++) {
    const dt = new Date(startDt.getTime() + dayOff * 86400000);
    const dStr = `${dt.getUTCFullYear()}-${String(dt.getUTCMonth() + 1).padStart(2, '0')}-${String(dt.getUTCDate()).padStart(2, '0')}`;
    const dayEpoch0 = _mpLocalToEpoch(dStr, 0);

    let bestForDay = null;
    for (let m = 0; m < 1440; m += 10) {
      const pos = getMoonAltAz(dayEpoch0 + m * 60, mpState.photoLat, mpState.photoLon);
      if (pos.alt < minAlt - 2.0 || pos.alt > maxAlt + 3.0) continue;
      const diff = _mpNorm180(pos.az - dual.bearingDeg);
      if (Math.abs(diff) <= 3.5) {
        for (let rm = Math.max(0, m - 10); rm <= Math.min(1439, m + 10); rm += 2) {
          const rPos = getMoonAltAz(dayEpoch0 + rm * 60, mpState.photoLat, mpState.photoLon);
          const rDiff = _mpNorm180(rPos.az - dual.bearingDeg);
          if (Math.abs(rDiff) <= 1.2 && rPos.alt >= minAlt && rPos.alt <= maxAlt) {
            const altErr = Math.abs(rPos.alt - dual.alphaTerrain);
            const score = Math.abs(rDiff) * 2.0 + altErr;
            if (!bestForDay || score < bestForDay.score) {
              const ph = _mpMoonPhaseInfo(dayEpoch0 + rm * 60);
              bestForDay = { dateStr: dStr, mins: rm, az: rPos.az, alt: rPos.alt, azDiff: rDiff, illum: ph.illum, emoji: ph.emoji, score };
            }
          }
        }
      }
    }
    if (bestForDay) results.push(bestForDay);
  }
  return results;
}

function jumpToMpAlignment(dateStr, mins) {
  mpState.autoJumpNextRisePending = false;
  document.getElementById('mpInDate').value = dateStr;
  const clamped = Math.max(0, Math.min(1439, Math.round(mins)));
  document.getElementById('mpInTimeSlider').value = clamped;
  document.getElementById('mpInTime').value = fmtMins(clamped);
  _mpSyncAutoFromInputs();
  _mpRecalculate(true);
  closeMpAlignFinderModal();
  closeMpConfigSheet();
  _mpShowToast(`⚡ ${dateStr} ${fmtMins(clamped)}`);
}

function _mpEvalFit(pt, moonAlt) {
  const curvDrop = 0.87 * (pt.dist * pt.dist) / (2 * MP_EARTH_R);
  const hCam = pt.ptElev + 1.6;
  const alphaTerrain = Math.atan((pt.subjElev - curvDrop - hCam) / pt.dist) * 180.0 / Math.PI;

  if (moonAlt < -0.5) {
    return {
      status: 'off', alphaTerrain, alphaBase: alphaTerrain, alphaTop: alphaTerrain, gapDeg: Math.abs(moonAlt - alphaTerrain),
      verdict: tr('La Luna está por debajo del horizonte a esa hora.', 'The Moon is below the horizon at this time.')
    };
  }
  const lowBound = alphaTerrain - 0.35;
  const highBound = alphaTerrain + 0.85;
  if (moonAlt >= lowBound && moonAlt <= highBound) {
    return {
      status: 'optimal', alphaTerrain, alphaBase: alphaTerrain, alphaTop: alphaTerrain, gapDeg: 0,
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
      ? tr(`unos ${(moonAlt - alphaTerrain).toFixed(1)}° sobre el relieve`, `about ${(moonAlt - alphaTerrain).toFixed(1)}° above the terrain`)
      : tr(`unos ${(alphaTerrain - moonAlt).toFixed(1)}° aún tras el relieve`, `about ${(alphaTerrain - moonAlt).toFixed(1)}° still behind terrain`);
    return {
      status: 'close', alphaTerrain, alphaBase: alphaTerrain, alphaTop: alphaTerrain, gapDeg,
      verdict: tr(`Alineación cercana: la Luna quedará ${dirTxt} del artefacto.`, `Close alignment: the Moon will appear ${dirTxt} of the subject.`)
    };
  }
  const farTxt = moonAlt > highBound
    ? tr(`demasiado alta (+${(moonAlt - alphaTerrain).toFixed(1)}° sobre el relieve). Pulsa "⚡ Ir" o mueve la barra horaria.`, `too high (+${(moonAlt - alphaTerrain).toFixed(1)}° above terrain). Tap "⚡ Go" or adjust time.`)
    : tr(`aún oculta (-${(alphaTerrain - moonAlt).toFixed(1)}° tras el relieve). Pulsa "⚡ Ir" para ver cuándo sale.`, `still hidden (-${(alphaTerrain - moonAlt).toFixed(1)}° behind terrain). Tap "⚡ Go" for next rise.`);
  return { status: 'off', alphaTerrain, alphaBase: alphaTerrain, alphaTop: alphaTerrain, gapDeg, verdict: tr('Luna ', 'Moon ') + farTxt };
}

function _mpAutoPickBest() {
  if (mpState.userPickedPoint) return;
  let bestIdx = 0;
  let bestScore = 99999;
  mpState.points.forEach((p, idx) => {
    const rank = p.fit.status === 'optimal' ? 0 : (p.fit.status === 'close' ? 100 : 1000);
    const score = rank + p.fit.gapDeg;
    if (score < bestScore) { bestScore = score; bestIdx = idx; }
  });
  mpState.selectedIdx = bestIdx;
}

function _mpRecalculate(fitBounds) {
  const moonAz = mpState.moonAz;
  const safeAlt = mpState.moonAlt;
  const backAz = (moonAz + 180.0) % 360.0;

  mpState.points = MP_DISTANCES.map((dist, idx) => {
    const dest = _mpDestPoint(mpState.subjectLat, mpState.subjectLon, dist, backAz);
    const hasE = mpState.lastElevations && mpState.lastElevations.length === MP_DISTANCES.length + 1;
    const pt = {
      idx, dist, lat: dest.lat, lon: dest.lon,
      subjElev: hasE ? mpState.lastElevations[0] : 0,
      ptElev: hasE ? mpState.lastElevations[idx + 1] : 0,
      hasRealElev: !!hasE
    };
    pt.fit = _mpEvalFit(pt, safeAlt);
    return pt;
  });

  _mpAutoPickBest();
  _mpDrawOverlays(moonAz, fitBounds);
  _mpRenderDistStrip();
  _mpRenderDualPinCard();
  _mpRenderDetail();
  _mpUpdateBottomHud();
  _mpScheduleElevationFetch();
}

function _mpDrawOverlays(moonAz, fitBounds) {
  if (!mpState.map || typeof L === 'undefined') return;
  if (mpState.shootingPolyline) mpState.map.removeLayer(mpState.shootingPolyline);
  if (mpState.moonRayPolyline) mpState.map.removeLayer(mpState.moonRayPolyline);
  if (mpState.moonRayMarker) mpState.map.removeLayer(mpState.moonRayMarker);
  if (mpState.photoSightPolyline) { mpState.map.removeLayer(mpState.photoSightPolyline); mpState.photoSightPolyline = null; }
  if (mpState.photoSightLabel) { mpState.map.removeLayer(mpState.photoSightLabel); mpState.photoSightLabel = null; }
  mpState.pointMarkers.forEach(m => mpState.map.removeLayer(m));
  mpState.pointMarkers = [];

  const lineCoords = [[mpState.subjectLat, mpState.subjectLon], ...mpState.points.map(p => [p.lat, p.lon])];
  mpState.shootingPolyline = L.polyline(lineCoords, {
    color: '#38BDF8', weight: 3, dashArray: '7, 7', opacity: mpState.hasPhotographer ? 0.55 : 0.92
  }).addTo(mpState.map);

  const moonTip = _mpDestPoint(mpState.subjectLat, mpState.subjectLon, 450, moonAz);
  mpState.moonRayPolyline = L.polyline([[mpState.subjectLat, mpState.subjectLon], [moonTip.lat, moonTip.lon]], {
    color: '#FACC15', weight: 2.5, dashArray: '4, 6', opacity: 0.92
  }).addTo(mpState.map);

  mpState.moonRayMarker = L.marker([moonTip.lat, moonTip.lon], {
    interactive: false,
    icon: L.divIcon({
      className: '',
      html: `<div class="mp-moon-ray-icon">🌙 ${moonAz.toFixed(0)}° ${_mpAzToCardinal(moonAz)}</div>`,
      iconSize: [76, 20],
      iconAnchor: [38, 10]
    })
  }).addTo(mpState.map);

  const dual = _mpEvalPhotographerAlignment();
  if (dual && mpState.photoLat !== null && mpState.photoLon !== null) {
    const sightColor = dual.status === 'optimal' ? '#22C55E' : (dual.status === 'close' ? '#F59E0B' : '#38BDF8');
    mpState.photoSightPolyline = L.polyline([[mpState.photoLat, mpState.photoLon], [mpState.subjectLat, mpState.subjectLon]], {
      color: sightColor, weight: 4, opacity: 0.95
    }).addTo(mpState.map);

    const midLat = (mpState.photoLat + mpState.subjectLat) / 2.0;
    const midLon = (mpState.photoLon + mpState.subjectLon) / 2.0;
    const cls = dual.status === 'optimal' ? 'mp-sight-label aligned' : 'mp-sight-label';
    mpState.photoSightLabel = L.marker([midLat, midLon], {
      interactive: false,
      icon: L.divIcon({
        className: '',
        html: `<div class="${cls}">📷→🎯 ${_mpFmtDist(dual.distM)} · ${dual.bearingDeg.toFixed(0)}°</div>`,
        iconSize: [130, 22],
        iconAnchor: [65, 11]
      })
    }).addTo(mpState.map);
  }

  mpState.points.forEach((p, idx) => {
    const col = p.fit.status === 'optimal' ? '#16A34A' : (p.fit.status === 'close' ? '#D97706' : '#64748B');
    const isSel = idx === mpState.selectedIdx;
    const cm = L.circleMarker([p.lat, p.lon], {
      radius: isSel ? 9 : 6.5,
      color: isSel ? '#FFFFFF' : '#0F172A',
      weight: isSel ? 3 : 1.5,
      fillColor: col,
      fillOpacity: 0.95
    }).addTo(mpState.map);

    const lblText = p.dist >= 1000 ? `${p.dist / 1000}km` : `${p.dist}m`;
    cm.bindTooltip(lblText, { permanent: true, direction: 'right', offset: [8, 0], className: 'mp-pt-label' });
    cm.on('click', (ev) => {
      L.DomEvent.stopPropagation(ev);
      mpState.selectedIdx = idx;
      mpState.userPickedPoint = true;
      _mpDrawOverlays(moonAz, false);
      _mpRenderDistStrip();
      _mpRenderDetail();
      _mpUpdateBottomHud();
      _mpComputeNextRiseBehindTarget();
      _mpRenderNextRiseHud();
    });
    mpState.pointMarkers.push(cm);
  });

  if (fitBounds) {
    const allCoords = mpState.hasPhotographer && mpState.photoLat !== null ? [...lineCoords, [mpState.photoLat, mpState.photoLon]] : lineCoords;
    mpState.map.fitBounds(L.latLngBounds(allCoords), { padding: [36, 90], maxZoom: 16 });
  }
  _mpUpdatePointLabelsVisibility();
}

function _mpScheduleElevationFetch() {
  clearTimeout(mpState.elevTimer);
  const el = document.getElementById('mpElevStatus');
  if (el) el.textContent = tr('⛰️ Consultando relieve...', '⛰️ Fetching terrain...');
  mpState.elevTimer = setTimeout(_mpFetchElevations, 320);
}

async function _mpFetchElevations() {
  const seq = ++mpState.elevSeq;
  const includePhoto = mpState.hasPhotographer && mpState.photoLat !== null && mpState.photoLon !== null;
  const latList = [mpState.subjectLat, ...mpState.points.map(p => p.lat)];
  const lonList = [mpState.subjectLon, ...mpState.points.map(p => p.lon)];
  if (includePhoto) {
    latList.push(mpState.photoLat);
    lonList.push(mpState.photoLon);
  }
  const lats = latList.map(v => v.toFixed(5)).join(',');
  const lons = lonList.map(v => v.toFixed(5)).join(',');
  const expectedLen = MP_DISTANCES.length + 1 + (includePhoto ? 1 : 0);
  const statusEl = document.getElementById('mpElevStatus');
  try {
    const resp = await fetch(`https://api.open-meteo.com/v1/elevation?latitude=${lats}&longitude=${lons}`);
    if (!resp.ok) throw new Error('HTTP ' + resp.status);
    const json = await resp.json();
    if (seq !== mpState.elevSeq) return;
    if (Array.isArray(json.elevation) && json.elevation.length === expectedLen) {
      mpState.lastElevations = json.elevation.slice(0, MP_DISTANCES.length + 1).map(v => Number(v) || 0);
      if (includePhoto) {
        mpState.photoElevM = Number(json.elevation[MP_DISTANCES.length + 1]) || 0;
      }
      if (statusEl) statusEl.textContent = tr('⛰️ Relieve real (Open-Meteo)', '⛰️ Real terrain (Open-Meteo)');
      mpState.points.forEach((p, idx) => {
        p.subjElev = mpState.lastElevations[0];
        p.ptElev = mpState.lastElevations[idx + 1];
        p.hasRealElev = true;
        p.fit = _mpEvalFit(p, mpState.moonAlt);
      });
      _mpAutoPickBest();
      _mpDrawOverlays(mpState.moonAz, false);
      _mpRenderDistStrip();
      _mpRenderDualPinCard();
      _mpRenderDetail();
      _mpUpdateBottomHud();
      _mpComputeNextRiseBehindTarget();
      _mpRenderNextRiseHud();
      if (mpState.autoJumpNextRisePending) {
        mpState.autoJumpNextRisePending = false;
        const m = mpState.nextRiseMatch;
        if (m) {
          const curDate = document.getElementById('mpInDate')?.value || '';
          const curMins = parseInt(document.getElementById('mpInTimeSlider')?.value, 10) || 0;
          if (curDate !== m.dateStr || Math.abs(curMins - m.mins) > 1) {
            jumpToMpNextRiseMatch();
          }
        }
      }
      return;
    }
    throw new Error('Bad response');
  } catch (_e) {
    if (seq !== mpState.elevSeq) return;
    mpState.lastElevations = null;
    mpState.photoElevM = null;
    if (statusEl) statusEl.textContent = tr('⚠️ Sin relieve (terreno plano)', '⚠️ No terrain (flat ground)');
    _mpComputeNextRiseBehindTarget();
    _mpRenderNextRiseHud();
    if (mpState.autoJumpNextRisePending) {
      mpState.autoJumpNextRisePending = false;
      const m = mpState.nextRiseMatch;
      if (m) {
        const curDate = document.getElementById('mpInDate')?.value || '';
        const curMins = parseInt(document.getElementById('mpInTimeSlider')?.value, 10) || 0;
        if (curDate !== m.dateStr || Math.abs(curMins - m.mins) > 1) {
          jumpToMpNextRiseMatch();
        }
      }
    }
  }
}

function _mpRenderDistStrip() {
  const strip = document.getElementById('mpDistStrip');
  if (!strip) return;
  strip.innerHTML = '';
  mpState.points.forEach((p, idx) => {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'mp-dist-pill' + (idx === mpState.selectedIdx ? ' selected' : '');
    const lbl = p.dist >= 1000 ? (p.dist / 1000).toFixed(p.dist % 1000 === 0 ? 0 : 2).replace(/0$/, '') + ' km' : p.dist + ' m';
    btn.innerHTML = `<span class="mp-dot-ind mp-dot-${p.fit.status}"></span><span>${lbl}</span>`;
    btn.onclick = () => {
      mpState.selectedIdx = idx;
      mpState.userPickedPoint = true;
      _mpDrawOverlays(mpState.moonAz, false);
      _mpRenderDistStrip();
      _mpRenderDetail();
      _mpUpdateBottomHud();
      _mpComputeNextRiseBehindTarget();
      _mpRenderNextRiseHud();
      if (mpState.map) mpState.map.panTo([p.lat, p.lon], { animate: true });
    };
    strip.appendChild(btn);
  });
}

function _mpRenderDetail() {
  const card = document.getElementById('mpDetailCard');
  const p = mpState.points[mpState.selectedIdx];
  if (!card || !p) return;

  const zoomX = _mpGetClampedZoom();
  const opt = _mpComputeOptics(p.dist, zoomX);
  const previewDiamPx = Math.max(5, Math.min(42, Math.round((opt.moonPctFrame / 100.0) * 58)));

  const distLabel = p.dist >= 1000
    ? `${(p.dist / 1000).toFixed(p.dist % 1000 === 0 ? 0 : 2).replace(/0$/, '')} km (${p.dist} m)`
    : `${p.dist} m`;
  const fitText = p.fit.status === 'optimal'
    ? tr('🟢 Óptimo', '🟢 Optimal')
    : (p.fit.status === 'close' ? tr('🟡 Cercano', '🟡 Close') : tr('⚪ Desalineado', '⚪ Off-angle'));
  const elevTxt = p.hasRealElev
    ? `${Math.round(p.ptElev)} m → ${Math.round(p.subjElev)} m`
    : tr('Terreno plano', 'Flat ground');

  const coordsStr = `${p.lat.toFixed(5)}, ${p.lon.toFixed(5)}`;
  const mapsUrl = `https://www.google.com/maps/search/?api=1&query=${p.lat.toFixed(6)},${p.lon.toFixed(6)}`;

  card.innerHTML = `
    <div class="mp-detail-head">
      <div class="mp-detail-title">📍 ${distLabel}</div>
      <span class="mp-fit-badge mp-fit-${p.fit.status}">${fitText}</span>
    </div>
    <div class="mp-verdict-note">${p.fit.verdict}</div>
    <div class="mp-detail-grid">
      <div class="mp-metric-box">
        <div class="mp-metric-lbl">${tr('Relieve vs Luna', 'Terrain vs Moon')}</div>
        <div class="mp-metric-val">${p.fit.alphaTerrain.toFixed(1)}° · 🌙 ${mpState.moonAlt.toFixed(1)}°</div>
        <div class="mp-metric-sub">⛰️ ${elevTxt}</div>
      </div>
      <div class="mp-metric-box">
        <div class="mp-metric-lbl">${tr('Luna con Zoom ', 'Moon at Zoom ')}${zoomX}x (≈${opt.eqFocalMm} mm)</div>
        <div class="mp-metric-val">🌕 ~${opt.moonApparentM.toFixed(1)} m ${tr('detrás', 'behind')}</div>
        <div class="mp-metric-sub">${tr('Encuadre: ', 'Frame: ')}${Math.round(opt.sceneWidthM)} m (${opt.moonPctFrame.toFixed(1)}%)</div>
      </div>
    </div>
    <div class="mp-frame-lbl">
      <span>${tr(`Proporción de la Luna en el encuadre (${zoomX}x)`, `Moon scale in frame (${zoomX}x)`)}</span>
      <span>${opt.moonPctFrame.toFixed(1)}% · Az ${mpState.moonAz.toFixed(1)}°</span>
    </div>
    <div class="mp-frame-preview"><div class="mp-frame-moon" style="width:${previewDiamPx}px;height:${previewDiamPx}px;"></div></div>
    <div class="mp-coords-line">GPS: ${coordsStr}</div>
    <div class="mp-actions-row">
      <button type="button" class="mp-gmaps-btn" onclick="window.open('${mapsUrl}', '_blank')">📍 Google Maps</button>
      <button type="button" class="mp-pdf-btn" onclick="exportWebMoonPlannerPdf()">📄 ${tr('Exportar PDF', 'Export PDF')}</button>
    </div>
  `;
}

function exportWebMoonPlannerPdf() {
  closeMpSearchBox();
  closeMpSavedPlansModal();
  closeMpAlignFinderModal();
  closeMpConfigSheet();
  const headerEl = document.getElementById('mpPrintHeader');
  const bodyEl = document.getElementById('mpPrintBody');
  const p = mpState.points[mpState.selectedIdx] || mpState.points[0];
  if (!headerEl || !bodyEl || !p) return;

  const dateStr = document.getElementById('mpInDate')?.value || '';
  const timeStr = document.getElementById('mpInTime')?.value || '';
  const zoomX = _mpGetClampedZoom();
  const backAz = (mpState.moonAz + 180.0) % 360.0;
  const optSel = _mpComputeOptics(p.dist, zoomX);
  const statusLbl = (st) => st === 'optimal' ? tr('🟢 Óptimo', '🟢 Optimal')
    : (st === 'close' ? tr('🟡 Cercano', '🟡 Close') : tr('⚪ Desalineado', '⚪ Off-angle'));
  const distFmt = (d) => d >= 1000 ? `${(d / 1000).toFixed(d % 1000 === 0 ? 0 : 2).replace(/0$/, '')} km` : `${d} m`;
  const targetLabel = mpState.targetName
    ? `${_mpEsc(mpState.targetName)} (${mpState.subjectLat.toFixed(5)}, ${mpState.subjectLon.toFixed(5)})`
    : `${mpState.subjectLat.toFixed(5)}, ${mpState.subjectLon.toFixed(5)}`;
  const subjElevTxt = p.hasRealElev ? `${Math.round(p.subjElev)} m` : '—';

  headerEl.innerHTML = `
    <div class="mp-pdf-banner">
      <div>
        <h2>${tr('Minimal Weather Widget — Plan Foto Luna', 'Minimal Weather Widget — Moon Photo Plan')}</h2>
        <div class="mp-pdf-sub">${dateStr} · ${timeStr} · ${mpState.moonPhaseName} (${mpState.moonIllum}%)</div>
        <div class="mp-pdf-sub">${tr('Objetivo', 'Target')}: ${targetLabel} · ${tr('Cota', 'Elev')}: ${subjElevTxt} · Zoom: ${zoomX}x (≈${optSel.eqFocalMm} mm)</div>
      </div>
      <div class="mp-pdf-right">
        <div>Az ${mpState.moonAz.toFixed(1)}° ${_mpAzToCardinal(mpState.moonAz)} · Elev ${mpState.moonAlt.toFixed(1)}°</div>
        <div style="font-size:10px;color:#DBEAFE;">${tr('Línea disparo', 'Line bearing')}: ${backAz.toFixed(1)}°</div>
      </div>
    </div>`;

  const rowsHtml = mpState.points.map((pt, idx) => {
    const opt = _mpComputeOptics(pt.dist, zoomX);
    const elevStr = pt.hasRealElev ? `${Math.round(pt.ptElev)} m` : '—';
    return `<tr class="${idx === mpState.selectedIdx ? 'sel-row' : ''}">
      <td>${distFmt(pt.dist)}</td>
      <td>${statusLbl(pt.fit.status)}</td>
      <td>${elevStr}</td>
      <td>${pt.fit.alphaTerrain.toFixed(1)}°</td>
      <td>~${opt.moonApparentM.toFixed(1)} m</td>
      <td>${opt.moonPctFrame.toFixed(1)}%</td>
      <td>${pt.lat.toFixed(5)}, ${pt.lon.toFixed(5)}</td>
    </tr>`;
  }).join('');

  bodyEl.innerHTML = `
    <div class="mp-pdf-legend">
      <span>🟢 ${tr('Óptimo (relieve)', 'Optimal (terrain)')} &nbsp;·&nbsp; 🟡 ${tr('Cercano (±1,8°)', 'Close (±1.8°)')} &nbsp;·&nbsp; ⚪ ${tr('Desalineado', 'Off-angle')}</span>
      <span>${p.hasRealElev ? tr('Relieve real (Open-Meteo)', 'Real terrain (Open-Meteo)') : tr('Terreno plano', 'Flat ground')}</span>
    </div>
    <div class="mp-pdf-sel">
      <div style="display:flex;justify-content:space-between;font-weight:800;margin-bottom:4px;">
        <span>${tr('Punto seleccionado', 'Selected spot')}: ${distFmt(p.dist)} (${statusLbl(p.fit.status)})</span>
        <span style="color:#1D4ED8;">GPS: ${p.lat.toFixed(5)}, ${p.lon.toFixed(5)}</span>
      </div>
      <div style="margin-bottom:4px;">${p.fit.verdict}</div>
      <div>
        <b>${tr('Ángulo relieve', 'Terrain angle')}:</b> ${p.fit.alphaTerrain.toFixed(1)}° ·
        <b>${tr('Elev. Luna', 'Moon elev.')}:</b> ${mpState.moonAlt.toFixed(1)}° ·
        <b>${tr('Luna a', 'Moon at')} ${zoomX}x:</b> ~${optSel.moonApparentM.toFixed(1)} m (${optSel.moonPctFrame.toFixed(1)}% ${tr('del encuadre de', 'of')} ${Math.round(optSel.sceneWidthM)} m)
      </div>
      <div style="margin-top:3px;color:#2563EB;font-size:9.5px;">Google Maps: https://maps.google.com/?q=${p.lat.toFixed(6)},${p.lon.toFixed(6)}</div>
    </div>
    <table class="mp-pdf-table">
      <thead>
        <tr>
          <th>${tr('Dist.', 'Dist.')}</th>
          <th>${tr('Estado', 'Alignment')}</th>
          <th>${tr('Cota', 'Elev.')}</th>
          <th>${tr('Áng. rel.', 'Terr. ang.')}</th>
          <th>${tr('Luna (m)', 'Moon size')}</th>
          <th>${tr('Encuadre', 'Frame %')}</th>
          <th>${tr('Coordenadas GPS', 'GPS Coordinates')}</th>
        </tr>
      </thead>
      <tbody>${rowsHtml}</tbody>
    </table>
    <div class="mp-pdf-footer">${tr('Generado por Minimal Weather Widget · Relieve: Open-Meteo · Mapa: Esri / OSM', 'Generated by Minimal Weather Widget · Elevation: Open-Meteo · Map: Esri / OSM')}</div>
  `;

  document.body.classList.add('printing-moon-planner');
  const cleanup = () => {
    document.body.classList.remove('printing-moon-planner');
    window.removeEventListener('afterprint', cleanup);
    setTimeout(() => { if (mpState.map) { mpState.map.invalidateSize(); _mpUpdatePointLabelsVisibility(); } }, 150);
  };
  window.addEventListener('afterprint', cleanup);
  setTimeout(() => {
    if (mpState.map) {
      mpState.map.invalidateSize();
      const lineCoords = [[mpState.subjectLat, mpState.subjectLon], ...mpState.points.map(pt => [pt.lat, pt.lon])];
      mpState.map.fitBounds(L.latLngBounds(lineCoords), { padding: [22, 22], maxZoom: 15, animate: false });
      _mpUpdatePointLabelsVisibility();
    }
    setTimeout(() => {
      window.print();
      setTimeout(cleanup, 1500);
    }, 260);
  }, 120);
}






