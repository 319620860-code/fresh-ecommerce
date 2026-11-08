# 资金与合单链路缺陷修复规格（spec）

> 项目：`D:\biyesheji\fresh-ecommerce`　后端：`backend/`　数据库：MySQL
> 诊断来源：`D:\biyesheji\诊断报告_业务一致性与资金正确性_20261108.md`
> 约束：不发布、不 git commit；不破坏现有 496 个测试；每条修复需「修复前 → 修复后」实测对照；迁移脚本幂等。

---

## 1. 目标与验收总纲

| 编号 | 缺陷 | 修复后必须成立的事实 |
|---|---|---|
| P0 | 跨店合单退款链路断裂 | ① 任一子单退款都能定位到所属合单支付单；② `refund_amount` 只累计实际退的子单金额；③ 整组全部退完才 `REFUNDED`，部分退款为 `PARTIALLY_REFUNDED`；④ 重复退款幂等；⑤ 渠道退款使用正确的原支付单 |
| P1-1 | 合单券在最大子单核销，单独取消该子单即释放 | 组内仍有未取消子单时券不释放；整组无可用子单才释放 |
| P1-2 | 同一订单可产生两张 PENDING 支付单且都被支付 | 数据库唯一约束 + 应用前置校验双层拦截；存量重复给出可执行处置 |
| P1-3 | 合单超时逐子单取消后 `order_group` 停在 `CREATED` | 全部子单终态取消后组置 `CLOSED` |
| P1-4 | 券不可用时 Java 抛错、Mock 静默忽略 | 口径统一（择 Java 严格抛错） |
| P1-5 | 秒杀/领券 `now == endTime` 仍放行 | 统一半开区间 `[start, end)` |

固定验收命令：`mvn -f backend/pom.xml test` 全绿（含新增测试），日志留档。

---

## 2. 关键代码事实（已核实）

| 位置 | 事实 |
|---|---|
| `backend/src/main/java/com/fresh/service/impl/PaymentServiceImpl.java` `createForGroup` | 组支付单 `payNo = groupNo`、`groupNo = groupNo`、`orderId = 首子单 id`；`pay_no` 已有唯一键 |
| `backend/src/main/java/com/fresh/service/impl/RefundService.java` `executeRefundCore`（约 L799-914） | 按 `order_id` + `status in (SUCCESS, PARTIALLY_REFUNDED)` 更新支付单，**无条件**置 `REFUNDED`，`refund_amount` SQL 自增 |
| 同文件 `executePartialRefund`（约 L672-775） | 按 `order_id` 定位支付单；已按累计额决定 `REFUNDED / PARTIALLY_REFUNDED` |
| 同文件 `compensableRemaining`（约 L1006-1013） | 按 `order_id` 汇总全部支付单 `refund_amount`（组支付单只挂首子单，首子单会被整组退款额误判为已退满） |
| 同文件 `compensate`（约 L955-998） | 取 `order_id` 下支付单渠道；生成 `COMP` 支付单（`orderId = 当前子单`） |
| `PaymentConfirmProcessor.java` `handleOrderCasFailed`（约 L448-482） | 订单已 PAID+ 时把第二笔支付单补记 `SUCCESS` 并「绝不退款」 |
| `PaymentConfirmProcessor.java` `processGroupConfirmation` | 组级 CAS + 子单全成功，失败整组回滚并补偿退款 |
| `OrderServiceImpl.java` `doCancel`（约 L1324-1361）/ `systemCancel`（约 L1307）/ `cancelGroup`（约 L1214） | 取消链路；`couponService.releaseByOrderNo(order.getOrderNo())` 逐子单调用 |
| `CouponServiceImpl.java` `releaseByOrderNo`（约 L406-416） | 仅按 `order_no` 做 `USED → UNUSED` |
| `OrderStateMachine.java` | `closeGroupCreated`（CREATED→CLOSED）、`markPartialRefunded`（累加 `partial_refund_amount`）、`markCancelledByRefund` |
| `SeckillServiceImpl.java` L215 / L383 | `now.isAfter(endTime)` → `now == endTime` 放行 |
| `CouponServiceImpl.java` L245 | `now.isAfter(tpl.getEndTime())` → 同上 |
| `web-online/lib/domain.js` `computePromotion`（L296-368） | 券不可用时静默 `continue`；Java `PromotionServiceImpl` L167-192 抛 `BizException` |
| `backend/src/test/java/com/fresh/service/impl/OrderGroupCancelTest.java` | 断言 `cancelGroup` 对两个子单各调一次 `releaseByOrderNo` |
| 全部现有测试 | 纯 Mockito 单测（`TableInfoHelper.initTableInfo`），不连库 |

---

## 3. P0 设计（跨店合单退款）

### 3.1 支付单定位器（新增）

`RefundService` 新增私有方法：

```java
/** 定位订单对应的可退款支付单：组子单优先按 group_no 命中组支付单，否则按 order_id。 */
private Payment locateRefundPayment(Order order) {
    String groupNo = order.getGroupNo();
    if (groupNo != null && !groupNo.isBlank()) {
        Payment p = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getGroupNo, groupNo)
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .last("limit 1"));
        if (p != null) {
            return p;
        }
    }
    return paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
            .eq(Payment::getOrderId, order.getId())
            .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
            .last("limit 1"));
}
```

> 兜底顺序说明：组支付单正常必带 `group_no`；若历史数据缺失 `group_no` 但首子单可命中，仍能退款。
> 非组订单（`groupNo` 为空/等于自身订单号）行为完全不变。

### 3.2 `executeRefundCore` 改造（全额退款 / 取消未发货 / 商家关单共用）

1. 渠道支付单：`alipayPaid = locateRefundPayment(order)`，仅当 `channel == "ALIPAY"` 时用于网关退款；不再单独按 `order_id + ALIPAY` 查询。
2. 更新条件由 `eq(order_id)` 改为 `eq(Payment::getId, pay.getId())`，仍然 `in(status, SUCCESS, PARTIALLY_REFUNDED)`（CAS 幂等闸门不变）。
3. 去掉无条件 `set(status, "REFUNDED")`，改为：
   - 先执行累加更新（`refund_amount = COALESCE(refund_amount,0) + refundAmount`）；
   - `payUpdated == 0` → 回退审核抢占（APPROVED→REJECTED）并抛原业务异常，行为不变；
   - `selectById` 读回累计额 `totalRefunded`；
   - 以 `eq(Payment::getRefundAmount, totalRefunded)` 为 CAS 条件做第二次更新：
     `totalRefunded >= nz(pay.getAmount()) ? "REFUNDED" : "PARTIALLY_REFUNDED"`。
4. `pay == null`（定位不到）→ 保留原「回退审核抢占 + 抛『未找到该订单的成功支付记录』」。

效果：组内第二、第三子单退款可命中组支付单；首子单退款不会把整组置成 `REFUNDED`；`refund_amount` 始终是真实累加。

### 3.3 `executePartialRefund` 改造

- 定位改用 `locateRefundPayment(order)`（删除 `eq(order_id)` 查询）。
- 后续累加/状态判定逻辑保持不变（已是「累计额 ≥ 支付额才 REFUNDED」）。

### 3.4 `compensableRemaining` 改造（组子单口径）

- 非组订单：保持现状（按 `order_id` 汇总支付单 `refund_amount`）。
- 组子单（`groupNo` 非空且不等于自身 `orderNo`）：
  `refunded = Σ(该子单 OrderRefund 且 status = REFUNDED 的 amount) + Σ(该子单 COMP 支付单的 refund_amount)`
  理由：组支付单被多子单共享，累计额无法按子单拆分；退款单与 COMP 支付单天然按子单记账，是子单维度唯一准确口径。
- `compensate` 中取渠道的查询追加「组支付单」兜底：`locateRefundPayment(order)` 命中则取该单渠道。

### 3.5 P0 单测（新增 `RefundGroupTest` 或并入现有退款测试）

| 用例 | 造数（Mockito） | 断言 |
|---|---|---|
| 非首子单退款可定位 | 子单 B（`groupNo=G1`，非首子单），`group_no=G1` 的组支付单 `SUCCESS` | 更新作用于该组支付单 id；不再抛「未找到成功支付记录」 |
| 两子单各退一次累计 | 组支付单 `amount=200`，子单 A 退 100、子单 B 退 100 | `refund_amount` 累加 100→200；状态 `PARTIALLY_REFUNDED` → `REFUNDED` |
| 部分退款不置 REFUNDED | 组支付单 `amount=200`，仅退 100 | 状态 `PARTIALLY_REFUNDED` |
| 重复退款幂等 | 支付单已 `REFUNDED`，再次执行 | 定位不到可退款支付单 → 抛业务异常，`refund_amount` 不二次增加 |
| 渠道匹配 | 组支付单 `channel=ALIPAY` | 网关 `refund(payNo, amount, refundNo, reason)` 用组支付单 `payNo` |

验证顺序：新测试先红（旧代码）→ 改码后绿；再跑全量 `mvn test`。

---

## 4. P1 设计

### P1-1 合单券释放（组感知）

改动点：`CouponServiceImpl.releaseByOrderNo(String orderNo)`

```
1. 查 order（按 order_no）。
2. 非组子单（groupNo 为空或 == orderNo）：原逻辑 USED→UNUSED 返回。
3. 组子单：
   - 查同 group_no 的全部子单；
   - 若存在 status != 'CANCELLED' 的子单 → 直接 return（整组仍有可用订单，券不释放）；
   - 否则对该组全部子单 orderNo 逐一执行 USED→UNUSED。
```

调用点保持 `doCancel` / `cancelGroup` 原有的逐子单调用（`OrderGroupCancelTest` 的调用次数断言不变；重复调用被幂等 SQL 吸收）。

单测：组内仅 A 取消 → 券保持 USED；A、B 全部取消 → 券 UNUSED（且只被释放一次）。

### P1-2 重复 PENDING 支付单

数据库层（`sql/V20261108__payment_pending_unique.sql`）：

1. 清洗重复 PENDING：同一 `pending_key` 保留 `MAX(id)`，其余置 `FAILED`。
   - `pending_key = group_no IS NULL ? CONCAT('O', order_id) : CONCAT('G', group_no)`（仅 `status='PENDING'`）。
2. 增加生成列 + 唯一索引，幂等（`information_schema` 判存在后再 `PREPARE/EXECUTE`）。

应用层：
- `PaymentServiceImpl.create` / `createForGroup`：`paymentMapper.insert` 捕获 `DuplicateKeyException` → `BizException("请勿重复提交，请刷新后重试")`。
- `PaymentConfirmProcessor.handleOrderCasFailed`：用 `selectList` 查同一订单/组下其它 `SUCCESS` 支付单：
  - 存在其它 SUCCESS → 本笔不补记成功，注册事务提交后调用 `orderService.refundDuplicatePayment(payNo, "重复支付自动退款")`，并抛 `BizException("检测到重复支付，本笔将原路退回")`；
  - 不存在 → 保持原「补记 SUCCESS」逻辑（兼容支付成功但订单已被并发置 PAID 的正常场景）。
- 新增 `OrderService.refundDuplicatePayment`（实现委托 `RefundService`，`REQUIRES_NEW`）：校验存在其它 SUCCESS、本单 CAS `PENDING/FAILED→REFUNDING`，ALIPAY 走网关退款，失败告警管理员；最终 `REFUNDED`。

存量重复 SUCCESS 处置：
- 迁移脚本输出重复清单 `SELECT pay_no, order_id/group_no, amount, paid_at`；
- `mock=1` 的重复单置 `REFUNDED` + `refund_amount=amount` + `refund_no=CONCAT('DUPDEDUP', pay_no)`；
- 真实渠道（ALIPAY）不自动改账，脚本生成待人工退款清单，附操作步骤（商户平台按交易号退款）。

单测：同一订单第二次回调（存在其它 SUCCESS）→ 不补记、触发退款、抛业务异常；插入重复 PENDING → `BizException`。

### P1-3 组状态跟随超时取消

- `OrderServiceImpl.systemCancel` 末尾调用新增 `closeGroupIfAllChildrenCancelled(order)`：
  - 非组子单直接返回；
  - `order_group` 状态仍为 `CREATED` 且组内不存在 `status != 'CANCELLED'` 的子单 → `orderStateMachine.closeGroupCreated(group)`。
- 不放入 `doCancel`（避免改变 `cancelGroup` 对 `orderGroupMapper.update` 的调用次数，保住现有测试）。

单测：组内两子单先后超时取消 → 第二次后组 `CLOSED`；只取消一张 → 组仍 `CREATED`。

### P1-4 券不可用口径统一

**决策：统一为 Java 严格抛错（BizException）。**
理由：Mock 静默忽略会让前端「试算显示已用券、实付未减」，用户以为享受了优惠但金额未减，属资金口径失真；严格抛错让不可用原因在提交时立刻可见，且与真实后端一致。

改动：`web-online/lib/domain.js` `computePromotion`：
- 请求的券不存在/不属于当前用户/非 `UNUSED`/已过期/模板 `FAILED` 或不适用/未满门槛 → `throw biz(与 Java 对齐文案)`；
- 保持 Java 文案逐条对齐（不存在、已使用、已过期、已失效、不适用、未满门槛）。
- 同步检查 mock 上层是否有静默 catch；如仅展示层 catch，则改为提示用户。

验证：node 脚本对比 Java 与 Mock 对 6 类不可用券的返回（抛错类型/文案一致）。

### P1-5 时间边界统一为 `[start, end)`

- `SeckillServiceImpl` L215、L383：`now.isAfter(endTime)` → `!now.isBefore(endTime)`（`now == endTime` 拒绝）。
- `CouponServiceImpl` L245：`now.isAfter(tpl.getEndTime())` → `!now.isBefore(tpl.getEndTime())`。
- 开始时间保持 `now.isBefore(startTime)`（允许等于开始瞬间）。
- 文档：在上述方法 Javadoc 注明「活动区间为半开区间 [start, end)」，并在交付说明中写明。

单测：`endTime == now` 时秒杀下单/领券被拒；`endTime == now + 1s` 放行。

---

## 5. 迁移与脚本

目录：`backend/sql/`（若已有约定目录则沿用）。

| 脚本 | 内容 | 幂等手段 |
|---|---|---|
| `V20261108__payment_pending_unique.sql` | 清洗重复 PENDING、生成列 `pending_key`、唯一索引 `uk_payment_pending` | `information_schema.COLUMNS/STATISTICS` 判断后 `PREPARE` 执行；清洗语句可重复执行 |
| `V20261108__payment_dup_success_report.sql` | 重复 SUCCESS 清单 + mock 渠道自动冲正 + 真实渠道人工清单 | `NOT EXISTS` 防重复插入/重复冲正 |

执行记录与结果留存到 `D:\biyesheji\fresh-ecommerce\docs\spec\fund-group-consistency\evidence\`。

---

## 6. 逐条实测对照方案（修复前 → 修复后）

每条统一四步：造数（SQL/测试夹具）→ 执行（服务单测或 SQL 过程）→ 观察（表字段/返回值）→ 清理（删除造数）。

| 编号 | 造数 | 执行 | 期望（后） | 清理 |
|---|---|---|---|---|
| P0 | 组 G1 两子单 A/B，组支付单 200 挂 A | A 退 100、B 退 100 | A 后 `PARTIALLY_REFUNDED/100`；B 后 `REFUNDED/200`；B 不再报「未找到支付记录」 | 删 G1 相关 order/payment/refund |
| P1-1 | 券绑定最大子单 B，组 A/B | 仅取消 B | 券仍 USED；再取消 A 后 UNUSED | 删券与订单 |
| P1-2 | 同订单并发/连续两次下单支付 | 第二次插入 PENDING | 唯一键拦截 → `BizException`；第二次回调退款不补记 | 删支付单 |
| P1-3 | 组两子单均超时 | 依次 `systemCancel` | 组 `CLOSED` | 删组与子单 |
| P1-4 | 6 类不可用券 | Java / Mock 各跑一次 | 均抛错，文案一致 | 无持久化数据 |
| P1-5 | `endTime = now` | 秒杀下单 / 领券 | 拒绝 | 删活动/模板 |

若本机 MySQL 不可达：以 Mockito 单测 + 可执行 SQL 脚本双证据交付，并在 evidence 中如实标注「DB 未连通，未执行 SQL 级验证」。

---

## 7. 风险与回滚

| 风险 | 处置 |
|---|---|
| `compensableRemaining` 口径改变影响已有赔偿上限测试 | 仅组子单走新口径，非组分支不变；补测试覆盖两条分支 |
| 组支付单共享导致并发退款状态竞争 | 状态更新以「读回累计额」为 CAS 条件，失败交下一笔判定 |
| 唯一索引误伤历史失败单 | 生成列仅对 `status='PENDING'` 生效，`FAILED/SUCCESS/REFUNDED` 为 NULL |
| 券释放组感知影响单店 | 单店分支原样保留 |
| 测试破坏 | 每步改完先跑定向测试，再全量 `mvn test` |

回滚：代码按条 revert；迁移脚本附 `DROP INDEX / DROP COLUMN` 回滚段（默认注释，需人工执行）。

---

## 8. 交付顺序

1. P0 改造 + 单测 → `mvn test` → **立即单独汇报 P0**（含修复前后对照）。
2. P1-1 → P1-5 逐条：改码 → 定向测试 → `mvn test` → 数据对照 → 记录。
3. 汇总：每条修复前后对照表、测试计数、迁移脚本执行记录、未执行项说明。

## 9. 明确不做

- 不发布、不 git commit/push。
- 不改动与本次缺陷无关的业务逻辑。
- 不新增前端页面；仅改 Mock 券校验口径。
