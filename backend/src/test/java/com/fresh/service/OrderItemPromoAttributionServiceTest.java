package com.fresh.service;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P3-C3 订单行优惠归属快照：只校验归属口径，不触发优惠计算。
 */
class OrderItemPromoAttributionServiceTest {

    private final OrderItemPromoAttributionService service = new OrderItemPromoAttributionService();

    @Test
    @DisplayName("负对照：普通订单行 → NONE / 0 / 无来源单据")
    void normalLineHasNoAttribution() {
        Product p = product(1L, "10.00");
        OrderItem item = item(1L, "10.00", 2);
        PromotionResult promo = promo("0.00", "0.00", Map.of(1L, new BigDecimal("10.00")), List.of());

        List<OrderItemPromo> details = service.attribute(
                List.of(item), List.of(new OrderLine(1L, 2, null)), promo, Map.of(), Map.of(1L, p), Map.of(), "NORMAL");

        assertEquals("NONE", item.getPromoType());
        assertEquals(new BigDecimal("0.00"), item.getDiscountAmount());
        assertNull(item.getPromoRefId());
        assertTrue(details.isEmpty());
    }

    @Test
    @DisplayName("正例：临期折扣行 → NEAR_EXPIRY，promo_ref_id 指向 discount_reminder.id")
    void nearExpiryLinePointsToReminder() {
        Product p = product(1L, "20.00");
        // 临期 7 折：20 → 14，再叠加 9 折会员价 → 12.60
        DiscountReminder dr = reminder(9L, 1L, "14.00");
        OrderItem item = item(1L, "12.60", 1);
        UserCoupon uc = coupon(77L);
        PromotionResult promo = promo("1.40", "5.00", Map.of(1L, new BigDecimal("12.60")), List.of(uc));

        List<OrderItemPromo> details = service.attribute(
                List.of(item), List.of(new OrderLine(1L, 1, null)), promo,
                Map.of(1L, dr), Map.of(1L, p), Map.of(), "NORMAL");

        assertEquals("NEAR_EXPIRY", item.getPromoType());
        assertEquals(9L, item.getPromoRefId());
        // 6.00(临期) + 1.40(会员) + 5.00(券)
        assertEquals(new BigDecimal("12.40"), item.getDiscountAmount());

        assertEquals(3, details.size());
        assertEquals("NEAR_EXPIRY", details.get(0).getPromoType());
        assertEquals(new BigDecimal("6.00"), details.get(0).getDiscountAmount());
        assertEquals(9L, details.get(0).getPromoRefId());
        assertEquals("MEMBER", details.get(1).getPromoType());
        assertEquals(new BigDecimal("1.40"), details.get(1).getDiscountAmount());
        assertEquals("COUPON", details.get(2).getPromoType());
        assertEquals(77L, details.get(2).getPromoRefId());
    }

    @Test
    @DisplayName("秒杀单：活动价即成交价，按差价记 SECKILL")
    void seckillLineRecordsActivitySpread() {
        Product p = product(1L, "20.00");
        OrderItem item = item(1L, "9.90", 2);
        PromotionResult promo = promo("0.00", "0.00", Map.of(1L, new BigDecimal("9.90")), List.of());

        List<OrderItemPromo> details = service.attribute(
                List.of(item), List.of(new OrderLine(1L, 2, new BigDecimal("9.90"))), promo,
                Map.of(), Map.of(1L, p), Map.of(), "SECKILL");

        assertEquals("SECKILL", item.getPromoType());
        assertEquals(new BigDecimal("20.20"), item.getDiscountAmount());
        assertEquals(1, details.size());
        assertEquals("SECKILL", details.get(0).getPromoType());
    }

    @Test
    @DisplayName("券按各行小计比例分摊且合计守恒")
    void couponIsAllocatedByLineSubtotal() {
        Product p1 = product(1L, "30.00");
        Product p2 = product(2L, "10.00");
        OrderItem i1 = item(1L, "30.00", 1);
        OrderItem i2 = item(2L, "10.00", 1);
        PromotionResult promo = promo("0.00", "8.00",
                Map.of(1L, new BigDecimal("30.00"), 2L, new BigDecimal("10.00")),
                List.of(coupon(77L)));

        List<OrderLine> lines = List.of(new OrderLine(1L, 1, null), new OrderLine(2L, 1, null));
        service.attribute(List.of(i1, i2), lines, promo, Map.of(), Map.of(1L, p1, 2L, p2), Map.of(), "NORMAL");

        assertEquals("COUPON", i1.getPromoType());
        assertEquals(new BigDecimal("6.00"), i1.getDiscountAmount());
        assertEquals("COUPON", i2.getPromoType());
        assertEquals(new BigDecimal("2.00"), i2.getDiscountAmount());
        assertEquals(77L, i1.getPromoRefId());
    }

    @Test
    @DisplayName("仅会员价：行归属 MEMBER")
    void memberOnlyLine() {
        Product p = product(1L, "100.00");
        OrderItem item = item(1L, "90.00", 1);
        PromotionResult promo = promo("10.00", "0.00", Map.of(1L, new BigDecimal("90.00")), List.of());

        service.attribute(List.of(item), List.of(new OrderLine(1L, 1, null)), promo,
                Map.of(), Map.of(1L, p), Map.of(), "NORMAL");

        assertEquals("MEMBER", item.getPromoType());
        assertEquals(new BigDecimal("10.00"), item.getDiscountAmount());
        assertNull(item.getPromoRefId());
    }

    @Test
    @DisplayName("预售/盲盒等指定成交价但非秒杀：不强行归因为叠加优惠")
    void explicitPriceButNotSeckillIsNone() {
        Product p = product(1L, "20.00");
        OrderItem item = item(1L, "9.90", 1);
        PromotionResult promo = promo("0.00", "0.00", Map.of(1L, new BigDecimal("9.90")), List.of());

        service.attribute(List.of(item), List.of(new OrderLine(1L, 1, new BigDecimal("9.90"))),
                promo, Map.of(), Map.of(1L, p), Map.of(), "NORMAL");

        assertEquals("NONE", item.getPromoType());
        assertEquals(new BigDecimal("0.00"), item.getDiscountAmount());
    }

    @Test
    @DisplayName("规格行：specId=3 规格价 9.90 + 会员 0.95 → 成交 9.41，行抵扣应为 1.96 而不是 121.96")
    void specLineUsesSpecBasePriceInsteadOfProductPrice() {
        // 商品原价 39.90，规格价 9.90，会员价后 9.41，数量 4，实付 37.64
        Product p = product(1L, "39.90");
        ProductSpec spec = spec(3L, 1L, "9.90");
        OrderItem item = item(1L, "9.41", 4);
        item.setSpecId(3L);
        // 商品挂了临期单（折扣价 30.00），规格行必须跳过 NEAR_EXPIRY
        DiscountReminder dr = reminder(9L, 1L, "30.00");
        PromotionResult promo = new PromotionResult();
        promo.setMemberDiscount(new BigDecimal("1.96"));
        promo.setCouponDiscount(BigDecimal.ZERO);
        promo.setPerItemPrice(Map.of(1L, new BigDecimal("9.41")));
        promo.setPerSpecPrice(Map.of(3L, new BigDecimal("9.41")));
        promo.setUsedCoupons(List.of());

        List<OrderItemPromo> details = service.attribute(
                List.of(item), List.of(new OrderLine(1L, 4, null)), promo,
                Map.of(1L, dr), Map.of(1L, p), Map.of(3L, spec), "NORMAL");

        assertEquals("MEMBER", item.getPromoType());
        // (9.90 - 9.41) * 4 = 1.96
        assertEquals(new BigDecimal("1.96"), item.getDiscountAmount());
        assertNull(item.getPromoRefId());
        assertEquals(1, details.size());
        assertEquals("MEMBER", details.get(0).getPromoType());
        assertEquals(new BigDecimal("1.96"), details.get(0).getDiscountAmount());
    }

    @Test
    @DisplayName("跨店合单子单：按子单券分摊额补写行级 COUPON 归属，合计守恒")
    void groupChildCouponShareIsBackfilledToLines() {
        OrderItemPromoAttributionService svc = new OrderItemPromoAttributionService();
        OrderItemMapper itemMapper = mock(OrderItemMapper.class);
        OrderItemPromoMapper promoMapper = mock(OrderItemPromoMapper.class);
        ReflectionTestUtils.setField(svc, "orderItemMapper", itemMapper);
        ReflectionTestUtils.setField(svc, "orderItemPromoMapper", promoMapper);

        // 子单两行：30.00×2（已归属会员 6.00）+ 10.00×1（无归属）
        OrderItem i1 = item(1L, "30.00", 2);
        i1.setId(101L);
        i1.setDiscountAmount(new BigDecimal("6.00"));
        i1.setPromoType("MEMBER");
        OrderItem i2 = item(2L, "10.00", 1);
        i2.setId(102L);
        i2.setDiscountAmount(new BigDecimal("0.00"));
        i2.setPromoType("NONE");
        when(itemMapper.selectList(any())).thenReturn(List.of(i1, i2));

        // 整组券分摊到本子单 20.00：权重 60:10 → 17.14 / 2.86
        svc.attributeCouponShare(900L, new BigDecimal("20.00"), List.of(coupon(77L)));

        assertEquals("COUPON", i1.getPromoType());
        assertEquals(new BigDecimal("23.14"), i1.getDiscountAmount());
        assertEquals(77L, i1.getPromoRefId());
        assertEquals("COUPON", i2.getPromoType());
        assertEquals(new BigDecimal("2.86"), i2.getDiscountAmount());

        verify(itemMapper, times(2)).updateById(any(OrderItem.class));
        ArgumentCaptor<OrderItemPromo> captor = ArgumentCaptor.forClass(OrderItemPromo.class);
        verify(promoMapper, times(2)).insert(captor.capture());
        assertEquals(900L, captor.getAllValues().get(0).getOrderId());
        assertEquals(101L, captor.getAllValues().get(0).getOrderItemId());
        assertEquals(new BigDecimal("17.14"), captor.getAllValues().get(0).getDiscountAmount());
        assertEquals(new BigDecimal("2.86"), captor.getAllValues().get(1).getDiscountAmount());
        // Σ行分摊 == 子单券分摊额
        assertEquals(new BigDecimal("20.00"), captor.getAllValues().get(0).getDiscountAmount()
                .add(captor.getAllValues().get(1).getDiscountAmount()).setScale(2));
    }

    private static Product product(Long id, String price) {
        Product p = new Product();
        p.setId(id);
        p.setPrice(new BigDecimal(price));
        return p;
    }

    private static OrderItem item(Long productId, String price, int qty) {
        OrderItem oi = new OrderItem();
        oi.setProductId(productId);
        oi.setPrice(new BigDecimal(price));
        oi.setQuantity(qty);
        return oi;
    }

    private static DiscountReminder reminder(Long id, Long productId, String discountPrice) {
        DiscountReminder dr = new DiscountReminder();
        dr.setId(id);
        dr.setProductId(productId);
        dr.setDiscountPrice(new BigDecimal(discountPrice));
        return dr;
    }

    private static ProductSpec spec(Long id, Long productId, String price) {
        ProductSpec spec = new ProductSpec();
        spec.setId(id);
        spec.setProductId(productId);
        spec.setPrice(new BigDecimal(price));
        spec.setStatus(1);
        return spec;
    }

    private static UserCoupon coupon(Long id) {
        UserCoupon uc = new UserCoupon();
        uc.setId(id);
        return uc;
    }

    private static PromotionResult promo(String memberDiscount, String couponDiscount,
                                         Map<Long, BigDecimal> perItemPrice, List<UserCoupon> coupons) {
        PromotionResult r = new PromotionResult();
        r.setMemberDiscount(new BigDecimal(memberDiscount));
        r.setCouponDiscount(new BigDecimal(couponDiscount));
        r.setPerItemPrice(new HashMap<>(perItemPrice));
        r.setUsedCoupons(coupons);
        return r;
    }
}
