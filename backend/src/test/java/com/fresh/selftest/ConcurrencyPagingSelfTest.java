package com.fresh.selftest;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fresh.config.DataInitializer;
import com.fresh.config.DemoDataInitializer;
import com.fresh.dto.AfterSaleApplyForm;
import com.fresh.dto.RefundLine;
import com.fresh.service.AfterSaleService;
import com.fresh.service.OrderService;
import com.fresh.service.PurchaseService;
import com.fresh.service.impl.RefundService;
import com.fresh.task.ExpiryWriteOffTask;
import com.fresh.task.RefundAuditTimeoutTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 MySQL 联调自测（独立库 fresh_ecommerce_selftest，跑完即删）。
 *
 * <p>覆盖单元测试覆盖不到的四条并发/分页行为：
 * 1) 到期报废 CAS 与账实一致；2) 采购退货并发不超退；
 * 3) 售后赔付与退款双通道不重复出金；4) 退款审核超时游标翻页不饥饿。</p>
 *
 * <p>全部断言基于真实 SQL 落库结果，不修改任何业务代码。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/fresh_ecommerce_selftest?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true",
        "spring.datasource.username=root",
        "spring.datasource.password=123456",
        "spring.datasource.hikari.maximum-pool-size=20",
        "jwt.secret=selftest-secret-0123456789abcdefghijklmn",
        "logging.file.name=target/selftest-it.log",
        "logging.level.com.fresh=INFO",
        "alert.enabled=false",
        "alert.channels=inbox",
        "iot.mqtt.enabled=false",
        "payment.mq.enabled=false",
        "scheduled.lock.enabled=false",
        "stock.expiry-writeoff-interval-ms=3600000",
        "stock-alert.scan-interval-ms=3600000",
        "order.timeout.scan-interval-ms=3600000",
        "refund.audit.scan-interval-ms=3600000",
        "refund.audit.batch-size=50",
        "refund.audit.remind-hours=24",
        "refund.audit.auto-approve-hours=48",
        "aftersale.fast.max-amount=50",
        "aftersale.fast.max-count-7d=3",
        "aftersale.fast.max-total-7d=200"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConcurrencyPagingSelfTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ExpiryWriteOffTask expiryWriteOffTask;

    @Autowired
    private PurchaseService purchaseService;

    @Autowired
    private AfterSaleService afterSaleService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private RefundService refundService;

    @Autowired
    private RefundAuditTimeoutTask refundAuditTimeoutTask;

    /** 屏蔽启动灌数：自测库只应有本测试构造的数据 */
    @MockitoBean
    private DataInitializer dataInitializer;
    @MockitoBean
    private DemoDataInitializer demoDataInitializer;

    private static final LocalDateTime NOW = LocalDateTime.now();
    private java.io.PrintStream report;

    /** 同时输出到控制台与 UTF-8 报告文件，避免 Windows 控制台编码导致数据不可读 */
    private void p(String fmt, Object... args) {
        String s = String.format(fmt, args);
        System.out.print(s);
        if (report != null) {
            report.print(s);
            report.flush();
        }
    }

    @BeforeAll
    void cleanSlate() throws Exception {
        report = new java.io.PrintStream(new java.io.FileOutputStream("target/selftest-report.txt"),
                true, java.nio.charset.StandardCharsets.UTF_8);
        for (String t : new String[]{"order_item", "order_refund_item", "order_refund", "payment",
                "aftersale_ticket", "stock_log", "product_batch", "purchase_order", "order",
                "product", "merchant", "user"}) {
            jdbc.update("DELETE FROM `" + t + "`");
        }
        p("[SELFTEST] 自测库已清空，开始真实库联调%n");
    }

    // ==================================================================================
    // 1. 到期报废 CAS 与账实一致
    // ==================================================================================
    @Test
    @Order(1)
    @DisplayName("1) 到期报废批次 CAS：并发扣减下账实一致，CAS 不中当轮跳过")
    void t1_expiryWriteOff_casAndConsistency() throws Exception {
        // ---------- 场景 1a：制造确定性 CAS 不中（先锁住批次行，再让任务读到旧值） ----------
        long p = 9001L, a = 9101L, b = 9102L;
        insertProduct(p, 1L, "自测-到期报废-A", "10.00", 200, null, null);
        insertBatch(a, 1L, p, "SELFTEST-A", 100, 100, 1, LocalDateTime.now().minusDays(3));
        insertBatch(b, 1L, p, "SELFTEST-B", 100, 100, 1, LocalDateTime.now().plusDays(30));

        AtomicInteger taskWritten = new AtomicInteger(-1);
        AtomicReference<Throwable> taskError = new AtomicReference<>();

        Connection hold = dataSource.getConnection();
        hold.setAutoCommit(false);
        try {
            // 模拟「并发下单从 A 扣 60」：未提交，行锁已被本连接持有
            exec(hold, "UPDATE product_batch SET available_qty = available_qty - 60 WHERE id = ? AND available_qty >= 60", a);
            exec(hold, "UPDATE product SET stock = stock - 60 WHERE id = ? AND stock >= 60", p);

            Thread t = new Thread(() -> {
                try {
                    taskWritten.set(expiryWriteOffTask.autoWriteOff());
                } catch (Throwable e) {
                    taskError.set(e);
                }
            }, "expiry-task-1a");
            t.start();

            // 等任务完成「读快照 → 尝试 CAS」，此时其 UPDATE 阻塞在行锁上
            Thread.sleep(600);
            Integer lockWait = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'", Integer.class);

            hold.commit();          // 此刻 CAS 条件变为 available_qty=40，与快照 100 不等 → 0 行
            hold.close();
            t.join(30_000);

            assertTrue(t.isAlive() == false, "报废任务未在 30s 内结束");
            assertTrue(taskError.get() == null, "报废任务异常: " + taskError.get());

            Map<String, Object> batchA = jdbc.queryForMap("SELECT available_qty, status FROM product_batch WHERE id = ?", a);
            int availA = ((Number) batchA.get("available_qty")).intValue();
            String statusA = String.valueOf(batchA.get("status"));
            int stock = jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, p);
            int batchSum = jdbc.queryForObject("SELECT COALESCE(SUM(available_qty),0) FROM product_batch WHERE product_id = ?", Integer.class, p);
            int expireLogs = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM stock_log WHERE product_id = ? AND biz_type = 'EXPIRE'", Integer.class, p);

            p("[T1-1a] 等待行锁的会话=%d, 报废任务返回=%d, 批次A可用=%d(状态=%s), 商品库存=%d, 批次合计=%d, EXPIRE流水=%d%n",
                    lockWait == null ? -1 : lockWait, taskWritten.get(), availA, statusA, stock, batchSum, expireLogs);

            assertEquals(0, taskWritten.get(), "CAS 不中时本轮应跳过，不产生报废");
            assertEquals(40, availA, "批次 A 应保留并发扣减后的 40");
            assertEquals(140, stock, "商品库存应为 140（200-60）");
            assertEquals(stock, batchSum, "账实必须一致：商品库存 == 批次可用量之和");
            assertEquals(0, expireLogs, "CAS 不中不应写 EXPIRE 流水");
            assertEquals("1", statusA, "CAS 不中不应把批次置为已报废");
            assertTrue(lockWait != null && lockWait > 0, "未观察到任务阻塞在行锁上（并发未真正发生）");
        } finally {
            if (!hold.isClosed()) {
                hold.rollback();
                hold.close();
            }
        }

        // ---------- 场景 1b：真并行「报废 vs 出库」10 轮，每轮校验账实 ----------
        int rounds = 10, inconsistent = 0, negative = 0, casSkipped = 0;
        for (int i = 0; i < rounds; i++) {
            long pid = 9200L + i, bidA = 9300L + i, bidB = 9400L + i;
            jdbc.update("DELETE FROM product_batch WHERE product_id = ?", pid);
            jdbc.update("DELETE FROM stock_log WHERE product_id = ?", pid);
            jdbc.update("DELETE FROM product WHERE id = ?", pid);

            insertProduct(pid, 1L, "自测-到期报废-并发" + i, "10.00", 200, null, null);
            insertBatch(bidA, 1L, pid, "SELFTEST-C-A" + i, 100, 100, 1, LocalDateTime.now().minusDays(3));
            insertBatch(bidB, 1L, pid, "SELFTEST-C-B" + i, 100, 100, 1, LocalDateTime.now().plusDays(30));

            CountDownLatch start = new CountDownLatch(1);
            AtomicReference<String> deductResult = new AtomicReference<>("N/A");
            AtomicInteger written = new AtomicInteger(-1);

            Thread tt = new Thread(() -> {
                try {
                    start.await();
                    written.set(expiryWriteOffTask.autoWriteOff());
                } catch (Exception ignored) {
                }
            }, "expiry-task-1b-" + i);
            Thread dt = new Thread(() -> {
                try {
                    start.await();
                    deductOrderLike(bidA, pid, 60, deductResult);
                } catch (Exception e) {
                    deductResult.set("ERR:" + e.getMessage());
                }
            }, "deduct-1b-" + i);

            tt.start();
            dt.start();
            start.countDown();
            tt.join(30_000);
            dt.join(30_000);

            int s = jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, pid);
            int sum = jdbc.queryForObject("SELECT COALESCE(SUM(available_qty),0) FROM product_batch WHERE product_id = ?", Integer.class, pid);
            int neg = jdbc.queryForObject("SELECT COUNT(*) FROM product_batch WHERE product_id = ? AND available_qty < 0", Integer.class, pid);
            boolean equal = s == sum && s >= 0 && neg == 0;
            if (!equal) inconsistent++;
            if (s < 0 || neg > 0) negative++;
            if (written.get() == 0) casSkipped++;
            p("[T1-1b#%d] 任务报废数=%d, 出库=%s, 商品库存=%d, 批次合计=%d, 负值批次=%d, 账实一致=%s%n",
                    i, written.get(), deductResult.get(), s, sum, neg, equal);
        }
        p("[T1-1b] 结论：%d 轮中账实不一致 %d 轮，出现负数 %d 轮，CAS 跳过 %d 轮%n",
                rounds, inconsistent, negative, casSkipped);

        assertEquals(0, inconsistent, "并发下出现账实不一致");
        assertEquals(0, negative, "并发下出现负数库存");
    }

    /** 与订单出库同口径的两条 SQL（扣批次 + 扣商品库存），同一事务提交 */
    private void deductOrderLike(long batchId, long productId, int qty, AtomicReference<String> result) throws Exception {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int b = exec(c, "UPDATE product_batch SET available_qty = available_qty - ? WHERE id = ? AND available_qty >= ?",
                        qty, batchId, qty);
                if (b == 0) {
                    c.rollback();
                    result.set("批次不足，出库失败");
                    return;
                }
                int pr = exec(c, "UPDATE product SET stock = stock - ? WHERE id = ? AND stock >= ?", qty, productId, qty);
                if (pr == 0) {
                    c.rollback();
                    result.set("商品库存不足，出库失败");
                    return;
                }
                c.commit();
                result.set("成功扣减 " + qty);
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        }
    }

    // ==================================================================================
    // 2. 采购退货不并发超退
    // ==================================================================================
    @Test
    @Order(2)
    @DisplayName("2) 采购退货：两线程同时各退 100，仅一笔成功且库存只扣一次")
    void t2_purchaseReturn_noOverReturn() throws Exception {
        long userId = 9002L, merchantId = 9202L, productId = 9002L, poId = 9302L;
        insertUser(userId, "selftest-merchant-2", "MERCHANT");
        insertMerchant(merchantId, userId, "自测店铺-2");
        insertProduct(productId, merchantId, "自测-采购商品", "10.00", 200, null, null);

        jdbc.update("INSERT INTO purchase_order(id, purchase_no, merchant_id, product_id, quantity, returned_qty, unit_price, status, created_at, stocked_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?)",
                poId, "SELFTEST-PO-2", merchantId, productId, 100, 0, new BigDecimal("10.00"), "STOCKED", NOW, NOW);

        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        List<String> messages = new ArrayList<>();

        Runnable task = () -> {
            try {
                start.await();
                purchaseService.returnPurchase(userId, poId, 100, "并发退货自测");
                success.incrementAndGet();
            } catch (Exception e) {
                rejected.incrementAndGet();
                synchronized (messages) {
                    messages.add(e.getMessage());
                }
            }
        };
        Thread t1 = new Thread(task, "ret-1");
        Thread t2 = new Thread(task, "ret-2");
        t1.start();
        t2.start();
        start.countDown();
        t1.join(30_000);
        t2.join(30_000);

        int returnedQty = jdbc.queryForObject("SELECT returned_qty FROM purchase_order WHERE id = ?", Integer.class, poId);
        int stock = jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, productId);
        int logCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_log WHERE biz_no = 'SELFTEST-PO-2' AND biz_type = 'PURCHASE_RETURN'", Integer.class);
        int logSum = jdbc.queryForObject(
                "SELECT COALESCE(SUM(change_qty),0) FROM stock_log WHERE biz_no = 'SELFTEST-PO-2' AND biz_type = 'PURCHASE_RETURN'", Integer.class);

        p("[T2] 成功=%d, 被拒=%d, 拒绝原因=%s, returned_qty=%d, 商品库存=%d, 退货流水条数=%d, 流水合计=%d%n",
                success.get(), rejected.get(), messages, returnedQty, stock, logCount, logSum);

        assertEquals(1, success.get(), "并发退货只应成功一笔");
        assertEquals(1, rejected.get(), "另一笔必须被拒");
        assertEquals(100, returnedQty, "returned_qty 不得超过采购量 100");
        assertEquals(100, stock, "库存只能被扣一次（200-100）");
        assertEquals(1, logCount, "只应有一条采购退货流水");
        assertEquals(-100, logSum, "流水合计应为 -100");
    }

    // ==================================================================================
    // 3. 售后与退款双通道不重复出金
    // ==================================================================================
    @Test
    @Order(3)
    @DisplayName("3) 售后赔付 + 退款双通道：第二笔被拒或被压到行剩余货值")
    void t3_afterSaleAndRefund_noDoublePayout() {
        long userId = 9003L, merchantId = 9203L;
        insertUser(userId, "selftest-user-3", "USER");
        insertMerchant(merchantId, userId, "自测店铺-3");

        // ---------- 3a：售后极速赔 ¥50 自动同意 → 再对同一行申请退款 ----------
        long pA = 9003L, pB = 9004L, orderA = 9403L, itemA = 9501L, itemB = 9502L, payA = 9601L;
        insertProduct(pA, merchantId, "自测-售后A", "50.00", 100, null, null);
        insertProduct(pB, merchantId, "自测-售后B", "50.00", 100, null, null);
        insertOrder(orderA, "SELFTEST-3A", userId, merchantId, "DELIVERED", new BigDecimal("100.00"), new BigDecimal("100.00"));
        insertOrderItem(itemA, orderA, pA, "自测-售后A", "50.00", 1);
        insertOrderItem(itemB, orderA, pB, "自测-售后B", "50.00", 1);
        insertPayment(payA, "SELFTEST-PAY-3A", orderA, userId, "MOCK", new BigDecimal("100.00"), "SUCCESS", BigDecimal.ZERO);

        AfterSaleApplyForm form = new AfterSaleApplyForm();
        form.setOrderNo("SELFTEST-3A");
        form.setOrderItemId(itemA);
        form.setQuantity(1);
        form.setType("QUALITY");
        form.setReason("商品到货时已明显变质，开袋有异味，申请售后");
        form.setEvidenceUrls(List.of("/evidence/selftest-3a.png"));
        afterSaleService.apply(userId, form);

        Map<String, Object> ticket = jdbc.queryForMap(
                "SELECT ticket_no, status, apply_amount, refund_diff, auto_approved FROM aftersale_ticket WHERE order_id = ? ORDER BY id DESC LIMIT 1", orderA);
        String ticketStatus = String.valueOf(ticket.get("status"));
        BigDecimal ticketDiff = (BigDecimal) ticket.get("refund_diff");
        BigDecimal paidA = jdbc.queryForObject("SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id = ?", BigDecimal.class, orderA);

        // 第二笔：对 A 行再申请退款
        String secondResult;
        BigDecimal appliedAmount = BigDecimal.ZERO;
        try {
            RefundLine line = new RefundLine();
            line.setOrderItemId(itemA);
            line.setQuantity(1);
            refundService.applyRefund(userId, "SELFTEST-3A", "售后赔完再走退款通道", List.of(line), null);
            secondResult = "成功受理";
            appliedAmount = jdbc.queryForObject("SELECT refund_amount FROM `order` WHERE id = ?", BigDecimal.class, orderA);
        } catch (Exception e) {
            secondResult = "拒绝: " + e.getMessage();
            BigDecimal ra = jdbc.queryForObject("SELECT refund_amount FROM `order` WHERE id = ?", BigDecimal.class, orderA);
            appliedAmount = ra == null ? BigDecimal.ZERO : ra;
        }
        BigDecimal totalOut3a = paidA == null ? BigDecimal.ZERO : paidA;
        p("[T3-3a] 工单状态=%s(自动=%s), 工单实赔=%s, 支付单已退=%s, 第二笔=%s, 订单受理退款额=%s, 累计出金=%s%n",
                ticketStatus, ticket.get("auto_approved"), ticketDiff, paidA, secondResult, appliedAmount, totalOut3a);

        assertEquals("REFUNDED", ticketStatus, "售后极速赔应自动同意并完成退款");
        assertEquals(0, new BigDecimal("50.00").compareTo(ticketDiff), "售后实际赔付应为 ¥50");
        assertTrue(secondResult.startsWith("拒绝") || appliedAmount.signum() == 0,
                "同一行在第一笔已赔满 ¥50 后，第二笔退款不得再出金");
        assertTrue(totalOut3a.compareTo(new BigDecimal("100.00")) <= 0, "累计出金不得超过实付 ¥100");

        // ---------- 3b：缺重补差（不占件数，只占金额）→ 再对同行走退款，应被压到剩余货值 ----------
        long pC = 9005L, pD = 9006L, orderB = 9404L, itemC = 9503L, itemD = 9504L, payB = 9602L;
        insertProduct(pC, merchantId, "自测-缺重C", "50.00", 100, 1000, BigDecimal.ZERO);
        insertProduct(pD, merchantId, "自测-缺重D", "50.00", 100, null, null);
        insertOrder(orderB, "SELFTEST-3B", userId, merchantId, "DELIVERED", new BigDecimal("100.00"), new BigDecimal("100.00"));
        insertOrderItem(itemC, orderB, pC, "自测-缺重C", "50.00", 1);
        insertOrderItem(itemD, orderB, pD, "自测-缺重D", "50.00", 1);
        insertPayment(payB, "SELFTEST-PAY-3B", orderB, userId, "MOCK", new BigDecimal("100.00"), "SUCCESS", BigDecimal.ZERO);

        AfterSaleApplyForm weightForm = new AfterSaleApplyForm();
        weightForm.setOrderNo("SELFTEST-3B");
        weightForm.setOrderItemId(itemC);
        weightForm.setQuantity(1);
        weightForm.setType("WEIGHT");
        weightForm.setReason("收到后电子秤复称仅 1g，标称 1000g，严重缺重");
        weightForm.setActualWeight(1);
        weightForm.setEvidenceUrls(List.of("/evidence/selftest-3b.png"));
        afterSaleService.apply(userId, weightForm);

        BigDecimal compA = jdbc.queryForObject(
                "SELECT COALESCE(SUM(refund_amount),0) FROM payment WHERE order_id = ?", BigDecimal.class, orderB);
        String secondB;
        BigDecimal appliedB = BigDecimal.ZERO;
        try {
            RefundLine line = new RefundLine();
            line.setOrderItemId(itemC);
            line.setQuantity(1);
            refundService.applyRefund(userId, "SELFTEST-3B", "补差后再走退款通道", List.of(line), null);
            secondB = "已受理";
            BigDecimal ra = jdbc.queryForObject("SELECT refund_amount FROM `order` WHERE id = ?", BigDecimal.class, orderB);
            appliedB = ra == null ? BigDecimal.ZERO : ra;
        } catch (Exception e) {
            secondB = "拒绝: " + e.getMessage();
        }
        BigDecimal totalOut3b = (compA == null ? BigDecimal.ZERO : compA).add(appliedB);
        p("[T3-3b] 补差已出金=%s, 第二笔=%s, 受理退款额=%s, 累计出金=%s, 行货值=50.00%n",
                compA, secondB, appliedB, totalOut3b);

        assertTrue(totalOut3b.compareTo(new BigDecimal("100.00")) <= 0, "缺重补差 + 退款不得重复出金超过实付");
        assertTrue(appliedB.compareTo(new BigDecimal("50.00")) <= 0, "第二笔退款不得超过 A 行货值");
        BigDecimal capExpected = new BigDecimal("50.00").subtract(compA == null ? BigDecimal.ZERO : compA);
        assertTrue(appliedB.compareTo(capExpected) <= 0,
                "第二笔退款必须被压到「行货值 - 已赔额」以内，实际=" + appliedB + " 上限=" + capExpected);
    }

    // ==================================================================================
    // 4. 退款审核超时游标翻页不饥饿
    // ==================================================================================
    @Test
    @Order(4)
    @DisplayName("4) 退款审核超时：脏单占住队首时，新申请退款仍能被后续轮次扫到")
    void t4_refundAuditCursorNoStarvation() throws Exception {
        Logger taskLogger = (Logger) LoggerFactory.getLogger(RefundAuditTimeoutTask.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        taskLogger.addAppender(appender);

        try {
            long userId = 9004L, merchantId = 9204L;
            jdbc.update("DELETE FROM payment WHERE order_id >= 10000 AND order_id < 20000");
            jdbc.update("DELETE FROM order_item WHERE order_id >= 10000 AND order_id < 20000");
            jdbc.update("DELETE FROM `order` WHERE id >= 10000 AND id < 20000");
            insertUser(userId, "selftest-user-4", "USER");
            insertMerchant(merchantId, userId, "自测店铺-4");

            LocalDateTime oldApply = LocalDateTime.now().minusHours(72);
            int dirty = 297;
            // 前 297 条：累计退款已达实付（payment.refund_amount = 实付）→ 必然失败
            for (int i = 1; i <= dirty; i++) {
                long oid = 10000L + i;
                String no = String.format("SELFTEST4-%03d", i);
                insertOrderRaw(oid, no, userId, merchantId, "PAID", new BigDecimal("100.00"), "APPLIED", oldApply, new BigDecimal("100.00"));
                jdbc.update("INSERT INTO payment(pay_no, order_id, user_id, channel, amount, status, refund_amount, created_at) "
                                + "VALUES(?,?,?,?,?,?,?,?)",
                        "SELFTEST4-PAY-" + i, oid, userId, "MOCK", new BigDecimal("100.00"), "REFUNDED", new BigDecimal("100.00"), NOW);
            }
            // 队尾 3 条：正常可退（payment 未退）
            for (int i = dirty + 1; i <= 300; i++) {
                long oid = 10000L + i;
                String no = String.format("SELFTEST4-%03d", i);
                long pid = 12000L + i;
                insertProduct(pid, merchantId, "自测-可退商品" + i, "100.00", 10, null, null);
                insertOrderRaw(oid, no, userId, merchantId, "PAID", new BigDecimal("100.00"), "APPLIED", oldApply, new BigDecimal("100.00"));
                insertOrderItem(20000L + i, oid, pid, "自测-可退商品" + i, "100.00", 1);
                insertPayment(13000L + i, "SELFTEST4-OKPAY-" + i, oid, userId, "MOCK", new BigDecimal("100.00"), "SUCCESS", BigDecimal.ZERO);
            }

            // 第 1 轮
            Map<String, Integer> r1 = refundAuditTimeoutTask.scan();
            boolean tail1 = refreshed(10000L + dirty + 1);
            // 首次扫完后，用户新申请一笔退款（id 最大，排在队尾之后）
            long newOrderId = 10401L;
            long newProductId = 12001L;
            insertProduct(newProductId, merchantId, "自测-新申请商品", "100.00", 10, null, null);
            insertOrderRaw(newOrderId, "SELFTEST4-NEW", userId, merchantId, "PAID", new BigDecimal("100.00"), "APPLIED", oldApply, new BigDecimal("100.00"));
            insertOrderItem(20401L, newOrderId, newProductId, "自测-新申请商品", "100.00", 1);
            insertPayment(13401L, "SELFTEST4-NEWPAY", newOrderId, userId, "MOCK", new BigDecimal("100.00"), "SUCCESS", BigDecimal.ZERO);

            int round = 1;
            boolean newReached = false;
            boolean tail3Reached = refreshed(10000L + dirty + 1);
            while (round < 6 && !(newReached && tail3Reached)) {
                refundAuditTimeoutTask.scan();
                round++;
                newReached = refreshed(newOrderId);
                tail3Reached = refreshed(10000L + dirty + 1);
                p("[T4] 第 %d 轮后：队尾可退单已处理=%s，新申请单已处理=%s%n", round, tail3Reached, newReached);
            }

            String newStatus = jdbc.queryForObject("SELECT refund_status FROM `order` WHERE id = ?", String.class, newOrderId);
            int dirtyStillApplied = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM `order` WHERE id > 10000 AND id <= 10300 AND refund_status = 'APPLIED'", Integer.class);
            int tailProcessed = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM `order` WHERE id IN (10298,10299,10300) AND refund_status <> 'APPLIED'", Integer.class);
            long scannedDirtyLogs = appender.list.stream()
                    .filter(e -> e.getFormattedMessage().contains("跳过该单")).count();
            boolean newLogged = appender.list.stream()
                    .anyMatch(e -> e.getFormattedMessage().contains("SELFTEST4-NEW"));

            p("[T4] 轮次=%d, 新申请单状态=%s, 队尾三单已处理=%d/3, 脏单仍 APPLIED=%d/297, 失败日志条数=%d, 新单出现在日志=%s, 首轮(scanned=%s)%n",
                    round, newStatus, tailProcessed, dirtyStillApplied, scannedDirtyLogs, newLogged, r1);

            assertTrue(round >= 2, "300 条超过单轮上限时应分多轮，否则翻页未被验证");
            assertTrue(newReached || newLogged, "新申请的退款单没有被后续轮次扫到（发生饥饿）");
            assertNotEquals("APPLIED", newStatus, "新申请单应被后续轮次处理，实际仍停在 APPLIED");
            assertEquals(297, dirtyStillApplied, "脏单应当全部保持 APPLIED（失败回滚）");
            assertEquals(3, tailProcessed, "队尾 3 条正常单应被处理");
        } finally {
            taskLogger.detachAppender(appender);
        }
    }

    private boolean refreshed(long orderId) {
        String st = jdbc.queryForObject("SELECT refund_status FROM `order` WHERE id = ?", String.class, orderId);
        return st != null && !"APPLIED".equals(st) && !"APPROVED".equals(st);
    }

    // ==================================================================================
    // fixtures
    // ==================================================================================
    private static int exec(Connection c, String sql, Object... args) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps.executeUpdate();
        }
    }

    private void insertUser(long id, String username, String role) {
        jdbc.update("INSERT INTO `user`(id, username, password, nickname, role, status, created_at, updated_at) VALUES(?,?,?,?,?,?,?,?)",
                id, username, "x", username, role, 1, NOW, NOW);
    }

    private void insertMerchant(long id, long userId, String shopName) {
        jdbc.update("INSERT INTO merchant(id, user_id, shop_name, audit_status, created_at, updated_at) VALUES(?,?,?,?,?,?)",
                id, userId, shopName, "APPROVED", NOW, NOW);
    }

    private void insertProduct(long id, long merchantId, String name, String price, int stock,
                               Integer specWeight, BigDecimal tol) {
        jdbc.update("INSERT INTO product(id, merchant_id, category_id, name, price, stock, sales, status, spec_weight, weight_tolerance, created_at, updated_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                id, merchantId, 1L, name, new BigDecimal(price), stock, 0, 1, specWeight, tol, NOW, NOW);
    }

    private void insertBatch(long id, long merchantId, long productId, String batchNo, int qty, int avail,
                             int status, LocalDateTime expiresAt) {
        jdbc.update("INSERT INTO product_batch(id, merchant_id, product_id, batch_no, quantity, available_qty, expires_at, status, created_at, updated_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?)",
                id, merchantId, productId, batchNo, qty, avail, expiresAt, String.valueOf(status), NOW, NOW);
    }

    private void insertOrder(long id, String orderNo, long userId, long merchantId, String status,
                             BigDecimal total, BigDecimal pay) {
        jdbc.update("INSERT INTO `order`(id, order_no, user_id, merchant_id, total_amount, pay_amount, status, "
                        + "receiver_name, receiver_phone, receiver_address, pay_time, receive_time, ship_time, created_at, updated_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, orderNo, userId, merchantId, total, pay, status,
                "自测收货人", "13800000000", "自测地址 1 号", NOW.minusHours(2), NOW.minusHours(1), null, NOW.minusHours(3), NOW);
    }

    private void insertOrderRaw(long id, String orderNo, long userId, long merchantId, String status,
                                BigDecimal pay, String refundStatus, LocalDateTime applyTime, BigDecimal refundAmount) {
        jdbc.update("INSERT INTO `order`(id, order_no, user_id, merchant_id, total_amount, pay_amount, status, "
                        + "receiver_name, receiver_phone, receiver_address, pay_time, refund_status, refund_apply_time, "
                        + "refund_amount, created_at, updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, orderNo, userId, merchantId, pay, pay, status,
                "自测收货人", "13900000000", "自测地址 2 号", NOW.minusDays(3),
                refundStatus, applyTime, refundAmount, NOW.minusDays(3), NOW);
    }

    private void insertOrderItem(long id, long orderId, long productId, String name, String price, int qty) {
        jdbc.update("INSERT INTO order_item(id, order_id, product_id, product_name, price, quantity, created_at) VALUES(?,?,?,?,?,?,?)",
                id, orderId, productId, name, new BigDecimal(price), qty, NOW);
    }

    private void insertPayment(long id, String payNo, long orderId, long userId, String channel,
                               BigDecimal amount, String status, BigDecimal refundAmount) {
        jdbc.update("INSERT INTO payment(id, pay_no, order_id, user_id, channel, amount, status, refund_amount, created_at, paid_at) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?)",
                id, payNo, orderId, userId, channel, amount, status, refundAmount, NOW, NOW);
    }
}

