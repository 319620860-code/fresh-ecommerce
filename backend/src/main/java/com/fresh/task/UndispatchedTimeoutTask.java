package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.NotificationService;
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
 * 已支付未派单超时终态任务：补上「CREATED 超时取消」与「SHIPPED 超时告警」之间的空档。
 *
 * <p>无论是自有渠道（SELF）还是平台渠道（PLATFORM）订单，只要支付后超过
 * {@code delivery.undispatched-timeout-minutes} 仍未挂上任何运力（骑手或平台运单号皆为空），
 * 都视为「两种渠道都不可用」的终态：钱已收、货未发、继续重试无意义。
 * 本任务扫描此类单，走商家关单口径执行全额原路退款 + 库存/券/积分回退，让订单进入 CANCELLED 终态。
 * （平台优先、自有兜底的完整闭环见 {@code OrderServiceImpl} 下单段与 {@code autoRetryDispatch}。）</p>
 *
 * <p>跨 bean 调用 {@link OrderService#merchantCancel} 而非自调用，保证其 @Transactional 生效。
 * 剧本化演示单（FDEMO 前缀）与 OrderTimeoutTask 同口径保留，避免毁掉答辩锚点。</p>
 */
@Component
public class UndispatchedTimeoutTask {

    private static final Logger log = LoggerFactory.getLogger(UndispatchedTimeoutTask.class);

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private OrderService orderService;

    @Autowired
    private NotificationService notificationService;

    /** 支付完成后仍未派出运力的容忍时长（分钟） */
    @Value("${delivery.undispatched-timeout-minutes:15}")
    private long timeoutMinutes;

    @Scheduled(fixedDelayString = "${delivery.undispatched-scan-interval-ms:60000}", initialDelayString = "60000")
    @ScheduledLocked(key = "undispatched-timeout", ttlSeconds = 55, fundCritical = true)
    public void scheduledClose() {
        int closed = closeUndispatchedTimeout();
        if (closed > 0) {
            log.info("未派单超时关单: 本轮自动关单退款 {} 单", closed);
        }
    }

    /** 抽成公开方法供管理端手动触发与回归脚本断言（定时窗口 60 秒，测试不能靠等一拍）。 */
    public int closeUndispatchedTimeout() {
        LocalDateTime deadline = ScheduleZone.now().minusMinutes(timeoutMinutes);
        List<Order> stuck = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "PAID")
                .isNull(Order::getRiderId)
                .isNull(Order::getShipTime)
                .isNull(Order::getPlatformShipNo)
                // 产地直发不走本地派单：没有骑手/平台运单是正常履约形态，
                // 不能按「两种渠道都不可用」关单，否则直发单支付 15 分钟后必被自动退款。
                .and(w -> w.ne(Order::getFulfillmentMode, "DROPSHIP")
                        .or().isNull(Order::getFulfillmentMode))
                .lt(Order::getPayTime, deadline)
                // 剧本化演示单不可关，必须在 SQL 内排除：留在固定 limit 50 窗口里
                // 会被循环 continue 跳过并永久占位，后面的真实超时单轮不到。
                .notLikeRight(Order::getOrderNo, "FDEMO")
                .orderByAsc(Order::getId)
                .last("limit 50"));
        int closed = 0;
        for (Order o : stuck) {
            // 二次确认：自动补派任务可能刚挂上骑手，或用户已自行取消/转平台
            Order fresh = orderMapper.selectById(o.getId());
            if (fresh == null || !"PAID".equals(fresh.getStatus())
                    || fresh.getRiderId() != null || fresh.getShipTime() != null
                    || fresh.getPlatformShipNo() != null) {
                continue;
            }
            try {
                orderService.merchantCancel(fresh.getMerchantId(), fresh.getOrderNo(),
                        "超出配送范围且平台运力不可用，系统自动关单原路退款");
            } catch (RuntimeException e) {
                log.warn("未派单超时关单失败 orderNo={}: {}", fresh.getOrderNo(), e.getMessage());
                continue;
            }
            closed++;
            log.info("未派单超时自动关单退款: orderNo={} merchantId={}",
                    fresh.getOrderNo(), fresh.getMerchantId());
            try {
                // 关单已提交，通知失败只补记日志，下一轮不会重复关单（通知 bizNo 幂等）
                notifyMerchant(fresh);
            } catch (Exception e) {
                log.warn("未派单超时关单后通知商家失败 orderNo={}: {}", fresh.getOrderNo(), e.getMessage());
            }
        }
        return closed;
    }

    private void notifyMerchant(Order order) {
        Merchant m = merchantMapper.selectById(order.getMerchantId());
        if (m == null || m.getUserId() == null) {
            return;
        }
        notificationService.createOnce(m.getUserId(), "ORDER", "异常订单已自动关单",
                "订单 " + order.getOrderNo() + " 长时间无法匹配配送运力，已自动取消并全额原路退款，请在订单管理中核对。",
                "UNDISPATCHED_TIMEOUT:" + order.getOrderNo(), "/merchant/orders");
    }

    /** 剧本化演示单：固定单号 + 设计状态，交给定时任务推走就等于毁掉演示锚点 */
    private static boolean isScriptedDemoOrder(String orderNo) {
        return orderNo != null && orderNo.startsWith("FDEMO");
    }
}
