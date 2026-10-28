'use strict';
/**
 * 种子指纹提醒的自测（离线、零副作用）
 * 判据：`SEED_VERSION` 没升但 `data/seed.js` 内容变了时，启动日志必须提醒；
 * 一致时不得打扰；无历史状态（旧 state 无指纹）时以当前种子为基线、不得误报。
 * 背景：本地 localhost 演示靠版本号决定是否重灌种子，「改了种子忘了升版本」过去
 * 完全静默——新播的演示行不出现，人只能靠删 state.json 猜。
 * 隔离方式：STATE_DIR / STATE_FILE 全部指向系统临时目录，绝不碰 app-data。
 *
 * 用法: node tests/seed_hash_guard_selftest.cjs
 */
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');

const ROOT = path.join(__dirname, '..');
const STORE = path.join(ROOT, 'web-preview', 'lib', 'store.js');
const SEED_JS = path.join(ROOT, 'web-preview', 'data', 'seed.js');
const TMP_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'fresh-seedhash-'));

const realHash = crypto.createHash('sha256').update(fs.readFileSync(SEED_JS)).digest('hex').slice(0, 16);
const SEED_VERSION = Number(fs.readFileSync(STORE, 'utf8').match(/const SEED_VERSION = (\d+)/)[1]);

let pass = 0, fail = 0;
function check(name, cond, extra = '') {
  if (cond) { pass++; console.log(`  \u2714 ${name}${extra ? '  — ' + extra : ''}`); }
  else { fail++; console.log(`  \u2718 ${name}${extra ? '  — ' + extra : ''}`); }
}

/** 用给定的落盘状态跑一次 store 加载，返回其中「种子指纹」相关的 warn 文本 */
function loadWith(seedHash) {
  const file = path.join(TMP_DIR, `state-${seedHash === null ? 'none' : seedHash === realHash ? 'same' : 'other'}.json`);
  const st = { seq: {}, version: 1, createdAt: Date.now(), seedVersion: SEED_VERSION, users: [{ id: 9001, username: 'probe', role: 'USER' }] };
  if (seedHash !== null) st.seedHash = seedHash;
  fs.writeFileSync(file, JSON.stringify(st));
  process.env.STATE_DIR = TMP_DIR;
  process.env.STATE_FILE = file;
  delete require.cache[require.resolve(STORE)];
  const lines = [];
  const origWarn = console.warn;
  console.warn = (m) => lines.push(String(m));
  try {
    require(STORE);
  } finally {
    console.warn = origWarn;
  }
  return lines.filter((l) => !/部署目录外不可写/.test(l)).join(' | ');
}

console.log(`\n== 种子指纹提醒自测（SEED_VERSION=${SEED_VERSION}）==`);
check('指纹不一致时提醒「改了种子没升版本」', /已改动但 SEED_VERSION/.test(loadWith('0000000000000000')));
check('指纹一致时不打扰', loadWith(realHash) === '');
check('旧状态无指纹时不误报', loadWith(null) === '');

/* 新播的种子必须把指纹写进状态，否则下一轮无从比对 */
delete process.env.STATE_FILE;
process.env.STATE_FILE = path.join(TMP_DIR, 'state-fresh.json');
delete require.cache[require.resolve(STORE)];
const store = require(STORE);
check('重新播种后状态带指纹', store.state.seedHash === realHash, String(store.state.seedHash));

fs.rmSync(TMP_DIR, { recursive: true, force: true });
console.log(`\nPASS ${pass} / FAIL ${fail}`);
process.exit(fail ? 1 : 0);
