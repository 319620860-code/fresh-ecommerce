# 验证清单：双端对齐（配送资格 / 半小时达 / 跨店 / 文案）

- [x] 超配送半径下单降级为标准配送，不再拒单；响应带 `deliveryMode=STANDARD`、
      `deliveryReasonCode=OUT_OF_RADIUS`、`deliveryMessage`。
- [x] 城市不在配送范围仍拒单，文案为 Java 原文「该城市不在配送范围内，请更换收货地址后再下单」。
- [x] 半小时达仅在六步判定 `mode==='HALF_HOUR'` 时启用；下单后抢不到骑手降级
      `STANDARD + NO_RIDER` 并重算 ETA。
- [x] 跨店购物车拒绝下单并提示「请分店铺分别下单」，库存预占不发生。
- [x] `GET /api/orders/eligibility` 与下单共用 `lib/delivery.js#eligibility`，重构前后返回逐字段一致。
- [x] 文案对齐：库存不足「「名称」库存不足（当前库存 N）」、冷链「订单含冷链商品，当前收货地址不在冷链配送覆盖区域，请更换地址」、
      领券上限「每人限领 N 张，您已领取」。
- [x] 既有字段全部保留，新增 `groupNo/deliveryReasonCode/deliveryReasonText/deliveryMessage/merchantCount` 为增量。
- [x] 单店下单、起送价、优惠券、积分、退款链路无回归（verify.js 32 PASS / 0 FAIL）。
