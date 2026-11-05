'use strict';
/**
 * WorkBuddy cloud-service OTP（仅验证码短信，不支持任意通知文案）。
 * 契约与 Java CloudServiceSmsService 一致：云端生成/校验，验证码不落本地、不出接口。
 */
const ENDPOINT = (process.env.SMS_CLOUD_ENDPOINT || 'https://fresh-ecommerce.app.workbuddy.host').replace(/\/+$/, '');
const KEY = process.env.SMS_CLOUD_PUBLISHABLE_KEY || '';
const TIMEOUT_MS = Number(process.env.SMS_CLOUD_TIMEOUT_MS) || 10000;

function provider() {
  return String(process.env.SMS_PROVIDER || 'mock').toLowerCase();
}

function enabled() {
  return provider() === 'cloud';
}

/** 去非数字；0086/86 前缀剥离；11 位国内号补 "+86 "（上游要求国际格式带空格）。 */
function normalizePhone(phone) {
  const digits = String(phone == null ? '' : phone).replace(/\D/g, '');
  let local = digits;
  if (local.startsWith('0086')) local = local.slice(4);
  else if (local.startsWith('86') && local.length > 11) local = local.slice(2);
  if (local.length === 11) return '+86 ' + local;
  return String(phone || '');
}

async function postJson(path, body) {
  if (!KEY) throw new Error('未配置 SMS_CLOUD_PUBLISHABLE_KEY');
  const resp = await fetch(ENDPOINT + path, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'x-wb-webapp-access-key': KEY
    },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(TIMEOUT_MS)
  });
  let data = null;
  try {
    data = await resp.json();
  } catch (e) {
    data = null;
  }
  if (!resp.ok) {
    const reason = (data && (data.error_description || data.error || data.code)) || `HTTP ${resp.status}`;
    throw new Error(reason);
  }
  return data || {};
}

async function send(phone) {
  const data = await postJson('/.cloud/auth/v1/verification', {
    phone_number: normalizePhone(phone),
    target: 'ANY'
  });
  if (!data.verification_id) throw new Error('响应缺少 verification_id');
  return { verificationId: data.verification_id, expiresIn: Number(data.expires_in) || 300 };
}

async function verify(verificationId, code) {
  try {
    const data = await postJson('/.cloud/auth/v1/verification/verify', {
      verification_id: verificationId,
      verification_code: String(code == null ? '' : code)
    });
    return !!data.verification_token;
  } catch (e) {
    return false;
  }
}

module.exports = { enabled, provider, normalizePhone, send, verify };
