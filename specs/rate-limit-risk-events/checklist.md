# 验证清单：频控统一口径 + 风控事件

- [x] 领券设备日限为 20 次/设备/日（与 Java 配置同值），第 21 次实际返回
      「该设备今日领券次数已达上限」。
- [x] 领券命中设备日限时写入 `riskEvents`：
      `COUPON_CLAIM / DEVICE / COUPON_DEVICE_DAILY_LIMIT / REJECT`，不是只写日志。
- [x] 领取间隔恢复 800ms：紧邻第二次返回「操作过于频繁，请稍后再试」；≥800ms 后恢复成功。
- [x] 800ms 分支不写风控事件（与 Java 同分支一致）。
- [x] 秒杀用户日限 10：第 11 次返回「今日秒杀参与次数已达上限，请明天再来」并写
      `SECKILL_USER_DAILY_LIMIT / REJECT`。
- [x] 秒杀设备日限 10：同设备第 11 次返回「该设备今日秒杀参与次数已达上限」并写
      `SECKILL_DEVICE_DAILY_LIMIT / REJECT`。
- [x] 秒杀成功抢购写 `SECKILL_KILL` PASS（USER、DEVICE 各一条），设备日限计数以事件为准。
- [x] 模板级每人限领生效：已达上限再领返回「每人限领 N 张，您已领取」，接口层拦截。
- [x] 并发连点 5 次只成功 1 次（perLimit=1），其余 4 次被限领拒绝。
- [x] 刷新后 `GET /api/coupons/claimable` 对应行 `perLimit=1 / claimedByMe=1 / claimableLeft=0`
      （前端按钮「已领取」禁用依据）。
- [x] 根因修复：`SLA_TIMEOUT_COMP` 模板 `perLimit` 99→1（seed + demo-extras + 运行期收敛），
      旧字段 `limitPerUser` 与空/0 值统一兜底为 1，`templateId` 数值比较。
- [x] 隔离 state 验证，`app-data/state.json` mtime 未变化。
- [x] 回归 `tmpdiff/verify.js` 32 PASS / 0 FAIL（单店下单、起送价、券、积分、退款链路）。
