# 任务清单：平台管理端订单管理（第一阶段）

> 依据：`specs/admin-orders-inventory/spec.md`。库存总览（第二阶段）在订单页验收通过后再排任务。

## T1 后端：OrderService 接口扩展
- [ ] `OrderService.java` 增加 `adminPage(...)`、`adminDetail(orderNo)`、`adminRevealReceiver(operatorId, orderNo, reason)`
- 文件：`backend/src/main/java/com/fresh/service/OrderService.java`

## T2 后端：AdminOrderController
- [ ] 新建 `backend/src/main/java/com/fresh/controller/AdminOrderController.java`
- 端点：
  - `GET /api/admin/orders` → `adminPage`
  - `GET /api/admin/orders/{orderNo}` → `adminDetail` + `AfterSaleService.ticketsOfOrder` 填充 `aftersaleTickets/aftersalePending`
  - `POST /api/admin/orders/{orderNo}/reveal-receiver` → `adminRevealReceiver`
- 时间参数 `startTime/endTime` 兼容 `yyyy-MM-dd HH:mm:ss` 与 `yyyy-MM-dd`

## T3 后端：OrderServiceImpl 实现
- [ ] 注入 `OpsAuditService`
- [ ] `adminPage`：全平台分页（status/orderNo/merchantId/startTime/endTime），`created_at desc, id desc`，items 批量装配，`PrivacyMask` 脱敏，`fillMerchantNames`
- [ ] `adminDetail`：按 orderNo 查（无商家归属限制），脱敏 + items + `fillMerchantNames`
- [ ] `adminRevealReceiver`：原因 ≥2 字；写 `ops_audit_log`（scene=`ADMIN_ORDER_RECEIVER_REVEAL`，不落明文）；返回明文 + `revealedAt`

## T4 Mock：insight.js 三个端点
- [ ] `GET /api/admin/orders`（脱敏 + 筛选 + 倒序 + `U.page`）
- [ ] `GET /api/admin/orders/:orderNo`（附 `aftersaleTickets/aftersalePending`）
- [ ] `POST /api/admin/orders/:orderNo/reveal-receiver`（写 `st.opsAuditLogs`）

## T5 前端：API 封装
- [ ] `frontend/src/api/admin.js` 增加 `adminOrderPage` / `adminOrderDetail` / `adminRevealOrderReceiver`

## T6 前端：Orders.vue
- [ ] 新建 `frontend/src/views/admin/Orders.vue`
- [ ] 筛选 + 服务端分页 + 脱敏列表 + 导出 CSV
- [ ] 详情抽屉：基本信息 / 收货信息（揭示按钮）/ 商品行与优惠分摊 / 金额明细 / 支付信息 / 物流轨迹 / 售后记录
- [ ] 空态与错误态分离

## T7 路由与菜单
- [ ] `frontend/src/router/index.js` 增加 `/admin/orders`
- [ ] `AdminLayout.vue` 的「订单与售后」组首位插入「订单管理」

## T8 构建与验证
- [ ] `mvn -q -DskipTests package`；停 8081 旧进程 → 带 `DB_PASSWORD=123456` + 随机 `JWT_SECRET` 启动
- [ ] 重新登录 admin 拿 token
- [ ] 接口验证：列表出数 / 排序 / 各筛选 / 越界页 / 详情 / 揭示（含 <2 字拒绝）/ 审计可查
- [ ] 前端 `npm run build` 通过
- [ ] 无头 Chrome 验证：菜单进入、列表出数、筛选、详情抽屉、脱敏、揭示、导出可点
- [ ] Mock 模式同步验证

## 第一阶段交付后
- [ ] 向用户汇报（列表出数、筛选生效、详情能打开、脱敏与揭示都通、菜单已挂），等待确认
- [ ] 用户确认后，再生成「库存总览」第二阶段任务
