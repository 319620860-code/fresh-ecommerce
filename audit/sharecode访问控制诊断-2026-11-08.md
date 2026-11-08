# sharecode 分享链接访问控制 · 只读诊断清单

- 时间：2026-11-08
- 范围：`web-online/`（线上演示站 `https://<SITE>.app.workbuddy.host`）+ `frontend/` 分享出口 + `web-online/runtime.env`
- 方式：只读探测（curl/Invoke-WebRequest）；未登录、未下单、未上传、未改数据、未发布、未 commit
- 凭证脱敏：本文不写 sharecode 字面量，统一记作 `<CODE-A>`（当前站）/ `<CODE-B>`（旧站）

## 1. 结论摘要

| 级别 | 数量 | 结论 |
|---|---|---|
| P0 | 1 | `/products/evidence/<file>` 可被**未登录**访问，绕过 `/uploads/evidence/` 的归属鉴权，属售后凭证（他人数据）越权读取 |
| P1 | 4 | 网关通行 Cookie 是全网共用常量且可跨客户端重放；sharecode 随支付宝 return_url 交给第三方；线上有效 sharecode 已入库（旧站仍可访问）；骑手上报链接把全站通行码分发给外部 |
| P2 | 5 | 码无过期/轮换证据、无失败限流、前端 localStorage 常驻、promo 二维码即通行证、Windows 开发态大小写绕过 |
| P3 | 1 | Node 侧访问日志打印完整 `req.url`（网关已剥离码，线上不落码；本地开发会落） |

**未发现**「无任何凭证直接绕过 sharecode」：对根路径/静态/API 做了 30+ 种变体（大小写、双斜杠、`;` 后缀、`%2e`、`%00`、URL 编码、`#`、HEAD、无扩展名），网关一律 403。sharecode 校验**完全在 WorkBuddy/CloudStudio 网关**，应用侧（`web-online/server.js`、`routes/*`、`lib/core.js`）**没有任何 sharecode 校验逻辑**——这是本清单所有风险的根因。

---

## 2. P0-1 `/products/evidence/` 绕过售后凭证鉴权（可读他人数据）

- **位置**：`web-online/server.js:354-366`（商品图三分基座回退）与 `web-online/server.js:368-370`（凭证鉴权）
- **成因**：`/products/<rel>` 依次在 `products/`、`uploads/products/`、**`uploads/`** 三个基座找文件。第三个基座把 `uploads` 整个目录纳入了「商品图」公开直出，于是 `rel = evidence/xxx.png` 命中 `uploads/evidence/xxx.png`，且请求路径不以 `/uploads/evidence/` 开头，**不会进入 `serveEvidence()` 的登录+归属校验**；返回 `Cache-Control: public, max-age=86400`。
- **复现**（无需登录，只需任意有效 sharecode）：

```bash
BASE='https://<SITE>.app.workbuddy.host'
# 1) 正常路径：鉴权生效
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/uploads/evidence/e_bd3b29f3603ca6e2.png?sharecode=<CODE-A>"
# 2) 绕过路径：同一文件
curl -s -D - -o /dev/null "$BASE/products/evidence/e_bd3b29f3603ca6e2.png?sharecode=<CODE-A>"
# 3) 对照：不存在的文件名
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/products/evidence/e_nosuchfile000000.png?sharecode=<CODE-A>"
```

- **实测证据**：

| 请求 | 状态 | 头/体 |
|---|---|---|
| `GET /uploads/evidence/e_bd3b29f3603ca6e2.png` +码 | **401** | `text/plain; charset=utf-8`（未登录） |
| `GET /products/evidence/e_bd3b29f3603ca6e2.png` +码 | **200** | `Content-Type: image/png`、`Content-Length: 24`、`Cache-Control: public, max-age=86400` |
| `GET /products/evidence/e_nosuchfile000000.png` +码 | 404 | 证明是真实文件读取，不是 SPA 回退 |
| `GET /products/apple.jpg` +码 | 200 | 正常的商品图路径，对照 |

- **影响**：售后凭证含发票/瑕疵照片等用户隐私。文件名是 16 hex（64 bit）不可枚举，但任何拿到该 URL 的人（商家转发、截图、Referer、客服工单、导出文件）都能匿名打开；且被公共缓存一天。
- **建议改法（`server.js`，发布会话维护，**本轮未改**）**：
  1. `/products/` 的第三基座收窄为「仅 `uploads/` 下**文件名**级图片」，显式拒绝子目录：`if (/^[A-Za-z0-9._-]+\.[A-Za-z0-9]{2,5}$/.test(rel) === false) return sendNotFound(res);`；
  2. 或在 `serveStatic` 开头加一条：`if (pathname.startsWith('/products/evidence/') || pathname.startsWith('/products/products/'))` 直接转入 `serveEvidence()`；
  3. 兜底：`sendFile` 对 `uploads/evidence/` 路径统一 `private, no-store`（无论从哪个前缀进入）。
- **最小 diff 参考**：

```js
// server.js:356-366 内，rel 计算后追加
if (rel === 'evidence' || rel.startsWith('evidence/')) return sendNotFound(res);
```

---

## 3. P1 清单

### P1-1 网关通行 Cookie 是全网共用常量、可跨客户端重放（30 天）

- 任意一次带有效码的访问，网关种 `Set-Cookie: __wb_rsc=<32hex>; Path=/; Max-Age=2592000; HttpOnly; Secure; SameSite=None`。
- **实测该值是常量**：不同时间、不同请求、不同“访客”拿到的值完全相同（`4fdf…f997`，同站全访客共用）；随后**不带 sharecode、不带任何其它凭证**，仅用 curl 回放该 Cookie 即 200：

```bash
curl -s -o /dev/null -w '%{http_code}\n' -H "Cookie: __wb_rsc=<VALUE>" "$BASE/"
# -> 200（无 sharecode）
curl -s -o /dev/null -w '%{http_code}\n' -A '<另一 UA>' -H "Cookie: __wb_rsc=<VALUE>" "$BASE/api/products?page=1&size=1"
# -> 200
```

- 同时验证：该 Cookie **不跨站通用**（旧站/云 SMS 站带它仍 403），即每个站点各自一个常量。
- 影响：这是「一次泄露 = 全站永久通行」的凭据——浏览器配置同步、Cookie 导出、网关日志、任意截屏都可能把它带出去；且 30 天内无法通过改 sharecode 收回（改码不会改 Cookie 值，需网关侧失效）。`SameSite=None` 还意味着任意第三方页面发起跨站请求时都会携带它（无 CORS 读能力，但会放大 CSRF 面）。
- 归属：**网关侧**，应用层改不了。建议向平台确认：Cookie 是否可按会话随机、能否在控制台轮换/失效、能否改 `SameSite=Lax`。

### P1-2 sharecode 随支付宝 `return_url` 交给第三方，并落在浏览器地址栏

- 位置：`web-online/runtime.env`（`ALIPAY_RETURN_URL=...?sharecode=<CODE-A>`）、`web-online/lib/alipay.js:281,304`（原样作为 `return_url` 提交给支付宝）。
- 证据：`alipay.js` 把 `return_url` 拼进签名参数；`routes/order.js:1685-1687` 回跳时读取 `sharecode` 再 302 到 `/orders?sharecode=…`。
- 但线上实测网关会在转发给应用前**剥离** `sharecode` 参数：`GET /api/payments/alipay/return?out_trade_no=NOTEXIST&sharecode=<CODE-A>` → `302 Location: /orders`（无码），无码请求 → 网关 403。说明应用层这段回跳逻辑在线上是死代码，码只被网关消费。
- 影响：支付宝侧（第三方）在创建交易时即完整持有全站通行码；同时该 URL 会出现在支付宝回跳的地址栏/浏览器历史/网关日志。码是静态常量、无轮换痕迹（旧码仍有效，见 P1-3），一旦外泄无法只作废单笔。
- 建议：`ALIPAY_RETURN_URL` 去掉 `sharecode`，改用「无码回跳 + 依赖同浏览器网关 Cookie」；跨设备（扫码在支付宝内打开）场景改为在回跳页展示「输入访问码」或平台提供的短时签名链接。此项涉及产品流程，**未擅自改 env**，等协调。

### P1-3 线上有效 sharecode 已进入 git，且旧站仍在运行

- 仓库内被 git 跟踪的文件 `docs/security-audit-vuln-mining-2026-11-03.md:216` 含旧站有效码 `<CODE-B>`。
- 实测**旧站仍在线**且该码仍然有效：

```bash
curl -s -o /dev/null -w '%{http_code}\n' 'https://xianda-fresh-37800.app.workbuddy.host/?sharecode=<CODE-B>'   # 200
curl -s -o /dev/null -w '%{http_code}\n' 'https://xianda-fresh-37800.app.workbuddy.host/'                    # 403
curl -s 'https://xianda-fresh-37800.app.workbuddy.host/api/products?page=1&size=1&sharecode=<CODE-B>'          # 200，返回真实商品数据
```

- 叠加 `README.md:201-202`（被跟踪）公开「admin/shop/user 密码均为 123456」，任何拿到仓库的人都能：凭码进站 → 用 admin 登录 → 读全量用户/订单/工单。这是「任何人可打开演示站」的实际成立路径（靠公开凭据，而非技术绕过）。
- 已处置（本轮）：把该文档中的码就地脱敏为 `<REDACTED>`；同时脱敏 `specs/fix-purchasable-and-product-specs/spec.md`、`audit/安全排查_权限与安全_2026-11-08.md` 里出现的字面量。历史提交仍在 git 里，需按团队约定决定是否改写历史/作废旧码。
- 建议：下线/重建旧站，轮换旧码；`web-online/runtime.env` 已在 `.gitignore:37` 忽略（未入库，符合约定）。

### P1-4 骑手上报链接内嵌全站通行码

- 位置：`web-online/routes/order.js:227-232`（`siteShareCode()` 复用 `ALIPAY_RETURN_URL` 的码）、`:1518-1531`（`report-link` 返回 `/delivery-report?orderNo=…&token=…&sharecode=<CODE-A>`）。
- 影响：本意是「订单级 HMAC 令牌」的无账号骑手页，实际把**全站通行码**一起发出去；链接经商家/骑手群转发、截图、日志后，等于把整站开放给无关的人（令牌只保护那一单，码保护全站）。
- 建议：若网关支持，给上报页单独发一个「仅该路径可用」的短时签名链接；否则至少让 `siteShareCode()` 只从 `PUBLIC_SHARE_CODE` 取，与支付链接解耦，并在文档里明确「此链接=全站通行证，勿外传」。

---

## 4. P2 清单

| 编号 | 问题 | 证据 | 建议 |
|---|---|---|---|
| P2-1 | 码无过期/无轮换机制 | 旧站码自 10-25 起仍有效（P1-3）；两个站点各一个静态常量；前端/网关均无过期提示 | 网关侧支持轮换；每次发布换码；对旧链接留过渡期 |
| P2-2 | 无效码无失败限流/锁定 | 连续 8 次 `?sharecode=BADCODE1xxx` 全部即时 403，无 429/锁定 | 网关侧加 IP 级失败限流 |
| P2-3 | 码熵足够但形态被放宽 | 实测码 10 位 `[A-Z0-9]` → 36¹⁰≈3.6×10¹⁵，暴力不可行；但前端 `shareLink.js:9` 接受 `^[A-Za-z0-9]{4,64}$`（≥4 位） | 前端校验收紧到与网关同形态（10 位大写字母+数字） |
| P2-4 | 码常驻 `localStorage` | `frontend/src/utils/shareLink.js:8,20` 键名 `fresh_share_code`；为「复制链接」跨天可用而持久化 | 任何 XSS/浏览器扩展/共用电脑都能整份取走；至少改为会话级或加密后再存，接受风险则写入威胁模型 |
| P2-5 | promo 宣传页二维码 = 全站通行证 | `web-online/promo/kit/daoliu.js:15-16` 把当前 `sharecode` 拼进进店链接并生成二维码；`server.js:400-410` 输出到页面 | 属营销设计；但等于把码印在公开物料上，需与「码=唯一访问凭证」的安全预期对齐（建议单独发「营销码」，可轮换、可限速） |
| P2-6 | Windows 开发态大小写绕过凭证 | `server.js:368` 前缀判断区分大小写，Windows 文件系统不区分：`/uploads/EVIDENCE/e_x.png` 不进入鉴权分支但 `fs.existsSync` 命中 | 本地开发即可匿名读凭证；Linux 线上不受影响。鉴权改为「规范化相对路径 + `startsWith('uploads/evidence/')`」 |

---

## 5. 已排除项（实测）

| 探测 | 结果 |
|---|---|
| `/`、`/index.html`、`/favicon.svg`、`/sitemap.xml`、`/robots.txt` 无码 | 全 403 |
| `/assets/*.js`、`/assets/*.css`、`/products/*.jpg`、`/promo/*` 无码 | 全 403 |
| `/api/categories`、`/api/products`、`/api/auth/captcha`、`/api/config/freight`、`/api/public/promo-shops` 无码 | 全 403 |
| `//api/products`、`/API/products`、`/./api/products`、`/api/products/`、`/api/products;.js` | 全 403 |
| `?sharecode=` 小写 / `%00` 截断 / `SHARECODE=` 大写参数名 / `%3F` 编码 / `?x=1%26sharecode=` | 全 403 |
| `https://` 明文端口改 `http://` | 302 强制跳 https，不降级 |
| `/server.js`、`/runtime.env`、`/data/state.json`（带码） | 404 / 网关 403 / 404（应用白名单拦截生效） |
| `/assets/../server.js`、`/assets/%2e%2e/server.js`、`/%2e%2e/server.js` | 404 / 400（`safeJoin` 生效） |
| `og:url` 是否带码 | `/promotion`、`/products`、`/blind-box`、`/product/1` 的 `og:url` 均**不含**查询串（网关已剥离） |
| 未登录调用 `/api/admin/users`、`/api/system/export`、`/api/system/diag` | 401 / 401 / 403 |
| `/api/delivery/<no>/report-info` 无令牌 | HTTP 200 + `code:500`「上报令牌无效或已过期」（业务拒绝，无数据） |
| `/api/public/promo-shops` | 仅店名/logo/描述，无电话地址 |
| 跨客户端并发使用同一码 | 3 个独立 curl 会话同时 200（无单会话限制） |
| 网关 Cookie 跨站复用 | 旧站/云 SMS 站带本站 Cookie 仍 403（不跨站） |

---

## 6. 修复顺序建议

1. **P0-1**：`server.js` 收窄 `/products/` 第三基座（等协调后动手，本轮未改）。
2. **P1-3**：旧站下线 + 旧码作废；按团队约定清理 git 历史中的码。
3. **P1-2**：`ALIPAY_RETURN_URL` 去码方案需产品确认跨设备回跳体验后再改。
4. **P1-1 / P1-4**：网关侧 Cookie 强度、骑手链接专用短时链接（需平台能力）。
5. P2 项按「网关配置 → 前端 → 文档」顺序处理。

## 7. 合规说明

- 未修改 `web-online/server.js`；未改接口契约；未升 `SEED_VERSION`；未清运行期数据；未发布、未 commit/push。
- 本轮探测**零写入**。文中引用的 `e_bd3b…png` 是此前审计遗留的 24 字节测试文件（非本轮产生），线上无删除接口，仍需部署侧手工清理。
- 已将 3 份文档中的有效码字面量脱敏（`docs/security-audit-vuln-mining-2026-11-03.md`、`specs/fix-purchasable-and-product-specs/spec.md`、`audit/安全排查_权限与安全_2026-11-08.md`）。

## 8. 修复记录（第二轮，2026-11-08）

### 已改（本轮自行落地）

| 编号 | 文件 | 改动 | 实测 |
|---|---|---|---|
| P1-4 | `web-online/routes/order.js:223-234` | `siteShareCode()` 只读 `PUBLIC_SHARE_CODE`（外链专码），**删除对 `ALIPAY_RETURN_URL` 的回落**；未配置时不追加码 | 见下 |
| P1-4 | `frontend/src/views/merchant/Orders.vue:936-943` | 骑手链接不再调用 `withShareCode()` 用本机 localStorage 的全站码补齐（并移除该未用导入） | 源码级确认 |
| P2-5 | `web-online/promo/kit/daoliu.js:12-19,54-59` | 二维码/进店链接只认 `data-sharecode`（推广专码）；没有专码且商家未配 `data-link` 时**不再即时生成二维码**（显示「待替换」），避免把页面访问码印成海报 | `node --check` 通过 |

**实测命令与输出**（用临时 `STATE_DIR` 装载真实 `routes/order.js`，直接调用 handler，不启动服务、不写正式数据）：

```text
# 未配置 PUBLIC_SHARE_CODE，且 ALIPAY_RETURN_URL 故意带 PAYCODE9
{"path":"/delivery-report?orderNo=F2026...&token=9d91...e6fe"}                  ← 无 sharecode
# 配置 PUBLIC_SHARE_CODE=RIDERCODE1
{"path":"/delivery-report?orderNo=F2026...&token=9d91...e6fe&sharecode=RIDERCODE1"} ← 只出现专码
```

临时状态目录与测试脚本已删除（`%TEMP%\sc_state`、`%TEMP%\sc_test_link.js`）。

**行为变化与配置要求**：
- 线上骑手链接现在默认**不带码**（骑手无 Cookie 时会被网关 403）。要恢复外发能力，必须在部署环境显式配置 `PUBLIC_SHARE_CODE=<平台单独签发的可吊销分享码>`；不能再借用支付回跳码。
- promo 宣传页同理：需在渲染 promo 页时给 `daoliu.js` 注入 `data-sharecode="<PROMO_SHARE_CODE>"`（`server.js` 一行，属发布会话），否则二维码位显示「待替换」。未注入前旧海报不会自动生成带全站码的二维码，属预期取舍。

### 需移交 `server.js`（发布会话）

1. **P2 Windows 大小写绕过（仍未修）**：`server.js:372` 与 `:443` 的前缀判断区分大小写，Windows 开发态 `/uploads/EVIDENCE/<file>` 不进入 `serveEvidence()` 但 `fs.existsSync` 命中。建议只对比较用的小写副本：
   `const lp = pathname.toLowerCase();` → `if (lp.startsWith('/uploads/evidence/'))`；白名单排除改 `!relNorm.toLowerCase().startsWith('uploads/evidence/')`。
2. **P0 已由该会话落地**：`server.js:356-369` 已拒绝 `/products/` 下带 `/` 的 `rel`，`serveEvidence()` 已使用 `private, no-store`（本地代码已修，**线上需重新发布后生效**）。

### 仍归网关/平台，不在应用层

- **P1-1 网关 `__wb_rsc` 常量 Cookie**：可跨客户端重放、30 天、同站全访客同值。应用层无法签发/吊销。
- **P1-2 支付宝 `return_url` 带码**：属部署配置；去码会影响跨设备回跳，等产品确认。
- **P2-2 失效码无频控**：无效码在网关即 403（响应体为网关页，未到达 Node），应用层的 `lib/rate-limit.js` 覆盖不到；需网关 WAF/限流配置。
- **后端同构问题**：`backend/src/main/java/com/fresh/controller/DeliveryReportController.java:77-115` 与 `application.yml:141-143` 仍是「优先 `site.share-code`，否则回落 `alipay.return-url`」，与 Node 侧修复不同步（后端文件属其它会话，本轮未改）。
