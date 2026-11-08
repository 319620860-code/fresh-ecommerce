package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.dto.SlaOverviewVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.service.FulfillmentSlaService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 履约 SLA 服务实现。
 *
 * <p>统计口径（近 30 天，仅统计有 {@code expectedArrivalTime} 的已发货/已送达/已完成订单）：</p>
 * <ul>
 *   <li>已送达：实际送达时间（receiveTime，缺失时用 updatedAt）晚于预计到达时间 → 迟到，否则按时；</li>
 *   <li>在途：当前时间已晚于预计到达时间 → 在途超时（atRisk）；</li>
 *   <li>冷链按时率：仅统计 {@code deliveryType=COLD_CHAIN} 的已送达订单。</li>
 * </ul>
 */
@Service
public class FulfillmentSlaServiceImpl implements FulfillmentSlaService {

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private MerchantMapper merchantMapper;

    private static final int WINDOW_DAYS = 30;

    /** P1-2 品类履约时效承诺（小时），配置化：叶菜鲜品/冰鲜水果/冻品 */
    @org.springframework.beans.factory.annotation.Value("${sla.promised-hours.fresh:12}")
    private int promisedFresh;
    @org.springframework.beans.factory.annotation.Value("${sla.promised-hours.cold:24}")
    private int promisedCold;
    @org.springframework.beans.factory.annotation.Value("${sla.promised-hours.frozen:48}")
    private int promisedFrozen;

    @Override
    public int promisedHours(String freshnessLevel) {
        if (freshnessLevel == null) {
            return promisedCold;
        }
        return switch (freshnessLevel) {
            case "FRESH" -> promisedFresh;
            case "FROZEN" -> promisedFrozen;
            default -> promisedCold;
        };
    }

    @Override
    public java.util.Map<String, Integer> promisedConfig() {
        java.util.Map<String, Integer> m = new java.util.LinkedHashMap<>();
        m.put("FRESH", promisedFresh);
        m.put("COLD", promisedCold);
        m.put("FROZEN", promisedFrozen);
        return m;
    }

    @Override
    public SlaOverviewVO merchantSla(Long userId) {
        Merchant merchant = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, userId).last("limit 1"));
        if (merchant == null) {
            throw new BizException("商家不存在");
        }
        return compute(merchant.getId());
    }

    @Override
    public SlaOverviewVO platformSla() {
        return compute(null);
    }

    private SlaOverviewVO compute(Long merchantId) {
        LocalDateTime now = LocalDateTime.now();
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .in(Order::getStatus, "SHIPPED", "DELIVERED", "COMPLETED")
                .gt(Order::getCreatedAt, now.minusDays(WINDOW_DAYS));
        if (merchantId != null) {
            wrapper.eq(Order::getMerchantId, merchantId);
        }
        List<Order> orders = orderMapper.selectList(wrapper);

        int total = 0, onTime = 0, late = 0, atRisk = 0;
        int coldTotal = 0, coldOnTime = 0, coldLate = 0;
        int halfHourTotal = 0, halfHourOnTime = 0, halfHourLate = 0;
        long delaySum = 0;
        int delayCnt = 0;

        for (Order o : orders) {
            LocalDateTime expected = o.getExpectedArrivalTime();
            if (expected == null) {
                continue; // 无 ETA 的订单不纳入 SLA
            }
            total++;
            boolean cold = "COLD_CHAIN".equals(o.getDeliveryType());
            if (cold) {
                coldTotal++;
            }
            boolean halfHour = "HALF_HOUR".equals(o.getDeliveryMode());
            if (halfHour) {
                halfHourTotal++;
            }
            LocalDateTime delivered = o.getReceiveTime();
            if (delivered == null && ("DELIVERED".equals(o.getStatus()) || "COMPLETED".equals(o.getStatus()))) {
                delivered = o.getUpdatedAt(); // 模拟配送置态时未写 receiveTime，用更新时间兜底
            }
            if (delivered != null) {
                if (delivered.isAfter(expected)) {
                    late++;
                    if (cold) coldLate++;
                    if (halfHour) halfHourLate++;
                    delaySum += Duration.between(expected, delivered).toMinutes();
                    delayCnt++;
                } else {
                    onTime++;
                    if (cold) coldOnTime++;
                    if (halfHour) halfHourOnTime++;
                }
            } else if (now.isAfter(expected)) {
                atRisk++;
            }
        }

        SlaOverviewVO vo = new SlaOverviewVO();
        vo.setWindowDays(WINDOW_DAYS);
        vo.setTotalOrders(total);
        vo.setOnTimeOrders(onTime);
        vo.setLateOrders(late);
        // 无已送达样本时不冒充满分：返回 null，前端显示「—」（与经营指标空值口径一致）
        vo.setOnTimeRate(onTime + late <= 0 ? null : rate(onTime, onTime + late));
        vo.setAtRiskOrders(atRisk);
        vo.setColdChainOrders(coldTotal);
        vo.setColdChainOnTimeRate(coldOnTime + coldLate <= 0 ? null : rate(coldOnTime, coldOnTime + coldLate));
        vo.setAvgDelayMinutes(delayCnt > 0 ? Math.round(delaySum * 1.0 / delayCnt) : 0);
        vo.setHalfHourOrders(halfHourTotal);
        vo.setHalfHourOnTimeOrders(halfHourOnTime);
        // 半小时达无已送达样本时不冒充满分：返回 null，前端显示「—」（与经营指标空值口径一致）
        vo.setHalfHourOnTimeRate(halfHourOnTime + halfHourLate <= 0
                ? null
                : rate(halfHourOnTime, halfHourOnTime + halfHourLate));
        return vo;
    }

    /** 百分比，保留 1 位小数；调用方需先判断分母，无样本时不调用（避免冒充 100%）。 */
    private double rate(int ok, int denominator) {
        if (denominator <= 0) {
            return 100.0;
        }
        return Math.round(ok * 1000.0 / denominator) / 10.0;
    }
}
