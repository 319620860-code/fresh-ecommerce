# 三端一致性修复任务清单（待批准，未执行）

依据：`spec.md`（同目录）。所有任务默认 **不执行**，等用户逐项批准。
约束：只读诊断阶段不改代码/数据；修复阶段不得发布、不得 git commit/push。

---

## T0 取证补齐（只读，需单独批准重启 Java）

- 目标：恢复 Java 8081 可登录，用同一批 orderNo 打三端接口。
- 前置：停止 44700 旧进程 → 重启（jar 已被替换，当前进程 classloading 已损坏）。
- 验收：
  - `POST /api/auth/login` 返回 200，无 `NoClassDefFoundError`；
  - 对 `FDEMO0001SHIP`、`FDEMO0003REFD`、`FDEMO0010SPEC`、任一 PAID 单，用户/商家/管理三端各取到状态、金额、时间、动作清单；
  - 结果写入对照表，替换现有 DB+代码推断。
- 状态：pending（等待重启批准）

---

## T1 状态文案单一来源（P0-1）

涉及文件：
- 新增 `backend/src/main/java/com/fresh/common/OrderStatusText.java`
- `backend/.../service/impl/OrderServiceImpl.java`（`statusText` 1786-1793）
- `backend/.../service/impl/MerchantConsoleServiceImpl.java`（471-480）
- `backend/.../service/impl/DeliveryCapacityRiskServiceImpl.java`（561-567）
- `backend/.../service/impl/PlatformTicketServiceImpl.java`（68-75）
- `backend/.../service/impl/SlaAlertServiceImpl.java`（474-480）
- `web-online/lib/domain.js`（`D.STATUS_TEXT`）
- `web-online/routes/admin.js`（1024、1071）
- `web-online/routes/insight.js`（472-475）
- `web-online/routes/platform.js`（113）
- `frontend/src/utils/labels.js`、`admin/Interventions.vue`、`admin/CapacityRisks.vue`

改动：
1. Java 增加 `userText()` 与 `opsText()`；用户/商家/容量风险用 `userText`，SLA/工单用 `opsText` 并改下发字段名为 `opsStatusText`。
2. Mock 删除 3 处本地字典，运营语义同样改 `opsStatusText`。
3. 前端优先渲染 `opsStatusText || statusText`，删除裸枚举兜底。

验收：任一订单在三端同一页面族内文案唯一；管理端不再出现两种文案同时指向同一 `status`。
依赖：Q1 决策。
状态：pending

---

## T2 已取消订单时间线（P0-2）

涉及文件：
- `backend/src/main/java/com/fresh/dto/OrderVO.java`（新增 `shippedBeforeCancel`）
- `backend/.../service/impl/OrderServiceImpl.java#toVO`（1727 附近）
- `frontend/src/views/OrderDetail.vue`（311-317）
- `web-online/lib/domain.js#orderVO`
- Mock 前端订单详情模板

改动：`CANCELLED` 时进度条只展示"下单→支付→退款完成"；VO 增加 `shippedBeforeCancel` 供三端判断；DB 字段保留不删。
验收：`FDEMO0003REFD` 三端不再同屏出现"已取消 + 已收货"；历史时间仍可在审计/轨迹中查询。
依赖：Q2 决策。
状态：pending

---

## T3 互斥动作 UI 对齐（P0-3）

涉及文件：
- `frontend/src/views/merchant/Orders.vue`（发货按钮条件）
- `web-online` 商家订单列表模板
- 参考后端 `LogisticsServiceImpl.java:126-129`

改动：商家"发货"按钮加 `refundStatus ∉ {APPLIED, APPROVED}`；用户取消按钮保持现条件；服务端闸门不动。
验收：退款审核中的 PAID 单，三端都不出现可发货按钮；并发点击取消/发货只有一方成功，无重复退款与重复库存回补。
状态：pending

---

## T4 商家取消拣货口径（P1-1）

涉及文件：`backend/.../service/impl/OrderServiceImpl.java#merchantCancel`（1294-1302）
改动：`PAID && shipTime == null && !pickingStarted(order)` 才允许取消；保留现有报错文案。
验收：已拣货 PAID 单商家端 API 拒绝取消，且提示与 UI 一致；Mock 行为不变。
依赖：Q5 决策。
状态：pending

---

## T5 管理端订单视图与强制关单（P1-2）

涉及文件：
- 新增 `backend/.../controller/AdminOrderController.java`（`GET /api/admin/orders`、`GET /api/admin/orders/{orderNo}`）
- 可选 `POST /api/admin/orders/{orderNo}/force-cancel`（复用取消/退款核心 + 强制审计）
- `web-online/routes/admin.js` 同步只读路由
- 前端新增管理端订单页

验收（第一步只读）：管理员可按 orderNo/商家/状态/时间查询全量订单，字段与用户/商家 VO 同口径；普通用户/商家/非管理员访问返回 403。
写操作：单独批准后再做，必须写 `ops_audit` 且副作用与商家取消一致（库存/券/积分/骑手/发票/结算）。
依赖：Q3 决策。
状态：pending

---

## T6 金额口径统一（P1-3、P1-4、P1-5）

涉及文件：
- `backend/.../service/impl/AdminConsoleServiceImpl.java`（314-330）
- `backend/src/main/java/com/fresh/dto/OrderVO.java`（新增 `compensateAmount`、`refundedTotal`）
- `backend/.../service/impl/OrderServiceImpl.java#toVO`
- `web-online/lib/domain.js#orderVO`
- `frontend` 管理端总览/商家结算页、用户/商家订单详情退款区

改动：
1. 管理端并列下发 `grossSales`/`netSales`；`netSales = payAmount − partialRefundAmount − COMP 赔付`。
2. `todayOrders/todaySales` 改按 `payTime`，另设 `todayCreatedOrders` 按 `createdAt`。
3. 三端订单详情下发 `compensateAmount`、`refundedTotal`；赔付行文案"平台赔付 ¥x（不取消订单）"。
验收：同一订单三端"实付/已退/已赔/净额"可对账一致；管理端总览与商家结算的差额有明确字段解释。
依赖：Q4 决策、T5（对账页面）。
状态：pending

---

## T7 回归脚本与验收

- 用 T0 的三端接口取证脚本（只读 GET，`PERSIST=0`）在修复前后各跑一次，输出对照表 diff。
- 断言：
  - 状态文案唯一；
  - `CANCELLED` 无发货/签收展示；
  - 互斥动作不双成功；
  - 金额恒等式成立（实付 = 商品总额 + 运费 − 优惠；已退+已赔 ≤ 实付）；
  - 边界越权全部被拒。
- 状态：pending

---

## 执行顺序建议

T0 → T1 → T2 → T3 → T4 → T6 → T5 → T7

## 批准方式

逐项回复"批准 T1/T2/…"，或指定只做 P0（T1/T2/T3）。未收到批准前不进入任何写操作。

---

## 执行状态（2026-11-08 已批准并执行）

| 任务 | 状态 | 说明 |
|---|---|---|
| T0 | 跳过 | 后端文件被其他会话修改中，未重启/未编译，避免打断；Java 仅静态核验 |
| T1 | 已完成（除管理端页面） | 新增 `OrderStatusText`；用户/商家走 userText；管理端 SLA/工单/运力走 opsText；Mock 统一 `D.OPS_STATUS_TEXT`；`admin/*.vue` 因独占跳过 |
| T2 | 已完成（仅前端） | `OrderDetail.vue` 对 CANCELLED 改渲染 3 节点；VO 标记需改 `OrderServiceImpl`，跳过 |
| T3 | 无需改动 | 商家 UI 的 `refundPending` 已覆盖 APPLIED/APPROVED；后端 `LogisticsServiceImpl` 已有闸门 |
| T4 | 跳过 | `OrderServiceImpl#merchantCancel` 独占 |
| T5 | 跳过 | 管理端页面独占；未新增 API |
| T6 | 部分完成 | 管理端总览毛/净双口径 + payTime 已完成；`compensateAmount` 下发需 `OrderServiceImpl#toVO`，跳过 |
| T7 | 部分完成 | Mock 隔离实跑通过；Java 未构建 |

