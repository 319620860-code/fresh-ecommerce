'use strict';
/**
 * 冷链覆盖判定：由系统按「城市 + 区县」对照配送区域表得出，不再采信用户勾选。
 *
 * 区域表的 zoneName 是给人看的中文描述，区县名单有两种写法：
 *  - 逐个列名：成都市近郊（双流/温江/郫都）、北京市朝阳区
 *  - 概括写法：成都市主城区（五城区+高新）→ 需要 ALIASES 展开
 * 判定口径：命中某个区域的区县名单后，该区域的 coldChainSupported 决定是否冷链覆盖；
 * 未命中任何区域按「不覆盖」处理（fail-closed，宁可不让下单也不承诺送不到的地方）。
 */
const ALIASES = {
  '五城区': ['锦江区', '青羊区', '金牛区', '武侯区', '成华区'],
  '高新': ['高新区']
};

const normCity = (s) => String(s || '').trim().replace(/市$/, '');
const normDistrict = (s) => String(s || '').trim();

function zoneCoversDistrict(zone, district) {
  const name = String(zone.zoneName || '');
  const d = normDistrict(district);
  if (!d) return false;
  const short = d.replace(/[区县]$/, '');
  if (short && name.includes(short)) return true;
  for (const [alias, list] of Object.entries(ALIASES)) {
    if (name.includes(alias) && list.includes(d)) return true;
  }
  return false;
}

/**
 * @returns {{covered:boolean, zoneName:string, reason:string, city:string, district:string}}
 */
function evaluate(city, district) {
  const c = normCity(city);
  const d = normDistrict(district);
  const base = { covered: false, zoneName: '', reason: '', city: c, district: d };
  if (!c) return { ...base, reason: '请先选择城市' };
  const zones = (require('./store').state.deliveryZones || []).filter((z) => normCity(z.city) === c);
  if (!zones.length) return { ...base, reason: '该城市暂不在配送范围内' };
  if (!d) return { ...base, reason: '请先填写区/县' };
  const hit = zones.find((z) => zoneCoversDistrict(z, d));
  if (!hit) return { ...base, reason: '该区县暂无冷链配送覆盖' };
  return {
    covered: Number(hit.coldChainSupported) === 1,
    zoneName: hit.zoneName || '',
    reason: Number(hit.coldChainSupported) === 1 ? '该区域支持冷链配送' : '该区域不支持冷链配送',
    city: c,
    district: d
  };
}

/** 同一城市里覆盖该区县的所有区域名（判断是否有多条区域重叠，重叠时按表顺序取第一条） */
function matchingZones(city, district) {
  const c = normCity(city);
  const d = normDistrict(district);
  if (!c || !d) return [];
  return (require('./store').state.deliveryZones || [])
    .filter((z) => normCity(z.city) === c && zoneCoversDistrict(z, d))
    .map((z) => z.zoneName);
}

module.exports = { evaluate, zoneCoversDistrict, normCity, matchingZones };
