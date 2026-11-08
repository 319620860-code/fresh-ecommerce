# web-preview ↔ web-online 源/产物一致性核查与修复

依据：`scripts/publish_preprocess.cjs`、`scripts/prepublish_seed_check.py`、后端 `WriteRateLimitInterceptor.java` / `MerchantFundServiceImpl.java` / `OrderStatusText.java` / `SearchSynonyms.java`。
约束：只改 Mock（`web-preview` 为源），不动 `backend/` Java，不 git commit / push。8081 短暂不可用属预期。

---

## 1. 结论：源与产物的关系

| 项 | 结论 | 证据 |
|---|---|---|
| 谁是源 | `web-preview/` 是唯一源；`web-online/` 是发布产物 | `publish_preprocess.cjs` `stepSync()`：`mirrorFiles(PREVIEW, ONLINE, NODE_DIRS, NODE_FILES)` |
| 同步方向 | **单向** `web-preview → web-online`，无回写 | 同上，脚本中不存在 ONLINE→PREVIEW 的调用 |
| 同步范围 | 目录 `lib/`、`routes/` 全量；文件 `server.js`、`package.json`、`data/seed.js` | `NODE_DIRS = ['lib','routes']`、`NODE_FILES` |
| 覆盖规则 | **镜像式覆盖**：缺失/内容不同 → 复制；目标多出的文件 → **删除** | `mirrorDir()` 两段循环，第二段 `fs.rmSync` 删除 `!src.has(rel)` |
| 只增不删 | 否。多余文件会被删除 | 同上 |
| 白名单 | 无。唯一例外是 `data/` 不整目录同步（`state.json` 是线上运行数据，只点名同步 `seed.js`） | `NODE_FILES` 注释 |

**推论（用户怀疑成立的部分）**：任何只改 `web-online/` 的 Node 代码，下次跑 `publish_preprocess.cjs` 都会被 `mirrorDir()` 的「复制 + 删除多余」静默回退，且不报错、不留痕。

**推论（用户怀疑不成立的部分，需说清）**：本轮清单里的 7 项修复，在**源头 `web-preview` 里同样不存在**，因此不是「被同步覆盖」，而是**从未落地到 JS**。取证：
- `git log -S "guardWrite" -- web-preview` 无任何提交；
- 全仓 grep：`guardWrite` / `WITHDRAW_FROZEN_GAP` / `recordGap` 只命中 Java（`WriteRateLimitInterceptor.java`、`MerchantFundServiceImpl.java`）与 `.trae/specs` 文档；
- `SYNONYM_GROUPS` / `OPS_STATUS_TEXT` / `batchRemainingOf` / `sellableQtyOf` / `allocateSaleBatches` 只命中 `.trae/specs/three-end-consistency/{spec,tasks}.md`（状态 pending）；
- `web-preview` 与 `web-online` 的 `lib/`、`routes/` 文件清单与字节数当前**完全一致**（35 + 15 个文件）。

即：Java 侧 `WriteRateLimitInterceptor` 注释里写的「对齐 Mock lib/core.js 的 guardWrite」描述的是一个只存在于文档/口头约定、从未提交的实现。

---

## 2. 逐项核对（以 `web-online` 运行代码为准）

| # | 项 | 位置 | 现状 | 判定 |
|---|---|---|---|---|
| 1 | `guardWrite` 全局写频控 | `lib/core.js` | 全文无 `guardWrite`；`server.js` 仅在 704 行有 GET 枚举限流 | **丢失（从未落地）** |
| 2 | 提现审核冻结额前置校验 + `WITHDRAW_FROZEN_GAP` | `routes/admin.js:1122-1173` | 无 frozen 校验；`WITHDRAW_FROZEN_GAP` 不存在；两条分支都用 `Math.max(0, frozen - amount)` 抹平缺口 | **丢失（从未落地）** |
| 3 | `recordGap` 缺口记录与三处补偿 | `lib/demo-extras.js` | 无 `recordGap`；`ensureSeedDemoCompleteness` 自愈时静默改钱（5b、6/6b、7 段） | **丢失（从未落地）** |
| 4 | 分页越界不夹回 | `lib/util.js:91-100` | `const current = Math.min(p, pages)` → 越界页被夹回最后一页 | **丢失（实现为夹取）** |
| 5 | `SYNONYM_GROUPS` + 排序重写 + 超页空 | `routes/catalog.js:9-35,70-85` | 只有单向 `SYNONYMS` 映射；排序为 if/else 链、无稳定 tiebreak；超页依赖 `U.page` 夹取 | **丢失（从未落地）** |
| 6 | `OPS_STATUS_TEXT` + 批次台账 | `lib/domain.js` | 只有 `STATUS_TEXT`（用户口径）；无 `OPS_STATUS_TEXT`；无 `batchRemainingOf`/`sellableQtyOf`/`allocateSaleBatches` | **丢失（从未落地）** |
| 7 | 提现三阈值 + 赔付冲回结算 | `routes/merchant.js:766-784`；`lib/refund.js:378-417` | 只有单条「余额不足」；无单笔/单日额/单日次数三阈值。`refund.js` 存在且有 `reverseSettlementOnRefund`，但 `compensate()` **未调用**它 | **丢失（三阈值）；赔付冲回未接** |

`lib/refund.js` 本身存在（20.5KB），`reverseSettlementOnRefund` 实现完整，仅 `compensate()` 少一行调用。

---

## 3. 修复方案（全部落在 `web-preview`，再由闸门同步）

### T1 `guardWrite`（`lib/core.js` + `server.js`）
对齐 `WriteRateLimitInterceptor.java`：
- 常量：`WRITE_LIMIT=env.WRITE_RATE_LIMIT||120`、`WRITE_WINDOW_MS=env.WRITE_RATE_WINDOW_MS||60000`。
- 生效方法：`POST/PUT/DELETE/PATCH`，且仅 `/api/**`。
- 维度：已登录 `u{userId}`，否则 `ip{第一跳 X-Forwarded-For || socket.remoteAddress}`。
- 豁免：`multipart/form-data` 上传、`/api/behaviors`、`/api/cold-chain/report`、`/api/payments/alipay/notify`、`/api/internal/*`、`/api/delivery/*`。
- 超限：HTTP `429`，体 `{"code":429,"message":"操作过于频繁，请稍后再试","data":null}`。
- key 数 > 20000 时清理已空 key。
- 挂点：`server.js` 在 `const ctx = new Ctx(...)`、`ctx.files = files` 之后、`matched.r.handler(ctx)` 之前调用。

### T2 提现审核冻结额前置校验（`routes/admin.js`）
- `m` 不存在 → `商家不存在，无法核对冻结额，提现审核已终止`（先落审计再抛）。
- `approve===true` 且 `round2(frozenBalance) < round2(w.amount)` → 写审计 `RISK.record('WITHDRAW_FROZEN_GAP','WITHDRAWAL',w.withdrawalNo,'WITHDRAW_FROZEN_GAP','REJECT',evidence)`，再抛 `冻结额不足：申请 ¥X，当前冻结 ¥Y，缺口 ¥Z；已记录对账告警，请先核对资金流水后再审核`。
- 两条分支去掉 `Math.max(0, …)`，改为直接相减；相减后若 `< 0` 视为异常并抛错（不允许负冻结）。

### T3 `recordGap`（`lib/demo-extras.js`）
- 新增 `recordGap(state, nextId, { kind, bizNo, expected, actual, note })`：追加 `state.dataGaps[]`，字段 `{id, kind, bizNo, expected, actual, gap, note, createdAt}`，`gap = round2(actual - expected)`。
- 三处接入：① 5b 提现补行（`fund.balance` 不足以冻结时记 `WITHDRAW_FREEZE_GAP`）；② 6/6b 发票回单（订单净额与票面额不一致时记 `INVOICE_AMOUNT_GAP`）；③ 7 结算冲回（`fund.balance` 不足以扣回时记 `SETTLE_REFUND_BACK_GAP`）。
- 只记录、不改变补偿结果；`db.save()` 由调用方统一触发。

### T4 分页（`lib/util.js`）
```js
const pages = Math.max(1, Math.ceil(total / s));
const current = p;                                  // 真实页号，不夹回
const records = current > pages || current < 1 ? [] : arr.slice(...);
```
`size`、`total`、`pages` 口径不变。

### T5 搜索（`routes/catalog.js`）
- `SYNONYM_GROUPS` 改为二维数组（等价词组放一组，对齐 `SearchSynonyms`），由它派生双向 `SYNONYM_INDEX`；`keywordMatch` 与 `/api/products/search-suggest` 共用同一索引。
- 排序重写为单一 `compare(a,b)` 链：`score desc → sales desc → id asc`（保证稳定、可复现）；关键词命中不再走 if/else 分支，避免不同 sort 参数下结果集漂移。
- 超页返回空由 T4 提供。

### T6 `OPS_STATUS_TEXT` + 批次台账（`lib/domain.js`）
- `OPS_STATUS_TEXT` 逐字对齐 `OrderStatusText.OPS`：`CREATED 待支付 / PAID 待发货 / SHIPPED 配送中 / DELIVERED 已送达 / COMPLETED 已完成 / CANCELLED 已取消`；`STATUS_TEXT` 保留为用户口径。导出 `OPS_STATUS_TEXT`。
- 批次台账以现有 `state.purchases`（`status==='STOCKED'`、`quantity`、`remainQty||quantity`、`expiresAt`）为数据源：
  - `batchRemainingOf(productId)` → 该商品所有在库批次剩余量之和；
  - `sellableQtyOf(product)` → 无批次时回落 `product.stock`，有批次时 `min(stock, batchRemainingOf)`；
  - `allocateSaleBatches(productId, qty)` → 按 `expiresAt` 升序（空值排后）FIFO 扣减，返回 `[{purchaseId, qty, expiresAt}]`，不足时返回 `null`。

### T7 提现三阈值 + 赔付冲回（`routes/merchant.js`、`lib/refund.js`）
- 阈值对齐 `MerchantFundServiceImpl`：单笔 `50000`、单日累计 `100000`、单日次数 `3`（均可用 `WITHDRAW_SINGLE_MAX` / `WITHDRAW_DAILY_MAX` / `WITHDRAW_DAILY_COUNT` 覆盖，`<=0` 关闭）。
- 单日口径只统计 `APPLIED/PROCESSING/PAID` 且 `applyTime` 在当天。
- 文案逐字对齐 Java：`单笔提现不能超过 ¥X` / `单日累计提现不能超过 ¥X（今日已申请 ¥Y）` / `单日提现次数不能超过 N 次`。
- `compensate()` 在 `order.compensateAmount` 累加后调用 `reverseSettlementOnRefund(order, amt, refundNo)`，与退款同口径冲回已结算订单。

---

## 4. 同步流程改进（防再次静默丢失）

在 `scripts/publish_preprocess.cjs` 的 `stepSync()` 里，`mirrorFiles(PREVIEW, ONLINE, …)` **之前**插入漂移守卫：

- 用现有 `compareTrees(PREVIEW, ONLINE, NODE_DIRS, NODE_FILES)` 取 `differing`（只关心「两边都有但内容不同」，`missing`/`stale` 是正常增删）。
- `differing.length > 0` → 默认 `fail()`，列出前 10 个文件，提示「web-online 有未回源改动，会被同步覆盖；请先 `--pull-back` 回填 web-preview 或确认丢弃后加 `--force-sync`」。
- 新增 `--force-sync`：打印 WARN 并把清单追加写入 `web-online/data/sync-drift.log`，然后照常覆盖。
- `--check` 模式下同样打印漂移清单（只读）。

这样「只改产物」会在闸门阶段被明确拦下或留痕，而不是被静默抹掉。

---

## 5. 验收标准

1. `node scripts/publish_preprocess.cjs --skip-build` → PASS，生成新令牌；`artifactSha256` 与旧值不同，`apiBase` 指向 8081。
2. 重启 3102 后：
   - 同一 token 连打 `POST /api/cart` 121 次 → 第 121 次返回 HTTP 429 + `操作过于频繁，请稍后再试`；`POST /api/behaviors` 同频次全部 200。
   - 构造 `frozenBalance < amount` 的提现单，管理员审核通过 → 返回业务错误「冻结额不足…」，`riskEvents` 新增一条 `WITHDRAW_FROZEN_GAP`，提现单仍为 `APPLIED`，`frozenBalance` 未被扣成负数。
   - `GET /api/products?page=99` → `records=[]`、`current=99`、`pages` 为真实末页。
   - `GET /api/merchant/purchases/batches`、`GET /api/merchant/funds`、`GET /api/merchant/funds/withdrawals` 均 200 且结构不变。
3. 单笔 > 50000、单日第 4 笔提现均被拒且文案与 Java 一致。
4. 无 5xx；`web-preview` 与 `web-online` 的 `lib/`、`routes/` 逐文件哈希一致。

## 6. 不做

- 不改 `backend/` 任何 Java；不重启 8081；不 git commit / push；不清 `app-data/state.json`。
