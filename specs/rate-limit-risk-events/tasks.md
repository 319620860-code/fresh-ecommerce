# 任务：频控统一口径 + 风控事件

对应 spec：`specs/rate-limit-risk-events/spec.md`

## 任务清单

1. [x] 新增 `web-online/lib/risk.js`：`normalizeDevice` / `recordReject` / `recordPass` / `countToday`。
2. [x] `web-online/lib/store.js`：`TABLES` 增加 `riskEvents`（不升 `SEED_VERSION`）。
3. [x] `web-online/routes/user.js` 领券：
   - `CLAIM_THROTTLE_MS` 改 800；
   - 限领之后新增设备日限 20，命中写 `COUPON_DEVICE_DAILY_LIMIT` 并抛
     「该设备今日领券次数已达上限」；
   - 800ms 命中抛「操作过于频繁，请稍后再试」（与 Java 一致，不写事件）；
   - 顺序：限领 → 设备日限 → 800ms → 发券。
4. [x] `web-online/routes/activity.js` 秒杀：
   - 取 `ctx.body.deviceId`；
   - 用户日限 10（`seckillOrders` 当日）→ `SECKILL_USER_DAILY_LIMIT`；
   - 设备日限 10（`riskEvents` 当日）→ `SECKILL_DEVICE_DAILY_LIMIT`；
   - 成功抢购写 `SECKILL_KILL` PASS（USER + DEVICE）。
5. [x] 验证脚本 `tmpdiff/rate_ab.js`：第 21 次领券被拒、800ms 内连领被拒、
   秒杀第 11 次被拒（用户/设备）、成功 PASS 事件落库；隔离 state。
6. [x] 回归 `tmpdiff/verify.js` 32 项全通过；不写 `app-data/state.json`；不发布、不 commit。

## 完成标准

- 三项验证均有实际请求输出与事件行证据。
- 领券设备日限 20、秒杀日限 10 与 Java 配置一致。

## 实测结果（2026-11-08，隔离 state）

- 领券第 21 次：`code:500 该设备今日领券次数已达上限`；`riskEvents` 新增
  `COUPON_CLAIM/DEVICE/COUPON_DEVICE_DAILY_LIMIT/REJECT`（evidence「今日已领 20 张，上限 20」）。
- 800ms：紧邻第二次 `操作过于频繁，请稍后再试`；等待 850ms 后成功。
- 秒杀：前 10 次成功（PASS 事件 USER×10、DEVICE×10），第 11 次
  `今日秒杀参与次数已达上限，请明天再来`（`SECKILL_USER_DAILY_LIMIT`）；
  同设备另一用户首抢 `该设备今日秒杀参与次数已达上限`（`SECKILL_DEVICE_DAILY_LIMIT`）。
- 回归：32 PASS / 0 FAIL；`app-data/state.json` mtime 未变化。
