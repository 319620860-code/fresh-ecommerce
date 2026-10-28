# 测试说明（tests/）
> 本文已并入阶段文档《04-测试与质量保证》（docs/04-测试与质量保证.md）；过程文档写作请以该篇为新入口，本文保留原始明细存底。

本目录存放**可复跑的测试资产**，与业务代码一起入库。

```
tests/
├── run_all.py                  # 统一回归入口（--tier L0|L1|L2 分层编排，首选）
├── run_all.bat                 # Windows 包装（计划任务用）
├── compare_baseline.py         # 基线对比（劣化检出，非零码退出）
├── notify.py                   # 回归失败通知钩子（投递到告警中心）
├── api_e2e.py                  # 接口端到端回归（零依赖，仅用 Python 标准库）
├── scenario_business.py        # 业务场景回归（76 场景）
├── auth_register_captcha.py    # 注册/验证码/登录回归
├── refund_e2e.py               # 退款售后回归（33 断言）
├── p1_lifecycle_e2e.py         # P1 问题生命周期回归（52 断言）
├── p2_gap_e2e.py               # P2 缺口回归（40 断言）
├── p3_capability_e2e.py        # P3 能力回归（71 断言）
├── p24_boolean_coercion_e2e.py # 布尔容错回归（17 断言）
├── scenario_throttle.py        # 下单频控专项（需默认 10 秒窗口）
├── probe_cancel_rollback.py    # 取消订单库存回滚探针
├── ui_flows.cjs                # UI 主流程（13 流程，playwright-core + Edge）
├── ui_sweep.cjs                # UI 全站遍历（520 可交互元素）
├── shots_full_sweep.cjs        # 全站截图走查（45 张）
├── order_coupon_reminder_verify.cjs # 结算页未选券提醒 + 提交二次确认（14 断言）
├── sla_contact_verify.cjs      # SLA 告警行联系电话与文案（9 断言）
├── merchant_order_locate_verify.cjs # 商家通知重复定位 + 模拟配送权限（15 断言）
├── coldchain_breach_color_verify.cjs # 冷链曲线越界段橙色着色（7 断言）
└── package.json                # UI 脚本依赖（npm install 后可用）
```

后端算法单测在 `backend/src/test/java/com/fresh/algorithm/`：
- `ForecastModelsTest` —— 销量预测三模型（移动平均 / Holt / Holt-Winters）
- `PricingRulesTest` —— 动态定价规则引擎（临期 / 积压 / 动销 / 下限保护）

## 一、后端单元测试（无需数据库）

```bash
cd backend
mvn test
```

只跑某个类：

```bash
mvn test -Dtest=PricingRulesTest
```

> 算法已抽取为纯函数类（`com.fresh.algorithm.ForecastModels` / `PricingRules`），
> 所以测试**不启动 Spring 容器、不连数据库**，秒级完成，适合放进 CI。

## 二、统一回归入口（推荐）

按《系统化测试与回归方案》的分层体系一条命令复跑，自动做健康检查、
分层编排、结果解析、汇总留痕：

```bash
python tests/run_all.py --tier L0     # 冒烟：api_e2e + ui_flows（约 1 分钟）
python tests/run_all.py --tier L1     # 核心：+ 业务场景/认证/退款/P1/频控/回滚（约 3-5 分钟）
python tests/run_all.py --tier L2     # 全量：+ P2/P3/骑手/布尔容错/UI 遍历/截图/多实例（约 25-30 分钟）
```

常用选项：

```bash
python tests/run_all.py --tier L0 --skip-ui            # 无 Edge/playwright 环境
python tests/run_all.py --tier L1 --only api_e2e,scenario_business   # 只跑指定套件
python tests/run_all.py --tier L1 --seed               # 先重置演示数据（seed.bat auto）
python tests/run_all.py --tier L1 --start-backend      # 自管后端：按 ORDER_THROTTLE_SECONDS 拉起/回收
python tests/run_all.py --tier L1 --save-baseline      # 结果存入 docs/test-report/baseline/
python tests/run_all.py --tier L1 --notify             # 失败时投递告警到通知中心
```

结果落在 `docs/test-report/runs/<时间戳>-<层级>/`：每个套件一份 `.log` +
一份 `summary.json`（断言数、退出码、耗时、结论）。总退出码 0=通过、1=有失败、
2=环境/用法错误。

Windows 计划任务（每日 02:00 跑 L1 并通知）：

```bat
schtasks /create /tn "FreshRegression-L1" /tr "D:\biyesheji\fresh-ecommerce\tests\run_all.bat L1 --notify --save-baseline" /sc daily /st 02:00
```

## 三、基线对比（防劣化门禁）

```bash
python tests/compare_baseline.py                 # 自动对比 baseline/ 最近两份
python tests/compare_baseline.py old.json new.json
```

输出「新增失败 / 新增通过 / 断言数变化」；检出劣化（PASS→FAIL、失败数上升、
通过数下降）时退出码为 1，可直接挂到 CI 门禁。CI 触发见
`.github/workflows/regression.yml`（push→L0、每日→L1、打 tag→L2）。

## 四、回归失败通知

`run_all.py --notify` 在汇总失败时调用 `tests/notify.py`，把「层级 / 失败套件 /
失败断言 / 报告目录」组装成告警事件，POST 到后端内部告警入口
（`POST /api/internal/alerts/dispatch`），由 `AlertDispatcher` 按
`alert.channels` 白名单扇出到站内信 / 邮件（短信资质就绪后同一事件模型自动扩展）。
入口用共享密钥 `X-Alert-Token` 防护，对应配置 `alert.internal-token`：

```bash
ALERT_INTERNAL_TOKEN=<与后端一致> python tests/notify.py --summary <summary.json>
ALERT_INTERNAL_TOKEN=<与后端一致> python tests/notify.py --tier L1 --suite api_e2e --detail "手工描述"
```

## 五、接口端到端回归（单独跑，需先启动后端）

```bash
# 1) 启动后端（演示数据会自动初始化）
cd backend && mvn spring-boot:run    # 默认 8081

# 2) 另开终端跑回归
python tests/api_e2e.py
```

自定义目标与环境：

```bash
BASE=http://localhost:8081 API_PREFIX=/api python tests/api_e2e.py
# 校验落库用的 mysql 命令（不装 mysql 客户端时会自动跳过 DB 断言）
MYSQL="mysql -uroot -p123456 fresh_ecommerce" python tests/api_e2e.py
```

覆盖范围：

| 分组 | 覆盖内容 |
|---|---|
| 认证与角色 | 消费者 / 商家 / 管理员登录、错误密码拒绝 |
| 公开浏览 | 分类树、商品分页（校验 `total`）、商品详情、热销榜（走缓存）、秒杀、预售 |
| 智能推荐 | 匿名「猜你喜欢」、推荐理由、相似推荐排除自身、登录用户个性化 |
| 角色鉴权 | `@RequireRole` 越权拦截（商家→管理端、管理员→商家端、消费者→预警） |
| 参数校验 | 下单缺地址、数量 < 1、商品名空、非法售价、非法新鲜度、脏数据检查 |
| 主链路 | 加购物车 → 下单 → 创建支付单 → 确认支付 → 商家发货（含落库断言） |
| 商家端 | 经营概览、销售趋势、销量预测、智能定价建议、评价列表与回复 |
| 管理端 | 用户分页、商家分页、库存预警、禁止禁用管理员自己 |

脚本会在结束时清理自己产生的购物车条目，并把测试用回复清空（尽量不污染演示数据）。

## 六、常见问题

| 现象 | 原因与解决 |
|---|---|
| `mvn test` 报 `FileNotFoundException: ..._remote.repositories (拒绝访问)` | Maven 需要改写本地仓库里的来源跟踪文件，而该文件被占用/无写权限。用一个**全新的本地仓库**即可绕开：`mvn -Dmaven.repo.local=D:/m2tmp test` |
| `npm install` 卡住或 `FetchError ... npm-cache/_cacache` 报 EPERM | ①国内网络建议走镜像：`--registry=https://registry.npmmirror.com`；②缓存目录无写权限时指定新缓存：`--cache D:/npmcache` |
| `npm install` 报 `ERESOLVE` | peer 依赖解析冲突，加 `--legacy-peer-deps` |
| 接口回归大量 500 /「系统繁忙」 | 十有八九是**漏了 `/api` 前缀**：前端 `request.js` 会自动补 `/api`，脚本直连时必须自己带上 |

## 七、CI

`ci.yml`（push/PR）与 `regression.yml`（分层回归）两个工作流：

- `.github/workflows/ci.yml`：后端 `mvn -B test`（编译 + 算法单测）、前端构建 + ESLint；
- `.github/workflows/regression.yml`：push/PR→L0、每日 02:00→L1、打 `v*` tag→L2，
  自动准备 MySQL、构建后端、启动、灌种子、跑回归、基线对比、归档报告。

接口回归（`api_e2e.py` 等）需要真实数据库，`ci.yml` 默认不跑；`regression.yml`
自带 MySQL service。本地单独跑接口回归见第五节。
