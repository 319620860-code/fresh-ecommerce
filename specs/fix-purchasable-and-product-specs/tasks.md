# 任务清单：修复「全站商品不可购买」与「商家规格弹窗报错」

> 对应规格：[spec.md](./spec.md)
> 目标：本地改完 → 闸门重跑 → 发布现有应用 → 线上真下一单 + 规格实测

## T1 公共能力与数据层

- [ ] `web-online/lib/core.js`：新增并导出 `conflict(msg)`（HTTP 200 / code 409）
- [ ] `web-online/lib/store.js`：`TABLES` 增加 `productSpecs`（不升 `SEED_VERSION`）
- [ ] `web-online/data/seed.js`：集合声明补 `T('productSpecs')`

**验收**：`node --check` 通过；空状态启动后 `db.state.productSpecs` 为数组。

## T2 商品详情契约（现象 A 根因）

- [ ] `web-online/lib/domain.js`
  - [ ] 新增 `purchasableOf(p)`（`onShelf && merchantApproved`，两种文案）
  - [ ] 新增 `specVO(s, purchasable)`（含 `available`）
  - [ ] `productDetailVO(p)` 合并 `merchantAuditStatus` / `purchasable` / `unavailableReason` / `specs[]`
  - [ ] `orderVO(o).items` 补 `specId` / `specName` / `specWeight`
- [ ] `web-online/routes/catalog.js`
  - [ ] `GET /api/products/:id` 支持 `?specId=`，失效/不属于该商品 → `conflict('规格不存在或已下架')`
  - [ ] 商品不可购买 + 指定规格 → `conflict(unavailableReason)`

**验收**：本地 `GET /api/products/14` 含 `purchasable:true`、`merchantAuditStatus:'APPROVED'`、`specs:[]`；`?specId=999999` 返回 code 409。

## T3 促销与下单按规格成交

- [ ] `web-online/lib/domain.js` `computePromotion`
  - [ ] 规格校验（存在 / 归属 / `status===1`）
  - [ ] 基准价优先级：`line.price` > `spec.price` > `effPrice(p)`
  - [ ] `line.price` 不叠加会员折扣；规格价叠加
  - [ ] 输出 `perSpecPrice`
  - [ ] `scopeSubtotal` 优先取 `perSpecPrice[specId]`
- [ ] `web-online/routes/order.js`
  - [ ] `POST /api/orders` 接受 `specId`，非法则 409，不回落基础价
  - [ ] `orderItems` 落库 `specId` / `specName` / `specWeight` 快照
  - [ ] `POST /api/promotions/calculate` 返回 `perSpecPrice`

**验收**：带 specId 试算价 = 规格价 × 会员折扣；无 specId 行为不变。

## T4 商家规格 CRUD（现象 B 根因）

- [ ] `web-online/routes/merchant.js`
  - [ ] `GET /api/merchant/products/:id/specs`（按 `sort,id` 升序）
  - [ ] `POST /api/merchant/products/:id/specs`（同名拒绝 / 售价>0 / 状态 0|1）
  - [ ] `PUT /api/merchant/specs/:specId`（归属校验、同名排除自身）
  - [ ] `DELETE /api/merchant/specs/:specId`（物理删除）
  - [ ] `DELETE /api/merchant/products/:id` 同步清理规格
- [ ] 语义约束：规格不存库存/销量；库存共享商品；删除后不静默回落基础价

**验收**：商家 token 下 CRUD 全通；规格列表返回 `available`。

## T5 其余 9 条缺失路由

- [ ] `GET /api/orders/group/:groupNo`
- [ ] `POST /api/orders/group/:groupNo/cancel`
- [ ] `POST /api/payments/group/create`
- [ ] `GET /api/public/shops/:id/hours`（加入 `PUBLIC_PATTERNS`）
- [ ] `GET /api/admin/merchants/:id/quality`
- [ ] `GET /api/admin/withdrawals/:id/transfer-status`
- [ ] `POST /api/admin/delivery-zones/batch`
- [ ] `POST /api/admin/store-data-quality/scan`
- [ ] `POST /api/merchant/orders/:orderNo/fallback-platform`

**验收**：对应角色 token 请求均返回 `code=200`，字段符合 spec 第 5 节。

## T5.5 配送区域结构化（展示问题）

- [ ] `web-online/data/seed.js`：三条 `deliveryZones` 补 `province` / `district`
  - [ ] 1 四川省 / 成都 / `锦江区,青羊区,金牛区,武侯区,成华区,高新区`
  - [ ] 2 四川省 / 成都 / `双流区,温江区,郫都区`
  - [ ] 3 北京市 / 北京 / `朝阳区`
- [ ] `web-online/lib/store.js`：扩展 `repairDeliveryZones()` 为幂等结构化补齐（已有值不覆盖，补完 `save()`）
- [ ] `web-online/routes/admin.js`
  - [ ] `zonePayload()` 接受并持久化 `province` / `district`，`district` 归一为英文逗号，长度校验，`zoneName` 自动生成
  - [ ] `GET /api/admin/delivery-zones` 支持 `city` 模糊 + `source=STRUCTURED|LEGACY`
  - [ ] `POST /api/admin/delivery-zones/batch` 复用同一 payload 逻辑
- [ ] `web-online/lib/delivery.js`：结构化 `district` 优先匹配 + 文本回退，返回 `legacy`

**验收**：本地 `GET /api/admin/delivery-zones` 三条均有 `province`/`district`；`source=LEGACY` 返回 0 条；编辑保存后字段不丢。

## T9 运力风险操作列（追加需求）

- [x] `web-online/routes/insight.js`
  - [x] 风险原因分码：`PLATFORM_UNAVAILABLE` / `NO_RIDER` / `OVERLOAD` / `TIMEOUT`，返回 `capacityRiskText`
  - [x] `GET /api/admin/delivery-capacity/riders`（在线/空闲/满载可解释）
  - [x] `POST /api/admin/delivery-capacity/risks/:orderNo/assign-rider`（写回骑手 + 清风险）
  - [x] `POST /api/admin/delivery-capacity/risks/:orderNo/contact-merchant`（联系人 + 站内通知）
  - [x] `POST /api/admin/delivery-capacity/risks/:orderNo/handle`（落处置记录并移出列表）
  - [x] `refresh` 先清除处置豁免再按事实复核
  - [ ] 行内返回 `capacityRiskContactedAt`（已联系标记，联系后不静默）
- [ ] `frontend/src/api/capacityRisk.js`：新增 `capacityRiders` / `assignCapacityRider` / `contactCapacityMerchant` / `handleCapacityRisk`
- [ ] `frontend/src/views/admin/CapacityRisks.vue`
  - [ ] 操作列：补派骑手 / 联系商家 / 标记已处理
  - [ ] 补派弹窗展示骑手负载，禁用离线/满载；无可派时明确提示
  - [ ] 联系商家展示联系人/电话并有站内通知反馈
  - [ ] 风险原因列展示 `capacityRiskText`（保留 code）

**验收**：补派后订单 `riderId` 变化且该单从风险列表消失；标记后列表条数 -1；联系后商家收到站内通知。

## T10 库存预警具体处置（追加需求）

- [ ] `web-online/routes/ops.js` `POST /api/stock-alerts/:id/handle` 支持 `action`
  - [ ] `RESTOCK`：生成并即时入库采购单，`pushStockLog` 加库存、写批次与到期日
  - [ ] `ADJUST_THRESHOLD`：写 `product.alertThreshold`
  - [ ] `OFF_SHELF`：`product.status=0`（前台不可购买）
  - [ ] `EXPIRING_PROMO`：写折扣/临期价，价格变更写入 `priceChangeLogs`
  - [ ] 预警落 `handledAction/handledActionText/handledQuantity/handledBy/handledByName/handledRemark`
  - [ ] 列表 VO 返回上述字段，`statusText` 显示「已补货 / 已调阈值 / 已下架 / 已促销」
- [ ] `web-online/lib/store.js`：新增 `priceChangeLogs` 表
- [ ] `web-online/routes/insight.js`：`priceLogsOf` 合并真实变更记录
- [ ] `frontend/src/api/stockAlert.js`：`handleStockAlert(id, payload)`
- [ ] `frontend/src/views/admin/StockAlerts.vue`：处理弹窗（4 种处置 + 备注），列表显示处置方式
- [ ] `frontend/src/views/merchant/StockAlerts.vue`：同一弹窗口径
- [ ] 假开关排查：数据质量事件 / 风控事件为只读展示（无按钮），运力风险已改动作 + 留痕；SLA 工单已有动作

**验收**：线上两条不同预警分别处置，库存/阈值/状态真实变化，处置信息可回查。

## T6 本地冒烟

- [ ] `node --check` 全部改动文件
- [ ] `PORT=3100 PERSIST=0 node server.js` 启动
- [ ] 三端登录（`user` / `shop` / `admin`，密码 `123456`）
- [ ] 商品详情 3 个样本（#14、首页首条、秒杀商品）`purchasable=true`
- [ ] 规格新增 → 详情可选 → 价格变化 → 下单成功
- [ ] 订单详情返回规格快照

## T7 闸门与发布

- [ ] `$env:DB_PASSWORD='123456'; $env:DEMO_LOGIN_PASSWORD='123456'; python scripts\prepublish_seed_check.py`
- [ ] 确认 `result=PASS`，记录 `artifactSha256`
- [ ] 用 WorkBuddy `workbuddy_sites_deploy` 发布到现有 `wbapp_ArTgh65Dp2gPO7e1N0iYRU`
- [ ] `GET /api/system/diag` 确认重启；日志无 `[prepublish-gate] BLOCKED`

## T8 线上验收（硬性）

- [ ] 影响面：3 个商品样本 `purchasable=true`
- [ ] 真下一单：加购 → 结算 → 提交 → 订单详情可打开，记录 `orderNo`
- [ ] 规格弹窗无报错
- [ ] 新增规格并保存成功，记录 `specId`
- [ ] 商品详情选中新规格，价格随之变化
- [ ] 13 条补齐路由逐条 200
- [ ] `/admin/delivery-zones` 三条来源显示「结构化」，省份/区县有值，LEGACY 筛选 0 条

- [ ] 报告：根因 / 影响面 / 改动文件 / 完整缺失清单 / 线上 `orderNo` / `specId` / 配送区域字段 / 闸门哈希
