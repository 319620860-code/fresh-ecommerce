/**
 * 站外投放渠道标记（可投放性）：与 Java 侧 `com.fresh.common.TrafficSourceContext` 同规则。
 *
 * 取值链路：落地页 URL 上的 `?src=` → 前端存进会话 → 随请求头 `X-Traffic-Source` 带回 →
 * 建单时落 `order.trafficSource`。三处建单（普通单/秒杀与预售活动单/盲盒单）都取同一个函数，
 * 免得出现「有的单有渠道、有的单没有」的半截口径。
 *
 * 白名单清洗是必须的：这个值会落库并出现在商家后台表格里，商家/运营可自填渠道码。
 */
const VALID = /^[A-Za-z0-9_-]{1,48}$/;

/** 空串、超长、带符号的一律归 null（null=自然流量或历史单，读数里进 (direct) 桶） */
function sanitize(raw) {
  const v = String(raw == null ? '' : raw).trim();
  return v && VALID.test(v) ? v : null;
}

function fromCtx(ctx) {
  const h = (ctx && ctx.req && ctx.req.headers) || {};
  return sanitize(h['x-traffic-source']);
}

/** 读数里的空值桶名，与 Java OrderMapper.trafficSourceRank 的 COALESCE 一致 */
const DIRECT_BUCKET = '(direct)';

module.exports = { sanitize, fromCtx, DIRECT_BUCKET };
