#!/usr/bin/env node
// 演示种子覆盖度体检 · web-preview（Node 演示后端＝线上实际演示面）一侧
// 与 tests/seed_coverage_audit.py（Java/MySQL 侧）配对使用：同一批后加功能，两侧各自核对有没有数据。
// 只读：直接 require 种子构造器离线建一份 state，不连实例、不落盘、不改演示数据。
// 用法：node tests/seed_coverage_mirror.cjs [--json]
const path = require('path')
const fs = require('fs')

const ROOT = path.dirname(__dirname)
const { buildSeed } = require(path.join(ROOT, 'web-preview', 'data', 'seed.js'))

// 验证码/短信码是运行时产物，本来就不该有种子
const RUNTIME_ONLY = new Set(['captchas', 'smsCodes'])

// 功能组 → 镜像集合名；镜像里没有对应集合的功能标 SKIP（属实现缺口，不是种子缺口）
const GROUPS = [
  ['账号与多角色', ['users', 'merchants', 'addresses', 'memberLevels']],
  ['商品与首页', ['products', 'categories']],
  ['购物车与下单', ['cartItems', 'orders', 'orderItems', 'payments']],
  ['物流与履约', ['traces', 'deliveryZones', 'riders']],
  ['优惠券', ['couponTemplates', 'userCoupons']],
  ['评价', ['reviews']],
  ['发票', ['invoices']],
  ['售后与退款', ['refunds', 'refundItems', 'aftersaleTickets']],
  ['平台介入工单', ['platformTickets']],
  ['批次库存 FEFO 与损耗', ['stockLogs', 'stockAlerts'], ['batches']],
  ['供应商与采购（以销定采）', ['suppliers', 'purchases']],
  ['冷链温控与 SLA 告警', ['temperatureRecords', 'slaAlerts'], ['alertDispatchLogs']],
  ['会员积分', ['pointsLogs']],
  ['店铺运营与资金', ['withdrawals', 'settlements'], ['merchantPromos']],
  ['预售', ['presales', 'presaleOrders']],
  ['秒杀', ['seckills', 'seckillOrders']],
  ['行为推荐与报表', ['behaviors', 'salesDaily']],
  ['站内通知', ['notifications']],
  // 2026-10-31 补：这三个功能原先只有 store.js 载入时补行，离线 buildSeed 不产，
  // 体检看不见 → 「OK 19 / GAP 0」对新功能是假绿。实现已收进 lib/demo-extras.js，两处共用。
  ['惜食盲盒', ['blindBoxes', 'blindBoxItems']],
  ['绿色账本', ['greenLedger']],
  ['邀请有礼', ['inviteRecords']],
  // 镜像没有 discountReminder 集合：临期折扣直接落在 products.discountPrice 上（routes/catalog.js 按该字段筛选/打标）
  ['临期折扣提醒（按字段）', [], [], (s) => {
    const n = s.products.filter((p) => p.discountPrice != null).length
    return [n > 0, `products.discountPrice 非空 ${n} 件`]
  }],
  // 2026-11-01 补：骑手运力三件套是「列」而不是「表」——riders 有行不等于上限/半径/账号齐，
  // 漏播时商家看到的运力与派单实际用的运力是两套数（Java 侧对应四条列级 CONSISTENCY 判据）
  ['骑手并单运力与骑手端账号（按字段）', [], [], (s) => {
    const userById = new Map(s.users.map((u) => [u.id, u]))
    const merchantIds = new Set(s.merchants.map((m) => m.id))
    const n = s.riders.length
    const capped = s.riders.filter((r) => (r.maxLoad || 0) >= 1 && Number(r.serviceRadiusKm) > 0).length
    const bound = s.riders.filter((r) => {
      const u = userById.get(r.userId)
      return u && u.role === 'RIDER'
    }).length
    const owned = s.riders.filter((r) => merchantIds.has(r.merchantId)).length
    return [n > 0 && capped === n && bound === n && owned === n,
      `上限+半径齐 ${capped}/${n}，绑定 RIDER 账号 ${bound}/${n}，归属商家齐 ${owned}/${n}`]
  }],
  // 2026-11-02 补：节气采纳来源（d18 加列，同笔登记进两套体检清单）——source 是「列」不是「表」，
  // 取值域只有 solar-term 与 NULL（自建），前端角标与 SOLAR 筛选按字面量比对。
  // 出现第三种值＝有写入路径绕过了两侧的边界校验（Java normalizeSource / 镜像 create 里的同一条）。
  ['活动来源取值域（按字段）', [], [], (s) => {
    const all = (s.seckills || []).concat(s.presales || [])
    const bad = all.filter((a) => a.source !== null && a.source !== undefined && a.source !== 'solar-term')
    const solar = (s.seckills || []).filter((a) => a.source === 'solar-term').length
    return [bad.length === 0,
      `秒杀+预售 ${all.length} 行里非法来源 ${bad.length} 行`
      + (bad.length ? `（${bad.slice(0, 2).map((b) => JSON.stringify(b.source)).join(' ')}）` : '')
      + `，节气采纳秒杀 ${solar} 行`]
  }],
  // 2026-11-02 消费者端「节气秒杀专场」页开屏判据：接口打得开不代表页上有东西——
  // 净种子里若没有一场 source='solar-term' 且正在进行的场次，专场页只剩页头，卡片区空屏。
  ['节气专场进行中场次（按字段）', [], [], (s) => {
    const now = new Date()
    const p = (n) => String(n).padStart(2, '0')
    const fmt = (d) => `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
    const at = fmt(now)
    const live = (s.seckills || []).filter((a) => a.source === 'solar-term' && a.status === 1
      && String(a.startTime) <= at && String(a.endTime) > at)
    return [live.length >= 1, `节气专场进行中场次 ${live.length} 场`
      + (live.length ? `（${live.slice(0, 3).map((x) => x.title).join('、')}）` : '，专场页会空屏')]
  }],
  // 2026-11-01 补：损耗归因与供应商履约评分是本轮新加的两张屏，喂合成数据的单测永远绿，
  // 净种子里却「五类原因一条没有、所有供应商都 100 分 A 级」→ 演示屏空白而 GAP 仍是 0。
  ['损耗归因与供应商履约评分（按字段）', [], [], (s) => {
    const LR = require(path.join(ROOT, 'web-preview', 'lib', 'loss-reasons'))
    const SS = require(path.join(ROOT, 'web-preview', 'lib', 'supplier-score'))
    const since = dayStr(Date.now() - 30 * 86400e3)
    const coded = s.stockLogs.filter((l) => ['DAMAGE', 'EXPIRE'].includes(l.bizType)
      && LR.normalizeLossReason(l.reasonCode) && String(l.createdAt) >= since)
    const codes = new Set(coded.map((l) => l.reasonCode))
    const shop = s.merchants.find((m) => (m.shopName || '').includes('优选')) || s.merchants[0] || {}
    const rows = SS.scorecard(
      SS.rowsFromPurchases(s.purchases.filter((x) => x.merchantId === shop.id && x.status === 'STOCKED'),
        dayStr(Date.now()).slice(0, 10)),
      s.suppliers.filter((x) => x.merchantId === shop.id))
    const watched = rows.filter((r) => r.watch)
    return [codes.size >= 4 && coded.length >= 4 && rows.length > 0 && watched.length >= 1,
      `带原因码损耗流水 ${coded.length} 条 / ${codes.size} 类；评分表 ${rows.length} 行，被标记需关注 ${watched.length} 家`]
  }],
  // 2026-11-02 补：提现与开票两条审核队列必须「待审 + 终态」同时在位。
  // 旧版自愈为了给对账页造样张，直接把净种子里唯一那张 APPLIED 改成 PAID/ISSUED，
  // 结果平台后台「提现审核」「开票审核」开屏即空，real_capability_check 的凭证登记项也无单可批
  // （Java 侧种子本来就是 PENDING/PAID/REJECTED 三态齐，只有镜像栽在自愈这一步）。
  // 顺带钉住资金不变式：冻结额恒等于待审核提现合计（申请即冻结、打款才解冻结）。
  ['提现与开票队列两态齐备（按字段）', [], [], (s) => {
    const wd = s.withdrawals || []
    const iv = s.invoices || []
    const wdApplied = wd.filter((w) => w.status === 'APPLIED')
    const wdPaid = wd.filter((w) => w.status === 'PAID').length
    const ivApplied = iv.filter((i) => i.status === 'APPLIED').length
    const ivIssued = iv.filter((i) => i.status === 'ISSUED').length
    const shop = s.merchants.find((m) => (m.shopName || '').includes('优选')) || s.merchants[0] || {}
    const frozen = Math.round(((shop.fund || {}).frozenBalance || 0) * 100)
    const wantFrozen = Math.round(wdApplied.reduce((a, w) => a + (Number(w.amount) || 0), 0) * 100)
    const oneInvoicePerOrder = iv.length === new Set(iv.map((i) => i.orderId)).size
    return [wdApplied.length > 0 && wdPaid > 0 && ivApplied > 0 && ivIssued > 0
      && frozen === wantFrozen && oneInvoicePerOrder,
      `提现 待审 ${wdApplied.length}／已付 ${wdPaid}，发票 待开 ${ivApplied}／已开 ${ivIssued}；`
      + `冻结 ${frozen / 100} 对得上待审合计 ${wantFrozen / 100}；一票一单=${oneInvoicePerOrder}`]
  }],
  // 「超时必赔」的兑付载体：两档赔付（退运费 / 免运费赔券）都挂在 SLA_TIMEOUT_COMP 模板上，
  // 模板缺行时扫描只能发无主券（用户收到通知却永久用不掉，T30 老事故）。
  ['超时必赔兑付载体（按字段）', [], [], (s) => {
    const tpl = (s.couponTemplates || []).find((t) => t.templateCode === 'SLA_TIMEOUT_COMP')
    const alerts = (s.slaAlerts || []).filter((a) => a.status === 'PENDING')
    const payable = alerts.filter((a) => {
      const o = s.orders.find((x) => x.id === a.orderId)
      return o && (Number(o.freightAmount) > 0 || (tpl && tpl.status === 1))
    })
    return [!!tpl && tpl.status === 1 && alerts.length > 0 && payable.length === alerts.length,
      `补偿券模板${tpl ? ` ¥${tpl.amount}/${tpl.threshold > 0 ? '满减' : '无门槛'} 在架` : '缺失'}；待处理超时单 ${payable.length}/${alerts.length} 有可兑付口径`]
  }],
  // 2026-10-31「全面补齐」：这三个接口都能打开但数据是空的，页面等于白屏。
  ['卡密核销与积分到账（按字段）', ['cardKeyBatches', 'cardKeys'], [], (s) => {
    const demo = s.users.find((u) => u.username === 'user')
    const used = s.cardKeys.filter((k) => k.status === 'USED' && demo && k.userId === demo.id)
    // 只认积分卡：核销会员卡会把演示账号从银卡升金卡，全站价格与「银卡 95 折」断言一起变
    const ledgerOk = used.length > 0 && used.every((k) => s.pointsLogs.some((l) => l.bizNo === 'CARDKEY:' + k.code))
    return [used.length > 0 && ledgerOk,
      `批次 ${s.cardKeyBatches.length} 个 / 码 ${s.cardKeys.length} 个；演示账号已核销 ${used.length} 个，积分流水${ledgerOk ? '齐全' : '缺失'}`]
  }],
  ['订单级冷链温度轨迹（按字段）', ['temperatureRecords'], [], (s) => {
    const coldOrders = s.orders.filter((o) => o.deliveryType === 'COLD_CHAIN'
      && ['SHIPPED', 'COMPLETED'].includes(o.status))
    const bound = coldOrders.filter((o) => s.temperatureRecords.some((t) => t.orderId === o.id))
    return [coldOrders.length > 0 && bound.length === coldOrders.length,
      `冷链在途/已签收单 ${bound.length}/${coldOrders.length} 有订单级温度点`]
  }],
  ['一件代发演示单（按字段）', ['purchases'], [], (s) => {
    const drops = s.orders.filter((o) => o.fulfillmentMode === 'DROPSHIP')
    const linked = drops.filter((o) => s.purchases.some((p) => String(p.remark || '').includes(o.orderNo)))
    return [drops.length > 0 && linked.length === drops.length,
      `一件代发单 ${drops.length} 笔，其中 ${linked.length} 笔能关联到直发采购单`]
  }]
]

/** 'YYYY-MM-DD HH:mm:ss'（本地钟面，与 lib/domain.js lossTime 落盘格式一致） */
function dayStr(ms) {
  const t = new Date(ms)
  const p = (n) => String(n).padStart(2, '0')
  return `${t.getFullYear()}-${p(t.getMonth() + 1)}-${p(t.getDate())} ${p(t.getHours())}:${p(t.getMinutes())}:${p(t.getSeconds())}`
}

const st = buildSeed()
const counts = {}
for (const [k, v] of Object.entries(st)) if (Array.isArray(v)) counts[k] = v.length
const known = new Set(Object.keys(counts))

const rows = []
let gap = 0
let ok = 0
let skip = 0
for (const [name, tables, absent, probe] of GROUPS) {
  if (probe) {
    const [hit, detail] = probe(st)
    if (hit) { ok++; rows.push({ name, verdict: 'OK', detail }) } else { gap++; rows.push({ name, verdict: 'GAP', empty: [], detail }) }
    continue
  }
  const present = tables.filter((t) => known.has(t) && !RUNTIME_ONLY.has(t))
  const missing = (absent || []).filter((t) => !known.has(t))
  if (!present.length) {
    skip++
    rows.push({ name, verdict: 'SKIP', detail: `镜像无对应集合（${missing.join('/') || '—'}），属实现缺口而非种子缺口` })
    continue
  }
  const empties = present.filter((t) => counts[t] === 0)
  const detail = present.map((t) => `${t}=${counts[t]}`).join('、') +
    (missing.length ? `；镜像无 ${missing.join('/')}` : '')
  if (empties.length) {
    gap++
    rows.push({ name, verdict: 'GAP', empty: empties, detail })
  } else {
    ok++
    rows.push({ name, verdict: 'OK', detail })
  }
}

for (const r of rows) {
  const mark = { OK: 'OK  ', GAP: 'GAP ', SKIP: 'SKIP' }[r.verdict]
  console.log(`${mark} ${r.name.padEnd(24)} ${r.detail}`)
}
console.log(`\n===== 镜像种子覆盖度：${GROUPS.length} 个功能，OK ${ok}，GAP ${gap}，SKIP ${skip} =====`)

if (process.argv.includes('--json')) {
  const out = path.join(ROOT, 'docs', 'test-report', 'seed-coverage-mirror.json')
  fs.mkdirSync(path.dirname(out), { recursive: true })
  fs.writeFileSync(out, JSON.stringify({ surface: 'web-preview-mirror', generatedAt: new Date().toISOString(), ok, gap, skip, rows }, null, 2), 'utf-8')
  console.log(`结果已写入 ${out}`)
}

process.exit(gap ? 1 : 0)
