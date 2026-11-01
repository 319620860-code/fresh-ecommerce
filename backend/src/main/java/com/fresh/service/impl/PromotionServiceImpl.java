package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.common.BizException;
import com.fresh.common.MemberLevelRule;
import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;
import com.fresh.dto.UserCouponVO;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.Merchant;
import com.fresh.entity.Product;
import com.fresh.entity.User;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.PromotionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 优惠计算引擎实现。
 *
 * 计算顺序（保证叠加结果可解释、不超付）：
 *   1) 会员价：每行 (折后价 or 售价) × 会员折扣率 → 会员价后单价
 *   2) 商品总额 = Σ(会员价后单价 × 数量)
 *   3) 优惠券抵扣：满减 / 折扣均基于「适用商品小计」（R-05：定向券不得按全单计算），
 *      同类取最优一张，满减 + 折扣可叠加，总额封顶商品总额
 *   4) 积分抵扣：基于「商品总额 - 券抵扣」的 50% 为上限，100 积分 = 1 元
 *
 * <p>R-09 底价口径（文档批确认，暂不引入 min_price 字段）：</p>
 * <ul>
 *   <li>秒杀/预售订单按指定成交价结算，<b>不叠加</b>会员折扣与券（见行 104 注释），活动价即下限；</li>
 *   <li>普通订单三重叠加（动态定价 × 会员折扣 × 券）理论下限约 3 折上下，因动态定价幅度、
 *       券面额、折扣率上限（DTO 层 @DecimalMax(0.99)）均受控，演示与答辩场景可接受；</li>
 *   <li>若后续上线深度清仓，应在商品表加 {@code min_price} 并在本类计算末端统一夹取（记录于《测试与修复说明》遗留风险）。</li>
 * </ul>
 */
@Service
public class PromotionServiceImpl implements PromotionService {

    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private DiscountReminderMapper discountReminderMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private UserCouponMapper userCouponMapper;
    @Autowired
    private CouponTemplateMapper couponTemplateMapper;
    @Autowired
    private MemberLevelMapper memberLevelMapper;
    @Autowired
    private MerchantMapper merchantMapper;

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    /** 积分抵扣比例：100 积分 = 1 元 */
    private static final BigDecimal POINTS_TO_YUAN = new BigDecimal("100");
    /** 积分抵扣上限：不超过（商品总额 - 券抵扣）的 50% */
    private static final BigDecimal POINTS_MAX_RATIO = new BigDecimal("0.5");

    @Override
    public PromotionResult calculate(Long userId, List<PromotionLine> lines, Long userCouponId, boolean usePoints) {
        return calculate(userId, lines,
                userCouponId == null ? java.util.List.<Long>of() : java.util.List.of(userCouponId), usePoints);
    }

    @Override
    public PromotionResult calculate(Long userId, List<PromotionLine> lines, List<Long> couponIds, boolean usePoints) {
        if (lines == null || lines.isEmpty()) {
            throw new BizException("商品不能为空");
        }
        List<Long> productIds = lines.stream().map(PromotionLine::getProductId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        Map<Long, DiscountReminder> discountMap = activeDiscounts(productIds);

        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("用户不存在");
        }
        MemberLevel level = memberLevelOf(MemberLevelRule.effectiveLevelId(user));
        BigDecimal memberRate = level.getDiscountRate() == null ? BigDecimal.ONE : level.getDiscountRate();

        BigDecimal productTotal = ZERO;
        BigDecimal memberDiscount = ZERO;
        Map<Long, BigDecimal> perItemPrice = new HashMap<>();
        for (PromotionLine line : lines) {
            Product p = productMap.get(line.getProductId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                throw new BizException("商品不存在或已下架");
            }
            int qty = line.getQuantity() == null || line.getQuantity() < 1 ? 1 : line.getQuantity();
            BigDecimal base = line.getPrice() != null ? line.getPrice()
                    : discountMap.containsKey(p.getId())
                    ? discountMap.get(p.getId()).getDiscountPrice() : p.getPrice();
            BigDecimal memberPrice;
            if (line.getPrice() != null) {
                // 秒杀/预售等已指定成交价：不再叠加会员折扣（避免把活动价再打折）
                memberPrice = base.setScale(2, RoundingMode.HALF_UP);
            } else {
                memberPrice = base.multiply(memberRate).setScale(2, RoundingMode.HALF_UP);
                memberDiscount = memberDiscount.add(base.subtract(memberPrice).multiply(BigDecimal.valueOf(qty)));
            }
            perItemPrice.put(p.getId(), memberPrice);
            productTotal = productTotal.add(memberPrice.multiply(BigDecimal.valueOf(qty)));
        }

        // 3. 优惠券抵扣（多券叠加：同类取最优一张，满减 + 折扣可叠加，总额封顶商品总额）
        // R-05：定向券（CATEGORY/PRODUCT）的门槛与折扣基数一律按「适用商品小计」计算，
        // 严禁按全单商品总额计算——否则一件定向商品即可带全单打折，造成超付与资损。
        BigDecimal couponDiscount = ZERO;
        List<UserCoupon> usedCoupons = new ArrayList<>();
        UserCoupon bestFull = null;
        BigDecimal bestFullAmt = ZERO;
        UserCoupon bestDiscount = null;
        BigDecimal bestDiscountAmt = ZERO;
        if (couponIds != null && !couponIds.isEmpty()) {
            for (Long cid : couponIds.stream().filter(java.util.Objects::nonNull).distinct().toList()) {
                UserCoupon uc = userCouponMapper.selectById(cid);
                if (uc == null || !uc.getUserId().equals(userId)) {
                    throw new BizException("优惠券不存在");
                }
                if (!"UNUSED".equals(uc.getStatus())) {
                    throw new BizException("优惠券已使用");
                }
                if (uc.getExpireAt() != null && uc.getExpireAt().isBefore(LocalDateTime.now())) {
                    throw new BizException("优惠券已过期");
                }
                CouponTemplate tpl = couponTemplateMapper.selectById(uc.getTemplateId());
                if (tpl == null || tpl.getStatus() != 1) {
                    throw new BizException("优惠券已失效");
                }
                // R-05：先算适用范围小计（会员价后），订单内无适用商品则不可用
                BigDecimal scopeTotal = scopeSubtotal(tpl, lines, productMap, perItemPrice);
                if (scopeTotal.compareTo(ZERO) <= 0) {
                    throw new BizException("此券不适用于当前商品");
                }
                // R-05：门槛按适用商品小计判断（ALL 券二者相等，行为不变）
                if (tpl.getThreshold() != null && scopeTotal.compareTo(tpl.getThreshold()) < 0) {
                    throw new BizException("适用商品未满 ¥"
                            + tpl.getThreshold().stripTrailingZeros().toPlainString() + "，不可用此券");
                }
                if ("FULL_REDUCTION".equals(tpl.getType())) {
                    BigDecimal amt = tpl.getAmount() == null ? ZERO : tpl.getAmount();
                    if (amt.compareTo(bestFullAmt) > 0) {
                        bestFullAmt = amt;
                        bestFull = uc;
                    }
                } else { // DISCOUNT
                    BigDecimal rate = tpl.getDiscountRate() == null ? BigDecimal.ONE : tpl.getDiscountRate();
                    // R-05：折扣基数 = 适用商品小计，而非全单商品总额
                    BigDecimal d = scopeTotal.multiply(BigDecimal.ONE.subtract(rate));
                    if (tpl.getDiscountCap() != null && tpl.getDiscountCap().compareTo(ZERO) > 0
                            && d.compareTo(tpl.getDiscountCap()) > 0) {
                        d = tpl.getDiscountCap();
                    }
                    d = d.setScale(2, RoundingMode.HALF_UP);
                    if (d.compareTo(bestDiscountAmt) > 0) {
                        bestDiscountAmt = d;
                        bestDiscount = uc;
                    }
                }
            }
            couponDiscount = bestFullAmt.add(bestDiscountAmt);
            if (couponDiscount.compareTo(productTotal) > 0) {
                couponDiscount = productTotal;
            }
            if (bestFull != null) usedCoupons.add(bestFull);
            if (bestDiscount != null) usedCoupons.add(bestDiscount);
        }

        // 4. 积分抵扣
        long pointsBalance = user.getPoints() == null ? 0L : user.getPoints();
        int pointsUsed = 0;
        BigDecimal pointsDiscount = ZERO;
        BigDecimal afterCoupon = productTotal.subtract(couponDiscount);
        if (usePoints && pointsBalance > 0 && afterCoupon.compareTo(ZERO) > 0) {
            BigDecimal maxPointsDiscount = afterCoupon.multiply(POINTS_MAX_RATIO).setScale(2, RoundingMode.HALF_UP);
            int maxPoints = maxPointsDiscount.multiply(POINTS_TO_YUAN).setScale(0, RoundingMode.DOWN).intValue();
            pointsUsed = (int) Math.min(pointsBalance, maxPoints);
            pointsDiscount = new BigDecimal(pointsUsed).divide(POINTS_TO_YUAN, 2, RoundingMode.HALF_UP);
            if (pointsDiscount.compareTo(afterCoupon) > 0) {
                pointsDiscount = afterCoupon;
            }
        }

        BigDecimal payable = productTotal.subtract(couponDiscount).subtract(pointsDiscount);
        if (payable.compareTo(ZERO) < 0) {
            payable = ZERO;
        }

        PromotionResult result = new PromotionResult();
        result.setProductTotal(productTotal.setScale(2, RoundingMode.HALF_UP));
        result.setMemberDiscount(memberDiscount.setScale(2, RoundingMode.HALF_UP));
        result.setCouponDiscount(couponDiscount.setScale(2, RoundingMode.HALF_UP));
        result.setPointsUsed(pointsUsed);
        result.setPointsDiscount(pointsDiscount.setScale(2, RoundingMode.HALF_UP));
        result.setPayable(payable.setScale(2, RoundingMode.HALF_UP));
        result.setMemberRate(memberRate);
        result.setPerItemPrice(perItemPrice);
        result.setUsedCoupon(usedCoupons.isEmpty() ? null : usedCoupons.get(0));
        result.setUsedCoupons(usedCoupons);
        result.setAvailableCoupons(availableCoupons(userId, lines, productMap, perItemPrice));
        // R-14 对齐：营业时间是商家自设的（商家控制台可改，不同店铺不同），不能让前端硬编码
        // 08:00-22:00。随试算捎带「结算商家」（首个商品所属商家，与 OrderServiceImpl:458 口径
        // 一致）的营业时间，供前端结算页做非营业时段提示；未配置时兜底 08:00/22:00。
        Product firstProduct = productMap.get(lines.get(0).getProductId());
        if (firstProduct != null && firstProduct.getMerchantId() != null) {
            Merchant m = merchantMapper.selectById(firstProduct.getMerchantId());
            java.time.format.DateTimeFormatter hhmm = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
            result.setMerchantBusinessStart(
                    m == null || m.getBusinessStart() == null ? "08:00" : hhmm.format(m.getBusinessStart()));
            result.setMerchantBusinessEnd(
                    m == null || m.getBusinessEnd() == null ? "22:00" : hhmm.format(m.getBusinessEnd()));
        }
        return result;
    }

    /**
     * 当前用户对当前订单可用的券（未使用、未过期、适用商品达到门槛）。
     * R-05：门槛与适用范围均按「适用商品小计（会员价后）」判断，定向券不会因全单金额够而被误列可用。
     */
    private List<UserCouponVO> availableCoupons(Long userId, List<PromotionLine> lines,
                                               Map<Long, Product> productMap,
                                               Map<Long, BigDecimal> perItemPrice) {
        List<UserCoupon> coupons = userCouponMapper.selectList(new LambdaQueryWrapper<UserCoupon>()
                .eq(UserCoupon::getUserId, userId).eq(UserCoupon::getStatus, "UNUSED"));
        LocalDateTime now = LocalDateTime.now();
        // 注意：MyBatis-Plus 的 selectBatchIds 传空集合会生成 `IN ()` 非法 SQL，
        // 新用户（尚无任何优惠券）下单时会直接 500，必须先判空。
        List<Long> tplIds = coupons.stream().map(UserCoupon::getTemplateId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, CouponTemplate> tplMap = tplIds.isEmpty()
                ? Map.of()
                : couponTemplateMapper.selectBatchIds(tplIds)
                .stream().collect(Collectors.toMap(CouponTemplate::getId, Function.identity(), (a, b) -> a));
        List<UserCouponVO> list = new ArrayList<>();
        for (UserCoupon uc : coupons) {
            CouponTemplate tpl = tplMap.get(uc.getTemplateId());
            if (tpl == null || tpl.getStatus() != 1) {
                continue;
            }
            if (uc.getExpireAt() != null && uc.getExpireAt().isBefore(now)) {
                continue;
            }
            // R-05：按适用商品小计判断门槛；无适用商品（小计为 0）直接不可用
            BigDecimal scopeTotal = scopeSubtotal(tpl, lines, productMap, perItemPrice);
            if (scopeTotal.compareTo(ZERO) <= 0) {
                continue;
            }
            if (tpl.getThreshold() != null && scopeTotal.compareTo(tpl.getThreshold()) < 0) {
                continue;
            }
            UserCouponVO vo = new UserCouponVO();
            vo.setId(uc.getId());
            vo.setTemplateId(tpl.getId());
            vo.setName(tpl.getName());
            vo.setType(tpl.getType());
            vo.setThreshold(tpl.getThreshold());
            vo.setAmount(tpl.getAmount());
            vo.setDiscountRate(tpl.getDiscountRate());
            vo.setDiscountCap(tpl.getDiscountCap());
            vo.setScope(tpl.getScope());
            vo.setScopeIds(tpl.getScopeIds());
            vo.setStatus(uc.getStatus());
            vo.setCouponCode(uc.getCouponCode());
            vo.setClaimedAt(uc.getClaimedAt());
            vo.setExpireAt(uc.getExpireAt());
            list.add(vo);
        }
        return list;
    }

    /**
     * 计算某张券在其适用范围内的商品小计（会员价后）。
     * <p>
     * R-05 修复核心：定向券（CATEGORY / PRODUCT）的一切金额判断（满减门槛、折扣基数）
     * 都必须基于本小计，而不是全单商品总额。
     * <ul>
     *   <li>scope=ALL 或 scopeIds 为空（历史数据兼容）→ 返回全单小计；</li>
     *   <li>scope=CATEGORY → 仅累加命中分类的行；</li>
     *   <li>scope=PRODUCT → 仅累加命中商品的行。</li>
     * </ul>
     */
    private BigDecimal scopeSubtotal(CouponTemplate tpl, List<PromotionLine> lines,
                                     Map<Long, Product> productMap, Map<Long, BigDecimal> perItemPrice) {
        if (lines == null || lines.isEmpty()) {
            return ZERO;
        }
        List<Long> ids = (tpl.getScopeIds() == null || tpl.getScopeIds().isBlank())
                ? java.util.List.of()
                : java.util.Arrays.stream(tpl.getScopeIds().split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(Long::valueOf).toList();
        boolean allScope = tpl.getScope() == null || "ALL".equals(tpl.getScope()) || ids.isEmpty();
        BigDecimal total = ZERO;
        for (PromotionLine line : lines) {
            if (!allScope) {
                Product p = productMap.get(line.getProductId());
                if (p == null) {
                    continue;
                }
                if ("CATEGORY".equals(tpl.getScope())) {
                    if (p.getCategoryId() == null || !ids.contains(p.getCategoryId())) {
                        continue;
                    }
                } else if ("PRODUCT".equals(tpl.getScope())) {
                    if (!ids.contains(p.getId())) {
                        continue;
                    }
                }
            }
            BigDecimal price = perItemPrice.get(line.getProductId());
            if (price == null) {
                continue;
            }
            int qty = line.getQuantity() == null || line.getQuantity() < 1 ? 1 : line.getQuantity();
            total = total.add(price.multiply(BigDecimal.valueOf(qty)));
        }
        return total;
    }

    private MemberLevel memberLevelOf(Long levelId) {
        MemberLevel level = memberLevelMapper.selectById(levelId == null ? 1L : levelId);
        if (level == null) {
            level = memberLevelMapper.selectOne(new LambdaQueryWrapper<MemberLevel>()
                    .eq(MemberLevel::getLevel, 1).last("limit 1"));
        }
        if (level == null) {
            level = new MemberLevel();
            level.setDiscountRate(BigDecimal.ONE);
        }
        return level;
    }

    private Map<Long, DiscountReminder> activeDiscounts(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Map.of();
        }
        return discountReminderMapper.selectList(new LambdaQueryWrapper<DiscountReminder>()
                        .in(DiscountReminder::getProductId, productIds)
                        .eq(DiscountReminder::getStatus, 1)
                        .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                        .gt(DiscountReminder::getEndTime, LocalDateTime.now()))
                .stream().collect(Collectors.toMap(DiscountReminder::getProductId, Function.identity(), (a, b) -> a));
    }
}
