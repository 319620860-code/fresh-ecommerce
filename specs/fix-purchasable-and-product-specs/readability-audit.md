# 全站可读性与交互排查清单（readability-audit）

> 扫描范围：管理端 `views/admin/*.vue`（17 个）、商家端主要页 `views/merchant/*.vue`（11 个）、用户端主要页 8 个、布局 / 公共组件 / utils。
> 六类问题：1 英文枚举裸露；2 数字没口径；3 只有列表没有动作 / 假开关；4 操作与结果不同屏；5 空状态白屏；6 错误直接甩码。
> 统计：**共登记 88 条，本次修改 54 条，不改 34 条（含已达标与「不展示」）**。
> 竞品页 `CompetitorSnapshots.vue` 已在导航中隐藏，按要求不展示、不改。

## 管理端

| 页面文件 | 问题类别 | 具体位置（行号/字段） | 影响 | 建议改法 | 本次是否修改 |
|---|---|---|---|---|---|
| admin/RiskEvents.vue | 1 | KPI 卡 `stat-label`：原「放行 PASS / 拒绝 REJECT / 待复核 REVIEW」把英文码当主文案 | 管理员读不懂决策含义 | 主文案纯中文，原始码降为小号灰字 `stat-code`，保留可追溯 | 改 |
| admin/RiskEvents.vue | 2 | KPI 区与 `meta-note`，`score` 字段无任何解释 | 不知道 0–100 代表什么、是否越大越危险 | 新增评分口径：0–100 可疑度、规则权重累加、越高越可疑；决策含义与统计窗口一并说明 | 改 |
| admin/RiskEvents.vue | 3 | 列表 `decision === 'REVIEW'` 行无任何后续动作 | 待复核事件永远悬空，无法闭环 | 新增「标记已复核」弹窗（复核结论 2–200 字），落库 `riskEventReviews`，列表显示已复核 / 复核人 / 时间 / 结论 | 改 |
| admin/RiskEvents.vue | 4 | 复核提交后只刷新表格，结果反馈弱 | 点完不知道是否成功、看不到复核信息 | 提交成功提示 + 自动刷新列表，新增「复核」列固定展示结果 | 改 |
| admin/RiskEvents.vue | 6 | `loadStats` / `loadEvents` / `loadPrivacyLogs` / `viewPlain` 的 `e.response?.data?.message \|\| e.message` | 网络错误、`code=500` 直接抛给管理员 | 统一走 `humanError(e)`，原始信息仅 console / tooltip | 改 |
| admin/RiskEvents.vue | 5 | 表格 `#empty`（已写「暂无...可调整筛选」） | — | 已达标，保留 | 不改（已达标） |
| admin/PriceLogs.vue | 1 | `sourceLabel` 的 `SOURCE_LABELS` 只认 `MANUAL/DYNAMIC_PRICING/SECKILL/BATCH_IMPORT`，真实来源 `ADMIN_PRICE_ADJUST/MERCHANT_PRODUCT_EDIT/PROMOTION_AUTO/STOCK_ALERT_PROMO` 全落「其他来源」 | 来源列失真，无法判断谁改的价 | 改用 `labels.PRICE_SOURCE`，并补齐旧枚举 | 改 |
| admin/PriceLogs.vue | 1 | 告警列 `warningLabel` 主文案输出 `MARGIN_LOW` / `DISCOUNT_GT_50` 等原码（`WARNING_LABELS` 只有 1 项） | 英文码裸露且大部分显示「价格风险」 | 改用 `labels.PRICE_WARNING`，未知值显示「未识别」；原码放 tooltip | 改 |
| admin/PriceLogs.vue | 2 | `priceDelta` 返回 `+1.00` 无单位；脚注只解释 `MARGIN_BELOW_FLOOR` | 分不清元 / 百分比，不知道 8% 与 50% 阈值 | 变动额补「元」；脚注补毛利率 8%、折扣 50%、毛利下限三条公式与更新时机 | 改 |
| admin/PriceLogs.vue | 3 | 告警行只有「查看商品 / 复制价格」，没有调价 / 复核说明 | 看到告警不知道下一步做什么 | 脚注增加处置路径：先核对成本 → 到商品编辑页调价 / 复核；本页只审计不改价 | 改 |
| admin/PriceLogs.vue | 4 | 顶部无概述，进入页面不知道当前商品有没有问题 | 需要自己数 KPI | 新增 `el-alert` 动态概述：近 N 条改价次数、降价 / 涨价 / 告警数、最近一次 | 改 |
| admin/PriceLogs.vue | 6 | `search` / `loadLogs` 的错误拼接 `e.response?.data?.message` | 错误原文直出 | 统一 `humanError(e)` | 改 |
| admin/PriceLogs.vue | 5 | 表格 `empty-description` 已按「未选商品 / 筛选为空 / 无记录」区分 | — | 已达标，保留 | 不改（已达标） |
| admin/DataQualityEvents.vue | 4 | 顶部只有 KPI 与「待处理 N」，没有一句话结论 | 管理员要自己拼状态 | 新增 `el-alert` 动态概述：总量、待处理、阻断 / 警告 / 提示拆分、优先处理建议 | 改 |
| admin/DataQualityEvents.vue | 3 | `doHandle` 只有 `ElMessageBox.confirm`，无处置说明；后端 Node 无 handle 接口 | 处理无法留痕，点了可能 404（假开关） | 改为 `ElMessageBox.prompt` 必填处置说明（忽略时选填）；新增 Node 集合 `dataQualityHandled` 与 `POST /api/admin/data-quality/events/:id/handle` | 改 |
| admin/DataQualityEvents.vue | 1 | `DOMAINS/SEVERITY_OPTIONS/STATUS_OPTIONS/SEVERITY_META` 本地硬编码中文 | 与共享字典重复，后续易漂移 | 改为从 `labels.js` 的 `DATA_QUALITY_*` 生成，未知值显示「未识别（码）」 | 改 |
| admin/DataQualityEvents.vue | 3 | 「立即校验」调用 `/admin/data-quality/scan`，Node Mock 未实现 | 点击报 404，属假开关 | Node 新增 `POST /api/admin/data-quality/scan`：实时重算并返回门店 / 价格 / 库存命中数；前端按 `derived` 显示真实说明 | 改 |
| admin/DataQualityEvents.vue | 6 | `statsError / errorText / doScan / doHandle` 均拼接 `e.response?.data?.message` | 错误原文直出 | 统一 `humanError(e)` | 改 |
| admin/DataQualityEvents.vue | 5 | `#empty` 已解释「校验后写入 / 放宽筛选」并带按钮 | — | 已达标，保留 | 不改（已达标） |
| admin/DataQualityEvents.vue | 3 | 商品事件已有「前往商品」跳转 | — | 保留；商家按名称搜索、无法按 id 精确定位，本轮不造跳转 | 不改（能定位的已有） |
| admin/SeckillReconcile.vue | 1 | 汇总标签「OK / WARN / BLOCK」，分级列直接输出 `row.grade` | 英文码裸露 | 汇总与分级列改中文（账实一致 / 轻微差异 / 严重差异），原码放 tooltip | 改 |
| admin/SeckillReconcile.vue | 2 | 额度差 / 流水差 / 投放基线 / 流水出库无指标释义 | 看不懂差额怎么算、正负代表什么 | 每个表头加 tooltip 写明公式与单位（件）；顶部新增额度账 vs 流水账说明 | 改 |
| admin/SeckillReconcile.vue | 3 | 差异出现后没有「差异怎么处理」的说明 | 只发现不处置 | 新增说明：补券 / 回补库存、冲正、忽略三选一；处置在数据质量事件留痕，不造后端假开关 | 改 |
| admin/SeckillReconcile.vue | 4 | `doRun` 的 `ElMessageBox.confirm` 未捕获取消，取消会产生未处理 Promise | 控制台报错、体验差 | try/catch 取消分支静默返回；成功后刷新并滚动到结果 | 改 |
| admin/SeckillReconcile.vue | 5 | 空状态只有一句 description，无操作 | 空白页不知道怎么办 | 空状态补原因 + 「立即对账 / 放宽到 30 天 / 刷新」按钮 | 改 |
| admin/SeckillReconcile.vue | 6 | `loadRows` 拼接 `e.response?.data?.message` | 错误原文直出 | 统一 `humanError(e)` | 改 |
| admin/SeckillReconcile.vue | 4 | 「运行对账」「下钻明细」按钮本身可点，下钻受 `activityId` 控制 | — | 已是有效动作，保留 | 不改（已达标） |
| admin/CapacityRisks.vue | 1 | 列表 `row.status` / `row.deliveryMode` / `capacityRiskReason` 的本地映射与真实码不全，未知时直接回显原码 | 出现英文码 | 改用 `labels.ORDER_STATUS / DELIVERY_MODE / CAPACITY_RISK_REASON`，未知显示「未识别（码）」；原因码放 tooltip | 改 |
| admin/CapacityRisks.vue | 2 | 顶部无概述；承诺送达时间与配送模式的关系未说明 | 不知道有多少风险、系统会不会改单 | 新增动态概述（总数 + 四类原因拆分 + 建议）；补充「只标记风险，不改写承诺时间与配送模式」提示 | 改 |
| admin/CapacityRisks.vue | 3 | 操作列三个按钮旁无「该做什么」提示 | 新管理员不敢点或乱点 | 操作列加小字：有骑手先补派→无骑手联系商家→仍无法履约再标记 | 改 |
| admin/CapacityRisks.vue | 5 | 空状态只有 description + 按钮，未解释风险如何产生 / 何时消失 | 空白原因不清 | 空状态补说明：按在线骑手、负载、承诺时间实时判定，补派 / 标记后自动移出；补「清除商家筛选 / 重新复核」按钮 | 改 |
| admin/CapacityRisks.vue | 6 | `refresh()` 无 catch，`errMsg` 直接取 `e.message` | 复核失败无提示 / 原文直出 | `refresh` 增加 catch + `humanError`；`errMsg` 改为 `humanError` 包装 | 改 |
| admin/CapacityRisks.vue | 3 | 补派 / 联系商家 / 标记已处理已有对应弹窗与后端接口 | — | 保留，不重复造 | 不改（已达标） |
| admin/Dashboard.vue | 1 | 全页中文文案，无英文枚举 | — | 无需改 | 不改（已达标） |
| admin/Dashboard.vue | 2/5/6 | 金额带 ¥、空状态与错误提示已具备 | — | 无需改 | 不改（已达标） |
| admin/Analytics.vue | 1 | 来源 / 渠道均使用后端中文 `sourceName` | — | 无需改 | 不改（已达标） |
| admin/Analytics.vue | 5 | 5 张排行表均无 `empty-text` | 无数据时白板 | 5 张表分别补「所选范围无商品 / 店铺 / 用户 / 评价 / 来源成交，放宽日期或清空筛选」 | 改 |
| admin/Finance.vue | 1/2/5 | 提现 / 发票状态本地映射完整，金额带 ¥，空状态与错误 alert 已有 | — | 保留 | 不改（已达标） |
| admin/Finance.vue | 6 | 两处加载错误拼接 `e.response?.data?.message`，查询失败取 `e.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| admin/StockAlerts.vue | 3 | 四种处置（补货 / 调阈值 / 下架 / 临期促销）+ 跳转商家商品已具备 | — | 保留 | 不改（已达标） |
| admin/StockAlerts.vue | 6 | `errorText` 拼接 `e.response?.data?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| admin/DeliveryZones.vue | 1/2/5 | 配送范围、距离、起送价均中文 + 单位，空状态与提示完整 | — | 保留 | 不改（已达标） |
| admin/Users.vue | 1 | 角色 / 状态均显示中文 | — | 保留 | 不改（已达标） |
| admin/Users.vue | 6 | `errorText` 拼接 `e.response?.data?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| admin/Merchants.vue | 1 | 审核状态 / 营业状态均中文 | — | 保留 | 不改（已达标） |
| admin/Merchants.vue | 6 | `errorText` 拼接 `e.response?.data?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| admin/Interventions.vue | 1/2 | 工单状态 / 告警原因 / 金额均已中文与单位 | — | 保留 | 不改（已达标） |
| admin/Interventions.vue | 6 | 工单 / 告警 / 扫描 / 明文 4 处错误拼接原文 | 原文直出 | 统一 `humanError(e)` | 改 |
| admin/Interventions.vue | 5 | 两个表格均有空状态与下一步动作 | — | 保留 | 不改（已达标） |
| admin/ImageAudit.vue | 5 | 表格无 `empty-text` | 无待审图片时白板 | 补「暂无待审图片，可切换状态或稍后刷新」 | 改 |
| admin/ImageAudit.vue | 6 | 加载失败只 `console.warn`，页面无提示 | 静默失败，管理员以为没数据 | 增加 `ElMessage.error(humanError(...))` | 改 |
| admin/CardKeys.vue | 5 | 批次表 / 卡密表均无 `empty-text` | 空白页无指引 | 分别补「生成批次」「切换批次或生成卡密」 | 改 |
| admin/CardKeys.vue | 1 | 卡密状态使用后端 `statusText` | — | 保留 | 不改（已达标） |
| admin/Coupons.vue | 5 | 列表无 `empty-text` | 空白页无指引 | 补「切换状态筛选或新建优惠券」 | 改 |
| admin/Coupons.vue | 1 | 券状态已中文映射 | — | 保留 | 不改（已达标） |
| admin/CompetitorSnapshots.vue | — | 竞品页不暴露导航 | — | **不展示，不改**（另一任务负责隐藏） | 不改（不展示） |

## 商家端

| 页面文件 | 问题类别 | 具体位置（行号/字段） | 影响 | 建议改法 | 本次是否修改 |
|---|---|---|---|---|---|
| merchant/Dashboard.vue | 1 | 流量来源列 `row.trafficSource` 原样展示 `src` 渠道码 | 看似英文枚举，实际是外部自定义渠道 | 保留原值，加 tooltip 说明「渠道码 / src 参数，非系统枚举」，避免误判为未翻译 | 改 |
| merchant/Dashboard.vue | 2/5/6 | 金额 / 比例 / 时长均有单位，空态与错误提示完整 | — | 保留 | 不改（已达标） |
| merchant/Orders.vue | 1 | 订单 / 退款状态使用后端 `statusText` | — | 保留 | 不改（已达标） |
| merchant/Orders.vue | 6 | `errorText` 拼接 `e.response?.data?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| merchant/Products.vue | 6 | `errorText` 拼接 `e.response?.data?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| merchant/Products.vue | 2 | 价格带 ¥、库存带件、预警阈值带天 | — | 保留 | 不改（已达标） |
| merchant/StockAlerts.vue | 1 | 状态兜底 `row.statusText \|\| row.status` 会露英文码 | 后端缺文案时裸露 | 改为 `label(STOCK_ALERT_STATUS, row.status)` | 改 |
| merchant/StockAlerts.vue | 5 | 表格无 `empty-text` | 无预警时白板 | 补「当前没有低库存 / 临期，或已全部处理」 | 改 |
| merchant/Funds.vue | 5 | 结算流水 / 提现记录两表无 `empty-text` | 白板 | 分别补「放宽日期」「申请提现 / 切换状态」 | 改 |
| merchant/Funds.vue | 2 | 金额带 ¥、费率带 %、到账时间明确 | — | 保留 | 不改（已达标） |
| merchant/DynamicPricing.vue | 5 | 建议表无 `empty-text` | 白板 | 补「先点生成建议，或放宽库存 / 可售天数筛选」 | 改 |
| merchant/DynamicPricing.vue | 2 | 调价公式、毛利率、可售天数口径已有说明 | — | 保留 | 不改（已达标） |
| merchant/Reviews.vue | 5 | 评价表无 `empty-text` | 白板 | 补「切换筛选或等待用户评价」 | 改 |
| merchant/SalesForecast.vue | 5 | 人工调整 / 模型对比 / 补货建议三表无 `empty-text` | 白板 | 三表分别补生成预测 / 无低库存商品说明 | 改 |
| merchant/StockLogs.vue | 5 | 流水表无 `empty-text` | 白板 | 补「放宽日期或清空类型 / 商品筛选」 | 改 |
| merchant/Suppliers.vue | 5 | 供应商表无 `empty-text` | 白板 | 补「新增供应商或清除筛选」 | 改 |
| merchant/MarketingTemplates.vue | 6 | 下载失败 `e.message \|\| '下载失败'` | 原文直出 | 统一 `humanError(e)` | 改 |

## 用户端

| 页面文件 | 问题类别 | 具体位置（行号/字段） | 影响 | 建议改法 | 本次是否修改 |
|---|---|---|---|---|---|
| views/Home.vue | 2/5 | 价格带 ¥、秒杀倒计时明确，空态有引导 | — | 保留 | 不改（已达标） |
| views/ProductList.vue | 6 | `errorText` 拼接 `e.response?.data?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| views/ProductList.vue | 5 | 空结果有「清空筛选 / 换关键词」引导 | — | 保留 | 不改（已达标） |
| views/ProductDetail.vue | 2 | 价格、规格、库存、配送时效均有单位 | — | 保留 | 不改（已达标） |
| views/Cart.vue | 5 | 空购物车有「去逛逛」引导 | — | 保留 | 不改（已达标） |
| views/OrderConfirm.vue | 6 | 下单失败读取后端结构化 `eligibility.message`（中文） | — | 保留，不覆盖业务文案 | 不改（已达标） |
| views/OrderList.vue | 1/5 | 状态使用 `statusText`，空列表有引导 | — | 保留 | 不改（已达标） |
| views/OrderDetail.vue | 1 | 子订单状态兜底 `sub.statusText \|\| sub.status` 会露英文码 | 后端缺文案时裸露 | 改为 `label(ORDER_STATUS, sub.status)` | 改 |
| views/OrderDetail.vue | 5 | 冷链温控表无 `empty-text` | 白板 | 补「非冷链订单或采样未回传」 | 改 |
| views/OrderDetail.vue | 6 | 售后申请失败 `e?.message \|\| '申请失败'` | 原文直出 | 统一 `humanError(e)` | 改 |
| views/Profile.vue | 1 | 角色显示中文（商家 / 管理员 / 用户） | — | 保留 | 不改（已达标） |

## 布局 / 公共组件 / utils

| 页面文件 | 问题类别 | 具体位置（行号/字段） | 影响 | 建议改法 | 本次是否修改 |
|---|---|---|---|---|---|
| layouts/ | 1-6 | 导航、顶栏、通知组件无英文枚举，通知类型已中文 | — | 保留 | 不改（已达标） |
| components/admin/CloudBackupCard.vue | 6 | 备份 / 恢复 / 删除失败取 `e?.message` | 原文直出 | 统一 `humanError(e)` | 改 |
| utils/scrollToResult.js | 4 | 五个重点页查询 / 提交后均调用；本轮为风险复核、数据质量处置、秒杀对账、运力复核补齐调用 | 操作与结果不同屏 | 已在各页 `await scrollToResult(ref)` | 不改（本轮核查并补齐调用，工具本身不改） |
| api/request.js | 6 | 拦截器统一 Toast：网络 / 401 / 403 / 404 / 5xx 已有人话 | — | 保留；页面级错误统一走新增 `humanError` | 不改（已达标） |

## 修复原则与边界

1. **不造假开关**：秒杀差异处置（补券 / 冲正 / 忽略）后端无接口，本页只给说明，不新增按钮；数据质量「立即校验」在 Node 侧新增真实重算接口，不再 404。
2. **不改接口契约**：风控复核、数据质量处置、数据质量校验均为新增接口；列表 / 统计只在 VO 上追加 `reviewed/reviewedByName/reviewedAt/pendingReviewCount/handledByName/handledAt` 等字段，不删除、不改名既有字段。
3. **枚举统一**：主文案只允许中文；原始英文码保留在小号灰字或 tooltip，未知值显示「未识别（码）」。
4. **空状态统一**：每个表格写清「为什么没有 + 可以做什么」，并提供至少一个可点击动作。
5. **错误统一**：页面级展示走 `utils/error.js` 的 `humanError(e)`，网络 / 401 / 403 / 404 / 5xx 全部人话化，原始信息仅 console 或 tooltip。
