# Java 侧补齐「前端已在用但 Java 缺失」接口 — 规格说明

## 1. 目标

在不改动 Node Mock 业务规则、不改动其余约 290 条已一致接口错误语义（HTTP 200 + body code）的前提下，
把前端已经调用、Java 后端缺失的 7 组接口补齐，并修正两条公开白名单漏配。

验收硬指标：

1. 每个接口用真实 HTTP 请求验证，返回结构与 Mock 对齐（字段名、包络、分页字段、枚举+文案双下发）。
2. `mvn test` 全绿（基线 520 个用例，只增不减不红）。
3. 不 commit、不发布。

## 2. 已确认的对齐依据

| 依据 | 位置 |
| --- | --- |
| Mock 运力/价格/隐私实现 | `web-online/routes/insight.js` L492-L1134 |
| Mock 备份导出/导入 | `web-online/routes/system.js` L108-L128 |
| 前端运力 API 定义 | `backend/src/main/resources/static/assets/capacityRisk-BYtE4daS.js` |
| 前端管理端 API 定义 | `backend/src/main/resources/static/assets/admin-BpiNkijN.js` |
| 前端备份调用与降级 | `backend/src/main/resources/static/assets/Dashboard-BTvnd-Rc.js` |

前端实际请求形态（已从构建产物确认）：

- `GET /admin/delivery-capacity/riders?merchantId=`
- `POST /admin/delivery-capacity/risks/{orderNo}/assign-rider`，body `{riderId, force}`
- `POST /admin/delivery-capacity/risks/{orderNo}/contact-merchant`，body `{note}`
- `POST /admin/delivery-capacity/risks/{orderNo}/handle`，body `{remark}`
- `GET /admin/price-logs/warnings`
- `POST /admin/privacy/unmask`，body `{scene,id,reason}`
- `GET /admin/privacy/audit-logs?page=&size=`
- `GET /system/export`、`POST /system/import`（仅备份页，未在业务主链路）

## 3. 总体决策

### 3.1 错误语义

保持 Java 现状：业务失败抛 `BizException` → HTTP 200 + `Result.code=500`；越权 `ForbiddenException` → 200 + code 403；
鉴权仍为 `Authorization: Bearer`。**不新增 HTTP 4xx/5xx 业务返回**，避免与既有 290 条接口风格分裂。

### 3.2 持久化

运力处置状态与隐私审计日志在 Mock 中存内存 `state`，Java 无对应列/表。采用与
`sql/migration_capacity_risk.sql` 相同的幂等迁移风格，新增一份迁移脚本：

- `order` 增列：
  - `capacity_risk_handled_at DATETIME NULL` — 处置时间（列表过滤依据）
  - `capacity_risk_handled_action VARCHAR(32) NULL` — `ASSIGN_RIDER` / `CONTACT_MERCHANT` / `MARK_HANDLED`
  - `capacity_risk_handled_remark VARCHAR(200) NULL` — 标记已处理的备注
  - `capacity_risk_contacted_at DATETIME NULL` — 联系商家时间
- 新表 `privacy_audit_log`：`id, scene, target, reason, operator_id, operator_name, created_at`。

理由：不引入 JSON 状态文件、不改造现有表结构语义；「已处置」必须可跨重启保留，否则刷新即复活。

### 3.3 `system/export|import` 决策：不实现后端接口

评估结论：**不放进交付版**。

理由：

1. Java 是 MySQL 持久化，约 60+ 张表；覆盖式导入无法在单事务内安全完成（外键、自增、批量插入体积），
   一次误操作即全站数据不可恢复，与「交付版」定位不符。
2. Mock 的 export 是内存 state 的 JSON 快照；Java 的等价物是 `mysqldump`/`sql/` 重建脚本，
   在 HTTP 层重复实现只会多一条高危写入面。
3. 前端已有内建降级：`Dashboard-BTvnd-Rc.js` 中 `R(o)` 判定 `401/404` 后提示
   「当前后端未提供整库快照接口，请用 sql/ 目录的导出与重建脚本备份」。Java 不注册该路由时，
   请求自然 404，入口自动降级为只读提示，不会产生误操作。

因此：**不新增 `/api/system/export|import` 控制器**；前端入口保持「404 → 明确提示」的隐藏式降级，
不改前端源码、不重建 dist。备份恢复仍走 `sql/` 脚本（交付文档口径）。

### 3.4 领券设备频控值调整（刻意选择，非遗漏）

用户已确认：**同一设备每日领券上限由 5 次调整为 20 次**，用户级领取间隔 **800ms 保持不变**。

- Java：`CouponServiceImpl` 的 `@Value("${risk.coupon.claim.daily-per-device:5}")` 默认值改为 `20`，
  属性名不变，部署侧仍可用环境变量覆盖。
- Mock：按 20 同步（另一端负责），两端必须为同一个数。
- 理由：现有 8 个券模板，5 次/设备/日在演示场景不够用；20 次既覆盖全部模板的正常领取，
  又保留限量与频控的实际约束力。该数字是产品决策，对齐文档中标注为「刻意选择」。
- 不改动：800ms 用户级节流、模板级 `perLimit`、新人券设备一次性限制、库存/名额校验。

### 3.5 公开白名单

`WebMvcConfig` 的 JWT 与角色拦截器排除列表均补：

- `/api/delivery-zones`（`DeliveryZoneController` 类注释已写明「公开只读」）
- `/api/products/search-suggest`（`ProductController` 已有该 GET，前端搜索框游客可用）

## 4. 接口契约（逐条）

所有成功响应包络：

```json
{ "code": 200, "message": "success", "data": ... }
```

失败：`{ "code": 500, "message": "<中文文案>", "data": null }`，HTTP 200。

### 4.1 `GET /api/admin/delivery-capacity/riders`

请求：`merchantId` 必填。

`data`：

```json
{
  "merchantId": 1,
  "records": [
    { "id": 11, "name": "王骑手", "phone": "138****1234", "maxLoad": 3,
      "load": 1, "online": true, "full": false, "selectable": true, "statusText": "空闲" }
  ],
  "selectable": 1
}
```

规则：`load` = 在途订单数（`RiderCapacity.OCCUPYING_STATUSES`，与 Java 运力事实同口径）；
`full = load >= maxLoad`；`selectable = online && !full`；`statusText` 依次为 `离线 / 满载 / 空闲`。
`merchantId` 缺失 → `请先指定商家`。

### 4.2 `POST /api/admin/delivery-capacity/risks/{orderNo}/assign-rider`

请求 body：`{ "riderId": 11, "force": false }`。

校验顺序与文案（与 Mock 等价）：

1. 订单不存在 → `订单不存在`
2. 订单状态不在 `PAID/SHIPPED` → `订单已结束，无法派单`
3. 不在当前风险清单（`capacity_risk=1` 且未处置） → `该订单当前不在运力风险列表中`
4. 门店不存在 → `门店不存在，无法补派骑手`
5. 门店非 APPROVED → `门店当前不可调度（<状态文案>），无法补派骑手；请先联系商家或等待门店恢复营业`
6. 本店在线骑手为 0 → `本店没有在线骑手（在线 0 人），无法补派；请先联系商家安排骑手上线，或与用户协商改约`
7. 承诺时间已过且 `force != true` → `该单承诺送达时间 <时间> 已超时，补派骑手不会改变承诺时间；请先与用户协商，再决定是否继续配送`
8. `riderId` 为空 → `请选择要补派的骑手`
9. 骑手不属于本店 → `该骑手不属于本店（订单门店：<店名>），无法派单`
10. 骑手离线 → `骑手「<名>」当前离线，无法补派；请选择在线骑手`
11. 骑手满载 → `骑手「<名>」已满载（在手 <n>/<max> 单），请选择其他骑手`

写入：`order.rider_id/rider_name`、`capacity_risk_handled_at/action=ASSIGN_RIDER`、`updated_at`；
插入一条 `logistics_trace`（node=`运营补派骑手`）；给下单用户发站内信（`CAPACITY_ASSIGN:<orderNo>:<time>` 幂等）。

`data`：

```json
{
  "orderNo": "SO202611080001", "riderId": 11, "riderName": "王骑手", "riderPhone": "138...",
  "load": 2, "maxLoad": 3, "action": "ASSIGN_RIDER", "actionText": "已重派", "statusText": "已重派",
  "assignedAt": "2026-11-08 12:00:00", "riskCleared": true, "promiseUnchanged": true,
  "overdueConfirmed": false, "expectedArrivalTime": "2026-11-08 12:30:00",
  "message": "已派单给 王骑手（负载 2/3 单），承诺送达时间不变"
}
```

### 4.3 `POST /api/admin/delivery-capacity/risks/{orderNo}/contact-merchant`

请求 body：`{ "note": "可选说明" }`。

校验：订单不存在 → `订单不存在`；商家不存在 → `商家不存在`。

写入：`capacity_risk_contacted_at`、`capacity_risk_handled_action=CONTACT_MERCHANT`、`updated_at`；
给商家账号（`merchant.user_id`）发站内信（`CAPACITY_CONTACT:<orderNo>:<time>` 幂等）。

`data`：

```json
{ "orderNo": "...", "merchantId": 1, "shopName": "鲜达一号店",
  "contactName": "张店长", "contactPhone": "138...", "notified": true,
  "note": "请尽快补派", "contactedAt": "2026-11-08 12:00:00",
  "action": "CONTACT_MERCHANT", "actionText": "已联系商家", "promiseUnchanged": true,
  "message": "已向 鲜达一号店 发送站内通知，并记录联系时间 2026-11-08 12:00:00" }
```

### 4.4 `POST /api/admin/delivery-capacity/risks/{orderNo}/handle`

请求 body：`{ "remark": "可选备注" }`。

校验：订单不存在 → `订单不存在`；不在风险清单 → `该订单当前不在运力风险列表中`。

写入：`capacity_risk_handled_at/action=MARK_HANDLED/remark`、`updated_at`。

`data`：

```json
{ "orderNo": "...", "action": "MARK_HANDLED", "actionText": "已标记处理",
  "handledAt": "2026-11-08 12:00:00", "remark": "已电话沟通",
  "promiseUnchanged": true, "riskCleared": true,
  "message": "已标记处理，该单已移出风险列表" }
```

### 4.5 风险清单 `GET /api/admin/delivery-capacity/risks` 增强

过滤条件追加 `capacity_risk_handled_at IS NULL`（已处置单移出列表，重新复核后按事实回归）。

返回行字段补到与 Mock 同形（保留既有 `orderId` 兼容）：

`id, orderId, orderNo, merchantId, merchantName, merchantContactName, merchantContactPhone,
status, statusText, deliveryMode, deliveryModeText, expectedArrivalTime, promiseUnchanged,
riderId, riderName, riderLoad, riderMaxLoad, onlineRiderCount, freeRiderCount,
merchantAuditStatus, merchantStatusText, merchantBusinessHours,
capacityRiskReason, capacityRiskReasonLabel, capacityRiskText, capacityRiskAt,
capacityRiskContactedAt, capacityRiskContactedAction,
receiverName, receiverPhone, receiverAddress`

其中姓名/手机/地址默认脱敏（Mock 口径）：姓名 `首字+**`，手机 `前3****后4`，地址保留到区县后 `***`。
明文必须走 4.7 单独动作并留痕。

### 4.6 `GET /api/admin/price-logs/warnings`

`data`：

```json
{ "total": 3, "byCode": [ { "code": "MARGIN_BELOW_FLOOR", "count": 2 },
                           { "code": "PRICE_BELOW_COST", "count": 1 } ] }
```

口径：按商品取最近 20 条真实 `product_price_log`，用商品当前 `cost_price` 经
`PriceGuardRules.evaluate` 回算告警码，只统计非空告警。

说明：Mock 的合成告警码（`MARGIN_LOW`/`DISCOUNT_GT_50`）无真实数据来源；Java 以真实审计日志 +
现有毛利护栏码为准，字段形状（`total/byCode[].code/count`）与 Mock 完全一致。前端只按
`warningCode` 展示，不硬编码码值。

### 4.7 隐私接口

#### `POST /api/admin/privacy/unmask`

请求 body：`{ "scene": "RISK_EVENT|ORDER", "id": <事件id或订单号>, "reason": "查看原因" }`。

- `RISK_EVENT`：按 `risk_event.id` 查事件，返回 `subjectType/subjectId/evidence`；
  Java 无风控事件手机号列，`userPhone` 不返回（Mock 为内存推导字段）。
- `ORDER`：按 `order_no` 查订单，返回 `orderNo/receiverName/receiverPhone/receiverAddress` 明文。
- 其他 scene → `不支持的明文场景`；对象不存在 → `风控事件不存在` / `订单不存在`。

写审计日志（scene、target=`riskEvent#<id>`/`order#<no>`、reason 截断 200、操作人 id/姓名、时间）。

`data`：业务明文 + `{ "auditId": 12, "operatorName": "平台管理员", "createdAt": "..." }`。

#### `GET /api/admin/privacy/audit-logs?page=1&size=20`

`data` 为 MyBatis-Plus `Page`，与全站分页字段一致：`records/total/size/current/pages`；
`records[]` 字段：`id, scene, target, reason, operatorId, operatorName, createdAt`，按时间倒序。

## 5. 代码改动清单（精确）

### 5.1 新增 SQL

- `sql/migration_capacity_risk_handle_privacy.sql`
  - 幂等 ALTER `order` 四列（information_schema 探测 + PREPARE）；
  - `CREATE TABLE IF NOT EXISTS privacy_audit_log (...)` + `idx_privacy_audit_created`。

### 5.2 实体 / Mapper

- `backend/src/main/java/com/fresh/entity/Order.java`：新增 4 个字段（驼峰映射上述列）。
- `backend/src/main/java/com/fresh/entity/PrivacyAuditLog.java`（新）。
- `backend/src/main/java/com/fresh/mapper/PrivacyAuditLogMapper.java`（新，继承 `BaseMapper`）。

### 5.3 DTO（新增/增强）

- `dto/CapacityRiskOrderVO.java`：补第 4.5 节字段。
- `dto/CapacityRiderVO.java`（新）：骑手候选行。
- `dto/PrivacyAuditLogVO.java`（新）。
- `dto/PrivacyUnmaskForm.java`（新）：`scene/id/reason`。

### 5.4 Service

- `service/DeliveryCapacityRiskService.java`：
  - 新增 `RefreshOutcome refresh(Long merchantId)`（`record RefreshOutcome(int flagged, int rechecked)`）；
  - 新增 `Map<String,Object> riders(Long merchantId)`；
  - 新增 `Map<String,Object> assignRider(String orderNo, Long riderId, boolean force)`；
  - 新增 `Map<String,Object> contactMerchant(String orderNo, String note)`；
  - 新增 `Map<String,Object> handleRisk(String orderNo, String remark)`；
  - 保留 `refreshMerchant/refreshAll`（委托新实现，供骑手上下线与定时任务调用）。
- `service/impl/DeliveryCapacityRiskServiceImpl.java`：
  - 注入 `RiderMapper/UserMapper/LogisticsTraceMapper/NotificationService`；
  - `refresh` 先清除该范围内 `capacity_risk_handled_at/action/remark/contacted_at`（计 `rechecked`），再按事实重判；
  - `pageRisks` 加未处置过滤并组装增强 VO（一次性批量查商家/骑手，避免 N+1）。
- `service/PrivacyAuditService.java` + `impl/PrivacyAuditServiceImpl.java`（新）：
  - `Map<String,Object> unmask(String scene, String id, String reason, Long operatorId)`；
  - `Page<PrivacyAuditLogVO> page(long page, long size)`。
- `service/ProductPriceAuditService.java` + `impl/ProductPriceAuditServiceImpl.java`：
  - 新增 `Map<String,Object> warnings()`。

### 5.5 Controller

- `controller/AdminDeliveryCapacityController.java`：新增 4 个端点；`refresh` 返回
  `{flagged, rechecked, checkedAt, message}`（保留 `scope` 不破坏旧调用）。
- `controller/AdminPriceWarningController.java`（新）：`@RequestMapping("/api/admin/price-logs")`，
  `GET /warnings`，类级 `@RequireRole("ADMIN")`。
- `controller/AdminPrivacyController.java`（新）：`@RequestMapping("/api/admin/privacy")`，
  `POST /unmask`、`GET /audit-logs`，类级 `@RequireRole("ADMIN")`。
- `config/WebMvcConfig.java`：JWT 与角色拦截器排除列表加 `/api/delivery-zones`、`/api/products/search-suggest`。
- `service/impl/CouponServiceImpl.java`：`risk.coupon.claim.daily-per-device` 默认值 `5` → `20`
  （属性名与 800ms 节流不变）。

### 5.6 工具

- `common/PrivacyMask.java`（新）：`maskName/maskPhone/maskAddress` 纯函数，供运力列表与后续复用。

## 6. 不变量 / 非目标

- 不改 Mock 其余业务规则；仅按 3.4 将两端设备日限同步为 20。
- 不实现 `/api/system/export|import`（见 3.3）。
- 不改订单状态机、配送模式、承诺时间语义；派单只写骑手与处置留痕。
- 不改券/秒杀/退款/库存等既有链路；唯一例外是 3.4 已确认的领券设备日限 5 → 20。
- 不新增 HTTP 错误码风格；不 commit、不发布。

## 7. 验证方案

1. **编译与单测**：`cd backend; mvn -q test`，用例数 ≥ 520 且 0 失败。
2. **迁移**：`mysql -uroot -p123456 fresh_ecommerce < sql/migration_capacity_risk_handle_privacy.sql`，
   重复执行应输出 skip 且无报错。
3. **重启本地后端**：重新 `mvn -DskipTests package`，停旧进程，`java -jar target/...jar` 启动。
4. **真实请求**（管理员 token）逐条执行并留存 `code/data` 摘要：
   - `curl -H "Authorization: Bearer $T" "http://127.0.0.1:8081/api/admin/delivery-capacity/riders?merchantId=1"`
   - assign/contact/handle 各打一单（优先用当前风险清单中的订单；无风险单时先调用 refresh 造/清态，
     并用 `force=true` 覆盖超时分支）。
   - `curl .../api/admin/price-logs/warnings`
   - unmask（RISK_EVENT 与 ORDER 各一次）+ audit-logs 复查新增两条。
   - 无 token 请求 `/api/delivery-zones`、`/api/products/search-suggest?keyword=苹果` 应 200。
   - 旧风格抽查：错误订单号 assign 应 HTTP 200 + code 500。
6. **频控值校验**：`grep daily-per-device` 默认值为 20；Mock 侧同值为 20；800ms 常量未变。
7. **产出对照表**：接口 → 请求 → 返回摘要（含关键字段与错误分支验证结果）。

## 8. 验收标准

- 7 组接口全部可达且结构与本文第 4 节一致；前端页面无字段缺失报错。
- 领券设备日限两端同为 20，800ms 节流未变。
- 两个白名单路径游客可访问。
- `mvn test` 全绿；Mock 仅同步设备日限为 20，其余未改动；未 commit/发布。

## 9. 已确认的决策点

1. 运力处置状态落 `order` 四个新列（已确认）。
2. `system/export|import` 不实现，依赖前端 404 降级提示（已确认）。
3. 风险清单收件人信息默认脱敏，明文走 unmask 留痕（已确认）。
4. 价格预警使用 Java 真实护栏码，形状与 Mock 一致（已确认）。
