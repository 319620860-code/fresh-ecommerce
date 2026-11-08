'use strict';
/**
 * 支付宝 AI 网页应用收款（alipay.trade.page.pay / alipay.trade.query）——零第三方依赖实现。
 *
 * 与 Java 侧 AlipayGatewayService 同一套环境变量名，配一次两侧都生效：
 *   ALIPAY_APP_ID / ALIPAY_PRIVATE_KEY[_PATH] / ALIPAY_PUBLIC_KEY[_PATH] /
 *   ALIPAY_GATEWAY / ALIPAY_RETURN_URL / ALIPAY_NOTIFY_URL
 *
 * 线上站在 sharecode 网关后（根路径实测 403），支付宝的异步 notify 进不来，
 * 所以本模块的入账判定只走「主动查询 + 验签」，不依赖 notify。
 */
const crypto = require('crypto');
const fs = require('fs');
const https = require('https');

const FORMAT = 'json';
const CHARSET = 'utf-8';
const VERSION = '1.0';
const SIGN_TYPE = 'RSA2';
const DEFAULT_GATEWAY = 'https://openapi-sandbox.dl.alipaydev.com/gateway.do';

const env = (k) => String(process.env[k] || '').trim();

function readKeyFile(p) {
  if (!p) return '';
  try {
    return fs.readFileSync(p, 'utf8').trim();
  } catch (e) {
    console.warn(`[alipay] 密钥文件读取失败 path=${p}: ${e.message}`);
    return '';
  }
}

/** 裸 base64（PKCS#8 / SPKI）→ PEM；已带 PEM 头的原样返回 */
function toPem(body, kind) {
  const s = String(body || '').replace(/\s+/g, '');
  if (!s) return '';
  if (s.includes('-----BEGIN')) return String(body).trim();
  const label = kind === 'private' ? 'PRIVATE KEY' : 'PUBLIC KEY';
  return `-----BEGIN ${label}-----\n${s.replace(/(.{64})/g, '$1\n')}\n-----END ${label}-----`;
}

function privateKeyPem() {
  return toPem(env('ALIPAY_PRIVATE_KEY') || readKeyFile(env('ALIPAY_PRIVATE_KEY_PATH')), 'private');
}

/**
 * 支付宝公钥（验响应/回跳签名用）。取值优先级刻意把「名字无歧义」的放前面：
 * 本仓库 .secrets/alipay_vibepay_sandbox.env 里的 ALIPAY_PUBLIC_KEY 实际是**应用公钥**
 * （与 *_app_public_key.txt 同指纹），拿它验签必然失败；Java 侧 yml 把它当支付宝公钥用，
 * 只是靠 ALIPAY_ALIPAY_PUBLIC_KEY_PATH 指向正确文件才没出问题。
 * 顺序放错只会导致验签失败（fail-closed，不会误判已支付），但会静默卡住入账。
 */
function alipayPublicKeyPem() {
  const inline = env('ALIPAY_ALIPAY_PUBLIC_KEY') || readKeyFile(env('ALIPAY_ALIPAY_PUBLIC_KEY_PATH'));
  return toPem(inline || env('ALIPAY_PUBLIC_KEY') || readKeyFile(env('ALIPAY_PUBLIC_KEY_PATH')), 'public');
}

function enabled() {
  return !!(env('ALIPAY_APP_ID') && privateKeyPem() && alipayPublicKeyPem());
}

/**
 * 公钥证书模式检测（资金类接口强制）。Node 端零依赖实现里不做 app_cert_sn / alipay_root_cert_sn
 * 的证书指纹推导，因此镜像端即使证书就绪也不发起线上转账，审核自动回退线下打款分支；
 * 真实转账统一走本地/绿包 Java 端（AlipayGatewayService 原生证书支持）。
 */
function certMode() {
  return false;
}

function gateway() {
  return env('ALIPAY_GATEWAY') || DEFAULT_GATEWAY;
}

function timestamp() {
  // 支付宝要求 Asia/Shanghai 的 yyyy-MM-dd HH:mm:ss，与本机时区无关
  const t = new Date(Date.now() + 8 * 3600e3);
  const p = (n, w = 2) => String(n).padStart(w, '0');
  return `${t.getUTCFullYear()}-${p(t.getUTCMonth() + 1)}-${p(t.getUTCDate())} `
    + `${p(t.getUTCHours())}:${p(t.getUTCMinutes())}:${p(t.getUTCSeconds())}`;
}

/** 待签串：按 key 升序拼 k=v（值不 URL 编码），排除 sign 与空值；sign_type 参与签名 */
function signContent(params) {
  return Object.keys(params)
    .filter((k) => k !== 'sign' && params[k] !== undefined && params[k] !== null && params[k] !== '')
    .sort()
    .map((k) => `${k}=${params[k]}`)
    .join('&');
}

function sign(params) {
  const content = signContent(params);
  return crypto.sign('RSA-SHA256', Buffer.from(content, 'utf8'), privateKeyPem()).toString('base64');
}

function verify(content, signB64) {
  if (!content || !signB64) return false;
  try {
    return crypto.verify('RSA-SHA256', Buffer.from(content, 'utf8'), alipayPublicKeyPem(),
      Buffer.from(signB64, 'base64'));
  } catch (e) {
    console.warn(`[alipay] 验签异常: ${e.message}`);
    return false;
  }
}

/**
 * 从原始响应体里取出响应节点的原文（花括号配平，跳过字符串内的括号与转义）。
 * 验签必须用网关返回的原文，重新序列化会因键序/空白不同而验不过。
 */
function extractNode(raw, node) {
  const key = `"${node}":`;
  const at = raw.indexOf(key);
  if (at < 0) return null;
  let i = at + key.length;
  if (raw[i] !== '{') return null;
  let depth = 0;
  let inStr = false;
  let esc = false;
  for (let k = i; k < raw.length; k++) {
    const c = raw[k];
    if (inStr) {
      if (esc) esc = false;
      else if (c === '\\') esc = true;
      else if (c === '"') inStr = false;
      continue;
    }
    if (c === '"') inStr = true;
    else if (c === '{') depth++;
    else if (c === '}') {
      depth--;
      if (depth === 0) return raw.slice(i, k + 1);
    }
  }
  return null;
}

function signOf(raw) {
  const m = /"sign":"((?:[^"\\]|\\.)*)"/.exec(raw);
  return m ? m[1] : '';
}

function commonParams(method, bizContent, extra = {}) {
  const p = {
    app_id: env('ALIPAY_APP_ID'),
    method,
    format: FORMAT,
    charset: CHARSET,
    sign_type: SIGN_TYPE,
    timestamp: timestamp(),
    version: VERSION,
    biz_content: bizContent,
    ...extra,
  };
  p.sign = sign(p);
  return p;
}

function toQuery(params) {
  return Object.keys(params)
    .filter((k) => params[k] !== undefined && params[k] !== null && params[k] !== '')
    .map((k) => `${k}=${encodeURIComponent(params[k])}`)
    .join('&');
}

function money(v) {
  const n = Number(v);
  if (!Number.isFinite(n) || n <= 0) throw new Error('金额非法');
  return n.toFixed(2);
}

/**
 * 当面付预下单（alipay.trade.precreate）：返回支付宝官方收款二维码短链（https://qr.alipay.com/...），
 * 直接渲染成付款二维码即可被支付宝 App 扫码。应用未签约「当面付」时网关会拒绝，
 * 返回空串由调用方降级 pagePayUrl。响应验签 fail-closed（防伪造响应投放恶意二维码）。
 */
async function precreate(outTradeNo, totalAmount, subject) {
  const biz = JSON.stringify({
    out_trade_no: outTradeNo,
    total_amount: money(totalAmount),
    subject,
  });
  const params = commonParams('alipay.trade.precreate', biz);
  let raw;
  try {
    raw = await postForm(gateway(), toQuery(params));
  } catch (e) {
    console.warn(`[alipay] precreate 请求异常: ${e.message}`);
    return '';
  }
  const node = extractNode(raw, 'alipay_trade_precreate_response');
  if (!node) return '';
  let body;
  try {
    body = JSON.parse(node);
  } catch (e) {
    return '';
  }
  if (body.code !== '10000' || !body.qr_code) {
    console.info(`[alipay] precreate 未成功 subCode=${body.sub_code || ''} subMsg=${body.sub_msg || ''}`);
    return '';
  }
  if (!verify(node, signOf(raw))) {
    console.warn('[alipay] precreate 响应验签未通过，忽略二维码');
    return '';
  }
  return body.qr_code;
}

/**
 * 单笔转账到支付宝账户（alipay.fund.trans.uni.transfer）：把平台资金实时转给商家收款账户。
 * 收款账户为 2088 开头纯数字时按 ALIPAY_USER_ID 直传；否则视为支付宝登录账号，
 * 按接口要求用支付宝公钥做 RSA(PKCS1) 加密后传 ALIPAY_LOGON_ID。
 * 返回 {success, orderId, status, subCode, subMsg}：SUCCESS-到账 DEALING-受理中；
 * 未签约「转账到支付宝账户」时报 ISV 权限错误（success=false），调用方据此兜底线下打款。
 */
async function transferToAlipay(outBizNo, amount, payeeAccount, title, remark) {
  if (!enabled()) return { success: false, orderId: null, status: null, subCode: 'NOT_CONFIGURED', subMsg: '支付宝未配置' };
  const account = String(payeeAccount || '').trim();
  if (!account) return { success: false, orderId: null, status: null, subCode: 'NO_PAYEE', subMsg: '收款账户为空' };
  let identity;
  let identityType;
  if (/^2088\d{11,15}$/.test(account)) {
    identity = account;
    identityType = 'ALIPAY_USER_ID';
  } else {
    try {
      identity = crypto.publicEncrypt(
        { key: alipayPublicKeyPem(), padding: crypto.constants.RSA_PKCS1_PADDING },
        Buffer.from(account, 'utf8'),
      ).toString('base64');
    } catch (e) {
      console.warn(`[alipay] 收款账号加密失败: ${e.message}`);
      return { success: false, orderId: null, status: null, subCode: 'ENCRYPT_ERROR', subMsg: e.message };
    }
    identityType = 'ALIPAY_LOGON_ID';
  }
  const biz = JSON.stringify({
    out_biz_no: outBizNo,
    trans_amount: money(amount),
    product_code: 'TRANS_ACCOUNT_NO_PWD',
    biz_scene: 'DIRECT_TRANSFER',
    order_title: title || '商家提现打款',
    remark: String(remark || '').slice(0, 200) || undefined,
    payee_info: { identity, identity_type: identityType },
  });
  const params = commonParams('alipay.fund.trans.uni.transfer', biz);
  let raw;
  try {
    raw = await postForm(gateway(), toQuery(params));
  } catch (e) {
    console.warn(`[alipay] transfer 请求异常: ${e.message}`);
    return { success: false, orderId: null, status: null, subCode: 'TRANSFER_ERROR', subMsg: e.message };
  }
  const node = extractNode(raw, 'alipay_fund_trans_uni_transfer_response');
  if (!node) return { success: false, orderId: null, status: null, subCode: 'BAD_RESPONSE', subMsg: '响应格式异常' };
  let body;
  try {
    body = JSON.parse(node);
  } catch (e) {
    return { success: false, orderId: null, status: null, subCode: 'BAD_RESPONSE', subMsg: '响应解析失败' };
  }
  if (body.code !== '10000') {
    console.info(`[alipay] transfer 未成功 subCode=${body.sub_code || ''} subMsg=${body.sub_msg || ''}`);
    return { success: false, orderId: null, status: null, subCode: body.sub_code || body.code, subMsg: body.sub_msg || body.msg };
  }
  if (!verify(node, signOf(raw))) {
    console.warn('[alipay] transfer 响应验签未通过，按失败处理');
    return { success: false, orderId: null, status: null, subCode: 'VERIFY_FAIL', subMsg: '响应验签未通过' };
  }
  return { success: true, orderId: body.order_id || null, status: body.status || null, subCode: null, subMsg: null };
}

/**
 * 网页支付 GET 网关链接：链接携带全部签名参数，可编码为二维码由支付宝 App 扫码
 * 在内置浏览器打开收银台；桌面浏览器直接打开同样可用。入账判定与 pagePayForm 共用 query。
 */
function pagePayUrl({ outTradeNo, totalAmount, subject }) {
  const extra = { return_url: env('ALIPAY_RETURN_URL') };
  if (env('ALIPAY_NOTIFY_URL')) extra.notify_url = env('ALIPAY_NOTIFY_URL');
  const biz = JSON.stringify({
    out_trade_no: outTradeNo,
    total_amount: money(totalAmount),
    subject,
    product_code: 'FAST_INSTANT_TRADE_PAY',
  });
  const params = commonParams('alipay.trade.page.pay', biz, extra);
  return `${gateway()}?charset=${encodeURIComponent(CHARSET)}&${toQuery(params)}`;
}

/**
 * 网页支付：返回一个自提交 POST 表单（与 Java pageExecute(...,"POST") 同形态）。
 * 表单字段必须与签名时完全一致，故直接由同一份 params 生成。
 *
 * action 上必须带 charset：网关先用它决定「怎么解码请求体」，再去验签。浏览器提交的
 * Content-Type 只有 application/x-www-form-urlencoded（不带 charset），缺这个参数时网关按
 * GBK 解码 UTF-8 的中文参数（biz_content 里的 subject），解出的值与签名时的值不一致，
 * 直接回 invalid-signature。Node/Python 客户端因为 Content-Type 里写了 charset=utf-8
 * 才侥幸通过——所以这条必须按浏览器形态测，见 tests/alipay_mirror_e2e.py 的 POST 断言。
 */
function pagePayForm({ outTradeNo, totalAmount, subject }) {
  const extra = { return_url: env('ALIPAY_RETURN_URL') };
  if (env('ALIPAY_NOTIFY_URL')) extra.notify_url = env('ALIPAY_NOTIFY_URL');
  const biz = JSON.stringify({
    out_trade_no: outTradeNo,
    total_amount: money(totalAmount),
    subject,
    product_code: 'FAST_INSTANT_TRADE_PAY',
  });
  const params = commonParams('alipay.trade.page.pay', biz, extra);
  const inputs = Object.keys(params)
    .map((k) => `  <input type="hidden" name="${k}" value="${String(params[k]).replace(/&/g, '&amp;').replace(/"/g, '&quot;')}" />`)
    .join('\n');
  return `<form action="${gateway()}?charset=${encodeURIComponent(CHARSET)}" method="post" enctype="application/x-www-form-urlencoded">\n${inputs}\n</form>`;
}

function postForm(url, body) {
  return new Promise((resolve, reject) => {
    const u = new URL(url);
    const req = https.request({
      hostname: u.hostname,
      path: u.pathname + u.search,
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded; charset=utf-8',
        'Content-Length': Buffer.byteLength(body),
      },
      timeout: 15000,
    }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    });
    req.on('timeout', () => req.destroy(new Error('支付宝网关请求超时')));
    req.on('error', reject);
    req.end(body);
  });
}

/**
 * 交易查询：验签 + 金额比对后才认。返回 { paid, tradeStatus, tradeNo, totalAmount, code, subCode, subMsg, signVerified }
 */
async function query(outTradeNo, expectAmount) {
  const biz = JSON.stringify({ out_trade_no: outTradeNo });
  const params = commonParams('alipay.trade.query', biz);
  let raw;
  try {
    raw = await postForm(gateway(), toQuery(params));
  } catch (e) {
    return { paid: false, subCode: 'QUERY_ERROR', subMsg: e.message, signVerified: false };
  }
  const node = extractNode(raw, 'alipay_trade_query_response');
  if (!node) {
    return { paid: false, subCode: 'BAD_RESPONSE', subMsg: raw.slice(0, 200), signVerified: false };
  }
  const verified = verify(node, signOf(raw));
  let body;
  try {
    body = JSON.parse(node);
  } catch (e) {
    return { paid: false, subCode: 'BAD_RESPONSE', subMsg: e.message, signVerified: verified };
  }
  const out = {
    signVerified: verified,
    code: body.code,
    subCode: body.sub_code,
    subMsg: body.sub_msg,
    tradeStatus: body.trade_status || null,
    tradeNo: body.trade_no || null,
    totalAmount: body.total_amount ? Number(body.total_amount) : null,
    paid: false,
  };
  if (!verified) return { ...out, subCode: out.subCode || 'SIGN_INVALID', subMsg: '响应验签未通过' };
  const paidStatus = ['TRADE_SUCCESS', 'TRADE_FINISHED'].includes(String(out.tradeStatus || ''));
  const amountOk = out.totalAmount === null || Number(out.totalAmount).toFixed(2) === money(expectAmount);
  const echoOk = !body.out_trade_no || body.out_trade_no === outTradeNo;
  out.paid = paidStatus && amountOk && echoOk;
  return out;
}

/**
 * 交易关闭（alipay.trade.close）：切换支付渠道前调用，确保旧支付宝单不再可付，
 * 防止用户在旧收银台付款造成重复扣款。返回 { closed, code, subCode, subMsg, signVerified }。
 * 交易从未创建（ACQ.TRADE_NOT_EXIST）视为「无需关单、可直接作废」。
 */
async function close(outTradeNo) {
  const biz = JSON.stringify({ out_trade_no: outTradeNo });
  const params = commonParams('alipay.trade.close', biz);
  let raw;
  try {
    raw = await postForm(gateway(), toQuery(params));
  } catch (e) {
    return { closed: false, subCode: 'CLOSE_ERROR', subMsg: e.message, signVerified: false };
  }
  const node = extractNode(raw, 'alipay_trade_close_response');
  if (!node) {
    return { closed: false, subCode: 'BAD_RESPONSE', subMsg: raw.slice(0, 200), signVerified: false };
  }
  const verified = verify(node, signOf(raw));
  let body;
  try {
    body = JSON.parse(node);
  } catch (e) {
    return { closed: false, subCode: 'BAD_RESPONSE', subMsg: e.message, signVerified: verified };
  }
  const out = {
    signVerified: verified,
    code: body.code,
    subCode: body.sub_code || null,
    subMsg: body.sub_msg || null,
    tradeNo: body.trade_no || null,
    closed: false,
  };
  // 关单成功（10000）；交易不存在 = 本地单从未在支付宝侧创建，作废本地单是安全的
  out.closed = verified && (body.code === '10000' || body.sub_code === 'ACQ.TRADE_NOT_EXIST');
  return out;
}

/**
 * 交易退款（真实出金）：out_request_no 复用本地退款单号，网络重试可幂等重放。
 * 返回 { accepted, fundChange, refundFee, sendBackFee, tradeNo, code, subCode, subMsg, signVerified }
 * fund_change==='N' 时资金未确认变化，必须再走 refundQuery 判定，不能据此推断退款成功。
 */
async function refund(outTradeNo, refundAmount, outRequestNo, reason) {
  const biz = JSON.stringify({
    out_trade_no: outTradeNo,
    refund_amount: money(refundAmount),
    out_request_no: outRequestNo,
    refund_reason: reason || '订单退款'
  });
  const params = commonParams('alipay.trade.refund', biz);
  let raw;
  try {
    raw = await postForm(gateway(), toQuery(params));
  } catch (e) {
    return { accepted: false, subCode: 'REFUND_ERROR', subMsg: e.message, signVerified: false };
  }
  const node = extractNode(raw, 'alipay_trade_refund_response');
  if (!node) {
    return { accepted: false, subCode: 'BAD_RESPONSE', subMsg: raw.slice(0, 200), signVerified: false };
  }
  const verified = verify(node, signOf(raw));
  let body;
  try {
    body = JSON.parse(node);
  } catch (e) {
    return { accepted: false, subCode: 'BAD_RESPONSE', subMsg: e.message, signVerified: verified };
  }
  return {
    signVerified: verified,
    code: body.code,
    subCode: body.sub_code,
    subMsg: body.sub_msg,
    accepted: verified && body.code === '10000',
    fundChange: body.fund_change || null,
    refundFee: body.refund_fee ? Number(body.refund_fee) : null,
    sendBackFee: body.send_back_fee ? Number(body.send_back_fee) : null,
    tradeNo: body.trade_no || null
  };
}

/** 退款查询：用于 fund_change 非 Y 时的二次确认，返回 { refunded, refundStatus, refundAmount, ... } */
async function refundQuery(outTradeNo, outRequestNo) {
  const biz = JSON.stringify({ out_trade_no: outTradeNo, out_request_no: outRequestNo });
  const params = commonParams('alipay.trade.fastpay.refund.query', biz);
  let raw;
  try {
    raw = await postForm(gateway(), toQuery(params));
  } catch (e) {
    return { refunded: false, subCode: 'QUERY_ERROR', subMsg: e.message, signVerified: false };
  }
  const node = extractNode(raw, 'alipay_trade_fastpay_refund_query_response');
  if (!node) {
    return { refunded: false, subCode: 'BAD_RESPONSE', subMsg: raw.slice(0, 200), signVerified: false };
  }
  const verified = verify(node, signOf(raw));
  let body;
  try {
    body = JSON.parse(node);
  } catch (e) {
    return { refunded: false, subCode: 'BAD_RESPONSE', subMsg: e.message, signVerified: verified };
  }
  return {
    signVerified: verified,
    code: body.code,
    subCode: body.sub_code,
    subMsg: body.sub_msg,
    refundStatus: body.refund_status || null,
    refundAmount: body.refund_amount ? Number(body.refund_amount) : null,
    tradeNo: body.trade_no || null,
    refunded: verified && body.code === '10000' && body.refund_status === 'REFUND_SUCCESS'
  };
}

module.exports = {
  enabled, certMode, gateway, pagePayForm, pagePayUrl, precreate, query, close, refund, refundQuery, transferToAlipay,
  // 以下导出供单测与探针直接判据
  signContent, sign, verify, extractNode, toPem, money, timestamp, privateKeyPem, alipayPublicKeyPem,
};
