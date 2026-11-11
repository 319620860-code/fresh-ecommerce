# 鲜达生鲜 · B2C 生鲜电商平台（毕业设计）
> 本文已并入阶段文档《06-部署验收与演示》（docs/06-部署验收与演示.md）；过程文档写作请以该篇为新入口，本文保留原始明细存底。

> 基于 SpringBoot + Vue 的 B2C 生鲜电商平台。聚焦生鲜商品**时效性、易损耗、需冷链配送**的行业特性，
> 在通用电商能力之上提供新鲜度分级、临期折扣提醒、冷链配送区域限制、库存智能预警等特色功能。
>
> 当前规模：**三大端 50 条命名路由（用户端 15（另有 2 条旧入口重定向）/ 商家端 17 / 管理端 10，另加登录、骑手上报、骑手工作台、403、404）/ 53 张业务表（676 字段）/ 48 个 Controller（270 个方法级接口端点）**，历经多批业务迭代与多轮 UI / 安全整改，全部功能已落地并通过回归。路由、表数与接口数分别以 `frontend/src/router/index.js`、`sql/schema.sql` 与 `backend/src/main/java/com/fresh/controller/` 为准；答辩正文只展开 15 个界面，其余归附录，清单见 `docs/06-部署验收与演示.md` 第九节。

## 一、题目要求与技术栈对照

| 题目要求 | 技术选型 |
|---|---|
| Java 基础、SpringBoot、Spring、Spring MVC | Spring Boot 3.5.16（Java 21 字节码，JDK 17–25 运行；Tomcat 覆盖到 10.1.61） |
| MyBatis 主流后端框架 | MyBatis-Plus 3.5.17（复杂多表统计走 XML 手写 SQL） |
| Vue、Element UI | Vue 3 + Element Plus + Vite + Pinia + Vue Router |
| MySQL 数据库设计、多表关联、事务、优化 | MySQL 8，53 张业务表、676 字段，索引/事务/连接池调优 |
| 电商业务流程、前后端联调 | 完整下单链路 + JWT 鉴权 + 全局异常 + 统一响应 |
| 问题排查与功能迭代思维 | 全局异常处理、参数校验、日志分级 |

## 二、三大端模块

### 用户端（13 条路由，横向菜单 5 项）

- **菜单**：首页 / **限时促销**（秒杀 · 预售）/ 全部商品 / 购物车 / 我的订单
- **能力**：注册登录、商品分类与筛选、秒杀预售、购物车、结算（会员价 + 券 + 积分）、模拟支付、
  订单中心与物流轨迹、商品评价、个人中心（会员卡 / 领券中心 / 券包）、站内消息铃铛

### 商家端（18 条路由，左侧菜单分 5 组）

| 菜单分组 | 页面 |
|---|---|
| 经营概览 | 经营看板（3 页签：经营看板 / 销售趋势 / 配送设置） |
| 商品供应 | 商品管理 · 采购入库 · 供应商档案 |
| 订单履约 | 订单管理 · 资金中心 · 冷链监控 · 库存预警 · 履约告警 · 库存流水 |
| 营销运营 | 营销模板 · 店铺宣传页 · 活动推荐（含推荐详情，详情不进菜单）· 我的活动 · 评价管理 |
| 智能决策 | 销量预测 · 智能定价 |

### 平台管理端（8 条路由，左侧菜单分 3 组）

| 菜单分组 | 页面 |
|---|---|
| 平台总览 | 运营总览（用户 / 商家 / 商品 / 订单 / 销售额） |
| 用户与商家 | 用户管理 · 优惠券 · 商家审核 |
| 平台监控 | 库存预警 · 介入工单 · 数据分析 · 资金与发票 |

> 三端头部统一挂载**全局消息铃铛**（未读徽标、消息弹层、点击已读并跳转、全部已读、30s 轮询）。

## 三、功能结构图

```
鲜达生鲜 · B2C 生鲜电商平台
│
├─ 👤 用户端（/，13 条路由，横向菜单 5 项）
│   ├─ 首页           hero · 数据带 · 特色功能 · 猜你喜欢（个性化推荐）
│   ├─ 限时促销 ┬ 秒杀（倒计时 / 限购 / 乐观锁防超卖）
│   │           └ 预售（预约 / 乐观扣库存 / 预计发货）
│   ├─ 全部商品       分类树 · 关键词（FULLTEXT ngram）· 新鲜度/冷链/临期筛选 · 排序 · 热销榜
│   ├─ 商品详情       多规格图（AVIF/WebP/JPEG）· 会员价 · 相似推荐 · 评价汇总
│   ├─ 品牌馆         品牌落地页（商家宣传位）
│   ├─ 购物车         失效项分区 · 满额免运费凑单提示 · 勾选结算
│   ├─ 结算           配送日期/时段 · 多券叠加 · 积分抵扣 · 实时试算
│   ├─ 我的订单       状态 Tab · 详情 · SLA 徽标 · 冷链物流时间线
│   ├─ 我的发票       开票记录与状态
│   └─ 个人中心       会员卡（等级/成长值/积分）· 领券中心 · 我的券包 · 地址管理
│
├─ 🏪 商家端（/merchant，18 条路由，菜单 5 组）
│   ├─ 经营概览       统计卡 · 状态分布 · 销售趋势 · 履约 SLA · 图片巡检 · 消息通知
│   ├─ 商品供应       商品 CRUD/上下架 · 采购入库 · 供应商档案
│   ├─ 订单履约       订单/发货 · 资金中心 · 冷链监控（温度曲线）· 库存预警（预计 N 天缺货）· 履约告警 · 库存流水
│   ├─ 营销运营       营销模板（4 套可套用）· 店铺宣传页 · 活动推荐（算法+人工，含详情页）· 我的活动 · 评价回复
│   └─ 智能决策       销量预测（三模型 MAPE 择优）· 智能定价（临期/周转/热度 → 建议折扣）
│
├─ 🛡 平台管理端（/admin，8 条路由，菜单 3 组）
│   ├─ 平台总览       用户/商家/商品/订单/销售额
│   ├─ 用户与商家     用户禁用启用 · 优惠券发放 · 商家审核（通过/驳回）
│   └─ 平台监控       全平台库存预警 · 介入工单 · 数据分析（销售分析 / 经营排行）· 资金与发票
│
└─ 🧠 智能供应链闭环（★ = 本项目的「智能」主线）
        智能推荐 ──▶ 销量预测  ──▶  库存预警  ──▶  智能定价
      （用户偏好+协同过滤）（未来需求量）（预计断货）（建议折扣）
```

**智能闭环说明**：四者为同一条数据链——`sales_daily`（支付成功实时累加）→ 销量预测算出**未来日均需求**；库存预警复用同一口径的日均，把「库存低」升级为「**预计 N 天后缺货**」；智能定价再结合**临期紧迫度 + 可售天数 + 动销热度**给出建议折扣并一键落地为真实折扣；推荐侧则由行为埋点（浏览/加购/下单权重）+ 协同过滤补足「卖什么」的输入。数据自下而上贯通，形成「推荐 → 预测 → 预警 → 定价」的决策闭环。

```mermaid
flowchart LR
    A["销售流水<br/>sales_daily"] --> B["销量预测<br/>三模型 MAPE 择优"]
    B -->|未来日均需求| C["库存预警<br/>预计 N 天后缺货"]
    B -->|未来日均需求| D["智能定价<br/>建议折扣率"]
    E["临期天数<br/>库存周转"] --> D
    F["行为埋点<br/>user_behavior"] --> G["智能推荐<br/>协同过滤"]
    D -->|一键采纳| H["discount_reminder<br/>（前台即时生效）"]
    C -->|处理/补货| A
```

## 四、生鲜特色功能

| 特色 | 实现 |
|---|---|
| 新鲜度分级展示 | `product.freshness_level`：FRESH 生鲜 / COLD 冰鲜 / FROZEN 冷冻 |
| 临期折扣提醒 | 定时任务扫描到期日，按保质期剩余比例自动生成折扣（`discount_reminder`） |
| 冷链配送区域限制 | `delivery_zone` 配置冷链覆盖区 + 地址标记，非冷链区下单冷链商品被拦截 |
| 库存智能预警 | 低于阈值自动生成预警记录（`stock_alert`），商家端处理闭环；并给出「预计 N 天后缺货」（按近 14 天日均） |
| **智能供应链闭环** | `sales_daily` 日销量沉淀 → **销量预测**（三模型 MAPE 择优 + 置信区间 + 补货建议）→ **库存预警**（预计断货）→ **智能定价**（临期/周转/热度 → 建议折扣，一键落地 `discount_reminder`） |
| 履约 SLA | 按时率 / 迟到数 / 在途超时统计，超时自动生成 `sla_alert` 并推站内信，订单级 SLA 徽标 |
| 消息与告警 | 全局铃铛 + `notification` 站内信 + `alert` 通道抽象（Inbox 通道已实现，短信/Webhook 预留扩展点） |
| 秒杀防超卖 | 唯一索引 `(activity_id, user_id)` 防重复 + 行锁/乐观扣库存 |

## 五、目录结构

```
fresh-ecommerce/
├── backend/                  # Spring Boot 后端（端口 8081）
│   └── src/main/java/com/fresh/
│       ├── common/           # Result 统一响应 / JWT / 登录上下文 / 全局异常
│       ├── config/           # MVC/拦截器/加密/自动填充/演示数据初始化
│       ├── controller/       # 接口层（48 个 Controller）
│       ├── service/          # 业务层（预测 / 定价 / 预警 / 秒杀 / 预售 / 物流 / 会员 / 券 / 通知）
│       ├── alert/            # 告警通道抽象（AlertMessage / AlertChannel / AlertDispatcher / Inbox）
│       ├── algorithm/        # 纯函数算法（ForecastModels / PricingRules，配单元测试）
│       ├── mapper/ entity/   # MyBatis-Plus
│       └── interceptor/      # JWT 鉴权拦截器 + @RequireRole
├── frontend/                 # Vue 3 前端（开发端口 5173，/api 代理 8081）
│   └── src/
│       ├── api/              # axios 封装 + 各模块接口（含 behavior / notification）
│       ├── components/       # NotificationBell / LazyImg / BrandLogo
│       ├── layouts/          # 用户端（顶部横向）/ 商家端 / 管理端（侧边分组菜单）
│       ├── router/           # 50 条命名路由（含角色守卫 meta.role）
│       ├── stores/           # Pinia 登录态
│       ├── utils/            # exportCsv（UTF-8 BOM）/ brandPalette / productImage
│       └── views/            # 页面（用户端 15 / 商家端 17 / 管理端 10 / 登录、骑手、403、404 等）
├── sql/                      # schema.sql（53 张业务表建库脚本，由 make_schema.py 从运行库导出）+ 51 个 migration_*.sql 迁移 + seed_demo_data.sql
├── web-preview/              # 零依赖 Node 薄代理（静态托管 frontend/dist，/api 转发 8081）
├── tests/                    # 接口/专项/UI e2e 与 run_all.py 分层编排
├── scripts/                  # publish_preprocess.cjs（发布预处理）、ForecastBacktest、recommend_eval 等
├── tools/                    # 离线规则引擎（供应商主体核验 / 报价预审）+ 确定性单测
├── packaging/                # rebuild / make_schema / 绿色交付包模板
└── docs/                     # 阶段文档、测试报告与论文正文
```

## 六、本地运行

### 方式 A：一键启动（推荐）

项目根目录提供了 `start.bat`（Windows）/ `start.sh`（Linux·macOS），双击或执行即可**自动检查环境 → 启动 MySQL → 启动后端(8081) → 启动前端(5173) → 打开浏览器**：

```bash
# Windows（建议用管理员身份运行，以便自动启动 MySQL 服务）
双击 start.bat
# 或命令行：
start.bat

# Linux / macOS
chmod +x start.sh && ./start.sh
```

> 脚本会优先用 `backend/target/*.jar` 快速启动后端；若没有 jar，则自动 `mvn spring-boot:run` 现场构建（首次需联网下载依赖）。
> 浏览器打开后访问 `http://localhost:5173`。关闭「鲜达-后端 / 鲜达-前端」两个窗口即可停止对应服务。

### 一键演示准备（答辩推荐）

答辩/演示前，双击根目录的 `demo.bat`（或 `seed.bat`）即可**自动刷新满血演示数据**，无需手动敲 SQL：

```bash
# Windows：刷新数据 + 探测后端 + 打开浏览器（推荐，一键搞定）
双击 demo.bat

# 或仅刷新演示数据（不启动服务、可随时重复执行）
双击 seed.bat
```

脚本会自动完成（**三步：建库 → 同步表结构 → 灌演示数据**，全部幂等）：
- **建库**：库或核心表不存在时执行 `sql/schema.sql`（完整版，已含会员/优惠券/积分等全部新表与新列）
- **同步表结构**：依次执行 `sql/migration_*.sql`（旧库升级，脚本已改为可重复执行；`points_ledger` 唯一键只由 `migration_points_ledger_unique.sql` 负责，`migration_d11_points_unique.sql` 已并入并保留为空操作占位）
- **补货缺省商品** + 刷新保质期（避免「到期自动报废」定时任务在演示中途清零库存）
- **重置秒杀/预售活动时间与剩余库存**：场次时间对齐整点（秒杀 1 = 当前整点起 2 小时，秒杀 2 = 紧接下一场），保证任何时刻最多一场「进行中」
- **补充配送中订单**（含冷链物流轨迹）、待支付订单、评价、待审核商家，并修复骑手姓名
- **补充新功能演示数据**：会员等级/积分/成长值、4 张优惠券模板 + 每人券包（含已过期券）、
  站内信（铃铛未读 + 消息中心）、行为埋点（个性化推荐）、近 30 天销量日报（销量预测/热销榜）

> 数据脚本为 `sql/seed_demo_data.sql`，**幂等可重复执行**（演示订单号固定、物流轨迹按节点去重），
> 随时双击 `seed.bat` 即可重置到演示最优状态。数据库连接参数（默认 `root/123456`，库 `fresh_ecommerce`）
> 可在脚本头部 `DB_*` 变量处修改。

### 方式 B：手动分步

```bash
# 1. 建库（首次；schema.sql 自带 CREATE DATABASE + USE，不要带库名参数执行，否则会 DROP 运行库）
mysql -uroot -p123456 --default-character-set=utf8mb4 < sql/schema.sql

# 2. 启动后端（IDEA 或命令行）
cd backend
mvn spring-boot:run          # 端口 8081

# 3. 启动前端
cd frontend
npm install
npm run dev                  # 端口 5173
```

演示账号（**不再内置固定口令**，首次启动自动创建）：
- `user` 消费者 / `shop` 商家 / `admin` 平台管理员

> 初始口令初始化方式（二选一）：
> 1. 启动前设置环境变量 `SEED_DEFAULT_PASSWORD`（强口令，8-20 位且含字母和数字），四个演示账号统一使用该口令；
> 2. 不设置时，每个账号各自随机生成一条 14 位口令，**只在首次创建那一次启动日志里打印**
>    （检索 `[初始化] 账号 admin 未配置初始口令`），登录后请立即修改。
>
> 已有账号不会被覆盖口令；需要重置请直接改库中 `user.password`（BCrypt）或走「忘记密码」短信流程。

> 与原「超市信息管理系统」（8080 / supermarket 库）完全隔离，可同时运行。

### 必需环境变量与运行约定

后端启动时 `JWT_SECRET` 与 `DB_PASSWORD` 缺失会**直接失败**（`application.yml` 已移除内置密钥与弱口令默认值）。`start.bat` / `start.sh` 在本机未设置时会注入本地默认值；绿色包由 `demo.bat` 读取 `config.txt` 注入。

| 变量 | 是否必需 | 默认/示例 | 用途 |
|---|---|---|---|
| `DB_URL` | 否 | `jdbc:mysql://localhost:3306/fresh_ecommerce?...` | 数据库连接串（库名默认 `fresh_ecommerce`） |
| `DB_USERNAME` | 否 | `root` | 数据库账号 |
| `DB_PASSWORD` | **是** | 无（缺失即启动失败） | 数据库口令 |
| `JWT_SECRET` | **是** | 无（缺失即启动失败；HS256 ≥32 字节） | 登录令牌签名密钥 |
| `JWT_EXPIRATION` | 否 | `86400000`（24h） | 令牌有效期（毫秒） |
| `SMS_PROVIDER` | 否 | `mock` | `mock` 只把验证码写入内存（不落日志）；`tencent` / `cloud` 走真实短信 |
| `SMS_ECHO_CODE` | 否 | `false` | 仅 mock 通道有效：设为 `true` 才在发码接口响应里回显验证码（本地演示 / e2e 需要时显式打开） |
| `ALIPAY_APP_ID` / `ALIPAY_PRIVATE_KEY` / `ALIPAY_PUBLIC_KEY` | 否 | 空 | 支付宝网页收款；未配置齐全时通道保持「未开通」 |
| `ALIPAY_GATEWAY` / `ALIPAY_NOTIFY_URL` / `ALIPAY_RETURN_URL` | 否 | 沙箱网关 / 空 / 本机回跳 | 网关地址与回调地址（本地无公网 HTTPS 时 notify 可留空，以查询兜底） |
| `BACKEND_BASE_URL` | 否（仅 web-preview） | `http://127.0.0.1:8081` | 薄代理把 `/api/**` 转发到的 Java 后端地址 |
| `CORS_ALLOWED_ORIGINS` | 否 | 空（默认只放行本机开发源） | 允许跨域的前端源，逗号分隔 |
| `SCHEDULING_POOL_SIZE` | 否 | `4` | `@Scheduled` 调度线程池大小（默认 1 会被长任务堵住） |

> 其他可选集成（`EMAIL_*`、`ALERT_*`、`REDIS_*`、`PAYMENT_MQ_ENABLED`、`IOT_MQTT_ENABLED` 等）默认关闭或走 mock；完整清单见 `backend/src/main/resources/application.yml` 中的 `${...}` 占位。

`spring.main.allow-circular-references=false` 固定为 Spring 的「禁止循环依赖」语义：订单服务拆分出 `OrderStateMachine` / `RefundService` / `DeliveryService` 后已无环，保留此开关是防回潮，**不要改成 `true` 绕过**。

### 方式 C：纯前端演示站（web-preview，薄代理）

`web-preview/` 现在是**薄代理**：只托管 `frontend/dist` 的静态产物，并把 `/api/**` 原样反向代理到 Java 后端（`BACKEND_BASE_URL`，默认 `http://127.0.0.1:8081`），不再维护第二套业务实现（旧 Mock 版已归档到 `web-preview-legacy/`）。后端不可达时静态页照常打开、API 返回 503 结构化 JSON，不白屏也不静默失败。

```bash
npm run build                              # 在 frontend/ 下构建
python packaging/sync_preview_online.py    # 把 frontend/dist 同步到 web-preview 与 web-online（薄代理与后端分离）
cd web-preview && node server.js           # 默认 3000；PORT=3121 PERSIST=0 为回归用隔离实例
```

> **线上站点 = web-preview（薄代理）+ 后端**，不是静态 Mock。后端接口改动不需要再镜像第二套路由；`web-preview/server.js` 只负责静态托管与转发。`tests/preview_phase24_regression.cjs`、`tests/mock_api_e2e.cjs` 等旧版 Mock 专项脚本仍保留在 `tests/`，其断言面向旧 Mock 实现，跑前请确认目标实例；旧实现已归档在 `web-preview-legacy/`，仅作备查。
> 经 WorkBuddy/EdgeOne 分享网关访问时：网关按 `?sharecode=` 逐请求鉴权，首个带码请求会写入 `__wb_rsc` cookie 供后续 XHR 使用；网关会覆盖 `Authorization` 头，所以登录态要用 `token=` cookie，不能用 Bearer。

#### 当前分支的 Mock 演示后端与「源 → 产物」同步

本分支的 `web-preview/` 除静态托管外还带一套零依赖 Mock 实现（`server.js` + `lib/` + `routes/` + `data/seed.js`），是**唯一源**；`web-online/` 由 `scripts/publish_preprocess.cjs` **单向镜像**生成（`lib/`、`routes/` 全量覆盖并删除多余文件，`data/` 只点名同步 `seed.js`，`state.json` 这类运行数据不会被碰）。因此**只改 `web-online/` 会被下次同步静默回退**；脚本已加漂移守卫：产物侧手改与上次同步留痕（`web-online/data/sync-manifest.json`）不符时直接失败，确认丢弃才加 `--force-sync`（会写 `web-online/data/sync-drift.log`）。

Mock 侧频控相关环境变量：

| 变量 | 默认 | 用途 |
|---|---|---|
| `WRITE_RATE_LIMIT` | `120` | 全局写接口窗口内最大次数（POST/PUT/DELETE/PATCH） |
| `WRITE_RATE_WINDOW_MS` | `60000` | 频控滑动窗口（毫秒） |
| `TRUST_PROXY` | 未设 | **只有设为 `1` 才读 `X-Forwarded-For` 第一跳**作为频控维度。直连部署不要开，否则伪造该头即可换桶绕过；WorkBuddy/EdgeOne 等反代后面才开启 |

## 七、当前进度

**基础能力**
- [x] 后端骨架：认证（注册/登录/JWT）、统一响应、全局异常、自动填充、演示账号
- [x] 数据库 53 张业务表设计并初始化（679 字段，51 个增量迁移脚本）
- [x] 前端骨架：登录/注册、用户端布局、首页（特色功能展示）
- [x] 商品模块：分类树、列表（分类/关键词/新鲜度/冷链/临期折扣筛选 + 排序）、详情（商家/折扣/相关推荐）、热销榜
- [x] 购物车：加购（合并数量/库存上限）、改数量/勾选、删除、带折后价与小计
- [x] 收货地址：增删改查、默认地址、冷链区域标记
- [x] 下单 + 模拟支付：两种下单模式、库存校验、冷链区域拦截、金额快照、mockpay 二维码、支付幂等、订单取消、30 分钟超时自动取消
- [x] 订单中心：状态 Tab 列表、详情（进度条/明细/金额/收货信息）、待支付倒计时
- [x] 秒杀：活动列表/详情（进行中/即将开始/已结束 + 倒计时 + 抢购进度）、限购校验（唯一索引防重）、乐观扣库存防超卖
- [x] 预售：预售价 + 预计发货时间 + 限购 + 乐观扣库存，`order_type=PRESALE`
- [x] 评价系统：已购且已收货可评、每订单明细限一次、汇总（平均分/好评率/星级分布/昵称脱敏/匿名）
- [x] 物流轨迹：发货（PAID→SHIPPED + 轨迹节点 + 冷链温度）、定时推进、订单详情时间线
- [x] 库存智能预警：低库存定时扫描、商家/管理员查看与处理、大闸蟹低库存演示样本
- [x] 商家端后端（MerchantConsole）：本店商品 CRUD/上下架、订单、经营概览、销售趋势；按 merchantId 隔离
- [x] 管理端后端（AdminConsole）：用户分页/禁用启用、商家审核、平台运营总览
- [x] 商家入驻审核指引：新增 `GET /api/merchant/shop/status` 状态查询，前端未审核态整页引导（审核中 / 驳回原因 + 三步操作 + 刷新状态免重登）
- [x] **产品完整性加固（同类缺口系统修复，2026-10-21）**：针对「状态存在但前端未优雅承接 → 用户卡死/原始报错」一类缺陷系统排查并修复 8 处——① 404 兜底页 `NotFound.vue` + 路由 catch-all；② 商家「定价」死链 `/merchant/pricing` 改 `/merchant/dynamic-pricing`；③ 商家守卫失败态不再 `catch` 置 null 放行，改为整页「校验失败 + 重新校验」；④ 店铺状态 `NONE` 新增分支引导（「尚未提交入驻」）；⑤ 401 透传真实文案，禁用账号/未登录不再误报「登录已过期」；⑥ 后端原始报错经 `sanitizeMessage` 友好化（如「接口不存在」→「请求的资源不存在，请刷新后重试」）；⑦ 列表/购物车重复 `toast` 去重，统一由 `request.js` 提示；⑧ 购物车/通知禁用按钮包 `el-tooltip` 解释不可点原因
- [x] 角色路由守卫 + 登录按角色跳转：MERCHANT→/merchant/dashboard，ADMIN→/admin/dashboard，越权统一返回 code 403
- [x] 修复 MyBatis-Plus 分页拦截器缺失（`PaginationInnerInterceptor`），此前 selectPage 的 total 恒为 0
- [x] 库存预警列表页（商家端）：「日均销量」「预计断货」列，商家概览可点击直达

**智能主线（★）**
- [x] **销量预测**：`sales_daily` 日汇总 + 三模型（移动平均 / Holt / Holt-Winters 周期 7）按 MAPE 择优，输出未来 7/14 天 + 95% 置信区间 + 补货建议（实测采用 Holt-Winters，MAPE 2.58%）
- [x] **智能定价**：`DynamicPricingService` 规则引擎（临期紧迫度 + 可售天数 + 动销热度 → 建议折扣率），支持单条/全部采纳与撤销，前台即时生效
- [x] **用户端智能推荐**：`GET /api/products/recommend` 打分排序（同分类 + 同新鲜度 + 冷链一致 + 价格相近 + 热销 + 用户偏好 + 临期加权 + 行为权重 + 协同过滤），返回推荐理由
- [x] **协同过滤**：物品共现（我近 90 天交互 → 邻居用户 → 邻居热购），理由「相似用户也买」

**专业化迭代（第一 ~ 十八批，详见 `docs/电商专业性代码级优化方案.md`）**
- [x] 图片懒加载 + 失败兜底（`LazyImg`）、购物车失效项显式处理、推荐结果 60s 缓存
- [x] 配送时段选择、满额免运费凑单、搜索同义词扩展 + 无结果建议
- [x] **促销与会员体系**：优惠券（模板/领取/券包/核销，含 800ms 频控防刷）、会员等级与会员价、积分获取与抵扣、优惠叠加引擎（会员价 → 券 → 积分，上限 50%）、下单频控
- [x] Element Plus 按需引入（构建 11s，去掉全量 chunk）
- [x] 商品图多规格派生（AVIF / WebP / JPEG × 300/600，苹果原图 325KB → 300px WebP 6.9KB）
- [x] 搜索相关性排序（完全匹配 > 前缀 > 包含 > 副标题 > 同义词分档）
- [x] 行为埋点（`user_behavior`，5 分钟去重，VIEW/CLICK=1 / CART=3 / ORDER=5）接入推荐
- [x] 履约 SLA 统计 + 超时告警闭环（`sla_alert` 定时扫描 → 站内信 → 处理归零）+ 订单级 SLA 徽标
- [x] 图片质量巡检（尺寸/比例/体积合规率）
- [x] 上传强校验 + 自动裁剪 1:1 + 逐级降质（≤1MB）
- [x] 多券叠加（同类取最优、满减与折扣可叠、总额封顶）
- [x] FULLTEXT ngram 中文检索（≥2 字走 MATCH，单字退回 LIKE）
- [x] 站内信推送（`notification`，bizNo 幂等）
- [x] **全局铃铛**：`NotificationBell`（未读徽标 >99 显示 99+、弹层列表、点击已读并跳转、全部已读、30s 轮询 + 页面可见性感知 + 连续 3 次失败停轮询），三端头部统一挂载
- [x] **告警通道抽象**：`AlertMessage` / `AlertChannel`(SPI) / `AlertDispatcher`（扇出、`event_key+channel` 幂等、白名单驱动、单通道异常隔离、全程不抛）+ `InboxAlertChannel` + `alert_dispatch_log`

**UI 结构优化（2026-10-19）**
- [x] **菜单分层**：商家端 14 个平铺项 → 5 组；管理端 5 项 → 3 组；用户端秒杀/预售合并为「限时促销」子菜单。切到某分组内页面时该组自动展开（用 `open(index)` + watcher，避免 `:key` 重挂载闪屏）；移动端（≤768px）侧栏折叠为 64px 图标栏 + 浮层子菜单
- [x] **页面溢出治理**：27 条路由量化检测（`tests/page_overflow_check.cjs`），控制台 19 页中 17 页溢出归零（其余为底部十余像素余量）；表格页统一 flex-fill + 表内滚动 + 分页常驻，长页面改页签化或客户端分页；商城浏览页保持自然滚动
- [x] 修复 `el-aside :width` 传数字导致宽度失效（EP 用 CSS 变量，须传 `'64px'/'220px'` 带单位字符串）

## 八、测试与工程化

### 目录约定

```
fresh-ecommerce/
├── backend/src/test/java/com/fresh/algorithm/   # 算法单元测试（纯函数，无需数据库）
│   ├── ForecastModelsTest.java                  # 销量预测三模型
│   └── PricingRulesTest.java                    # 动态定价规则
├── tests/
│   ├── api_e2e.py                               # 接口端到端回归（零依赖，脚本内 55 处 check）
│   ├── scenario_business.py                     # 业务场景回归（76 项，内置频控等待重试）
│   ├── auth_register_captcha.py                 # 注册与验证码专项（41 项）
│   ├── refund_e2e.py                            # 退款闭环专项（33 项）
│   ├── p1_lifecycle_e2e.py                      # 订单生命周期专项（52 项）
│   ├── p2_gap_e2e.py                            # 业务缺口专项（96 项）
│   ├── p3_capability_e2e.py                     # 能力补全专项（71 项：部分退款/结算提现/发票/注销）
│   ├── p24_boolean_coercion_e2e.py              # 布尔入参容错专项（17 项：true/false ↔ 1/0）
│   ├── probe_fresh_install.py                   # 干净库安装验收（14 项）
│   ├── concurrency_stress.py                    # 并发抢购压测
│   ├── ui_flows.cjs                             # UI 端到端业务流程（13 项）
│   ├── ui_sweep.cjs                             # 三端 29 路由逐元素遍历
│   ├── ui_isolated_recheck.cjs                  # 遍历异常项孤立复检
│   ├── page_overflow_check.cjs                  # 27 路由溢出量化（截图 + JSON 报告）
│   ├── shots_full_sweep.cjs                     # 45 张全流程截图采集
│   ├── notification_bell_shots.cjs              # 铃铛交互实拍（桌面 + 移动）
│   ├── menu_layering_shots.cjs                  # 菜单分层 + 移动端折叠实拍
│   └── README.md                                # 测试说明
├── .github/workflows/ci.yml                     # CI：后端单测 + 前端构建/规范
├── .editorconfig
└── frontend/.eslintrc.cjs · .prettierrc.json
```

### 快速运行

```bash
# 后端单元测试（不启动容器、不连数据库，秒级完成）
cd backend && mvn test

# 接口端到端回归（需后端已在 8081 运行）
# 跑前建议先读 .trae/skills/fresh-ecommerce-e2e/SKILL.md：环境变量、10s 下单频控、冷链采样残留清理
python tests/api_e2e.py
python tests/member_day_repurchase_e2e.py
python tests/cold_chain_recoverable_e2e.py

# 前端规范
cd frontend && npm install && npm run lint
```

详见 [`tests/README.md`](tests/README.md)。

### 本地验收结果

> 下表为**历史记录**（最后一次全量整理于 2026-11-04）。本轮文档同步只复跑了后端单元测试：`mvn -B test` → **Tests run: 400, Failures: 0, Errors: 0, Skipped: 0**（74 个测试类）。e2e 行未复跑，计数以脚本内 `check` 为准，不代表本次实测。

| 项目 | 命令 | 结果 |
|---|---|---|
| 后端单元测试 | `mvn test` | ✅ **Tests run: 400, Failures: 0, Errors: 0, Skipped: 0**（74 个测试类，覆盖订单状态机、整单取消、退款、提现、登录限流、算法等） |
| 接口端到端回归 | `python tests/api_e2e.py` | 历史记录 PASS / FAIL 0（脚本内 55 处 `check`，本轮未复跑） |
| 业务场景回归 | `python tests/scenario_business.py` | ✅ **PASS 76 / FAIL 0**（内置频控等待重试） |
| 注册与验证码专项 | `python tests/auth_register_captcha.py` | ✅ **PASS 41 / FAIL 0** |
| 退款闭环专项 | `python tests/refund_e2e.py` | ✅ **PASS 33 / FAIL 0** |
| 订单生命周期专项 | `python tests/p1_lifecycle_e2e.py` | ✅ **PASS 52 / FAIL 0**（售后窗口 / 自动确认 / 审核超时） |
| 业务缺口专项（P2） | `python tests/p2_gap_e2e.py` | ✅ **PASS 96 / FAIL 0**（商家关单 / 支付前校验 / 通知 / 积分等级 / 搭配购 / 商家售后处理 / 分页边界 / 路由语义 / 安全响应头 + 接口 no-store / 静态缓存与图片 MIME / 质检报告上传与整改提醒 / 售后凭证上传回读） |
| 能力补全专项（P3） | `python tests/p3_capability_e2e.py` | ✅ **PASS 71 / FAIL 0**（部分退款 / 商家结算提现 / 电子发票 / 账号注销） |
| 布尔入参容错专项（P24） | `python tests/p24_boolean_coercion_e2e.py` | ✅ **PASS 17 / FAIL 0**（true/false 映射 1/0，非法值 400） |
| UI 端到端流程 | `node tests/ui_flows.cjs` | ✅ **PASS 16 / FAIL 0**，console error 0 |
| UI 全站遍历 | `node tests/ui_sweep.cjs` | ✅ 29 路由 / 507 元素 / 395 点击，页面级 JS 错误 **0**（3 处预存点击超时误报，与完整性加固无关） |
| 多实例共享吊销 | `python packaging/demo_multi_instance.py` | ✅ **16/16**（memory vs redis 对照，见注） |
| 控制台页面溢出 | `node tests/page_overflow_check.cjs` | ✅ 19 个控制台页面整页溢出全部 **0px** |
| 干净库安装 | `python tests/probe_fresh_install.py` | ✅ 14 项断言全通过 |
| 旧 Mock 演示后端专项（已归档，历史） | `node tests/preview_phase24_regression.cjs http://127.0.0.1:3121` | 历史记录：通过 29 / 失败 0（供应商资质准入「建单+入库」双入口拦截与补证放行 + 冷链订单/运单温度绑定 + 批次 FEFO 视图） |
| 旧 Mock 演示后端接口全量覆盖（已归档，历史） | `node tests/mock_api_e2e.cjs http://127.0.0.1:3121` | 历史记录：通过 246 / 失败 0（面向旧 Mock；现 `web-preview` 已改为薄代理，不再适用） |
| 旧 Mock 演示后端未覆盖接口补测（已归档，历史） | `node tests/uncovered_endpoints_e2e.cjs http://127.0.0.1:3122` | 历史记录：通过 62 / 失败 0 |
| 旧 Mock 演示后端 UI 遍历（已归档，历史） | `node tests/interaction_traversal.cjs http://127.0.0.1:3121` | 历史记录：通过 96 / 失败 0（101 项判定） |
| 旧 Mock 演示后端业务场景回归（已归档，历史） | `node tests/journey_regression.cjs http://127.0.0.1:3121` | 历史记录：通过 33 项断言 / 失败 0 |
| 演示开场前置检查 | `node tests/demo_preflight.cjs http://127.0.0.1:3121` | ✅ **PASS 15 / WARN 1 / FAIL 0**（购物车按种子基线 `1x1+3x1` 判定，不再要求「空车」） |
| 阶段 2/4 界面证据（需本机浏览器） | `BASE=http://127.0.0.1:3121 node tests/ui_phase24_shots.cjs` | ✅ **通过 7 / 失败 0**，页面 JS 错误 0，截图落 `docs/ui-audit/preview-phase24/` |
| 前端构建 / 规范 | `npm run build` · `npm run lint` | ✅ 构建通过 · **0 error / 0 warning** |

> **ESLint 与 Prettier 的分工**：ESLint 只管「可能引发 bug」的规则（未使用变量、组件名、模板结构），所有**排版类**规则一律 `off` 交给 Prettier，避免两者互相打架。

> 国内网络安装依赖建议走镜像：
> `npm install --registry=https://registry.npmmirror.com`（默认 registry 在国内常超时）。

### 关键设计取舍（答辩可能被问）

| 取舍 | 说明 |
|---|---|
| 鉴权用注解而非 Spring Security | 项目只需「登录 + 三种角色」，自研 `@RequireRole` + 拦截器更轻、更直观；越权统一返回业务码 403 与中文提示（`ForbiddenException` 经 `GlobalExceptionHandler` 转 `Result.error(403, ...)`） |
| 缓存用进程内 `SimpleCache` 而非 Redis | 单实例部署下无需额外中间件；接口形态与 Redis 一致，未来多实例时可直接替换实现 |
| 令牌吊销默认内存、可一键切 Redis | `TokenBlacklist` 双实现由 `token.blacklist.store` 选择：默认 `memory`（零依赖）；多实例只改环境变量 `TOKEN_BLACKLIST_STORE=redis`，吊销即时全局生效。单机跑 A/B 两个 JVM 即可复现，见 `docs/多实例演示说明.md` |
| 取消/退款三条入口共用一套原子核心 | 用户取消、商家关单、系统超时取消都收敛到 `doCancel` / `cancelPaidUnshipped` / `executeRefundCore`，资产回退与 CAS 幂等只有一份实现；差异仅在准入条件（已发货一律拒绝，转退款审核） |
| 部分退款「不改订单状态」而非拆单 | 退掉其中几件时订单仍按原流程发货/完成，只累计 `partial_refund_amount` 并回补对应行的库存与销量；避免拆单带来的运费/优惠重算与对账复杂度，也符合「一箱里坏了两件」的生鲜实况 |
| 结算用「唯一键 + 原子累加」而非读改写 | `merchant_settlement(order_no, type, refund_no)` 唯一键即幂等闸门，插成功才 `balance = balance + X`；并发确认收货不会重复入账，退款冲回用 `GREATEST(x-n,0)` 兜底不出现负余额 |
| 提现申请即冻结 | 申请时 `balance → frozen_balance`，审核通过才真正离开平台，驳回则解冻退回；避免同一笔钱被重复提现 |
| 发票一单一票 + 退款自动红冲 | 票面金额恒等于「实付 − 已退款」，订单退款时原票自动置 CANCELLED，用户可按剩余金额重开；保证票面不超过真实付款这一税务底线 |
| 注销用匿名化而非物理删除 | `status=2` + 手机号/邮箱/头像清空 + 用户名 `del_` 前缀 + 密码置随机 + 令牌吊销；交易凭证按法定年限保留但不再关联可识别身份（个保法「删除权」的通行实现） |
| 算法抽为纯函数类 | `ForecastModels` / `PricingRules` 不依赖数据库，可被单元测试直接覆盖，也便于调参 |
| 导出用前端 CSV 而非后端 POI | 免引入 Excel 依赖、免服务端文件流；CSV 加 UTF-8 BOM 后 Excel 双击即可正确显示中文 |
| 删除 Quartz | 三处定时任务均为简单固定间隔扫描，Spring 自带 `@Scheduled` 已足够，去掉依赖同时省掉 11 张空表 |
| 告警走通道抽象而非直连 | `AlertDispatcher` 扇出 + 幂等 + 异常隔离，新增短信/Webhook 只需实现 `AlertChannel`，业务代码不动 |
| 菜单用 `open()` 而非 `:key` 重挂载 | EP 的 `initMenu` 只在挂载时执行，路由切换不会自动展开分组；`:key` 重挂载会闪屏，改用组件 expose 的 `open(index)` |
| 溢出治理用「表内滚动」而非全站分页 | 表格页让卡片撑满可视区、`el-table max-height="100%"` 内部滚动、分页常驻右下角，头部筛选条件始终可见 |

## 九、系统边界（哪些是模拟、哪些是真跑）

答辩现场最容易被追问的是「这个功能是不是真的」，所以把边界一次性写清（逐行含实现程度、可验证位置与接入真实系统的改动量，见 `docs/毕设论文/论文正文.md` 第 5.5 节）：

| 外部系统 | 当前形态 |
|---|---|
| 支付 | 网关回调与签名以 MOCK 通道替代，订单状态机与对账字段走真实逻辑 |
| 物流轨迹 | 由定时任务按节点推进（`logistics.progress-interval-ms`），非真实运单回传 |
| 冷链温度 | `IOT_MOCK` 采样器 + MQTT 订阅入口（MQTT 默认关闭），曲线与超温拦截为真实判定 |
| 骑手运力 | `IDLE→DISPATCHED→BUSY→IDLE` 状态机为真实占用与释放，非 GPS 调度 |
| 短信 / 邮件 | 走 `AlertChannel` SPI，Inbox 通道已落地，短信/Webhook 为扩展点 |
| 发票 | 一单一票 + 退款红冲为真实账逻辑，未对接税务开票平台 |
| 销量预测 | 三模型 MAPE 择优是真算：滚动原点回测留出 MAPE 1.38%，与「窗口内平均」口径 19.67% 分开标注 |
| 推荐 | 协同过滤与热度基线的留一法 HR@K 实测**无提升**（97.44% vs 97.44%），如实写进论文而非只报好看的那档 |

> 一句话口径：**证明的是能力，不是温度**——外部系统以可替换的适配层接入，业务链路与数据正确性由本系统自己扛。
