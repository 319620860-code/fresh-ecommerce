'use strict';
/** 内存数据库：种子初始化 + JSON 落盘（原子写，失败静默） */
const fs = require('fs');
const path = require('path');
const { buildSeed } = require('../data/seed');
const { hashPassword, isHashed } = require('./password');

/**
 * 数据落盘目录。默认放部署目录之外（../../app-data）：重新发布只覆盖部署目录，
 * 不会清掉运行期产生的数据。云端沙箱可能不允许写父目录，故启动时逐个探测，
 * 首个可写者胜出；全部失败则回退到部署目录内 data/（同一次部署内仍可持久，
 * 但重新发布会随上传包覆盖）。探测结果通过 persistStatus() 对外暴露。
 */
const CANDIDATES = [
  process.env.STATE_DIR,
  path.join(__dirname, '..', '..', 'app-data'),
  path.join(__dirname, '..', 'data')
].filter(Boolean);

function probeWritable(dir) {
  fs.mkdirSync(dir, { recursive: true });
  const probe = path.join(dir, '.write-probe');
  fs.writeFileSync(probe, 'ok');
  fs.unlinkSync(probe);
}

let chosenDir = null;
let dirWritable = false;
const probeErrors = [];
for (const dir of CANDIDATES) {
  try {
    probeWritable(dir);
    chosenDir = dir;
    dirWritable = true;
    break;
  } catch (e) {
    probeErrors.push(`${dir} → ${e.code || e.message}`);
  }
}
if (!chosenDir) chosenDir = CANDIDATES[CANDIDATES.length - 1];

const STATE_FILE = process.env.STATE_FILE || path.join(chosenDir, 'state.json');
const PERSIST = process.env.PERSIST !== '0';
/** 种子结构版本：调整种子/表结构时 +1，启动时自动重播种子（旧状态不匹配即丢弃重建） */
const SEED_VERSION = 9;

/** 落盘健康状况（供 /api/system/diag 观测，写入失败不再只是静默 warn） */
const persistStats = {
  dir: chosenDir,
  file: STATE_FILE,
  dirWritable,
  probeErrors,
  saves: 0,
  fails: 0,
  lastSaveAt: null,
  lastError: null
};
if (!dirWritable) {
  console.warn('[store] 无任何可写数据目录，运行期数据将只存在内存中:', probeErrors.join(' | '));
} else if (chosenDir !== CANDIDATES[1]) {
  console.warn(`[store] 部署目录外不可写，数据回退到 ${chosenDir}`);
}

const TABLES = [
  'users', 'merchants', 'categories', 'products', 'seckills', 'presales',
  'seckillOrders', 'presaleOrders', 'couponTemplates', 'userCoupons',
  'orders', 'orderItems', 'payments', 'refunds', 'refundItems', 'traces',
  'addresses', 'cartItems', 'notifications', 'reviews', 'behaviors',
  'stockLogs', 'stockAlerts', 'temperatureRecords', 'suppliers', 'purchases',
  'invoices', 'withdrawals', 'settlements', 'riders', 'deliveryZones',
  'memberLevels', 'salesDaily', 'pointsLogs', 'slaAlerts', 'aftersaleTickets',
  'captchas', 'smsCodes'
];

function emptyState() {
  const st = { seq: {}, version: 1, createdAt: Date.now() };
  for (const t of TABLES) st[t] = [];
  return st;
}

function load() {
  if (PERSIST && fs.existsSync(STATE_FILE)) {
    try {
      const raw = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8'));
      if (raw && raw.version === 1 && raw.seedVersion === SEED_VERSION && Array.isArray(raw.users) && raw.users.length) {
        for (const t of TABLES) if (!Array.isArray(raw[t])) raw[t] = [];
        if (!raw.seq || typeof raw.seq !== 'object') raw.seq = {};
        console.log(`[store] 已从 ${path.basename(STATE_FILE)} 恢复状态（users=${raw.users.length}, orders=${raw.orders.length}）`);
        return raw;
      }
      if (raw && raw.version === 1) {
        console.log(`[store] 种子版本不匹配（${raw.seedVersion || '旧版'} → ${SEED_VERSION}），重新播种`);
      }
    } catch (e) {
      console.warn('[store] 状态文件损坏，使用种子数据重建:', e.message);
    }
  }
  const st = buildSeed();
  st.seedVersion = SEED_VERSION;
  return st;
}

const state = load();

/**
 * 密码哈希迁移：存量 / 种子中的明文密码在首次加载时就地哈希，杜绝明文落盘与导出泄露。
 * 幂等：已哈希的密码（scrypt$ 前缀）跳过，故重新加载不会重复哈希导致登录失败。
 */
(function migratePasswords() {
  let n = 0;
  for (const u of state.users) {
    if (u && u.password && !isHashed(u.password)) {
      u.password = hashPassword(u.password);
      n++;
    }
  }
  if (n) {
    try { save(); } catch (e) { /* 保存失败不阻断启动 */ }
    console.log(`[store] 已将 ${n} 个明文密码迁移为 scrypt 哈希`);
  }
})();

function nextId(table) {
  state.seq[table] = (state.seq[table] || 0) + 1;
  return state.seq[table];
}

/** 启动时校正自增序列，避免与已有数据冲突 */
function syncSeq() {
  for (const t of TABLES) {
    const arr = state[t];
    let max = state.seq[t] || 0;
    for (const it of arr) if (it && typeof it.id === 'number' && it.id > max) max = it.id;
    state.seq[t] = max;
  }
}
syncSeq();

/** 存量补齐：已发货/在途冷链订单补运单号（与后端 migration_coldchain_order_binding 回填同口径） */
(function backfillColdChainWaybill() {
  let n = 0;
  for (const o of state.orders) {
    const inTransitOrLater = ['SHIPPED', 'DELIVERED', 'COMPLETED'].includes(o.status);
    if (o && o.deliveryType === 'COLD_CHAIN' && inTransitOrLater && !o.waybillNo) {
      o.waybillNo = `CC${o.orderNo}`;
      n++;
    }
  }
  if (n) console.log(`[store] 已为 ${n} 单冷链订单补运单号`);
})();

let saveTimer = null;
function save() {
  if (!PERSIST) return;
  if (saveTimer) return;
  saveTimer = setTimeout(() => {
    saveTimer = null;
    try {
      const tmp = STATE_FILE + '.tmp';
      fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true });
      fs.writeFileSync(tmp, JSON.stringify(state));
      fs.renameSync(tmp, STATE_FILE);
      persistStats.saves += 1;
      persistStats.lastSaveAt = Date.now();
      persistStats.lastError = null;
    } catch (e) {
      persistStats.fails += 1;
      persistStats.lastError = e.code ? `${e.code}: ${e.message}` : e.message;
      console.warn('[store] 状态持久化失败（不影响运行）:', e.message);
    }
  }, 400);
}

/** 立即落盘（导入等需要确保写完的场景） */
function flush() {
  if (!PERSIST) return;
  if (saveTimer) { clearTimeout(saveTimer); saveTimer = null; }
  try {
    const tmp = STATE_FILE + '.tmp';
    fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true });
    fs.writeFileSync(tmp, JSON.stringify(state));
    fs.renameSync(tmp, STATE_FILE);
    persistStats.saves += 1;
    persistStats.lastSaveAt = Date.now();
    persistStats.lastError = null;
  } catch (e) {
    persistStats.fails += 1;
    persistStats.lastError = e.code ? `${e.code}: ${e.message}` : e.message;
    console.warn('[store] 状态持久化失败:', e.message);
  }
}

/** 持久化健康快照：含数据文件实际大小与最后写入时间 */
function persistStatus() {
  let fileStat = null;
  try {
    const s = fs.statSync(STATE_FILE);
    fileStat = { size: s.size, mtime: new Date(s.mtimeMs).toISOString() };
  } catch {
    fileStat = null;
  }
  return {
    enabled: PERSIST,
    seedVersion: SEED_VERSION,
    ...persistStats,
    exists: !!fileStat,
    fileStat
  };
}

/**
 * 覆盖式恢复数据（供 /api/system/import 使用）。
 * 就地替换各表数组，保持 db.state 引用不变（各路由模块持有该引用）。
 * seedVersion 统一改写为当前版本，否则下次启动会判定版本不匹配而重新播种。
 */
function restoreAll(data) {
  if (!data || typeof data !== 'object' || data.version !== 1) {
    throw new Error('状态对象结构不正确（version 必须为 1）');
  }
  let total = 0;
  const next = {};
  for (const t of TABLES) {
    const arr = Array.isArray(data[t]) ? data[t] : [];
    next[t] = arr;
    total += arr.length;
  }
  if (!total) throw new Error('状态对象为空，拒绝导入');
  for (const t of TABLES) state[t] = next[t];
  state.seq = data.seq && typeof data.seq === 'object' ? data.seq : {};
  state.seedVersion = SEED_VERSION;
  syncSeq();
  flush();
  return { total, tables: TABLES.length };
}

function reset() {
  const fresh = buildSeed();
  for (const t of TABLES) state[t] = fresh[t];
  state.seq = fresh.seq;
  save();
}

/* ================= 店铺宣传页（按商家分槽） ================= */

/** 宣传页配置槽表。旧版为全局单份结构（{link,qrFile,merchantId}），首次访问自动迁移到 byMerchant */
function promoSlots() {
  const s = state.promoSettings;
  if (s && s.byMerchant) return s.byMerchant;
  const migrated = {};
  if (s && (s.link || s.qrFile)) {
    migrated[s.merchantId || 1] = { link: s.link || null, qrFile: s.qrFile || null, updatedAt: s.updatedAt || null };
  }
  state.promoSettings = { byMerchant: migrated };
  return migrated;
}

/** 解析宣传页归属商家：优先 ?shop= 指定；否则取第一个已配置的过审商家；否则第一家过审店铺 */
function resolvePromoMerchant(shopId) {
  const slots = promoSlots();
  const approved = state.merchants.filter((m) => m.auditStatus === 'APPROVED');
  let m = null;
  if (shopId) m = approved.find((x) => x.id === shopId) || state.merchants.find((x) => x.id === shopId) || null;
  if (!m) m = approved.find((x) => { const s2 = slots[x.id]; return s2 && (s2.link || s2.qrFile); }) || approved[0] || state.merchants[0] || null;
  return { merchant: m, slot: m ? slots[m.id] || null : null };
}

const db = {
  state, nextId, save, flush, reset, TABLES, SEED_VERSION,
  persistStatus, restoreAll, syncSeq, promoSlots, resolvePromoMerchant
};
module.exports = db;
