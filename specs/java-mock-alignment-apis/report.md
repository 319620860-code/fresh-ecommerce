# Java 侧补齐接口 — 实施与真实请求对照表

> 对照基准：`web-online/routes/insight.js`、`web-online/routes/admin.js`、`web-online/routes/system.js`
> 验证环境：本地 `fresh_ecommerce`（MySQL）+ Spring Boot `:8081`，管理员 `admin`
> 结果：`mvn test` **523 个用例 / 0 失败**（基线 520 + 新增 3 个脱敏单测）

## 1. 接口 → 请求 → 返回摘要

| # | 接口 | 真实请求 | 返回摘要（实测） |
| --- | --- | --- | --- |
| 1 | `GET /api/admin/delivery-capacity/riders` | `?merchantId=3` | `{merchantId:3, selectable:1, records:[{id:6,name:"骑手冷锋",phone:"13910000006",maxLoad:3,load:0,online:true,full:false,selectable:true,statusText:"空闲"}]}` |
| 2 | `POST /api/admin/delivery-capacity/risks/{orderNo}/assign-rider` | `FDEMO0009RISK`，`{riderId:6, force:false}`（订单已超时） | HTTP 200 + `code:500`，`message:"该单承诺送达时间 2026-11-07 23:31:27 已超时，补派骑手不会改变承诺时间；请先与用户协商，再决定是否继续配送"` |
| 3 | 同上（确认继续） | `{riderId:6, force:true}` | `{orderNo,riderId:6,riderName:"骑手冷锋",riderPhone,load:1,maxLoad:3,action:"ASSIGN_RIDER",actionText:"已重派",statusText:"已重派",assignedAt,riskCleared:true,promiseUnchanged:true,overdueConfirmed:true,expectedArrivalTime,message:"已派单给 骑手冷锋（负载 1/3 单），承诺送达时间不变"}`；清单 `total` 1 → 0 |
| 4 | `POST .../risks/{orderNo}/contact-merchant` | `{note:"请尽快安排骑手上线"}` | `{orderNo,merchantId:3,shopName:"绿色冷鲜坊",contactName:"李老板",contactPhone,notified:true,note,contactedAt,action:"CONTACT_MERCHANT",actionText:"已联系商家",promiseUnchanged:true,message:"已向 绿色冷鲜坊 发送站内通知，并记录联系时间 ..."}` |
| 5 | `POST .../risks/{orderNo}/handle` | `{remark:"已电话沟通，用户同意晚到"}` | `{orderNo,action:"MARK_HANDLED",actionText:"已标记处理",handledAt,remark,promiseUnchanged:true,riskCleared:true,message:"已标记处理，该单已移出风险列表"}` |
| 6 | `GET /api/admin/delivery-capacity/risks` | `?merchantId=3&page=1&size=5` | `{records:[{id,orderId,orderNo,merchantName,merchantContactName,merchantContactPhone,statusText,deliveryModeText,expectedArrivalTime,promiseUnchanged,riderLoad,riderMaxLoad,onlineRiderCount:1,freeRiderCount:1,merchantAuditStatus,merchantStatusText,merchantBusinessHours:"00:00-23:59",capacityRiskReason:"NO_RIDER",capacityRiskReasonLabel:"无可派运力",capacityRiskText,capacityRiskAt,capacityRiskContactedAt,capacityRiskContactedAction,receiverName:"演**",receiverPhone:"138****0003",receiverAddress:"四川省成都市武侯区***"}],total,size,current,pages}` |
| 7 | `POST /api/admin/delivery-capacity/refresh` | `?merchantId=3` | `{flagged:1,rechecked:1,checkedAt,scope:"MERCHANT:3",message:"复核完成，当前 1 单承诺半小时达但无可派运力"}`；已处置单在手动复核后按最新运力重新出现 |
| 8 | `GET /api/admin/price-logs/warnings` | 无参数 | `{total:2, byCode:[{code:"MARGIN_BELOW_FLOOR",count:2}]}` |
| 9 | `POST /api/admin/privacy/unmask`（风控） | `{scene:"RISK_EVENT",id:"61",reason:"核对风控证据"}` | `{subjectType:"USER",subjectId:"22",ruleCode:"SECKILL_DEVICE_DAILY_LIMIT",decision:"REJECT",evidence:"同一设备当日第 4 次抢购，超过 3 次上限",auditId,operatorName:"平台管理员",createdAt}` |
| 10 | `POST /api/admin/privacy/unmask`（订单） | `{scene:"ORDER",id:"FDEMO0009RISK",reason:"客服需要联系收货人"}` | `{orderNo,receiverName:"演示消费者",receiverPhone:"13800000003",receiverAddress:"四川省成都市武侯区天府大道北段 100 号 鲜达大厦 808 室",auditId,operatorName,createdAt}` |
| 11 | `GET /api/admin/privacy/audit-logs` | `?page=1&size=3` | `{records:[{id,scene,target:"order#FDEMO0009RISK",reason,operatorId:1,operatorName:"平台管理员",createdAt}, ...],total,size:3,current:1,pages}`（时间倒序） |
| 12 | `GET /api/delivery-zones` | 无 token | `code:200` |
| 13 | `GET /api/products/search-suggest` | 无 token，`keyword=苹果` | `code:200` |

错误语义抽查（全部 HTTP 200 + body code）：

- `riders` 不带 `merchantId` → `code:500`，`message:"请先指定商家"`
- `assign-rider` 订单号不存在 → `code:500`，`message:"订单不存在"`
- `unmask` 缺 `reason` → `code:500`，`message:"请填写查看原因"`

## 2. 领券设备频控：5 → 20（刻意选择，非遗漏）

用户已确认：同一设备每日领券上限从 5 调到 **20**，用户级领取间隔 **800ms 保持不变**。

| 端 | 位置 | 值 |
| --- | --- | --- |
| Java | `CouponServiceImpl` → `risk.coupon.claim.daily-per-device:20` | 20 |
| Mock | `web-online/routes/user.js` → `COUPON_DEVICE_DAILY_MAX` | 20 |
| 两端 | `CLAIM_THROTTLE_MS / 800ms` | 800ms（未改） |

理由：现有 8 个券模板，5 次/设备/日在演示时不够用；20 次既覆盖全部模板的正常领取，又保留限量与频控的实际约束力。**这是产品决策，不是两端遗漏。**

## 3. `system/export|import` 决策：不实现，入口保持降级

- 不新增 `/api/system/export|import`。交付版是 MySQL 持久化（60+ 表），覆盖式导入无法在单事务内安全完成，
  误操作即全站不可恢复；等价能力是 `sql/` 下的导出与重建脚本。
- 前端 `CloudBackupCard.vue` 已内建降级：请求以 `silent:true` 发出，识别 401/404 后提示
  「当前后端未提供整库快照接口，请用 sql/ 目录的导出与重建脚本备份」，并拒绝走覆盖式恢复。
- 因此未改前端源码、未重建 dist；入口在 Java 后端下自动退化为只读说明，不产生误操作面。

## 4. 与 Mock 的已知差异（均为有意保留）

1. **时间字段格式**：Java 全局 `LocalDateTime` 为 ISO（`2026-11-08T05:36:52`），Mock 为
   `yyyy-MM-dd HH:mm:ss`。改动会波及既有约 290 条接口，故保持 Java 现状；前端已按 Java 时间解析。
   面向用户的 `message` 文案内时间仍格式化为 `yyyy-MM-dd HH:mm:ss`。
2. **价格告警码**：Java 使用真实护栏码 `MARGIN_BELOW_FLOOR / PRICE_BELOW_COST`，Mock 的
   `MARGIN_LOW / DISCOUNT_GT_50` 无真实数据来源；返回形状 `{total, byCode:[{code,count}]}` 完全一致。
3. **风控主体明文**：`risk_event` 无手机号列，`unmask(RISK_EVENT)` 不返回 `userPhone`；
   其余主体/证据字段与 Mock 一致。

## 5. 变更文件

- SQL：`sql/migration_capacity_risk_handle_privacy.sql`
- 实体/Mapper：`Order`（+4 列）、`PrivacyAuditLog`、`PrivacyAuditLogMapper`
- DTO：`CapacityRiskOrderVO`（增强）、`CapacityRiderVO`、`CapacityAssignForm`、`CapacityActionForm`、`PrivacyAuditLogVO`、`PrivacyUnmaskForm`
- 服务：`DeliveryCapacityRiskService(+Impl)`、`PrivacyAuditService(+Impl)`、`ProductPriceAuditService(+Impl)`
- 控制器：`AdminDeliveryCapacityController`（+4 端点）、`AdminPriceWarningController`、`AdminPrivacyController`
- 配置：`WebMvcConfig`（公开白名单 +2）
- 频控：`CouponServiceImpl`（默认 20）
- 工具/测试：`PrivacyMask`、`PrivacyMaskTest`

## 6. 回滚与数据清理

- 本次验证写入的订单处置留痕、补派轨迹、`CAPACITY_*` 站内信、隐私审计日志均已清理；
  `FDEMO0009RISK` 已恢复为「风险中」状态（`capacity_risk=1`、处置列为 NULL、无骑手绑定）。
- 代码回滚点：删除新增控制器/服务/DTO 与迁移脚本，并将 `CouponServiceImpl` 默认值改回 5 即可；
  `order` 四个新列可空，保留不影响旧代码。
- 未 `git commit`、未发布。
