# 执行任务清单（preview-online-sync-consistency）

源：`web-preview/`。所有代码改动**只改源**，再由 `publish_preprocess.cjs` 同步到 `web-online/`。
约束：不动 `backend/`，不 git commit / push，不清 `app-data/state.json`；8081 短暂不可用属预期。

---

## T1 全局写频控 `guardWrite`

文件：`web-preview/lib/core.js`、`web-preview/server.js`
改动：
1. `core.js` 新增 `WRITE_LIMIT`(120) / `WRITE_WINDOW_MS`(60000) / `WRITE_METHODS` / `WRITE_EXEMPT`(3 条) / `WRITE_HITS` Map；实现 `guardWrite(req, pathname, user, files)`；导出 `guardWrite`。
2. `server.js` 引入 `guardWrite`，在 `ctx.files = files` 之后、`handler(ctx)` 之前判定；命中返回 429 `{code:429,message:'操作过于频繁，请稍后再试',data:null}` 并 `finish(429)`。
验收：121 连击 → 429；`/api/behaviors` 不受影响；匿名按 IP 维度、登录按 `u{id}` 维度。
状态：pending

---

## T2 提现审核冻结额前置校验 + 审计

文件：`web-preview/routes/admin.js`（`POST /api/admin/withdrawals/:id/audit`）
改动：
1. `approve` 分支前取 `frozenBefore`；不足则 `RISK.record('WITHDRAW_FROZEN_GAP', ...)` 后抛业务错（文案见 spec）。
2. `m` 缺失同样先审计再抛。
3. 两条分支去掉 `Math.max(0, …)`，改直接相减；结果 `<0` 抛错。
验收：冻结额不足的单不落 `PAID`、`frozenBalance` 不为负、`riskEvents` 有记录。
状态：pending

---

## T3 `recordGap` 缺口留痕

文件：`web-preview/lib/demo-extras.js`
改动：
1. 新增 `recordGap(state, nextId, row)` → 写 `state.dataGaps[]`。
2. 三处接入：5b 提现补行、6/6b 发票、7 结算冲回。
验收：`ensureSeedDemoCompleteness` 幂等；重复执行不产生重复 gap 行。
状态：pending

---

## T4 分页越界返回空

文件：`web-preview/lib/util.js`（`page()`）
改动：`current` 用真实页号；`current > pages` 时 `records=[]`。
验收：`page=99` → `records=[]`、`current=99`；`page=1` 行为不变。
状态：pending

---

## T5 搜索同义词组 + 排序重写

文件：`web-preview/routes/catalog.js`
改动：
1. `SYNONYMS` → `SYNONYM_GROUPS`（二维数组）+ 派生 `SYNONYM_INDEX`。
2. `keywordMatch` 与 `/api/products/search-suggest` 共用索引。
3. 排序统一为 `score desc → sales desc → id asc`。
验收：`keyword=番茄` 命中「西红柿」；`search-suggest` 结果与 Java 同组；同参数多次请求结果稳定。
状态：pending

---

## T6 `OPS_STATUS_TEXT` + 批次台账

文件：`web-preview/lib/domain.js`
改动：
1. 新增并导出 `OPS_STATUS_TEXT`（逐字对齐 `OrderStatusText.OPS`）。
2. 新增并导出 `batchRemainingOf` / `sellableQtyOf` / `allocateSaleBatches`（数据源 `state.purchases`，FIFO 按 `expiresAt`）。
验收：`/api/merchant/purchases/batches`、库存相关接口 200；台账合计与 `product.stock` 差额可解释。
状态：pending

---

## T7 提现三阈值 + 赔付冲回结算

文件：`web-preview/routes/merchant.js`、`web-preview/lib/refund.js`
改动：
1. `POST /api/merchant/funds/withdraw` 增加单笔/单日额/单日次数校验（50000 / 100000 / 3，env 可覆盖）。
2. `compensate()` 累加 `compensateAmount` 后调用 `reverseSettlementOnRefund(order, amt, refundNo)`。
验收：单笔 50001 拒、当日第 4 笔拒；赔付后已结算订单生成 `REFUND_BACK` 流水且幂等。
状态：pending

---

## T8 同步漂移守卫

文件：`scripts/publish_preprocess.cjs`
改动：`stepSync()` 中 `mirrorFiles(PREVIEW, ONLINE, …)` 前加 `compareTrees` 漂移检查；`differing.length>0` 默认 `fail()`，`--force-sync` 放行并写 `web-online/data/sync-drift.log`；`--check` 只打印。
验收：人为在 `web-online/lib/util.js` 加一行 → 跑脚本被拦下并列出该文件；加 `--force-sync` 后通过且日志有记录。
状态：pending

---

## 执行结果（2026-11-08 16:22）

| 任务 | 状态 | 结果 |
|---|---|---|
| T1 | 已完成 | `web-preview/lib/core.js` 新增 `guardWrite`，`server.js` 挂点；3102 实测第 121 次写请求起 429，文案一致；`/api/behaviors` 连打 5 次全 200 |
| T2 | 已完成 | 隔离实例（3199）构造 frozen=50 / 申请 500 → 拒绝且 `frozen` 保持 50、状态仍 APPLIED、`riskEvents` 落 1 条 `WITHDRAW_FROZEN_GAP` |
| T3 | 已完成 | `recordGap` + 三处补偿留痕；`dataGaps` 缺失时自动建数组 |
| T4 | 已完成 | `page=99` → `records=[]`、`current=99`、`pages=6` |
| T5 | 已完成 | 关键词「番茄」命中「有机西红柿 2kg」；`search-suggest` 返回 `["西红柿","洋柿子"]` |
| T6 | 已完成 | 导出 `OPS_STATUS_TEXT` 与 `batchRemainingOf`/`sellableQtyOf`/`allocateSaleBatches`；`/api/merchant/purchases/batches` 200 |
| T7 | 已完成 | 单笔 60000 被拒「单笔提现不能超过 ¥50000」；`compensate()` 已接 `reverseSettlementOnRefund` |
| T8 | 已完成 | 同步前漂移守卫 + `sync-manifest.json` 留痕 + `--force-sync` 出口 + `data/sync-drift.log` |
| T9 | 已完成 | 闸门 PASS，`artifactSha256=2e9a83a9fac28467fb6d2b82bb0f3697da9454c31619f16844a9814bf0cd9ae2`，3102 新 PID 56804 |

补充修复：`lib/risk.js#record` 对缺失的 `state.riskEvents` 兜底，否则老 state 上审计事件会静默写入失败。

## T9 闸门 + 重启 + 复验

1. `node scripts/publish_preprocess.cjs --skip-build` → PASS，记录新 `artifactSha256`。
2. WMI 方式重启 3102（先备份 `app-data/state.json`）。
3. 复验：429 频控 / 豁免；冻结额不足拒付；`page=99` 空；批次接口 200；商家资金三接口 200。
4. 比对 `web-preview` 与 `web-online` 的 `lib/`、`routes/` 逐文件哈希一致。

状态：pending
