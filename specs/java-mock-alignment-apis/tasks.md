# 任务清单 — Java 补齐 Mock 对齐接口（已执行）

> 依据：`specs/java-mock-alignment-apis/spec.md`
> 结果：全部完成；`mvn test` 523 / 0 失败；未 commit、未发布。

## T0 领券设备频控 5 → 20（已确认的产品决策）

- [x] T0.1 `CouponServiceImpl` 默认值改为 `20`
- [x] T0.2 800ms 节流、模板 `perLimit`、新人券设备一次性限制未改动
- [x] T0.3 Mock `COUPON_DEVICE_DAILY_MAX=20`、`CLAIM_THROTTLE_MS=800`，两端一致

## T1 数据模型与迁移

- [x] T1.1 `sql/migration_capacity_risk_handle_privacy.sql`（order 四列 + privacy_audit_log）
- [x] T1.2 本地执行两次验证幂等
- [x] T1.3 `Order.java` 增加 4 个字段
- [x] T1.4 `PrivacyAuditLog.java`、`PrivacyAuditLogMapper.java`

## T2 公共脱敏工具

- [x] T2.1 `common/PrivacyMask.java`（与 Mock `lib/util.js` 同口径）
- [x] T2.2 `PrivacyMaskTest` 3 个用例

## T3 运力风险

- [x] T3.1 扩展 `CapacityRiskOrderVO`
- [x] T3.2 新增 `CapacityRiderVO`
- [x] T3.3 服务接口新增 `refresh/riders/assignRider/contactMerchant/handleRisk`
- [x] T3.4 实现校验、写库、轨迹、站内信、清单过滤与批量组装
- [x] T3.5 控制器暴露 4 个端点，`refresh` 返回 `{flagged,rechecked,checkedAt,scope,message}`

## T4 价格预警

- [x] T4.1/4.2 `ProductPriceAuditService.warnings()`（每商品最近 20 条 + 当前成本回算）
- [x] T4.3 `AdminPriceWarningController`（`GET /api/admin/price-logs/warnings`）

## T5 隐私审计

- [x] T5.1 `PrivacyUnmaskForm`、`PrivacyAuditLogVO`
- [x] T5.2 `PrivacyAuditService(+Impl)`，查明文与写审计同事务
- [x] T5.3 `AdminPrivacyController`（`POST /unmask`、`GET /audit-logs`）

## T6 公开白名单

- [x] T6.1 JWT 排除 `/api/delivery-zones`、`/api/products/search-suggest`
- [x] T6.2 角色拦截器同步

## T7 构建与回归

- [x] T7.1 `mvn test`：523 用例，0 失败
- [x] T7.2 `mvn -DskipTests package` 成功
- [x] T7.3 重启新 jar，健康检查通过

## T8 真实请求验证

- [x] T8.1 管理员 token
- [x] T8.2 riders
- [x] T8.3 assign（超时 force=false 拒绝 + force=true 成功）
- [x] T8.4 contact-merchant
- [x] T8.5 handle
- [x] T8.6 price-logs/warnings
- [x] T8.7 privacy/unmask（RISK_EVENT + ORDER）+ audit-logs
- [x] T8.8 游客白名单两条路径
- [x] T8.9 错误语义（200 + code 500）
- [x] T8.10 频控值两端核对：20 / 800ms

## T9 交付说明

- [x] T9.1 `report.md` 对照表
- [x] T9.2 export/import 不实现理由与前端降级
- [x] T9.3 声明未 commit、未发布；测试数据已清理
