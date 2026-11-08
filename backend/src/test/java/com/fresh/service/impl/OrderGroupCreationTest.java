package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fresh.dto.CreateOrderForm;
import com.fresh.dto.DeliveryEligibilityVO;
import com.fresh.dto.OrderGroupVO;
import com.fresh.dto.OrderVO;
import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;
import com.fresh.common.DeliveryMode;
import com.fresh.entity.Address;
import com.fresh.entity.CartItem;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.OrderItem;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.BatchStockService;
import com.fresh.service.BehaviorService;
import com.fresh.service.CouponService;
import com.fresh.service.DeliveryEligibilityService;
import com.fresh.service.LogisticsService;
import com.fresh.service.MemberService;
import com.fresh.service.OrderItemPromoAttributionService;
import com.fresh.service.PromotionService;
import com.fresh.service.StockLogService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 跨店合单：下单按 merchantId 拆子单、券/积分按商品金额分摊（尾差守恒）、单店车保持原单订单行为。
 * 通过 public create() 走真实拆单链路，仅对 Mapper / 外部服务打桩。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OrderGroupCreationTest {

    private static final long USER_ID = 9L;
    private static final long ADDRESS_ID = 1L;
    private static final long MERCHANT_A = 100L;
    private static final long MERCHANT_B = 200L;

    @Mock private OrderMapper orderMapper;
    @Mock private OrderGroupMapper orderGroupMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private ProductMapper productMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private CartItemMapper cartItemMapper;
    @Mock private DeliveryZoneMapper deliveryZoneMapper;
    @Mock private DiscountReminderMapper discountReminderMapper;
    @Mock private PresaleActivityMapper presaleActivityMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private BatchStockService batchStockService;
    @Mock private StockLogService stockLogService;
    @Mock private LogisticsService logisticsService;
    @Mock private PromotionService promotionService;
    @Mock private OrderItemPromoAttributionService orderItemPromoService;
    @Mock private CouponService couponService;
    @Mock private MemberService memberService;
    @Mock private BehaviorService behaviorService;
    @Mock private DeliveryEligibilityService deliveryEligibilityService;
    /** 订单 VO 的「可开票/可赔余量」依赖退款内核，本测试只关心拆单分摊，统一返回 0 */
    @Mock private RefundService refundService;

    @InjectMocks private OrderServiceImpl orderService;

    private final AtomicLong orderIdSeq = new AtomicLong(1000);
    private final AtomicLong itemIdSeq = new AtomicLong(5000);
    private final List<Order> savedOrders = new ArrayList<>();
    private final List<OrderItem> savedItems = new ArrayList<>();

    @BeforeEach
    void setUp() {
        initTable(Order.class);
        initTable(OrderItem.class);
        initTable(Product.class);
        initTable(CartItem.class);
        initTable(PresaleActivity.class);
        initTable(DiscountReminder.class);

        Address address = new Address();
        address.setId(ADDRESS_ID);
        address.setUserId(USER_ID);
        address.setCity("成都市");
        address.setDistrict("锦江区");
        address.setReceiver("张三");
        address.setPhone("13800000000");
        address.setDetail("天府大道 1 号");
        when(addressMapper.selectById(ADDRESS_ID)).thenReturn(address);

        DeliveryZone zone = new DeliveryZone();
        zone.setCity("成都");
        zone.setDeliveryFee(new BigDecimal("2.00"));
        zone.setMinOrderAmount(BigDecimal.ZERO);
        zone.setHalfHourSupported(0);
        when(deliveryZoneMapper.selectList(any())).thenReturn(List.of(zone));

        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_A);
        // 下单前置校验会要求店铺已过审（与商品详情 purchasable 同口径）
        merchant.setAuditStatus("APPROVED");
        merchant.setHalfHourEnabled(0);
        merchant.setDeliveryChannel("SELF");
        when(merchantMapper.selectById(any())).thenReturn(merchant);

        // P0-2：配送资格判定已收口到 DeliveryEligibilityService，本测试只关心拆单/分摊，
        // 固定返回标准配送（距离 2.5km），不依赖门店坐标/营业时段等判定细节。
        DeliveryEligibilityVO eligibility = new DeliveryEligibilityVO();
        eligibility.setMode(DeliveryMode.STANDARD.code());
        eligibility.setModeText(DeliveryMode.STANDARD.label());
        eligibility.setOrderable(true);
        eligibility.setDistanceKm(new BigDecimal("2.50"));
        when(deliveryEligibilityService.evaluate(any(), any(), anyBoolean())).thenReturn(eligibility);

        when(discountReminderMapper.selectList(any())).thenReturn(List.of());
        when(presaleActivityMapper.selectCount(any())).thenReturn(0L);
        when(productMapper.update(isNull(), any())).thenReturn(1);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(logisticsService.listByOrderId(any())).thenReturn(List.of());
        when(refundService.compensableRemaining(anyLong())).thenReturn(BigDecimal.ZERO);

        when(orderMapper.insert(any(Order.class))).thenAnswer(inv -> {
            Order order = inv.getArgument(0);
            order.setId(orderIdSeq.incrementAndGet());
            if (order.getCreatedAt() == null) {
                order.setCreatedAt(LocalDateTime.now());
            }
            savedOrders.add(order);
            return 1;
        });
        when(orderMapper.selectOne(any())).thenAnswer(inv ->
                savedOrders.isEmpty() ? null : savedOrders.get(savedOrders.size() - 1));
        when(orderItemMapper.insert(any(OrderItem.class))).thenAnswer(inv -> {
            OrderItem item = inv.getArgument(0);
            item.setId(itemIdSeq.incrementAndGet());
            savedItems.add(item);
            return 1;
        });
    }

    @Test
    @DisplayName("跨店拆单：A 店 2 件 + B 店 1 件 → 按 merchantId 生成 2 张子单 + 1 条订单组")
    void crossStoreCartSplitsIntoTwoChildOrders() {
        stubProducts(product(1L, MERCHANT_A), product(3L, MERCHANT_A), product(2L, MERCHANT_B));
        Map<Long, BigDecimal> prices = Map.of(
                1L, new BigDecimal("5.00"),
                3L, new BigDecimal("5.00"),
                2L, new BigDecimal("5.00"));
        stubPromotion(prices, null);
        when(cartItemMapper.selectList(any())).thenReturn(List.of(
                cartItem(11L, 1L, 1), cartItem(12L, 3L, 1), cartItem(13L, 2L, 1)));

        OrderGroupVO vo = orderService.create(USER_ID,
                form(List.of(11L, 12L, 13L), List.of(), false));

        assertEquals(2, savedOrders.size(), "跨店购物车应拆成 2 张子单");
        assertEquals(Set.of(MERCHANT_A, MERCHANT_B),
                savedOrders.stream().map(Order::getMerchantId).collect(Collectors.toSet()));
        assertEquals(3, savedItems.size(), "3 件商品应各落一条订单明细");

        Order orderA = savedOrders.stream()
                .filter(o -> MERCHANT_A == o.getMerchantId()).findFirst().orElseThrow();
        Order orderB = savedOrders.stream()
                .filter(o -> MERCHANT_B == o.getMerchantId()).findFirst().orElseThrow();
        long itemsA = savedItems.stream().filter(i -> orderA.getId().equals(i.getOrderId())).count();
        long itemsB = savedItems.stream().filter(i -> orderB.getId().equals(i.getOrderId())).count();
        assertEquals(2, itemsA, "A 店子单应含 2 件商品");
        assertEquals(1, itemsB, "B 店子单应含 1 件商品");

        ArgumentCaptor<OrderGroup> groupCaptor = ArgumentCaptor.forClass(OrderGroup.class);
        verify(orderGroupMapper).insert(groupCaptor.capture());
        OrderGroup group = groupCaptor.getValue();
        assertEquals(2, group.getMerchantCount());
        assertEquals(2, vo.getMerchantCount());

        BigDecimal sumChildPay = vo.getOrders().stream()
                .map(OrderVO::getPayAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, group.getPayAmount().compareTo(sumChildPay),
                "组实付应等于两张子单 pay_amount 之和");

        List<Wrapper<Order>> updates = captureChildUpdates(2);
        for (Wrapper<Order> wrapper : updates) {
            LambdaUpdateWrapper<Order> luw = (LambdaUpdateWrapper<Order>) wrapper;
            assertTrue(luw.getSqlSet().contains("group_no"), luw.getSqlSet());
            assertTrue(luw.getParamNameValuePairs().containsValue(group.getGroupNo()),
                    "每张子单 group_no 应等于组单 groupNo");
        }
    }

    @Test
    @DisplayName("券/积分按商品金额分摊：合计守恒，尾差并入最大子单")
    void couponAndPointsAllocatedWithRemainder() {
        stubProducts(product(1L, MERCHANT_A), product(2L, MERCHANT_B));
        Map<Long, BigDecimal> prices = Map.of(
                1L, new BigDecimal("6.99"),
                2L, new BigDecimal("4.99"));

        PromotionResult groupPromo = new PromotionResult();
        groupPromo.setProductTotal(new BigDecimal("11.98"));
        groupPromo.setMemberDiscount(BigDecimal.ZERO);
        groupPromo.setCouponDiscount(new BigDecimal("10.00"));
        groupPromo.setPointsUsed(100);
        groupPromo.setPointsDiscount(new BigDecimal("3.33"));
        groupPromo.setPayable(new BigDecimal("-1.35"));
        groupPromo.setPerItemPrice(new LinkedHashMap<>(prices));
        UserCoupon coupon = new UserCoupon();
        coupon.setId(77L);
        groupPromo.setUsedCoupons(List.of(coupon));
        stubPromotion(prices, groupPromo);

        when(cartItemMapper.selectList(any())).thenReturn(List.of(
                cartItem(21L, 1L, 1), cartItem(22L, 2L, 1)));

        OrderGroupVO vo = orderService.create(USER_ID,
                form(List.of(21L, 22L), List.of(77L), true));

        assertEquals(2, vo.getOrders().size());
        OrderVO bigger = vo.getOrders().stream()
                .max(Comparator.comparing(OrderVO::getTotalAmount)).orElseThrow();
        OrderVO smaller = vo.getOrders().stream()
                .min(Comparator.comparing(OrderVO::getTotalAmount)).orElseThrow();

        BigDecimal couponSum = vo.getOrders().stream()
                .map(OrderVO::getCouponDiscount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, couponSum.compareTo(new BigDecimal("10.00")), "券分摊合计应等于 10.00");
        // 按 6.99:4.99 比例先分 5.84 / 4.17，多出的 0.01 从最大子单扣回，尾差归最大子单
        assertEquals(0, bigger.getCouponDiscount().compareTo(new BigDecimal("5.83")));
        assertEquals(0, smaller.getCouponDiscount().compareTo(new BigDecimal("4.17")));

        int pointsSum = vo.getOrders().stream()
                .map(OrderVO::getPointsUsed).reduce(0, Integer::sum);
        assertEquals(100, pointsSum, "积分数量分摊无遗漏");
        assertEquals(59, bigger.getPointsUsed(), "积分向下取整的尾差并入最大子单");

        BigDecimal pointsDiscountSum = vo.getOrders().stream()
                .map(OrderVO::getPointsDiscount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, pointsDiscountSum.compareTo(new BigDecimal("3.33")), "积分抵扣合计应为 3.33");
        assertEquals(0, bigger.getPointsDiscount().compareTo(new BigDecimal("1.94")));

        for (OrderVO child : vo.getOrders()) {
            BigDecimal expected = child.getTotalAmount().add(child.getFreightAmount())
                    .subtract(child.getCouponDiscount()).subtract(child.getPointsDiscount());
            assertEquals(0, child.getPayAmount().compareTo(expected),
                    "子单实付 = 商品总额 + 运费 - 分摊券 - 分摊积分");
        }

        ArgumentCaptor<OrderGroup> groupCaptor = ArgumentCaptor.forClass(OrderGroup.class);
        verify(orderGroupMapper).insert(groupCaptor.capture());
        OrderGroup group = groupCaptor.getValue();
        assertEquals(2, group.getMerchantCount());
        assertEquals(0, group.getCouponDiscount().compareTo(new BigDecimal("10.00")));
        assertEquals(100, group.getPointsUsed());
        assertEquals(0, group.getPointsDiscount().compareTo(new BigDecimal("3.33")));
        BigDecimal sumChildPay = vo.getOrders().stream()
                .map(OrderVO::getPayAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, group.getPayAmount().compareTo(sumChildPay));
    }

    @Test
    @DisplayName("单店车不回归：沿用原下单路径，只建 1 张订单且不落订单组")
    void singleStoreCartKeepsOriginalPath() {
        stubProducts(product(1L, MERCHANT_A), product(3L, MERCHANT_A));
        Map<Long, BigDecimal> prices = Map.of(
                1L, new BigDecimal("6.99"),
                3L, new BigDecimal("5.00"));
        stubPromotion(prices, null);
        when(cartItemMapper.selectList(any())).thenReturn(List.of(
                cartItem(31L, 1L, 1), cartItem(32L, 3L, 1)));

        OrderGroupVO vo = orderService.create(USER_ID,
                form(List.of(31L, 32L), List.of(), false));

        assertEquals(1, savedOrders.size(), "单店购物车只生成 1 张订单");
        verify(orderGroupMapper, never()).insert(any(OrderGroup.class));
        assertEquals(1, vo.getMerchantCount());
        assertEquals(1, vo.getOrders().size());
        assertEquals(vo.getOrderNo(), vo.getGroupNo(), "单店组号应等于自身订单号");

        List<Wrapper<Order>> updates = captureChildUpdates(1);
        LambdaUpdateWrapper<Order> luw = (LambdaUpdateWrapper<Order>) updates.get(0);
        assertTrue(luw.getSqlSet().contains("group_no"), luw.getSqlSet());
        assertTrue(luw.getParamNameValuePairs().containsValue(vo.getOrderNo()),
                "单店订单 group_no 应回写为自身订单号");
    }

    @Test
    @DisplayName("组内券/积分只在最大子单核销")
    void couponAndPointsMarkedOnLargestChildOnly() {
        stubProducts(product(1L, MERCHANT_A), product(2L, MERCHANT_B));
        Map<Long, BigDecimal> prices = Map.of(
                1L, new BigDecimal("6.99"),
                2L, new BigDecimal("4.99"));
        PromotionResult groupPromo = new PromotionResult();
        groupPromo.setProductTotal(new BigDecimal("11.98"));
        groupPromo.setMemberDiscount(BigDecimal.ZERO);
        groupPromo.setCouponDiscount(new BigDecimal("10.00"));
        groupPromo.setPointsUsed(100);
        groupPromo.setPointsDiscount(new BigDecimal("3.33"));
        groupPromo.setPayable(new BigDecimal("-1.35"));
        groupPromo.setPerItemPrice(new LinkedHashMap<>(prices));
        UserCoupon coupon = new UserCoupon();
        coupon.setId(77L);
        groupPromo.setUsedCoupons(List.of(coupon));
        stubPromotion(prices, groupPromo);

        when(cartItemMapper.selectList(any())).thenReturn(List.of(
                cartItem(41L, 1L, 1), cartItem(42L, 2L, 1)));

        orderService.create(USER_ID, form(List.of(41L, 42L), List.of(77L), true));

        Order largest = savedOrders.stream()
                .max(Comparator.comparing(Order::getTotalAmount)).orElseThrow();
        Order other = savedOrders.stream()
                .filter(o -> !o.getId().equals(largest.getId())).findFirst().orElseThrow();

        verify(couponService, times(1)).markUsed(eq(77L), anyString());
        verify(couponService).markUsed(77L, largest.getOrderNo());
        verify(memberService).spendPoints(USER_ID, 100, largest.getOrderNo());
        verify(couponService, never()).markUsed(eq(77L), eq(other.getOrderNo()));
    }

    // ------------------------------------------------------------------

    private void initTable(Class<?> entity) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
    }

    private void stubProducts(Product... products) {
        List<Product> all = List.of(products);
        when(productMapper.selectBatchIds(any())).thenAnswer(inv -> {
            Collection<?> ids = inv.getArgument(0);
            return all.stream().filter(p -> ids.contains(p.getId())).toList();
        });
    }

    /**
     * 组路径的 calculate（带券）返回分摊总额；子单自身的 calculate（券为空/null）返回无优惠结果，
     * 避免按店重复算券。
     */
    private void stubPromotion(Map<Long, BigDecimal> prices, PromotionResult groupPromo) {
        when(promotionService.calculate(anyLong(), anyList(), Mockito.<List<Long>>any(), anyBoolean()))
                .thenAnswer(inv -> {
                    List<PromotionLine> lines = inv.getArgument(1);
                    Object couponIds = inv.getArgument(2);
                    boolean groupCall = couponIds instanceof List<?> list && !list.isEmpty();
                    return groupCall ? groupPromo : plainPromotion(lines, prices);
                });
    }

    private PromotionResult plainPromotion(List<PromotionLine> lines, Map<Long, BigDecimal> prices) {
        PromotionResult result = new PromotionResult();
        BigDecimal total = BigDecimal.ZERO;
        Map<Long, BigDecimal> perItemPrice = new LinkedHashMap<>();
        for (PromotionLine line : lines) {
            BigDecimal price = prices.get(line.getProductId());
            int quantity = line.getQuantity() == null ? 1 : line.getQuantity();
            total = total.add(price.multiply(BigDecimal.valueOf(quantity)));
            perItemPrice.put(line.getProductId(), price);
        }
        result.setProductTotal(total);
        result.setMemberDiscount(BigDecimal.ZERO);
        result.setCouponDiscount(BigDecimal.ZERO);
        result.setPointsUsed(0);
        result.setPointsDiscount(BigDecimal.ZERO);
        result.setPayable(total);
        result.setPerItemPrice(perItemPrice);
        result.setUsedCoupons(new ArrayList<>());
        return result;
    }

    @SuppressWarnings("unchecked")
    private List<Wrapper<Order>> captureChildUpdates(int expected) {
        ArgumentCaptor<Wrapper<Order>> captor = ArgumentCaptor.forClass((Class) Wrapper.class);
        verify(orderMapper, times(expected)).update(isNull(), captor.capture());
        return captor.getAllValues();
    }

    private CreateOrderForm form(List<Long> cartItemIds, List<Long> couponIds, boolean usePoints) {
        CreateOrderForm form = new CreateOrderForm();
        form.setAddressId(ADDRESS_ID);
        form.setCartItemIds(cartItemIds);
        form.setCouponIds(couponIds);
        form.setUsePoints(usePoints);
        return form;
    }

    private CartItem cartItem(Long id, Long productId, int quantity) {
        CartItem item = new CartItem();
        item.setId(id);
        item.setUserId(USER_ID);
        item.setProductId(productId);
        item.setQuantity(quantity);
        item.setChecked(1);
        return item;
    }

    private Product product(Long id, Long merchantId) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(merchantId);
        product.setName("测试商品" + id);
        product.setStatus(1);
        product.setStock(100);
        return product;
    }
}
