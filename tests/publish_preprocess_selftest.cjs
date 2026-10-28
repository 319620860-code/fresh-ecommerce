#!/usr/bin/env node
'use strict';
/**
 * scripts/publish_preprocess.cjs 的判据自检：不起服务、不开浏览器、不写仓库目录，只用临时目录夹具。
 *
 * 为什么要有这个文件：「引用图闭合」这类判据最容易假绿。第一版正则只认 `./Xxx.js`，
 * 漏了 vite preload 依赖数组里的 `assets/Xxx-hash.css`，77 个 CSS chunk 一个都没爬到，
 * 却照样报「缺失 0」——看着全绿，其实什么都没查。这里主动制造缺失并要求必须报红，
 * 再对真实提交产物要求全绿，把这个坑钉住。
 *
 * 用法：node tests/publish_preprocess_selftest.cjs
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const ROOT = path.resolve(__dirname, '..');
const SCRIPT = path.join(ROOT, 'scripts', 'publish_preprocess.cjs');
const { checkAssetGraph, compareTrees } = require(SCRIPT);

let pass = 0;
let failed = 0;
function ok(cond, label, detail) {
  if (cond) {
    pass++;
    console.log(`PASS ${label}`);
  } else {
    failed++;
    console.log(`FAIL ${label}${detail === undefined ? '' : ` —— ${detail}`}`);
  }
}

function makeTree(indexHtml, chunks) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'publish-selftest-'));
  fs.writeFileSync(path.join(dir, 'index.html'), indexHtml);
  for (const [name, body] of Object.entries(chunks)) {
    const abs = path.join(dir, 'assets', name);
    fs.mkdirSync(path.dirname(abs), { recursive: true });
    fs.writeFileSync(abs, body);
  }
  return dir;
}

const ENTRY_JS = 'index-aaaa.js';
const ENTRY_CSS = 'index-bbbb.css';
const LAZY_JS = 'lazy-cccc.js';
const LAZY_CSS = 'lazy-dddd.css';   // 只出现在 preload 依赖数组里（"assets/xxx.css"）
const DEEP_CSS = 'deep-eeee.css';   // 由懒加载 chunk 再引用一层

const fixtureChunks = {
  [ENTRY_JS]: `import("./${LAZY_JS}");__vitePreload(()=>import("./${LAZY_JS}"),["./${LAZY_JS}","assets/${LAZY_CSS}"])`,
  [LAZY_JS]: `const c=["assets/${DEEP_CSS}"];export default c`,
  [ENTRY_CSS]: 'body{color:#000}',
  [LAZY_CSS]: '.a{color:red}',
  [DEEP_CSS]: '.b{color:blue}',
};
const fixtureHtml = `<!doctype html><html><head><link rel="stylesheet" href="/assets/${ENTRY_CSS}">`
  + `</head><body><script type="module" src="/assets/${ENTRY_JS}"></script></body></html>`;

// 1) 图闭合：五种引用形式（./js、"assets/css"、/assets/css、嵌套一层）都要爬到
const good = makeTree(fixtureHtml, fixtureChunks);
const g = checkAssetGraph(good);
ok(!g.skipped, '夹具图不应被跳过', JSON.stringify(g));
ok(g.chunks === 5, `应爬到 5 个产物（实得 ${g.chunks}）`);
ok(g.total === 5 && g.dangling.length === 0, '闭合夹具不应报缺失', JSON.stringify(g.dangling));

// 2) 缺 preload 数组里的 CSS —— 这一条专门盯第一版正则漏掉的形态
const missCss = makeTree(fixtureHtml, { ...fixtureChunks });
fs.rmSync(path.join(missCss, 'assets', LAZY_CSS));
const m = checkAssetGraph(missCss);
ok(m.dangling.length === 1 && m.dangling[0] === `assets/${LAZY_CSS}`,
  `删掉 ${LAZY_CSS} 必须报断裂（实报 ${JSON.stringify(m.dangling)}）`);

// 3) 缺懒加载 JS：自身断裂且其后代 CSS 也报缺失
const missJs = makeTree(fixtureHtml, { ...fixtureChunks });
fs.rmSync(path.join(missJs, 'assets', LAZY_JS));
const j = checkAssetGraph(missJs);
ok(j.dangling.includes(`assets/${LAZY_JS}`), `删掉 ${LAZY_JS} 必须报断裂（实报 ${JSON.stringify(j.dangling)}）`);
ok(!j.dangling.includes(`assets/${DEEP_CSS}`), '断链后的后代不应算缺失（无法再引用到）');

// 4) 目录不存在时是「跳过」而不是「失败」——CI 检出没有 web-online，靠这条不误红
const absent = checkAssetGraph(path.join(os.tmpdir(), 'publish-selftest-不存在的目录'));
ok(absent.skipped && !absent.dangling, '缺目录应返回 skipped 而非 dangling', JSON.stringify(absent));

// 5) compareTrees 三态判据（--check 的写盘前后校验都靠它）
const src = makeTree(fixtureHtml, fixtureChunks);
const dst = makeTree(fixtureHtml, { ...fixtureChunks, [ENTRY_CSS]: 'body{color:#fff}', [DEEP_CSS]: '.b{color:blue}' });
fs.rmSync(path.join(dst, 'assets', LAZY_CSS));
fs.writeFileSync(path.join(dst, 'assets', 'extra-ffff.js'), 'stale');
const c = compareTrees(src, dst, ['assets'], ['index.html']);
ok(c.missing.join() === `assets/${LAZY_CSS}`, `missing 应只含被删的 CSS（实得 ${JSON.stringify(c.missing)}）`);
ok(c.differing.join() === `assets/${ENTRY_CSS}`, `differing 应只含内容变了的 CSS（实得 ${JSON.stringify(c.differing)}）`);
ok(c.stale.join() === 'assets/extra-ffff.js', `stale 应只含目标多余的 JS（实得 ${JSON.stringify(c.stale)}）`);
ok(fs.existsSync(path.join(src, 'index.html')) && c.missing.concat(c.differing).every((x) => !x.includes('index.html')),
  '两侧一致的 index.html 不应出现在差异里');

// 6) 真实提交产物：入口图必须闭合，且爬到的数量要等于盘上数量（防 0/0 假绿）
const run = spawnSync(process.execPath, [SCRIPT, '--check-assets', '--targets', 'web-preview'],
  { cwd: ROOT, encoding: 'utf8' });
const out = (run.stdout || '') + (run.stderr || '');
const hit = out.match(/爬到\s+(\d+)\/(\d+)\s+个产物/);
ok(run.status === 0, `真实 web-preview 自检应退出 0（实际 ${run.status}）`, out.trim().split('\n').slice(-2).join(' / '));
ok(!!hit, '输出应包含「爬到 N/M 个产物」', out.trim());
if (hit) {
  const [chunks, total] = [Number(hit[1]), Number(hit[2])];
  ok(chunks === total && total > 100, `引用图应覆盖全部产物且非空（${chunks}/${total}）`);
  console.log(`      真实产物：${total} 个文件全部被引用图覆盖`);
}

// 7) 参数校验：写错目标名必须立刻失败，不能静默按全量跑
const badTargets = spawnSync(process.execPath, [SCRIPT, '--check-assets', '--targets', 'nope'],
  { cwd: ROOT, encoding: 'utf8' });
ok(badTargets.status === 1 && /不认的名字/.test(badTargets.stderr || ''), '--targets 乱写应 exit 1 并说明可选值');

// 8) Node 代码同步范围必须覆盖种子：2026-10-28 实测 web-online/data/seed.js 比本地少 275 行，
//    范围只列了 lib/routes，线上演示数据会长期落后本地。data/ 不能整目录同步（state.json 是运行数据），只点名种子文件。
const { NODE_DIRS, NODE_FILES } = require(SCRIPT);
ok(NODE_FILES.includes('data/seed.js'), `同步范围应点名 data/seed.js（实得 ${JSON.stringify(NODE_FILES)}）`);
ok(!NODE_DIRS.includes('data'), 'data/ 不能整目录同步，否则本地 state.json 会覆盖线上运行数据');
{
  const nsrc = fs.mkdtempSync(path.join(os.tmpdir(), 'publish-nodesync-'));
  const ndst = fs.mkdtempSync(path.join(os.tmpdir(), 'publish-nodesync-dst-'));
  fs.mkdirSync(path.join(nsrc, 'data'), { recursive: true });
  fs.writeFileSync(path.join(nsrc, 'data', 'seed.js'), 'v2');
  const n = compareTrees(nsrc, ndst, NODE_DIRS, NODE_FILES);
  ok(n.missing.includes('data/seed.js'), `目标缺种子时 compareTrees 应报 missing（实得 ${JSON.stringify(n.missing)}）`);
  fs.rmSync(nsrc, { recursive: true, force: true });
  fs.rmSync(ndst, { recursive: true, force: true });
}

for (const d of [good, missCss, missJs, src, dst]) fs.rmSync(d, { recursive: true, force: true });
console.log(`\nPASS ${pass} / FAIL ${failed}`);
process.exit(failed ? 1 : 0);
