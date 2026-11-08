---
name: fresh-ecommerce-release
description: 鲜达生鲜发布流程手册。把 web-online 演示站发布到 WorkBuddy 前，必须先跑种子数据闸门（连 fresh_ecommerce 核对计数基线、库存账实、券计数、秒杀对账、三端登录与首页数据），不过不允许发布；失败时用 --restore-seed 恢复基线。用于发布、发版、上线、发布前体检、种子数据被演示改乱后的恢复；不用于单元测试或纯前端构建。
---

# 鲜达生鲜发布流程

发布动作只有一条主线。**第 0 步种子数据闸门是强制前置步骤，不允许跳过、不允许凭记忆判断“数据应该还在”。**

## 0. 发布动作的边界

- 本仓库负责：构建前端、对齐静态产物、同步 `web-preview` Node 代码到 `web-online`、执行发布前闸门。
- WorkBuddy 负责：调用 `workbuddy_sites_deploy` 上传 `web-online`。TRAE 会话内没有 deploy 工具，不要假装能自动发版。
- 发布脚本：[publish_preprocess.cjs](file:///d:/biyesheji/fresh-ecommerce/scripts/publish_preprocess.cjs)。顺序是构建 → 同步 → 闸门 → 校验；闸门不过会直接 `exit 1`，且不生成发布令牌。
- WorkBuddy 技能加载位置是 `C:\Users\asus\.workbuddy\skills\fresh-ecommerce-release\SKILL.md`；`.trae/skills` 只属于 TRAE，WorkBuddy 不扫描。WorkBuddy 侧已安装同名技能。

## 1. 环境变量（不落明文）

连接参数只从环境变量读取，禁止写进 skill、脚本或提交到仓库：

```powershell
$env:DB_HOST = "127.0.0.1"          # 线上容器 MySQL 改成实际地址
$env:DB_PORT = "3306"
$env:DB_USERNAME = "root"
$env:DB_PASSWORD = "***"            # 必填，由执行人注入
$env:DB_NAME = "fresh_ecommerce"
$env:DEMO_LOGIN_PASSWORD = "***"    # 三端登录校验用；缺省则闸门判失败
$env:PREPUBLISH_API_BASE = "http://127.0.0.1:8081"   # 线上执行时改成线上 API
```

Python 解释器可用 `PREPUBLISH_PYTHON` 指定；驱动依赖为 `pymysql`（`pip install pymysql`）。

## 2. 强制步骤 0：种子数据闸门

任何发布（包括只改前端）都必须先执行：

```powershell
# 只体检，不写数据；失败 exit 1
node scripts/publish_preprocess.cjs --seed-gate-only

# 或者直接走完整发布预处理：闸门 → 构建 → 同步 → 盘上校验
node scripts/publish_preprocess.cjs
```

也可以单独跑检查脚本：

```powershell
python scripts/prepublish_seed_check.py
python scripts/prepublish_seed_check.py --restore
```

判定口径固化在 [seed_baseline.json](file:///d:/biyesheji/fresh-ecommerce/scripts/seed_baseline.json)，检查逻辑在 [prepublish_seed_check.py](file:///d:/biyesheji/fresh-ecommerce/scripts/prepublish_seed_check.py)。详细说明见 [发布前种子数据闸门.md](file:///d:/biyesheji/fresh-ecommerce/docs/发布前种子数据闸门.md)。

### 2.1 检查项（全部 PASS 才放行）

| 组 | 检查 | 口径 |
| --- | --- | --- |
| 连库 | `fresh_ecommerce` 可连接 | `SELECT 1` 成功 |
| 计数基线 | `data_quality_event` / `risk_event` / `product_price_log` / `comp_crawl_batch` / `order` / `product` / `user_coupon` | 实际值 ≥ 下限；事件类只增不减，券允许 31→20 的核销损耗 |
| 账实一致 | `product.stock` = ACTIVE 批次 `available_qty` 合计 | 差异条数必须为 0 |
| 负库存 | `product.stock` / `product_batch.available_qty` | 不得为负 |
| 券计数 | `coupon_template.claimed_count` = `user_coupon` 实际条数 | 差异条数必须为 0 |
| 秒杀对账 | 每个活动的额度账（初始=剩余+成交）与流水账（成交=流水出库） | 逐活动额度差、流水差均为 0；无未处理 WARN/BLOCK 事件 |
| 演示账号 | `user` / `shop` / `admin` 登录 | HTTP 200，返回角色 USER/MERCHANT/ADMIN |
| 演示数据 | 可售商品、进行中的秒杀、可领取的券 | 可售商品 ≥15，进行中的秒杀 ≥3，可领券 ≥5 |
| 首页接口 | `GET /api/products?page=1&size=1` | `code=200` 且 `total>0` |

任何一项 FAIL：**停止发布**，不得先发再说。

## 3. 失败时两条路

### 路 A：恢复种子数据到基线（推荐）

```powershell
node scripts/publish_preprocess.cjs --restore-seed
# 等价于
python scripts/prepublish_seed_check.py --restore
```

恢复动作只复用既定事实，不自创口径。前提是目标库已由后端启动完成初始化（`product` / `product_batch` 有基础数据）；空库先启动后端一次再恢复：

1. 执行 `sql/seed_demo_data.sql`（既有幂等种子）。
2. 执行 `sql/migration_demo_seed_fix_20261107.sql`（既有演示数据修正）。
3. 清理 `order_id IS NULL` 的占位秒杀参与记录。
4. 重设每个秒杀活动 `initial_stock = seckill_stock + 成交数`。
5. 库存账实对齐：`product.stock` 与 ACTIVE 批次合计差额补 `PREPUB-YYYYMMDD-<pid>` 批次；批次多于商品库存时商品库存向批次合计对齐。
6. `coupon_template.claimed_count` 与 `user_coupon` 实际条数对齐。
7. 补写当天秒杀对账事件（同日同活动唯一，重复执行只更新不新增）。

**幂等要求**：恢复后脚本会立刻全量复检；再执行一次 `--restore` 必须仍然是 PASS，计数与批次不应继续增长。已实测两次连续恢复，`order=58`、`product=17`、`user_coupon=31`、库存差异=0、券计数差异=0 保持不变。

### 路 B：中止发布并报差异清单

闸门输出会逐条列出失败项与实际值/允许范围；日志里是同样的结构化记录。把差异清单交给对应负责人，修完重跑步骤 0。**不要手工改库绕过闸门，也不要把 FAIL 当 WARN 放行。**

## 4. 闸门通过后再构建与同步

```powershell
node scripts/publish_preprocess.cjs
```

脚本依次执行：`npm run build` → 对齐 `web-preview` / `web-online` / backend static → 同步 Node 代码 → 种子闸门 → 盘上全量比对 → 打印线上入口 hash。只有闸门 PASS 且全部齐平才进入最后一步。

## 5. 最后一步：WorkBuddy 点发布

1. 确认上一步打印 `齐平` 且无 FAIL。
2. 在 WorkBuddy 站点面板点「发布」。
3. 发布后做最小烟测：线上首页有商品、进行中的秒杀有场次、领券中心有可领券、`user/shop/admin` 可登录。
4. 若线上数据异常，先回看本次 `docs/prepublish/seed-gate-*.log`，确认发布前状态，再决定回滚或恢复。

## 6. 留痕

每次闸门都会写两份同时间戳记录（自动生成，不需手工建）：

- `docs/prepublish/seed-gate-YYYYMMDD-HHMMSS.json`：结构化结果，含前置检查、恢复动作、复检结果、结论。
- `docs/prepublish/seed-gate-YYYYMMDD-HHMMSS.log`：人读版本，逐项 PASS/FAIL 与恢复明细。
- `web-online/data/prepublish_gate.json`：本次发布令牌，含检查时间、数据库、产物哈希；`web-online/server.js` 启动时强制校验，缺失/过期/哈希不符都拒绝起服务。

发布前异常、线上事故复盘，先查最近一份记录。

## 7. 禁止事项

- 禁止跳过步骤 0 直接构建/发布。
- 禁止把数据库口令、演示口令写进 skill、脚本、日志或提交。
- 禁止为了让闸门变绿而手工调高 `seed_baseline.json`；基线变更必须来自新的既定口径并单独评审。
- 禁止手工伪造、复制或复用 `web-online/data/prepublish_gate.json`；令牌与产物哈希绑定，过期即失效。
- 禁止在 `--check` / `--check-assets` 只读模式下写库；这两个模式本来就不触发闸门。
- 不执行 `git commit` / `git push`，除非用户明确要求。
