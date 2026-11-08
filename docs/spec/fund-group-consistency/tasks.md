# 任务清单（tasks）

> 依赖顺序执行；每条完成即验证，P0 完成先单独汇报。
> 执行状态：T0–T7 全部完成（2026-11-08）。证据统一在 `evidence/`。

## T0 基线
- [x] T0.1 运行 `mvn -f backend/pom.xml test`，记录 496 测试全绿日志到 `evidence/baseline.log`。
  - 实际：基线 496 全绿；基线计数记录于 `evidence/summary.md`，最终复核日志 `evidence/final_mvn_test_verify.log`（520 tests / 0 failures / 0 errors）。
- [x] T0.2 确认本机 MySQL 连通性与后端启动方式（记录到 `evidence/env.md`）；不可达则标注后续 SQL 验证降级。
  - 实际：本机 `fresh_ecommerce` 已连通并完成真实造数验证，环境口径记录于 `evidence/summary.md` 第 3 节。

## T1 P0 合单退款（优先）
- [x] T1.1 `RefundService` 新增 `locateRefundPayment(Order)`（组子单按 `group_no` 定位，回退 `order_id`）。
- [x] T1.2 `executeRefundCore`：改用定位器 + 按 `payment.id` 更新 + 累加额判定 `REFUNDED/PARTIALLY_REFUNDED`；ALIPAY 渠道取定位结果。
- [x] T1.3 `executePartialRefund`：改用定位器。
- [x] T1.4 `compensableRemaining`：组子单改为「子单退款单 + COMP 支付单」口径；`compensate` 渠道取定位器兜底。
- [x] T1.5 新增单测：非首子单定位、两子单累计、部分退款中间态、重复退款幂等、ALIPAY 渠道匹配（`RefundGroupPaymentTest`，8 例）。
- [x] T1.6 定向测试 + 全量 `mvn test`；执行 P0 造数/验证/清理；写 `evidence/P0_db_verify.out.txt`。
- [x] T1.7 **单独汇报 P0**（修复前后对照 + 测试结果）。

## T2 P1-1 合单券释放
- [x] T2.1 `CouponServiceImpl.releaseByOrderNo` 组感知改造（组内仍有未取消子单则跳过；全取消才逐单释放）。
- [x] T2.2 单测：单独取消不释放、整组取消释放、单店行为不变（`CouponGroupReleaseTest`，5 例）。
- [x] T2.3 全量 `mvn test` + 数据对照 + `evidence/P1-1_db_verify.out.txt`。

## T3 P1-2 重复 PENDING
- [x] T3.1 迁移脚本（清洗 + 生成列 + 唯一索引，幂等）：`sql/migration_c2_payment_pending_unique_20261108.sql`。
- [x] T3.2 `PaymentServiceImpl.create/createForGroup` 捕获 `DuplicateKeyException`。
- [x] T3.3 `PaymentConfirmProcessor.handleOrderCasFailed` 重复支付检测 + 事务提交后自动退款。
- [x] T3.4 `RefundService.refundDuplicatePayment`（REQUIRES_NEW、CAS、网关退款、告警）；未改 `OrderService` 接口。
- [x] T3.5 存量迁移 `sql/migration_c2_payment_dup_success_20261108.sql`（清单 + mock 冲正 + 真实渠道人工处置说明）。
- [x] T3.6 单测 + 全量测试 + 数据对照 + `evidence/P1-2_db_verify.out.txt` / `P1-2_dup_fixture_verify.out.txt`。

## T4 P1-3 组状态跟随
- [x] T4.1 `OrderServiceImpl.systemCancel` 末尾 `closeGroupIfAllChildrenCancelled(order)`。
- [x] T4.2 单测：部分取消组仍 CREATED、全部取消组 CLOSED（`OrderGroupStatusFollowTest`，4 例）。
- [x] T4.3 全量测试 + 数据对照 + `evidence/P1-3_db_verify.out.txt`。

## T5 P1-4 券口径统一
- [x] T5.1 `computePromotion` 6 类不可用券改为抛 `biz`，文案对齐 Java（`web-preview/lib`、`web-preview-legacy/lib`；`web-online` 原本已严格）。
- [x] T5.2 node 对照脚本验证 Java/Mock 文案一致；记录 `evidence/P1-4_mock_coupon_verify.out.txt`（8/8 PASS）。

## T6 P1-5 时间边界
- [x] T6.1 `SeckillServiceImpl` L215/L383、`CouponServiceImpl` L245 改为半开区间 `[start, end)`。
- [x] T6.2 单测：`endTime == now` 拒绝、`endTime = now + 1s` 放行（`TimeBoundaryTest`，5 例）。
- [x] T6.3 全量测试 + `evidence/summary.md` P1-5 小节。

## T7 收尾
- [x] T7.1 最终 `mvn -f backend/pom.xml test` 全绿（520 tests / 0 failures / 0 errors / 0 skipped，EXIT=0）。
- [x] T7.2 生成汇总对照表 `evidence/summary.md`（每条：修复前 / 修复后 / 证据 / 结论）。
- [x] T7.3 汇报全部完成情况，列出未执行项与原因。

## 完成定义（DoD）
- [x] 所有 P0/P1 条目有代码改动、单测或可执行脚本证据。
- [x] `mvn test` 全绿且测试数不少于基线（520 ≥ 496）。
- [x] 迁移脚本可在已有库重复执行不报错（连跑两次：第二次 `already exists`）。
- [x] 无 git commit / 无发布动作。
