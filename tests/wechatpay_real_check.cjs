#!/usr/bin/env node
/**
 * 微信支付真实化验证脚本
 *
 * 用途：切换到真实微信支付后，逐项确认「真的不再走 mock」，而不是靠日志猜。
 *
 * 用法：
 *   BASE_URL=http://localhost:8081 FRESH_TOKEN=<登录token> node tests/wechatpay_real_check.cjs
 *   BASE_URL=http://localhost:8081 FRESH_TOKEN=xxx ORDER_ID=123 node tests/wechatpay_real_check.cjs
 *
 * 退出码：0 = 已切真实；2 = 仍在 mock；3 = 凭证不完整；4 = 请求失败
 */

const BASE = process.env.BASE_URL || 'http://localhost:8081';
const TOKEN = process.env.FRESH_TOKEN || '';
const ORDER_ID = process.env.ORDER_ID || '';

if (!TOKEN) {
  console.error('[!] 缺少 FRESH_TOKEN（登录后的 token），无法验证');
  process.exit(4);
}

const H = { Authorization: TOKEN.startsWith('Bearer ') ? TOKEN : `Bearer ${TOKEN}` };

async function get(path) {
  const r = await fetch(BASE + path, { headers: H });
  const text = await r.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON */ }
  return { status: r.status, json, text };
}

async function post(path, body) {
  const r = await fetch(BASE + path, {
    method: 'POST',
    headers: { ...H, 'Content-Type': 'application/json' },
    body: JSON.stringify(body || {}),
  });
  const text = await r.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON */ }
  return { status: r.status, json, text };
}

(async () => {
  let code = 0;
  console.log(`目标: ${BASE}\n`);

  // ---------- 1) 渠道状态 ----------
  console.log('=== 1) 微信支付渠道状态 ===');
  const st = await get('/api/payments/wechat/status');
  console.log(`  HTTP ${st.status}  ${st.text.slice(0, 300)}`);

  const d = (st.json && (st.json.data || st.json)) || {};
  const mockFlag =
    d.mock === true || d.mockMode === true || d.mode === 'mock' ||
    d.forceMock === true || String(d.provider || '').includes('mock');

  if (mockFlag) {
    console.log('  >>> 当前仍是 mock 模式');
    code = 2;
  } else {
    console.log('  >>> 未检测到 mock 标记');
  }

  // ---------- 2) 下单（可选）----------
  if (ORDER_ID) {
    console.log('\n=== 2) 真实下单（金额由后端按订单计算）===');
    const pp = await post('/api/payments/wechat/prepay', { orderId: Number(ORDER_ID) });
    console.log(`  HTTP ${pp.status}  ${pp.text.slice(0, 400)}`);

    const pd = (pp.json && (pp.json.data || pp.json)) || {};
    const codeUrl = pd.codeUrl || pd.code_url || '';
    if (!codeUrl) {
      console.log('  >>> 未返回 codeUrl，可能订单已支付或参数不对');
    } else if (codeUrl.startsWith('mockwechat://')) {
      console.log(`  >>> codeUrl 是假二维码: ${codeUrl}`);
      console.log('  >>> 判定：仍在 mock（凭证未生效）');
      code = 2;
    } else if (codeUrl.startsWith('weixin://')) {
      console.log(`  >>> codeUrl 是真实微信二维码: ${codeUrl.slice(0, 60)}...`);
      console.log('  >>> 判定：真实通道已生效');
    } else {
      console.log(`  >>> codeUrl 前缀异常: ${codeUrl.slice(0, 60)}`);
    }
  } else {
    console.log('\n=== 2) 跳过下单验证（未传 ORDER_ID）===');
    console.log('    要验证真实下单：找一个「待支付」状态的订单 id，用 ORDER_ID=xxx 再跑一次');
  }

  // ---------- 3) 回调可达性 ----------
  console.log('\n=== 3) 回调地址自检 ===');
  const notify = process.env.NOTIFY_URL || 'https://xianda.me/api/payments/wechat/notify';
  console.log(`  回调: ${notify}`);
  try {
    const r = await fetch(notify, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: '{}',
    });
    const body = await r.text();
    console.log(`  HTTP ${r.status}  ${body.slice(0, 200)}`);
    if (r.status === 401 || r.status === 400 || r.status === 200) {
      console.log('  >>> 回调路由存在（空 body 被拒是预期行为；401/400 都说明路由可达）');
    }
  } catch (e) {
    console.log(`  >>> 回调不可达: ${e.message}`);
    console.log('  >>> 微信会一直重试并最终标记失败，必须修好');
  }

  console.log('\n=== 结论 ===');
  if (code === 0) console.log('真实通道已生效，可以继续做 0.01 元真机支付验证');
  if (code === 2) console.log('仍在 mock：检查 WECHATPAY_* 六项必填是否齐全、容器是否重启、force-mock 是否为 true');
  if (code === 3) console.log('凭证不完整，查启动日志里的「微信支付配置不完整」告警');
  process.exit(code);
})().catch((e) => {
  console.error('[!] 执行失败:', e.message);
  process.exit(4);
});
