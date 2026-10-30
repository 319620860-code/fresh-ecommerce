'use strict';
/**
 * cloud-service OTP 桩服务：模拟 WorkBuddy 云端验证码接口，供短信真实通道 e2e 使用。
 * 固定验证码 123456；不发送任何真实短信。
 *   PORT=9099 node tests/cloud_otp_stub.js
 */
const http = require('http');

const PORT = Number(process.env.PORT) || 9099;
const CODE = '123456';
const pending = new Map();
let seq = 0;

function json(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
  res.end(body);
}

function readBody(req) {
  return new Promise((resolve) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'));
      } catch (e) {
        resolve({});
      }
    });
  });
}

const server = http.createServer(async (req, res) => {
  const body = await readBody(req);
  if (req.method === 'POST' && req.url === '/.cloud/auth/v1/verification') {
    const phone = String(body.phone_number || '');
    if (!/^\+86\s?1[3-9]\d{9}$/.test(phone)) {
      return json(res, 400, {
        code: 'FAILED_PRECONDITION', error: 'failed_precondition', error_code: 9,
        error_description: 'InvalidParameterValue.IncorrectPhoneNumber'
      });
    }
    const id = `stub-vid-${++seq}`;
    pending.set(id, { phone, code: CODE, expireAt: Date.now() + 300000 });
    console.log(`[stub] send ${phone} -> ${id}`);
    return json(res, 200, { verification_id: id, expires_in: 300 });
  }
  if (req.method === 'POST' && req.url === '/.cloud/auth/v1/verification/verify') {
    const rec = pending.get(String(body.verification_id || ''));
    const ok = rec && rec.expireAt > Date.now() && String(body.verification_code) === rec.code;
    if (!ok) {
      return json(res, 400, {
        code: 'INVALID_ARGUMENT', error: 'invalid_argument',
        error_description: 'verification code mismatch'
      });
    }
    pending.delete(String(body.verification_id));
    return json(res, 200, { verification_token: `stub-vt-${seq}` });
  }
  return json(res, 404, { error: 'not found' });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[stub] cloud OTP stub listening on http://127.0.0.1:${PORT}`);
});
