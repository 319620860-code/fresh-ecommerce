'use strict';
/** 地址地理编码（高德 Web 服务，服务端调用；与 Java GeoController 同契约） */
const AM = require('../lib/amap');
const { biz } = require('../lib/core');

module.exports = function register(app) {
  app.get('/api/geo/geocode', async (ctx) => {
    ctx.requireUser();
    const text = String((ctx.query && ctx.query.address) || '').trim();
    if (!text) throw biz('请填写完整地址');
    if (text.length > 120) throw biz('地址过长，请精简到 120 字以内');
    if (!AM.enabled()) throw biz('地址自动定位暂未开通，请手动填写经纬度');
    const point = await AM.geocode(text);
    if (!point) throw biz('未能解析该地址，请检查省市区与详细地址');
    ctx.ok({
      address: text,
      formattedAddress: point.formattedAddress,
      latitude: point.latitude,
      longitude: point.longitude,
      source: 'amap'
    });
  });
};
