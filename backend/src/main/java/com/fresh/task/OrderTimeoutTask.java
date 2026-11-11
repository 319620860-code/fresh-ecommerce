package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单超时未支付自动取消任务：
 * 每分钟扫描「待支付且创建时间超过 order.timeout.minutes」的订单，自动取消。
 *
 * <p>取消动作统一委托 {@link OrderService#systemCancel}——该入口内部是
 * 「CAS 抢占状态 → 待支付单置失败 → 回补预占库存 → 释放秒杀/预售名额」的原子事务，
 * 与用户手动cancel路径行为一致，且从根上避免以下历史竞态：</p>
 * <ul>
 *   <li>用户取消与超时任务同时执行 → 库存被双倍回补；</li>
 *   <li>支付成功与超时任务交叉 → 已支付订单被误取消、库存错误回补。</li>
 * </ul>
 * <p>剧本化演示单（单号 FDEMO 前缀）不参与本任务：种子按固定单号判存，被自动取消后不会
 * 再种回来，「待支付」这屏会长期空白；需要演示超时取消时用管理端手动触发接口。</p>
 */
@Component
public class OrderTimeoutTask {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutTask.class);

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderService orderService;

    @Value("${order.timeout.minutes:30}")
    private long timeoutMinutes;

    /** 单轮最多取消数，积压时避免一轮跑超锁 TTL */
    @Value("${order.timeout.batch-size:200}")
    private int batchSize;

    @Scheduled(fixedDelayString = "${order.timeout.scan-interval-ms:60000}")
    @ScheduledLocked(key = "order-timeout", ttlSeconds = 55, fundCritical = true)
    public void cancelTimeoutOrders() {
        cancelTimeout();
    }

    /**
     * 扫描并取消超时未支付订单，返回本轮实际纳入取消的订单数（剧本化演示单不计入）。
     * 抽成公开方法供管理端手动触发：定时窗口是 fixedDelay 60 秒，
     * 演示与回归不能靠「等一拍」来断言状态流转。
     */
    public int cancelTimeout() {
        // 支付对账已拆到独立的 PaymentReconcileTask：两者节奏不同，且对账涉及外部渠道调用，
        // 不能拖慢/阻塞超时取消这一轮。
        LocalDateTime deadline = ScheduleZone.now().minusMinutes(timeoutMinutes);
        List<Order> timeoutOrders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "CREATED")
                .lt(Order::getCreatedAt, deadline)
                .orderByAsc(Order::getId)
                .last("limit " + Math.max(1, batchSize)));
        int cancelled = 0;
        for (Order order : timeoutOrders) {
            // FDEMO 前缀是剧本化演示单（状态由 DemoDataInitializer 钉住）：一旦在这里被吃掉，
            // 种子按固定单号 NOT EXISTS 判存不会再补，「待支付/去支付」这屏就长期空白。
            if (isScriptedDemoOrder(order.getOrderNo())) {
                continue;
            }
            // systemCancel 自带事务与幂等：状态已被并发变更（如用户已取消/已支付）时静默跳过。
            // 单笔失败只记录并继续，不能中断整轮（下一轮仍会重新扫描到该单）。
            try {
                orderService.systemCancel(order.getOrderNo(), "超时未支付，自动取消");
                log.info("订单超时未支付自动取消: orderNo={}", order.getOrderNo());
                cancelled++;
            } catch (Exception e) {
                log.warn("订单超时取消失败，跳过继续: orderNo={} err={}",
                        order.getOrderNo(), e.getMessage());
            }
        }
        return cancelled;
    }

    /** 剧本化演示单：固定单号 + 设计状态，交给定时任务推走就等于毁掉演示锚点 */
    private static boolean isScriptedDemoOrder(String orderNo) {
        return orderNo != null && orderNo.startsWith("FDEMO");
    }
}
