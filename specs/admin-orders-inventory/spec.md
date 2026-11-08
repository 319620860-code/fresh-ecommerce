# 平台管理端：订单管理 + 库存总览（Spec）

## 1. 背景与目标

平台管理端已补「商品管理」页（`/admin/products`），订单与库存仍是硬缺口。本 Spec 覆盖用户已批准的 4 个后端接口与两个页面：

- **第一阶段（本次交付并验收）**：订单管理 `/admin/orders`
  - `GET /api/admin/orders` 全平台订单分页
  - `GET /api/admin/orders/{orderNo}` 订单详情（脱敏）
  - `POST /api/admin/orders/{orderNo}/reveal-receiver` 查看收货人明文（写 `ops_audit_log`）
- **第二阶段（订单页验收通过后）**：库存总览 `/admin/inventory`
  - `GET /api/admin/inventory` 商品级库存聚合
  - `GET /api/admin/inventory/{productId}` 批次明细 + 库存流水

约束（用户原话）：

- 不改已有路径与入参结构，不引新 UI 库，不 commit；
- 后端重新打包重启后随机 JWT 密钥会让登录态失效，需重新登录再验；
- 第一阶段完成即汇报（列表出数、筛选生效、详情能打开、脱敏与揭示都通、菜单已挂），用户确认后再做库存总览。

## 2. 前端/后端现状（已核实）

| 能力 | 现状 |
| --- | --- |
| 消费者订单接口 | `OrderController` `/api/orders`，按当前用户隔离，不能给管理员用 |
| 商家订单接口 | `/api/merchant/orders`，`OrderServiceImpl.pageByMerchant` / `merchantDetail` 已实现「VO 装配 + items + PrivacyMask 脱敏」 |
| 商家揭示收货人 | `MerchantConsoleServiceImpl.revealReceiver`，写 `PrivacyAuditLog`（scene=`MERCHANT_ORDER`），返回明文 4 字段 |
| 平台操作审计 | `OpsAuditService.record(scene,target,operatorId,before,after,reason,detail)` → `ops_audit_log` |
| 脱敏工具 | `com.fresh.common.PrivacyMask.maskName/maskPhone/maskAddress`；Mock 侧 `U.maskName/maskPhone/maskAddress` 同口径 |
| 售后台单装配 | `AfterSaleService.ticketsOfOrder(orderId)`；商家详情在 `MerchantConsoleServiceImpl.orderDetail` 里填充 |
| 管理端订单/库存接口 | **不存在** |
| 前端菜单 | `AdminLayout.vue` 的 `MENU`：「订单与售后」组现有 `售后工单 / 发票与资金`；「库存」组现有 `库存预警` |
| Mock 路由 | `web-preview/routes/insight.js` 已有 admin 商品分页/上下架/审计日志 mock，可平移新增 |

> 关键判断：商家揭示写的是 `PrivacyAuditLog`，用户要求管理端揭示写 `ops_audit_log`，因此管理端使用**独立的揭示方法**，不复用商家审计表。

## 3. 接口契约（第一阶段）

### 3.1 `GET /api/admin/orders`

- 权限：`ADMIN`（`@RequireRole`）
- Query：`status`、`orderNo`、`merchantId`、`startTime`、`endTime`、`page`（默认 1）、`size`（默认 10）
  - `startTime/endTime` 支持 `yyyy-MM-dd HH:mm:ss` 与 `yyyy-MM-dd`（后者 endTime 补 `23:59:59`）
- 排序：`created_at DESC, id DESC`（默认创建时间倒序）
- 返回：`Result<Page<OrderVO>>`（复用 `OrderVO`）
- 脱敏：`receiverName` / `receiverPhone` / `receiverAddress` 一律为脱敏值；每行带 `items`
- 装配：`toVO` + `fillMerchantNames`（补齐 `merchantName`）

### 3.2 `GET /api/admin/orders/{orderNo}`

- 权限：`ADMIN`
- 返回：`Result<OrderVO>`，同样默认脱敏
- 附加：`items`（含 `discountAmount`/`promoType` 优惠分摊）、`aftersaleTickets`、`aftersalePending`
- 不存在：`BizException("订单不存在")`（404 语义）

### 3.3 `POST /api/admin/orders/{orderNo}/reveal-receiver`

- 权限：`ADMIN`
- Body：`{ "reason": "..." }`，`reason.trim().length >= 2`，否则业务错误「请填写查看明文的业务原因（至少 2 个字）」
- 行为：
  1. 按 `orderNo` 查订单（管理端不限制商家归属）；
  2. 写 `ops_audit_log`：`scene=ADMIN_ORDER_RECEIVER_REVEAL`，`target=order#{orderNo}`，`reason` 前缀 `[查看字段:收货人姓名,收货人电话,收货人地址] ` + 用户原因（截断 200），`detail=orderNo`；`before/after` 只写字段名，不把明文落审计；
  3. 返回明文：`{ orderNo, receiverName, receiverPhone, receiverAddress, revealedAt }`
- 不存在：业务错误「订单不存在」

## 4. 后端改动清单（第一阶段）

1. `backend/src/main/java/com/fresh/service/OrderService.java`
   - 新增 `Page<OrderVO> adminPage(String status, String orderNo, Long merchantId, LocalDateTime startTime, LocalDateTime endTime, long page, long size);`
   - 新增 `OrderVO adminDetail(String orderNo);`
   - 新增 `java.util.Map<String,Object> adminRevealReceiver(Long operatorId, String orderNo, String reason);`
2. `backend/src/main/java/com/fresh/service/impl/OrderServiceImpl.java`
   - 注入 `@Autowired private com.fresh.service.OpsAuditService opsAuditService;`（无循环依赖：其实现只依赖 mapper）
   - `adminPage`：仿 `pageByMerchant`，去掉 `merchantId` 限定，增加 `merchantId/startTime/endTime` 过滤；`orderByDesc(createdAt).orderByDesc(id)`；批量 items；`toVO` → `PrivacyMask` → `fillMerchantNames`
   - `adminDetail`：按 `orderNo` 查（`limit 1`）→ `toVO` → 脱敏 → `items`（`toItemVO`）→ `fillMerchantNames`
   - `adminRevealReceiver`：校验 reason → 查单 → `opsAuditService.record(...)` → 返回明文 Map
3. 新建 `backend/src/main/java/com/fresh/controller/AdminOrderController.java`
   - `@RestController @RequestMapping("/api/admin/orders") @RequireRole(value="ADMIN", ...)`
   - 三个端点；详情端点注入 `AfterSaleService` 填充 `aftersaleTickets` / `aftersalePending`
   - 时间参数用 `String` 解析，兼容两种格式；解析失败抛业务错误

## 5. 前端改动清单（第一阶段）

1. `frontend/src/api/admin.js`
   ```js
   export function adminOrderPage(params) { return request.get('/admin/orders', { params }) }
   export function adminOrderDetail(orderNo) { return request.get(`/admin/orders/${orderNo}`) }
   export function adminRevealOrderReceiver(orderNo, reason) {
     return request.post(`/admin/orders/${orderNo}/reveal-receiver`, { reason })
   }
   ```
2. 新建 `frontend/src/views/admin/Orders.vue`
   - 筛选：订单号、状态（待支付/已支付/已发货/已收货/已完成/已取消）、商家（复用 `adminMerchants`）、下单时间范围（`el-date-picker type="datetimerange"`，`value-format="YYYY-MM-DD HH:mm:ss"`）
   - 列表列：订单号、商家、状态（`el-tag`）、类型、实付金额、收货人（脱敏）、联系电话（脱敏）、收货地址（脱敏）、下单时间、操作（详情）
   - 分页：`el-pagination` 10/20/50，服务端分页
   - 详情抽屉 `el-drawer`：
     - 基本信息：订单号、状态、商家、类型、下单/支付/发货/收货时间、备注
     - 收货信息：脱敏三字段 + 「查看收货人明文」按钮
     - 商品行表格：图片、名称、规格、单价、数量、小计、优惠分摊（`discountAmount`）
     - 金额明细：商品总额、运费、优惠券、会员优惠、积分抵扣、实付
     - 支付信息：支付时间、退款状态/退款金额
     - 物流轨迹：根据 `payTime → shipTime → receiveTime` 生成 `el-timeline`；显示渠道/运单号/骑手
     - 售后记录：`aftersaleTickets` 表格（工单号/类型/状态/金额/时间），空则「暂无售后记录」
   - 揭示交互：`ElMessageBox.prompt` 填写原因（至少 2 字）→ 调接口 → 抽屉内展示明文 + 「已写入操作审计」提示
   - 导出：按当前筛选条件分页拉取（size=200，最多 50 页），前端生成 CSV（BOM），列含脱敏收货信息
   - 空态/错误态分离：`el-table #empty` 显示「暂无订单数据 / 没有符合筛选条件的订单」；接口失败显示 `el-alert` + 「重新加载」，不显示空态
3. `frontend/src/router/index.js`：`/admin` children 增加 `{ path: 'orders', name: 'AdminOrders', component: () => import('@/views/admin/Orders.vue'), meta: { role: 'ADMIN', title: '订单管理' } }`
4. `frontend/src/layouts/AdminLayout.vue`：`g-order` 的 `children` 首位插入 `{ path: '/admin/orders', label: '订单管理' }`

## 6. Mock 改动清单（第一阶段）

`web-preview/routes/insight.js` 新增（`ctx.requireRole('ADMIN')`）：

- `GET /api/admin/orders`：`db.state.orders` 过滤 `status/orderNo/merchantId` 与时间范围，`createdAt` 倒序；`D.orderVO(o)` → `U.maskName/maskPhone/maskAddress` → `U.page`
- `GET /api/admin/orders/:orderNo`：同上，附 `aftersaleTickets`（复用商家 mock 的映射）与 `aftersalePending`
- `POST /api/admin/orders/:orderNo/reveal-receiver`：原因 ≥2 字；写 `st.opsAuditLogs`（scene=`ADMIN_ORDER_RECEIVER_REVEAL`，reason 前缀一致，`before/after` 仅字段名）；返回明文 + `revealedAt`
- 顶部补充 `const D = require('../lib/domain');`

## 7. 第二阶段（库存总览，待订单页验收后执行）

后端：

- `OrderService` 之外新增 `AdminInventoryController` + `InventoryAdminService`
  - `GET /api/admin/inventory`：商品级聚合（`stock`、可售批次合计、临期批次数 D-3、`outOfStock`、`lowStock`），`lowOnly=true` 过滤；参数 `keyword/merchantId/categoryId/lowOnly/page/size`
  - `GET /api/admin/inventory/{productId}`：批次明细（批次号、采购单价、入库时间、到期日、可用量、已售量、状态：可售/已过期/已报废）+ 库存流水；复用 `BatchStockService` / `StockLogService`，仅去掉商家归属限制
- Mock 同路径实现；前端 `/admin/inventory` 页面 + 「库存」组菜单插入「库存总览」

（本阶段不写入本次实现任务，验收订单页后再生成对应 tasks。）

## 8. 验收标准（第一阶段）

1. `GET /api/admin/orders` 返回 `total > 0`，默认按创建时间倒序；`status` / `orderNo` / `merchantId` / 时间范围筛选均生效；越界页返回空 records。
2. 列表与详情 `receiverName/receiverPhone/receiverAddress` 均为脱敏值。
3. 详情返回 `items`、`aftersaleTickets`；抽屉能打开且各分区有数据或明确空态。
4. 揭示接口：原因 <2 字被拒；合法原因返回明文，且 `GET /api/admin/ops-audit-logs?scene=ADMIN_ORDER_RECEIVER_REVEAL` 可查到记录。
5. `/admin/orders` 菜单位于「订单与售后」组首位且可进入。
6. 前端 `npm run build` 成功；无新 UI 依赖；未改已有路径/入参。
7. Mock 模式下同路径行为一致（脱敏 + 揭示写审计）。
