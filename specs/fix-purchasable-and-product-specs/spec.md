# 规格说明：修复「全站商品不可购买」与「商家规格弹窗报错」

> 状态：待审批（Spec Mode）
> 目标应用：`wbapp_ArTgh65Dp2gPO7e1N0iYRU`（现有应用，不新建）
> 线上地址：`https://2119111387279683584.app.workbuddy.host/?sharecode=&lt;REDACTED&gt;`
> 部署目录：`D:\biyesheji\fresh-ecommerce\web-online`

---

## 1. 结论摘要

两个现象同一类根因：**新版前端已按新契约取值，线上 Mock 仍是旧契约，缺字段 / 缺路由**。

| 现象 | 直接原因 | 根因分类 |
| --- | --- | --- |
| `/product/14` 顶部「该商品暂不可购买」，加购/购买按钮禁用 | `GET /api/products/:id` 返回体没有 `purchasable`；前端 `v-if="!product.purchasable"` 对 `undefined` 恒为真 | ① Mock 缺字段 |
| 商家端「规格」弹窗红条「请求的资源不存在，请刷新页面后重试」 | Mock 未注册 `/api/merchant/products/:id/specs` 等 4 条路由，返回 404「接口不存在」，被 `request.js` 的 `sanitizeMessage` 改写成该文案 | ① Mock 缺路由 |
| `/admin/delivery-zones` 三条区域全显示「文本（旧）」，省份/区县为 `—` | 标签由前端 `row.district ? '结构化' : '文本（旧）'` 派生（不是独立枚举字段）；种子三条区域只有 `zoneName`/`city`，没有 `province`/`district` | ② 种子未结构化（且 Mock 编辑接口会丢弃这两个字段，`lib/delivery.js` 也没有结构化匹配） |

排除项：
- 不是 ② 种子把商品设成下架/未过审。14 号商品 `status=1`、`merchantId=1`、店铺 `auditStatus=APPROVED`、`stock=70`。
- 不是 ③ 前端逻辑与 Mock 口径不一致。前端逻辑与 Java 后端 `ProductServiceImpl.detail` 完全一致，是 Mock 未实现该契约。

---

## 2. 影响面（必须先量化再修）

`purchasable` 只被 `ProductDetail.vue` 使用（全仓 6 处引用，均在详情页）。因此判断标准是「商品详情接口」而非列表接口。

线上实测 `GET /api/products/14` 返回字段清单中**没有** `purchasable`、`unavailableReason`、`merchantAuditStatus`、`specs`。由于 `productDetailVO()` 是所有商品详情共用的唯一出口，**影响面为全站所有商品**，不是只有 14 号。

验证时需覆盖：
1. `#14` 低温鲜牛奶（用户报告项）
2. 首页首条商品（按销量排序第一条）
3. 一个秒杀商品（`GET /api/seckills` 中 ONGOING 场次的 `productId`）

三项都必须返回 `purchasable=true`，否则视为未修完。

---

## 3. 路由差集（前端实际调用 × Mock 已注册）

方法：解析 `frontend/src/api/**` 与 `frontend/src/views/**` 中的 `request.(get|post|put|delete)(...)`，把模板变量归一化为 `:p`，与 `web-online/routes/**` 的 `app.<method>('<path>')` 逐段匹配。

- 前端请求路径：272 条
- Mock 注册路由：281 条
- 未覆盖：15 条，其中 2 条为归一化假阳性

### 3.1 真缺失（本次必须补齐，共 13 条）

| # | 方法 | 路径 | 归属 | 本次处理 |
| --- | --- | --- | --- | --- |
| 1 | GET | `/api/merchant/products/:id/specs` | 规格 | 补齐 |
| 2 | POST | `/api/merchant/products/:id/specs` | 规格 | 补齐 |
| 3 | PUT | `/api/merchant/specs/:specId` | 规格 | 补齐 |
| 4 | DELETE | `/api/merchant/specs/:specId` | 规格 | 补齐 |
| 5 | GET | `/api/orders/group/:groupNo` | 订单组 | 补齐 |
| 6 | POST | `/api/orders/group/:groupNo/cancel` | 订单组 | 补齐 |
| 7 | POST | `/api/payments/group/create` | 支付 | 补齐 |
| 8 | GET | `/api/public/shops/:id/hours` | 店铺 | 补齐 |
| 9 | GET | `/api/admin/merchants/:id/quality` | 平台 | 补齐 |
| 10 | GET | `/api/admin/withdrawals/:id/transfer-status` | 平台 | 补齐 |
| 11 | POST | `/api/admin/delivery-zones/batch` | 平台 | 补齐 |
| 12 | POST | `/api/admin/store-data-quality/scan` | 平台 | 补齐 |
| 13 | POST | `/api/merchant/orders/:orderNo/fallback-platform` | 商家 | 补齐 |

### 3.2 假阳性（实际已存在，不补）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/seckills/:id/kill` | 归一化把 `?addressId=` 并进了路径 |
| POST | `/api/presales/:id/reserve` | 同上 |

### 3.3 本次不补的差异

无。13 条全部补齐，做到「前端会调的都存在」。

### 3.4 配送区域展示问题（第 14 项，新增）

**字段与枚举确认**：
- 后端/前端都**没有** `sourceType` 枚举。`DeliveryZones.vue:30-31` 的标签来源是 `row.district ? '结构化' : '文本（旧）'`；右上筛选框的 `STRUCTURED` / `LEGACY` 也是按 `district` 是否为空判断。
- 表格「省份」取 `row.province`，「区县」取 `row.district` 并把英文逗号替换成「、」。
- 因此「文本（旧）」= 记录 `district` 为空，不是某个状态字段被置成 LEGACY。

**为什么还是旧文本形态**：
1. `web-online/data/seed.js:235-238` 只写了 `zoneName` / `city` / 冷链 / 费用 / 起送价，**没有 `province`、`district`**。
2. Java 侧 `DemoDataInitializer.java:2664-2666` 同样只播种文本区域；`ColdChainZoneService` 的设计是「district 为空的存量行按 zone_name 文本回退，可在编辑时补录完成迁移」。所以三条演示数据属于**设计遗留的待迁移数据**，不是 bug 导致的脏数据。
3. Mock 还有三处配套缺口，导致即使管理员在页面上编辑也补不进去：
   - `web-online/routes/admin.js` 的 `zonePayload()` 只取 `city/zoneName/冷链/费用/起送价`，`province`、`district` 被丢弃；
   - `GET /api/admin/delivery-zones` 忽略前端传来的 `city`、`source` 筛选参数；
   - `web-online/lib/delivery.js` 只实现 `zone_name` 文本匹配，没有 Java 的结构化 `district` 优先匹配。

**处理方案（采用「结构化补齐」，不保留旧标签）**：
- 三条演示区域补成省/市/区县齐全的结构化记录：

| id | province | city | district |
| --- | --- | --- | --- |
| 1 | 四川省 | 成都 | 锦江区,青羊区,金牛区,武侯区,成华区,高新区 |
| 2 | 四川省 | 成都 | 双流区,温江区,郫都区 |
| 3 | 北京市 | 北京 | 朝阳区 |

- 区域名称保持原样（`zoneName` 仅用于展示，判定优先看 `district`），避免影响历史订单文案与商家侧引用。
- **改种子还是运行期补齐**：线上有 `state.json` 持久化，`SEED_VERSION` 不变不会重灌。本次采用**运行期幂等补齐**（扩展 `lib/store.js` 已有的 `repairDeliveryZones()` 自愈函数），同一份逻辑同步写回 `data/seed.js` 供新装/重灌使用。**不升 `SEED_VERSION`**，线上运行期订单/券数据不受影响。

---

## 4. 修改方案（逐文件）

### 4.1 `web-online/lib/core.js`

新增并导出：

```js
const conflict = (msg) => new HttpError(200, 409, msg); // HTTP 200 + code 409（与 Java Result 包装一致）
```

导出列表补 `conflict`。仅供规格失效/店铺未过审使用，`biz` 语义不变。

### 4.2 `web-online/lib/domain.js`

1. 新增 `purchasableOf(p)`：

```js
function purchasableOf(p) {
  const m = db.state.merchants.find((x) => x.id === p.merchantId) || null;
  const onShelf = Number(p.status) === 1;
  // 存量商品可能没有商家记录：merchant 为空时沿用原口径，不因数据缺失误伤
  const merchantApproved = !m || m.auditStatus === 'APPROVED';
  const purchasable = onShelf && merchantApproved;
  return {
    merchantAuditStatus: m ? (m.auditStatus || null) : null,
    purchasable,
    unavailableReason: !onShelf
      ? '商品已下架，仅支持查看历史信息'
      : (merchantApproved ? null : '店铺未通过平台审核，商品暂不可购买')
  };
}
```

与 `ProductServiceImpl.detail` 逐字对齐（含两种文案）。

2. 新增 `specVO(s, purchasable)`：

```js
function specVO(s, purchasable) {
  return {
    id: s.id, productId: s.productId, specName: s.specName, specAttrs: s.specAttrs ?? null,
    specWeight: s.specWeight ?? null, price: s.price, originalPrice: s.originalPrice ?? null,
    status: s.status, sort: s.sort ?? 0,
    available: !!purchasable && Number(s.status) === 1
  };
}
```

3. `productDetailVO(p)` 增加 `...purchasableOf(p)` 与 `specs`：

```js
const flags = purchasableOf(p);
const specs = (db.state.productSpecs || [])
  .filter((s) => s.productId === p.id)
  .sort((a, b) => (a.sort || 0) - (b.sort || 0) || a.id - b.id)
  .map((s) => specVO(s, flags.purchasable));
return { ...productVO(p), ...flags, specs, images: ..., ... };
```

只返回该商品的规格；失效规格也返回（前端 `status !== 1` 置灰并提示），**不做隐藏**——隐藏会让 `?specId=` 失效场景无法给出「已下架规格不可购买」的明确提示。

4. `orderVO(o)` 的 `items` 补 `specId`、`specName`、`specWeight`（快照来自 `orderItems`，缺失为 `null`）。

5. `computePromotion(user, lines, couponIds, usePoints)` 支持规格：

- 每行可带 `specId`、`price`。
- 规格校验：`specId` 非空时，规格必须存在、`productId` 匹配、`status === 1`，否则抛 `new Error('规格不存在或已下架')`（调用方转 `conflict`）。
- 基准价优先级对齐 `PromotionServiceImpl` 第 133–150 行：
  - `line.price != null` → 基准价 = `price`，**不叠加会员折扣**（秒杀/预售/活动价口径不变）
  - 否则 `spec` 非空 → 基准价 = `spec.price`，叠加会员折扣
  - 否则 → `effPrice(p)`，叠加会员折扣
- 新增 `perSpecPrice`（`specId -> 会员价后单价`），返回体中输出。
- `scopeSubtotal` 取值改为：优先 `perSpecPrice[line.specId]`，否则 `perItemPrice[line.productId]`（两行同商品不同规格时不被 productId 覆盖）。

6. 导出补 `purchasableOf`、`specVO`。

### 4.3 `web-online/routes/catalog.js`

`GET /api/products/:id` 改为：

```js
app.get('/api/products/:id', (ctx) => {
  const p = D.P(ctx.params.id);
  if (!p || p.status !== 1) throw biz('商品不存在或已下架');   // 历史口径保留：下架商品详情仍返回 500 文案
  const detail = D.productDetailVO(p);
  const specId = ctx.q('specId') ? Number(ctx.q('specId')) : null;
  if (specId != null) {
    const target = (detail.specs || []).find((s) => s.id === specId);
    if (!target || target.productId !== p.id || target.status !== 1) throw conflict('规格不存在或已下架');
    if (!detail.purchasable) throw conflict(detail.unavailableReason);
  }
  ctx.ok(detail);
});
```

注意：下架商品当前抛 `biz`（500）不下发详情，因此 `unavailableReason='商品已下架…'` 实际只在「商家审核失效但商品仍上架」时出现；保持与原行为一致，不扩大改动。

### 4.4 `web-online/routes/merchant.js`

新增 4 条路由（位置：商品管理段末尾、删除商品之前或之后均可，建议紧跟 `DELETE /api/merchant/products/:id`）：

```js
// 规格列表：按 sort,id 升序
app.get('/api/merchant/products/:id/specs', ...)
// 新增：同名拒绝、售价>0、状态仅 0/1
app.post('/api/merchant/products/:id/specs', ...)
// 编辑：需属于当前商家；同名排除自身
app.put('/api/merchant/specs/:specId', ...)
// 删除：物理删除，返回 null
app.delete('/api/merchant/specs/:specId', ...)
```

校验（对齐 `MerchantConsoleServiceImpl.validateSpecForm`）：

| 字段 | 规则 |
| --- | --- |
| `specName` | 必填，`trim()` 后非空；同商品下唯一（编辑排除自身），冲突文案「该商品下已存在同名规格」 |
| `price` | 必填，`> 0`，文案「规格售价必须大于 0」 |
| `originalPrice` | 可空；非空须 `>= 0` |
| `specWeight` | 可空；非空须为 `>= 0` 的整数 |
| `status` | 默认 1；仅允许 0 / 1，文案「规格状态仅支持 0（停用）或 1（启用）」 |
| `sort` | 默认 0 |

权限：`ctx.requireMerchant()`；商品归属校验 `p.merchantId === m.id`，否则「无权操作该商品」；规格编辑/删除还需 `spec.productId` 属于本店商品。

删除商品时同步清理该商品的规格：`db.state.productSpecs = db.state.productSpecs.filter((s) => s.productId !== p.id)`。

语义边界：
- 规格只存名称/属性/标重/价格/状态/排序；
- **不存库存、不存销量**；下单扣的是商品库存，销量仍按商品统计；
- 删除规格是物理删除；已使用该规格的历史订单不受影响（订单行有快照）；
- 删除或失效时接口明确返回（列表里 `status=0`、`available=false`；详情按 `?specId=` 返回 409），**绝不静默回落商品基础价**。

### 4.5 `web-online/lib/store.js`

- `TABLES` 增加 `'productSpecs'`（放在 `products` 之后）。
- **不升 `SEED_VERSION`**：本次不改动任何既有种子行，只新增一张空表；`load()` 已有「缺失表补空数组」逻辑，线上持久态可平滑迁移。
- `restoreAll` 因走 `TABLES`，自动包含新表。

### 4.6 `web-online/data/seed.js`

- 集合声明处补 `T('productSpecs');`（不播种任何规格行）。
- 理由：不预置规格，避免打乱现有「加购」主链路验证；规格新增由商家端线上实测完成。

### 4.7 `web-online/routes/order.js`

1. `POST /api/orders`：
   - 解构补 `specId`。
   - 直接购买分支：校验规格（存在 / 属于该商品 / `status===1`），不合法抛 `conflict('规格不存在或已下架')`；不合法时**不得**回落商品基础价。
   - 传给 `computePromotion` 的行补 `specId`。
   - `orderItems` 落库补 `specId`、`specName`、`specWeight`（快照）；`price` 取 `promo.perSpecPrice[specId]`，无规格仍取 `promo.perItemPrice[productId]`。
   - 库存仍 `D.pushStockLog(p, -qty, ...)`，不按规格拆分。
2. `POST /api/promotions/calculate`：返回体补 `perSpecPrice: promo.perSpecPrice`。
3. 新增 `GET /api/orders/group/:groupNo`：按 `groupNo`（无则 `orderNo`）取当前用户订单，返回

```js
{ groupNo, merchantCount, orderCount, totalAmount, payAmount, status,
  orders: [ D.orderVO(o), ... ] }
```

4. 新增 `POST /api/orders/group/:groupNo/cancel`：只允许取消组内 `CREATED` 订单，复用单笔取消逻辑（回补库存、释放券/积分、写取消原因），返回 `{ groupNo, cancelled: n }`；组内无可取消订单时 `biz('当前订单组没有可取消的订单')`。
5. 新增 `POST /api/payments/group/create`：入参 `{ groupNo, channel }`，组内所有 `CREATED` 订单合并创建一笔支付记录，返回结构与单笔 `POST /api/payments/create` 一致（含 `payNo`、`payAmount`、`channel`、`orderNos`）。

### 4.8 `web-online/routes/merchant.js`（第 13 条）

`POST /api/merchant/orders/:orderNo/fallback-platform`：把订单配送通道切到平台运力（`deliveryChannel='PLATFORM'`、生成 `platformShipNo`、`platformStatus='DISPATCHED'`、写轨迹），返回 `D.orderVO(order)`；非本店订单 403「无权操作该订单」；已签收/已完成订单 `biz('订单已结束，无法切换配送通道')`。

### 4.9 `web-online/routes/admin.js`

1. `GET /api/admin/merchants/:id/quality`：按该商家近 90 天订单计算并返回

```js
{ merchantId, shopName, orderCount, completedCount, cancelRate, onTimeRate,
  avgRating, reviewCount, refundRate, slaTimeoutCount, score, grade }
```

无数据时返回零值（不 500）。
2. `GET /api/admin/withdrawals/:id/transfer-status`：按提现单返回

```js
{ id, withdrawNo, status, statusText, amount, transferNo, paidAt, failReason }
```

`statusText` 映射：`PENDING/APPROVED/PAID/REJECTED`；找不到返回 `biz('提现记录不存在')`。
3. `POST /api/admin/delivery-zones/batch`：入参 `[{ id, minOrderAmount, deliveryFee, coldChainSupported, halfHourSupported }]`，逐条校验并更新，返回更新后的区域列表；未知 id 报 `biz('配送区域不存在：' + id)`。
4. `POST /api/admin/store-data-quality/scan`：扫描商品/店铺缺失字段（主图、分类、产地、保质期、质检报告、坐标），返回

```js
{ scannedAt, total, issueCount, issues: [{ type, merchantId, shopName, productId, productName, field, message }] }
```

只读扫描，不改数据。

### 4.10 `web-online/routes/merchant.js`（第 8 条）

`GET /api/public/shops/:id/hours`：公开接口（需加入 `lib/core.js` 的 `PUBLIC_PATTERNS`）：

```js
{ merchantId, shopName, businessStart, businessEnd, open, serverTime, nextOpenAt }
```

`open` 按当前时钟落在 `[businessStart, businessEnd]` 判定；`nextOpenAt` 为下一营业开始时间（打烊后为次日）。

### 4.11 配送区域结构化（第 14 项）

1. `web-online/data/seed.js` 三条 `deliveryZones` 补 `province`、`district`（取值见 3.4 表格），其余字段不动。
2. `web-online/lib/store.js` 的 `repairDeliveryZones()` 扩展为**幂等结构化补齐**：按 `zoneName` 精确匹配三条演示区域，缺 `province` / `district` 时补上并 `save()`；已有值不覆盖（允许管理员后续自行调整）。日志输出补齐条数。
3. `web-online/routes/admin.js`：
   - `zonePayload()` 增加 `province`、`district`，`district` 按 `[,，、/;；\s]+` 归一成英文逗号；校验 `province ≤ 50`、`district ≤ 200`；`zoneName` 为空且 `district` 非空时按 `城市（区县1/区县2）` 自动生成（对齐 `AdminDeliveryZoneController.build`）。
   - `GET /api/admin/delivery-zones` 支持 `city` 模糊筛选与 `source=STRUCTURED|LEGACY`（`district` 非空 / 为空）。
   - `POST /api/admin/delivery-zones/batch` 使用同一 `zonePayload` 逻辑（含新字段）。
4. `web-online/lib/delivery.js` 增加结构化匹配，对齐 `ColdChainZoneService`：
   - `isStructured(zone)` = `district` 非空；
   - `structuredCoversDistrict(zone, district)`：按 `[,，、/;；\s]+` 拆分后与目标区县比较，比较前去掉末尾 `区/县/市`；
   - `evaluate()` 先遍历结构化行，再回退未结构化行的 `zone_name` 文本匹配，返回体补 `legacy` 标记；
   - `matchingZones()` 同序：有结构化命中只返回结构化命中，否则返回文本命中。

---

## 5. 接口契约汇总（新增/变更）

| 方法 | 路径 | 鉴权 | 关键返回 |
| --- | --- | --- | --- |
| GET | `/api/products/:id?specId=` | 公开 | 新增 `purchasable` / `unavailableReason` / `merchantAuditStatus` / `specs[]`；非法 specId → code 409 |
| POST | `/api/promotions/calculate` | 用户 | 新增 `perSpecPrice` |
| POST | `/api/orders` | 用户 | 接受 `specId`，订单行快照规格 |
| GET | `/api/orders/group/:groupNo` | 用户 | 订单组 |
| POST | `/api/orders/group/:groupNo/cancel` | 用户 | 组取消 |
| POST | `/api/payments/group/create` | 用户 | 合并支付单 |
| GET/POST | `/api/merchant/products/:id/specs` | 商家 | 规格列表/新增 |
| PUT/DELETE | `/api/merchant/specs/:specId` | 商家 | 规格编辑/删除 |
| POST | `/api/merchant/orders/:orderNo/fallback-platform` | 商家 | 转平台运力 |
| GET | `/api/public/shops/:id/hours` | 公开 | 营业时间 |
| GET | `/api/admin/merchants/:id/quality` | 平台 | 店铺质量 |
| GET | `/api/admin/withdrawals/:id/transfer-status` | 平台 | 转账状态 |
| POST | `/api/admin/delivery-zones/batch` | 平台 | 批量改配送区域 |
| POST | `/api/admin/store-data-quality/scan` | 平台 | 数据质量扫描 |
| GET | `/api/admin/delivery-zones` | 平台 | 支持 `city` / `source=STRUCTURED\|LEGACY` 筛选，返回含 `province` / `district` |
| POST/PUT | `/api/admin/delivery-zones[/:id]` | 平台 | 接受并持久化 `province` / `district`，`district` 归一为英文逗号 |

---

## 6. 发布与验证方案

### 6.1 发布前

1. 本地 `node -c` 等价检查：`node --check` 所有改动文件。
2. 本地起服务（`PORT=3100 node server.js`，`PERSIST=0`）跑接口冒烟：
   - `GET /api/products/14` → `purchasable === true`、`specs` 为数组、`merchantAuditStatus === 'APPROVED'`
   - `GET /api/products/14?specId=999999` → `code === 409`
   - 商家登录后规格 CRUD 全链路
   - 下单带 specId 的价格 = 规格价 × 会员折扣
3. 跑闸门（必须重跑，`artifactSha256` 会变）：

```powershell
$env:DB_PASSWORD='123456'; $env:DEMO_LOGIN_PASSWORD='123456'
python scripts\prepublish_seed_check.py
```

要求 `result=PASS`，记下新的 `artifactSha256`。

### 6.2 发布

用 WorkBuddy 内置 agent 的 `workbuddy_sites_deploy` 发布到**现有** `wbapp_ArTgh65Dp2gPO7e1N0iYRU`，不新建。发布后：
- `GET /api/system/diag` 确认 `startedAt` 更新、容器已重启；
- 容器日志无 `[prepublish-gate] BLOCKED`。

### 6.3 线上验收（全部通过才算完成）

1. **影响面**：`/api/products/14`、首页首条商品、一个 ONGOING 秒杀商品，三者 `purchasable` 均为 `true`，且返回 `unavailableReason: null`。
2. **真下一单**（不使用接口 200 作为通过标准，必须产生真实订单号）：
   - 商品详情「加入购物车」可点 → 购物车结算 → 进入结算页 → 提交订单成功；
   - 记录 `orderNo`；
   - `GET /api/orders/:orderNo` 200 且订单详情页可打开、金额与商品行正确。
3. **规格**：
   - 商家端打开「山东烟台红富士苹果 5kg 礼盒装」规格弹窗，**无红色错误条**；
   - 新增一条规格并保存成功；
   - 商品详情出现该规格、可选中，价格随规格变化；
   - `GET /api/products/{id}?specId={新规格id}` 返回 200；用不存在 specId 返回 409。
4. **13 条补齐路由**逐条 `curl`（带对应角色 token）返回 `code=200`。
5. **配送区域**：`/admin/delivery-zones` 三条区域来源标签全部显示「结构化」，「省份」显示 `四川省` / `四川省` / `北京市`，「区县」显示对应区县列表；筛选 `STRUCTURED` / `LEGACY` 结果正确（LEGACY 应为 0 条）。

### 6.4 报告内容

报告必须包含：根因分类、影响面实测、改动文件清单、完整缺失清单（补了什么 / 还剩什么）、线上实际 `orderNo`、规格新增的 `specId`、配送区域三条结构化后的实际字段值、闸门哈希。

---

## 7. 风险与回滚

| 风险 | 处理 |
| --- | --- |
| 线上持久态无 `productSpecs` 表 | `load()` 自动补空数组；`syncSeq` 兼容 |
| 种子指纹变化触发告警 | 只告警不重灌；不升 `SEED_VERSION`，运行期数据不清零 |
| 规格导致「加入购物车」禁用 | 前端既有设计（多规格走直接购买）；只在商家实测新增的那一个商品上出现，不影响其他商品 |
| 订单带 specId 后价格口径错误 | 与 Java `PromotionServiceImpl` 同优先级实现，并有本地用例校验 |
| 回滚 | 旧 `web-online` 目录整体回退上一发布产物即可；新增表不影响旧代码读取 |

---

## 8. 审批项

请确认以下决策后进入执行：

1. **不升 `SEED_VERSION`**，仅新增空表 `productSpecs`（不清零线上运行期数据）。
2. **不预置规格种子**，规格由商家端线上实测新增。
3. 13 条缺失路由**全部补齐**，不只补规格 4 条。
4. 下架商品详情仍保持原 `biz`（code 500）行为，不改为 409 只读展示。
5. 配送区域采用**运行期幂等补齐 + 种子同步**，**不升 `SEED_VERSION`**；三条演示区域补成结构化，来源标签改为「结构化」。
