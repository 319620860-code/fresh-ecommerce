'use strict';
/**
 * 线上站点访问参数（sharecode 解析器）
 *
 * 站点分享码是 WorkBuddy/EdgeOne 网关的访问凭证：每个请求（HTML、JS/CSS、图片、API）
 * 都必须带 ?sharecode=<code>，否则网关直接 403「链接不完整」。它等同于「谁能打开这个站」，
 * 所以绝不能把字面量写进仓库——以前 6 个走查脚本各硬编一份，仓库一旦外发就是凭证外泄。
 *
 * 取值顺序：LIVE_SC 环境变量 → 未入库的 web-online/runtime.env 里 ALIPAY_RETURN_URL 的
 * sharecode 参数（与 live_nine_points.cjs / live_closure_check.cjs 同一取法，三处不再各写一份）。
 * 两者都没有时直接抛错，让脚本显性失败，而不是带着空码去打站点再误判成「站点挂了」。
 */
const fs = require('fs');
const path = require('path');

function shareCode() {
  const direct = String(process.env.LIVE_SC || '').trim();
  if (direct) return direct;
  const f = path.resolve(__dirname, '..', '..', 'web-online', 'runtime.env');
  try {
    const text = fs.readFileSync(f, 'utf8').replace(/\r/g, '');
    const m = text.match(/ALIPAY_RETURN_URL=[^\n]*[?&]sharecode=([^&\s]+)/);
    if (m) return decodeURIComponent(m[1]);
  } catch (e) { /* 载荷目录不在本地（如 CI 检出） */ }
  throw new Error('缺 sharecode：请设 LIVE_SC 环境变量，或在未入库的 web-online/runtime.env 里配 ALIPAY_RETURN_URL');
}

/** 老脚本里 `const SC = 'sharecode=XXXX'` 的替换品，拼 URL 时直接用它 */
function scParam() {
  return 'sharecode=' + encodeURIComponent(shareCode());
}

module.exports = { shareCode, scParam };
