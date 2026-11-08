# 双端对齐：配送资格复用 / 半小时达降级 / 跨店下单 / 文案对齐

## 背景与结论

双端审计发现 Mock 侧三条业务规则与 Java 不一致。已完成只读核对：

- Java 下单（`OrderServiceImpl#createFromLines`）：配送资格统一走 `DeliveryEligibilityService`，
  超半径 / 缺坐标 / 区县无冷链 / 非营业时段 / 无骑手 → 一律降级 `STANDARD` 并落 `deliveryReasonCode`；
  仅城市无配送区域 `orderable=false` 才拒单（`OrderServiceImpl` 868-894）。
- Java 半小时达：资格判定 + 属主骑手 `claim` 复核，抢不到即降级 `STANDARD + NO_RIDER`（917-924）；
  平台运力渠道不参与自有骑手预判（`DeliveryEligibilityServiceImpl` 第 6 步）。
- Java 跨店：`create()` 按 `merchantId` 拆子单并生成 `groupNo`、返回 `OrderGroupVO`；
  同时 `createFromLines` 保留跨店兜底拦截文案「购物车包含多个店铺的商品，暂不支持跨店合并结算，请分店铺分别下单」。
- Mock 现状：超半径硬抛「收货地址超出商家配送范围」；半小时达只看开关/区域/营业时间/距离；
  跨店把所有行挂到首店 `merchantId`（静默归错店）。

### 跨店拆单成本评估（决定：不做拆单，改单店限制）

半天内无法低风险完成，原因：

1. 需要新增 `orderGroups` 持久表（`lib/store.js` TABLES 白名单）与组号生成；
2. 券/积分需按子单商品金额分摊，且券/积分只能在最大子单核销，退款/取消要按组回滚；
3. 支付链路要新增组支付（`PaymentService#createForGroup` 对应实现），否则前端只支付首子单，
   其余子单超时取消，形成新的半成品状态；
4. 前端已按「单订单」字段消费（`orderNo/id/payAmount`），改返回结构回归面大。

因此采用用户允许的降级方案：**只允许单店下单**，在库存预占前明确拒绝并提示分店铺下单，
不留「归错店」的静默错误。单店响应追加 `groupNo = orderNo`、`merchantCount = 1`（非破坏性新增）。

## 改动文件

仅限 `D:\biyesheji\fresh-ecommerce\web-online\routes\order.js`、`routes\user.js`。
不触碰 `insight.js`、`server.js`、任何 Vue 页面与 `lib` 之外的模块。

## 方案

### 1. 抽出可复用六步判定（order.js）

新增模块级函数：

```js
function deliveryEligibility(merchant, addr, coldChainChecked) -> {
  merchantId, mode, modeText, reasonCode, reasonText, message,
  distanceKm, radiusKm, orderable, coldChainChecked
}
```

- 步骤与顺序（与 Java 完全一致）：坐标完整性 → 门店半径 → 城市配送区域（唯一拒单）→
  区县冷链覆盖（仅 `coldChainChecked`）→ 营业时段 → 运力只读预判（平台渠道跳过）。
- 降级统一 `mode=STANDARD` + `reasonCode/reasonText/message`；`CITY_UNSUPPORTED` 时
  `orderable=false`，`message` 为 Java 原文。
- `GET /api/orders/eligibility` 改为解析 merchant/addr 后直接返回该函数结果（行为不变）。

### 2. 下单复用判定（order.js `POST /api/orders`）

- 组装 `lines` 后立即做跨店校验：
  `new Set(lines.map(l => l.p.merchantId)).size > 1` →
  `throw biz('购物车包含多个店铺的商品，暂不支持跨店合并结算，请分店铺分别下单')`。
  校验位于库存预占之前，无需回滚。
- 删除地理围栏硬拦截（原 622-625 行）。
- 冷链区域硬拦截文案对齐 Java：
  `订单含冷链商品，当前收货地址不在冷链配送覆盖区域，请更换地址`。
- 在库存预占前调用 `deliveryEligibility(merchant, addr, needColdChain && !anyDropship)`：
  - `!vo.orderable` → `throw biz(vo.message)`（城市不支持，Java 原文）；
  - `halfHour = !anyDropship && vo.mode === 'HALF_HOUR'`（不再看 `zone.halfHourSupported`，与 Java 一致）；
  - 非半小时达时把 `deliveryReasonCode/deliveryReasonText` 写入订单（直发单不挂原因码）。
- 下单后 `assignRider` 复核：自有渠道（`ch !== 'PLATFORM'`）且半小时达但未抢到骑手 →
  订单降级 `STANDARD`，`deliveryReasonCode='NO_RIDER'`，按标准配送重算 `etaMinutes`、
  `expectedArrivalTime`（复用营业时段顺延逻辑）。
- 响应：`D.orderVO(order)` 基础上追加
  `deliveryMode / deliveryReasonCode / deliveryReasonText / deliveryMessage / merchantCount=1`；
  订单落库 `groupNo=orderNo`。既有 `orderNo/id/payAmount/status/...` 字段全部保留。

### 3. 文案对齐（以 Java 为准）

| 场景 | Java 原文 | 落点 |
| --- | --- | --- |
| 下单库存不足 | `「名称」库存不足（当前库存 N）` | `order.js` 直购 + 购物车两处 |
| 售罄 | `商品已售罄` | 已一致（`user.js` 加购、`domain.js` 购物车不可变） |
| 配送不可用 | `当前收货地址不在配送范围内，请更换地址后再下单` / 冷链：`订单含冷链商品，当前收货地址不在冷链配送覆盖区域，请更换地址` | `order.js` 城市拒单沿用、冷链拦截改文案 |
| 领券上限 | `该券每人限领 N 张` | `user.js` 领取优惠券提示 |

## 不回归约束

- 单店下单路径字段、金额、券/积分核销逻辑保持原样，仅新增字段。
- 起送价 / 运费 / 优惠券 / 积分 / 退款代码路径不改。
- 不写 `app-data/state.json`（验证全部在 `tmpdiff` 隔离 state 副本中完成）。
- 不发布、不 commit。

## 验证

1. 新增 `D:\biyesheji\tmpdiff\dual_ab.js`，对「修复前副本（`make_old.js` 生成）」与当前代码
   在隔离 state 下逐条 A/B：
   - S1 超半径地址：修复前抛「收货地址超出商家配送范围」；修复后下单成功，`deliveryMode=STANDARD`、
     `deliveryReasonCode=OUT_OF_RADIUS`、返回带原因文案。
   - S2 城市无配送区域：两版均拒绝，文案为 Java 原文。
   - S3 已开半小时达但骑手全部离线/满载：修复前 `HALF_HOUR`；修复后 `STANDARD + NO_RIDER`。
   - S4 多店购物车：修复前生成 1 张单且 `merchantId=首店`；修复后业务错误「请分店铺分别下单」。
   - S5 文案：库存不足两处、领券上限。
2. `GET /api/orders/eligibility` 对 3 个区域/地址的返回与改造前逐字段一致（重构无行为变化）。
3. 回归脚本 `tmpdiff/verify.js` 全量通过（32 项 0 FAIL）。
4. 检查 `app-data/state.json` mtime 未被测试写入。
