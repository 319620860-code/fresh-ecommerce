package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.GreenLedger;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.Product;
import com.fresh.entity.User;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.GreenLedgerMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 绿色账本（创新点）：把「临期折扣成交」量化为减碳贡献与绿积分。
 *
 * <p>临期成交口径（演示口径，写死可解释）：支付时刻，订单行成交价与商品「生效中的临期折扣价」
 * 一致（误差 ≤0.01）即视为惜食成交。减碳估算按 2.5 kgCO₂e / kg 食物浪费折算
 * （行业常用区间的中值，仅作演示量级）。绿积分按 5 分/件发放，幂等键为订单号。</p>
 */
@Service
public class GreenService {

    private static final Logger log = LoggerFactory.getLogger(GreenService.class);

    /** 减碳系数：kgCO₂e / kg 食物（演示口径，区间 1.9~3.0 取中值） */
    private static final BigDecimal CO2_PER_KG = new BigDecimal("2.5");
    /** 绿积分：每件临期好物 5 分 */
    private static final int POINTS_PER_ITEM = 5;
    /** 无标重商品按 500g/件估算 */
    private static final BigDecimal DEFAULT_WEIGHT_KG = new BigDecimal("0.5");

    @Autowired
    private GreenLedgerMapper greenLedgerMapper;
    @Autowired
    private DiscountReminderMapper discountReminderMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;
    @Autowired
    private MemberService memberService;

    /** 积分有效期（天），与会员积分保持同一配置口径；<=0 表示永不过期 */
    @org.springframework.beans.factory.annotation.Value("${member.points.expire-days:365}")
    private int pointsExpireDays;

    /**
     * 支付成功后记账 + 发绿积分（订单号幂等）。异常只记日志，绝不影响支付主链路。
     */
    @Transactional
    public void awardForOrder(Order order, List<OrderItem> items) {
        try {
            Long existed = greenLedgerMapper.selectCount(new LambdaQueryWrapper<GreenLedger>()
                    .eq(GreenLedger::getOrderNo, order.getOrderNo()));
            if (existed != null && existed > 0) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            List<DiscountReminder> active = discountReminderMapper.selectList(
                    new LambdaQueryWrapper<DiscountReminder>()
                            .eq(DiscountReminder::getStatus, 1)
                            .le(DiscountReminder::getStartTime, now)
                            .ge(DiscountReminder::getEndTime, now));
            Map<Long, BigDecimal> discountPrice = new HashMap<>();
            for (DiscountReminder d : active) {
                discountPrice.putIfAbsent(d.getProductId(), d.getDiscountPrice());
            }
            // 成交价可能再叠加会员折：命中「折扣价」或「折扣价×会员折」都算临期成交
            BigDecimal memberRate = memberService.getDiscountRate(order.getUserId());
            if (memberRate == null) {
                memberRate = BigDecimal.ONE;
            }

            int count = 0;
            BigDecimal weight = BigDecimal.ZERO;
            for (OrderItem it : items) {
                BigDecimal dp = discountPrice.get(it.getProductId());
                if (dp == null || it.getPrice() == null) {
                    continue;
                }
                BigDecimal withMember = dp.multiply(memberRate).setScale(2, RoundingMode.HALF_UP);
                boolean hit = it.getPrice().subtract(dp).abs().compareTo(new BigDecimal("0.02")) <= 0
                        || it.getPrice().subtract(withMember).abs().compareTo(new BigDecimal("0.02")) <= 0;
                if (!hit) {
                    continue;
                }
                int qty = it.getQuantity() == null ? 0 : it.getQuantity();
                count += qty;
                Product p = productMapper.selectById(it.getProductId());
                BigDecimal unitKg = p != null && p.getSpecWeight() != null && p.getSpecWeight() > 0
                        ? BigDecimal.valueOf(p.getSpecWeight()).divide(BigDecimal.valueOf(1000), 3, RoundingMode.HALF_UP)
                        : DEFAULT_WEIGHT_KG;
                weight = weight.add(unitKg.multiply(BigDecimal.valueOf(qty)));
            }
            if (count <= 0) {
                return;
            }
            BigDecimal co2 = weight.multiply(CO2_PER_KG).setScale(3, RoundingMode.HALF_UP);
            int points = count * POINTS_PER_ITEM;

            GreenLedger g = new GreenLedger();
            g.setUserId(order.getUserId());
            g.setOrderId(order.getId());
            g.setOrderNo(order.getOrderNo());
            g.setMerchantId(order.getMerchantId());
            g.setItemsCount(count);
            g.setWeightKg(weight.setScale(3, RoundingMode.HALF_UP));
            g.setCo2Kg(co2);
            g.setPoints(points);
            g.setCreatedAt(now);
            greenLedgerMapper.insert(g);

            // 绿积分：与普通积分同账本（EARN），bizNo 幂等
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, order.getUserId())
                    .setSql("points = COALESCE(points,0) + " + points));
            User after = userMapper.selectById(order.getUserId());
            PointsLedger ledger = new PointsLedger();
            ledger.setUserId(order.getUserId());
            ledger.setChangeType("EARN");
            ledger.setPoints(points);
            ledger.setBalance(after == null || after.getPoints() == null ? 0 : (int) (long) after.getPoints());
            ledger.setBizNo("GREEN:" + order.getOrderNo());
            ledger.setRemark("惜食减碳奖励（" + count + " 件临期好物）");
            if (pointsExpireDays > 0) {
                // 缺少到期时间会让该笔积分永远不进入过期扫描，EXPIRE 流水结构性缺失
                ledger.setExpireAt(now.plusDays(pointsExpireDays));
            }
            ledger.setExpired(0);
            pointsLedgerMapper.insert(ledger);
        } catch (Exception e) {
            // 并发重复/数据异常不影响支付结果
            log.warn("[green] 绿色账本记账跳过：order={} err={}", order.getOrderNo(), e.getMessage());
        }
    }

    /** 绿色账本汇总 + 最近记录 */
    public Map<String, Object> summary(Long userId) {
        List<GreenLedger> rows = greenLedgerMapper.selectList(new LambdaQueryWrapper<GreenLedger>()
                .eq(GreenLedger::getUserId, userId)
                .orderByDesc(GreenLedger::getId));
        int items = 0;
        int points = 0;
        BigDecimal weight = BigDecimal.ZERO;
        BigDecimal co2 = BigDecimal.ZERO;
        List<Map<String, Object>> records = new ArrayList<>();
        for (GreenLedger g : rows) {
            items += g.getItemsCount() == null ? 0 : g.getItemsCount();
            points += g.getPoints() == null ? 0 : g.getPoints();
            weight = weight.add(g.getWeightKg() == null ? BigDecimal.ZERO : g.getWeightKg());
            co2 = co2.add(g.getCo2Kg() == null ? BigDecimal.ZERO : g.getCo2Kg());
            if (records.size() < 20) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("orderNo", g.getOrderNo());
                r.put("itemsCount", g.getItemsCount());
                r.put("weightKg", g.getWeightKg());
                r.put("co2Kg", g.getCo2Kg());
                r.put("points", g.getPoints());
                r.put("createdAt", g.getCreatedAt() == null ? null : g.getCreatedAt().toString());
                records.add(r);
            }
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("orders", rows.size());
        totals.put("itemsCount", items);
        totals.put("weightKg", weight.setScale(3, RoundingMode.HALF_UP));
        totals.put("co2Kg", co2.setScale(3, RoundingMode.HALF_UP));
        totals.put("points", points);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("totals", totals);
        data.put("records", records);
        data.put("caliber", "临期成交 = 支付时成交价命中生效临期折扣；减碳按 2.5 kgCO₂e/kg 估算，绿积分 5 分/件（演示口径）");
        return data;
    }
}
