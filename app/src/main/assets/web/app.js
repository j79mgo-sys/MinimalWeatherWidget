// =========================================================================
// Minimal Weather Widget — Clon Web 1:1 de la App Android
// =========================================================================

const CACHE_MILLIS = 59 * 60 * 1000;
const UV_MIN_TO_SHOW = 3;
const DEFAULT_LUNAR_WINDOW_HOURS = 1.5;

let currentCity = localStorage.getItem('cfg_city') || '';
let currentLat = parseFloat(localStorage.getItem('cfg_lat'));
let currentLon = parseFloat(localStorage.getItem('cfg_lon'));
if (Number.isNaN(currentLat)) currentLat = null;
if (Number.isNaN(currentLon)) currentLon = null;

let lastSearchResults = [];
let lastWeatherData = null;
let lastTidesByDate = {};
let lastWidgetDays = [];
let dayHeaderIds = [];
let isLoading = false;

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
  const el = document.getElementById(id);
  if (el) el.style.display = 'none';
}

// Cerrar modales al pulsar fuera del contenido
document.addEventListener('click', (e) => {
  if (e.target && e.target.classList && e.target.classList.contains('modal')) {
    e.target.style.display = 'none';
  }
});

// =========================================================================
// ZONA HORARIA EUROPE/MADRID (Exacta para cálculos Sol/Luna igual que Java)
// =========================================================================
function getMadridOffsetHours(year, month, day) {
  try {
    const probe = new Date(Date.UTC(year, month - 1, day, 12, 0, 0));
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone: 'Europe/Madrid',
      timeZoneName: 'shortOffset'
    }).formatToParts(probe);
    const tzPart = parts.find(p => p.type === 'timeZoneName')?.value || 'GMT+1';
    const m = tzPart.match(/GMT([+-]\d+)(?::(\d+))?/i);
    if (m) {
      const h = parseInt(m[1], 10);
      const mins = m[2] ? parseInt(m[2], 10) : 0;
      return h >= 0 ? h + mins / 60 : h - mins / 60;
    }
  } catch (_e) {}
  // Respaldo horario verano UE (último domingo marzo a último domingo octubre)
  const lastSunday = (y, mZero) => {
    const d = new Date(Date.UTC(y, mZero + 1, 0));
    return d.getUTCDate() - d.getUTCDay();
  };
  const dstStart = Date.UTC(year, 2, lastSunday(year, 2), 1);
  const dstEnd = Date.UTC(year, 9, lastSunday(year, 9), 1);
  const cur = Date.UTC(year, month - 1, day, 12);
  return (cur >= dstStart && cur < dstEnd) ? 2 : 1;
}

function getMadridNowParts() {
  const now = new Date();
  const fmt = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Europe/Madrid',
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
  const dirs = ['N', 'NNE', 'NE', 'ENE', 'E', 'ESE', 'SE', 'SSE', 'S', 'SSO', 'SO', 'OSO', 'O', 'ONO', 'NO', 'NNO'];
  let idx = Math.round((az % 360) / 22.5) % 16;
  if (idx < 0) idx += 16;
  return `${az}° ${dirs[idx]}`;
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

async function fetchOpenMeteoTides(lat, lon) {
  const map = {};
  const coast = getNearestCoastPoint(lat, lon);
  if (!coast) return map;

  try {
    const url = `https://marine-api.open-meteo.com/v1/marine?latitude=${coast.marineLat}&longitude=${coast.marineLon}&hourly=sea_level_height_msl&timezone=Europe%2FMadrid&forecast_days=4`;
    const resp = await fetch(url);
    if (!resp.ok) return map;
    const json = await resp.json();
    const hourly = json.hourly;
    if (!hourly || !hourly.time || !hourly.sea_level_height_msl) return map;

    const times = hourly.time;
    const heights = hourly.sea_level_height_msl;
    const n = times.length;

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

      if (!map[eventDate]) map[eventDate] = [];
      const dup = map[eventDate].some(it => Math.abs(it.sortMinute - exactMins) < 120 && it.title === title);
      if (!dup) {
        map[eventDate].push({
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
  } catch (_e) {}
  return map;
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
// EMBALSES DE ESPAÑA (Mismos datos exactos de MainActivity.kt)
// =========================================================================
const SPAIN_RESERVOIRS_DATA = [
  {
    communityName: 'Andalucía',
    provinces: [
      { provinceName: 'Cádiz', reservoirs: [
        { name: 'Guadalcacín II', capacityHm3: 800.3, storedHm3: 312.0 },
        { name: 'Zahara - El Gastor', capacityHm3: 223.0, storedHm3: 78.5 },
        { name: 'Bornos', capacityHm3: 200.0, storedHm3: 72.0 },
        { name: 'Celemín', capacityHm3: 45.0, storedHm3: 18.2 },
        { name: 'Barbate', capacityHm3: 228.0, storedHm3: 64.0 }
      ]},
      { provinceName: 'Sevilla', reservoirs: [
        { name: 'José Torán', capacityHm3: 113.0, storedHm3: 48.0 },
        { name: 'El Pintado', capacityHm3: 213.0, storedHm3: 92.5 },
        { name: 'Gergal', capacityHm3: 35.0, storedHm3: 24.0 }
      ]},
      { provinceName: 'Málaga', reservoirs: [
        { name: 'La Viñuela', capacityHm3: 164.0, storedHm3: 35.2 },
        { name: 'Guadalhorce', capacityHm3: 126.0, storedHm3: 42.0 },
        { name: 'Conde de Guadalhorce', capacityHm3: 67.0, storedHm3: 28.5 }
      ]},
      { provinceName: 'Granada', reservoirs: [
        { name: 'Negratín', capacityHm3: 567.0, storedHm3: 195.0 },
        { name: 'Bermejales', capacityHm3: 102.0, storedHm3: 44.0 },
        { name: 'Rules', capacityHm3: 117.0, storedHm3: 65.0 }
      ]},
      { provinceName: 'Córdoba', reservoirs: [
        { name: 'Iznájar', capacityHm3: 981.0, storedHm3: 320.0 },
        { name: 'Bembézar', capacityHm3: 342.0, storedHm3: 145.0 },
        { name: 'San Rafael de Navallana', capacityHm3: 157.0, storedHm3: 82.0 }
      ]},
      { provinceName: 'Jaén', reservoirs: [
        { name: 'Tranco de Beas', capacityHm3: 498.0, storedHm3: 210.0 },
        { name: 'Guadalmena', capacityHm3: 400.0, storedHm3: 168.0 },
        { name: 'Jándula', capacityHm3: 56.0, storedHm3: 24.0 }
      ]},
      { provinceName: 'Huelva', reservoirs: [
        { name: 'Aracena', capacityHm3: 128.0, storedHm3: 85.0 },
        { name: 'Chanza', capacityHm3: 341.0, storedHm3: 210.0 }
      ]},
      { provinceName: 'Almería', reservoirs: [
        { name: 'Cuevas del Almanzora', capacityHm3: 159.0, storedHm3: 28.0 },
        { name: 'Benínar', capacityHm3: 69.0, storedHm3: 12.5 }
      ]}
    ]
  },
  {
    communityName: 'Madrid',
    provinces: [
      { provinceName: 'Madrid', reservoirs: [
        { name: 'El Atazar', capacityHm3: 425.0, storedHm3: 290.0 },
        { name: 'Valmayor', capacityHm3: 124.0, storedHm3: 88.0 },
        { name: 'Santillana', capacityHm3: 91.0, storedHm3: 68.0 },
        { name: 'El Pardo', capacityHm3: 47.0, storedHm3: 38.0 }
      ]}
    ]
  },
  {
    communityName: 'Castilla-La Mancha',
    provinces: [
      { provinceName: 'Guadalajara', reservoirs: [
        { name: 'Entrepeñas', capacityHm3: 835.0, storedHm3: 310.0 },
        { name: 'Buendía', capacityHm3: 1639.0, storedHm3: 480.0 },
        { name: 'Alcorlo', capacityHm3: 180.0, storedHm3: 115.0 }
      ]},
      { provinceName: 'Toledo', reservoirs: [
        { name: 'Cazalegas', capacityHm3: 10.0, storedHm3: 6.5 }
      ]},
      { provinceName: 'Ciudad Real', reservoirs: [
        { name: 'Gasset', capacityHm3: 39.0, storedHm3: 22.0 },
        { name: 'Torre de Abraham', capacityHm3: 183.0, storedHm3: 45.0 }
      ]}
    ]
  },
  {
    communityName: 'Cataluña',
    provinces: [
      { provinceName: 'Barcelona', reservoirs: [
        { name: 'Sau', capacityHm3: 151.0, storedHm3: 42.0 },
        { name: 'Susqueda', capacityHm3: 233.0, storedHm3: 78.0 }
      ]},
      { provinceName: 'Gerona', reservoirs: [
        { name: 'Boadella', capacityHm3: 61.0, storedHm3: 28.0 }
      ]},
      { provinceName: 'Lérida', reservoirs: [
        { name: 'Canelles', capacityHm3: 679.0, storedHm3: 245.0 },
        { name: 'Santa Ana', capacityHm3: 237.0, storedHm3: 110.0 }
      ]}
    ]
  },
  {
    communityName: 'Aragón',
    provinces: [
      { provinceName: 'Zaragoza', reservoirs: [
        { name: 'Mequinenza', capacityHm3: 1533.0, storedHm3: 980.0 },
        { name: 'Yesa', capacityHm3: 447.0, storedHm3: 210.0 }
      ]},
      { provinceName: 'Huesca', reservoirs: [
        { name: 'Mediano', capacityHm3: 436.0, storedHm3: 260.0 },
        { name: 'El Grado', capacityHm3: 400.0, storedHm3: 230.0 }
      ]}
    ]
  },
  {
    communityName: 'Comunidad Valenciana',
    provinces: [
      { provinceName: 'Valencia', reservoirs: [
        { name: 'Tous', capacityHm3: 379.0, storedHm3: 145.0 },
        { name: 'Loriguilla', capacityHm3: 73.0, storedHm3: 31.0 }
      ]},
      { provinceName: 'Alicante', reservoirs: [
        { name: 'Amadorio', capacityHm3: 16.0, storedHm3: 8.5 },
        { name: 'Tibi', capacityHm3: 4.0, storedHm3: 2.0 }
      ]}
    ]
  },
  {
    communityName: 'Castilla y León',
    provinces: [
      { provinceName: 'León', reservoirs: [
        { name: 'Riaño', capacityHm3: 651.0, storedHm3: 410.0 },
        { name: 'Barrios de Luna', capacityHm3: 308.0, storedHm3: 195.0 }
      ]},
      { provinceName: 'Burgos', reservoirs: [
        { name: 'Ebro', capacityHm3: 541.0, storedHm3: 320.0 }
      ]},
      { provinceName: 'Salamanca', reservoirs: [
        { name: 'Almendra', capacityHm3: 2648.0, storedHm3: 1420.0 }
      ]}
    ]
  }
];

function normalizeText(str) {
  return (str || '').toLowerCase().trim().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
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

function findProvinceDataForCity(city) {
  const cleanCity = normalizeText(city);
  for (const comm of SPAIN_RESERVOIRS_DATA) {
    for (const prov of comm.provinces) {
      const cleanProv = normalizeText(prov.provinceName);
      if (cleanCity.includes(cleanProv) || cleanProv.includes(cleanCity)) return prov;
    }
  }
  const cadizTowns = ['medina', 'sidonia', 'cadiz', 'jerez', 'chiclana', 'san fernando', 'tarifa', 'algeciras', 'puerto', 'rota', 'sanlucar', 'ubrique', 'conil'];
  if (cadizTowns.some(t => cleanCity.includes(t))) {
    return SPAIN_RESERVOIRS_DATA[0].provinces[0];
  }
  const alicanteTowns = ['javea', 'xabia', 'denia', 'benidorm', 'calpe', 'altea', 'elche', 'torrevieja', 'orihuela', 'alcoy'];
  if (alicanteTowns.some(t => cleanCity.includes(t))) {
    return SPAIN_RESERVOIRS_DATA.find(c => c.communityName === 'Comunidad Valenciana').provinces[1];
  }
  return SPAIN_RESERVOIRS_DATA[0].provinces[0];
}

function renderProvinceReservoirsCard(city) {
  const prov = findProvinceDataForCity(city);
  const titleEl = document.getElementById('embalsesCardTitle');
  const bodyEl = document.getElementById('embalsesBody');
  if (titleEl) titleEl.textContent = `💧 Embalses (${prov.provinceName})`;
  if (!bodyEl) return;

  let html = '';
  for (const res of prov.reservoirs) {
    const pct = getReservoirPct(res);
    const status = getReservoirStatus(pct);
    html += `
      <div class="reservoir-item">
        <div class="reservoir-title">• ${res.name}: ${res.storedHm3} hm³ (${pct}%)</div>
        <div class="reservoir-status">${status} (Capacidad: ${res.capacityHm3} hm³)</div>
        <div class="reservoir-bar-track"><div class="reservoir-bar-fill" style="width:${pct}%;"></div></div>
      </div>
    `;
  }
  bodyEl.innerHTML = html;
}

function openReservoirsExplorer() {
  renderReservoirsCommunities();
  openModal('modalEmbalses');
}

function renderReservoirsCommunities() {
  document.getElementById('embalsesModalTitle').textContent = '💧 Selecciona Comunidad Autónoma';
  const body = document.getElementById('embalsesModalBody');
  body.innerHTML = SPAIN_RESERVOIRS_DATA.map((c, idx) => `
    <button class="btn-secondary" style="text-align:left;" onclick="renderReservoirsProvinces(${idx})">
      🗺️ ${c.communityName}
    </button>
  `).join('');
}

function renderReservoirsProvinces(commIdx) {
  const comm = SPAIN_RESERVOIRS_DATA[commIdx];
  document.getElementById('embalsesModalTitle').textContent = `📍 ${comm.communityName} - Provincia`;
  const body = document.getElementById('embalsesModalBody');
  body.innerHTML = comm.provinces.map((p, pIdx) => `
    <button class="btn-secondary" style="text-align:left;" onclick="renderReservoirsList(${commIdx}, ${pIdx})">
      💧 ${p.provinceName}
    </button>
  `).join('') + `<button class="btn-submit" style="margin-top:6px;" onclick="renderReservoirsCommunities()">← Volver</button>`;
}

function renderReservoirsList(commIdx, provIdx) {
  const comm = SPAIN_RESERVOIRS_DATA[commIdx];
  const prov = comm.provinces[provIdx];
  document.getElementById('embalsesModalTitle').textContent = `🌊 Embalses en ${prov.provinceName}`;
  const body = document.getElementById('embalsesModalBody');
  let html = '';
  for (const res of prov.reservoirs) {
    const pct = getReservoirPct(res);
    const status = getReservoirStatus(pct);
    html += `
      <div class="settings-card">
        <div style="font-weight:700; color:#1A202C;">🌊 ${res.name}</div>
        <div style="font-size:0.8rem; color:#4A5568;">Agua: ${res.storedHm3} hm³ / ${res.capacityHm3} hm³ (${pct}%) • ${status}</div>
        <div class="reservoir-bar-track" style="margin-left:0; height:10px;">
          <div class="reservoir-bar-fill" style="width:${pct}%;"></div>
        </div>
      </div>
    `;
  }
  html += `<button class="btn-submit" style="margin-top:6px;" onclick="renderReservoirsProvinces(${commIdx})">← Volver</button>`;
  body.innerHTML = html;
}

// =========================================================================
// TARJETAS PLEGABLES (Estado guardado igual que en MainActivity.kt)
// =========================================================================
function initCollapsibleCards() {
  const specs = [
    { key: 'card_open_warnings', body: 'warningsBody', arrow: 'warningsArrow', def: false },
    { key: 'card_open_reservoirs', body: 'embalsesBody', arrow: 'embalsesArrow', def: false },
    { key: 'card_open_earthquakes', body: 'earthquakesBody', arrow: 'earthquakesArrow', def: false },
    { key: 'card_open_chart_24h', body: 'chart24hBody', arrow: 'chart24hArrow', def: true }
  ];
  for (const s of specs) {
    const isOpen = getBoolCfg(s.key, s.def);
    const bodyEl = document.getElementById(s.body);
    const arrowEl = document.getElementById(s.arrow);
    if (bodyEl) bodyEl.style.display = isOpen ? 'block' : 'none';
    if (arrowEl) arrowEl.textContent = isOpen ? '▼' : '▶';
  }
}

function toggleCollapsibleCard(prefKey, bodyId, arrowId) {
  const bodyEl = document.getElementById(bodyId);
  const arrowEl = document.getElementById(arrowId);
  if (!bodyEl) return;
  const willOpen = bodyEl.style.display === 'none';
  bodyEl.style.display = willOpen ? 'block' : 'none';
  if (arrowEl) arrowEl.textContent = willOpen ? '▼' : '▶';
  localStorage.setItem(prefKey, String(willOpen));
  if (willOpen && bodyId === 'chart24hBody' && lastWeatherData) {
    drawForecast24hChart(lastWeatherData);
  }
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
  initApp();
  window.addEventListener('scroll', onWindowScrollHighlightDay, { passive: true });
  window.addEventListener('resize', () => {
    if (lastWeatherData && getBoolCfg('card_open_chart_24h', true)) {
      drawForecast24hChart(lastWeatherData);
    }
  });
  if (window.matchMedia) {
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
      if (lastWeatherData && getStrCfg('widget_theme_mode', 'light') === 'system') {
        renderAllFromData(lastWeatherData, lastTidesByDate);
      }
    });
  }
});

function initApp() {
  initCollapsibleCards();
  updateStarIconState();
  renderFavoritesListInModal();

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

  const cacheKey = `om_cache_${currentLat.toFixed(3)}_${currentLon.toFixed(3)}`;
  const cacheTime = parseInt(localStorage.getItem('om_cache_time') || '0', 10);
  const cacheLoc = localStorage.getItem('om_cache_key') || '';
  const nowMs = Date.now();

  if (!forceRefresh && cacheLoc === cacheKey && (nowMs - cacheTime) < CACHE_MILLIS) {
    try {
      const cachedData = JSON.parse(localStorage.getItem('om_cache_json') || 'null');
      const cachedTides = JSON.parse(localStorage.getItem('om_cache_tides') || '{}');
      const cachedTimeStr = localStorage.getItem('om_cache_time_str') || '--:--';
      if (cachedData && cachedData.hourly && cachedData.daily) {
        document.getElementById('headerTime').textContent = `Act.: ${cachedTimeStr}`;
        document.getElementById('wTime').textContent = cachedTimeStr;
        lastWeatherData = cachedData;
        lastTidesByDate = cachedTides || {};
        renderAllFromData(cachedData, lastTidesByDate);
        return;
      }
    } catch (_e) {}
  }

  setLoadingState(true);
  try {
    const url = `https://api.open-meteo.com/v1/forecast?latitude=${currentLat}&longitude=${currentLon}&current=temperature_2m,weather_code,uv_index,precipitation&hourly=temperature_2m,precipitation,precipitation_probability,weather_code,wind_speed_10m,wind_gusts_10m,wind_direction_10m,uv_index&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,wind_speed_10m_max,wind_gusts_10m_max,wind_direction_10m_dominant,sunrise,sunset,uv_index_max&timezone=Europe%2FMadrid&forecast_days=7`;
    const [resWeather, tidesMap] = await Promise.all([
      fetch(url),
      fetchOpenMeteoTides(currentLat, currentLon)
    ]);
    const data = await resWeather.json();
    if (!data || !data.hourly || !data.daily) {
      throw new Error('Respuesta incompleta de Open-Meteo');
    }

    const nowStr = new Date().toLocaleTimeString('es-ES', { hour: '2-digit', minute: '2-digit' });
    localStorage.setItem('om_cache_key', cacheKey);
    localStorage.setItem('om_cache_time', String(Date.now()));
    localStorage.setItem('om_cache_time_str', nowStr);
    localStorage.setItem('om_cache_json', JSON.stringify(data));
    localStorage.setItem('om_cache_tides', JSON.stringify(tidesMap));

    document.getElementById('headerTime').textContent = `Act.: ${nowStr}`;
    document.getElementById('wTime').textContent = nowStr;

    lastWeatherData = data;
    lastTidesByDate = tidesMap;
    renderAllFromData(data, tidesMap);
    checkImminentRainWeb(data);
  } catch (e) {
    console.error('Error al cargar datos:', e);
    showToast('Error al actualizar los datos meteorológicos');
  } finally {
    setLoadingState(false);
  }
}

function renderAllFromData(data, tidesMap) {
  document.getElementById('currentCityLabel').textContent = currentCity;
  updateStarIconState();
  renderWidgetScrollable(data);
  renderWarningsCard(data);
  renderProvinceReservoirsCard(currentCity);
  loadEarthquakesForCurrentLocation(false);
  drawForecast24hChart(data);
  render168HoursTimeline(data, tidesMap);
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
  const alphaPct = Math.max(0, Math.min(100, getNumCfg('widget_bg_alpha_pct', 100)));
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
  const daysLetters = ['D', 'L', 'M', 'X', 'J', 'V', 'S'];
  const nowHour = nowParts.hour;
  const nowMins = nowParts.hour * 60 + nowParts.minute;

  const optMinT = getNumCfg('outdoor_temp_opt_min', 10);
  const optMaxT = getNumCfg('outdoor_temp_opt_max', 24);
  const rainOptMax = getNumCfg('outdoor_rain_opt_max', 0);
  const windOptMax = getNumCfg('outdoor_wind_opt_max', 25);
  const uvOptMax = getNumCfg('outdoor_uv_opt_max', 5);

  lastWidgetDays = [];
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
    const rawGoodMoon = riseGood || setGood;
    const isGoodMoon = (d === 0 && rawGoodMoon)
      ? ((riseGood && moonData.riseTotalMins >= nowMins) || (setGood && moonData.setTotalMins >= nowMins))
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

    // Fila 3: Lluvia (sin píldora, paraguas azul + litros redondeados)
    const roundedRain = Math.round(rainMm);
    const rainHtml = roundedRain >= 1
      ? `${renderUmbrellaSvg(palette.rainBlue)}<span style="color:${palette.rainBlue};">${roundedRain}</span>`
      : '&nbsp;';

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

    const colHtml = `
      <div class="widget-col" style="${colBgStyle}" onclick="scrollToDayIndex(${d})" title="Ir al detalle de este día">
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
      </div>
    `;

    if (d < 4) row1Html += colHtml;
    else row2Html += colHtml;
  }

  row2Html += `<div class="widget-col" style="visibility:hidden; pointer-events:none;"></div>`;
  document.getElementById('widgetRow1').innerHTML = row1Html;
  document.getElementById('widgetRow2').innerHTML = row2Html;
}

// =========================================================================
// 2. TARJETA DE AVISOS METEOROLÓGICOS (Clon de createAemetWarningsCard)
// =========================================================================
function renderWarningsCard(data) {
  const card = document.getElementById('cardWarnings');
  const body = document.getElementById('warningsBody');
  if (!card || !body || !data || !data.daily) return;

  const daysFull = ['Domingo', 'Lunes', 'Martes', 'Miércoles', 'Jueves', 'Viernes', 'Sábado'];
  const warnings = [];
  const checkDays = Math.min(3, data.daily.time.length);

  for (let i = 0; i < checkDays; i++) {
    const dateStr = data.daily.time[i];
    const { year, month, day } = parseYmd(dateStr);
    const dow = new Date(Date.UTC(year, month - 1, day)).getUTCDay();
    const label = i === 0 ? 'Hoy' : (i === 1 ? 'Mañana' : `${daysFull[dow]} ${day}`);

    const maxT = Math.round(data.daily.temperature_2m_max[i] ?? 20);
    const minT = Math.round(data.daily.temperature_2m_min[i] ?? 10);
    const rain = data.daily.precipitation_sum[i] ?? 0;
    const wind = Math.round(data.daily.wind_speed_10m_max ? (data.daily.wind_speed_10m_max[i] ?? 0) : 0);
    const gust = Math.round(data.daily.wind_gusts_10m_max ? (data.daily.wind_gusts_10m_max[i] ?? 0) : 0);
    const code = data.daily.weather_code[i] ?? 0;

    const reasons = [];
    if (gust >= 70 || wind >= 50) reasons.push(`🌬️ Viento fuerte (rachas ${gust || wind} km/h)`);
    if (rain >= 20) reasons.push(`🌧️ Lluvia intensa (${rain.toFixed(1)} l/m²)`);
    if (code >= 95) reasons.push(`⛈️ Riesgo de tormenta`);
    if (maxT >= 38) reasons.push(`🔥 Calor extremo (${maxT}°C)`);
    if (minT <= 0) reasons.push(`❄️ Heladas (${minT}°C)`);

    if (reasons.length > 0) {
      warnings.push({ label, reasons });
    }
  }

  card.classList.remove('card-warnings-ok', 'card-warnings-alert');
  if (warnings.length === 0) {
    card.classList.add('card-warnings-ok');
    body.innerHTML = `
      <div style="font-size:0.88rem; font-weight:700; color:#276749; margin-bottom:3px;">🟢 Sin avisos meteorológicos adversos</div>
      <div style="font-size:0.8rem; color:#4A5568;">No se detectan fenómenos adversos destacables para esta ubicación en los próximos días (datos Open-Meteo).</div>
    `;
  } else {
    card.classList.add('card-warnings-alert');
    body.innerHTML = warnings.map(w => `
      <div style="margin-bottom:6px;">
        <div style="font-size:0.86rem; font-weight:700; color:#C53030;">⚠️ ${w.label}</div>
        <div style="font-size:0.8rem; color:#2D3748; padding-left:10px;">${w.reasons.join('<br/>')}</div>
      </div>
    `).join('');
  }
}

// =========================================================================
// 3. GRÁFICO PRÓXIMAS 24 HORAS (Clon Canvas de Forecast24hChartView.kt)
// =========================================================================
function drawForecast24hChart(data) {
  const canvas = document.getElementById('forecast24hCanvas');
  if (!canvas || !data || !data.hourly) return;
  const bodyEl = document.getElementById('chart24hBody');
  if (bodyEl && bodyEl.style.display === 'none') return;

  const nowParts = getMadridNowParts();
  const points = [];
  for (let i = 0; i < data.hourly.time.length && points.length < 24; i++) {
    const tStr = data.hourly.time[i];
    const dateStr = tStr.substring(0, 10);
    const hr = parseInt(tStr.substring(11, 13), 10) || 0;
    if (dateStr < nowParts.dateStr) continue;
    if (dateStr === nowParts.dateStr && hr < nowParts.hour) continue;
    points.push({
      hourLabel: `${String(hr).padStart(2, '0')}h`,
      tempC: data.hourly.temperature_2m[i] ?? 0,
      rainMm: data.hourly.precipitation[i] ?? 0
    });
  }
  if (points.length < 2) return;

  const dpr = window.devicePixelRatio || 1;
  const cssW = canvas.clientWidth || 340;
  const cssH = 148;
  canvas.width = Math.round(cssW * dpr);
  canvas.height = Math.round(cssH * dpr);
  const ctx = canvas.getContext('2d');
  ctx.scale(dpr, dpr);
  ctx.clearRect(0, 0, cssW, cssH);

  const padLeft = 16, padRight = 16, padTop = 24, padBottom = 22;
  const chartW = Math.max(1, cssW - padLeft - padRight);
  const chartH = Math.max(1, cssH - padTop - padBottom);
  const bottomY = padTop + chartH;

  // Líneas guía horizontales
  ctx.strokeStyle = '#E2E8F0';
  ctx.lineWidth = 1;
  [padTop, padTop + chartH * 0.5, bottomY].forEach(y => {
    ctx.beginPath();
    ctx.moveTo(padLeft, y);
    ctx.lineTo(padLeft + chartW, y);
    ctx.stroke();
  });

  const minT = Math.min(...points.map(p => p.tempC));
  const maxT = Math.max(...points.map(p => p.tempC));
  const rangeT = Math.max(2, maxT - minT);
  const maxRain = Math.max(2, ...points.map(p => p.rainMm));
  const stepX = chartW / (points.length - 1);

  // 1. Barras azules de lluvia
  const barW = Math.max(4, Math.min(14, stepX * 0.58));
  const rainMaxH = chartH * 0.42;
  ctx.fillStyle = '#63B3ED';
  points.forEach((p, i) => {
    if (p.rainMm > 0) {
      const cx = padLeft + i * stepX;
      const bh = Math.max(4, (p.rainMm / maxRain) * rainMaxH);
      roundRect(ctx, cx - barW / 2, bottomY - bh, barW, bh, 3);
      ctx.fill();
    }
  });

  // 2. Curva suave de temperatura + relleno degradado
  const xs = points.map((_, i) => padLeft + i * stepX);
  const ys = points.map(p => bottomY - 6 - ((p.tempC - minT) / rangeT) * (chartH - 14));

  const grad = ctx.createLinearGradient(0, padTop, 0, bottomY);
  grad.addColorStop(0, 'rgba(246, 173, 85, 0.27)');
  grad.addColorStop(1, 'rgba(246, 173, 85, 0.02)');

  ctx.beginPath();
  ctx.moveTo(xs[0], ys[0]);
  for (let i = 0; i < points.length - 1; i++) {
    const midX = (xs[i] + xs[i + 1]) * 0.5;
    ctx.bezierCurveTo(midX, ys[i], midX, ys[i + 1], xs[i + 1], ys[i + 1]);
  }
  ctx.lineTo(xs[xs.length - 1], bottomY);
  ctx.lineTo(xs[0], bottomY);
  ctx.closePath();
  ctx.fillStyle = grad;
  ctx.fill();

  ctx.beginPath();
  ctx.moveTo(xs[0], ys[0]);
  for (let i = 0; i < points.length - 1; i++) {
    const midX = (xs[i] + xs[i + 1]) * 0.5;
    ctx.bezierCurveTo(midX, ys[i], midX, ys[i + 1], xs[i + 1], ys[i + 1]);
  }
  ctx.strokeStyle = '#DD6B20';
  ctx.lineWidth = 2.4;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.stroke();

  // 3. Puntos destacados (actual, máxima, mínima)
  let maxIdx = 0, minIdx = 0;
  points.forEach((p, i) => {
    if (p.tempC > points[maxIdx].tempC) maxIdx = i;
    if (p.tempC < points[minIdx].tempC) minIdx = i;
  });
  const keyIndices = [...new Set([0, maxIdx, minIdx])];
  ctx.font = 'bold 10.5px sans-serif';
  ctx.textAlign = 'center';

  for (const idx of keyIndices) {
    const cx = xs[idx], cy = ys[idx];
    ctx.fillStyle = '#FFFFFF';
    ctx.beginPath(); ctx.arc(cx, cy, 4.5, 0, Math.PI * 2); ctx.fill();
    ctx.fillStyle = '#DD6B20';
    ctx.beginPath(); ctx.arc(cx, cy, 3.2, 0, Math.PI * 2); ctx.fill();

    const labelY = (idx === minIdx && idx !== maxIdx)
      ? Math.min(bottomY - 4, cy + 14)
      : Math.max(13, cy - 8);
    const safeX = Math.max(padLeft + 10, Math.min(cssW - padRight - 10, cx));
    ctx.fillStyle = '#2D3748';
    ctx.fillText(`${Math.round(points[idx].tempC)}°`, safeX, labelY);
  }

  // Etiqueta lluvia máxima
  let maxRainIdx = -1;
  points.forEach((p, i) => {
    if (maxRainIdx === -1 || p.rainMm > points[maxRainIdx].rainMm) maxRainIdx = i;
  });
  if (maxRainIdx >= 0 && points[maxRainIdx].rainMm >= 0.1) {
    const r = points[maxRainIdx].rainMm;
    const rText = r >= 10 ? `${Math.round(r)}l` : `${r.toFixed(1)}l`;
    const rx = Math.max(padLeft + 16, Math.min(cssW - padRight - 16, xs[maxRainIdx]));
    const bh = Math.max(4, (r / maxRain) * rainMaxH);
    ctx.font = 'bold 9.5px sans-serif';
    ctx.fillStyle = '#1D4ED8';
    ctx.fillText(`☂${rText}`, rx, bottomY - bh - 4);
  }

  // 4. Eje X (cada ~4h)
  ctx.font = '10px sans-serif';
  ctx.fillStyle = '#718096';
  const tickStep = Math.max(1, Math.floor(points.length / 6));
  for (let i = 0; i < points.length; i += tickStep) {
    const tx = Math.max(padLeft + 10, Math.min(cssW - padRight - 10, xs[i]));
    ctx.fillText(points[i].hourLabel, tx, cssH - 5);
  }
}

function roundRect(ctx, x, y, w, h, r) {
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.arcTo(x + w, y, x + w, y + h, r);
  ctx.arcTo(x + w, y + h, x, y + h, r);
  ctx.arcTo(x, y + h, x, y, r);
  ctx.arcTo(x, y, x + w, y, r);
  ctx.closePath();
}

// =========================================================================
// 4. TIMELINE HORARIA + SOL + LUNA + MAREAS + BARRA RÁPIDA DE 7 DÍAS
// =========================================================================
function formatLiters(rainMm) {
  if (!rainMm || rainMm < 0.05) return '';
  if (rainMm >= 10) return `${Math.round(rainMm)} l`;
  if (Math.abs(rainMm - Math.round(rainMm)) < 0.05) return `${Math.round(rainMm)} l`;
  return `${rainMm.toFixed(1)} l`;
}

function render168HoursTimeline(data, tidesMap) {
  const hourly = data.hourly;
  const daily = data.daily;
  const daysFull = ['Domingo', 'Lunes', 'Martes', 'Miércoles', 'Jueves', 'Viernes', 'Sábado'];
  const nowParts = getMadridNowParts();
  const todayDateStr = nowParts.dateStr;
  const tomorrowDateStr = addDaysYmd(todayDateStr, 1);
  const currentMinuteOfDay = nowParts.hour * 60 + nowParts.minute;
  const nearCoast = getNearestCoastPoint(currentLat, currentLon) !== null;
  const lunarWindow = getLunarPhotoWindow();

  const mapByDay = {};
  for (let i = 0; i < hourly.time.length; i++) {
    const tStr = hourly.time[i];
    if (!tStr) continue;
    const dateStr = tStr.substring(0, 10);
    const hr = parseInt(tStr.substring(11, 13), 10) || 0;
    if (dateStr < todayDateStr) continue;
    if (dateStr === todayDateStr && hr < nowParts.hour) continue;

    if (!mapByDay[dateStr]) mapByDay[dateStr] = [];

    const temp = Math.round(hourly.temperature_2m[i] ?? 0);
    const rain = hourly.precipitation[i] ?? 0;
    const wind = Math.round(hourly.wind_speed_10m[i] ?? 0);
    const windDir = hourly.wind_direction_10m ? (hourly.wind_direction_10m[i] ?? 0) : 0;
    const uv = Math.round(hourly.uv_index ? (hourly.uv_index[i] ?? 0) : 0);
    const icon = wmoToEmoji(hourly.weather_code[i] ?? 0);
    const arrow = degToArrow(windDir);
    const bars = windBars(wind);

    const sunStatic = calculateSunTimesStatic(dateStr, currentLat, currentLon);
    const isDaylight = hr >= sunStatic.sunriseHour && hr <= sunStatic.sunsetHour;
    const outdoorBadge = isDaylight ? `🏃${evaluateSportsTrafficLight(temp, wind, rain, uv)}` : '';

    const tempColor = temp >= 35 ? '#E53E3E' : (temp <= 10 ? '#3182CE' : '#2D3748');
    const windColor = bars.includes('|||') ? '#E53E3E' : '#718096';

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
      outdoorBadge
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

    // 1. Sol (Open-Meteo si está disponible, o fórmula estática idéntica a MainActivity)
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

    // 2. Luna (cálculo preciso J2000 + ventana configurable idéntica a Android)
    const moon = calculateAccurateMoonData(dateStr, currentLat, currentLon);
    if (moon.riseTotalMins >= 0) {
      const isRiseGood = lunarWindow.isMoonriseGood(moon.riseTotalMins, sunsetMins);
      items.push({
        sortMinute: moon.riseTotalMins, isAstro: true, isMoon: true, isTide: false, isGoodPhoto: isRiseGood,
        dateStr, timeStr: moon.riseTimeStr, iconEmoji: moon.phaseEmoji,
        title: isRiseGood ? 'Salida Luna (📷 ¡Óptima!)' : 'Salida de la Luna',
        details: `Azimut: ${moon.riseAzimuth}° • ${moon.phaseName} (${moon.illumination}%)`
      });
    }
    if (moon.setTotalMins >= 0) {
      const isSetGood = lunarWindow.isMoonsetGood(moon.setTotalMins, sunriseMins);
      items.push({
        sortMinute: moon.setTotalMins, isAstro: true, isMoon: true, isTide: false, isGoodPhoto: isSetGood,
        dateStr, timeStr: moon.setTimeStr, iconEmoji: moon.phaseEmoji,
        title: isSetGood ? 'Puesta Luna (📷 ¡Óptima!)' : 'Puesta de la Luna',
        details: `Fase: ${moon.phaseName} (${moon.illumination}%)`
      });
    }

    // 3. Mareas (solo en costa <= 15 km, igual que MainActivity.kt)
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

    for (const it of visibleItems) {
      if (it.isAstro) {
        const cls = it.isGoodPhoto ? 'good-photo' : ((it.isMoon || it.isTide) ? 'special-green' : '');
        const titleColor = it.isGoodPhoto ? '#2B6CB0' : ((it.isMoon || it.isTide) ? '#276749' : '#2D3748');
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
        html += `
          <div class="timeline-row">
            <div class="tl-hour">${it.timeStr}</div>
            <div class="tl-icon">${it.icon}</div>
            <div class="tl-temp" style="color:${it.tempColor};">${it.temp}°</div>
            <div class="tl-wind" style="color:${it.windColor};">${it.windStr}</div>
            <div class="tl-uv">${it.uv >= UV_MIN_TO_SHOW ? 'UV' + it.uv : ''}</div>
            <div class="tl-rain">${it.rainLiters}</div>
            <div class="tl-outdoor">${it.outdoorBadge}</div>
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
  if (clean.toLowerCase().startsWith('mañana')) return 'Mañ';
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
    <button class="day-nav-chip ${i === 0 ? 'active' : ''}" id="dayChip_${i}" onclick="scrollToDayIndex(${i})">
      ${formatShortDayChipLabel(d.dayLabel)}
    </button>
  `).join('');
}

function highlightDayChip(activeIdx) {
  for (let i = 0; i < dayHeaderIds.length; i++) {
    const chip = document.getElementById(`dayChip_${i}`);
    if (chip) chip.classList.toggle('active', i === activeIdx);
  }
}

function scrollToDayIndex(idx) {
  const targetId = dayHeaderIds[idx];
  if (!targetId) return;
  const el = document.getElementById(targetId);
  if (!el) return;
  const stickyH = (document.getElementById('stickyHeader')?.offsetHeight || 150) + 6;
  const topY = el.getBoundingClientRect().top + window.scrollY - stickyH;
  window.scrollTo({ top: Math.max(0, topY), behavior: 'smooth' });
  highlightDayChip(idx);
}

function onWindowScrollHighlightDay() {
  if (dayHeaderIds.length === 0) return;
  const stickyH = (document.getElementById('stickyHeader')?.offsetHeight || 150) + 18;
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

  let riseDetailsStr = 'No hay salida de la luna este día';
  if (moon.riseTotalMins >= 0) {
    const sec = moon.startOfDayEpochSec + moon.riseTotalMins * 60;
    const { alt, az } = getMoonAltAz(sec, currentLat, currentLon);
    const altSign = alt >= 0 ? `+${Math.round(alt)}°` : `${Math.round(alt)}°`;
    const azDeg = Number.isNaN(az) ? 90 : Math.round(az);
    riseDetailsStr = `${moon.riseTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: ${altSign}`;
  }

  let setDetailsStr = 'No hay puesta de la luna este día';
  if (moon.setTotalMins >= 0) {
    const sec = moon.startOfDayEpochSec + moon.setTotalMins * 60;
    const { alt, az } = getMoonAltAz(sec, currentLat, currentLon);
    const altSign = alt >= 0 ? `+${Math.round(alt)}°` : `${Math.round(alt)}°`;
    const azDeg = Number.isNaN(az) ? 270 : Math.round(az);
    setDetailsStr = `${moon.setTimeStr}  •  ${azimuthToCardinal(azDeg)}  •  Elevación: ${altSign}`;
  }

  const civilDusk = (sun.sunsetTotalMins + 30) % 1440;
  const nauticalDusk = (sun.sunsetTotalMins + 60) % 1440;
  const civilDawn = (sun.sunriseTotalMins - 30 + 1440) % 1440;
  const nauticalDawn = (sun.sunriseTotalMins - 60 + 1440) % 1440;

  document.getElementById('lunarModalTitle').textContent = `📷 Detalle Fotografía Lunar — ${currentCity}`;
  document.getElementById('lunarModalBody').innerHTML = `
    <div style="font-size:0.84rem; color:#718096; margin-bottom:10px; text-transform:capitalize;">${formattedDay}</div>
    <div class="lunar-phase-card">
      <div style="font-size:2rem;">${moon.phaseEmoji}</div>
      <div style="font-size:0.95rem; font-weight:700; color:#276749;">${moon.phaseName} — ${moon.illumination}% Iluminada</div>
    </div>
    <div class="lunar-detail-block">
      <div class="lunar-detail-title">🌅 Salida de la Luna (Moonrise)</div>
      <div class="lunar-detail-val">${riseDetailsStr}</div>
    </div>
    <div class="lunar-detail-block">
      <div class="lunar-detail-title">🌇 Puesta de la Luna (Moonset)</div>
      <div class="lunar-detail-val">${setDetailsStr}</div>
    </div>
    <div style="font-size:0.88rem; font-weight:700; color:#2B6CB0; margin:10px 0 6px 0;">✨ Ventanas Óptimas de Luz Ambiente (Crepúsculos)</div>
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
  // Sección 1: Widget
  document.getElementById('cfgWidgetWindGust').checked = getBoolCfg('widget_show_wind_gust', true);
  const theme = getStrCfg('widget_theme_mode', 'light');
  document.querySelectorAll('input[name="cfgWidgetTheme"]').forEach(r => { r.checked = (r.value === theme); });
  const alpha = Math.round(getNumCfg('widget_bg_alpha_pct', 100));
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
  document.getElementById('cfgImminentRain').checked = getBoolCfg('notif_imminent_rain_enabled', false);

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
  localStorage.setItem('notif_imminent_rain_enabled', String(imminentRain));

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
    renderAllFromData(lastWeatherData, lastTidesByDate);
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
  document.getElementById('tomorrowAlertsTitle').textContent = `📋 Avisos para Mañana (${currentCity || 'Sin ubicación'})`;
  const body = document.getElementById('tomorrowAlertsBody');
  if (alerts.length === 0) {
    body.innerHTML = `<div style="color:#276749; font-weight:600;">✅ No se activa ninguno de tus avisos configurados para mañana.</div>`;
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
  if (!getBoolCfg('notif_imminent_rain_enabled', false)) return;
  if (isInQuietHoursWeb()) return;
  const lastMs = parseInt(localStorage.getItem('imminent_rain_last_ms') || '0', 10);
  if (Date.now() - lastMs < 3 * 60 * 60 * 1000) return;

  const nowParts = getMadridNowParts();
  let maxRain = 0;
  let firstRainHour = null;
  for (let delta = 1; delta <= 2; delta++) {
    let targetDate = nowParts.dateStr;
    let targetH = nowParts.hour + delta;
    if (targetH >= 24) {
      targetH -= 24;
      targetDate = addDaysYmd(targetDate, 1);
    }
    const prefix = `${targetDate}T${String(targetH).padStart(2, '0')}:`;
    const idx = data.hourly.time.findIndex(t => t.startsWith(prefix));
    if (idx >= 0) {
      const r = data.hourly.precipitation[idx] ?? 0;
      if (r >= 0.4) {
        if (firstRainHour === null) firstRainHour = `${String(targetH).padStart(2, '0')}:00`;
        maxRain = Math.max(maxRain, r);
      }
    }
  }
  if (firstRainHour !== null) {
    localStorage.setItem('imminent_rain_last_ms', String(Date.now()));
    const msg = `☔ Lluvia próxima en ${currentCity}: prevista hacia las ${firstRainHour} (${maxRain.toFixed(1)} l/m²)`;
    showToast(msg);
    if ('Notification' in window && Notification.permission === 'granted') {
      try { new Notification(`☔ Lluvia próxima en ${currentCity}`, { body: `Se prevé lluvia hacia las ${firstRainHour} (${maxRain.toFixed(1)} l/m²).` }); } catch (_e) {}
    }
  }
}

// =========================================================================
// 7. MATRIZ DEPORTES AL AIRE LIBRE (🏃) — Clon 1:1 de Android
// =========================================================================
function openSportsModal() {
  document.getElementById('cfgOptMinT').value = getNumCfg('outdoor_temp_opt_min', 10);
  document.getElementById('cfgOptMaxT').value = getNumCfg('outdoor_temp_opt_max', 24);
  document.getElementById('cfgRedMinT').value = getNumCfg('outdoor_temp_red_min', 4);
  document.getElementById('cfgRedMaxT').value = getNumCfg('outdoor_temp_red_max', 31);
  document.getElementById('cfgWindOptMax').value = getNumCfg('outdoor_wind_opt_max', 25);
  document.getElementById('cfgWindRedMax').value = getNumCfg('outdoor_wind_red_max', 40);
  document.getElementById('cfgUvOptMax').value = getNumCfg('outdoor_uv_opt_max', 5);
  document.getElementById('cfgUvRedMax').value = getNumCfg('outdoor_uv_red_max', 7);
  document.getElementById('cfgRainOptMax').value = getNumCfg('outdoor_rain_opt_max', 0);
  document.getElementById('cfgRainRedMax').value = getNumCfg('outdoor_rain_red_max', 1.5);
  openModal('modalSports');
}

function saveSportsConfig() {
  localStorage.setItem('outdoor_temp_opt_min', document.getElementById('cfgOptMinT').value);
  localStorage.setItem('outdoor_temp_opt_max', document.getElementById('cfgOptMaxT').value);
  localStorage.setItem('outdoor_temp_red_min', document.getElementById('cfgRedMinT').value);
  localStorage.setItem('outdoor_temp_red_max', document.getElementById('cfgRedMaxT').value);
  localStorage.setItem('outdoor_wind_opt_max', document.getElementById('cfgWindOptMax').value);
  localStorage.setItem('outdoor_wind_red_max', document.getElementById('cfgWindRedMax').value);
  localStorage.setItem('outdoor_uv_opt_max', document.getElementById('cfgUvOptMax').value);
  localStorage.setItem('outdoor_uv_red_max', document.getElementById('cfgUvRedMax').value);
  localStorage.setItem('outdoor_rain_opt_max', document.getElementById('cfgRainOptMax').value);
  localStorage.setItem('outdoor_rain_red_max', document.getElementById('cfgRainRedMax').value);
  closeModal('modalSports');
  if (lastWeatherData) renderAllFromData(lastWeatherData, lastTidesByDate);
  showToast('Matriz de configuración guardada');
}

function evaluateSportsTrafficLight(temp, wind, rain, uv) {
  const optMinT = getNumCfg('outdoor_temp_opt_min', 10);
  const optMaxT = getNumCfg('outdoor_temp_opt_max', 24);
  const redMinT = getNumCfg('outdoor_temp_red_min', 4);
  const redMaxT = getNumCfg('outdoor_temp_red_max', 31);
  const windOptMax = getNumCfg('outdoor_wind_opt_max', 25);
  const windRedMax = getNumCfg('outdoor_wind_red_max', 40);
  const rainOptMax = getNumCfg('outdoor_rain_opt_max', 0);
  const rainRedMax = getNumCfg('outdoor_rain_red_max', 1.5);
  const uvOptMax = getNumCfg('outdoor_uv_opt_max', 5);
  const uvRedMax = getNumCfg('outdoor_uv_red_max', 7);

  const tLvl = (temp >= optMinT && temp <= optMaxT) ? 2 : ((temp >= redMinT && temp <= redMaxT) ? 1 : 0);
  const rLvl = (rain <= rainOptMax) ? 2 : ((rain <= rainRedMax) ? 1 : 0);
  const wLvl = (wind <= windOptMax) ? 2 : ((wind <= windRedMax) ? 1 : 0);
  const uvLvl = (uv <= uvOptMax) ? 2 : ((uv <= uvRedMax) ? 1 : 0);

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
  renderFavoritesListInModal();
  if (lastSearchResults.length > 0) renderSearchResultsList(lastSearchResults);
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
    { timeout: 8000, enableHighAccuracy: true }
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
  if (!results || results.length === 0) {
    container.innerHTML = `<div style="font-size:0.84rem; color:#718096; padding:4px;">No se encontraron municipios.</div>`;
    return;
  }
  container.innerHTML = results.map(r => {
    const admin1 = r.admin1 ? `, ${r.admin1}` : '';
    const country = r.country ? ` (${r.country})` : '';
    const fav = isTownFavorite(r.name);
    const objStr = JSON.stringify({ name: r.name, lat: r.latitude, lon: r.longitude }).replace(/"/g, '&quot;');
    return `
      <div style="display:flex; justify-content:space-between; align-items:center; gap:8px; padding:8px 10px; background:#F7FAFC; border:1px solid #E2E8F0; border-radius:8px; cursor:pointer;" onclick="selectTown(${objStr})">
        <div style="flex:1; min-width:0;">
          <span style="font-weight:700; color:#2B6CB0;">${escapeHtml(r.name)}</span>
          <span style="font-size:0.78rem; color:#718096;">${escapeHtml(admin1 + country)}</span>
        </div>
        <button style="background:none; border:none; cursor:pointer; font-size:1.15rem;" onclick="event.stopPropagation(); toggleFavoriteTown(${objStr})">${fav ? '⭐' : '☆'}</button>
      </div>
    `;
  }).join('');
}

function renderFavoritesListInModal() {
  const container = document.getElementById('favoritesList');
  if (!container) return;
  const list = getFavoriteTowns();
  if (list.length === 0) {
    container.innerHTML = `<div style="font-size:0.84rem; color:#718096;">No tienes ubicaciones favoritas guardadas.</div>`;
    return;
  }
  container.innerHTML = list.map(t => {
    const isCur = t.name.toLowerCase().trim() === currentCity.toLowerCase().trim();
    const objStr = JSON.stringify(t).replace(/"/g, '&quot;');
    const safeName = t.name.replace(/'/g, "\\'");
    return `
      <div style="display:flex; justify-content:space-between; align-items:center; padding:8px 10px; background:${isCur ? '#EBF8FF' : '#FFFFFF'}; border:1px solid ${isCur ? '#BEE3F8' : '#E2E8F0'}; border-radius:8px;">
        <div style="cursor:pointer; flex:1; font-weight:700; color:${isCur ? '#2B6CB0' : '#2D3748'};" onclick="selectTown(${objStr})">⭐ ${escapeHtml(t.name)}</div>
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

async function fetchQuakesFromEmscWeb(scope, lat, lon, radiusKm) {
  const startIso = new Date(Date.now() - 7 * 86400 * 1000).toISOString().split('.')[0];
  let url = `https://www.seismicportal.eu/fdsnws/event/1/query?format=json&limit=35&orderby=time&start=${encodeURIComponent(startIso)}`;
  if (scope === 'nearby') {
    const deg = Math.max(0.5, radiusKm / 111.0).toFixed(3);
    url += `&lat=${lat.toFixed(4)}&lon=${lon.toFixed(4)}&maxradius=${deg}&minmag=1.5`;
  } else if (scope === 'spain') {
    url += '&minlat=27.0&maxlat=44.5&minlon=-19.0&maxlon=5.0&minmag=1.5';
  } else {
    url += '&minmag=4.5';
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
    if (Number.isNaN(mag) || Number.isNaN(eLat) || Number.isNaN(eLon)) continue;
    const depthKm = p.depth != null ? Math.abs(Number(p.depth)) : Math.abs(Number(coords[2] || 0));
    const tStr = String(p.time || '');
    const tMs = Date.parse(tStr.endsWith('Z') || tStr.includes('+') ? tStr : `${tStr}Z`);
    if (Number.isNaN(tMs)) continue;
    const dist = haversineKmWeb(lat, lon, eLat, eLon);
    if (scope === 'nearby' && dist > radiusKm * 1.05) continue;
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

async function fetchQuakesFromUsgsWeb(scope, lat, lon, radiusKm) {
  const startIso = new Date(Date.now() - 7 * 86400 * 1000).toISOString().split('.')[0];
  let url = `https://earthquake.usgs.gov/fdsnws/event/1/query?format=geojson&limit=35&orderby=time&starttime=${encodeURIComponent(startIso)}`;
  if (scope === 'nearby') {
    url += `&latitude=${lat.toFixed(4)}&longitude=${lon.toFixed(4)}&maxradiuskm=${radiusKm}&minmagnitude=1.5`;
  } else if (scope === 'spain') {
    url += '&minlatitude=27.0&maxlatitude=44.5&minlongitude=-19.0&maxlongitude=5.0&minmagnitude=1.5';
  } else {
    url += '&minmagnitude=4.5';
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
    if (Number.isNaN(mag) || Number.isNaN(eLat) || Number.isNaN(eLon) || Number.isNaN(tMs)) continue;
    const dist = haversineKmWeb(lat, lon, eLat, eLon);
    if (scope === 'nearby' && dist > radiusKm * 1.05) continue;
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
  const metaSig = `${scope}_${radiusKm}_${lat.toFixed(1)}_${lon.toFixed(1)}`;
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
    result = await fetchQuakesFromEmscWeb(scope, lat, lon, radiusKm);
  } catch (_emscErr) {
    try {
      result = await fetchQuakesFromUsgsWeb(scope, lat, lon, radiusKm);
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

  // Actualizar indicador discreto del widget y avisos con los eventos cercanos
  if (scope === 'nearby') {
    updateWebWidgetQuakeBadge(res.events);
    checkNearbyQuakeNotifWeb(res.events);
  } else {
    const nearbyRes = await fetchEarthquakesWeb('nearby', currentLat, currentLon, forceRefresh);
    updateWebWidgetQuakeBadge(nearbyRes.events);
    checkNearbyQuakeNotifWeb(nearbyRes.events);
  }

  if (!listEl) return;
  const radiusKm = Math.round(getNumCfg('notif_quake_radius_km', 300));
  if (!res.events || res.events.length === 0) {
    const msg = scope === 'nearby'
      ? `Sin terremotos registrados en los últimos 7 días en un radio de ${radiusKm} km.`
      : (scope === 'spain'
        ? 'Sin terremotos registrados en España en los últimos 7 días.'
        : 'Sin terremotos M≥4.5 disponibles en este momento.');
    listEl.innerHTML = `<div style="font-size:0.82rem; color:#4A5568; padding:4px 2px;">${msg}</div>`;
    return;
  }

  const sub = scope === 'nearby'
    ? `Últimos 7 días • Radio ${radiusKm} km • Fuente: ${res.source}`
    : (scope === 'spain'
      ? `Últimos 7 días • España y entorno • Fuente: ${res.source}`
      : `Últimos 7 días • Mundo (M ≥ 4.5) • Fuente: ${res.source}`);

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
  const bodyEl = document.getElementById('earthquakesBody');
  const arrowEl = document.getElementById('earthquakesArrow');
  if (bodyEl) bodyEl.style.display = 'block';
  if (arrowEl) arrowEl.textContent = '▼';
  localStorage.setItem('card_open_earthquakes', 'true');
  const card = document.getElementById('cardEarthquakes');
  if (card) {
    const stickyH = (document.getElementById('stickyHeader')?.offsetHeight || 150) + 6;
    const topY = card.getBoundingClientRect().top + window.scrollY - stickyH;
    window.scrollTo({ top: Math.max(0, topY), behavior: 'smooth' });
  }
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

