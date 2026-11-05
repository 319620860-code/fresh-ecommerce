'use strict';
/**
 * 真实 SMTP 邮件（零依赖）：465 隐式 SSL / 587 STARTTLS，AUTH LOGIN。
 * 与 Java SmtpEmailService/MinimalSmtpClient 同口径；未配置时 enabled()=false，
 * 调用方保留日志型 mock 行为。
 */
const net = require('net');
const tls = require('tls');

const PROVIDER = String(process.env.EMAIL_PROVIDER || 'mock').toLowerCase();
const HOST = process.env.EMAIL_SMTP_HOST || '';
const PORT = Number(process.env.EMAIL_SMTP_PORT || 465);
const USER = process.env.EMAIL_SMTP_USERNAME || '';
const PASS = process.env.EMAIL_SMTP_PASSWORD || '';
const FROM = process.env.EMAIL_FROM || USER;
const STARTTLS = String(process.env.EMAIL_SMTP_STARTTLS || '').toLowerCase() === 'true' || PORT === 587;
const TIMEOUT = Number(process.env.EMAIL_SMTP_TIMEOUT_MS) || 12000;

function enabled() {
  return PROVIDER === 'smtp' && !!HOST && !!USER && !!PASS && !!FROM;
}

function readResponse(socket) {
  return new Promise((resolve, reject) => {
    let buf = '';
    const onData = (chunk) => {
      buf += chunk.toString('utf8');
      const lines = buf.split('\r\n');
      if (lines.length < 2) return;
      const last = lines[lines.length - 2];
      if (/^\d{3} /.test(last)) {
        cleanup();
        resolve(buf);
      }
    };
    const onErr = (e) => { cleanup(); reject(e); };
    const onTimeout = () => { cleanup(); reject(new Error('SMTP 读取超时')); };
    function cleanup() {
      socket.removeListener('data', onData);
      socket.removeListener('error', onErr);
      socket.removeListener('timeout', onTimeout);
    }
    socket.on('data', onData);
    socket.on('error', onErr);
    socket.on('timeout', onTimeout);
  });
}

function sendLine(socket, line) {
  socket.write(line + '\r\n');
}

function expect(resp, code, step) {
  if (!String(resp).startsWith(String(code))) {
    throw new Error(`SMTP ${step} 失败，期望 ${code}，实际 ${String(resp).split('\r\n')[0]}`);
  }
}

const b64 = (s) => Buffer.from(String(s), 'utf8').toString('base64');

function buildMessage(from, to, subject, content) {
  const encodedSubject = `=?UTF-8?B?${b64(subject)}?=`;
  const encodedFromName = `=?UTF-8?B?${b64('鲜达生鲜')}?=`;
  const encodedBody = Buffer.from(String(content), 'utf8').toString('base64').replace(/(.{76})/g, '$1\r\n');
  return [
    `From: ${encodedFromName} <${from}>`,
    `To: <${to}>`,
    `Subject: ${encodedSubject}`,
    `Date: ${new Date().toUTCString()}`,
    'MIME-Version: 1.0',
    'Content-Type: text/plain; charset=UTF-8',
    'Content-Transfer-Encoding: base64',
    '',
    encodedBody,
    '.'
  ].join('\r\n');
}

async function connect() {
  if (!STARTTLS) {
    return tls.connect({ host: HOST, port: PORT, servername: HOST, timeout: TIMEOUT });
  }
  const plain = net.connect({ host: HOST, port: PORT, timeout: TIMEOUT });
  await new Promise((resolve, reject) => {
    plain.once('connect', resolve);
    plain.once('error', reject);
  });
  return plain;
}

async function send(to, subject, content) {
  if (!enabled()) throw new Error('SMTP 未配置（EMAIL_PROVIDER/EMAIL_SMTP_*）');
  let socket = await connect();
  socket.setTimeout(TIMEOUT);
  try {
    expect(await readResponse(socket), 220, '连接');
    sendLine(socket, `EHLO ${require('os').hostname() || 'localhost'}`);
    expect(await readResponse(socket), 250, 'EHLO');
    if (STARTTLS) {
      sendLine(socket, 'STARTTLS');
      expect(await readResponse(socket), 220, 'STARTTLS');
      socket = tls.connect({ socket, servername: HOST, timeout: TIMEOUT });
      await new Promise((resolve, reject) => {
        socket.once('secureConnect', resolve);
        socket.once('error', reject);
      });
      sendLine(socket, `EHLO ${require('os').hostname() || 'localhost'}`);
      expect(await readResponse(socket), 250, 'EHLO(TLS)');
    }
    sendLine(socket, 'AUTH LOGIN');
    expect(await readResponse(socket), 334, 'AUTH LOGIN');
    sendLine(socket, b64(USER));
    expect(await readResponse(socket), 334, 'AUTH 用户名');
    sendLine(socket, b64(PASS));
    expect(await readResponse(socket), 235, 'AUTH 密码');
    sendLine(socket, `MAIL FROM:<${FROM}>`);
    expect(await readResponse(socket), 250, 'MAIL FROM');
    sendLine(socket, `RCPT TO:<${to}>`);
    expect(await readResponse(socket), 250, 'RCPT TO');
    sendLine(socket, 'DATA');
    expect(await readResponse(socket), 354, 'DATA');
    socket.write(buildMessage(FROM, to, subject, content) + '\r\n');
    expect(await readResponse(socket), 250, '正文投递');
    sendLine(socket, 'QUIT');
  } finally {
    try { socket.end(); } catch (e) { /* 忽略关闭异常 */ }
  }
}

module.exports = { enabled, send, buildMessage };
