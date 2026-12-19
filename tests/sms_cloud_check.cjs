#!/usr/bin/env node
/**
 * 云端短信（sms.provider=cloud）验证脚本
 *
 * 用途：确认「免资质的 cloud 通道」是否真的能发码，而不是只看配置项填了没。
 *
 * 用法：
 *   BASE_URL=http://localhost:8081 \
 *   SMS_CLOUD_ENDPOINT=https://fresh-ecommerce.app.workbuddy.host \
 *   SMS_CLOUD_PUBLISHABLE_KEY=xxx \
 *   node tests/sms_cloud_check.cjs
 *
 * 可选：真发一条（会消耗额度，慎用）
 *   TEST_PHONE=138xxxxxxxx REAL_SEND=1 node tests/sms_cloud_check.cjs
 *
 * 退出码：0 = 通道可用；2 = 仍为 mock；3 = key/端点无效；4 = 请求失败
 */

const BASE = process.env.BASE_URL || 'http://localhost:8081';
const EP = (process.env.SMS_CLOUD_ENDPOINT || '').replace(/\/+$/, '');
const KEY = process.env.SMS_CLOUD_PUBLISHABLE_KEY || '';
const TEST_PHONE = process.env.TEST_PHONE || '';
const REAL_SEND = process.env.REAL_SEND === '1';

async function req(url, opt) {
  const r = await fetch(url, opt);
  const text = await r.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* 非 JSON */ }
  return { status: r.status, json, text };
}

(async () => {
  let code = 0;
  console.log(`后端: ${BASE}\n`);

  // ---------- 1) 后端当前通道 ----------
  console.log('=== 1) 后端短信通道 ===');
  const cfg = await req(`${BASE}/api/auth/sms/config`);
  console.log(`  HTTP ${cfg.status}  ${cfg.text.slice(0, 200)}`);

  const d = (cfg.json && (cfg.json.data || cfg.json)) || {};
  if (d.provider) {
    console.log(`  provider = ${d.provider}`);
    console.log(`  mock     = ${d.mock}`);
    console.log(`  需要图形验证码 = ${d.captchaRequired}`);
    if (d.mock === true) {
      console.log('  >>> 后端仍是 mock，配置项未生效（检查 SMS_PROVIDER 与是否重启）');
      code = 2;
    }
  }

  // ---------- 2) cloud 端点 + key 有效性 ----------
  console.log('\n=== 2) cloud OTP 端点连通性 ===');
  if (!EP || !KEY) {
    console.log('  [!] 缺 SMS_CLOUD_ENDPOINT 或 SMS_CLOUD_PUBLISHABLE_KEY，跳过');
    console.log('      到 https://fresh-ecommerce.app.workbuddy.host 注册拿 publishableKey');
    process.exit(code || 3);
  }
  console.log(`  endpoint = ${EP}`);
  console.log(`  key      = ${KEY.slice(0, 8)}...${KEY.slice(-4)}`);

  // 用全 0 号码探测：合法 key 会返回业务错误（非 401/403），说明鉴权通过
  const probe = await req(`${EP}/.cloud/auth/v1/verification`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'x-wb-webapp-access-key': KEY,
    },
    body: JSON.stringify({ phone_number: '+86 00000000000', target: 'ANY' }),
  });
  console.log(`  探测 HTTP ${probe.status}  ${probe.text.slice(0, 240)}`);

  if (probe.status === 401 || probe.status === 403) {
    console.log('  >>> key 无效或无权限，检查 publishableKey 是否正确/是否过期');
    code = 3;
  } else if (probe.status >= 500) {
    console.log('  >>> 云端异常，稍后重试或换 endpoint');
    code = 3;
  } else {
    console.log('  >>> 鉴权通过（4xx 是号码校验拒绝，属预期；说明端点与 key 都有效）');
  }

  // ---------- 3) 真发一条（可选）----------
  if (REAL_SEND && TEST_PHONE) {
    console.log('\n=== 3) 真实发码 ===');
    const send = await req(`${EP}/.cloud/auth/v1/verification`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'x-wb-webapp-access-key': KEY,
      },
      body: JSON.stringify({ phone_number: `+86 ${TEST_PHONE}`, target: 'ANY' }),
    });
    console.log(`  HTTP ${send.status}  ${send.text.slice(0, 300)}`);
    if (send.json && send.json.verification_id) {
      console.log(`  >>> 已下发，verification_id=${send.json.verification_id}，${send.json.expires_in || 300}s 内有效`);
      console.log('  >>> 手机应收到短信；没收到说明通道被限流或号码未在云端白名单');
    }
  } else {
    console.log('\n=== 3) 跳过真发 ===');
    console.log('    要真发一条：TEST_PHONE=138xxxxxxxx REAL_SEND=1 再跑一次');
  }

  // ---------- 4) 切换后注意 ----------
  console.log('\n=== 4) 切 cloud 后必须同步 ===');
  console.log('  · sms.provider=cloud 时后端会要求图形验证码（captchaRequired=true）');
  console.log('    脚本/curl 发码会被拦，必须走网页端或先过 CaptchaController');
  console.log('  · SMS_ECHO_CODE 必须为 false，否则响应体会回显验证码');
  console.log('  · 验证码只存云端，本地 SmsCodeStore 不再参与校验');

  console.log('\n=== 结论 ===');
  if (code === 0) console.log('cloud 通道可用，后端切 SMS_PROVIDER=cloud 并重启即可真发');
  if (code === 2) console.log('后端仍是 mock：SMS_PROVIDER 未生效或未重启');
  if (code === 3) console.log('端点/key 有问题，先解决再切');
  process.exit(code);
})().catch((e) => {
  console.error('[!] 执行失败:', e.message);
  process.exit(4);
});
