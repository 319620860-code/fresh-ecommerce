'use strict';
/**
 * 销量预测的外生因子（镜像实现，与 Java 侧 DemandFactors + HttpWeatherFactor 同口径）：
 *  - 节令/周末：本地静态系数表，零外部依赖，永远可用；
 *  - 天气：启动时异步拉 wttr.in（容器可出网已实测），失败/超时则 available()=false，
 *    调用方必须如实上报 weatherEnabled=false——不允许把日期派生的常数说成真实天气。
 */
const https = require('https');

const CITY = process.env.FORECAST_WEATHER_CITY || 'Chengdu';
const TIMEOUT_MS = Number(process.env.FORECAST_WEATHER_TIMEOUT_MS) || 8000;
const REFRESH_MS = Number(process.env.FORECAST_WEATHER_REFRESH_MS) || 3600000;

/** 固定公历节假日/节令乘性因子（与 DemandFactors.HOLIDAY_FACTORS 一致） */
const HOLIDAY = {
  '01-01': 1.2, '02-14': 1.3, '03-08': 1.15,
  '05-01': 1.25, '05-02': 1.22, '05-03': 1.22, '05-04': 1.2, '05-05': 1.2,
  '06-01': 1.15, '06-10': 1.15, '09-10': 1.1,
  '10-01': 1.3, '10-02': 1.3, '10-03': 1.3, '10-04': 1.3, '10-05': 1.3, '10-06': 1.3, '10-07': 1.3,
  '12-24': 1.2, '12-25': 1.2, '12-31': 1.25
};
const FESTIVAL_LABEL = {
  '02-14': '情人节', '06-10': '端午', '10-01': '国庆', '12-24': '平安夜', '12-25': '圣诞', '12-31': '跨年'
};
/** 春节（农历，按近年公历近似区间，与 DemandFactors.SPRING_FESTIVAL 一致） */
const SPRING = {
  '2025-01-28': 1.45, '2025-01-29': 1.5, '2025-01-30': 1.5, '2025-01-31': 1.45,
  '2025-02-01': 1.4, '2025-02-02': 1.35,
  '2026-02-15': 1.45, '2026-02-16': 1.45, '2026-02-17': 1.5, '2026-02-18': 1.5,
  '2026-02-19': 1.45, '2026-02-20': 1.4, '2026-02-21': 1.35, '2026-02-22': 1.3,
  '2027-02-06': 1.45, '2027-02-07': 1.5, '2027-02-08': 1.5, '2027-02-09': 1.45
};

const mdOf = (ymd) => String(ymd).slice(5);

/** 某日节令因子（无则 1.0） */
function holidayFactor(ymd) {
  if (SPRING[ymd]) return SPRING[ymd];
  return HOLIDAY[mdOf(ymd)] || 1;
}

/** 某日节令备注（春节/情人节/节假日；无则空串） */
function holidayNote(ymd) {
  if (SPRING[ymd]) return '春节';
  return FESTIVAL_LABEL[mdOf(ymd)] || (HOLIDAY[mdOf(ymd)] ? '节假日' : '');
}

/** 周末小幅走高（与论文 4.1 的周期 7 口径一致） */
function weekendFactor(date) {
  const d = date.getDay();
  return d === 0 || d === 6 ? 1.08 : 1;
}

let weatherByDate = new Map();
let noteByDate = new Map();
let available = false;

function ymdOf(date) {
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/** 天气描述 → 需求乘性系数（启发式：恶劣天气推高线上即时配送需求） */
function classify(desc) {
  const d = String(desc || '').toLowerCase();
  if (d.includes('thunder') || d.includes('storm')) return 1.3;
  if (d.includes('heavy rain') || d.includes('torrential') || d.includes('violent')) return 1.25;
  if (d.includes('snow') || d.includes('sleet') || d.includes('blizzard') || d.includes('ice pellets')) return 1.2;
  if (d.includes('moderate rain') || d.includes('moderate or heavy')) return 1.15;
  if (d.includes('rain') || d.includes('drizzle') || d.includes('shower')) return 1.08;
  if (d.includes('fog') || d.includes('mist')) return 1.05;
  return 1;
}

function labelOf(desc) {
  const d = String(desc || '').toLowerCase();
  if (d.includes('thunder') || d.includes('storm')) return '雷雨';
  if (d.includes('heavy rain') || d.includes('torrential')) return '大雨';
  if (d.includes('snow') || d.includes('sleet') || d.includes('blizzard')) return '雪';
  if (d.includes('moderate rain')) return '中雨';
  if (d.includes('rain') || d.includes('drizzle') || d.includes('shower')) return '降雨';
  if (d.includes('fog') || d.includes('mist')) return '雾';
  return '';
}

function fetchJson(url) {
  return new Promise((resolve, reject) => {
    const req = https.get(url, { timeout: TIMEOUT_MS, headers: { 'User-Agent': 'curl/8.0' } }, (res) => {
      if (res.statusCode !== 200) {
        res.resume();
        return reject(new Error('HTTP ' + res.statusCode));
      }
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    });
    req.on('timeout', () => req.destroy(new Error('天气源超时')));
    req.on('error', reject);
  });
}

/** 拉取并缓存未来 3 天天气因子；失败只降级不抛错 */
async function refresh() {
  try {
    const raw = await fetchJson(`https://wttr.in/${encodeURIComponent(CITY)}?format=j1`);
    const root = JSON.parse(raw);
    const byDate = new Map();
    const notes = new Map();
    for (const day of root.weather || []) {
      const dateText = String(day.date || '');
      if (!dateText) continue;
      const maxC = Number(day.maxtempC != null ? day.maxtempC : 20);
      const minC = Number(day.mintempC != null ? day.mintempC : 10);
      let best = 1;
      let bestDesc = '';
      for (const h of day.hourly || []) {
        const desc = ((h.weatherDesc && h.weatherDesc[0] && h.weatherDesc[0].value) || '').toLowerCase();
        const f = classify(desc);
        if (f > best) { best = f; bestDesc = desc; }
      }
      if (maxC >= 35) best *= 1.08;
      else if (minC <= 0) best *= 1.06;
      best = Math.max(0.85, Math.min(1.4, Math.round(best * 100) / 100));
      byDate.set(dateText, best);
      notes.set(dateText, best !== 1 ? labelOf(bestDesc) : '');
    }
    weatherByDate = byDate;
    noteByDate = notes;
    available = byDate.size > 0;
    console.log(`[factors] 天气因子已刷新：${byDate.size} 天（城市 ${CITY}）`);
  } catch (e) {
    available = false;
    console.warn('[factors] 天气源不可用，预测降级为仅节令因子:', e.message);
  }
  return available;
}

let timer = null;
function start() {
  refresh();
  if (!timer) timer = setInterval(refresh, REFRESH_MS);
  if (timer && timer.unref) timer.unref();
}

/** 某日天气因子（无数据返回 1.0） */
function weatherFactor(ymd) {
  return weatherByDate.get(ymd) || 1;
}

function weatherNote(ymd) {
  return noteByDate.get(ymd) || '';
}

module.exports = {
  holidayFactor, holidayNote, weekendFactor, weatherFactor, weatherNote,
  available: () => available, refresh, start, ymdOf
};
