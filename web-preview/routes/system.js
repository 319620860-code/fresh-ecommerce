'use strict';
/**
 * 系统运维接口：持久化诊断 + 数据快照导出/导入。
 *
 * 用途：云端沙箱重建（或重新发布导致数据目录被重置）后，用导出文件一键回灌演示数据。
 *  - GET  /api/system/diag    公开，仅返回运行状态与落盘健康度，不含业务数据
 *  - GET  /api/system/export  管理员，导出完整状态对象（即 state.json 内容）
 *  - POST /api/system/import  管理员，覆盖式导入状态对象
 */
const db = require('../lib/store');
const { biz } = require('../lib/core');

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
