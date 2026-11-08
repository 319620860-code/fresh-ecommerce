# 商家端收货人信息脱敏对齐 Spec

## 1. 目标

把 Java 商家端订单相关接口的收货人字段默认输出改为脱敏值，与 Mock `web-online` 完全同口径；补齐同路径揭示接口并强制审计；收敛导出/看板/告警等仍在吐明文的第三处。只改代码，不发布、不提交、不升 `SEED_VERSION`、不清运行期数据。

## 2. 已确认现状（文件 + 行号）

| 位置 | 现状 | 结论 |
|---|---|---|
| `backend/.../common/PrivacyMask.java` | `maskName/maskPhone/maskAddress` 已存在，规则与 Mock `lib/util.js` 一致 | 直接复用 |
| `backend/.../service/impl/OrderServiceImpl.java` `pageByMerchant` 1874-1878 | `toVO(o)` 后直接返回明文 | 商家列表需脱敏 |
| 同文件 `merchantDetail` 1983 | `toVO(order)` 后直接返回明文 | 商家详情需脱敏（redispatch/fallback 复用此方法） |
| 同文件 `csvRow` 1948-1957 | 导出 CSV 写 `order.getReceiverName()/getReceiverPhone()` 明文 | 导出需脱敏 |
| `backend/.../service/impl/MerchantConsoleServiceImpl.java` `dropshipOrders` 444-445 | 直发看板写明文姓名/电话 | 需脱敏 |
| `backend/.../service/impl/SlaAlertServiceImpl.java` `toVO` 460-465 | 商家 SLA 告警写明文姓名/电话；`list()` 同时被管理端复用 | 商家侧需脱敏；管理端一并收敛为脱敏 |
| `backend/.../service/impl/PlatformTicketServiceImpl.java` 504 | 平台工单详情返回明文 `receiverName`（电话已脱敏） | 与 Mock `platform.js:115` 对齐，姓名脱敏 |
| `web-online/routes/merchant.js` 399 | 直发看板明文姓名/电话 | 与 Java 同步脱敏 |
| 同文件 553-554 | 导出 CSV 明文姓名/电话 | 与 Java 同步脱敏 |
| 同文件 1140 | 商家 SLA 告警明文姓名/电话 | 与 Java 同步脱敏 |
| 同文件 593-620 | 已有 `POST /api/merchant/orders/:orderNo/reveal-receiver`，reason ≥ 2 字，写 `MERCHANT_ORDER` 审计 | Java 按此语义补齐 |
| `backend/.../service/impl/PrivacyAuditServiceImpl.java` `unmask` ORDER 分支 | 只按 orderNo 查，未校验商家归属 | 不复用该入口，新增商家专用方法避免跨店越权 |

不改动：`RefundService.java`、`lib/refund.js`、`lib/cardkey.js`、`user.js`、所有券相关路由；`OrderServiceImpl.toVO()` 本身（消费者本人订单仍需明文）；骑手配送接口（配送履约需要明文地址，属业务必需）。

## 3. 设计决策

### 3.1 脱敏边界

只在“商家端出口”覆盖字段值，不修改共享的 `toVO()`：

- `OrderServiceImpl.pageByMerchant`：`toVO` 后覆盖 `receiverName/receiverPhone/receiverAddress`。
- `OrderServiceImpl.merchantDetail`：同上，覆盖三个字段。
- `OrderServiceImpl.csvRow`：姓名/电话改用 `PrivacyMask`。
- `MerchantConsoleServiceImpl.dropshipOrders`：姓名/电话改用 `PrivacyMask`。
- `SlaAlertServiceImpl.toVO`：姓名/电话改用 `PrivacyMask`。
- `PlatformTicketServiceImpl` 工单详情：`receiverName` 改用 `PrivacyMask.maskName`。

脱敏规则严格复用 `PrivacyMask`，不自写第二套；掩码字符数与 Mock 一致（`张*`/`张**`、`138****1234`、`四川省成都市武侯区***`）。

### 3.2 Java 揭示接口

- 路径与方法：`POST /api/merchant/orders/{orderNo}/reveal-receiver`
- 权限：`MerchantConsoleController` 类级 `@RequireRole("MERCHANT")`，非商家 403。
- 归属：按 `orderNo + merchantId` 查询，非本店订单一律返回 `订单不存在`（不泄露是否存在）。
- 请求体：`{ "reason": "..." }`；`reason.trim().length() < 2` 返回 `请填写查看明文的业务原因（至少 2 个字）`，与 Mock 文案一致。
- 审计：新增一行 `privacy_audit_log`：
  - `scene = MERCHANT_ORDER`
  - `target = order#<orderNo>`
  - `reason = [查看字段:收货人姓名,收货人电话,收货地址] <用户原因截断 200 字>`（在不改表结构的前提下记录“哪个字段”）
  - `operatorId = 当前登录 userId`
  - `operatorName = nickname，缺省 username，再缺省 商家`
  - `createdAt = now`
- 响应（与 Mock 字段同名同义）：
  ```json
  {
    "orderNo": "...",
    "receiverName": "明文",
    "receiverPhone": "明文",
    "receiverAddress": "明文",
    "auditId": 123,
    "operatorName": "鲜达水果店",
    "createdAt": "2026-11-08 12:34:56"
  }
  ```
  `createdAt` 用 `yyyy-MM-dd HH:mm:ss` 字符串，与 Mock `U.fmt` 一致。

### 3.3 接口与实现落点

- `MerchantConsoleService` 新增：
  ```java
  java.util.Map<String, Object> revealReceiver(Long userId, String orderNo, String reason);
  ```
- `MerchantConsoleServiceImpl` 新增实现，注入 `PrivacyAuditLogMapper`、`UserMapper`；`@Transactional`。
- `MerchantConsoleController` 新增 POST 方法，请求体用 `Map<String,Object>`，不新增 DTO。
- 不新增数据库列、不改表结构；`PrivacyAuditLog` 现有字段足够。

### 3.4 第三处收敛清单

| 端 | 位置 | 改法 |
|---|---|---|
| Java | 商家订单导出 CSV | `csvRow` 姓名/电话套 `PrivacyMask` |
| Java | 直发履约看板 | `dropshipOrders` 姓名/电话套 `PrivacyMask` |
| Java | 商家 SLA 告警 | `SlaAlertServiceImpl.toVO` 姓名/电话套 `PrivacyMask` |
| Java | 平台工单详情 | `receiverName` 套 `PrivacyMask.maskName` |
| Mock | 直发履约看板 | `receiverName/receiverPhone` 换 `U.maskName/U.maskPhone` |
| Mock | 导出 CSV | 同上 |
| Mock | 商家 SLA 告警 | 同上（空值保持 `null`） |

站内信/通知模板检索未发现直接拼接收货人姓名/电话，不需要改。骑手上报页 `DeliveryReportController` 已对姓名收窄、地址为配送必需，保持不变并记录为“业务必需明文”。

## 4. 约束核对

- 不改变已有接口默认返回结构：仅替换字段值，不增删字段。
- 不升 `SEED_VERSION`，不清运行期数据，不发布，不 `git commit/push`。
- 不动退款、卡密、用户与券相关文件/路由。
- 验证使用隔离进程：Java 另起 `SERVER_PORT=8099`；Mock 另起 `PORT=3100 STATE_FILE=<临时副本>`，避免影响 3000 运行实例与共享状态。

## 5. 验证方案

1. `cd backend && mvn -q -DskipTests compile` 通过。
2. 隔离启动 Java（8099）与 Mock（3100，临时 state 副本）。
3. 用 `shop/123456` 登录两端，对比：
   - `GET /api/merchant/orders`：姓名/电话/地址掩码逐字符一致；
   - `GET /api/merchant/orders/{orderNo}`：同上；
   - `GET /api/merchant/fulfillment/dropship-orders`：姓名/电话掩码一致；
   - `GET /api/merchant/orders/export`：CSV 收货人/电话列掩码一致；
   - `GET /api/merchant/sla-alerts`：姓名/电话掩码一致。
4. 揭示接口：正常商家返回明文且 `privacy_audit_logs` 新增 `MERCHANT_ORDER` 行；reason 1 字返回业务错误；`user` 角色 401/403；跨店 orderNo 返回 `订单不存在`。
5. 清理：删除本次验证产生的审计行（`reason` 前缀 `[查看字段:` 且 operator 为测试商家），不删除业务数据；关闭隔离进程；删除临时 state 副本。

## 6. 回滚

改动均为字段赋值与方法新增，回滚即撤销对应文件修改；不涉及 DDL/数据迁移。
