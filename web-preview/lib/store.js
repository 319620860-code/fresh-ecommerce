'use strict';
/** 内存数据库：种子初始化 + JSON 落盘（原子写，失败静默） */
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { buildSeed } = require('../data/seed');
const { hashPassword, isHashed } = require('./password');
const U = require('./util');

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
const SEED_VERSION = 16;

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
  'memberLevels', 'salesDaily', 'pointsLogs', 'slaAlerts', 'aftersaleTickets', 'platformTickets',
  'captchas', 'smsCodes', 'blindBoxes', 'blindBoxItems', 'greenLedger', 'inviteRecords',
  'cardKeyBatches', 'cardKeys'
];

function emptyState() {
  const st = { seq: {}, version: 1, createdAt: Date.now() };
  for (const t of TABLES) st[t] = [];
  return st;
}

/**
 * 种子内容指纹：取 `data/seed.js` 源码的哈希。
 * 落盘状态只在 `SEED_VERSION` 变化时重灌，所以「改了种子但忘了升版本」会让本地
 * localhost 演示一直读到旧数据且毫无提示。这里不参与判定、只用于启动时提醒。
 */
function seedFingerprint() {
  try {
    return crypto.createHash('sha256').update(fs.readFileSync(path.join(__dirname, '..', 'data', 'seed.js'))).digest('hex').slice(0, 16);
  } catch {
    return '';
  }
}

function load() {
  if (PERSIST && fs.existsSync(STATE_FILE)) {
    try {
      const raw = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8'));
      if (raw && raw.version === 1 && raw.seedVersion === SEED_VERSION && Array.isArray(raw.users) && raw.users.length) {
        for (const t of TABLES) if (!Array.isArray(raw[t])) raw[t] = [];
        if (!raw.seq || typeof raw.seq !== 'object') raw.seq = {};
        const fp = seedFingerprint();
        if (raw.seedHash && fp && raw.seedHash !== fp) {
          console.warn(`[store] data/seed.js 已改动但 SEED_VERSION 仍是 ${SEED_VERSION}：本地读到的是旧种子数据，新播的演示行不会出现。要让它们生效请把 SEED_VERSION +1 后重启（重启会重灌、运行期演示数据清零，发布前先 /api/system/export 备份）`);
        } else if (!raw.seedHash && fp) {
          raw.seedHash = fp; // 旧状态无指纹，以当前种子文件为基线，之后的改动才可比对
        }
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
  // 新增表在旧种子/旧状态中不存在时补齐为空数组，避免 syncSeq 等遍历非数组
  for (const t of TABLES) if (!Array.isArray(st[t])) st[t] = [];
  st.seedVersion = SEED_VERSION;
  st.seedHash = seedFingerprint();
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

/**
 * 配送区域数据自愈：种子此前把「成都市近郊（双流/温江/郫都）」标成不支持冷链，
 * 但两家门店地址都在近郊区（优选生鲜旗舰店在双流、冷鲜世家在郫都），口径自相矛盾。
 * 这里把该行的冷链支持补成 1；幂等，已是 1 就跳过，不触发重灌。
 */
(function repairDeliveryZones() {
  let n = 0;
  for (const z of state.deliveryZones || []) {
    if (String(z.zoneName || '').includes('成都市近郊') && Number(z.coldChainSupported) !== 1) {
      z.coldChainSupported = 1;
      n++;
    }
  }
  if (n) {
    try { save(); } catch (e) { /* 保存失败不阻断启动 */ }
    console.log(`[store] 配送区域冷链支持已修正 ${n} 处（成都市近郊：门店就在双流/郫都）`);
  }
})();

/**
 * 骑手运力数据自愈：
 * 1) 补齐并单字段（老库里骑手没有 maxLoad/serviceRadiusKm/merchantId）；
 * 2) 超出「并单容量」的占用单挪给仍有余量的骑手，都没有余量就解绑（发货时会重新就近挂单）。
 * 运力口径是「一名骑手按 maxLoad 承载多单」，种子/历史数据里多条占用单都挂在 riderId=1，
 * 运力页会显示「一人挂 4 单」，与口径自相矛盾，故按订单 id 顺序重排。
 */
(function rebalanceRiderLoad() {
  const OCC = ['CREATED', 'PAID', 'SHIPPED', 'DELIVERED'];
  const riders = (state.riders || []).slice().sort((a, b) => a.id - b.id);
  if (!riders.length) return;
  const maxLoadOf = (r) => (!r.maxLoad || r.maxLoad < 1 ? 3 : r.maxLoad);
  let patched = 0;
  for (const r of riders) {
    if (!r.maxLoad) { r.maxLoad = 3; patched++; }
    if (!r.serviceRadiusKm) { r.serviceRadiusKm = 3.0; patched++; }
    if (r.merchantId == null) { r.merchantId = 1; patched++; }
    if (r.userId === undefined) { r.userId = null; patched++; }
  }
  const load = new Map(riders.map((r) => [r.id, []]));
  for (const o of state.orders) {
    if (!OCC.includes(o.status) || o.riderId == null) continue;
    const list = load.get(o.riderId);
    if (list) list.push(o);
    else load.set(o.riderId, [o]);
  }
  let moved = 0;
  for (const [rid, list] of [...load.entries()]) {
    const rider = riders.find((r) => r.id === rid);
    const cap = rider ? maxLoadOf(rider) : 1;
    if (list.length <= cap) continue;
    list.sort((a, b) => a.id - b.id);
    for (const o of list.slice(cap)) {
      const free = riders.find((r) => r.id !== rid && (load.get(r.id) || []).length < maxLoadOf(r));
      if (free) {
        o.riderId = free.id;
        o.riderName = free.name;
        const fl = load.get(free.id) || [];
        fl.push(o);
        load.set(free.id, fl);
      } else {
        o.riderId = null;
        o.riderName = null;
      }
      moved++;
    }
    load.set(rid, list.slice(0, cap));
  }
  if (moved || patched) {
    try { save(); } catch (e) { /* 保存失败不阻断启动 */ }
    if (moved) console.log(`[store] 骑手运力已按并单容量纠偏 ${moved} 单`);
    if (patched) console.log('[store] 骑手并单字段（maxLoad/serviceRadiusKm/merchantId）已补齐');
  }
})();

/**
 * 骑手端账号自愈：为缺少 userId 的骑手补 role=RIDER 的登录账号（rider01…，初始密码 123456）。
 * 骑手端接口的归属校验依赖 rider.userId ↔ user.id 这条链路，缺链路会让骑手端整体不可用。
 * 手机号若已被其他账号占用则留空（骑手端按用户名登录，不影响使用）。
 */
(function ensureRiderAccounts() {
  const riders = (state.riders || []).slice().sort((a, b) => a.id - b.id);
  if (!riders.length) return;
  let created = 0;
  riders.forEach((r, i) => {
    if (r.userId != null && state.users.some((u) => u.id === r.userId)) return;
    const uname = `rider${String(i + 1).padStart(2, '0')}`;
    let user = state.users.find((u) => u.username === uname);
    if (!user) {
      const taken = state.users.some((u) => u.phone && u.phone === r.phone);
      user = {
        id: nextId('users'), username: uname, password: hashPassword('123456'),
        nickname: r.name, phone: taken ? null : (r.phone || null), email: `${uname}@fresh.local`,
        avatar: null, role: 'RIDER', status: 1, points: 0, growth: 0, memberLevelId: 1,
        createdAt: Date.now(), revokedAt: null
      };
      state.users.push(user);
      created++;
    }
    r.userId = user.id;
  });
  if (created) {
    try { save(); } catch (e) { /* 落盘失败不阻断启动 */ }
    console.log(`[store] 骑手端账号已补齐 ${created} 个（rider01…，初始密码 123456）`);
  }
})();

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

/**
 * 演示单时间窗自愈（与后端 DemoDataInitializer.rearmDemoOrders 同口径）：两条固定单号的演示单
 * 会被真实逻辑推走状态——FDEMO0002CREA（待支付）在 expireOrders 里被超时取消，
 * FDEMO0001SHIP（在途）被签收/自动收货推到 DELIVERED/COMPLETED。而它们只在 buildSeed() 里播种，
 * 落盘状态又要 SEED_VERSION 变化才重灌，一旦被推走就永远回不来，
 * 「支付 / 超时取消」与「冷链在途 + SLA 超时」两屏就此永久空白。加载时把状态钉回设计值。
 * 现在 expireOrders 已按 FDEMO 前缀放行演示单，本自愈负责修复放行之前就已漂移的存量状态。
 * 库存/券/积分不回补：超时取消时已按同一套资产回退逻辑归还，重新武装只恢复状态。
 */
(function rearmDemoOrders() {
  const NOW = Date.now();
  const SHIPPING_NODES = ['拣货中', '已打包', '已发货', '运输中'];
  let n = 0;
  const crea = state.orders.find((o) => o.orderNo === 'FDEMO0002CREA');
  // 只认「已取消」这一种漂移：演示里真把它付掉了，就别把已支付的单倒回待支付
  if (crea && crea.status === 'CANCELLED') {
    crea.status = 'CREATED';
    crea.cancelReason = null;
    crea.createdAt = U.fmt(NOW - 10 * 60e3);
    crea.expectedArrivalTime = U.fmt(NOW + 20 * 60e3);
    crea.updatedAt = U.fmt(NOW);
    n++;
  }
  const ship = state.orders.find((o) => o.orderNo === 'FDEMO0001SHIP');
  if (ship && (ship.status === 'DELIVERED' || ship.status === 'COMPLETED')) {
    // 送达窗口保持在「已过约 135 分钟」：这条单同时是 SLA 超时告警的锚点，钉成准点会和待处理告警自相矛盾
    ship.status = 'SHIPPED';
    ship.receiveTime = null;
    ship.updatedAt = U.fmt(NOW);
    const before = state.traces.length;
    const keep = state.traces.filter((t) => t.orderId !== ship.id || SHIPPING_NODES.includes(t.node));
    if (keep.length !== before) state.traces = keep;
    n++;
  }
  if (n) {
    try { save(); } catch (e) { /* 保存失败不阻断启动 */ }
    console.log(`[store] 已重新武装 ${n} 条演示订单时间窗（待支付 / 在途）`);
  }
  // 待处理 SLA 告警按「预计送达 = now − 超时分钟数」重锚（与后端 rearmSlaAlerts 同口径）：
  // 告警时间是播种时一次写死的，落盘状态复用几天后会显示「超时 3361 分钟」这种穿帮（实测线上快照）。
  // 超时分钟数保持原值，只平移预计送达，演示口径不变。
  const parseTime = (s) => new Date(String(s).replace(' ', 'T') + '+08:00').getTime();
  // 演示锚单的「预计送达」也要跟着重锚：告警行有下面的 reanchor，但 SLA 扫描算超时用的是订单字段，
  // 订单不重锚的话服务挂着几天就变成「超时 5563 分钟」（Java 库实测），赔付通知与告警页一起穿帮。
  // 超时分钟数取该单待处理告警的原值，两侧种子不同（镜像 135 / MySQL 45），跟着告警才不会自相矛盾。
  if (ship && ship.status === 'SHIPPED' && ship.expectedArrivalTime) {
    const anchorAlert = (state.slaAlerts || []).find((a) => a.orderId === ship.id && a.status === 'PENDING');
    const pinned = anchorAlert && anchorAlert.overdueMinutes > 0 ? anchorAlert.overdueMinutes : 135;
    if (Math.abs((NOW - parseTime(ship.expectedArrivalTime)) - pinned * 60e3) > 2 * 60e3) {
      ship.expectedArrivalTime = U.fmt(NOW - pinned * 60e3);
      ship.delayMinutes = pinned;
      n++;
    }
  }
  let re = 0;
  for (const a of state.slaAlerts || []) {
    if (a.status !== 'PENDING' || !a.overdueMinutes) continue;
    const eta = NOW - a.overdueMinutes * 60e3;
    if (a.expectedArrivalTime && Math.abs(parseTime(a.expectedArrivalTime) - eta) < 2 * 60e3) continue;
    a.expectedArrivalTime = U.fmt(eta);
    re++;
  }
  if (re) {
    try { save(); } catch (e) { /* 保存失败不阻断启动 */ }
    console.log(`[store] SLA 待处理告警时间窗已重锚 ${re} 条`);
  }
})();

/**
 * SLA 补偿券模板自愈已收进 lib/demo-extras.js（ensureSlaCompTemplate，与 data/seed.js 共用）：
 * 只写在这里时离线 buildSeed 不产，体检看不见 → 对新功能就是假绿。
 */

/**
 * 积分流水判存补行：老状态里用户有积分余额但没有流水（积分页会空空如也）。
 * 给「有余额、无流水」的 USER 补一条「历史积分结转」，幂等按 bizNo 判存；不重建整表。
 */
(function ensurePointsLedgerRows() {
  if (!Array.isArray(state.users) || !Array.isArray(state.pointsLogs)) return;
  let added = 0;
  for (const u of state.users) {
    if (u.role !== 'USER' || !(u.points > 0)) continue;
    if (state.pointsLogs.some((l) => l.userId === u.id)) continue;
    state.pointsLogs.push({
      id: nextId('pointsLogs'), userId: u.id, type: 'EARN', points: u.points,
      bizNo: `MIGRATE_POINTS:${u.id}`, remark: '历史积分结转（演示）',
      expireAt: null, createdAt: U.fmt(U.daysAgo(60))
    });
    added += 1;
  }
  if (added) {
    try { flush(); } catch (e) { /* 保存失败不阻断启动 */ }
    console.log(`[store] 已为 ${added} 名用户补种历史积分流水`);
  }
})();

/**
 * 后加功能的演示行（惜食盲盒 / 绿色账本 / 邀请关系）：实现放在 lib/demo-extras.js——
 * `data/seed.js` 播种时调的是同一个函数，而体检脚本（tests/seed_coverage_mirror.cjs）离线只跑 buildSeed，
 * 逻辑只写在这里它看不见，等于给新功能留一个假绿。老状态在这一步按行级判存补行，不重建整表。
 */
(function applyDemoExtras() {
  const added = require('./demo-extras').apply(state, nextId);
  if (!added.boxes && !added.green && !added.invite && !added.lossRows && !added.supplierReturns && !added.slaTemplate) return;
  try { flush(); } catch (e) { /* 保存失败不阻断启动 */ }
  if (added.boxes) console.log('[store] 已补种 ' + added.boxes + ' 个惜食盲盒（演示）');
  if (added.green) console.log('[store] 已补种绿色账本演示行（临期折扣成交 2 件）');
  if (added.invite) console.log('[store] 已补种邀请关系 ' + added.invite + ' 条');
  if (added.lossRows) console.log('[store] 已补种报损原因流水 ' + added.lossRows + ' 条（损耗结构表演示前置）');
  if (added.supplierReturns) console.log('[store] 已为采购量最大的供应商补历史退货 ' + added.supplierReturns + ' 张单（履约评分演示前置）');
  if (added.slaTemplate) console.log('[store] 已补种 SLA 补偿券模板 SLA_TIMEOUT_COMP（¥5 无门槛）');
})();

let saveTimer = null;
function save() {  if (!PERSIST) return;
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

/**
 * 卡密演示批次行级自愈（与 Java DemoDataInitializer 同口径）：按 batchNo 判存补批次与码，
 * 不重建整表、不清已核销记录。码随机生成，答辩时从后台卡密页复制一个未兑换码现场核销。
 */
(function ensureCardKeyBatches() {
  if (!Array.isArray(state.cardKeyBatches) || !Array.isArray(state.cardKeys)) return;
  const specs = [
    { batchNo: 'CARD-DEMO-VIP30', name: '金卡会员 30 天激活码', benefitType: 'MEMBER', codePrefix: 'VIP', quantity: 20, days: 30 },
    { batchNo: 'CARD-DEMO-PTS500', name: '500 积分补给卡密', benefitType: 'POINTS', codePrefix: 'PTS', quantity: 10, points: 500 },
    { batchNo: 'CARD-DEMO-CPN10', name: '会员专享券激活码', benefitType: 'COUPON', codePrefix: 'CPN', quantity: 10 }
  ];
  let added = 0;
  for (const spec of specs) {
    if (state.cardKeyBatches.some((b) => b.batchNo === spec.batchNo)) continue;
    let memberLevelId = null;
    let couponTemplateId = null;
    if (spec.benefitType === 'MEMBER') {
      // 镜像 memberLevels 只有 id/name（无 level 列），按 id=3 取金卡，退化按名称、再退化取最高一档
      const gold = state.memberLevels.find((l) => l.id === 3)
        || state.memberLevels.find((l) => String(l.name || '').includes('金卡'))
        || state.memberLevels[state.memberLevels.length - 1];
      if (!gold) continue;
      memberLevelId = gold.id;
    } else if (spec.benefitType === 'COUPON') {
      const tpl = state.couponTemplates.find((t) => t.status === 1);
      if (!tpl) continue;
      couponTemplateId = tpl.id;
    }
    const endAt = U.fmt(U.daysAfter(90));
    const batch = {
      id: nextId('cardKeyBatches'), batchNo: spec.batchNo, name: spec.name,
      benefitType: spec.benefitType, memberLevelId,
      durationDays: spec.days || null, points: spec.points || null, couponTemplateId,
      codePrefix: spec.codePrefix, quantity: spec.quantity,
      startAt: U.fmt(U.daysAgo(1)), endAt, remark: '演示批次（启动自愈补种）',
      status: 1, createdBy: null, createdAt: U.fmt(Date.now())
    };
    state.cardKeyBatches.push(batch);
    for (let i = 0; i < spec.quantity; i++) {
      state.cardKeys.push({
        id: nextId('cardKeys'), code: U.cardCode(spec.codePrefix), batchId: batch.id,
        status: 'UNUSED', userId: null, redeemedAt: null, redeemIp: null,
        expireAt: endAt, createdAt: U.fmt(Date.now())
      });
    }
    added += 1;
  }
  // 历史修复：早期版本按镜像里不存在的 level 字段选档，把 VIP 批次错绑到普通会员，按 id 纠一次
  let repaired = false;
  const vip = state.cardKeyBatches.find((b) => b.batchNo === 'CARD-DEMO-VIP30');
  const goldLevel = state.memberLevels.find((l) => l.id === 3)
    || state.memberLevels.find((l) => String(l.name || '').includes('金卡'));
  if (vip && goldLevel && vip.memberLevelId !== goldLevel.id) {
    console.log(`[store] 修正卡密批次 CARD-DEMO-VIP30 会员等级 ${vip.memberLevelId} → ${goldLevel.id}（${goldLevel.name}）`);
    vip.memberLevelId = goldLevel.id;
    repaired = true;
  }
  if (added || repaired) {
    try { flush(); } catch (e) { /* 保存失败不阻断启动 */ }
    if (added) console.log(`[store] 已补种 ${added} 个卡密演示批次`);
  }
})();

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
  // 密码保护：导出快照会把 password 置空（脱敏），若导入时某用户 password 为空，
  // 则沿用当前运行态中同 id/用户名用户的密码，避免全员登录失效。
  const oldById = new Map((state.users || []).map((u) => [u.id, u]));
  const oldByName = new Map((state.users || []).map((u) => [u.username, u]));
  for (const u of (next.users || [])) {
    if (!u || u.password) continue;
    const old = (u.id != null && oldById.get(u.id)) || (u.username && oldByName.get(u.username));
    if (old && old.password) u.password = old.password;
  }
  for (const t of TABLES) state[t] = next[t];
  state.seq = data.seq && typeof data.seq === 'object' ? data.seq : {};
  state.seedVersion = SEED_VERSION;
  state.seedHash = seedFingerprint();
  syncSeq();
  flush();
  return { total, tables: TABLES.length };
}

function reset() {
  const fresh = buildSeed();
  for (const t of TABLES) state[t] = fresh[t];
  state.seq = fresh.seq;
  state.seedHash = seedFingerprint();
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
