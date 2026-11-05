# web-preview（演示镜像 · 薄代理模式）

只做两件事，不再维护第二套业务实现：

1. 托管 Vue3 SPA 静态产物（`index.html`、`assets/`、`products/`、`promo/`、`uploads/`）
2. 把 `/api/**` 原样反向代理到 Java 后端

## 启动

```bash
node server.js
# 默认监听 http://127.0.0.1:3000，转发到 http://127.0.0.1:8081
```

## 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `PORT` | `3000` | 镜像自身监听端口 |
| `BACKEND_BASE_URL` | `http://127.0.0.1:8081` | Java 后端地址（含协议与端口，不带尾斜杠） |
| `PROXY_TIMEOUT_MS` | `20000` | 代理超时（毫秒），超时按「后端不可用」返回 503 |
| `QUIET` | - | `1` 时关闭访问/代理错误日志 |

也支持同目录 `runtime.env` 注入（同名环境变量优先，不被文件覆盖）。

## 线上演示的部署要求

薄代理模式下**线上演示必须有一个可访问的 Java 后端**（含 MySQL）：

1. 启动 Java 后端（端口 8081，需配置 `DB_URL/DB_USERNAME/DB_PASSWORD/JWT_SECRET`）；
2. 让镜像能访问到它：把 `BACKEND_BASE_URL` 指到后端地址（跨机器时用内网/公网可达地址）；
3. 静态产物由前端构建生成后同步到本目录（`index.html` + `assets/`）。

若后端不可达：

- 静态页面仍然可以打开；
- 所有 `/api/**` 返回 **503 + 结构化 JSON**（`{code:503,message:"演示后端暂不可用…",backend}`）；
- 前端在接口错误处提示「演示后端暂不可用，请稍后重试」，不会白屏、不会静默失败。

## 与旧版的差异

旧版内置 Mock API（`routes/`、`lib/`、`data/state.json`）已归档到 `web-preview-legacy/`，仅作备查，
本进程不加载。业务规则（订单、支付、提现、结算、跨店合单）唯一事实源是 Java 后端。

## 静态产物重新生成

```bash
cd ../frontend && npm run build
# 将 dist/index.html 与 dist/assets/ 覆盖到本目录
```
