package com.fresh.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.ScheduleZone;
import com.fresh.common.ScheduledLocked;
import com.fresh.entity.Order;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.InviteService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.RiderCapacityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 自动确认收货任务（P1-4）：已送达订单超过 {@code order.auto-receive-days}（默认 7 天）
 * 用户仍未手动确认时，自动置为已完成。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li><b>不覆盖 receiveTime</b>：DELIVERED 时已写入真实送达时间，自动确认只改状态，
 *       避免把送达时间篡改为确认时间导致履约 SLA 统计失真（手动 receive 因需记录确认
 *       动作仍会刷新，属既有语义）；</li>
 *   <li><b>CAS 幂等</b>：仅 DELIVERED → COMPLETED 更新成功才计数，与用户手动确认收货
 *       并发时后到者静默跳过，不会重复置态；</li>
 *   <li>扫描条件兼容 receiveTime 缺失的存量数据：退回以 updatedAt 兜底判定。</li>
 * </ul>
 */
@Component
public class AutoReceiveTask {

    private static final Logger log = LoggerFactory.getLogger(AutoReceiveTask.class);

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private MerchantFundService merchantFundService;

    @Autowired
    private RiderCapacityService riderCapacityService;

    @Autowired
    private InviteService inviteService;

    /** 自动确认收货天数：DELIVERED 超过 N 天自动完成；<=0 关闭 */
    @Value("${order.auto-receive-days:7}")
    private long autoReceiveDays;

    /** 单轮最多处理订单数，避免积压时一轮跑不完、超过锁 TTL */
    @Value("${order.auto-receive-batch-size:200}")
    private int batchSize;

    /** 定时调度壳：每 5 分钟执行一轮，实际逻辑在 {@link #autoConfirm()}（管理端手动触发复用） */
    @Scheduled(fixedDelayString = "${order.auto-receive-scan-interval-ms:300000}", initialDelayString = "60000")
    @ScheduledLocked(key = "auto-receive", ttlSeconds = 240)
    public void scheduledAutoConfirm() {
        autoConfirm();
    }

    /**
     * 执行一轮自动确认（定时任务与管理端手动触发共用）。
     *
     * @return 本轮自动确认完成的订单数
     */
    public int autoConfirm() {
        int confirmed = 0;
        if (autoReceiveDays <= 0) {
            return confirmed;
        }
        LocalDateTime deadline = ScheduleZone.now().minusDays(autoReceiveDays);
        // DELIVERED 且（送达时间早于截止线；送达时间缺失时以更新时间兜底）
        List<Order> delivered = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getStatus, "DELIVERED")
                .and(w -> w.isNull(Order::getReceiveTime).lt(Order::getUpdatedAt, deadline)
                        .or().lt(Order::getReceiveTime, deadline))
                .last("limit " + Math.max(1, batchSize)));

        for (Order order : delivered) {
            // CAS：仅 DELIVERED → COMPLETED 成功才生效，防与手动确认收货并发重复置态
            int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getStatus, "DELIVERED")
                    .set(Order::getStatus, "COMPLETED"));
            if (rows == 0) {
                continue;
            }
            order.setStatus("COMPLETED");
            // 先结算再释放运力：结算失败时回退状态，下一轮重试，避免「已完成但未入账」永久漏账
            try {
                merchantFundService.settleOrder(order);
            } catch (Exception e) {
                revertToDelivered(order);
                log.error("自动确认收货结算失败，已回退为 DELIVERED 等待下一轮重试: orderNo={}, cause={}",
                        order.getOrderNo(), e.getMessage(), e);
                continue;
            }
            confirmed++;
            try {
                // 履约完成：释放该单占用的骑手运力（与手动 receive 同一口径）
                riderCapacityService.release(order.getRiderId());
            } catch (Exception e) {
                log.warn("自动确认收货后释放骑手运力失败 orderNo={}: {}", order.getOrderNo(), e.getMessage());
            }
            // 邀请奖励与手动确认收货同一口径：首单完成后发放（幂等），失败不影响任务
            try {
                inviteService.rewardOnFirstCompleted(order.getUserId());
            } catch (Exception e) {
                log.warn("自动确认收货后邀请奖励发放失败 orderNo={}: {}", order.getOrderNo(), e.getMessage());
            }
            log.info("自动确认收货: orderNo={}, deliveredAt={}", order.getOrderNo(), order.getReceiveTime());
        }
        if (confirmed > 0) {
            log.info("本轮自动确认收货完成: {} 单", confirmed);
        }
        return confirmed;
    }

    /** 结算失败时把状态回退到 DELIVERED，让下一轮重新进入确认+结算流程（结算入口按订单号幂等）。 */
    private void revertToDelivered(Order order) {
        try {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getStatus, "COMPLETED")
                    .set(Order::getStatus, "DELIVERED"));
        } catch (Exception e) {
            log.error("自动确认收货结算失败后回退状态失败，订单将停留在 COMPLETED 且未入账: orderNo={}, cause={}",
                    order.getOrderNo(), e.getMessage(), e);
        }
    }
}
