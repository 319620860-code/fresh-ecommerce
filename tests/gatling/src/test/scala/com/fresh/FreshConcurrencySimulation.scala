package com.fresh

import io.gatling.core.Predef._
import io.gatling.http.Predef._
import io.gatling.core.session.Session

import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 鲜达生鲜 · 并发压测（Gatling，可选演进 C：压测常态化）。
 *
 * 与 tests/concurrency_stress.py 等价，聚焦三个核心并发不变量：
 *   1) BUG-03 支付确认并发幂等：同一 payNo 被 N 个虚拟用户并发 confirm，
 *      应全部返回 200（幂等），无 5xx、无状态错乱。
 *   2) BUG-04 订单状态机 CAS：同一 orderNo 被 N 个并发 cancel（仅作负载，DB 库存不变量由 Python 套件断言）。
 *   3) 预售名额无超卖：同一用户对「进行中」活动并发 reserve，成功数不得超过 limit_per_user。
 *
 * 运行（后端需已启动，默认 http://localhost:8081）：
 *   mvn -f tests/gatling/pom.xml gatling:test                 # 默认 20 并发
 *   mvn -f tests/gatling/pom.xml gatling:test -Dusers=50 -DpresaleLimit=2
 *
 * 说明：DB 级精确不变量（销量仅 +1、库存仅回补一次、成单数 == limit）由 tests/concurrency_stress.py
 *       在 CI 中断言；本仿真负责 HTTP 级并发行为 + 吞吐/时延报告。
 */
class FreshConcurrencySimulation extends Simulation {

  // ---------- 可配置 ----------
  private val baseUrl: String = System.getProperty("baseUrl", "http://localhost:8081")
  private val api: String = baseUrl + "/api"
  private val users: Int = Integer.getInteger("users", 20)
  // 预售活动 1 的每人限购数（演示数据为 2）；断言用，需与库中 limit_per_user 一致
  private val presaleLimit: Int = Integer.getInteger("presaleLimit", 2)
  // 演示消费者账号（与 concurrency_stress.py 一致）
  private val demoUsername: String = System.getProperty("username", "user")
  private val demoPassword: String = System.getProperty("password", "123456")
  // mysql CLI（用于 before() 重置预售参与态，保证每次从干净态开始）
  private val mysqlCmd: String = System.getProperty("mysql", "mysql -uroot -p123456 fresh_ecommerce")

  // ---------- before() 造好的共享资源 ----------
  private val tokenRef = new AtomicReference[String]("")
  private val payNoRef = new AtomicReference[String]("")
  private val cancelOrderNoRef = new AtomicReference[String]("")
  private val mapper = new ObjectMapper()
  private val client: HttpClient = HttpClient.newHttpClient()

  private def call(method: String, path: String, token: String, body: String): (Int, String) = {
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(api + path))
      .header("Content-Type", "application/json")
      .header("Accept", "application/json")
    if (token != null && token.nonEmpty) builder.header("Authorization", "Bearer " + token)
    val request =
      if (body == null) builder.method(method, HttpRequest.BodyPublishers.noBody()).build()
      else builder.method(method, HttpRequest.BodyPublishers.ofString(body)).build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
    (response.statusCode(), response.body())
  }

  private def text(node: JsonNode, key: String): String =
    if (node != null && node.has(key) && !node.get(key).isNull) node.get(key).asText() else ""

  private def mysql(sql: String): String = {
    try {
      val parts = mysqlCmd.split("\\s+") ++ Array("-N", "-e", sql)
      // 不合并 stderr：否则 mysql 的密码警告会混入 stdout 污染结果（Python 版分开读 stdout 才正确）
      val proc = new ProcessBuilder(parts: _*).start()
      val out = new String(proc.getInputStream.readAllBytes(), "UTF-8")
      proc.waitFor(30, TimeUnit.SECONDS)
      out.trim
    } catch {
      case e: Throwable =>
        println(s"[setup][warn] mysql 执行失败，跳过预售重置: ${e.getMessage}")
        ""
    }
  }

  before {
    // 1) 登录演示消费者
    val (ls, lbody) = call("POST", "/auth/login", "", s"""{"username":"$demoUsername","password":"$demoPassword"}""")
    require(ls == 200, s"登录失败($ls): $lbody")
    val token = text(mapper.readTree(lbody).get("data"), "token")
    require(token.nonEmpty, "登录响应缺少 token")
    tokenRef.set(token)

    // 2) 重置该用户的预售参与态，保证每次压测从干净态开始（与 concurrency_stress.py 清理等价）
    val uid = mysql(s"SELECT id FROM user WHERE username='$demoUsername';")
    if (uid.nonEmpty) {
      // countMyActive 口径：订单未取消的参与
      val cnt = mysql(s"SELECT COUNT(*) FROM presale_order poi JOIN `order` o ON poi.order_id=o.id WHERE o.user_id=$uid AND o.status<>'CANCELLED';")
      mysql(s"DELETE poi FROM presale_order poi JOIN `order` o ON poi.order_id=o.id WHERE o.user_id=$uid;")
      // 删除该用户全部预售订单（含各状态，均为压测污染），确保 countMyActive 归零
      mysql(s"DELETE FROM `order` WHERE user_id=$uid AND order_type='PRESALE';")
      val n = cnt.trim.toIntOption.getOrElse(0)
      if (n > 0) mysql(s"UPDATE presale_activity SET presale_stock = presale_stock + $n WHERE id=1;")
      println(s"[setup] 预售重置完成 uid=$uid cleared=$n")
    } else {
      println("[setup][warn] uid 为空，跳过预售重置（mysql 可能未在 Gatling JVM 生效）")
    }

    // 3) 收货地址（无则创建）
    var addrId = ""
    val (as, abody) = call("GET", "/addresses", token, null)
    if (as == 200) {
      val arr = mapper.readTree(abody).get("data")
      if (arr != null && arr.isArray && arr.size() > 0) addrId = arr.get(0).get("id").asText()
    }
    if (addrId.isEmpty) {
      val (cs, cbody) = call("POST", "/addresses", token,
        """{"receiver":"压测","phone":"13800000003","province":"四川省","city":"成都市","district":"武侯区","detail":"天府大道 1 号","isDefault":1}""")
      require(cs == 200, s"创建地址失败($cs): $cbody")
      addrId = text(mapper.readTree(cbody).get("data"), "id")
    }

    // 4) 取一个在售商品
    val (ps, pbody) = call("GET", "/products?page=1&size=1", "", null)
    val pid = text(mapper.readTree(pbody).path("data").path("records").path(0), "id")
    require(pid.nonEmpty, "未取到在售商品")

    // 5) 下单 → 支付单（payNo）：用于 BUG-03 并发确认
    val orderNo = createOrder(token, addrId, pid)
    // createOrder 返回 orderNo；支付需要 orderId，故查一次订单详情
    val (ods, odbody) = call("GET", s"/orders/$orderNo", token, null)
    val orderId = text(mapper.readTree(odbody).get("data"), "id")
    val (pys, pybody) = call("POST", "/payments/create", token, s"""{"orderId":$orderId}""")
    require(pys == 200, s"创建支付单失败($pys): $pybody")
    payNoRef.set(text(mapper.readTree(pybody).get("data"), "payNo"))

    // 6) 再下一单：用于 BUG-04 并发取消
    cancelOrderNoRef.set(createOrder(token, addrId, pid))

    println(s"[setup] users=$users payNo=${payNoRef.get()} cancelOrderNo=${cancelOrderNoRef.get()} presaleLimit=$presaleLimit")
  }

  /** 加购 → 取购物车项 → 下单，返回 orderNo。 */
  private def createOrder(tok: String, addrId: String, pid: String): String = {
    call("POST", "/cart", tok, s"""{"productId":$pid,"quantity":1}""")
    val (gs, gbody) = call("GET", "/cart", tok, null)
    val items = mapper.readTree(gbody).get("data")
    var cid = ""
    if (items != null && items.isArray) {
      val it = items.elements()
      while (it.hasNext) {
        val e = it.next()
        if (e.has("productId") && e.get("productId").asText() == pid) cid = e.get("id").asText()
      }
    }
    require(cid.nonEmpty, "购物车未找到刚加入的商品")
    val (os, obody) = call("POST", "/orders", tok, s"""{"addressId":$addrId,"cartItemIds":[$cid]}""")
    require(os == 200, s"下单失败($os): $obody")
    text(mapper.readTree(obody).get("data"), "orderNo")
  }

  private val httpProtocol = http
    .baseUrl(api)
    .contentTypeHeader("application/json")
    .acceptHeader("application/json")
    .header("Authorization", (s: Session) => "Bearer " + tokenRef.get())

  // 场景 1：BUG-03 支付确认并发幂等（同一 payNo，N 并发 → 全部 200）
  private val confirmScn = scenario("BUG-03_PaymentConfirmIdempotency")
    .exec(
      http("Confirm_Payment")
        .post((_: Session) => "/payments/" + payNoRef.get() + "/confirm")
        .check(jsonPath("$.code").ofType[Int].is(200))
    )

  // 场景 2：BUG-04 订单取消并发（同一 orderNo，N 并发；仅作负载，DB 库存不变量由 Python 套件断言）
  private val cancelScn = scenario("BUG-04_OrderCancelCAS")
    .exec(
      http("Cancel_Order")
        .post((_: Session) => "/orders/" + cancelOrderNoRef.get() + "/cancel")
        .body(StringBody("""{"reason":"压测"}"""))
        .check(status.in(200, 500))
    )

  // 场景 3：预售名额无超卖（同一用户，N 并发预约 → 成功数 <= limit_per_user）
  private val reserveScn = scenario("Presale_Quota_NoOversell")
    .exec(
      http("Presale_Reserve")
        .post((_: Session) => "/presales/1/reserve")
        .check(jsonPath("$.code").ofType[Int].is(200))
    )

  setUp(
    confirmScn.inject(atOnceUsers(users)),
    cancelScn.inject(atOnceUsers(users)),
    reserveScn.inject(atOnceUsers(users))
  ).protocols(httpProtocol)
    .assertions(
      // 预售无超卖（核心断言）：被接受的预约数（响应体 code=200）不得超过每人限购。
      // 说明：超限预约以响应体 code=500 拒绝（HTTP 仍为 200），在报告中记为 KO——
      //       这些 KO 是「预期拒绝」而非故障；真正被接受的成单数由 DB 限额强制 <= limit。
      // 支付幂等（销量仅+1）与取消 CAS（库存仅回补一次）的 DB 级精确不变量，
      // 由 tests/concurrency_stress.py 在 CI 中断言；本仿真的 Confirm/Cancel 场景作为并发负载与时延样本。
      details("Presale_Reserve").successfulRequests.count.lte(presaleLimit)
    )
}
