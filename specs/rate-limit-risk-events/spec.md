# 频控统一口径 + 风控事件（领券 / 秒杀）

## 背景（已核对 Java 源码）

- 领券（`CouponServiceImpl`）：
  - 4.4 设备日限，阈值 `risk.coupon.claim.daily-per-device`，本次按用户确认统一为 **20 次/设备/日**；
    命中写 `risk_event`：`scene=COUPON_CLAIM, subjectType=DEVICE, ruleCode=COUPON_DEVICE_DAILY_LIMIT`，
    文案「该设备今日领券次数已达上限」。
  - 4.5 用户级领取间隔 **800ms**，文案「操作过于频繁，请稍后再试」；Java 该分支不写风控事件。
  - 计数口径：`user_coupon.device_id` 当日实际领取记录。
- 秒杀（`SeckillServiceImpl#kill`）：
  - 用户日限默认 **10**，计数为当日 `seckill_order` 参与记录；
    命中写 `SECKILL_USER_DAILY_LIMIT`，文案「今日秒杀参与次数已达上限，请明天再来」。
  - 设备日限默认 **10**，计数为当日 `risk_event`（PASS/REJECT 都算）；
    命中写 `SECKILL_DEVICE_DAILY_LIMIT`，文案「该设备今日秒杀参与次数已达上限」。
  - 成功抢购写放行事件：`SECKILL_KILL`（USER、DEVICE 各一条）。
- Mock 现状：`CLAIM_THROTTLE_MS = 0`；无设备日限；秒杀无用户/设备日限；
  无真实 `riskEvents` 表，管理端事件是 `insight.js` 合成的演示数据。

## 改动文件

- `web-online/routes/user.js`：领券设备日限 20 + 800ms 间隔 + 风控事件。
- `web-online/routes/activity.js`：秒杀用户/设备日限 10 + 成功/拒绝风控事件。
- `web-online/lib/risk.js`（新增）：风控事件写入与当日计数。
- `web-online/lib/store.js`：`TABLES` 增加 `riskEvents`（存量 state 加载时自动补空数组，不升 `SEED_VERSION`）。

## 方案

### `lib/risk.js`

```js
normalizeDevice(deviceId)            // trim、空串→null、截断 64
recordReject(scene, subjectType, subjectId, ruleCode, evidence)
recordPass(scene, subjectType, subjectId, ruleCode, evidence)
countToday(scene, subjectType, subjectId)
```

事件行：`{ id, scene, subjectType, subjectId, ruleCode, decision: 'REJECT'|'PASS', evidence, createdAt }`，
`createdAt` 用 `U.fmt`，按日期前缀计数。落库失败不改变拦截决策（内部 try/catch 记 warn）。

### 领券（`POST /api/coupons/claim`）

顺序与 Java 一致：模板有效性 → 时间 → 库存 → 会员等级 → 新人券风控 → 限领 → **设备日限** → **800ms 间隔** → 发券。

- `CLAIM_THROTTLE_MS = 800`。
- 设备日限：`deviceId` 非空时统计 `userCoupons` 中同设备、`receivedAt` 为今日的条数，
  `>= 20` → 写 `COUPON_DEVICE_DAILY_LIMIT` 并抛「该设备今日领券次数已达上限」。
- 800ms 命中 → 抛「操作过于频繁，请稍后再试」（Java 同分支无风控事件，保持双端一致）。
- 仅在发券成功后写 `LAST_CLAIM_AT`。

### 秒杀（`POST /api/seckills/:id/kill`）

从 `ctx.body.deviceId` 取设备号并归一。顺序：活动/商品校验 → **用户日限** → **设备日限** → 限购 → 售罄。

- 用户日限 10：统计 `seckillOrders` 当日该用户记录，命中写 `SECKILL_USER_DAILY_LIMIT`。
- 设备日限 10：`RK.countToday('SECKILL','DEVICE',device)`，命中写 `SECKILL_DEVICE_DAILY_LIMIT`。
- 抢购成功：写 `SECKILL_KILL` 的 PASS 事件（USER + DEVICE）。
- 售罄文案与现有实现保持（不在本次范围）。

## 验证（隔离 state，不写 app-data）

1. 领券第 21 次被拒：同一设备当日已领 20 张 → 第 21 次返回
   「该设备今日领券次数已达上限」，且 `state.riskEvents` 新增
   `COUPON_CLAIM/DEVICE/COUPON_DEVICE_DAILY_LIMIT/REJECT`。
2. 800ms 内连领被拒：间隔 < 800ms 的第二张返回「操作过于频繁，请稍后再试」；
   间隔 ≥ 800ms 恢复正常。
3. 秒杀第 11 次被拒：同一用户当日第 11 次 → 「今日秒杀参与次数已达上限，请明天再来」，
   事件 `SECKILL_USER_DAILY_LIMIT`；同设备第 11 次 → 「该设备今日秒杀参与次数已达上限」，
   事件 `SECKILL_DEVICE_DAILY_LIMIT`。
4. 成功抢购后事件表存在 `SECKILL_KILL` 的 PASS 记录。
5. 回归：`tmpdiff/verify.js` 32 项全通过；不发布、不 commit。

## 备注

- 管理端风控事件页当前由 `insight.js` 生成演示数据（本任务文件范围外），
  新增事件已真实落入 `state.riskEvents`，供后续接入；本次不改该页。
