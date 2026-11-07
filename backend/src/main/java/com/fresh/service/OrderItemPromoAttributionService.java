package com.fresh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.dto.OrderLine;
import com.fresh.dto.PromotionResult;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderItemPromo;
import com.fresh.entity.Product;
import com.fresh.entity.ProductSpec;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderItemPromoMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 订单行优惠归属快照（P3-C3）。
 *
 * <p>只做归属记录，不改变任何优惠计算规则：所有金额都来自现有 {@link PromotionResult}
 * （会员价后单价、会员折扣、券抵扣）与下单时命中的临期折扣单，本类只负责「把整单结果落到行」。</p>
 *
 * <p>归属口径：</p>
 * <ul>
 *   <li>{@code SECKILL}：下单行显式传入活动成交价（秒杀），抵扣 = 商品售价 - 活动价；</li>
 *   <li>{@code NEAR_EXPIRY}：命中 discount_reminder，抵扣 = 商品售价 - 临期折扣价，来源为 reminder.id；</li>
 *   <li>{@code MEMBER}：会员折扣，抵扣 = 会员价前单价 - 会员价后单价；</li>
 *   <li>{@code COUPON}：整单券抵扣按各行「会员价后小计」比例分摊，尾差并入最大行；
 *       来源取本次核销券的第一张（整单全部券 id 已存在 order.coupon_ids）。</li>
 * </ul>
 *
 * <p><b>规格行（specId 非空）口径</b>：规格价是该行的成交基准（优先于商品价与临期折扣），
 * 会员价后单价取 {@code PromotionResult.perSpecPrice.get(specId)}，
 * 折前基准取 {@code ProductSpec.price}（即规格价）；规格行<b>不记 NEAR_EXPIRY</b>，
 * 只可能归属 MEMBER / COUPON / SECKILL。这样可以避免拿商品原价（例如 39.90）去减规格成交价（9.41）
 * 而把从未发生的差价记成优惠。</p>
 *
 * <p>多优惠叠加时，order_item 只存一个主驱动类型（优先级 SECKILL &gt; NEAR_EXPIRY &gt; COUPON &gt; MEMBER），
 * {@code discount_amount} 存本行全部抵扣合计；逐项金额写 order_item_promo 明细表。</p>
 *
 * <p><b>来源单据（promo_ref_id）语义</b>：</p>
 * <ul>
 *   <li>{@code NEAR_EXPIRY} → discount_reminder.id；{@code COUPON} → user_coupon.id；</li>
 *   <li>{@code MEMBER}、{@code SECKILL} → <b>恒为 NULL，表示「无单据可指」</b>：
 *       现有 {@link PromotionResult} 不带会员等级 id，{@link OrderLine} 不带秒杀活动 id，
 *       为避免为归属快照反向扩展优惠计算/下单入参，这两类只记类型与金额，不记来源单号；</li>
 *   <li>{@code NONE} → NULL（没有任何可归属优惠）。</li>
 * </ul>
 *
 * <p><b>整单口径说明</b>：券金额来自 {@code PromotionResult.couponDiscount}（整单合计），
 * 行级金额是按各行会员价后小计做的展示分摊，不参与任何实际计价；积分抵扣不在本快照内（仍记在订单级）。</p>
 */
@Service
public class OrderItemPromoAttributionService {

    public static final String NONE = "NONE";
    public static final String MEMBER = "MEMBER";
    public static final String COUPON = "COUPON";
    public static final String SECKILL = "SECKILL";
    public static final String NEAR_EXPIRY = "NEAR_EXPIRY";

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    /** 主驱动优先级：活动价 > 临期 > 券 > 会员价 */
    private static final List<String> PRIORITY = List.of(SECKILL, NEAR_EXPIRY, COUPON, MEMBER);

    @Autowired
    private OrderItemPromoMapper orderItemPromoMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    /**
     * 回填订单行的 discount_amount / promo_type / promo_ref_id，并返回逐项明细（待订单行落库后持久化）。
     * 明细上的 {@code itemIndex} 与 items 下标一致，供 persist 回填 order_item_id。
     *
     * @param specMap 规格快照（specId -> ProductSpec），规格行用它取折前基准价；无规格行时传空 Map
     */
    public List<OrderItemPromo> attribute(List<OrderItem> items, List<OrderLine> lines, PromotionResult promo,
                                          Map<Long, DiscountReminder> discountMap,
                                          Map<Long, Product> productMap,
                                          Map<Long, ProductSpec> specMap, String orderType) {
        List<OrderItemPromo> details = new ArrayList<>();
        if (items == null || items.isEmpty() || promo == null) {
            return details;
        }
        List<BigDecimal> couponShares = allocateCoupon(promo.getCouponDiscount(), items, promo);
        Long couponRef = firstCouponId(promo);

        for (int i = 0; i < items.size(); i++) {
            OrderItem item = items.get(i);
            OrderLine line = i < lines.size() ? lines.get(i) : null;
            Product p = productMap == null ? null : productMap.get(item.getProductId());
            ProductSpec spec = item.getSpecId() == null || specMap == null ? null : specMap.get(item.getSpecId());
            int qty = item.getQuantity() == null || item.getQuantity() < 1 ? 1 : item.getQuantity();

            BigDecimal settledUnit = settledUnit(promo, item);
            // 规格行的折前基准是规格价；非规格行才是商品售价
            BigDecimal originalUnit;
            if (item.getSpecId() != null) {
                originalUnit = spec == null || spec.getPrice() == null ? settledUnit : spec.getPrice();
            } else {
                originalUnit = p == null || p.getPrice() == null ? settledUnit : p.getPrice();
            }
            List<OrderItemPromo> comps = new ArrayList<>();

            BigDecimal explicitPrice = line == null ? null : line.price();
            if (explicitPrice != null) {
                // 活动指定成交价（秒杀/预售/盲盒）：只有 SECKILL 类型需要归属；其余活动价即成交价，不算叠加优惠
                if ("SECKILL".equals(orderType)) {
                    addComp(comps, SECKILL, null,
                            originalUnit.subtract(explicitPrice).multiply(BigDecimal.valueOf(qty)), i);
                }
            } else {
                // 规格价优先于商品临期折扣：规格行不记 NEAR_EXPIRY
                DiscountReminder dr = item.getSpecId() != null || discountMap == null
                        ? null : discountMap.get(item.getProductId());
                BigDecimal base = dr == null ? originalUnit : nz(dr.getDiscountPrice());
                if (dr != null) {
                    addComp(comps, NEAR_EXPIRY, dr.getId(),
                            originalUnit.subtract(base).multiply(BigDecimal.valueOf(qty)), i);
                }
                addComp(comps, MEMBER, null,
                        base.subtract(settledUnit).multiply(BigDecimal.valueOf(qty)), i);
            }
            addComp(comps, COUPON, couponRef, couponShares.get(i), i);

            BigDecimal total = ZERO;
            for (OrderItemPromo c : comps) {
                total = total.add(c.getDiscountAmount());
            }
            String primary = NONE;
            Long primaryRef = null;
            for (String type : PRIORITY) {
                OrderItemPromo hit = comps.stream()
                        .filter(c -> type.equals(c.getPromoType())).findFirst().orElse(null);
                if (hit != null) {
                    primary = type;
                    primaryRef = hit.getPromoRefId();
                    break;
                }
            }
            item.setDiscountAmount(total.setScale(2, RoundingMode.HALF_UP));
            item.setPromoType(primary);
            item.setPromoRefId(primaryRef);
            details.addAll(comps);
        }
        return details;
    }

    /** 订单行落库后写归属明细：回填 order_id / order_item_id，按 itemIndex 对齐。 */
    public void persist(Long orderId, List<OrderItem> items, List<OrderItemPromo> details) {
        if (items == null || details == null || details.isEmpty()) {
            return;
        }
        for (OrderItemPromo d : details) {
            Integer idx = d.getItemIndex();
            if (idx == null || idx < 0 || idx >= items.size()) {
                continue;
            }
            OrderItem item = items.get(idx);
            if (item.getId() == null) {
                continue;
            }
            d.setOrderId(orderId);
            d.setOrderItemId(item.getId());
            d.setItemIndex(null);
            orderItemPromoMapper.insert(d);
        }
    }

    /** 订单维度的逐项归属明细，按订单行分组（查询接口用，一次查询避免 N+1）。 */
    public Map<Long, List<OrderItemPromo>> detailsByOrderId(Long orderId) {
        if (orderId == null) {
            return Map.of();
        }
        return orderItemPromoMapper.selectList(new LambdaQueryWrapper<OrderItemPromo>()
                        .eq(OrderItemPromo::getOrderId, orderId)
                        .orderByAsc(OrderItemPromo::getOrderItemId)
                        .orderByAsc(OrderItemPromo::getSortNo))
                .stream().collect(Collectors.groupingBy(OrderItemPromo::getOrderItemId));
    }

    /** 券抵扣按各行会员价后小计比例分摊；尾差并入基数最大的行，保证 Σ分摊 == 券总额。 */
    private List<BigDecimal> allocateCoupon(BigDecimal couponTotal, List<OrderItem> items, PromotionResult promo) {
        List<BigDecimal> weights = new ArrayList<>(items.size());
        for (OrderItem item : items) {
            int qty = item.getQuantity() == null || item.getQuantity() < 1 ? 1 : item.getQuantity();
            weights.add(settledUnit(promo, item).multiply(BigDecimal.valueOf(qty)));
        }
        return allocate(nz(couponTotal), weights);
    }

    /** 跨店合单子单：按行成交小计把「分摊到本子单的券金额」再分摊到行。 */
    private List<BigDecimal> allocateLineCoupon(BigDecimal couponShare, List<OrderItem> items) {
        List<BigDecimal> weights = new ArrayList<>(items.size());
        for (OrderItem item : items) {
            int qty = item.getQuantity() == null || item.getQuantity() < 1 ? 1 : item.getQuantity();
            weights.add(nz(item.getPrice()).multiply(BigDecimal.valueOf(qty)));
        }
        return allocate(nz(couponShare), weights);
    }

    /** 比例分摊（HALF_UP 2 位），尾差全并入基数最大的行，保证合计守恒。 */
    private List<BigDecimal> allocate(BigDecimal total, List<BigDecimal> weights) {
        List<BigDecimal> shares = new ArrayList<>(weights.size());
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal w : weights) {
            sum = sum.add(w);
        }
        if (total.compareTo(ZERO) <= 0 || sum.compareTo(BigDecimal.ZERO) <= 0) {
            for (int i = 0; i < weights.size(); i++) {
                shares.add(ZERO);
            }
            return shares;
        }
        int maxIdx = 0;
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < weights.size(); i++) {
            BigDecimal share = total.multiply(weights.get(i))
                    .divide(sum, 2, RoundingMode.HALF_UP);
            shares.add(share);
            allocated = allocated.add(share);
            if (weights.get(i).compareTo(weights.get(maxIdx)) > 0) {
                maxIdx = i;
            }
        }
        shares.set(maxIdx, shares.get(maxIdx).add(total.subtract(allocated)));
        return shares;
    }

    /**
     * 跨店合单子单的券归属钩子（P3-C3 第二步）。
     * 子单由 createFromLines 建单时未传券，券分摊只落在订单级；
     * 这里把分摊到本子单的券金额按行成交小计补写到 order_item 摘要与 order_item_promo 明细，
     * 让子单的行级归属与 order.coupon_discount 对齐。点券/积分不在本钩子内。
     */
    public void attributeCouponShare(Long orderId, BigDecimal couponShare, List<UserCoupon> usedCoupons) {
        BigDecimal share = nz(couponShare);
        if (orderId == null || share.compareTo(ZERO) <= 0) {
            return;
        }
        List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, orderId));
        if (items.isEmpty()) {
            return;
        }
        Long couponRef = usedCoupons == null || usedCoupons.isEmpty() ? null : usedCoupons.get(0).getId();
        List<BigDecimal> lineShares = allocateLineCoupon(share, items);
        for (int i = 0; i < items.size(); i++) {
            BigDecimal lineShare = lineShares.get(i);
            if (lineShare.compareTo(ZERO) <= 0) {
                continue;
            }
            OrderItem item = items.get(i);
            // 主驱动类型：SECKILL/NEAR_EXPIRY 优先级高于券，保留；其余（NONE/MEMBER）改为 COUPON
            int idx = PRIORITY.indexOf(item.getPromoType());
            if (idx < 0 || idx > PRIORITY.indexOf(COUPON)) {
                item.setPromoType(COUPON);
                item.setPromoRefId(couponRef);
            }
            item.setDiscountAmount(nz(item.getDiscountAmount()).add(lineShare)
                    .setScale(2, RoundingMode.HALF_UP));
            orderItemMapper.updateById(item);

            OrderItemPromo comp = new OrderItemPromo();
            comp.setOrderId(orderId);
            comp.setOrderItemId(item.getId());
            comp.setPromoType(COUPON);
            comp.setPromoRefId(couponRef);
            comp.setDiscountAmount(lineShare);
            // 券来自订单级分摊，排在行内其他优惠之后
            comp.setSortNo(99);
            orderItemPromoMapper.insert(comp);
        }
    }

    private Long firstCouponId(PromotionResult promo) {
        // 一次可用两张券（满减 + 折扣），但 PromotionResult 只给合计金额、不给逐券拆分；
        // 这里记第一张作代表来源，全部券 id 仍在 order.coupon_ids，逐券拆分不在本快照内。
        List<UserCoupon> used = promo.getUsedCoupons();
        if (used == null || used.isEmpty()) {
            return null;
        }
        return used.get(0).getId();
    }

    private BigDecimal settledUnit(PromotionResult promo, OrderItem item) {
        // 规格行：会员价后单价必须按 specId 取，perItemPrice 按 productId 存，
        // 同商品多规格同单时会被后一行覆盖，不能用于规格行
        if (item.getSpecId() != null) {
            Map<Long, BigDecimal> perSpecPrice = promo.getPerSpecPrice();
            BigDecimal specPrice = perSpecPrice == null ? null : perSpecPrice.get(item.getSpecId());
            return specPrice == null ? nz(item.getPrice()) : specPrice;
        }
        Map<Long, BigDecimal> perItemPrice = promo.getPerItemPrice();
        BigDecimal price = perItemPrice == null ? null : perItemPrice.get(item.getProductId());
        return price == null ? nz(item.getPrice()) : price;
    }

    private void addComp(List<OrderItemPromo> comps, String type, Long refId, BigDecimal rawAmount, int itemIndex) {
        BigDecimal amount = rawAmount == null ? ZERO : rawAmount.setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(ZERO) <= 0) {
            return;
        }
        OrderItemPromo comp = new OrderItemPromo();
        comp.setPromoType(type);
        comp.setPromoRefId(refId);
        comp.setDiscountAmount(amount);
        comp.setItemIndex(itemIndex);
        comp.setSortNo(comps.size());
        comps.add(comp);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? ZERO : v;
    }
}
