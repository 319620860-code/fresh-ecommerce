'use strict';
/**
 * 系统运维接口：持久化诊断 + 数据快照导出/导入。
 *
 * 用途：云端沙箱重建（或重新发布导致数据目录被重置）后，用导出文件一键回灌演示数据。
 *  - GET  /api/system/diag    公开，仅返回运行状态与落盘健康度，不含业务数据
 *  - GET  /api/system/export  管理员，导出完整状态对象（即 state.json 内容）
 *  - POST /api/system/import  管理员，覆盖式导入状态对象
 */
const net = require('net');
const https = require('https');
const db = require('../lib/store');
const { biz } = require('../lib/core');

/**
 * 出网能力探针的固定目标表。
 * 刻意写死、不接受调用方传 URL：否则这个端点就成了让人借它探测任意主机的跳板（SSRF）。
 * 判定只看「能否拿到 HTTP 响应 / TCP 能否连通」，任何状态码都算通——
 * 要区分的是网络可达性，不是业务对错。
 */
/** 探针目标写死为「本应用自己配置的外部网关」，不接受调用方传参（避免变成开放重定向/SSRF 跳板）。 */
function alipayGatewayHost() {
  try {
    return new URL(process.env.ALIPAY_GATEWAY || 'https://openapi-sandbox.dl.alipaydev.com/gateway.do').host;
  } catch (e) {
    return 'openapi.alipay.com';
  }
}

const EGRESS_TARGETS = [
  { name: 'alipay-gateway', kind: 'https', host: alipayGatewayHost(), path: '/gateway.do' },
  { name: 'amap-restapi', kind: 'https', host: 'restapi.amap.com', path: '/v3/geocode/geo' },
  { name: 'cloud-sms', kind: 'https', host: 'fresh-ecommerce.app.workbuddy.host', path: '/.cloud/auth/v1/verification' },
  { name: 'smtp-qq-465', kind: 'tcp', host: 'smtp.qq.com', port: 465 },
];

const EGRESS_TIMEOUT_MS = 8000;

function probeHttps(t) {
  return new Promise((resolve) => {
    const started = Date.now();
    const req = https.request({ host: t.host, path: t.path, method: 'GET', timeout: EGRESS_TIMEOUT_MS }, (res) => {
      res.resume();
      res.on('end', () => resolve({ name: t.name, kind: 'https', reachable: true,
        httpStatus: res.statusCode, ms: Date.now() - started }));
    });
    req.on('timeout', () => req.destroy(new Error('timeout')));
    req.on('error', (e) => resolve({ name: t.name, kind: 'https', reachable: false,
      error: e.code || e.message, ms: Date.now() - started }));
    req.end();
  });
}

function probeTcp(t) {
  return new Promise((resolve) => {
    const started = Date.now();
    const sock = net.connect({ host: t.host, port: t.port, timeout: EGRESS_TIMEOUT_MS });
    const done = (r) => { sock.destroy(); resolve(Object.assign({ name: t.name, kind: 'tcp' }, r)); };
    sock.on('connect', () => done({ reachable: true, ms: Date.now() - started }));
    sock.on('timeout', () => done({ reachable: false, error: 'timeout', ms: Date.now() - started }));
    sock.on('error', (e) => done({ reachable: false, error: e.code || e.message, ms: Date.now() - started }));
  });
}

module.exports = function register(app) {
  app.get('/api/system/diag', (ctx) => {
    // 公开接口只给运行健康度：规模统计（逐表 count）与末位用户 ID 属于业务侧信息，
    // 匿名可达时可用于侦察数据体量与注册活跃度，2026-10-29 红队后移除。
    const p = db.persistStatus();
    ctx.ok({
      startedAt: new Date(Date.now() - process.uptime() * 1000).toISOString(),
      uptimeSec: Math.round(process.uptime()),
      seedVersion: db.SEED_VERSION,
      persist: {
        enabled: p.enabled,
        dirWritable: p.dirWritable,
        saves: p.saves,
        fails: p.fails,
        lastSaveAt: p.lastSaveAt,
        lastError: p.lastError,
        exists: p.exists,
        fileStat: p.fileStat
      }
    });
  });

  /* 出网能力探针：管理员专用。云端沙箱是否允许容器主动连公网，决定了服务端短信、
     邮件投递、支付宝交易查询能否工作——不测就只能靠猜。 */
  app.get('/api/system/egress-probe', async (ctx) => {
    ctx.requireRole('ADMIN');
    const targets = [];
    for (const t of EGRESS_TARGETS) {
      targets.push(t.kind === 'tcp' ? await probeTcp(t) : await probeHttps(t));
    }
    const reachable = targets.filter((x) => x.reachable).length;
    ctx.ok({
      outboundAllowed: reachable === targets.length,
      reachableCount: reachable + '/' + targets.length,
      nodeVersion: process.version,
      targets
    });
  });

  app.get('/api/system/export', (ctx) => {
    ctx.requireRole('ADMIN');
    // 脱敏：导出快照不泄露凭证。密码字段置空；如需完整回灌，请使用服务端 state.json 文件。
    const clone = JSON.parse(JSON.stringify(db.state));
    if (Array.isArray(clone.users)) {
      for (const u of clone.users) if (u && 'password' in u) u.password = null;
    }
    ctx.ok(clone);
  });

  app.post('/api/system/import', (ctx) => {
    ctx.requireRole('ADMIN');
    const u = ctx.user;
    try {
      const r = db.restoreAll(ctx.body);
      console.warn(`[system] 管理员 ${u ? u.username : '?'} 执行了覆盖式数据导入（total=${r.total}, tables=${r.tables}）`);
      ctx.ok(r);
    } catch (e) {
      throw biz(e.message);
    }
  });
};
