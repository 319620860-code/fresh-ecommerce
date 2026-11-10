# 鲜达生鲜 · xianda.me 上线手册

> 本文覆盖：域名 NS 迁到 Cloudflare → DNS/证书/强制 HTTPS → 首次部署 → 健康检查 → 回滚 → 故障排查。
> 价格与活动规则**查证时间为 2026-11-10**，来源见文末；阿里云活动随时调整，**下单页展示为准**。
> 本文只描述 `deploy/` 这层交付物，不涉及前后端业务代码改动。

---

## 0. 一页结论

| 路线 | 适用 | 年度现金成本（查证日） | 关键限制 |
| --- | --- | --- | --- |
| **A. 大陆学生机 + Cloudflare 代理** | 有公网服务器、域名能备案 | 99 元/年（ECS 2核2G/3M） | `.me` 必须能通过工信部后缀核验，否则大陆 80/443 会被拦 |
| **B. Cloudflare Tunnel** | 没有公网服务器 / 不想备案 / 只想先跑通 | 0 元（本机或内网机器跑容器） | 机器要常开；不做入站端口，天然免备案 |
| **C. 香港/海外轻量** | 想要独立公网 IP 又不想备案 | 288 元/年（2核1G/30M）起 | 大陆访问延迟比大陆机房高 |

**推荐路径**：先走 **B** 把 `xianda.me` 今天就跑通（不花钱、不备案、不动服务器），验收通过后再决定要不要上 A/C 换成 7×24 的常驻机器。三者的应用层配置完全一样，只换入口。

`deploy/` 已在本机验证过的项：前端构建、nginx 配置语法、nginx 静态/回退/反代运行时行为、compose 配置解析。**没有验证**：镜像实际构建与容器启动（本机无 Docker，见 §3）。

---

## 1. 部署包结构

```
deploy/
├── docker-compose.yml            # 编排：默认(nginx+web) / full(+Java+MySQL+Redis) / tunnel(+cloudflared)
├── Dockerfile                    # 多目标：frontend 构建 → web / nginx / backend 运行镜像
├── Dockerfile.dockerignore       # 构建上下文裁剪（仓库 4.7GB，必须裁剪）
├── nginx.conf                    # 入口：静态 + history 回退 + /api 反代 + gzip + 缓存 + 健康检查
├── nginx/
│   ├── security-headers.conf     # 安全头 snippet（与 mock / Java 同口径）
│   ├── proxy-common.conf         # 反代公共参数（X-Forwarded-*、超时、关闭缓冲）
│   └── sw-kill.js                # 自毁 Service Worker，部署为 /sw.js
├── cloudflared/config.yml        # 隧道回源规则（无公网服务器路线）
├── mysql/init/00-init.sh         # 首次启动：schema → migration_* → seed
└── .env.example                  # 所有环境变量的唯一入口
```

两个 profile 的容器集合：

| 命令 | 实际启动 | 内存占用（估算） |
| --- | --- | --- |
| `docker compose up -d` | nginx + web(mock) | ≈ 120 MB |
| `docker compose --profile full up -d nginx backend mysql redis` | nginx + Java + MySQL + Redis（不带 mock） | ≈ 1.7 GB |
| `docker compose --profile tunnel up -d` | nginx + web + cloudflared | ≈ 130 MB |

---

## 2. 服务器规格建议

### 2.1 查证说明

- 查证时间：**2026-11-10**。
- 官方页面优先（活动规则、学生权益、99 元机型页），价格细节辅以阿里云开发者社区当日行情文章；社区文章不是报价承诺，**最终以购买页结算金额为准**。
- 阿里云活动价分「秒杀」「新客」「原价」三档，续费价与首年价经常不同，下表逐项注明。

### 2.2 学生/高校计划当前能买到的机型与价格

| 机型 | 配置 | 公开价（首年） | 月付 | 续费 | 备注 |
| --- | --- | --- | --- | --- | --- |
| 轻量应用服务器 **2核2G** | 200M 峰值带宽 / 40G ESSD / 不限流量 | **38 元/年**（每日 10:00、15:00 限量秒杀）；未抢到 **68 元/年**（新客价） | 无学生月付特价（按原价约 45–56 元/月） | 恢复原价（官方标价约 459 元/年） | 大陆节点；峰值带宽不是独享，晚高峰会跑不满 |
| 轻量应用服务器 **2核4G** | 200M 峰值带宽 / 50G ESSD | **199 元/年** | **9.9 元/月**（抢购） | 恢复原价 | 两档里唯一有 9.9 元级月付的 |
| ECS 经济型 e **2核2G**（学生机） | 3M **固定**独享带宽 / 40G ESSD Entry | **99 元/年** | 无（年付） | **同价续费**（限同配置），活动截止 2027-03-31 | 官方「学生专属权益」里的权益二；日常价 1507.56 元/年 |
| ECS 通用算力 u1 **2核4G** | 5M 固定独享带宽 / 80G ESSD Entry | **199 元/年** | — | 同价续费（99/199 计划，页面写至 2029-03-31） | 4G 档里带宽最实在的一台 |
| 轻量应用服务器 香港 **2核1G** | 30M 峰值 / 不限流量 | 288 元/年 | 24 元/月 | — | 免备案 |
| 轻量应用服务器 香港 **2核2G** | 30M～200M 峰值 | 约 288 元/年 | 24–25 元/月起 | — | 免备案；实测参考延迟约 50ms（跨境线路） |

要点：

- **2核2G 档没有 9.9 元级月付**，公开特价全部是年付；要短周期试用，落到 2核4G 轻量的 9.9 元/月。
- 38 元、199 元是**秒杀/新客**价，不是随时能买；99 元学生机是**新老同享、续费同价**，稳定性最好。
- 「200M 峰值带宽」是轻量的共享峰值，不能按 200M 估算并发；ECS 的 3M/5M 是**固定独享**，反而更适合长期跑站点。

### 2.3 300 元券的适用范围（逐条）

依据：阿里云高校学生专属权益活动规则（页面活动规则 §3）+ 帮助中心《学生专属权益》（更新 2026-06-03）+《完成学生身份验证领取高校计划权益》。

| 问题 | 结论 |
| --- | --- |
| 谁能领 | 完成学生认证的中国高校在校生（专科/本科/硕士/博士/在职研究生），**同一身份证或同一手机号每年限 1 张** |
| 有效期 | 自领取之日起 **1 年**；到期未用余额作废；一年内即使学生认证过期，已领的券仍可用 |
| 是否限新购 | 规则里没有「仅限新购」的限制，是**无门槛抵扣金**，但只能用于**学生用券专区列出的商品规格** |
| 能否用于轻量 | 可以，但**仅限用券专区里列出的规格**；结算页勾选不上就是不在范围 |
| 能否抵扣带宽/云盘 | 券是**订单级抵扣**，订单里含带宽、系统盘费用时一起抵扣；**不能**当作按量付费产品的账户预留金额 |
| 能否与折扣叠加 | **不能与产品折扣叠加**（规则 §3.4 第 2 条）；同一订单也不能和其他券同用 |
| 使用次数 | 订单金额 ≤ 券余额时可**反复使用，直到余额清零** |
| 不含什么 | 域名、虚拟主机、云市场第三方商品都不在「公共云产品」范围内 |
| 退款 | 用券订单退款后，退回的券**对应品类不可二次使用** |
| 明确例外 | **99 元学生机不可使用 300 元券抵扣**（帮助中心原文） |

### 2.4 300 元券怎么用最划算

1. **别拿券去买 38/68/199 元的特价机**：那些是折扣价，规则上不与券叠加，勾选不上，纯浪费一次领券机会。
2. 券真正划算的用法：买**原价/按量**的资源，例如 2核4G 轻量的原价月付、RDS、OSS、共享流量包、CDN。
3. 券**不能买域名**：`.me` 的注册费必须另付（Cloudflare 托管 NS 本身免费）。
4. 结论：如果只买一台 99 元学生机，**券留着不抵扣这台**；把这 300 元花在 4G 档原价、或数据库/流量包上更值。

### 2.5 两档部署的最低可行配置

| 项 | mock 版（nginx + Node mock） | full 版（Java + MySQL + Redis + nginx） |
| --- | --- | --- |
| 实测/估算内存 | Node 进程 **53.5 MB**（本机实测 RSS）+ nginx ≈ 10 MB + Docker 与系统 ≈ 200 MB → **≈ 320 MB** | Java（`-XX:MaxRAMPercentage=60`，2G 机器≈1.2G 堆）+ MySQL 8 ≈ 400 MB + Redis ≈ 10 MB + nginx 10 MB + 系统 200 MB → **≈ 1.9 GB** |
| 最低 CPU | 1 核可用 | 2 核（Java 启动、MySQL 初始化都吃 CPU） |
| 最低内存 | **1 GB**（2G 更稳） | **2 GB 能跑但无余量**，**推荐 4 GB** |
| 磁盘 | 40 G 够（镜像 ≈ 1.2 GB，产物 6.45 MB） | 40 G 够（多一个 MySQL 数据卷 + 125 MB jar + Maven 构建缓存约 1.5 GB） |
| 带宽 | 3M 可用（见 §2.6） | 3M 偏紧，5M 起 |

**2G 跑 full 版的具体做法**（能跑，但要收着来）：

```bash
# 1) 不要带 mock 容器，省 54MB
docker compose --profile full up -d nginx backend mysql redis

# 2) 限制 Java 堆：.env 里加 JAVA_TOOL_OPTIONS，compose 的 backend 会继承
#    （Dockerfile 默认 -XX:MaxRAMPercentage=60，2G 时约 1.2G，太大）
JAVA_TOOL_OPTIONS=-Xms256m -Xmx640m -XX:MaxRAMPercentage=40

# 3) MySQL 缓冲池压到 128M（默认也是 128M，别调大）
#    在 docker-compose.yml 的 mysql.command 里追加：
#      - --innodb-buffer-pool-size=128M

# 4) 加 2G swap（阿里云默认没有 swap）
fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
```

结论：**mock 版 2核2G 完全够；full 版 2核2G 是临界值（要按上面调参并接受偶发 OOM），正式用建议 2核4G。**

### 2.6 3M 峰值带宽跑 6.44MB 首屏，实际感受

先说数字（本机构建产物实测）：

| 指标 | 体积 |
| --- | --- |
| 全站产物 | 392 文件 / **6.45 MB** |
| 首屏 index.html 直接引用的 4 个文件 | **573 KB**（gzip 后 **175 KB**） |
| 全部 JS/CSS/SVG/JSON | 3.24 MB（gzip 后 **1.06 MB**） |
| 商品图（懒加载，不在首屏） | 3.2 MB |

3M 固定带宽 = 3 Mbps ≈ **375 KB/s** 上限（阿里云 3M 实例实测下载约 384 KB/s）。

| 场景 | 冷启动耗时（理论，满速） | 实际感受（含 RTT、并发上限、晚高峰） |
| --- | --- | --- |
| 首屏 4 个文件，开 gzip（本部署默认开） | 175 KB ÷ 375 KB/s ≈ **0.5 s** | **1.5–3 s** 可交互 |
| 首屏不开 gzip | 573 KB ÷ 375 KB/s ≈ 1.5 s | 4–6 s |
| 首屏之后的剩余资源 | 1.06 MB ÷ 375 KB/s ≈ **2.8 s** | 首屏已可点，后台继续拉 |
| 全站冷加载（含商品图） | 6.45 MB ÷ 375 KB/s ≈ **17 s** | 图片滚动时逐张出现，会有明显"慢慢刷出来"的感觉 |
| 10 个并发用户同时首屏 | 3.75 MB 排队 | 明显卡顿，3M 只适合演示/答辩 |

**Cloudflare 能省多少**：

- `/assets/*` 是带内容 hash 的文件名，nginx 已发 `Cache-Control: public, max-age=31536000, immutable`，Cloudflare 默认会缓存这类静态资源 → **命中后回源字节 ≈ 0**。
- 首屏静态 175 KB × 1000 次访问 = 175 MB 回源；走 CF 后只剩首次约 175 KB，**回源节省 > 99%**，源站 3M 带宽不再卡首屏。
- 不会被 CF 缓存的部分：`/api/**`（默认 BYPASS）、`index.html`（CF 对 HTML 默认 DYNAMIC，每次回源约 2 KB）。这两块对 3M 几乎无压力。
- 代价要说清楚：Cloudflare 免费版的大陆访问通常落到香港/新加坡/日本节点，**延迟不一定比大陆机房低**，甚至可能更高。CF 在这里的主要收益是**省源站带宽 + 免费 HTTPS + 隐藏源站 IP**，不是"加速"。

### 2.7 最终两档结论

| 档位 | 选型 | 年成本（查证日） | 适用判断 |
| --- | --- | --- | --- |
| **最省能跑** | ECS 经济型 e 2核2G / 3M / 40G：**99 元/年**（续费同价，学生机）；配 Cloudflare 代理 | **99 元/年** | 只跑 mock 版（nginx+Node），演示、答辩、日常访问完全够；3M 下首屏 1.5–3 s |
| 备选最省 | 轻量 2核2G **38 元/年**（秒杀）或 68 元/年 | 38–68 元/年 | 内存相同、峰值带宽更大，但**续费恢复原价**，且秒杀抢不到就没有 |
| **推荐** | ECS u1 2核4G / 5M / 80G：**199 元/年**；或轻量 2核4G **9.9 元/月**（199 元/年） | 199 元/年 | 要跑 full 版（Java+MySQL+Redis）就选这档；4G 内存 + 5M 带宽不用精细调参 |
| 免备案替代 | 香港轻量 2核1G / 30M：**288 元/年** | 288 元/年 | `.me` 备案核验不通过、又不想用 Tunnel 时选它 |

一句话：**只上线演示 → 99 元学生机 + CF 代理；要真后端 → 199 元 2核4G/5M。**

---

## 3. 前置条件与本地验证状态

### 3.1 必须先在机器上装好

| 依赖 | 用途 | 检查命令 |
| --- | --- | --- |
| Docker Engine 24+ / Docker Desktop | 跑 compose | `docker --version` |
| Docker Compose v2 | `docker compose` | `docker compose version` |
| （full 版）能访问 Maven 中央仓库 | 镜像内 `mvn package` 拉依赖 | 构建日志无 `Could not transfer artifact` |
| 域名 + Cloudflare 账号 | DNS / 证书 / 代理 | — |

### 3.2 本机验证结果（2026-11-10）

| 项 | 结果 | 证据 |
| --- | --- | --- |
| 前端生产构建 | **通过** | `npm run build` 退出码 0，10.5 s，392 文件 / 6.45 MB |
| nginx 配置语法 | **通过** | 真实 nginx 1.24 `nginx -t` → `syntax is ok` / `test is successful` |
| nginx 运行时行为 | **通过** | 9 项联调见 §3.3 |
| `docker compose config` | **通过** | compose v2 解析成功；`--profile full` / `--profile tunnel` 服务集合符合预期 |
| 镜像构建 / 容器启动 | **未验证** | 本机没有 Docker（PATH、Program Files、WSL 内均无），需在有 Docker 的机器上跑一次 §7 |
| full 版 Java 构建 | **未验证** | 同上；且需网络下载 Maven 依赖 |

### 3.3 已实测的 nginx 行为（真实 nginx + 真实 mock）

| 请求 | 期望 | 实测 |
| --- | --- | --- |
| `GET /healthz` | 200 | 200 |
| `GET /` | 200 且 `Cache-Control: no-store` | 200，no-store + CSP 存在 |
| `GET /assets/index-*.js` | 200 且 `immutable` | 200，`public, max-age=31536000, immutable` |
| `GET /sw.js` | 200，JS，no-store | 200，`application/javascript`，no-store |
| `GET /api/system/diag` | 反代到 mock，200 JSON | 200，返回 `uptimeSec` |
| `GET /product/1`（深链） | 200 且带分享标题 | `<title>山东烟台红富士苹果…` |
| `GET /products/<图>` | 200 图片 | 200 `image/avif` |
| `GET /assets/not-exist.js` | **404**（不能回退成 HTML） | 404 |
| gzip | 生效 | 5450 B → 2238 B |

---

## 4. 域名与 Cloudflare（三件事：NS → 记录 → HTTPS）

### 4.1 把 NS 改到 Cloudflare

1. Cloudflare 控制台 **Add a site** → 输入 `xianda.me` → 选 **Free**。
2. 记下 CF 给的两个 NS，例如 `aria.ns.cloudflare.com`、`kai.ns.cloudflare.com`。
3. 回注册商后台（阿里云/腾讯云/Namesilo 都行）→ 域名管理 → **DNS 服务器 / 自定义 NS** → 改成上面两个，删掉原有的其它 NS。
4. 验证（生效通常 5 分钟到 24 小时）：

```bash
nslookup -type=NS xianda.me 8.8.8.8      # 应返回 *.ns.cloudflare.com
nslookup -type=NS xianda.me 223.5.5.5
```

> 注册商侧如果开了 DNSSEC，改 NS 前先关掉，否则会出现解析空窗。

### 4.2 加记录（两条路线二选一）

**有公网服务器（路线 A）**——DNS → Records：

| 类型 | 名称 | 内容 | 代理状态 |
| --- | --- | --- | --- |
| A | `@` | 服务器公网 IP | **Proxied（橙云）** |
| A 或 CNAME | `www` | 同 IP / `xianda.me` | Proxied（橙云） |

**没有公网服务器（路线 B）**：不要手动加 A 记录！隧道建好后执行 `cloudflared tunnel route dns` 会自动写一条 CNAME 到 `<UUID>.cfargotunnel.com`，且**必须是橙云**。

### 4.3 证书与强制 HTTPS

Cloudflare 免费版自动签发边缘证书（Universal SSL，约几十秒到几分钟生效）。

| 设置 | 位置 | 取值 | 说明 |
| --- | --- | --- | --- |
| SSL/TLS 加密模式 | SSL/TLS → Overview | **Flexible** | 本部署的 nginx **只监听 80**，CF 到源站走 http。选 Full 会直接 502 |
| 始终使用 HTTPS | SSL/TLS → Edge Certificates | **Always Use HTTPS = On** | 访问 http 自动 301 到 https |
| 自动 HTTPS 重写 | 同上 | On | 把页面里的 http 资源改成 https |
| HSTS | 同上 | 可选 On | nginx 已经发了 `Strict-Transport-Security`，重复无害；一旦开启就难回退，先用一周再开 |
| 最小 TLS 版本 | 同上 | TLS 1.2 | 学生机没特殊需求，1.2 兼容性最好 |

**想升到 Full (strict)（推荐，回源也加密）**：给源站配一张 Cloudflare Origin Certificate（15 年、免费），存到 `deploy/certs/`，再在 `nginx.conf` 里加下面这段（默认注释掉，避免没有证书时 nginx 启动失败）：

```nginx
server {
    listen 443 ssl http2;
    server_name ${SERVER_NAME};
    ssl_certificate     /etc/nginx/certs/origin.pem;
    ssl_certificate_key /etc/nginx/certs/origin.key;
    ssl_protocols TLSv1.2 TLSv1.3;
    # 其余 location 与 80 端口那份保持一致
}
```

在 `docker-compose.yml` 的 nginx 服务里挂载 `./certs:/etc/nginx/certs:ro`，模式切成 **Full (strict)**。

### 4.4 备案（大陆服务器必看）

- 大陆节点服务器上，**未备案域名访问 80/443 会被接入商拦截**，表现为 CF 回源 522/521 或页面直接返回拦截页。
- 域名能否备案取决于后缀是否在工信部批复列表内：把 `xianda.me` 填进**阿里云 ICP 代备案系统的「域名检测」**，1 分钟就能得到结论，不要靠传闻。
- 如果 `xianda.me` 过不了后缀核验，别硬上大陆机器：
  1. 走 **路线 B（Tunnel）**——源站只主动外连，没有入站 80 端口，不受备案拦截；
  2. 或换 **香港/海外轻量**（免备案）；
  3. 或换一个可备案的后缀（如 `.cn` / `.com`）再备案。

---

## 5. 路线 A：有公网服务器

```bash
# 0) 服务器安全组/防火墙放行 80（用 Full strict 再放 443）
#    阿里云：轻量在「防火墙」页，ECS 在「安全组」里加 入方向 TCP:80

# 1) 装 Docker（Ubuntu 22.04/24.04 示例）
curl -fsSL https://get.docker.com | sh
systemctl enable --now docker

# 2) 把仓库拉上去（或只传 frontend/ backend/ web-preview/ sql/ deploy/ 这几个目录）
git clone <你的仓库> /opt/xianda && cd /opt/xianda/deploy

# 3) 配置
cp .env.example .env
#   必改：JWT_SECRET（openssl rand -base64 48）、MYSQL_ROOT_PASSWORD、REDIS_PASSWORD
#   确认：SERVER_NAME=xianda.me、SITE_PUBLIC_BASE=https://xianda.me、API_UPSTREAM=web:3000

# 4) 构建 + 启动（mock 版）
docker compose build
docker compose up -d
docker compose ps

# 5) 本机自检
curl -I http://127.0.0.1/healthz
curl -s http://127.0.0.1/api/system/diag | head -c 120
```

> 构建上下文是**仓库根目录**（`context: ..`），因为前端 `prebuild` 要读 `web-preview/products`。
> `Dockerfile.dockerignore` 已把 `.git`、`node_modules`、`dist`、`target`、备份包等排除；若用旧版 builder 不认这个文件名，把该文件复制到仓库根目录改名 `.dockerignore`。

---

## 6. 路线 B：没有公网服务器（Cloudflare Tunnel）

原理：`cloudflared` 在本地容器里**主动**向 Cloudflare 建立长连接，CF 把 `xianda.me` 的请求顺着这条连接送进来，所以不需要公网 IP、不用开端口、也不用备案。

### 6.1 建隧道（二选一）

**方式一：本地托管隧道（推荐，回源规则跟仓库走）**

```bash
# 在任意装了 cloudflared 的机器上（能开浏览器授权即可）
cloudflared tunnel login                        # 授权 xianda.me 所在账号
cloudflared tunnel create xianda                # 输出 UUID，并在 ~/.cloudflared/ 生成 <UUID>.json
cloudflared tunnel route dns xianda xianda.me
cloudflared tunnel route dns xianda www.xianda.me

# 把凭证放进部署包
cp ~/.cloudflared/<UUID>.json  deploy/cloudflared/
# 编辑 deploy/cloudflared/config.yml：把两处 REPLACE_WITH_TUNNEL_UUID 换成 <UUID>
```

**方式二：远程托管隧道（token，回源规则在控制台配）**

Cloudflare 控制台 → Zero Trust → Networks → Tunnels → Create a tunnel → 选 Cloudflared →
Public Hostname 加两条：`xianda.me` 和 `www.xianda.me`，Service 都填 `http://nginx:80` →
复制那串 token，把 `deploy/cloudflared/config.yml` **整个替换**为：

```yaml
token: 粘贴控制台给的 token
```

> token 模式会忽略 `ingress`，回源以控制台为准。注意 `http://nginx:80` 里的 `nginx` 是 compose 服务名，隧道容器必须和它同一个 compose 网络。

### 6.2 启动

```bash
cd deploy
docker compose --profile tunnel up -d
docker compose logs -f cloudflared     # 看到 "Registered tunnel connection" 即为通
```

### 6.3 验证

```bash
dig +short xianda.me                    # 应返回 Cloudflare 的 IP（橙云）
curl -I https://xianda.me/healthz       # 200 + "ok"
curl -s https://xianda.me/api/system/diag | head -c 120
```

> 本地机器要常开；路由器重启、机器睡眠都会断。要 7×24 就换路线 A/C。

---

## 7. 首次部署（完整命令）

```bash
cd deploy
cp .env.example .env          # Windows: Copy-Item .env.example .env
# 改 .env：JWT_SECRET / MYSQL_ROOT_PASSWORD / REDIS_PASSWORD / API_UPSTREAM

docker compose config --quiet  # 先校验变量和语法（缺变量会在这里报错）
docker compose build           # 构建 frontend → web/nginx（full 版还会构建 Java）
docker compose up -d
docker compose ps              # 三个服务应都是 running，web 为 healthy
```

**full 版（真后端）**：

```bash
# 1) .env 改 API_UPSTREAM=backend:8081
# 2) 只起需要的服务（不带 mock，省 54MB）
docker compose --profile full up -d nginx backend mysql redis
# 3) 首次启动 MySQL 会自动执行 deploy/mysql/init/00-init.sh：
#    schema.sql → migration_*.sql → seed_demo_data.sql（约 30–60 秒）
docker compose logs -f mysql
# 4) 后端首次启动要等 Spring 起来（healthcheck start_period 120s）
docker compose logs -f backend
```

> MySQL 初始化脚本**只在数据卷为空时执行一次**，顺序与 `packaging/deploy_cvm.sh` 一致：`schema.sql → migration_*.sql → seed_demo_data.sql`。
> `sql/fix_*.sql`、`sql/migrate_product_images.sql`、`sql/seed_shop_b_demo.sql` 是线上库的一次性修补/补充数据，**不在自动初始化里**；如果发现库存或商品图与演示数据对不上，再手动执行需要的那个文件：
>
> ```bash
> docker compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" fresh_ecommerce' < ../sql/fix_init_stock_backfill_20261108.sql
> ```

---

## 8. 健康检查与验收

```bash
# 入口（不经过上游，最快判断 nginx 活着）
curl -I https://xianda.me/healthz

# mock / 上游
curl -s https://xianda.me/api/system/diag

# 静态与缓存头
curl -sI https://xianda.me/ | grep -i 'cache-control'          # 期望 no-store
curl -sI https://xianda.me/assets/$(curl -s https://xianda.me/ | grep -o '/assets/index-[^"]*\.js' | head -1) | grep -i cache-control

# history 回退（应返回带商品名的 HTML，而不是 404）
curl -s https://xianda.me/product/1 | grep -o '<title>[^<]*</title>'

# 不该能访问的
curl -sI https://xianda.me/actuator/health                      # 期望 404
```

容器内自检（服务器上）：

```bash
docker compose ps
docker inspect --format '{{.State.Health.Status}}' $(docker compose ps -q web)
docker stats --no-stream
```

验收清单：

- [ ] `https://xianda.me` 打开是鲜达首页，浏览器地址栏是锁标
- [ ] `http://xianda.me` 自动跳 `https://`
- [ ] 刷新任意深链（如 `/product/1`）不 404
- [ ] 商品图能显示
- [ ] 登录/下单接口正常（mock 版用演示账号；full 版看 `docker compose logs -f backend`）
- [ ] 分享到微信/QQ 有标题和封面（`og:title` 正常）
- [ ] `Cache-Control` 与 `no-store` 符合 §3.3

---

## 9. 回滚

| 场景 | 操作 |
| --- | --- |
| 新版本页面异常，想回上一版 | 每次上线打 tag：`IMAGE_TAG=v1 docker compose build && IMAGE_TAG=v1 docker compose up -d`；回滚就是 `IMAGE_TAG=v0 docker compose up -d` |
| 前端改坏了但镜像没留 | 重新构建当前的 `HEAD`：`docker compose build --no-cache nginx && docker compose up -d nginx` |
| 想整体退回旧的托管预览 | Cloudflare DNS 把 `@` 的 A 记录改成旧的 CNAME（指向 `*.workbuddy.host`），代理改灰云；或直接暂停该记录 |
| 只回滚 nginx 配置 | `deploy/nginx.conf` 在 git 里有历史，改回后 `docker compose restart nginx`（模板在容器启动时重新渲染） |
| 数据回滚（full 版） | 上线前备份：`docker run --rm -v xianda_mysql-data:/v -v "$PWD":/b alpine tar czf /b/mysql-$(date +%F).tgz -C /v .`；恢复：解压回卷后 `docker compose --profile full restart mysql` |
| 彻底停掉 | `docker compose down`（保留卷）；`docker compose down -v`（**连数据一起删**） |

---

## 10. 常见故障

### 10.1 502 Bad Gateway

| 可能原因 | 判断 | 处理 |
| --- | --- | --- |
| full 版忘了切上游 | `.env` 里还是 `API_UPSTREAM=web:3000`，但 mock 没起 | 改成 `backend:8081` 并 `docker compose up -d nginx` |
| 上游容器没起来 | `docker compose ps` 里 web/backend 不是 running | `docker compose logs web` / `logs backend` |
| 后端还在启动 | 日志停在 `Starting Application` | 等 60–120 s；healthcheck `start_period` 就是 120 s |
| 容器重建换了 IP | 上游 10 秒内自动重新解析（配置里用了 `resolver 127.0.0.11 valid=10s`） | 等 10 s 或 `docker compose restart nginx` |
| 名字写错 | `API_UPSTREAM=backend:8080`（端口错） | 用 compose 服务名 + 容器端口：`web:3000` / `backend:8081` |

### 10.2 静态资源 404 / 页面白屏

1. **index.html 与 assets 不同源**：改了前端但只重建了 `web`/`backend`，没重建 `nginx`。三个 target 必须一起构建：`docker compose build`。
2. **Cloudflare/浏览器缓存了旧 index.html**：CF → Caching → Configuration → **Purge Everything**；我们已给 `index.html` 加了 `no-store`，正常不该再出现。
3. **只部署了 dist 没带 products**：确认镜像里 `/usr/share/nginx/html/products` 有文件。
4. **访问了带前缀的路径**：本站是根路径部署，不要挂到子目录。

### 10.3 API 跨域（CORS）

- 本站是**同源反代**（浏览器只请求 `https://xianda.me/api/...`），**不需要任何 CORS 配置**，出现跨域报错通常是前端被改成了直连别的域名。
- 若确实要直连 `api.xianda.me`：`.env` 里 `CORS_ALLOWED_ORIGINS=https://xianda.me` 必须**精确匹配**（不能写 `*`，带 cookie 时浏览器直接拒绝）。
- 另外检查 Cloudflare 有没有给 `/api/*` 开了缓存：API 必须 Cache Rule = **Bypass**，否则会拿到过期 JSON。

### 10.4 Service Worker 缓存旧包，页面不更新

这是**已知坑**，本项目在两处做了处理：

1. **新域名无历史包袱**：Service Worker 是**按源（origin）隔离**的，`workbuddy.host` 上注册的 SW 管不到 `xianda.me`。单纯换域名不会继承旧 SW。
2. **同源换包**（以后在 `xianda.me` 上迭代）：
   - `index.html` 发 `Cache-Control: no-store, must-revalidate`，浏览器每次都要重新拿入口，入口一变就会引用新的 hash 资源；
   - `/sw.js` 部署的是**自毁 SW**（`deploy/nginx/sw-kill.js`）：一旦被注册，`activate` 阶段清空所有 `Cache`、注销自己、并把窗口导航一次。

仍看到旧页面的处置顺序：

```
① 强刷：Ctrl+Shift+R（Mac: Cmd+Shift+R）
② DevTools → Application → Service Workers → Unregister
③ Application → Storage → Clear site data
④ 无痕窗口访问 https://xianda.me/sw.js，确认返回 no-store 的 JS
⑤ CF 控制台 Purge Everything
```

根治手段：任何一次上线都**同时重建 nginx 镜像**（保证 index.html 与 assets 同源），入口 HTML 永远 no-store，静态资源永远 immutable。

### 10.5 其它

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `docker compose config` 报 `required variable ... is missing` | 没建 `.env` | `cp .env.example .env` 并填值 |
| 改了 `sql/*.sql` 不生效 | 初始化脚本只在数据卷为空时跑 | `docker compose down -v` 后重来（会清数据），或手动 `mysql < xxx.sql` |
| 上传图片 413 | 请求体超过 12 MB | 调 `nginx.conf` 的 `client_max_body_size`（同时看 Java multipart 上限 10MB） |
| 登录后立刻掉登录态 | `JWT_SECRET` 每次重建都变 / 多实例不一致 | `.env` 里固定一个足够长的值，别用默认占位串 |
| CF 521 / 522 | 源站没起，或 CF 连不上源站 80 | `docker compose ps`；安全组放行 80；用 Flexible 模式 |
| 页面样式全丢、控制台 CSP 报错 | 接了额外的第三方脚本/字体 | 改 `deploy/nginx/security-headers.conf` 的 CSP 白名单，别直接删 CSP |
| 分享卡片是 http 链接 | 没把 `X-Forwarded-Proto` 传到上游，或 `SITE_PUBLIC_BASE` 写成 http | `.env` 里 `SITE_PUBLIC_BASE=https://xianda.me`；`proxy-common.conf` 已透传协议 |
| Windows 上 `docker compose build` 很慢 | 构建上下文过大 | 确认 `deploy/Dockerfile.dockerignore` 生效（旧 builder 需复制到仓库根目录改名 `.dockerignore`） |

---

## 11. 附录

### 11.1 端口与路径矩阵

| 端口/路径 | 对外 | 归属 | 说明 |
| --- | --- | --- | --- |
| 80 | 是 | nginx | 唯一入口；Full strict 时再加 443 |
| 3000 | 否 | web | mock 服务，仅 compose 内网 |
| 8081 | 否 | backend | Java，仅 compose 内网 |
| 3306 / 6379 | 否 | mysql / redis | 不映射到宿主机 |
| `/healthz` | 是 | nginx | 健康检查，不经过上游 |
| `/sw.js` | 是 | nginx | 自毁 SW |
| `/actuator/*` | **否** | nginx 拦截 | 返回 404 |
| `/api/*` | 是 | 上游 | mock 或 Java |
| `/assets/*` | 是 | nginx | 1 年 immutable |
| `/products/*` | 是 | nginx → 上游回退 | 镜像自带图；full 版新图走上游 |
| `/uploads/*` | 是 | 上游 | 凭证类图片由上游鉴权 |

### 11.2 命令速查

```bash
docker compose config --quiet                  # 校验变量与语法
docker compose build                           # 构建全部（默认 profile 用到的 target）
docker compose up -d                           # 启动 mock 版
docker compose --profile full up -d nginx backend mysql redis
docker compose --profile tunnel up -d
docker compose ps / logs -f <svc> / restart <svc>
docker compose down                            # 停容器，保留数据卷
docker compose down -v                         # 连数据卷一起删
docker stats --no-stream                       # 内存/CPU 实况
```

### 11.3 来源（查证时间 2026-11-10）

- 阿里云高校学生专属 300 元券活动规则（活动页 §3 领取/有效期/购买范围/使用规则/退款）：
  https://www.aliyun.com/activity/ecs/student-benefits
- 阿里云帮助中心《学生专属权益》（更新 2026-06-03，含「99 元学生机不可用 300 元券抵扣」、活动截止 2027-03-31）：
  https://help.aliyun.com/zh/document_detail/2881975.html
- 阿里云帮助中心《完成学生身份验证领取高校计划权益》（券可用于学生用券中心的包年包月与按量付费）：
  https://help.aliyun.com/zh/account/how-to-make-students-certification
- 阿里云 99 元机型页（2核2G / 3M / 40G ESSD Entry，新老同享、续费同价、限购 1 台、日常价 1507.56 元/年）：
  https://www.aliyun.com/daily-act/ecs/99program
- 阿里云开发者社区《2026年11月最新价格 38/99/199 元配置详解》（2026-11-10）：
  https://developer.aliyun.com/article/1781563
- 阿里云开发者社区《轻量 2核4G：9.9 元/月、199 元/年》（2026）：
  https://developer.aliyun.com/article/1734898
- 阿里云开发者社区《99 元 2核2G 3M 实测下载约 384KB/s》：
  https://developer.aliyun.com/article/1772291
- 阿里云开发者社区《轻量 2核2G 活动价 68 元/年起，官网原价 459》（2026）：
  https://developer.aliyun.com/article/1747678
- 阿里云备案帮助《域名准备与检查》（后缀须在工信部批复列表内，未列入无法备案）：
  https://help.aliyun.com/zh/icp-filing/basic-icp-service/user-guide/prepare-and-check-the-domain-name
- 阿里云开发者社区《2026 租用价格表》（香港轻量 2核1G/30M 288 元/年，免备案）：
  https://developer.aliyun.com/article/1779279
