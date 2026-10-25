# 业务能力完整性审计报告（以 P2-2 退款闭环为基准线）
> 本文已并入阶段文档《05-安全审计与漏洞修复》（docs/05-安全审计与漏洞修复.md）；过程文档写作请以该篇为新入口，本文保留原始明细存底。

> 审计时间：2026-10-20 ｜ 审计范围：后端 29 个 Controller / 34 个 Service / 37 个实体 / 4 个定时任务 + 前端订单与商家控制台
> 基准线：P2-2 退款闭环 = 「申请 → 商家审核 → 原子执行（支付单 REFUNDED / 订单取消 / 库存回补 / 券释放 / 积分扣回 / 销量回退）→ CAS 幂等 → 33 项专项测试」的完整状态机。
> 审计方法：对每条业务链路核对「状态机是否闭环、资金/资产是否闭环、是否有超时处置、是否有对端入口」。
>
> **状态更新（2026-10-21 00:20 全量复跑）：P1 四项 + P2 四项 + P3 四项已全部修复并通过回归，仅保留「退货物流」1 项设计取舍。**
> 验证（全部在本轮重新执行，日志见 `docs/test-report/latest/`）：api_e2e **46/46**、scenario_business **76/76**、refund_e2e **33/33**、
> p1_lifecycle_e2e **52/52**、auth_register_captcha **41/41**、p2_gap_e2e **40/40**、p3_capability_e2e **71/71**，合计 **359 项断言全绿**；
> UI 端到端流程与全站遍历（29 路由 / 510 控件）同步复跑，页面级 JS 错误 0。
> 剩余 P3「退货物流（寄回）」按生鲜即时零售特征保留为已知限制，见文末。

---

## 一、总体结论

系统核心交易链路（下单 → 支付 → 发货 → 配送 → 签收 → 确认收货 → 评价）**状态机完整、并发安全**；P2-2 之后退款链路也已闭环。但以退款闭环的标准衡量，仍有 **4 项 P1 级业务硬伤、4 项 P2 级能力缺口**，集中在四个家族：

| 家族 | 核心问题 | 数量 |
|---|---|---|
| 售后链路 | 审核无超时处置、售后窗口缺失、已支付不可自主取消 | 3 |
| 订单终态 | 已送达订单无自动确认收货、支付前不复查商品有效性 | 2 |
| 会员资产 | 等级只升不降、积分永不过期 | 2 |
| 通知/商家侧 | 站内信触发点几乎为零、商家无主动关单能力 | 2 |

**判断：不影响上架/软著（无资金错误、无越权），但影响"业务完整性"答辩点的成色。**
**→ 上述 8 项已于 2026-10-20 全部修复（台账见下节），本报告转为「已闭环」状态。**

---

## 一·附、修复台账（2026-10-20 完成）

| 项 | 修复内容 | 关键实现 |
|---|---|---|
| P1-1 | 退款审核超时处置 | 新增 `RefundAuditTimeoutTask`：APPLIED 超 24h 给商家发站内信催办（bizNo 唯一幂等）、超 48h 系统按「超时未审核，自动同意」复用 `auditRefund` 原子退款；管理端 `POST /api/admin/refund-audit/scan` 可手动触发（演示用） |
| P1-2 | 已完成订单售后窗口 | `applyRefund` 准入扩展：COMPLETED 且 `receiveTime` 在 `refund.after-sale-days`（默认 7 天）内可申请；前端订单列表/详情同步窗口判断（后端为权威校验） |
| P1-3 | 已支付未发货自主取消 | `cancel` 准入扩展：PAID 且 `shipTime` 为空且未开始拣货 → 取消即原路退款，复用 `executeRefundCore` 原子回退（CAS 抢占 PAID→CANCELLED 防并发双扣）；前端列表/详情新增「取消并退款」入口与二次确认文案 |
| P1-4 | 已送达自动确认收货 | 新增 `AutoReceiveTask`：DELIVERED 超 `order.auto-receive-days`（默认 7 天）自动置 COMPLETED，**不覆盖 receiveTime**（保真实送达时间，防 SLA 失真），CAS 幂等；管理端 `POST /api/admin/auto-receive/scan` 可手动触发 |

新增配置（`application.yml`）：`refund.after-sale-days`、`refund.audit.remind-hours`、`refund.audit.auto-approve-hours`、`refund.audit.scan-interval-ms`、`order.auto-receive-days`、`order.auto-receive-scan-interval-ms`（均可用环境变量覆盖，自动同意可配 `<=0` 关闭）。

专项测试：`tests/p1_lifecycle_e2e.py` **52/52**（含边界：超窗拒绝/窗口内再申请/已发货守卫/重复取消守卫/送达时间不覆盖/重复触发幂等/催办信不重复/COMPLETED 订单退款链路）。四套主回归全绿：api_e2e 46/46、scenario_business 75/75、refund_e2e 33/33、UI 遍历订单页 0 失败（admin-dashboard 2 个点击失败经孤立复检为选择器误报：隐藏侧边栏菜单项被优先匹配，可见快捷入口实测可正常导航）。

### P2 四项（同批完成，2026-10-20 22:45）

| 项 | 修复内容 | 关键实现 |
|---|---|---|
| P2-1 商家主动关单 | 商家端「取消订单」入口：待支付直接取消并回补库存/名额；已支付未发货取消即原路退款；已发货拒绝转退款审核 | `OrderService.merchantCancel` + `MerchantConsoleService.cancelOrder` + `POST /api/merchant/orders/{orderNo}/cancel`；与用户取消/系统取消共用 `cancelPaidUnshipped`/`doCancel`/`executeRefundCore`；前端商家订单页新增「取消订单」（原因弹窗 + 二次确认） |
| P2-2 支付前复查商品 | 支付确认前校验商品「未删除 / 在架 / 未过期」，不满足则拒绝支付并**自动取消订单、释放库存**，不留悬挂单 | `PaymentConfirmProcessor.findInvalidItemReason` + `cancelInvalidOrder`（`REQUIRES_NEW` 独立事务先落库再抛业务异常，否则取消会被回滚）。**刻意不校验 `stock>0`**：库存在下单时已预占，买走最后一件后剩余库存即为 0，该单本身合法 |
| P2-3 站内信触达 | 支付成功、商家发货、退款完成、退款被驳回、商家取消、积分到期、等级降级共 7 个节点主动触达 | 统一走 `NotificationService.create`（bizNo 唯一键幂等）：`PAID:`/`SHIPPED:`/`REFUND_DONE:`/`REFUND_REJECT:`/`MERCHANT_CANCEL:`/`POINTS_EXPIRE:`/`LEVEL_DOWN:` 前缀；退款完成通知收敛在 `executeRefundCore`，三条退款入口一次覆盖 |
| P2-4 会员资产约束 | ① 积分发放即写有效期（默认 365 天），到期逐笔核销并记 EXPIRE 流水；② 会员等级按成长值**可升可降**重算，降级发站内信 | 迁移 `sql/migration_member_points_lifecycle.sql`（`points_ledger.expire_at/expired` + `idx_expire`，存量按 created_at+365 天回填）；`PointsExpireTask`（CAS `expired:0→1` 幂等、`GREATEST` 防负、余额不足核销 0 仍留痕）；`MemberLevelReviewTask`（只改变化用户、降级按月幂等通知） |

新增配置（`application.yml`）：`member.points.expire-days`（默认 365，`<=0` 关闭过期）、
`member.points.expire-scan-interval-ms`（默认 10 分钟）、`member.level-review-interval-ms`（默认 30 分钟）。
管理端手动触发（演示用）：`POST /api/admin/points/expire-scan`、`POST /api/admin/member-level/review`。

专项测试：`tests/p2_gap_e2e.py` **40/40**——覆盖「商家取消已支付单→支付单 REFUNDED/库存回补/原因标注」、
「跨店越权拒绝」、「已发货拒绝取消」、「商品下架后支付被拒 + 订单自动取消 + 库存不悬挂 + 重复确认仍拒」、
「三类通知落库 + bizNo 唯一」、「积分到期扣减 + EXPIRE 流水 + 重复扫描不重复扣」、「等级降级 + 通知幂等 + 数据还原」。

---

## 二、发现清单

### P1-1 退款审核无超时处置（售后审核 SLA 缺失）

- **现状**：`applyRefund` 置 `refundStatus=APPLIED` 后，全系统没有任何定时任务跟进（4 个任务仅覆盖：超时未付取消、到期报废、库存巡检、履约 SLA 告警）。商家不处理 → 用户无限期等待；被驳回后无申诉/客服通道，只能重复申请。
- **对比**：支付超时有 `OrderTimeoutTask`、履约超时有 `SlaAlertTask` + `SlaAlertService`，**唯独售后审核超时是三缺一**。
- **影响**：P2-2 只做完了"商家点同意/驳回"的正向路径，"商家不作为"的路径是断头路。
- **建议**：新增 `RefundAuditTimeoutTask`，扫描 `APPLIED` 超过 N 小时（建议 24h）的订单：① 给商家发站内信催办；② 超 48h 按可配置策略自动同意（或升级平台人工）。与 SlaAlert 同构，成本低。

### P1-2 已完成订单无售后窗口

- **现状**：`OrderServiceImpl:589` 申请退款仅允许 `PAID/SHIPPED/DELIVERED`；`receive()` 一旦置 `COMPLETED`，退款入口永久关闭。
- **影响**：用户确认收货后发现商品变质（生鲜高发场景，尤其次日达/预售单），没有任何补救通道。主流平台均有 7~15 天售后窗口。
- **建议**：`COMPLETED` 且 `receiveTime` 在 7 天内允许申请（复用现有审核链路，不新增状态）。

### P1-3 已支付未发货订单不能用户自主取消

- **现状**：`cancel()`（`OrderServiceImpl:473`）仅允许 `CREATED`。用户付完款发现拍错、或商家实际缺货，只能走「申请退款 → 等商家审核」人工链路，无法秒退。
- **对比**：未发货取消在主流平台是"取消即原路退款"的自动化能力。
- **建议**：`PAID` 且无 `shipTime`（未拣货/未发货）时允许用户直接取消，复用 `executeRefund` 的原子回退逻辑（已有，改准入条件即可）。

### P1-4 已送达订单无自动确认收货

- **现状**：`DELIVERED → COMPLETED` 只能用户手动点「确认收货」（`OrderController:74`）。无任何定时任务扫描长期滞留的 `DELIVERED` 订单。
- **影响**：用户不点 → 订单永远停在"已收货"；完成率、复购转化等经营指标失真（评价功能不受影响，`DELIVERED` 即可评价）。
- **建议**：新增自动确认任务，`DELIVERED` 超过 N 天（建议 7 天）自动 `COMPLETED`，复用 `receive()` 的 CAS。

### P2-1 商家无主动取消/缺货关单能力 ✅ 已修复（2026-10-20）

- **现状**：`MerchantConsoleServiceImpl` 全类无 cancel 逻辑（已 grep 确认零匹配）。商家缺货、商品报废清零时无法关单，只能被动等用户申请退款——用户若不申请，已支付订单无限期悬挂。
- **建议**：商家端「取消订单并退款」入口，复用 `executeRefund`。与 P1-3 是同一原子能力的两个对端入口，应一起做。

### P2-2 支付成功前不复查商品有效性 ✅ 已修复（2026-10-20）

- **现状**：`PaymentConfirmProcessor.processConfirmation` 只校验支付单与订单状态，**不复查商品在架/库存/保质期**。而生鲜系统有 5 分钟一轮的到期自动报废任务（`ExpiryWriteOffTask`），下单后商品被清零的概率不低。
- **影响**：用户为已归零/已下架商品成功支付，随后必然走退款，体验断裂。
- **建议**：支付确认前增加轻量校验（商品 `status=1` 且 `stock>0` 且未过期），不满足则拒绝支付并提示「商品已失效，请取消订单」，与超时取消形成互补。

### P2-3 站内信触发点覆盖几乎为零 ✅ 已修复（2026-10-20）

- **现状**：`NotificationService.create` 能力完备（幂等 + 唯一键兜底），但全系统唯一调用方是 `InboxAlertChannel`（SLA 告警）。支付成功、商家发货、退款审核结果这三个最关键节点**均不通知用户**，用户只能反复刷页面。
- **建议**：在 `markPaid` / `LogisticsServiceImpl.ship` / `auditRefund` 三处各插一行 `create` 调用。工作量极小（半天内），对演示观感提升明显。

### P2-4 会员等级只升不降、积分永不过期 ✅ 已修复（2026-10-20）

- **现状**：`grantOrderPoints` 升级判定为单向（`le(growthMin) desc limit 1`），无降级路径、无周期重算；`PointsLedger` 无过期字段，积分永久有效。
- **影响**：会员体系只有"奖励半程"，缺"约束半程"。属设计取舍，非缺陷。
- **建议**：毕设层面可二选一——① 年度成长值重算 + 降级任务；② 积分批次过期时间 + 过期任务。工作量均为 1~2 天，建议写进"已知限制"或做②。

### P3（2026-10-20 补全 4 项，仅保留「退货物流」1 项）

| 项 | 说明 | 状态 |
|---|---|---|
| 部分退款 | `order_refund` + `order_refund_item` 两张表；申请时带 `lines`（明细行 + 件数），退款额按实付比例分摊（末行补差，分位不丢），**订单状态不变**、库存只回补选中行、积分按比例退/扣；多次部分退款累加，累计不超实付 | ✅ 已实现 |
| 商家结算/提现 | `merchant.balance` + `frozen_balance`；确认收货（含自动确认）按 `(实付−已退款)×(1−佣金率)` 入账，退款按同比例冲回；`merchant_settlement` 唯一键 `(order_no,type,refund_no)` 防重复；提现申请即冻结，审核通过打款/驳回解冻 | ✅ 已实现 |
| 电子发票 | `invoice` 表；个人/企业抬头（企业强制税号）、一单一票、开票生成发票号、退款自动红冲；票面金额 = 实付 − 已退款，保证不超过真实付款 | ✅ 已实现 |
| 账号注销 | `status=2` + `deactivated_at`；密码二次确认 + 进行中订单守卫；手机号/邮箱/头像清空、用户名 `del_` 前缀匿名化、密码置随机、积分成长清零、令牌即时吊销；交易凭证按法定年限匿名保留 | ✅ 已实现 |
| 无退货物流（寄回） | 纯「退款不退货」模型，符合生鲜即时零售特征；高值礼盒场景才需要寄回运单 | ⬜ 保留（设计取舍） |

**实现要点**：三项共享同一套幂等骨架——退款单 `APPLIED→REFUNDED` CAS、结算 `(order_no,type,refund_no)` 唯一键、发票 `APPLIED→ISSUED` CAS；资金类改动全部走 `setSql` 原子累加（`balance = balance + X`）而非「读-改-写」，
并发下不会丢更新；冲回统一用 `GREATEST(x - n, 0)` 兜底，不会把余额冲成负数。

专项验证：`tests/p3_capability_e2e.py` **71/71**（部分退款 17 项 + 部分退款不影响履约 7 项 + 退款冲回 7 项 + 提现 10 项 + 电子发票 13 项 + 账号注销 13 项 + 准备 4 项）。

---

## 三、与退款闭环（P2-2）的对照结论（修复后复核）

| 退款闭环具备的要素 | 其他链路现状 |
|---|---|
| 状态机（NONE→APPLIED→APPROVED/REJECTED→REFUNDED） | ✅ 订单主状态机完整；✅ 售后审核态已有超时转移（P1-1 已修） |
| 原子执行 + 资产全回退 | ✅ 取消/退款均已回退库存/券/积分/销量；三条入口共用同一核心 |
| CAS 幂等 | ✅ 全链路覆盖（含积分过期 `expired:0→1`、等级重算等级 CAS） |
| 超时处置任务 | ✅ 支付超时 + 自动确认收货（P1-4）+ 审核催办/自动同意（P1-1）+ 积分过期（P2-4） |
| 对端（用户/商家）入口 | ✅ 商家主动关单（P2-1）已补，已发货一致转退款审核 |
| 主动触达 | ✅ 支付/发货/退款完成/退款驳回/商家取消/积分到期/等级降级 7 个节点 |
| 专项测试 | ✅ 退款 33 + 生命周期 52 + P2 缺口 40 + P3 能力 71，合计 196 项专项断言（另有接口主回归 46、注册验证码 41、业务场景 76） |

---

## 四、处置顺序（已全部执行完毕）

1. ✅ **P1 四项**：订单/售后生命周期补全（共用 `executeRefund` 与定时任务框架）。
2. ✅ **P2 四项**：P2-3 通知触达 → P2-1 商家关单 → P2-2 支付前校验 → P2-4 会员半程。
3. ✅ 每项完成后执行 `python packaging/rebuild.py` 重建部署，并补齐 e2e 用例（`p1_lifecycle_e2e.py` / `p2_gap_e2e.py`）。
4. ✅ 数据库结构变更：`sql/migration_member_points_lifecycle.sql`（幂等）+ `sql/schema.sql` 已由 `packaging/make_schema.py` 重导出。
