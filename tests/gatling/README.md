# 鲜达生鲜 · Gatling 并发压测（可选演进 C）
> 本文已并入阶段文档《04-测试与质量保证》（docs/04-测试与质量保证.md）；过程文档写作请以该篇为新入口，本文保留原始明细存底。

用业界标准压测工具 **Gatling** 固化 BUG-03/04 与秒杀/预售名额修复，作为 `tests/concurrency_stress.py` 的
「工程化 / 报告化」补充：产出吞吐、时延分位数（P50/P95/P99）与 HTML 报告，适合放进毕设答辩与上线前评估。

> 分工：**DB 级精确不变量**（销量仅 +1、库存仅回补一次、成单数 == limit）由 `tests/concurrency_stress.py`
> 在 CI 中断言；本仿真负责 **HTTP 级并发行为 + 无超卖严格断言 + 时延报告**。

## 场景

| 场景 | 端点 | 并发 | 断言 |
|------|------|------|------|
| BUG-03 支付确认幂等 | `POST /api/payments/{payNo}/confirm` | N 并发同一支付单 | 报告 OK/KO（DB 销量不变量见 Python 套件） |
| BUG-04 订单取消 CAS | `POST /api/orders/{orderNo}/cancel` | N 并发同一订单 | 仅作负载与时延样本 |
| 预售名额无超卖 | `POST /api/presales/1/reserve` | N 并发同一用户 | **严格**：被接受预约数 ≤ `limit_per_user` |

`before()` 会：登录演示账号 → 用 `mysql` CLI 重置该用户预售参与态（保证每次从干净态开始）→ 造一条待支付单与一条待取消单。

## 前置条件

- 后端已启动（默认 `http://localhost:8081`），数据库已初始化演示数据。
- `mysql` 客户端在 PATH 且可直连（默认 `mysql -uroot -p123456 fresh_ecommerce`）。
- JDK（本模块在 JDK 21/25 验证通过；pom 已加 `--add-opens` 兼容较新 JDK）。

## 运行

```bash
# 默认 20 并发
mvn -f tests/gatling/pom.xml gatling:test

# 指定并发数与预售限额（presaleLimit 需与库中 limit_per_user 一致，演示数据为 2）
mvn -f tests/gatling/pom.xml gatling:test -Dusers=50 -DpresaleLimit=2

# 其它可覆盖参数：-DbaseUrl=... -Dusername=user -Dpassword=123456 -Dmysql="mysql -uroot -pxxx fresh_ecommerce"
```

运行成功（BUILD SUCCESS）即表示「预售无超卖」断言通过。HTML 报告生成于：
`tests/gatling/target/gatling/freshconcurrencysimulation-<时间戳>/index.html`

## 实现要点 / 踩坑记录

- **Scala 需显式编译**：`gatling-maven-plugin` 的 test-compile 只跑 Java 编译器（对 `.scala` 报 No sources），
  必须显式引入 `scala-maven-plugin`（`testCompile`，sourceDir=`src/test/scala`）把仿真编译进 `target/test-classes`，
  否则分叉运行报 `ClassNotFoundException`。
- **MySQL 反引号**：Scala 普通字符串里反引号无需转义，写 `` `order` `` 而非 `` \`order\` ``。
- **不要合并 stderr**：`ProcessBuilder` 若 `redirectErrorStream(true)`，mysql 的密码警告会混进 stdout，
  污染 `SELECT id ...` 的结果（uid 变成带警告行的垃圾串，后续 SQL 静默失败）。只读 `getInputStream`（stdout）。
- **成功判定看响应体 `code`**：业务错误（如超限）HTTP 仍返回 200，仅响应体 `code=500`；故用
  `jsonPath("$.code").ofType[Int].is(200)` 判定，而非 `status.is(200)`。超限预约在报告中记为 KO，属「预期拒绝」。
- **JDK 21+ 无法被 inline Mockito 增强具体类**：本仿真不 mock 具体类，`before()` 用 `java.net.http.HttpClient`
  直连造数据，规避该限制。
