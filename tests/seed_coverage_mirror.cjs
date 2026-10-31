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
  }]
]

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
