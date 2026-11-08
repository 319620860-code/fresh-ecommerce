#!/usr/bin/env node
'use strict';
/**
 * 测试残留扫描 CLI（发布前闸门 scripts/prepublish_seed_check.py 调用；也可单独执行）。
 *
 * 数据源优先级：
 *   1) --state <path>                    读取导出的 state.json（离线核对/回归）
 *   2) PREPUBLISH_ONLINE_STATE           同上，走环境变量
 *   3) PREPUBLISH_ONLINE_BASE + PREPUBLISH_ONLINE_SHARECODE
 *                                        线上拉取 /api/system/export（登录用 PREPUBLISH_ONLINE_USER，
 *                                        默认 admin；口令取 DEMO_LOGIN_PASSWORD / DEMO_PASSWORD）
 * 都没配置时输出 skipped 并以退出码 3 结束（闸门记为 SKIP，不阻塞发布，但会明确写进清单）。
 *
 * 识别规则见 web-online/lib/test-residue.js（闸门与管理端清理接口共用同一实现）。
 */
const fs = require('fs');
const path = require('path');
const { scan } = require(path.join(__dirname, '..', 'web-online', 'lib', 'test-residue.js'));

function arg(name, def) {
  const i = process.argv.indexOf(`--${name}`);
  if (i < 0) return def;
  const v = process.argv[i + 1];
  return v && !v.startsWith('--') ? v : true;
}

function env(...names) {
  for (const n of names) { if (process.env[n]) return process.env[n]; }
  return null;
}

async function fetchOnline() {
  const base = String(env('PREPUBLISH_ONLINE_BASE', 'ONLINE_BASE') || '').replace(/\/$/, '');
  const share = env('PREPUBLISH_ONLINE_SHARECODE', 'ONLINE_SHARECODE') || '';
  const user = env('PREPUBLISH_ONLINE_USER') || 'admin';
  const pass = env('DEMO_LOGIN_PASSWORD', 'DEMO_PASSWORD');
  if (!base) return null;
  if (!pass) throw new Error('缺少 DEMO_LOGIN_PASSWORD，无法登录线上导出状态');

  const sep = (p) => `${base}${p}${p.includes('?') ? '&' : '?'}sharecode=${encodeURIComponent(share)}`;
  const login = await fetch(sep('/api/auth/login'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: user, password: pass })
  });
  const lj = await login.json().catch(() => null);
  const token = lj && lj.data && (lj.data.token || lj.data.accessToken);
  if (!token) throw new Error(`线上登录失败（status=${login.status}, code=${lj && lj.code}）`);

  const res = await fetch(sep('/api/system/export'), { headers: { 'X-Auth-Token': token } });
  const json = await res.json().catch(() => null);
  if (res.status !== 200 || !json || !json.data) {
    throw new Error(`线上状态导出失败（status=${res.status}, code=${json && json.code}）`);
  }
  return { source: `${base}/api/system/export`, data: json.data };
}

(async () => {
  const statePath = arg('state') || env('PREPUBLISH_ONLINE_STATE');
  let source;
  let data;
  try {
    if (statePath && statePath !== true) {
      source = statePath;
      data = JSON.parse(fs.readFileSync(statePath, 'utf8'));
      if (data && data.data && typeof data.data === 'object') data = data.data; // 兼容 /api/system/export 原始响应
    } else {
      const online = await fetchOnline();
      if (!online) {
        console.log(JSON.stringify({ skipped: '未配置线上数据源（PREPUBLISH_ONLINE_BASE/SHARECODE 或 --state）' }));
        process.exit(3);
      }
      source = online.source;
      data = online.data;
    }
  } catch (e) {
    console.log(JSON.stringify({ error: e.message }));
    process.exit(2);
  }

  const result = scan(data);
  console.log(JSON.stringify({ source, checkedAt: new Date().toISOString(), ...result }, null, 2));
})();
