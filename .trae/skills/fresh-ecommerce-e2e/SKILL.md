---
name: fresh-ecommerce-e2e
description: 鲜达生鲜 e2e 回归的环境准备与残留清理手册。要在本机启动 MySQL 与 8081 后端跑 tests/api_e2e.py、member_day_repurchase_e2e.py、cold_chain_recoverable_e2e.py，或跑完后清理冷链超温残留（temperature_record 的 MANUAL/WARN 记录）时使用。不用于单元测试、纯前端构建或线上演示站发布。
---

# 鲜达生鲜 e2e 回归准备与清理

按顺序执行。每一步都有可复制的命令与判据，不要跳步。

## 1. 适用场景

- 在真实运行栈上跑 `tests/` 的 Python e2e（接口主链路、会员日复购、冷链超温拦截）。
- 复现「冷链超温拦截 / 商品被临时锁单 / coldHold 异常」，或为下一次 e2e 做干净起点。
- 不适用：`mvn -B test` 纯单元/上下文测试（不连真实库）、前端 `npm run build`、web-preview 演示站回归。

## 2. 启动依赖（顺序不能颠倒）

1. **MySQL**：Windows 服务 `MySQL80`（或 `MySQL`），库名默认 `fresh_ecommerce`。
   首次建库：`mysql -uroot -p123456 < sql/schema.sql`；演示账号与商品由启动时的
   `DataInitializer` / `DemoDataInitializer` 自动补齐（`user/shop/admin`）。初始口令不再固定为 123456：
   启动前设 `SEED_DEFAULT_PASSWORD`，否则各账号随机生成并在首次启动日志打印一次（检索 `[初始化] 账号 admin`）。
2. **后端 8081**：必须保持 `spring.main.allow-circular-references: false`（application.yml 已是 false）。
   不要为绕过启动失败而加 `--spring.main.allow-circular-references=true`——那会掩盖真实的循环依赖，
   应按报错拆依赖。
3. **就绪判据**：`GET http://127.0.0.1:8081/actuator/health` 返回 `status=UP`，
   且 `GET http://127.0.0.1:8081/api/products?page=1&size=1` 返回 `code=200` 且有数据。

PowerShell 启动示例（在 `backend/` 目录）：

```powershell
$env:DB_PASSWORD = "123456"          # 必填，无默认值
$env:JWT_SECRET  = -join ((1..64) | ForEach-Object { '{0:x}' -f (Get-Random -Max 16) })
$env:SMS_PROVIDER = "mock"           # 本机全局常被设为 cloud，显式覆盖
mvn -B spring-boot:run
```

重启后端前先确认 8081 没有旧进程（旧进程不会加载新代码）：

```powershell
Get-NetTCPConnection -LocalPort 8081 -State Listen -ErrorAction SilentlyContinue |
  ForEach-Object { Stop-Process -Id $_.OwningProcess -Force }
```

## 3. 必需环境变量

| 变量 | 必填 | 默认 | 说明 |
|------|------|------|------|
| `DB_PASSWORD` | 是 | 无 | `application.yml` 写死 `${DB_PASSWORD}`，缺失直接启动失败 |
| `DB_USERNAME` | 否 | `root` | |
| `DB_URL` | 否 | `jdbc:mysql://localhost:3306/fresh_ecommerce?...` | 换库/换端口时改这里 |
| `JWT_SECRET` | 是 | 无 | 无默认值，缺失启动失败；每次重启换值会让旧令牌全部失效（e2e 每次重新登录，无碍） |
| `SMS_PROVIDER` | 是 | `mock` | **必须显式设为 `mock`**：本机全局环境常是 `cloud`，真实短信模式达到 `security.login.captcha-threshold`（默认 3 次失败）后强制图形码，e2e 与前端都没有图形码输入，会直接把演示登录锁死；mock 还会在响应体回显验证码 |
| `SERVER_PORT` | 否 | `8081` | 所有脚本默认指向 8081 |
| `ALERT_ENABLED` | 否 | `true` | 本地跑 e2e 建议 `false`，避免告警邮件/站内信噪音 |
| `PAYMENT_MQ_ENABLED` / `IOT_MQTT_ENABLED` | 否 | `false` | 保持 false，避免依赖 RocketMQ/MQTT |

启动后自检短信通道：`GET /api/auth/sms/config` 应返回 `data.mock=true`、`data.captchaRequired=false`。

## 4. 要跑的脚本清单

在项目根目录执行（Python 3，零第三方依赖）。

| 脚本 | 命令 | 覆盖 |
|------|------|------|
| `tests/api_e2e.py` | `python tests/api_e2e.py` | 主链路、角色鉴权、推荐、评价、参数校验、库存预警、管理端；默认 `BASE=http://localhost:8081` |
| `tests/member_day_repurchase_e2e.py` | `$env:BASE="http://127.0.0.1:8081"; python tests/member_day_repurchase_e2e.py` | 会员日提醒窗口、90 天复购、平台复购率 |
| `tests/cold_chain_recoverable_e2e.py` | `$env:BASE="http://127.0.0.1:8081"; python tests/cold_chain_recoverable_e2e.py` | 冷链温控契约、超温前置拦截、下单频控可恢复、coldHold/coldBlocked |

注意：

- 后两个脚本**默认指向隔离实例 `http://127.0.0.1:3131`**（`BASE` 或 `BASE_URL` 可覆盖）。打 8081 必须显式设 `BASE`，否则会连不上或打到别的实例。
- `tests/api_e2e.py` 的数据库断言用 `MYSQL` 环境变量，默认 `mysql -uroot -p123456 fresh_ecommerce`；本机没有 mysql 客户端时只跳过 DB 断言。
- 通过判据：脚本末尾 `PASS=n FAIL=0`，进程退出码 0。
- 不要把冷链脚本指向演示端口 `3000/3100` 或持久化实例——它会真的注入超温记录。

## 5. 已知残留：冷链 e2e 的 MANUAL/WARN 温度记录

`cold_chain_recoverable_e2e.py` 会调用 `POST /api/cold-chain/simulate-breach?productId=...`，
后端 `ColdChainServiceImpl.injectBreach` 向 **`temperature_record`** 插入一条
`source='MANUAL'`、`status='WARN'`、温度为温区上限 +5℃ 的记录。

`assertShippable` 取每个商品**最近 3 条**采样，任一超温即拦截，因此这一条记录会让：

- 商品在结算/下单被前置拦截，订单详情出现 `coldBlocked` / `coldHold`（字段为 `zoneMin` / `zoneMax`）；
- 商家发货、平台运力取货报「冷链超温拦截」，商品被临时锁单；
- 下一次重跑冷链 e2e 时 CC02（正常温控可下单）等前置步骤失败。

### 清理（可直接执行）

```sql
-- 只删演示注入的越界记录，保留 IOT_MOCK 正常采样
DELETE FROM temperature_record WHERE source = 'MANUAL' AND status = 'WARN';

-- 校验：应为 0 行
SELECT COUNT(*) FROM temperature_record WHERE source = 'MANUAL' AND status = 'WARN';
```

PowerShell 一行（Windows 本机）：

```powershell
mysql -uroot -p123456 fresh_ecommerce -e "DELETE FROM temperature_record WHERE source='MANUAL' AND status='WARN';"
```

只清理某个商品时追加 `AND product_id = <id>`。若刚跑完 e2e 又担心 IOT_MOCK 采样凑近超温，
可查最近采样确认再决定：

```sql
SELECT product_id, zone, temp, source, status, recorded_at
FROM temperature_record ORDER BY recorded_at DESC LIMIT 20;
```

### 另一类残留：待支付订单

e2e 会留下 `CREATED` 订单（30 分钟超时任务可能还没扫到）。它会让冷链脚本取不到预期的
`orderNo`（表现为 `KeyError: 'orderNo'`），也会干扰按组展示/频控断言。跑前先看一眼：

```sql
SELECT order_no, status, group_no, remark FROM `order`
WHERE status = 'CREATED' ORDER BY id DESC LIMIT 20;
```

清理走接口，不要直接改库（要回补库存/券/积分，且合单子单必须整组取消）：

- 单张：`POST /api/orders/{orderNo}/cancel?reason=e2e-cleanup`
- 跨店合单：`POST /api/orders/group/{groupNo}/cancel?reason=e2e-cleanup`
  （重复取消返回 `alreadyClosed=true`，不会重复回补）

## 6. 跑前检查清单

- [ ] MySQL 服务在跑，`fresh_ecommerce` 可连。
- [ ] 后端 8081 `/actuator/health` = UP，且 `allow-circular-references=false`。
- [ ] `SMS_PROVIDER=mock`，`/api/auth/sms/config` 返回 `mock=true`。
- [ ] `SELECT COUNT(*) FROM temperature_record WHERE source='MANUAL' AND status='WARN';` 为 0。
- [ ] 没有上一轮遗留的 `CREATED` 订单（否则先按上节取消）。
- [ ] 连续下单的脚本已包含 10s 频控等待：`order.throttle.seconds` 默认 10，
      冷链脚本用 `ORDER_THROTTLE_WAIT_S`（默认 10.5）控制；取消订单**不会**提前释放频控窗口。
- [ ] 断言冷链字段用 `zoneMin` / `zoneMax`（不是 `min` / `max`），并同时看 `compliant`。

## 7. 跑后检查清单

- [ ] 三个脚本都是 `FAIL=0`，退出码 0。
- [ ] 再执行一次 `MANUAL/WARN` 清理（冷链脚本每跑一次就新增一条）。
- [ ] 确认没有残留在途锁单：抽一张已支付冷链订单查详情，`coldBlocked` 应为 false / 无 `coldHold`。
- [ ] 需要保留现场时不要删 `IOT_MOCK` 记录；只删 `source='MANUAL' AND status='WARN'`。
- [ ] 记录当次 `PASS` 数字，便于和基线（api 52 / member_day 11 / cold_chain 23）比对。

## 8. 常见故障

| 现象 | 原因 | 处理 |
|------|------|------|
| 后端启动失败 `Could not resolve placeholder 'JWT_SECRET'` / `'DB_PASSWORD'` | 环境变量没设 | 按第 2 节设置后重启 |
| e2e 登录返回「登录失败次数过多」 | 真实短信模式触发限流，或连续失败累计到锁定 | 用 `SMS_PROVIDER=mock` 重启（`LoginAttemptGuard` 在内存，重启即清） |
| 冷链脚本 `KeyError: 'orderNo'` | 库内已有 `CREATED` 订单干扰 | 按第 5 节取消遗留待支付单 |
| 冷链脚本 CC02 失败、提示「冷链超温拦截」 | 上一轮注入的 MANUAL/WARN 没清 | 执行第 5 节 DELETE |
| 冷链脚本连不上 | 默认 BASE 是 3131 | 显式 `$env:BASE="http://127.0.0.1:8081"` |
| 分页断言 `size` 不是 99999 | 后端把 `size=99999` 钳制为 100 | 这是预期行为，断言应为 `size=100` |
