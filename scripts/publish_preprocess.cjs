#!/usr/bin/env node
'use strict';
/**
 * 发布预处理：构建前端 → 把产物对齐到三处静态目录 → 把 web-preview 的 Node 代码同步到 web-online
 * → 用盘上全量比对判齐平，并打印线上入口 hash。
 *
 * 线上（*.app.workbuddy.host）跑的是 web-online 这份零依赖 Node 演示后端；发布动作本身由 WorkBuddy
 * 侧执行（Qoder 会话没有 workbuddy_sites_deploy 工具），所以本脚本把发布前能自动化的部分做完，
 * 剩下只在 WorkBuddy 点一次「发布」。
 *
 * 发布前固定最后一道：种子数据闸门（scripts/prepublish_seed_check.py）。连库核对计数基线、
 * 库存账实/券计数/秒杀对账一致性、三端登录与首页数据可用性；不过就 exit 1，不生成发布令牌，
 * web-online 服务不会启动，WorkBuddy 发布必然失败。闸门排在构建/同步之后，令牌哈希对应最终产物。
 *
 * 用法：
 *   node scripts/publish_preprocess.cjs                    # 构建 + 同步 + 种子闸门 + 校验
 *   node scripts/publish_preprocess.cjs --restore-seed     # 同上，闸门阶段先恢复种子数据到基线
 *   node scripts/publish_preprocess.cjs --seed-gate-only   # 只跑种子闸门（发布前快速体检）
 *   node scripts/publish_preprocess.cjs --skip-build       # 跳过构建，直接用现有 frontend/dist
 *   node scripts/publish_preprocess.cjs --check            # 只校验不写盘，未齐平 exit 1（不跑种子闸门）
 *   node scripts/publish_preprocess.cjs --check-assets     # 只查产物自洽性（见下），不需要 frontend/dist
 *
 * 三个可选开关：
 *   --targets web-preview[,node…]  只处理这几处。web-online/ 与 backend static 都不入库，CI 检出根本没有。
 *   --force-sync                   产物侧存在手改（与上次同步留痕不符）时仍强行覆盖，并把清单写入
 *                                  web-online/data/sync-drift.log。默认遇到这种情况直接 exit 1。
 *
 * 为什么 CI 用 --check-assets 而不是 --check：本仓库 core.autocrlf=true 且没有 .gitattributes，
 * 同一份源码在 Linux(LF) 与 Windows(CRLF) 下构建出的 chunk 内容哈希名不同（实测 209 vs 207 个文件、
 * 多数名字对不上），所以「新构建产物 vs 已提交产物」的逐文件比对在 CI 里必然假红。
 * --check-assets 改查一个与环境无关的判据：从 index.html 出发，顺着 chunk 里的产物引用
 * （`"./Xxx-hash.js"` 动态 import、`"assets/Xxx-hash.css"` preload 依赖数组）爬完整懒加载图，
 * 被引用的每个文件都必须在盘上——正好覆盖历史事故「同步时实例还在跑，只拷上一半
 * （缺 30 个 CSS + 12 个 JS）→ 页面白屏只剩 404」，实测覆盖全部 209 个产物。
 */
const { spawnSync } = require('node:child_process');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.resolve(__dirname, '..');
const DIST = path.join(ROOT, 'frontend', 'dist');
const PREVIEW = path.join(ROOT, 'web-preview');
const ONLINE = path.join(ROOT, 'web-online');

/** 静态产物对齐目标：web-preview（本地演示）、backend static（打进 jar）、web-online（线上发布副本） */
const STATIC_TARGETS = [['web-preview', PREVIEW], ['web-online', ONLINE],
  ['backend-static', path.join(ROOT, 'backend', 'src', 'main', 'resources', 'static')]];
/** dist 内视为权威的目录与根文件 */
const DIST_DIRS = ['assets', 'products'];
const DIST_FILES = ['index.html', 'favicon.svg'];
/** web-preview → web-online 同步的 Node 代码 */
const NODE_DIRS = ['lib', 'routes'];
/**
 * data/ 不能整目录同步：state.json 是线上运行数据，本地副本会把它们覆盖掉，只点名同步种子代码。
 * data/seed.js 已纳入源（web-preview/data/seed.js），因此种子改动能被 git 追踪、也能正常同步；
 * 它属于「点名复制」而非「镜像目录」，所以产物侧的 state.json / prepublish_gate.json 不会被删。
 */
const NODE_FILES = ['server.js', 'package.json', 'data/seed.js'];

const argv = process.argv.slice(2);
const CHECK = argv.includes('--check');
const CHECK_ASSETS = argv.includes('--check-assets');
const SEED_GATE_ONLY = argv.includes('--seed-gate-only');
const RESTORE_SEED = argv.includes('--restore-seed');
const FORCE_SYNC = argv.includes('--force-sync');
const SKIP_BUILD = argv.includes('--skip-build') || CHECK || CHECK_ASSETS;
const TARGETS = (() => {
  const i = argv.indexOf('--targets');
  if (i < 0) return null;
  const names = (argv[i + 1] || '').split(',').map((s) => s.trim()).filter(Boolean);
  if (!names.length) fail('--targets 后面要跟逗号分隔的目标名（web-preview / web-online / backend-static / node）');
  const unknown = names.filter((n) => !['web-preview', 'web-online', 'backend-static', 'node'].includes(n));
  if (unknown.length) fail(`--targets 不认的名字：${unknown.join(',')}（可选 web-preview / web-online / backend-static / node）`);
  return names;
})();
const wants = (name) => !TARGETS || TARGETS.includes(name);

function fail(msg) {
  console.error(`FAIL ${msg}`);
  process.exit(1);
}

function listFiles(dir, base = dir, out = []) {
  if (!fs.existsSync(dir)) return out;
  for (const name of fs.readdirSync(dir, { withFileTypes: true })) {
    const abs = path.join(dir, name.name);
    if (name.isDirectory()) listFiles(abs, base, out);
    else out.push(path.relative(base, abs).split(path.sep).join('/'));
  }
  return out;
}

function md5(abs) {
  return crypto.createHash('md5').update(fs.readFileSync(abs)).digest('hex');
}

/**
 * 盘上比对，齐平判据的唯一来源：以 srcRoot 为准列出目标缺失 / 内容不同 / 多余的相对路径。
 * 只看入口 hash 不够——index.html 一致但懒加载 chunk 缺失同样白屏，故比对整个文件集。
 */
function compareTrees(srcRoot, dstRoot, dirs, files) {
  const out = { missing: [], differing: [], stale: [] };
  for (const dir of dirs) {
    const s = path.join(srcRoot, dir);
    const d = path.join(dstRoot, dir);
    const srcSet = new Set(listFiles(s));
    const dstSet = new Set(listFiles(d));
    for (const rel of srcSet) {
      if (!dstSet.has(rel)) out.missing.push(`${dir}/${rel}`);
      else if (md5(path.join(s, rel)) !== md5(path.join(d, rel))) out.differing.push(`${dir}/${rel}`);
    }
    for (const rel of dstSet) if (!srcSet.has(rel)) out.stale.push(`${dir}/${rel}`);
  }
  for (const name of files) {
    const a = path.join(srcRoot, name);
    const b = path.join(dstRoot, name);
    if (!fs.existsSync(a)) continue;
    if (!fs.existsSync(b)) out.missing.push(name);
    else if (md5(a) !== md5(b)) out.differing.push(name);
  }
  return out;
}

/**
 * 单目录对齐：复制缺失/内容不同的文件，删除目标里多出的旧文件。
 * 逐文件操作而非整目录 rm -rf：实例仍持有句柄时批量递归删除会静默半途而废。
 */
function mirrorDir(srcDir, dstDir) {
  const src = new Set(listFiles(srcDir));
  const dst = new Set(listFiles(dstDir));
  const copied = [];
  const removed = [];
  for (const rel of src) {
    const s = path.join(srcDir, rel);
    const d = path.join(dstDir, rel);
    if (!dst.has(rel) || md5(s) !== md5(d)) {
      fs.mkdirSync(path.dirname(d), { recursive: true });
      fs.copyFileSync(s, d);
      copied.push(rel);
    }
  }
  for (const rel of dst) {
    if (!src.has(rel)) {
      fs.rmSync(path.join(dstDir, rel), { force: true });
      removed.push(rel);
    }
  }
  return { copied, removed };
}

function mirrorFiles(srcRoot, dstRoot, dirs, files) {
  const copied = [];
  const removed = [];
  for (const dir of dirs) {
    const r = mirrorDir(path.join(srcRoot, dir), path.join(dstRoot, dir));
    copied.push(...r.copied.map((x) => `${dir}/${x}`));
    removed.push(...r.removed.map((x) => `${dir}/${x}`));
  }
  for (const name of files) {
    const a = path.join(srcRoot, name);
    const b = path.join(dstRoot, name);
    if (!fs.existsSync(a)) continue;
    if (!fs.existsSync(b) || md5(a) !== md5(b)) {
      fs.copyFileSync(a, b);
      copied.push(name);
    }
  }
  return { copied, removed };
}

/**
 * 同步留痕：记录上次同步写入 web-online 的文件指纹。
 * 没有它就无法区分「源头正常前进（该覆盖）」和「产物侧被人手改（覆盖即丢代码）」。
 */
const SYNC_MANIFEST = path.join(ONLINE, 'data', 'sync-manifest.json');

function syncRels(root) {
  const rels = [];
  for (const dir of NODE_DIRS) {
    rels.push(...listFiles(path.join(root, dir)).map((r) => `${dir}/${r}`));
  }
  for (const name of NODE_FILES) {
    if (fs.existsSync(path.join(root, name))) rels.push(name);
  }
  return rels;
}

function readSyncManifest() {
  try {
    return JSON.parse(fs.readFileSync(SYNC_MANIFEST, 'utf8')) || {};
  } catch (e) {
    return {};
  }
}

function writeSyncManifest() {
  const map = {};
  for (const rel of syncRels(ONLINE)) map[rel] = md5(path.join(ONLINE, rel));
  fs.mkdirSync(path.dirname(SYNC_MANIFEST), { recursive: true });
  fs.writeFileSync(SYNC_MANIFEST, JSON.stringify(map, null, 2));
}

/**
 * 同步漂移守卫：web-preview 是源，web-online 是产物，mirrorFiles 会删除/覆盖产物侧的一切差异。
 * 判据：产物当前 md5 ≠ 上次同步写入的 md5，且 ≠ 源头当前 md5 → 产物侧被手改。
 * 无留痕基线时（首次运行/新增文件）无法判定方向，不拦，避免把正常的源头前进误报成漂移。
 * @returns {string[]} 漂移文件相对路径
 */
function detectSyncDrift() {
  const manifest = readSyncManifest();
  const drift = [];
  for (const rel of syncRels(PREVIEW)) {
    const a = path.join(PREVIEW, rel);
    const b = path.join(ONLINE, rel);
    if (!fs.existsSync(b)) continue;
    const dm = md5(b);
    if (md5(a) === dm) continue;      // 两侧一致，无漂移
    if (!manifest[rel]) continue;     // 没有基线，无法判定方向
    if (manifest[rel] === dm) continue; // 产物自上次同步未动，只是源头前进了
    drift.push(rel);
  }
  return drift;
}

function stepSyncDriftGuard() {
  const drift = detectSyncDrift();
  if (!drift.length) return;
  const list = drift.slice(0, 10).join(', ') + (drift.length > 10 ? ' …' : '');
  if (CHECK) {
    console.log(`[同步] 漂移告警：web-online 有 ${drift.length} 个文件被手改（${list}）`);
    return;
  }
  if (!FORCE_SYNC) {
    fail(`web-online 存在只改在产物上的 Node 代码（${drift.length} 个：${list}）。`
      + '继续同步会静默覆盖它们；请先回填 web-preview，确认丢弃则加 --force-sync。');
  }
  console.log(`[同步] WARN 已按 --force-sync 覆盖 ${drift.length} 个产物侧手改（${list}）`);
  try {
    fs.mkdirSync(path.join(ONLINE, 'data'), { recursive: true });
    fs.appendFileSync(path.join(ONLINE, 'data', 'sync-drift.log'),
      `[${new Date().toISOString()}] force-sync 覆盖 ${drift.length} 个产物侧改动：${drift.join(', ')}\n`);
  } catch (e) {
    console.log(`[同步] WARN 漂移留痕写入失败：${e.message}`);
  }
}

/**
 * 发布动作的固定前置步骤：种子数据闸门。
 * 判据、基线、留痕全部在 prepublish_seed_check.py 内；这里只负责在构建/同步之前强制运行，
 * 不通过就不进入发布预处理。连接参数与演示口令走环境变量，脚本里不落明文。
 * --check / --check-assets 是只读校验模式，不发布，因此不触发闸门。
 */
function stepSeedGate() {
  if (CHECK || CHECK_ASSETS) {
    console.log(`[种子闸门] ${CHECK ? '--check' : '--check-assets'} 只读校验模式，跳过`);
    return;
  }
  const gate = path.join(ROOT, 'scripts', 'prepublish_seed_check.py');
  const args = [gate];
  if (RESTORE_SEED) args.push('--restore');
  console.log(`[种子闸门] ${RESTORE_SEED ? '恢复并复检' : '检查'}种子数据基线 …`);
  const interpreters = [...new Set([process.env.PREPUBLISH_PYTHON, 'python', 'python3'].filter(Boolean))];
  let lastError = null;
  for (const py of interpreters) {
    const r = spawnSync(py, args, { cwd: ROOT, stdio: 'inherit' });
    if (r.error) {
      lastError = r.error;
      if (r.error.code === 'ENOENT') continue;
      fail(`无法执行 ${py}：${r.error.message}（可用 PREPUBLISH_PYTHON 指定解释器，需安装 pymysql）`);
    }
    if (r.status !== 0) {
      fail('种子数据闸门未通过：不允许发布。按上方失败项修复，或用 --restore-seed 恢复基线后重试。');
    }
    return;
  }
  fail(`找不到可用的 Python 解释器（${interpreters.join(' / ')}）：${lastError ? lastError.message : '未知原因'}`);

}

function stepBuild() {
  if (SKIP_BUILD) {
    console.log(`[构建] 跳过（${CHECK ? '--check' : '--skip-build'}），直接用 frontend/dist`);
  } else {
    console.log('[构建] npm run build …');
    const r = spawnSync('npm run build', { cwd: path.join(ROOT, 'frontend'), shell: true, encoding: 'utf8' });
    if (r.status !== 0) {
      console.error((r.stderr || '') + (r.stdout || ''));
      fail('前端构建失败');
    }
    console.log(`      ${(r.stdout || '').trim().split('\n').slice(-2).join(' ')}`);
  }
  if (!fs.existsSync(path.join(DIST, 'index.html'))) fail('frontend/dist/index.html 不存在，请先构建');
  console.log(`      dist 产物：assets ${listFiles(path.join(DIST, 'assets')).length} 个文件`);
}

function stepSync() {
  if (CHECK) {
    console.log('[同步] --check 模式，不写盘');
    return;
  }
  const statics = STATIC_TARGETS.filter(([name]) => wants(name));
  if (statics.length) {
    console.log('[同步] 静态目录对齐 dist → ' + statics.map(([n]) => n).join(' / '));
    for (const [name, target] of statics) {
      const r = mirrorFiles(DIST, target, DIST_DIRS, DIST_FILES);
      console.log(`      ${name.padEnd(14)} 复制 ${String(r.copied.length).padStart(3)} / 清除旧文件 ${String(r.removed.length).padStart(3)}`);
    }
  }
  if (!wants('node')) return;
  if (!fs.existsSync(ONLINE)) fail('web-online 目录不存在');
  // 先判漂移再覆盖：产物侧手改会被 mirrorFiles 删除，必须让它在动手前暴露出来
  stepSyncDriftGuard();
  console.log('[同步] web-preview → web-online Node 代码');
  const n = mirrorFiles(PREVIEW, ONLINE, NODE_DIRS, NODE_FILES);
  if (!CHECK) writeSyncManifest();
  if (!n.copied.length && !n.removed.length) {
    console.log('      两侧 Node 代码已一致');
  } else {
    n.copied.forEach((f) => console.log(`      同步 ${f}`));
    n.removed.forEach((f) => console.log(`      删除 web-online 多余文件 ${f}`));
  }
}

function entryJs(dir) {
  const html = fs.readFileSync(path.join(dir, 'index.html'), 'utf8');
  return [...html.matchAll(/\/assets\/([\w.-]+\.js)/g)].map((m) => m[1]);
}

/**
 * 产物自洽性判据（与环境无关，所以能挂 CI）：从 index.html 出发，顺着 chunk 里的产物引用爬完整懒加载图
 * —— `"./Xxx-hash.js"` 是动态 import，`"assets/Xxx-hash.css"` 是 preload 助手里的依赖数组——
 * 被引用的每个文件都必须在盘上。实测覆盖全部 209 个产物（132 js + 77 css），正好对应历史事故
 * 「同步时实例还在跑，只拷上一半（缺 30 个 CSS + 12 个 JS）→ 页面白屏只剩 404」。
 */
const ASSET_REF = /["'](?:\.\/|\/assets\/|assets\/)([\w.-]+\.(?:js|css))["']/g;

function checkAssetGraph(dir) {
  const assetsDir = path.join(dir, 'assets');
  if (!fs.existsSync(path.join(dir, 'index.html')) || !fs.existsSync(assetsDir)) {
    return { skipped: '缺 index.html 或 assets 目录' };
  }
  const onDisk = new Set(listFiles(assetsDir));
  const seen = new Set();
  const dangling = [];
  const queue = [...fs.readFileSync(path.join(dir, 'index.html'), 'utf8').matchAll(ASSET_REF)].map((m) => m[1]);
  while (queue.length) {
    const name = queue.shift();
    if (seen.has(name)) continue;
    seen.add(name);
    if (!onDisk.has(name)) {
      dangling.push(`assets/${name}`);
      continue;
    }
    if (!name.endsWith('.js')) continue;
    for (const m of fs.readFileSync(path.join(assetsDir, name), 'utf8').matchAll(ASSET_REF)) queue.push(m[1]);
  }
  return { chunks: seen.size, total: onDisk.size, dangling };
}

function stepCheckAssets() {
  console.log(`[产物自洽] index.html → 入口 chunk → 懒加载 chunk 引用图必须闭合${TARGETS ? `（--targets ${TARGETS.join(',')}）` : ''}`);
  let bad = 0;
  for (const [name, target] of STATIC_TARGETS) {
    if (!wants(name)) continue;
    if (!fs.existsSync(target)) {
      console.log(`      ${name.padEnd(16)} 跳过（目录不存在，CI 检出通常没有）`);
      continue;
    }
    const r = checkAssetGraph(target);
    if (r.skipped) {
      console.log(`      ${name.padEnd(16)} ${r.skipped}`);
      continue;
    }
    if (!r.dangling.length) {
      console.log(`      ${name.padEnd(16)} 引用图闭合：爬到 ${r.chunks}/${r.total} 个产物，缺失 0`);
      continue;
    }
    bad += r.dangling.length;
    console.error(`      ${name.padEnd(16)} 引用图断裂：爬到 ${r.chunks}/${r.total}，缺失 ${r.dangling.length}`);
    r.dangling.slice(0, 10).forEach((f) => console.error(`        ${f}`));
  }
  if (bad) fail(`产物自洽校验未通过，共 ${bad} 个被引用的 chunk 不在盘上`);
  console.log('OK 每个被引用的产物文件都在盘上（页面不会因缺文件而 404）');
}

function stepReport() {
  console.log('[校验] 盘上比对（缺 / 内容不同 / 多余 全部归零才算齐平）');
  const pairs = STATIC_TARGETS.filter(([name]) => wants(name))
    .map(([name, target]) => [name, compareTrees(DIST, target, DIST_DIRS, DIST_FILES)]);
  if (wants('node')) pairs.push(['web-online 代码', compareTrees(PREVIEW, ONLINE, NODE_DIRS, NODE_FILES)]);
  let bad = 0;
  for (const [name, c] of pairs) {
    const n = c.missing.length + c.differing.length + c.stale.length;
    if (!n) {
      console.log(`      ${name.padEnd(16)} 齐平`);
      continue;
    }
    bad += n;
    console.error(`      ${name.padEnd(16)} 未齐平：缺 ${c.missing.length} / 内容不同 ${c.differing.length} / 多余 ${c.stale.length}`);
    [...c.missing, ...c.differing, ...c.stale].slice(0, 6).forEach((f) => console.error(`        ${f}`));
  }
  if (bad) fail(`${CHECK ? '--check 判定' : '同步后校验'}未通过，共 ${bad} 个文件不对齐`);

  if (!(wants('node') || wants('web-online'))) {
    console.log(`\n本次范围为 ${pairs.map(([n]) => n).join(' / ')}，web-online 不在内，不打印发布指引。`);
    return;
  }
  if (!fs.existsSync(path.join(ONLINE, 'index.html'))) fail(`web-online 目录不存在：${ONLINE}`);
  console.log(`\n线上入口 JS：${entryJs(ONLINE).join(', ')}`);
  console.log(`待发布目录：${ONLINE}`);
  console.log('下一步：在 WorkBuddy 里对站点点一次「发布」（本脚本不发版，分享链接保持不变）。');
}

if (require.main === module) {
  // 直接执行才走构建/写盘；被 require（如 tests/publish_preprocess_selftest.cjs）时只暴露判据函数
  if (SEED_GATE_ONLY) stepSeedGate();
  else if (CHECK_ASSETS) stepCheckAssets();
  else { stepBuild(); stepSync(); stepSeedGate(); stepReport(); }
}

module.exports = { checkAssetGraph, compareTrees, listFiles, NODE_DIRS, NODE_FILES };
