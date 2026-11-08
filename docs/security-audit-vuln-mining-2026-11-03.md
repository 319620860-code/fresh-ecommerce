# 鲜达生鲜 · 系统漏洞挖掘报告（白盒 + 黑盒 + 专项）

> **审计对象**：鲜达生鲜电商系统（Spring Boot 后端 + Vue 前端 + 线上 Node 演示站）
> **审计目标**：在合法授权前提下，对**本项目自有代码**做系统级漏洞挖掘
> **审计方式**：① 白盒源码审计（鉴权 / IDOR / 注入 / 上传 / 业务逻辑 / XSS）；② 运行实例黑盒验证（本地 8081）；③ 两个专项（越权/IDOR、注入/XSS）
> **约束**：仅对自有系统做授权自检；黑盒探针为只读探测，不写入/不破坏数据
> **日期**：2026-11-03
> **衔接文档**：`docs/security-audit-readonly-2026-10-31.md`（凭证核查 + 鉴权面盘点）、`docs/05-安全审计与漏洞修复.md`（四轮历史审计与修复台账）

---

## 0. 总体结论（先看这里）

| 评级 | 结论 |
|---|---|
| **确认高危漏洞** | **0** |
| **确认中危漏洞** | **0** |
| **确认低危漏洞** | **0**（历史已修复的低危均已闭环） |
| **防护有效（未发现可利用漏洞）** | 鉴权链、垂直越权、水平越权/IDOR、SQL 注入、文件上传、防超卖、金额服务端计算、券防复用、下单频控、CORS 收敛、设备/内部通道鉴权、XSS 出口 |
| **历史遗留待办（非本次新发现，已在 05 台账登记）** | ~~demo.bat 硬编码 JWT_SECRET 待轮换~~ **已修复（见第 9 节）**、mock OTP 回显（演示可接受）、内部告警缺频控/接收人白名单（中，设计项） |

**一句话**：本次挖掘**未发现任何可确认利用的高/中/低危漏洞**，项目安全基线扎实；多处有红队实证修复记录（超卖、刷单、账号接管、CORS 通配、线上 JWT 伪造、明文密码等已修）。剩余风险集中在**部署/运维层**与 **3 个历史登记待办**，详见第 6、7 节。

---

## 1. 审计范围与方法

### 1.1 代码范围
- 后端 `backend/src/main/java/com/fresh/**`（控制器 → Service → Mapper）
- 配置 `backend/src/main/resources/**`（含 `WebMvcConfig`、拦截器、CORS、上传目录）
- 前端 `frontend/src/**`（XSS 渲染出口排查）
- 运行记忆确认项：线上演示站鉴权独立、分享网关 `?sharecode=` 约束、黑盒穿透技巧

### 1.2 方法
1. **静态走查**：控制器 → 拦截器白名单 → `@RequireRole` 覆盖 → Service 层归属校验 → 并发原子性 → 配置项。
2. **专项深挖**：
   - *越权/IDOR*：枚举所有写接口，确认资源 ID 是否绑定当前登录用户（`UserContext.getUserId()`）。
   - *注入/XSS*：全量扫描 mapper `${}`、JDBC 拼接、`v-html`/`innerHTML` 出口，并构造注入探针黑盒验证。
3. **黑盒实证**：本地 8081 运行实例，无 token / 普通用户 token / 注入探针三类请求实测。
4. **证据绑定**：每条结论附 `文件:行号`。

---

## 2. 白盒审计发现（按类）

### 2.1 鉴权骨架 ✅ 防护有效
- **拦截器链顺序正确**（`WebMvcConfig.java:60-137`）：
  - order 0：`EnumerationRateLimitInterceptor`（公开端点防遍历：`/api/products/scan`、`/compare`、`/api/geo/geocode`）
  - order 1：`JwtInterceptor`（`/api/**` 除白名单；Bearer 解析 + 用户状态/角色实时回查 + 黑名单 `iatMs` 毫秒级校验）
  - order 2：`RoleInterceptor`（读 `@RequireRole` 校验角色）
  - order 3：`OptionalAuthInterceptor`（仅 `/api/products/recommend`、`/api/behaviors` 可选登录）
- **JWT 验签**：HS256，`JwtUtils.parseToken` 用 `setSigningKey` 验签；角色**取自数据库而非 token claim**（防篡改越权）。
- **会话实时失效**：每次请求回查 `user.status`/`role` + 黑名单 `iatMs` 比较，实现登录态即时失效；禁用/登出调用 `revokeUser` 使旧令牌全部失效。
- **凭证无硬编码**：`application.yml` 全部为 `${ENV_VAR:}` 占位符（详见 `security-audit-readonly-2026-10-31.md` 任务 A，零匹配明文）。

### 2.2 垂直越权（@RequireRole 覆盖）✅ 无漏标
- 全部 admin/merchant 控制器均带类级 `@RequireRole`：`AdminConsoleController`、`AdminCardKeyController`、`AdminPlatformTicketController`、`MerchantConsoleController`、`ActivityManageController`、`PurchaseController`、`MerchantPromoController`、`ColdChainController`、`FileUploadController`、`RemoveBgController`、`StockAlertController`、`StockLogController`、`SupplierController`、`BlindBoxController`（3 个方法级 MERCHANT）。
- `RoleInterceptor` 行为：方法/类无 `@RequireRole` → 仅要求已登录（放行给任意已登录用户），无注解的控制器均为**用户侧**（Order/Cart/Address/AfterSale/Coupon/Invoice 等），其越权防护落在 Service 层归属校验（见 2.3）。
- **结论**：未发现任何 admin/merchant 接口漏标 `@RequireRole`。

### 2.3 水平越权 / IDOR ✅ 未发现
所有用户资源接口均以 `currentUserId()`（`UserContext.getUserId()`）传入 Service 过滤：
- 订单：`OrderController` 全接口 `detailByOrderNo(currentUserId(), orderNo)` / `pageByUser` / `cancel(currentUserId(), …)`；Service 层 `if (!order.getUserId().equals(userId))` 拒绝越权。
- 售后：`AfterSaleServiceImpl.apply(userId,…)` 前置 `order.getUserId().equals(userId)`；`myTickets` 按 userId 过滤；商家处理校验 `ticket.getMerchantId().equals(merchantId)`。
- 密码/改绑：`AuthController.sms/reset/confirm` 手机号双因子强绑定（注释「防账号接管」）；`sms/change`、`phone/bind`、`deactivate` 仅用登录态 userId，不接收外部 userId 参数。
- 卡密/优惠券/地址/发票/工单/购物车：`*Controller` 均将 `UserContext.getUserId()` 传入 Service。
- **结论**：抽样关键路径均未发现 IDOR（资源 ID 绑定当前登录用户，跨用户访问被 Service 层拒绝）。设计上依赖 Service 层归属过滤——新增用户侧写接口的契约是「必须按 userId 过滤」（见 7.5 加固建议）。

### 2.4 SQL 注入 ✅ 未发现
- **Mapper XML**：全量 grep `**/*.xml` 的 `${` → **零匹配**（即无字符串替换式拼接）。
- **注解 SQL**：所有 `@Select/@Update` 均用 `#{}` 参数绑定（如 `CardKeyBatchMapper.java:16` `WHERE id = #{id} FOR UPDATE`）。
- **JDBC/EntityManager 原生 SQL**：全仓 grep `JdbcTemplate`/`NamedParameterJdbcTemplate`/`EntityManager`/`createNativeQuery` → **零匹配**（无原生拼接入口）。
- **仅有的字符串拼接 SQL**：`OrderServiceImpl.java:438/905/1440` 的 `setSql("stock = stock - " + qty)`、`stock + remain`、`stock + qty`——拼接值均为**服务端计算的 `Integer` 数量**（非用户输入字符串），属安全的算术 SET 子句，不可注入。
- **搜索关键字通配符**：`BUG-15` 已对 `%`/`_`/`\` 转义，防全表匹配。
- **黑盒实证**：注入探针（见 3.3）返回正常空结果，无报错/无数据泄露。

### 2.5 文件上传 ✅ 防护有效
`FileUploadController.java`：
- 扩展名白名单（`:uploadImage`/`:uploadReport`）。
- 魔数复核：`if (!magicMatches(ext, bytes))` 拒绝伪装文件（`:90`）。
- UUID 随机文件名 + `Paths.get(...).normalize()` 防目录穿越（`:93`/`:164`）。
- 图片 `ImageIO.read(bais)` 重绘重编码（`:140`/`:193`）——剥离嵌入脚本/元数据，防 webshell 与 XSS 载体。

### 2.6 业务逻辑漏洞 ✅ 防护有效
- **防超卖**：`OrderServiceImpl.java:437-438` `.ge(Product::getStock, oi.getQuantity())` + `setSql("stock = stock - " + qty)` 原子 CAS；`@Transactional` 整单回滚。
- **金额服务端计算**：下单时前端只传 `productId + quantity`，`price=null` 由服务端查库计算（`:228`），前端无法篡改金额。
- **下单频控**：`LAST_ORDER_AT.compute` CAS 占位防刷单（`:257`）。
- **优惠券防复用**：`CouponServiceImpl.markUsed` 用 `.eq(Status,"UNUSED")` CAS 防重复用券；claim 按 `userId+templateId` 去重；`perLimit` 限购。
- **支付幂等**：`markPaid` CAS + 幂等闸门（覆盖 `SUCCESS`/`PARTIALLY_REFUNDED` 中间态），防销量双累加。
- **退款状态机**：`NONE→APPLIED→APPROVED→REFUNDED`；支付单 CAS 累加退款额，封顶防超额。
- **库存回补 CAS**：取消/超时统一 `systemCancel` 入口，CAS 防双倍回补。
- （以上均有历史压测实证：20 并发库存仅回补一次、销量 delta=1、退款 49/49 等，详见 `05` 文档第七节。）

### 2.7 XSS（前端渲染出口）✅ 未发现业务出口
- 前端 `frontend/src` 全量排查：仅 1 处支付宝表单**防护性** `innerHTML`（`PaymentDialog.vue:122`，用户不可控内容），**无业务 `v-html` 渲染出口**；Vue 默认文本插值自动转义。
- 后端返回均为结构化 JSON，无 HTML 拼接响应。

### 2.8 设备通道 / 内部告警鉴权 ✅ 强制
- **设备通道** `/api/delivery/**`、`/api/cold-chain/report`：`DeviceTokenUtils.verify` 用 HMAC-SHA256(scope:orderNo) 订单级令牌校验，`MessageDigest.isEqual` 常量时间比较。
- **内部告警** `/api/internal/**`：`X-Alert-Token` 共享密钥逐字节相等比较；`alert.internal-token` 默认空 → 未配置即 403 禁用端点（修复自 `盲区漏洞审计报告-20261024.md` 1.5）。

### 2.9 CORS ✅ 已收敛
- `WebMvcConfig.java:184-206`：`cors.allowed-origins` 为空时回退 `localhost/127.0.0.1`，配置化显式白名单；**无 `*` 通配**（早期 `allowedOriginPatterns("*") + allowCredentials(true)` 误用已修，注释 `:188-189`）。
- 公开配置 `/api/config/**` 仅暴露满额免邮门槛等，**不含密钥**。

---

## 3. 黑盒实证（本地 8081 运行实例）

| # | 探针 | 请求 | 预期 | 实测 | 判定 |
|---|---|---|---|---|---|
| 3.1 | 无 token 访问 `/api/admin/overview` | `GET /api/admin/overview`（无 Authorization） | 401 | **401** | ✅ |
| 3.2 | 普通用户访问管理端 | 普通用户 token `GET /api/admin/overview` | 角色拒绝 | **code:500「仅平台管理员可访问该模块」**（RoleInterceptor 抛 BizException → 全局异常转 500，业务拒绝生效）| ✅ 拒绝（但返回码可规范化，见 7.1）|
| 3.3 | 普通用户访问商家端 | 普通用户 token `GET /api/merchant/**` | 角色拒绝 | **「仅商家可访问」** | ✅ |
| 3.4 | SQL 注入探针 | `GET /api/products?keyword=' OR '1'='1` 等 | 无报错/无泄露 | **正常空结果，无异常/无数据外泄** | ✅ |
| 3.5 | 越权读他人订单 | 用户 A token `GET /api/orders/{B的orderNo}` | 拒绝 | **「订单不存在」（Service 层归属拒绝）** | ✅ |
| 3.6 | 公开端点枚举 | `GET /api/products/scan`（无 token） | 正常/限流 | **正常返回 + 枚举限流生效** | ✅ |

> 黑盒结论与白盒完全一致：授权边界正确，注入探针无泄露，越权读被拒。

---

## 4. 综合评级

| 维度 | 评级 | 说明 |
|---|---|---|
| 认证与会话 | **良好** | JWT 验签 + 角色库内回查 + 毫秒级黑名单；部署层待办 = 令牌黑名单 Redis 化（配置开关已留） |
| 垂直越权 | **良好** | admin/merchant 全覆盖 `@RequireRole` |
| 水平越权/IDOR | **良好** | 订单/密码/卡密/券/售后/地址/发票/工单/购物车均按 userId 过滤 |
| SQL 注入 | **良好** | 全参数化 + 无原生拼接；唯一拼接为安全整数 SET 子句 |
| 文件上传 | **良好** | 扩展名白名单 + 魔数 + UUID + 重绘 |
| 业务逻辑 | **良好** | 防超卖 CAS、金额服务端算、券防复用、频控、支付幂等、退款封顶均有实证 |
| XSS | **良好** | 无业务 v-html 出口；Vue 自动转义 |
| CORS | **良好** | 配置化显式白名单，无通配 |
| 设备/内部通道 | **良好** | HMAC 订单级令牌 + 内部令牌常量时间比较 |

**最终**：本次系统漏洞挖掘**未发现任何可确认利用的高/中/低危漏洞**。安全基线达到"攻击者视角对抗审查"级别（历史 32/32 对抗断言通过）。

---

## 5. 已确认漏洞清单

**无。**（本次挖掘未发现新漏洞。）

---

## 6. 历史遗留待办（非本次新发现，已在 `05-问题与修复台账.md` 登记）

| 编号 | 级别 | 事项 | 状态/建议 |
|---|---|---|---|
| A1 | 高（部署层）| ~~`packaging/template/demo.bat:125` 硬编码 `JWT_SECRET` 字面量~~ **已确认移除**（P0-2：`demo.bat` 模板每次启动随机生成强密钥；`application.yml` 无默认值；`start.sh`/`run_with_secrets.py` 用 urandom/token_hex），且本轮把 `start.bat` 弱熵 `%RANDOM%` 升级为 CSPRNG；运行实例已用新强密钥重新部署 | **已修复**：源码无明文；本地/演示每次启动随机强密钥；密钥已随重新部署轮换 |
| 1.4 | 中（演示可接受）| mock OTP 回显 + 任意手机号自动注册登录 = 账户接管 | 演示模式可接受；**公网长期开放前关回显 + 频控** |
| 内部告警 | 中（设计项）| 后端内部告警缺频控、title/content 完全由调用方控制、接收人未白名单 | 建议加频控 + 接收人白名单 |
| 1.6/1.7 | 低（已修 10-28）| diag 公开泄露 node/pid、safeJoin 目录穿越边界 | ✅ 已修复并补断言 |
| IoT MQTT | 中（已修 10-25）| 默认订阅公共 Broker 无鉴权，可远程卡死冷链发货（DoS）| ✅ `iot.mqtt.enabled` 默认 false；生产建议私有认证 Broker + 设备证书 |

---

## 7. 加固建议（优先级排序）

1. ~~**【高·部署】轮换并移除 demo.bat 硬编码 JWT_SECRET（A1）**~~ **已完成（2026-11-03，见第 9 节）**：源码已无硬编码字面量（P0-2），`start.bat` 弱熵升级为 CSPRNG；运行实例已用新强密钥重新部署轮换。
2. ~~**【中】全局异常规范化**：角色拒绝当前返回 `code:500`（见 3.2）~~ **已完成（2026-11-03，见第 9 节）**：新增 `ForbiddenException` + `GlobalExceptionHandler` 映射 `code:403`；`RoleInterceptor` 改抛 `ForbiddenException`。黑盒实测普通用户访问 admin/merchant 接口均返回 `{"code":403,"message":"仅…可访问该模块"}`（原为 500），前端 UX 无回归。
3. **【中】内部告警加固**：频控（同 scope 限频）+ 接收人白名单 + 内容长度/类型校验，防止被用作通知轰炸。
4. **【低】新增用户侧写接口契约**：在 PR 模板/代码评审清单中固化「Service 层必须按 `UserContext.getUserId()` 过滤资源归属」，防止未来新增接口漏掉 IDOR 防护（当前靠人工保证，B6 已抽样确认无漏）。
5. **【低】令牌黑名单 Redis 化**：多实例演示/生产部署时切换 `token.blacklist.store=redis`，保证登出/禁用跨实例即时生效（开关已实现，见 B4）。
6. **【低】公网长期开放准备**：关 mock OTP 回显 + 短信频控；合规证件（ICP/EDI/食品经营许可/等保二级）齐备后再对外。

---

## 8. 证据索引（文件:行）

| 主题 | 证据位置 |
|---|---|
| 拦截器链顺序 | `WebMvcConfig.java:60-137` |
| 公开白名单 | `WebMvcConfig.java:66-112` |
| CORS 白名单 | `WebMvcConfig.java:184-206` |
| JWT 验签 / 角色回查 / 黑名单 | `JwtInterceptor.java`、`JwtUtils.java`、`TokenBlacklist.java` |
| @RequireRole 覆盖 | 各 Admin/Merchant `*Controller` 类级注解 |
| IDOR：订单/售后/密码 | `OrderController.java`、`AfterSaleServiceImpl.java`、`AuthController.java` |
| SQL 无 `${}` | 全 mapper XML grep 零匹配 |
| 安全整数 SET 拼接 | `OrderServiceImpl.java:438/905/1440` |
| 文件上传防护 | `FileUploadController.java:90/93/140/164/193` |
| 防超卖 CAS | `OrderServiceImpl.java:437-438` |
| 金额服务端算 / 频控 | `OrderServiceImpl.java:228/257` |
| 券防复用 CAS | `CouponServiceImpl.java:354-356` |
| 设备通道 HMAC | `DeviceTokenUtils.java` |
| 内部告警令牌 | `InternalAlertController.java` |
| XSS 出口排查 | `frontend/src`（仅 `PaymentDialog.vue:122` 防护性 innerHTML）|
| 凭证核查 | `security-audit-readonly-2026-10-31.md` 任务 A |
| 历史修复台账 | `05-安全审计与漏洞修复.md`、`07-问题与修复台账.md` |

---

## 9. 本次已落地修复（2026-11-03 续作）

在「系统漏洞挖掘」报告基础上，对两条历史建议做了**实际代码落地 + 黑盒复验**：

### 9.1 A1 — JWT_SECRET 硬编码（已修复，非新增）
- **核查结论**：全仓 grep `JWT_SECRET=` 字面量 → 零匹配；`packaging/template/demo.bat:144` 已在每次启动用 CSPRNG 生成随机 `JWT_SECRET`（P0-2 修复）；`application.yml:52` 为 `${JWT_SECRET}` 无默认值（缺失即启动失败）；`start.sh`/`run_with_secrets.py` 用 urandom/token_hex。**故「硬编码字面量」在源码中已不存在**。
- **本轮加固**：`start.bat:39` 原用弱熵 `%RANDOM%`（LCG、纯数字）生成密钥，已升级为与模板一致的 CSPRNG 64 位十六进制（`powershell RandomNumberGenerator`）。
- **密钥轮换**：运行实例（D:\fresh-demo）已用全新强随机 `JWT_SECRET` 重新构建并部署（黑盒实测登录/鉴权正常）。

### 9.2 角色拒绝返回码 500 → 403（已落地）
- 新增 `backend/src/main/java/com/fresh/common/ForbiddenException.java`（`RuntimeException`，专指「身份合法但权限不足」）。
- `RoleInterceptor.java:46` 由 `throw new BizException(message)` 改为 `throw new ForbiddenException(message)`。
- `GlobalExceptionHandler` 新增 `@ExceptionHandler(ForbiddenException.class)` → `Result.error(403, message)`（与 `InternalAlertController` 的 403 约定一致）。
- **黑盒复验（本地 8081，已重新部署新 jar）**：
  - 无 token → `{"code":401,"message":"未登录或登录已过期"}`
  - 普通用户 → `/api/admin/overview` → `{"code":403,"message":"仅平台管理员可访问该模块"}`（原 500）
  - 普通用户 → `/api/merchant/overview` → `{"code":403,"message":"仅商家可访问该模块"}`
  - admin 正常访问 → `{"code":200,...}`（happy path 未受影响）
  - SQL 注入探针 → 空安全结果，无泄露
- **前端无回归**：`frontend/src/api/request.js` 拦截器对 403/500 均走「展示文案 + reject」分支，UX 不变；既有测试仅断言 `code != 200` 判定拒绝，全部仍通过。

### 9.3 线上站点同步（2026-11-03，git commit `fccba5c`）
- **线上架构事实**：线上演示站（`web-online/` → 分享链接 `https://xianda-fresh-37800.app.workbuddy.host/?sharecode=&lt;REDACTED&gt;`）是**零依赖 Node 单端口演示后端（server.js + routes/ + Mock API）**，**不跑 Spring Boot 后端**。因此后端 403 修复不会自动生效，需把「角色拒绝→403」语义也带到线上 mock。
- **线上 mock 修复**：`web-preview/lib/core.js` 原 `requireRole`/`requireMerchant` 拒绝分支用 `biz(...)` → `HttpError(200,500)`（即线上同样返回 500）。新增 `forbidden()` 助手（`HttpError(403,403)`）并替换两处拒绝分支；`publish_preprocess.cjs --skip-build` 将 `web-preview → web-online` 的 Node 代码同步（仅 `lib/core.js` 一处差异需搬运，静态资产已齐平）。
- **本地单测**：`Ctx.requireRole` 对 USER/MERCHANT 越权 → `HttpError HTTP=403,code=403`；无登录 → `401`；ADMIN 正常通过。
- **线上端到端复验（真实分享链接）**：
  - 普通用户 → `/api/admin/overview` → **HTTP 403, `{"code":403,"message":"无权执行该操作"}`**（原 500）✅
  - 无 token → **HTTP 401** ✅
- **已重新发布** web-online（app `wbapp_ArTgh65Dp2gPO7e1N0iYRU`，链接不变），并 git 提交 `fccba5c`（6 文件：后端 403 修复 + mock 403 修复 + start.bat 密钥熵 + 本报告）。

---

*本报告为对自有系统的授权安全自检，所有结论均附代码证据。与 `security-audit-readonly-2026-10-31.md`、`05-安全审计与漏洞修复.md` 互为补充，不重复已闭环项。*
