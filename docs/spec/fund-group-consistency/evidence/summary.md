# 修复汇总：资金与合单链路（P0 + P1）

执行时间：2026-11-08　项目：`D:\biyesheji\fresh-ecommerce`
数据库：本机 MySQL `fresh_ecommerce`（已执行迁移并完成真实造数验证）
最终测试：`mvn -f backend/pom.xml test` → **EXIT=0，520 tests / 0 failures / 0 errors / 0 skipped，BUILD SUCCESS**（基线 496 + 新增 24）
复核日志：`evidence/final_mvn_test_verify.log`（本轮收尾前重跑一次，结果同上）

---

## 1. 逐条修复前后对照

### P0 跨店合单退款链路断裂

| 项目 | 内容 |
|---|---|
| 改动 | `RefundService`：新增 `locateRefundPayment(order)`（组子单按 `group_no` → 回退 `order_id`）；`executeRefundCore`/`executePartialRefund` 改按 `payment.id` 更新；退款额 SQL 累加后读回，累计 ≥ 支付额才 `REFUNDED`，否则 `PARTIALLY_REFUNDED`；组子单 `compensableRemaining` 改用「本单部分退款 + 本单整单退款 + 本单 COMP 赔付单」；`compensate` 取渠道复用定位器 |
| 修复前实测 | 非首子单按 `order_id` 更新 **0 行** → 抛「未找到该订单的成功支付记录」，`refund_status` 卡 `APPLIED`；首子单退款直接置 `REFUNDED` 但 `refund_amount` 只加 100/200 |
| 修复后实测 | B 子单命中组支付单（id=85）退款成功；退 100/200 后状态 `PARTIALLY_REFUNDED`、`refund_amount=100`；再退 100 → `refund_amount=200`、`REFUNDED`；重复退款命中 0 行、金额不二次累加；造数清理 0/0/0 |
| 证据 | `evidence/P0_db_verify.out.txt`；单测 `RefundGroupPaymentTest`（8 例，含 P1-2 退款） |

### P1-1 合单券提前释放

| 项目 | 内容 |
|---|---|
| 改动 | `CouponServiceImpl.releaseByOrderNo` 组感知：组内仍有 `status != CANCELLED` 子单 → 不释放；整组全部取消 → 对组内全部子单逐一释放（幂等）；单店/非合单行为不变；调用点未改 |
| 修复前实测 | 券 `USED@B`，B 单独取消 → 释放 1 行 → 券 `UNUSED`，A 仍 PAID（重复享受） |
| 修复后实测 | 组内活跃子单=1 → 释放 0 行，券仍 `USED`；A 也取消后活跃=0 → 释放 1 行 → `UNUSED` |
| 证据 | `evidence/P1-1_db_verify.out.txt`；单测 `CouponGroupReleaseTest`（5 例） |

### P1-2 重复 PENDING 支付单 / 重复扣款

| 项目 | 内容 |
|---|---|
| 改动 | 迁移 `sql/migration_c2_payment_pending_unique_20261108.sql`：生成列 `pending_key`（单店 `O+order_id`、合单 `G+group_no`，仅 `PENDING` 有值）+ 唯一索引 `uk_payment_pending`；`PaymentServiceImpl.create/createForGroup` 捕获 `DuplicateKeyException` → `BizException("请勿重复提交，请刷新后重试")`；`PaymentConfirmProcessor.handleOrderCasFailed` 检测同订单/组其它 `SUCCESS` → 本笔不补记、事务后自动退款并抛「检测到重复支付」；新增 `RefundService.refundDuplicatePayment`（REQUIRES_NEW、CAS、ALIPAY 网关、告警）；存量处置 `sql/migration_c2_payment_dup_success_20261108.sql` |
| 修复前实测 | 同订单两张 `PENDING` 均可插入；同订单两张 `SUCCESS`，`success_total=200`（重复扣款） |
| 修复后实测 | 第二张 `PENDING` 插入 → **ERROR 1062** 唯一键拦截，`pending_count=1`；旧单置 FAILED 后可重新发起且仍只有 1 张；重复 SUCCESS 冲正 1 行 → 保留最早一张 `SUCCESS`，另一张 `REFUNDED/DUP...`，有效实付=100 |
| 迁移幂等 | 连跑两次均成功（第二次输出 `already exists`），见 `P1-2_migration_run1/run2.out.txt` |
| 存量扫描 | 本机库当前无重复 SUCCESS（脚本 `error` 修正后输出 0 行），见 `P1-2_dup_success.out.txt` |
| 证据 | `evidence/P1-2_db_verify.out.txt`、`P1-2_dup_fixture_verify.out.txt`；单测 `PaymentConfirmProcessorTest` +2、`RefundGroupPaymentTest` +2 |

### P1-3 合单超时后组状态不跟随

| 项目 | 内容 |
|---|---|
| 改动 | `OrderServiceImpl.systemCancel` 末尾调用 `closeGroupIfAllChildrenCancelled(order)`：组仍 `CREATED` 且无 `status != CANCELLED` 子单 → `orderStateMachine.closeGroupCreated(group, "TIMEOUT", now)` |
| 修复前实测 | 两子单全部 CANCELLED 后组仍 `CREATED` |
| 修复后实测 | 活跃子单=0 → `UPDATE 1 行` → 组 `CLOSED/close_reason=TIMEOUT`；仅取消一张时不动 |
| 证据 | `evidence/P1-3_db_verify.out.txt`；单测 `OrderGroupStatusFollowTest`（4 例） |

### P1-4 券不可用口径（Java 抛错 vs Mock 静默）

| 项目 | 内容 |
|---|---|
| 决策 | 统一为**严格抛错**（理由：静默忽略会出现「前端显示抵扣、实付未减」，用户以为享券，资金口径不安全） |
| 改动 | `web-preview/lib/domain.js` 与 `web-preview-legacy/lib/domain.js` 的 `computePromotion`：不存在/已使用/已过期/模板失效/不适用/未满门槛 6 类改为 `biz(...)` 抛错，文案与 `PromotionServiceImpl` 对齐；`web-online/lib/domain.js` 原本已是严格口径，未改 |
| 修复前实测 | 不可用券被过滤：`couponDiscount=0`、`payable=39.9` 照常下单，用户无感知 |
| 修复后实测 | 6 类全部抛对应文案；可用券仍正常抵扣 10，`payable 39.9 → 29.9` |
| 证据 | `evidence/P1-4_mock_coupon_verify.out.txt`（pass=8 fail=0）；脚本 `P1-4_mock_coupon_verify.js` |

### P1-5 秒杀/领券 `now == endTime` 放行

| 项目 | 内容 |
|---|---|
| 决策 | 统一半开区间 `[start, end)`：开始时刻可参与，结束时刻即结束 |
| 改动 | `SeckillServiceImpl` L215/L383、`CouponServiceImpl` L245：`isAfter(end)` → `!isBefore(end)` |
| 修复前语义 | `now == end` 时 `isAfter=false` → 放行 |
| 修复后语义 | `now == end` 时 `!isBefore=true` → 拒绝；`end-1s` 仍可参与 |
| 证据 | 单测 `TimeBoundaryTest`（5 例：等点语义、秒杀过点/未过点、领券过点/未过点） |

---

## 2. 决策点与取舍（均取「改动最小 + 可回滚」）

| # | 决策 | 原因 / 回滚方式 |
|---|---|---|
| D1 | 新增 `RefundService.refundDuplicatePayment`，**未改** `OrderService` 接口 | 遵守「不改接口契约」；回滚删方法即可 |
| D2 | `PaymentConfirmProcessor` 构造注入 `RefundService`（内部构造器变化，对外接口不变） | 避免改 `OrderService`；Spring 自动装配；回滚删字段/调用 |
| D3 | 券释放逻辑内聚在 `CouponServiceImpl`，`doCancel`/`cancelGroup` 调用点不动 | 现有 `OrderGroupCancelTest` 调用次数断言不受影响；回滚恢复原方法体 |
| D4 | 组状态收尾只加在 `systemCancel`，不加 `doCancel` | 避免改变 `cancelGroup` 对 `orderGroupMapper.update` 次数（现有测试）；回滚删一行调用+私有方法 |
| D5 | 唯一约束用**虚拟生成列**，仅 `PENDING` 有值 | 历史 `SUCCESS/FAILED/REFUNDED` 为 NULL，唯一索引允许多 NULL，零影响；回滚脚本已附在迁移尾部 |
| D6 | 存量重复 PENDING 保留 `MAX(id)`，其余置 `FAILED` | 失败单从未入账，置失败无资金影响；可重复执行 |
| D7 | 存量重复 SUCCESS：`mock=1` 自动冲正；`ALIPAY` 只输出清单 | 真实渠道退款必须走商户平台，避免脚本擅自改真实资金；清单可交付财务执行 |
| D8 | Mock 券口径改为 `biz()` 抛错（HTTP 200 + code 500） | 与后端业务错误形态一致，前端无需新增错误分支 |
| D9 | 唯一索引 `uk_payment_pending` 与「同组切换支付渠道」兼容性**经代码核对，无需改动** | `PaymentServiceImpl.create`（L82–124）与 `createForGroup`（L192–229）在插入新 PENDING 前已先把同 `order_id`/`group_no` 的旧 PENDING 置 `FAILED`（支付宝单还需先关单/查单），故合法切换渠道不会命中唯一键；仅并发重复提交会命中并返回「请勿重复提交，请刷新后重试」 |

---

## 3. 文件清单（本次实际修改）

后端：
- `backend/src/main/java/com/fresh/service/impl/RefundService.java`
- `backend/src/main/java/com/fresh/service/impl/PaymentServiceImpl.java`
- `backend/src/main/java/com/fresh/service/impl/PaymentConfirmProcessor.java`
- `backend/src/main/java/com/fresh/service/impl/CouponServiceImpl.java`
- `backend/src/main/java/com/fresh/service/impl/OrderServiceImpl.java`
- `backend/src/main/java/com/fresh/service/impl/SeckillServiceImpl.java`

Mock：
- `web-online/lib/domain.js`（无需改，已是严格口径）
- `web-preview/lib/domain.js`
- `web-preview-legacy/lib/domain.js`

SQL：
- `sql/migration_c2_payment_pending_unique_20261108.sql`
- `sql/migration_c2_payment_dup_success_20261108.sql`

测试：
- `RefundGroupPaymentTest`、`CouponGroupReleaseTest`、`OrderGroupStatusFollowTest`、`TimeBoundaryTest`
- `PaymentConfirmProcessorTest`（新增 2 个用例 + 1 个 Mock 字段）

证据目录：`docs/spec/fund-group-consistency/evidence/`

---

## 4. 未执行 / 说明

- 未执行 git commit / push，未发布。
- MySQL 级验证已在本机 `fresh_ecommerce` 实跑，迁移已应用（`uk_payment_pending` 生效）。
- `web-preview/lib` 目录本身缺 `data/seed`（历史上不可独立启动），因此 P1-4 的脚本实测走可运行的 `web-preview-legacy` 镜像；两处代码已同步修改。
- 时间边界「等点」行为用 `LocalDateTime` 语义断言 + 服务方法前后 1 秒验证（未引入 Clock 注入，避免扩大改动面）。
