# 线上「品牌馆」入口 404 坏链修复记录

- 日期：2026-11-12
- 站点：https://www.xianda.me （Cloudflare → Spring Boot 静态托管的 Vue3 SPA）
- 范围：首页 / 品牌馆 / 商品详情上的站内跳转；数据库只改 `link` 字段
- 版本控制：**未 commit、未 push**

---

## 一、结论（先看这里）

1. **线上「首页 → 品牌馆」入口本身没有坏**：点进去落到 `https://www.xianda.me/brand-hall`，标题「品牌馆 - 鲜达生鲜」，正常。
2. **404 发生在品牌馆页内的「看品牌故事 →」按钮**：新标签打开 `https://www.xianda.me/promo/?shop=1`，落「404 页面不存在」。
3. 该 404 的**直接原因不是后端数据，而是线上部署包里的前端硬编码**：
   - 线上分包 `BrandHall-D9BkG12J.js` 内是 `function k(n){window.open(\`/promo/?shop=${n.id}\`,"_blank")}`；
   - 线上主包 `index-BINOIl4F.js` 的消费者路由表在 `brand-hall` 之后直接是 `seckill`，**没有 `/promo` 这条路由**。
   - 本地工作区 `frontend/src/router/index.js` 已补 `/promo → /brand-hall` 兼容重定向，但**尚未构建进线上产物**。
4. **数据侧是另一个独立问题，同样是坏的**：`merchant_promo.link`（商家「店铺宣传页」的进店链接）线上 2 条、本地开发库 3 条都指向 `http://localhost:8081/promo?shop=N`。已按入口语义改为消费者端品牌馆深链 `/brand-hall?shop=N`，只改 `link`，其余业务字段未动。
5. **残余风险（需前端重新构建部署才能彻底消除）**：本次数据修复不会改变「看品牌故事」按钮的硬编码地址；线上要真正点得通，必须把含 `/promo` 重定向的新前端产物重新构建并发布。详见第八节。

---

## 二、坏链来源定位（表名 / 主键 / 字段 / 展示位）

| 展示位 | 载体 | 表 / 字段 | 主键 | 原值 | 判定 |
| --- | --- | --- | --- | --- | --- |
| 首页特色卡片「品牌馆」 | 前端写死 `route: '/brand-hall'`（[Home.vue:736-742](../../frontend/src/views/Home.vue#L736-L742)） | 不读库 | — | `/brand-hall` | 正常 |
| 品牌馆卡片「看品牌故事 →」 | 前端写死 `window.open('/promo/?shop=' + id)`（[BrandHall.vue:94-96](../../frontend/src/views/BrandHall.vue#L94-L96)） | 不读库 | — | `/promo/?shop={id}` | **404** |
| 商品详情「店铺故事」 | 前端写死 `window.open('/promo/?shop=' + id)`（[ProductDetail.vue:740](../../frontend/src/views/ProductDetail.vue#L740)） | 不读库 | — | `/promo/?shop={id}` | **404**（同一问题） |
| 商家中心「店铺宣传页」进店链接 | 数据库 | `merchant_promo.link` | `merchant_promo.merchant_id` | `http://localhost:8081/promo?shop=N` | **坏链**（已修） |

结论：用户看到的 404 地址带 `?shop=1`，与「品牌馆卡片 → 看品牌故事」这条路径完全吻合；它**不来自** `merchant_promo.link`（那条只出现在商家后台的链接输入框）。但两条线上都坏，已一并处理。

### 线上部署包证据（抓取自 https://www.xianda.me）

```
# 主包路由表：brand-hall 之后直接是 seckill，没有 path:"promo"
{path:"brand-hall",name:"BrandHall",...(省略)...meta:{title:"品牌馆"}},
{path:"seckill",redirect:"/promotion?type=seckill"},
{path:"presale",redirect:"/promotion?type=presale"},

# 品牌馆分包中的跳转实现
function k(n){window.open(`/promo/?shop=${n.id}`,"_blank")}
```

- 线上 `assets/index-BINOIl4F.js`：225,155 B；本地同名构建产物 227,880 B（2026-11-11 21:50:32）——**同名不同内容**，线上并非本地这份产物。
- 线上 `assets/BrandHall-D9BkG12J.js`：3,378 B；本地 3,682 B。
- 本地 `backend/src/main/resources/static/index.html`：72,444 B，MD5 `AF402E3EFA148AED5CB6323CF925E1F9`；线上 `/index.html`：72,811 B，MD5 `52CE1FE9530191DF78CD957749A67AF4`。

---

## 三、正确落点判定

| 入口语义 | 正确地址 | 理由 |
| --- | --- | --- |
| 消费者「进店铺 → 品牌馆」 | `/brand-hall`（深链 `/brand-hall?shop=<商家id>`） | 消费者端没有独立的宣传页路由；品牌馆支持 `?shop=` 深链高亮定位该店铺卡片（[BrandHall.vue:79-90](../../frontend/src/views/BrandHall.vue#L79-L90)） |
| 商家自己编辑宣传页 | `/merchant/promo` | 商家后台页面，带 `role: MERCHANT` 守卫，消费者不可用 |

因此 `merchant_promo.link`（面向消费者的进店链接）改为 `…/brand-hall?shop=<商家id>`，**没有**改成 `/merchant/promo`。

---

## 四、线上数据修复（只改 link 字段）

改动通道：站点自带的商家配置接口 `PUT /api/merchant/promo-settings`（商家账号 `shop` / `shop2`，仅提交 `{link}`，不触碰其它字段）。

| 商家 id | 表.字段 | 改前 | 改后 | updatedAt（回读） |
| --- | --- | --- | --- | --- |
| 1 | `merchant_promo.link` | `http://localhost:8081/promo?shop=1` | `https://www.xianda.me/brand-hall?shop=1` | 2026-11-12 18:55:28 |
| 2 | `merchant_promo.link` | `http://localhost:8081/promo?shop=2` | `https://www.xianda.me/brand-hall?shop=2` | 2026-11-12 18:55:34 |

线上过审商家只有 2 家（`GET /api/public/promo-shops` 返回 id=1 优选生鲜旗舰店、id=2 山语鲜果新店），无第三条。

回读（改后重新 `GET /api/merchant/promo-settings`）：

```
[shop]  GET 200 merchantId=1 link=https://www.xianda.me/brand-hall?shop=1 updatedAt=2026-11-12 18:55:28
[shop2] GET 200 merchantId=2 link=https://www.xianda.me/brand-hall?shop=2 updatedAt=2026-11-12 18:55:34
```

---

## 五、本地开发库同步（同源坏值，只改 link）

库 `fresh_ecommerce`（127.0.0.1:3306），修改时间 2026-11-12 18:59:46：

| merchant_id | 改前 | 改后 |
| --- | --- | --- |
| 1 | `http://localhost:8081/promo?shop=1` | `http://localhost:8081/brand-hall?shop=1` |
| 2 | `http://localhost:8081/promo?shop=2` | `http://localhost:8081/brand-hall?shop=2` |
| 3 | `http://localhost:8081/promo?shop=3` | `http://localhost:8081/brand-hall?shop=3` |

本地库保留 `localhost` 域名，只把路径从不存在路由换成正确路由；线上则用线上域名 + 正确路由。

---

## 六、种子脚本修正（防止新环境再次种下坏链）

文件 [sql/seed_demo_data.sql:868-879](../../sql/seed_demo_data.sql#L868-L879)：

```diff
-INSERT INTO merchant_promo (merchant_id, link, updated_at)
-SELECT m.id, CONCAT('http://localhost:8081/promo?shop=', m.id), NOW()
+INSERT INTO merchant_promo (merchant_id, link, updated_at)
+SELECT m.id, CONCAT('https://www.xianda.me/brand-hall?shop=', m.id), NOW()
```

（注释同步说明历史坑：`/promo` 在前端不存在；换域名部署时只改这一处。）

---

## 七、线上点击验证（截图留证）

复现与验证均在 2026-11-12 用 Playwright（系统 Chrome，无头）对线上真实站点操作。

### 1）首页

![首页](assets/broken-links-20261112/01-home.png)

### 2）点首页「品牌馆」入口 → `/brand-hall`（正常）

实际跳转：`https://www.xianda.me/brand-hall`，标题「品牌馆 - 鲜达生鲜」。

![首页品牌馆入口正常](assets/broken-links-20261112/02-home-brandhall-entry-ok.png)

### 3）本次修复后的新落点 `/brand-hall?shop=1`（正常，1 号店铺卡片高亮）

实际标题「品牌馆 - 鲜达生鲜」，卡片描边高亮。

![品牌馆 shop=1 深链](assets/broken-links-20261112/03-brandhall-shop1-ok.png)

### 4）品牌馆内点「看品牌故事 →」→ `/promo/?shop=1` → 404（线上部署包问题仍存在）

实测：新标签 URL `https://www.xianda.me/promo/?shop=1`，标题「页面不存在 - 鲜达生鲜」，正文 404。这是本次无法靠改数据消除的那一条，原因见第一节第 3 点。

![品牌故事按钮 404](assets/broken-links-20261112/04-brand-story-404.png)

---

## 八、全库 link 字段扫描（本地同源库 `fresh_ecommerce`）

扫描口径：`information_schema.columns` 中所有 `%link%` / `%href%` / `%_url%` / `url` / `%jump%` 文本列，逐值按前端路由表判定。

| 表.字段 | 记录/取值 | 判定 | 处理 |
| --- | --- | --- | --- |
| `merchant_promo.link` | 3 条，全部 `…/promo?shop=N` | 坏链（路由不存在 + localhost） | **已改**（见第五、六节） |
| `banner.link_url` | 2 条：`/products?freshnessLevel=FRESH`、`/products?coldChain=true` | 正常（`/products` 已注册，query 被列表页消费） | 不改 |
| `notification.link` | 43 种取值：`/profile`、`/orders`、`/merchant/orders`、`/merchant/stock-alerts`、`/merchant/products`、`/merchant/suppliers`、`/admin/stock-alerts`、`/admin/finance`、`/invoices`、`/product/3`、`/order/{orderNo}` | 路由全部存在 | 不改 |
| `product.quality_report_url` | 4 条：`/products/strawberry.jpg`、`shrimp.jpg`、`spinach.jpg`、`milk.jpg` | 正常（`static/products/` 下文件均存在，属静态资源不是 SPA 路由） | 不改 |
| `payment.code_url` | `mockpay://pay/…`、`mockwechat://native/…` | 模拟支付串，不是站内跳转 | 不改 |
| `aftersale_ticket.evidence_urls` | 主库无有效记录 | — | 不改 |

### 需要人工确认的“数据级”坏链（路由存在，但目标记录不存在）

`notification.link` 中有 6 条指向本地库**不存在的订单号**，点开只会看到「订单不存在」：

```
/order/F202611072120200210E4
/order/F20261107212449DD3919
/order/F202611072125063A705F
/order/F202611072125413C07A2
/order/F20261107212610A2EEDB
/order/F20261107214518A63DA7
```

判定为脏数据而非路由问题，**未改**（改单号会破坏通知与订单的语义关联），建议由通知清理任务或运营侧核对后删除/重发。

### 其它测试库副本（非线上）

- `fresh_ecommerce_rt10 / rt14 / rt15 / iso / iso2` 的 `merchant_promo.link` 也是 `http://localhost:8081/promo?shop=1`，属测试库副本，未逐个修改；重跑种子脚本即可覆盖。
- 上述副本中 `product.quality_report_url` 有 `/products/p_d3b0e8d6489646b0.pdf`，本地磁盘不存在该文件（脏数据，仅存在于测试库副本）。

---

## 九、回滚方式

1. 线上 `merchant_promo.link` 回滚（原值仅用于追溯，恢复后仍会是坏链，不建议长期保留）：

```
PUT /api/merchant/promo-settings   {"link":"http://localhost:8081/promo?shop=1"}   # merchant 1
PUT /api/merchant/promo-settings   {"link":"http://localhost:8081/promo?shop=2"}   # merchant 2
```

2. 本地库回滚：

```sql
UPDATE merchant_promo SET link='http://localhost:8081/promo?shop=1' WHERE merchant_id=1;
UPDATE merchant_promo SET link='http://localhost:8081/promo?shop=2' WHERE merchant_id=2;
UPDATE merchant_promo SET link='http://localhost:8081/promo?shop=3' WHERE merchant_id=3;
```

3. 种子脚本：`git checkout -- sql/seed_demo_data.sql`（若需完全回退；注意工作区还有其它未提交改动，勿整文件误回滚）。

---

## 十、待办与风险

1. **必须重新构建并部署前端**：本地 `frontend/src/router/index.js` 已含 `/promo → /brand-hall` 兼容重定向（未提交、未构建）。发布后「看品牌故事」按钮即可正常落到品牌馆对应店铺。本次受「不 commit / push」与线上部署权限限制，未执行。
2. 可选代码优化（下一次前端改动一并做）：把 `BrandHall.vue` / `ProductDetail.vue` 里写死的 `/promo/?shop=` 改为读取商家配置的 `link`，或直接写 `/brand-hall?shop=`，避免只能靠路由重定向兜底。
3. 产品决策：消费者端目前没有独立的「店铺宣传页」页面；若需要，落点是新做公开分享页，而不是复用 `/merchant/promo`（商家权限页）。
4. 清理 6 条指向不存在订单的站内通知链接（见第八节清单）。
