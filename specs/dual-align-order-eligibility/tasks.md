# 任务：双端对齐（配送资格 / 半小时达降级 / 跨店下单 / 文案）

对应 spec：`specs/dual-align-order-eligibility/spec.md`

## 任务清单

1. [x] `lib/delivery.js` 抽出模块级 `eligibility(merchant, addr, coldChainChecked)`（六步与 Java 一致），
   `GET /api/orders/eligibility` 改为薄封装，返回字段不变。
2. [x] `routes/order.js` 下单：跨店在库存预占前拒绝，文案
   「购物车包含多个店铺的商品，暂不支持跨店合并结算，请分店铺分别下单」。
3. [x] `routes/order.js` 下单：删除超半径硬拦截；调用 `DL.eligibility`，
   `orderable=false` 才拒单；其余降级 `STANDARD` 并写 `deliveryReasonCode/Text`。
4. [x] `routes/order.js` 下单：`halfHour = !anyDropship && mode==='HALF_HOUR'`；下单后 `assignRider`
   复核，自有渠道抢不到骑手 → `STANDARD + NO_RIDER` 并按营业时段重算 ETA/预计送达。
5. [x] `routes/order.js` 响应追加 `deliveryMode/deliveryReasonCode/deliveryReasonText/deliveryMessage/merchantCount=1`；
   订单落 `groupNo=orderNo`；既有字段全部保留。
6. [x] 文案对齐：下单两处库存不足改「「名称」库存不足（当前库存 N）」；冷链拦截改 Java 原文；
   领券上限改「每人限领 N 张，您已领取」（`routes/user.js`）。
7. [x] `tmpdiff/dual_ab.js` A/B 实测：超半径降级、城市拒单、无骑手降级、跨店拒绝、文案；
   `GET /api/orders/eligibility` 重构前后逐字段一致。
8. [x] 回归：`tmpdiff/verify.js` 32 项全通过；不写 `app-data/state.json`；不发布、不 commit。

## 完成标准

- 修复前后对照可复现（隔离 state）。
- 单店下单、起送价、券、积分、退款链路无回归。

## 实测结果（2026-11-08，隔离 state）

- 超半径：旧 `500 收货地址超出商家配送范围，请更换地址`、库存不动；新 `200`、`STANDARD`、
  `OUT_OF_RADIUS`、`stockDelta=-2`。
- 城市不支持：两版均拒；新文案「该城市不在配送范围内，请更换收货地址后再下单」。
- 无骑手：旧 `HALF_HOUR` 且 `riderId=null`；新 `STANDARD + NO_RIDER`。
- 多店：旧成功建单但归第一个商家；新 `500 购物车包含多个店铺的商品…请分店铺分别下单`。
- `GET /api/orders/eligibility` 前后逐字段一致；回归 32 PASS / 0 FAIL。
