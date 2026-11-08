# 商家端收货人脱敏对齐 Tasks

## 阶段 A：Java 默认脱敏

- [ ] A1 `OrderServiceImpl.pageByMerchant`：`toVO` 后覆盖 `receiverName/receiverPhone/receiverAddress` 为 `PrivacyMask` 值。
  - 验收：商家订单列表三项均脱敏，字段名与结构不变。
- [ ] A2 `OrderServiceImpl.merchantDetail`：`toVO` 后覆盖三项为 `PrivacyMask` 值。
  - 验收：商家详情脱敏；`redispatch/fallbackToPlatform` 返回值同样脱敏。
- [ ] A3 `OrderServiceImpl.csvRow`：导出 CSV 的收货人/电话列使用 `PrivacyMask.maskName/maskPhone`。
  - 验收：CSV 列序不变，值脱敏；行数与截断逻辑不变。
- [ ] A4 `MerchantConsoleServiceImpl.dropshipOrders`：姓名/电话使用 `PrivacyMask`。
- [ ] A5 `SlaAlertServiceImpl.toVO`：姓名/电话使用 `PrivacyMask`（商家与管理端列表同源收敛）。
- [ ] A6 `PlatformTicketServiceImpl` 工单详情 `receiverName` 使用 `PrivacyMask.maskName`。

## 阶段 B：Java 揭示接口

- [ ] B1 `MerchantConsoleService` 新增 `revealReceiver(Long userId, String orderNo, String reason)`。
- [ ] B2 `MerchantConsoleServiceImpl` 实现：
  - `resolveMerchantId` 校验；
  - `orderNo + merchantId` 查询，非本店返回 `订单不存在`；
  - reason 去空格后 `< 2` 抛业务错误；
  - 写 `PrivacyAuditLog`：scene `MERCHANT_ORDER`、target `order#<no>`、reason 前缀标注字段、operatorId/Name、createdAt；
  - 返回 `orderNo/receiverName/receiverPhone/receiverAddress/auditId/operatorName/createdAt`，时间格式 `yyyy-MM-dd HH:mm:ss`。
- [ ] B3 `MerchantConsoleController` 新增 `POST /orders/{orderNo}/reveal-receiver`，`@RequestBody(required=false) Map`，复用类级 `@RequireRole("MERCHANT")`。
  - 验收：非商家拒绝；跨店拒绝；成功写审计。

## 阶段 C：Mock 第三处收敛

- [ ] C1 `web-online/routes/merchant.js` 直发看板 399 行：`U.maskName/U.maskPhone`。
- [ ] C2 同文件导出 CSV 553-554 行：`U.maskName/U.maskPhone`。
- [ ] C3 同文件商家 SLA 告警 1140 行：`U.maskName/U.maskPhone`，原空值保持 `null`。

## 阶段 D：隔离验证

- [ ] D1 `mvn -DskipTests compile` 通过。
- [ ] D2 隔离启动 Java 8099、Mock 3100（临时 `STATE_FILE` 副本）。
- [ ] D3 对比订单列表/详情/直发看板/CSV/SLA 五处掩码逐字符一致。
- [ ] D4 验证揭示接口：成功返回明文 + 审计行；reason 过短报错；user 角色拒绝；跨店拒绝。
- [ ] D5 清理：删除验证审计行、关闭隔离进程、删除临时 state 副本；`git status` 确认无提交、无运行期数据文件改动。

## 阶段 E：原审计任务收尾（只读报告）

- [ ] E1 汇总 `audit/field-parity-20261108/out/get_results.json` 与已人工核验项，形成完整差异表（接口 | 字段 | Java | Mock | 影响 | 前端在用）。
- [ ] E2 第一批输出：金额与状态相关 + P0/P1（注明以哪端为准）。
- [ ] E3 第二批输出：其余 P2/P3 与系统性格式差异。
