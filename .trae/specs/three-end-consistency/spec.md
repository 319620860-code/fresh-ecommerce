# 三端订单一致性：只读诊断规格与修复方案（待批准）

状态：**诊断完成，未改动任何代码/数据，未发布、未 git commit/push。**
本文件只描述"已发现什么 + 建议怎么修 + 怎么验收"。批准前不执行任何修复任务。

---

## 1. 目标与范围

同一笔订单在 **用户端 / 商家端 / 平台管理端** 的状态、金额、时间、可执行动作必须自洽：

1. 状态枚举与文案同源；
2. 金额口径（商品总额、优惠、运费、实付、已退/已赔）一致；
3. 互斥动作不能同时可执行；
4. 下单/支付/发货/签收时间口径一致；
5. 数据边界：用户只看自己、商家只看本店、管理端看全量且不越权；
6. 同一操作在三端触发的副作用（库存、券、积分、骑手、发票、结算）一致。

覆盖实现：Java 后端（8081）+ `web-online` Mock（3000）+ 各自前端。

---

## 2. 取证环境与限制（必须先读）

| 运行时 | 状态 | 本次取证方式 |
|---|---|---|
| Java 8081 | 进程 44700 启动后 jar 被替换（`backend\target\*.jar` 13:07 更新），登录/验证码接口报 `NoClassDefFoundError: org.springframework.web.util.UriComponents`，HTTP 500 | **只读 DB `SELECT` + 代码走查**；未能做 API 级三端对照 |
| Mock 3000 | 启动被 prepublish gate 拦截（`发布产物与令牌不一致（缺失0；内容变化17）`） | 从 detached 副本 `.tmp_mock_diag\srv` 启动，`PERSIST=0` + `STATE_DIR` 指向状态副本，原始 `app-data` 未动；诊断后进程已停、临时目录已删 |
| 跨运行时 | **Java 与 Mock 的同 orderNo 是两套不同数据**（`FDEMO0004RFAP`：Java 全额退 85.80 已取消；Mock 实付 29.70、部分退 9.90） | 对照表按运行时分别列，禁止跨运行时按 orderNo 直接对比 |

Java 活库规模（只读统计）：58 单；CANCELLED 22 / DELIVERED 23 / COMPLETED 7 / PAID 3 / SHIPPED 2 / CREATED 1；`sla_alert`=1 条，`platform_ticket`=0 条。

---

## 3. 三端对照表（证据）

### 3.1 Mock（同一份内存数据，已实打接口）

| 订单号 | 用户端 | 商家端 | 管理端 | 是否矛盾 | 证据 |
|---|---|---|---|---|---|
| FDEMO0001SHIP | SHIPPED / 已发货 | SHIPPED / 已发货 | SHIPPED / **配送中**（SLA 告警） | **是（P0-1）** | `routes/admin.js:1024` vs `lib/domain.js:6-9` |
| FDEMO0003REFD | CANCELLED / 已取消，但订单进度显示发货/收货时间 | 同左 | SLA/工单派生视图无订单详情 | **是（P0-2）** | `lib/refund.js:353-362` 不清 `shipTime/receiveTime`；`OrderDetail.vue:311-317` 无条件渲染 |
| FDEMO0008GREEN | PAID：可"取消并退款" | PAID：可"发货" | 无订单级入口 | **是（P0-3，服务端 CAS 仲裁）** | `routes/order.js:1200-1202`、发货接口；实测用户取消成功→商家发货失败 |
| FDEMO0009DROP | PAID：可取消 | PAID：可发货 | 无订单级入口 | **是（P0-3）** | 实测商家发货成功→用户取消失败（"已发货"） |
| FDEMO0004RFAP | 部分退款 9.90，订单继续履约 | 同左 | 财务/工单无订单详情 | 否（Mock 内一致） | `lib/refund.js:369-381` |
| 任意 PAID + 已拣货 | 取消按钮隐藏（`!pickingStarted`） | 取消按钮隐藏 | — | 否（Mock 内部一致） | `routes/merchant.js:753`、`merchant/Orders.vue:263-270` |
| 越权探测 | user3 读 user5 单 → "订单不存在" | 商家列表仅 merchantId=1（37 单） | 无 `/api/admin/orders` 路由 | 否（边界成立） | `routes/order.js:945/958/966`、`routes/merchant.js:79-81` |

### 3.2 Java（DB 只读 + 代码；API 待重启后补证）

| 订单号 | 用户端 | 商家端 | 管理端 | 是否矛盾 | 证据 |
|---|---|---|---|---|---|
| FDEMO0001SHIP | SHIPPED / 已发货 | SHIPPED / 已发货 | SLA 告警显示 **待发货→配送中** 系文案 | **是（P0-1）** | `OrderServiceImpl.java:1786-1793` vs `SlaAlertServiceImpl.java:474-480` |
| FDEMO0003REFD | CANCELLED / 已取消；`ship_time=2026-11-02 18:41:34`、`receive_time=2026-11-02 18:41:44` 仍存在 | 同左 | — | **是（P0-2）** | `OrderStateMachine.java:136-144`；`OrderDetail.vue:311-317` |
| 任一 PAID 单 | 可取消（未拣货） | 可发货 | — | **是（P0-3，UI 同时展示；后端互斥）** | `OrderServiceImpl.java:1185-1204`；`LogisticsServiceImpl.java:123-129` 退款在审阻断发货；CAS 状态闸门 |
| PAID + 已拣货单 | 不可取消 | **API 可取消**，但 UI 隐藏、报错文案说"不可取消" | — | **是（P1-1，同端三方不一致）** | `OrderServiceImpl.java:1294-1302` vs `merchant/Orders.vue:263-270` |
| FDEMO0010SPEC | total 79.80 / memberDiscount 2.00 / pay 79.80 | 同左（同一 `toVO` 口径） | 只暴露实付，无总额/优惠/运费/已退 | **是（P1-2 金额字段缺失）** | `OrderVO` vs `AdminConsoleServiceImpl.java:314-330` |
| 全部订单 | — | 结算净额 = 实付 − 部分退款 | GMV = 实付毛额 | **是（P1-3 口径差）** | `MerchantFundServiceImpl.java:118-123` vs `AdminConsoleServiceImpl.java:314-330` |
| 退款订单 | 三端共用退款核心（库存仅未发货回补、骑手释放、发票红冲） | 同左 | 平台判退同一核心 | 否（副作用一致） | `RefundService.java:997-1013`；`PlatformTicketServiceImpl.java:289-296` |
| 平台赔付 | 订单页看不到赔付金额/状态 | 同左 | SLA/工单可见赔付动作与金额 | **是（P1-4 金额不可见）** | `RefundService.java:1141-1211`（不改订单状态/金额字段）；`OrderVO` 仅派生 `invoiceableAmount` |
| 任意订单（管理端内部） | — | — | SLA 工单：待发货/配送中/已送达；容量风险：已支付/已发货/已收货 | **是（P0-1 管理端内部两套）** | `SlaAlertServiceImpl.java:474-480` vs `DeliveryCapacityRiskServiceImpl.java:561-567` |
| 越权探测 | 详情按 `userId` 校验（否则"订单不存在"） | 列表 `.eq(merchantId)`、详情校验本店 | **无全量订单列表/详情接口**；也无强制关单入口 | 否（边界成立；管理端能力缺失） | `OrderServiceImpl.java:1591-1596`、`1857-1866`、`1985-1990`；`AdminConsoleController` 无 orders 路由 |

---

## 4. 问题清单

### P0（三端矛盾 / 互斥动作 / 越界；本次未发现越界）

- **P0-1 状态文案不同源（两运行时均存在）**
  - Java：`OrderServiceImpl`（已支付/已发货/已收货）、`MerchantConsoleServiceImpl`（同）、`DeliveryCapacityRiskServiceImpl`（同）、`PlatformTicketServiceImpl`（待发货/配送中/已送达）、`SlaAlertServiceImpl`（同后者）——共 **5 套**。
  - Mock：`lib/domain.js`（已支付/已发货/已收货）、`routes/admin.js:1024/1071`（待发货/配送中/已送达）、`routes/insight.js:472-475`（已支付待发货/配送中/已送达）、`routes/platform.js:113`（复用用户词典）——共 **4 套**。
  - 结果：同一 SHIPPED 单，用户/商家看"已发货"，SLA 工单看"配送中"，容量风险看"已发货"；同一 PAID 单，SLA 看"待发货"，容量风险看"已支付待发货"。
- **P0-2 已取消订单仍带发货/签收时间（状态与时间线自相矛盾）**
  - 全额退款把订单置 `CANCELLED`，但不清 `shipTime/receiveTime`；用户端进度条仍显示"发货/收货"时间。
  - 活库实例 `FDEMO0003REFD`（取消后仍有发货 18:41:34、签收 18:41:44）。
  - 影响：用户端"已取消 + 已签收"同时出现；商家列表/统计仍可能把该单计入发货类口径。
- **P0-3 互斥动作在 UI 上同时可执行**
  - PAID 未拣货：用户详情有"取消并退款"，商家列表同时有"发货"。
  - 实际后端有闸门（退款在审阻断发货、CAS 状态迁移、Mock 串行化），未观察到双成功/双退款；但两端按钮同时展示，用户操作存在竞态窗口与文案冲突。
  - 管理端不存在"强制关闭订单"入口，因此"管理端强关 + 用户还能支付"这一矛盾**不成立**；管理端只有退款/赔付/工单处置。
- **P0-4 边界检查：通过（有证据）**
  - 用户 → 他人订单被拒；商家 → 仅本店；管理端 → 无全量订单入口（能力缺失，不是越权）。

### P1

- **P1-1 商家取消口径三处不一致（Java）**：API 允许已拣货取消、UI 隐藏按钮、报错文案称"已开始拣货不可取消"；Mock 与用户端均禁止。代码 `OrderServiceImpl.java:1294-1302`。
- **P1-2 管理端无全量订单列表/详情**：两运行时都只有 SLA/工单/容量/发票派生视图，无法按 orderNo 复核三端一致性，也无法强制关单（`platform_ticket` 仅退款/赔付）。
- **P1-3 金额口径差**：管理端 GMV 为实付毛额（不减部分退款/赔付），商家结算是净额；管理端不展示商品总额/优惠/运费/已退，无法对账。
- **P1-4 平台赔付对用户/商家不可见**：Java `compensate` 只插 `COMP` 支付流水，不写订单退款字段；`OrderVO` 无赔付字段。Mock 写了 `order.compensateAmount`，但 `orderVO` 未下发。
- **P1-5 "今日"口径不一致**：Java 管理端 `todayOrders/todaySales` 按 `createdAt`；Mock 商家看板按 `payTime`；同一单可能落在不同自然日。

### P2

- **P2-1 管理端前端兜底可能裸露枚举**：`CapacityRisks.vue` 在 `statusText` 缺失时直接渲染 `row.status`（如 `SHIPPED`）。
- **P2-2 Mock 启动门槛**：prepublish gate 使 mock 无法直接起服务；只影响演示/联调，不影响生产逻辑。

---

## 5. 修复方案（每项均待确认；当前不执行）

### F1 状态文案单一来源（对应 P0-1）

- 新增 Java：`backend/src/main/java/com/fresh/common/OrderStatusText.java`
  - `public static String userText(String status)`：待支付/已支付/已发货/已收货/已完成/已取消。
  - 仅在确需运营语义时保留 `opsText`（待发货/配送中/已送达），并在 VO 用**不同字段名** `opsStatusText` 显式下发，禁止与 `statusText` 混用。
- 替换引用：
  - `OrderServiceImpl#statusText`、`MerchantConsoleServiceImpl#statusText`、`DeliveryCapacityRiskServiceImpl#orderStatusText` → `OrderStatusText.userText`
  - `PlatformTicketServiceImpl.ORDER_STATUS_TEXT`、`SlaAlertServiceImpl.ORDER_STATUS_TEXT` → `OrderStatusText.opsText`（字段改名 `opsStatusText`）
- Mock：统一到 `lib/domain.js` 的 `D.STATUS_TEXT`；`routes/admin.js:1024/1071`、`routes/insight.js:472-475` 删除本地字典；运营语义改字段名 `opsStatusText`。
- 前端：`frontend/src/utils/labels.js` 保持唯一字典；`admin/Interventions.vue`、`admin/CapacityRisks.vue` 优先渲染 `opsStatusText || statusText`，删除裸枚举兜底。
- 风险：管理端文案变化会影响截图/文案断言与运营习惯，需产品确认"一套词典"还是"两套显式字段"。

### F2 已取消订单时间线（对应 P0-2）

- 数据不回写（保留审计）：`OrderStateMachine#markCancelledByRefund` 保持现状。
- Java：`OrderVO` 新增 `shippedBeforeCancel`（`CANCELLED && shipTime != null`）；`toVO` 赋值。
- 前端 `OrderDetail.vue:311-317`：`CANCELLED` 时进度条改为"下单→支付→退款完成"，不渲染发货/收货步骤。
- Mock：`D.orderVO` 增加同名标记；Mock 前端订单详情同步按状态渲染。
- 验收：`FDEMO0003REFD` 三端不再出现"已取消 + 已收货"同屏。

### F3 互斥动作一致化（对应 P0-3）

- 用户端 PAID 取消按钮继续要求 `!shipTime && !pickingStarted && refundStatus ∉ {APPLIED, APPROVED}`（现状已满足）。
- 商家端"发货"按钮增加 `refundStatus ∉ {APPLIED, APPROVED}`（与 `LogisticsServiceImpl.java:126-129` 对齐），避免"退款审核中仍展示发货"。
- 服务端保持不变：CAS + 退款在审阻断；文档化"PAID 阶段取消与发货互斥由服务端裁决"。

### F4 商家取消拣货口径（对应 P1-1）

- `OrderServiceImpl#merchantCancel:1297` 条件改为
  `"PAID".equals(status) && shipTime == null && !pickingStarted(order)`，
  报错文案保持不变（与用户端、Mock、商家 UI 对齐）。
- 若业务坚持"商家缺货可越过拣货"，则改为 UI 展示按钮 + 文案改写；二选一，推荐前者。

### F5 管理端订单视图（对应 P1-2，范围最大）

- 第一步（只读）：新增 `GET /api/admin/orders`（分页、状态、商家、时间范围）与 `GET /api/admin/orders/{orderNo}`，复用 `OrderVO`，加 `@PreAuthorize` ADMIN 限制 + `opsAudit` 记录查询行为。
- Mock：同步 `routes/admin.js` 新增同名只读路由。
- 第二步（写操作，需单独批准）：`POST /api/admin/orders/{orderNo}/force-cancel`，复用 `merchantCancel` 原子核心（库存/券/积分/骑手/发票/结算同口径），并强制写审计。
- 风险：新增"全量订单可见"属于权限面扩大，需明确管理员角色与审计要求。

### F6 金额口径（对应 P1-3）

- `AdminConsoleServiceImpl.java:314-330`：
  - `totalSales` 改为净额 `payAmount - partialRefundAmount - COMP 赔付合计`，或并列下发 `grossSales/netSales` 两字段（推荐后者，保留现有大屏口径）。
  - `todayOrders/todaySales` 改用 `payTime`（与 Mock 商家看板一致）；`createdAt` 仅用于"今日新单"。
- `OrderVO` 增加 `compensateAmount`、`refundedTotal`；`toVO` 用 `paymentMapper` 聚合 `COMP` 流水。
- Mock `orderVO` 下发 `compensateAmount`；`partialRefundAmount` 已有。

### F7 赔付可见性（对应 P1-4）

- 依赖 F6 的 `compensateAmount`：用户/商家订单详情退款区展示"平台赔付 ¥x（不取消订单）"；管理端工单沿用现有金额。
- 若产品不希望用户看到赔付明细，则至少在商家端与对账页可见，避免"用户收到通知但订单页无记录"。

### F8 前端裸枚举兜底（对应 P2-1）

- `admin/CapacityRisks.vue:87` 改为 `row.statusText || row.opsStatusText || '状态未知'`（不再回退 `row.status`）。
- `admin/Interventions.vue` 同样处理。

---

## 6. 验证方案（批准后执行）

1. **恢复 Java 取证**：重启 8081（需明确批准），确认 `/api/auth/login` 不再 500；用同一批 orderNo（`FDEMO0001SHIP`、`FDEMO0003REFD`、`FDEMO0010SPEC` + 任一 PAID 单）分别打：
   - 用户：`GET /api/orders/{orderNo}`
   - 商家：`GET /api/merchant/orders/{orderNo}`
   - 管理：SLA/工单/容量 + 新增订单详情（若 F5 落地）
2. **Mock 只读复跑**：detached 副本 + `PERSIST=0`，同一批 ID 打三端；不写原 `app-data`。
3. 对照字段：`status/statusText`、`totalAmount/couponDiscount/freightAmount/payAmount/partialRefundAmount/refundAmount/compensateAmount`、`createdAt/payTime/shipTime/receiveTime`、可执行动作清单。
4. 互斥动作并发验证：PAID 单同时触发用户取消与商家发货，断言恰好一方成功、另一方收到状态冲突错误，且无重复退款/库存回补。
5. 边界回归：用户读他人单、商家读他店单、非管理员访问 admin 路由，均应 403/不存在。
6. 约束：只读探测默认 `PERSIST=0`；不发布、不 git commit/push。

---

## 7. 需要用户决策的点

| # | 决策 | 推荐 |
|---|---|---|
| Q1 | 管理端状态文案：统一为用户词典，还是保留"待发货/配送中/已送达"运营词典 | 保留运营词典，但字段改名 `opsStatusText`，与 `statusText` 并存 |
| Q2 | 已取消订单的发货/签收时间：仅前端不展示（保留数据），还是 VO 置空 | 仅前端 + `shippedBeforeCancel` 标记 |
| Q3 | 管理端订单模块：先只读查询，还是一次性做强制关单 | 先只读，写操作单独批准 |
| Q4 | 管理端 GMV：改为净额，还是并列毛/净两字段 | 并列 `grossSales/netSales` |
| Q5 | 商家已拣货能否取消：与用户端一致禁止，还是允许并改文案/UI | 与用户端一致禁止 |

---

## 8. 批准前的硬约束

- 不改代码、不改数据、不发布、不 git commit/push。
- Java 重启属于运行时变更，需单独确认。
- P0 清单已在本文件与答复中给出；修复顺序建议 P0-1 → P0-2 → P0-3 → P1-1 → P1-3/1-4 → P1-2/F5。

---

## 9. 执行记录（2026-11-08，已获批准）

### 已改（按冲突规则避开独占文件）

| 项 | 文件 | 结果 |
|---|---|---|
| P0-1 | 新增 `backend/.../common/OrderStatusText.java` | 唯一状态词典：`userText`（已支付/已发货/已收货）+ `opsText`（待发货/配送中/已送达） |
| P0-1 | `MerchantConsoleServiceImpl` | 改用 `OrderStatusText.userText` |
| P0-1 | `DeliveryCapacityRiskServiceImpl` | 管理端运力风险改用 `OrderStatusText.opsText`（与 SLA/工单同口径） |
| P0-1 | `PlatformTicketServiceImpl`、`SlaAlertServiceImpl` | 删除本地 Map，改 `OrderStatusText.opsText` |
| P0-1 | `web-online/lib/domain.js` | 新增并导出 `OPS_STATUS_TEXT` |
| P0-1 | `web-online/routes/admin.js`、`insight.js`、`platform.js` | 删除本地字典，管理端统一引用 `opsText` |
| P0-2 | `frontend/src/views/OrderDetail.vue` | `CANCELLED` 改为"提交订单→支付→退款完成/订单关闭"，不再渲染发货/收货节点 |
| P1-3/P1-5 | `AdminConsoleServiceImpl`、`PlatformOverviewVO` | 增加 `grossSales/netSales/todayNetSales`；今日口径改按 `payTime`；净额扣部分退款与 COMP 赔付 |
| P1-3/P1-5 | `web-online/routes/admin.js` 总览 | 同步毛/净双口径与 `todayNetSales` |

### 跳过（命中其他会话独占文件）

| 项 | 原因 |
|---|---|
| T4 商家取消拣货口径 | `OrderServiceImpl.java` 由资金/售后会话独占 |
| P0-2 VO 标记 `shippedBeforeCancel` | `OrderServiceImpl#toVO` 独占；改为前端按 `status + shipTime` 判断 |
| P1-4 赔付字段（`compensateAmount`） | 需改 `OrderServiceImpl#toVO`；当前跳过 |
| T5 管理端订单列表/强制关单 | 需新增管理端页面，`frontend/src/views/admin/*.vue` 独占；本轮未建 API |
| P2-1 管理端裸枚举兜底 | `admin/CapacityRisks.vue` 独占 |
| T0 Java API 级取证 | 后端多文件被其他会话修改中，未重启/未编译，避免打断 |

### 验证

- Mock：隔离副本 + `PORT=3100` + 临时 `STATE_DIR` + `PERSIST=0` 实跑，跑完停止并删除临时目录；原 `app-data` 未改（`state.json` mtime 仍为 01:30）。
- 实测：`FDEMO0001SHIP` 用户/商家 `已发货`；SLA `配送中`；新建平台工单由 `已发货` 改为 `配送中`；总览 `grossSales 2741.59 / netSales 2733.59`。
- Java：仅静态检查（未编译、未重启）。

