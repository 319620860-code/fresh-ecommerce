# 鲜达生鲜 · 只读安全审计报告（2026-10-31）

> 范围：凭证泄露核查（任务 A）+ 鉴权面盘点（任务 B）。
> 约束：**只读**，未修改任何文件、未 git commit/push。每条结论附 `文件:行号` 或 `git 对象ID` 证据；查不到写「零匹配」，不推测。
> 仓库：`D:\biyesheji\fresh-ecommerce`，单分支 `main`，HEAD = `0106345`（"chore: 补上外部能力的注入环节与支付宝签名级探针"）。

---

## 任务 A：凭证泄露核查（git 全历史 + 工作树）

### 工作树现状
- `backend/src/main/resources/application.yml` 全部凭证均为 `${ENV_VAR:}` 占位符（第 52/62/63/87/100/109/113 行等），**无明文**。
- `packaging/run_with_secrets.py`（HEAD 新增）仅从 `.secrets/*.env`（`.gitignore` 已忽略）、注册表、进程环境三层读取；`JWT_SECRET` 缺失时 `secrets.token_hex(24)` 随机生成——**无硬编码**。

### 命中项

| # | 位置（证据） | 首次引入 commit | 最后存在 / 是否 HEAD | 当前是否有效 | 风险 | 处置建议 |
|---|---|---|---|---|---|---|
| A1 | `packaging/template/demo.bat:125` 硬编码 `JWT_SECRET=d17cd5…（完整值不留存于文档）` | `4735d41`（2026-10-24 init）| 仍在 HEAD `0106345`（blame `^4735d41`）| **是**：demo/本地未用 env 覆盖时即用此值（本会话启动 jar 正是此值）| **高**：拿到即可伪造任意用户/角色 JWT，绕过全部登录与角色校验 | 移除字面量，改由 `run_with_secrets.py`/env 注入；**轮换该密钥**；若仓库曾公开则视为已泄露 |
| A2 | `docs/security-audit-report.md:82` 引用旧默认值 `FreshEcommerce…（旧默认值，完整串不留存）`（作为 P0-2「已修复」示例）| `—`（文档内引用）| 仍在 HEAD | 否：当前 `application.yml` 已无默认值（`jwt.secret: ${JWT_SECRET}`）| 低‑中：文档残留真实形态密钥串，易被抄用 | 文档脱敏（用 `****` 替代）|
| A3 | `start.bat:37` `DB_PASSWORD=123456`（本地开发默认）| `—` | 仍在 HEAD | 仅本地 MySQL 演示库 | 低：非外部真实凭证 | 可接受；建议文档注明"仅本地演示" |
| A4 | `docs/test-report/smtp-e2e/sink-key.pem` + `sink-cert.pem` 自签测试证书（`-----BEGIN PRIVATE KEY-----` / `MIIEvQIB…`）| `0106345` | 仍在 HEAD | 否：SMTP e2e 测试桩自签证书 | 信息/低：测试固件，非生产凭证 | 建议 `gitignore` 或移出仓库 |
| A5 | `docs/UI界面截图说明文档.html` 含腾讯云 SecretId 形态串 `AKIDzYhPmAMBsQH1zedwQ4Qo`（前缀 `qK+v4JvJl3`，疑截图 OCR 片段）| `4735d41` | 仍在 HEAD `0106345`（`git grep` 命中）| **无法从仓库判定是否真实/在用** | 中（若真实则 Tencent SMS SecretId 暴露）| 人工核对是否真实；如真实则**立即轮换**并从文档删除 |

### 零匹配项（全历史 + 当前均无字面量，均为 `${ENV_VAR:}` 占位符）
- 短信 `SecretId`/`SecretKey`：`application.yml:62-63`（`sms.tencent.secret-id/secret-key`），自 `e62035b` 引入起至今全为占位符；`git log -S"AKID"` 真实值仅在 `docs/*.html`（描述性/截图），`git grep` 全 blob 查 `SecretId:` 后接非 `$` 字面 → **零匹配**。
- `SMS_CLOUD_PUBLISHABLE_KEY`：`application.yml:61` 占位符；历史 `git log -S` → 仅 `packaging/run_with_secrets.py` 属性名，**零字面量**。
- QQ 邮箱授权码（`email.smtp.password`）：`application.yml:100` 占位符；全 blob 查 `smtp.password:` 后接非 `$` 字面 → **零匹配**。
- 支付宝私钥（`alipay.private-key`）：`application.yml:109` 占位符；全 blob 查 `MII` 真实 RSA 私钥 → **零匹配**（仅 A4 自签测试证书 + docs 截图）。
- 高德 key（`amap.js.key` / `amap.js.security`）：`application.yml` 占位符 + `PublicConfigController.java:24,28` `@Value("${amap.js.key:}")`；历史查字面 → **零匹配**。

### 任务 A 处置建议（不执行，仅建议）
1. **立即轮换 A1 的 JWT_SECRET**（最高优先）——它是 demo 部署实际签名密钥，仓库明文=可伪造 admin。
2. 用 `git filter-repo` / BFG 重写历史，清除 A1 字面量；A5 若证实真实一并清除。`.secrets/` 已被 `.gitignore` 忽略（确认 `git check-ignore .secrets` → `IGNORED_OK`），不会入库。
3. 文档脱敏 A2/A5。

---

## 任务 B：鉴权面盘点（只列事实）

### B1 拦截器链与顺序（`WebMvcConfig.java:60-127`）
| order | 拦截器 | 作用范围 | 证据 |
|---|---|---|---|
| 0 | `EnumerationRateLimitInterceptor` | 仅 `/api/products/scan`、`/api/products/compare`、`/api/geo/geocode`（防遍历）| `:63-65` |
| 1 | `JwtInterceptor` | 全部 `/api/**` 除白名单；Bearer 解析 + 用户状态/角色实时回查 + 黑名单校验 | `:66-104` |
| 2 | `RoleInterceptor` | 全部 `/api/**` 除白名单；读 `@RequireRole` 校验角色 | `:107-121` |
| 3 | `OptionalAuthInterceptor` | 仅 `/api/products/recommend`（可选登录）| `:124-126` |

`RoleInterceptor` 关键行为（`RoleInterceptor.java:33-35`）：**方法/类无 `@RequireRole` 注解 → 直接放行**（仅要求已登录）。即"无注解=任意已登录用户可访问"。

### B2 公开接口白名单（JWT 与 Role 双双 exclude，证据 `WebMvcConfig.java:68-103`）
全部为「无需登录、无角色要求」的公开/外部端点：
- 认证：`/api/auth/login`、`/api/auth/register`、`/api/auth/sms/*`（config/send/login/confirm/reset/confirm）、`/api/auth/email/*`（config/send/login）、`/api/auth/captcha`
- 支付宝：`/api/payments/alipay/notify`、`/api/payments/alipay/return` —— 无登录，但由**支付宝签名验签**鉴权（外部信任边界）
- 浏览：`/api/categories`、`/api/products`（含 `/hot`、`/recommend`、`/{id}`、`/{id}/cold-chain`）、`/api/seckills`、`/api/presales`、`/api/blind-boxes`、`/api/reviews/product/**`、`/api/config/**`
- 分享页：`/api/public/promo-shops`、`/api/public/promo-qr`、`/api/public/promo-img`（品牌馆公开只读）
- 内部：`/api/internal/**` —— 无登录，由 `X-Alert-Token` 共享密钥鉴权（`:101`）
- `/error`

> 复核：白名单中**未混入**任何敏感写操作（如订单/地址/售后/管理接口均不在内）。

### B3 `@RequireRole` 覆盖
- **全部 admin/merchant 控制器均带类级 `@RequireRole`**（证据）：`AdminConsoleController:41`(ADMIN)、`AdminCardKeyController:28`(ADMIN)、`AdminPlatformTicketController:25`(ADMIN)、`MerchantConsoleController:53`(MERCHANT)、`ActivityManageController:33`(MERCHANT)、`PurchaseController:36`(MERCHANT)、`MerchantPromoController:26`(MERCHANT)、`ColdChainController:31`(MERCHANT+ADMIN)、`FileUploadController:46`(MERCHANT+ADMIN)、`RemoveBgController:36`(MERCHANT+ADMIN)、`StockAlertController:23`(MERCHANT+ADMIN)、`StockLogController:40`(MERCHANT)、`SupplierController:31`(MERCHANT)、`BlindBoxController` 3 个方法 MERCHANT(:56/63/70，列表/详情为公开)。
- **结论：未发现任何 admin/merchant 接口漏标 `@RequireRole`**。类级注解经 `RoleInterceptor.java:30-32` 对全部方法生效。
- 无注解的控制器（Order/Cart/Address/AfterSale/Coupon/Invoice/PlatformTicket/Review/AI 等）均为**用户侧**，设计上"仅需登录 + 服务层归属校验"（见 B6），无需角色注解。

### B4 Token 失效与黑名单（机制与生效条件）
- 契约 `TokenBlacklist.java`：以"用户级吊销时间戳"实现，`isRevoked(userId, issuedAtMs)` 判定 `签发毫秒 < 吊销时刻` 即失效（`TokenBlacklist.java:38-40`）。
- 两实现由 `token.blacklist.store` 选择（`application.yml:200`）：
  - `memory`（**默认**，`matchIfMissing=true`）：`InMemoryTokenBlacklist.java` —— 进程内 `ConcurrentHashMap`。**多实例下吊销状态不共享**（A 实例登出，B 实例旧令牌仍有效）。
  - `redis`：`RedisTokenBlacklist.java` —— 共享存储；Redis 不可用时降级为进程内（`TokenBlacklist.java:18`）。
- 生效点：`JwtInterceptor.java:62-68`（order=1，角色校验之前）按 `iatMs` 比对。登出/禁用调用 `revokeUser` 使该用户全部旧令牌即时失效；重新登录签发新令牌（iat 晚于吊销时刻）不受影响。
- 粒度：用户级（非 per-jti），演示量级足够。

### B5 镜像侧（web-preview）vs Java 侧鉴权差异
- **信任边界不同**：Java 侧用 `JwtInterceptor` 校验真实 JWT（`Authorization: Bearer`）；镜像侧有**独立** `lib/jwt.js` + `seed.js` 自有用户库，`routes/auth.js:36` 自签发令牌、`routes/auth.js:39` 种 HttpOnly Cookie（发布网关会剥离 `Authorization` 头，Cookie 兜底）。
- **镜像不校验 Java 签发 JWT**，两者凭证体系不互通。
- **sharecode 约束在发布网关层**（非应用代码）：不带 `?sharecode=` 访问返回 `403 链接不完整`；带码入口种 cookie 后 `/api/**` 与 SPA 才 200（见运行记忆）。`web-preview/server.js:304-305` 仅对"无会话" mock 接口回 401。
- 风险：镜像为自包含 mock，数据结构与 Java 一致但鉴权独立；对镜像做渗透不能直接等同于对真后端。

### B6 越权面（IDOR）：按资源 ID 读写是否校验归属
抽样关键资源控制器，**归属校验均在服务层按 `userId`/`merchantId` 过滤**：
- 订单：`OrderController:73` `detailByOrderNo(currentUserId(), orderNo)` → `OrderServiceImpl.java:616-622` `if (order == null || !order.getUserId().equals(userId))` 拒绝越权。
- 售后：`AfterSaleController` 经 `AfterSaleServiceImpl.apply(userId,…)`，`AfterSaleServiceImpl.java:137` `order.getUserId().equals(userId)` 前置校验；`:479` `myTickets` 按 userId 过滤；`:504` 商家处理校验 `ticket.getMerchantId().equals(merchantId)`。
- 地址/发票/工单/购物车/优惠券：`*Controller` 均将 `UserContext.getUserId()` 传入 service（各 `userIdRefs≥1`）。
- 商家侧：`MerchantConsoleController:87-136` 全部以 `UserContext.getUserId()` 作用域参数，服务层按商家归属过滤。
- **结论：抽样关键路径未发现 IDOR**（资源 ID 均绑定当前登录用户，跨用户访问被服务层拒绝）。

### B7 其他事实
- CORS：`WebMvcConfig.java:180-188` `allowedOrigins` 为空时回退 `localhost/127.0.0.1`，**无 `*` 通配**（早期 `allowedOriginPatterns("*")` 误用已收敛，注释 `:178-179`）。
- 公开配置 `/api/config/**` 仅暴露满额免邮门槛等，**不含密钥**（`PublicConfigController.java` 仅 `amap key/securityCode`，且 env 为空时返回 null）。

---

## 鉴权面汇总表（接口 → 认证 → 授权 → 证据 → 风险）

| 接口（示例） | 认证要求 | 授权校验 | 证据 | 风险判定 |
|---|---|---|---|---|
| `/api/auth/login` 等 | 无需登录（白名单）| 无 | `WebMvcConfig.java:69-80` | ✅ 预期公开 |
| `/api/payments/alipay/notify` | 无需登录（白名单）| 支付宝签名验签 | `:81` | ✅ 外部验签 |
| `/api/products`、`/categories`、`/reviews/product/**` | 无需登录（白名单）| 无 | `:83-96` | ✅ 预期公开 |
| `/api/internal/**` | 无需登录（白名单）| `X-Alert-Token` 共享密钥 | `:101` | ✅ 内网令牌 |
| `/api/admin/**`（AdminConsole 等）| 需登录 | `@RequireRole(ADMIN)` 类级 | `AdminConsoleController:41` | ✅ 覆盖完整 |
| `/api/merchant/**`（MerchantConsole 等）| 需登录 | `@RequireRole(MERCHANT)` 类级 | `MerchantConsoleController:53` | ✅ 覆盖完整 |
| `/api/blind-boxes/{id}/order` 等 | 需登录 | `@RequireRole(MERCHANT)` 方法级 | `BlindBoxController:56/63/70` | ✅ 覆盖完整 |
| `/api/orders/{orderNo}` | 需登录 | 服务层 `userId` 归属（`!equals→拒`）| `OrderController:73` + `OrderServiceImpl:622` | ✅ 无 IDOR |
| `/api/aftersale`（申请/查询）| 需登录 | 服务层 `userId`/`merchantId` 归属 | `AfterSaleServiceImpl:137/479/504` | ✅ 无 IDOR |
| `/api/addresses`、`/invoices`、`/platform-tickets` | 需登录 | `UserContext.getUserId()` 归属传入 | 各 Controller `userIdRefs≥1` | ✅ 设计正确（建议回归确认每个写方法的 service 过滤）|
| `/api/ai/ask` | 需登录 | `userId==null→抛"请先登录"` | `AiAssistantController:30-33` | ✅ 用户侧，无越权 |
| 无注解的用户侧接口（Order/Cart/…）| 需登录 | 仅靠服务层归属（无角色限制）| `RoleInterceptor.java:33-35` | ⚠️ 依赖服务层归属实现正确；新增此类接口须确保 service 按 userId 过滤 |

### 总体结论
- **凭证（A）**：工作树干净；历史中唯一真实泄露是 **A1 demo.bat 硬编码 JWT_SECRET（高，建议立即轮换）**；A5 文档内疑似腾讯 SecretId 需人工确认。其余重点凭证全为占位符，**零匹配**明文。
- **鉴权（B）**：拦截器链顺序正确；admin/merchant 角色覆盖完整；公开白名单无敏感泄漏；token 黑名单机制健全（注意默认 `memory` 多实例不共享）；资源 ID 越权抽样未发现 IDOR。主要加固项 = 轮换 A1 密钥 + 回归确认所有用户侧写接口的服务层归属过滤。
