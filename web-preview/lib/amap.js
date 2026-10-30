'use strict';
/**
 * 高德 Web 服务（REST）封装：地理编码 + 驾车路径规划。
 * Key 只读环境变量 AMAP_WEB_KEY，不出现在任何 API 响应里；未配置/失败时返回 null，
 * 调用方回退本地直线距离与估算 ETA。
 */
const GEO_URL = process.env.AMAP_WEB_GEO_URL || 'https://restapi.amap.com/v3/geocode/geo';
const ROUTE_URL = process.env.AMAP_WEB_ROUTE_URL || 'https://restapi.amap.com/v5/direction/driving';
const TIMEOUT_MS = Number(process.env.AMAP_WEB_TIMEOUT_MS) || 4500;
const KEY = process.env.AMAP_WEB_KEY || '';
const MAX_GEO = 1000;
const MAX_ROUTE = 500;
const MAX_POINTS = 800;

const geoCache = new Map();
const routeCache = new Map();

function enabled() {
  return !!KEY;
}

function readCache(cache, key) {
  const hit = cache.get(key);
  if (!hit) return null;
  if (hit.expireAt < Date.now()) {
    cache.delete(key);
    return null;
  }
  return hit.value;
}

function writeCache(cache, key, value, max, ttlMs) {
  if (cache.size >= max) cache.clear();
  cache.set(key, { value, expireAt: Date.now() + ttlMs });
}

async function getJson(base, params) {
  const url = base + '?' + new URLSearchParams(params).toString();
  const resp = await fetch(url, { signal: AbortSignal.timeout(TIMEOUT_MS) });
  if (!resp.ok) throw new Error('HTTP ' + resp.status);
  const data = await resp.json();
  if (String(data.status) !== '1') {
    throw new Error('infocode=' + data.infocode + ', info=' + data.info);
  }
  return data;
}

async function geocode(address) {
  const text = String(address || '').trim().replace(/\s+/g, '');
  if (!enabled() || !text) return null;
  const cached = readCache(geoCache, text);
  if (cached) return cached;
  try {
    const data = await getJson(GEO_URL, { key: KEY, address: text });
    const first = Array.isArray(data.geocodes) ? data.geocodes[0] : null;
    if (!first || !first.location) return null;
    // 省/市/区县级只能给出行政区中心点，配送定位误差过大，按解析失败处理
    const level = String(first.level || '');
    if (!level || ['国家', '省', '市', '区县', '开发区', '未知'].includes(level)) return null;
    const [lng, lat] = String(first.location).split(',').map(Number);
    if (!Number.isFinite(lng) || !Number.isFinite(lat)) return null;
    const point = {
      longitude: lng,
      latitude: lat,
      formattedAddress: first.formatted_address || text,
      source: 'amap'
    };
    writeCache(geoCache, text, point, MAX_GEO, 24 * 3600 * 1000);
    return point;
  } catch (e) {
    console.warn('[amap] geocode failed:', e.message);
    return null;
  }
}

function appendPolyline(target, raw) {
  if (!raw) return;
  for (const seg of String(raw).split(';')) {
    const parts = seg.split(',');
    if (parts.length !== 2) continue;
    const lng = Number(parts[0]);
    const lat = Number(parts[1]);
    if (!Number.isFinite(lng) || !Number.isFinite(lat)) continue;
    const last = target[target.length - 1];
    if (!last || last[0] !== lng || last[1] !== lat) target.push([lng, lat]);
  }
}

async function driving(fromLng, fromLat, toLng, toLat) {
  if (!enabled()) return null;
  const cacheKey = [fromLng, fromLat, toLng, toLat].map((v) => Number(v).toFixed(5)).join(',');
  const cached = readCache(routeCache, cacheKey);
  if (cached) return cached;
  try {
    const data = await getJson(ROUTE_URL, {
      key: KEY,
      origin: `${fromLng},${fromLat}`,
      destination: `${toLng},${toLat}`,
      show_fields: 'cost,polyline'
    });
    const path = data && data.route && Array.isArray(data.route.paths) ? data.route.paths[0] : null;
    if (!path) return null;
    const distance = Number(path.distance);
    const durationSec = Number(path.cost && path.cost.duration);
    if (!(distance > 0) || !(durationSec > 0)) return null;
    let polyline = [];
    for (const step of path.steps || []) appendPolyline(polyline, step.polyline);
    if (polyline.length > MAX_POINTS) {
      const stride = Math.ceil(polyline.length / MAX_POINTS);
      const sampled = [];
      for (let i = 0; i < polyline.length; i += stride) sampled.push(polyline[i]);
      sampled.push(polyline[polyline.length - 1]);
      polyline = sampled;
    }
    if (!polyline.length) return null;
    const result = {
      distanceKm: Math.round(distance / 10) / 100,
      durationMinutes: Math.ceil(durationSec / 60),
      source: 'amap',
      polyline
    };
    writeCache(routeCache, cacheKey, result, MAX_ROUTE, 5 * 60 * 1000);
    return result;
  } catch (e) {
    console.warn('[amap] driving failed:', e.message);
    return null;
  }
}

module.exports = { enabled, geocode, driving };
