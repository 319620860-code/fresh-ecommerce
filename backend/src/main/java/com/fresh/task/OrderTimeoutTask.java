package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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

    @Scheduled(fixedDelayString = "${order.timeout.scan-interval-ms:60000}")
    @ScheduledLocked(key = "order-timeout", ttlSeconds = 55)
    public void cancelTimeoutOrders() {
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(timeoutMinutes);
        List<Order> timeoutOrders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "CREATED")
                .lt(Order::getCreatedAt, deadline));
        for (Order order : timeoutOrders) {
            // systemCancel 自带事务与幂等：状态已被并发变更（如用户已取消/已支付）时静默跳过
            orderService.systemCancel(order.getOrderNo(), "超时未支付，自动取消");
            log.info("订单超时未支付自动取消: orderNo={}", order.getOrderNo());
        }
    }
}
