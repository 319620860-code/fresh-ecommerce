package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.CreateOrderForm;
import com.fresh.dto.DispatchMapVO;
import com.fresh.dto.OrderItemVO;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;
import com.fresh.dto.RefundLine;
import com.fresh.entity.Address;
import com.fresh.entity.CartItem;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Invoice;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.OrderRefundItem;
import com.fresh.entity.Payment;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.entity.Rider;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.InvoiceMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantSettlementMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundItemMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.GeoService;
import com.fresh.service.LogisticsService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.OrderService;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.StockLogService;
import com.fresh.service.BatchStockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;
import com.fresh.service.PromotionService;
import com.fresh.service.BehaviorService;
import com.fresh.service.CouponService;
import com.fresh.service.MemberService;
import com.fresh.service.NotificationService;
import org.springframework.scheduling.annotation.Scheduled;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class OrderServiceImpl implements OrderService {

    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private PresaleActivityMapper presaleActivityMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private AddressMapper addressMapper;
    @Autowired
    private CartItemMapper cartItemMapper;
    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;
    @Autowired
    private DiscountReminderMapper discountReminderMapper;
    @Autowired
    private ParticipationCleaner participationCleaner;

    @Autowired
    private StockLogService stockLogService;

    @Autowired
    private BatchStockService batchStockService;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private LogisticsService logisticsService;

    @Autowired
    private GeoService geoService;

    @Autowired
    private RiderMapper riderMapper;

    @Autowired
    private SalesDailyMapper salesDailyMapper;

    @Autowired
    private PromotionService promotionService;
    @Autowired
    private CouponService couponService;
    @Autowired
    private MemberService memberService;
    @Autowired
    private BehaviorService behaviorService;
    @Autowired
    private NotificationService notificationService;

    @Autowired
    private OrderRefundMapper orderRefundMapper;
    @Autowired
    private OrderRefundItemMapper orderRefundItemMapper;
    @Autowired
    private MerchantSettlementMapper merchantSettlementMapper;
    @Autowired
    private InvoiceMapper invoiceMapper;
    @Autowired
    private MerchantFundService merchantFundService;

    /** 下单频控：用户级「最近下单时间戳」，间隔 < 10s 拒绝，防脚本/黄牛刷单 */
    private static final ConcurrentHashMap<Long, Long> LAST_ORDER_AT = new ConcurrentHashMap<>();

    /**
     * P1-2：定时淘汰过期的下单频控记录，避免长期运行内存无限增长。
     * 该 Map 仅在「最近一次成功下单」语义下有意义（秒级窗口），超过保留期的条目可安全清除。
     */
    @Scheduled(fixedDelay = 600000)
    public void pruneStaleOrderMarks() {
        long threshold = System.currentTimeMillis() - 10 * 60 * 1000L;
        LAST_ORDER_AT.entrySet().removeIf(e -> e.getValue() < threshold);
    }

    /** 订单支付超时时间（分钟），超时自动取消 */
    @Value("${order.timeout.minutes:30}")
    private long timeoutMinutes;

    /** 满额免运费门槛（元）：订单总额达到该值免运费；<=0 表示不启用 */
    @Value("${order.free.freight.threshold:0}")
    private BigDecimal freeFreightThreshold;

    /** 同一用户下单最小间隔（秒）：0 表示关闭频控 */
    @Value("${order.throttle.seconds:10}")
    private long orderThrottleSeconds;

    /**
     * 售后窗口（天）：已完成订单自收货时间起 N 天内仍可申请退款；<=0 关闭。
     * P1-2：修复「确认收货后退款入口永久关闭」——生鲜收货后才发现变质的场景无补救通道。
     */
    @Value("${refund.after-sale-days:7}")
    private int afterSaleDays;

    @Override
    @Transactional
    public OrderVO create(Long userId, CreateOrderForm form) {
        if (form.getAddressId() == null) {
            throw new BizException("请选择收货地址");
        }

        // 1. 组装购买行（productId + quantity + 当前成交价）
        List<OrderLine> lines = new ArrayList<>();
        List<Long> cartItemIdsToClear = new ArrayList<>();
        if (form.getProductId() != null && form.getQuantity() != null) {
            // 直接购买
            lines.add(new OrderLine(form.getProductId(), form.getQuantity(), null)); // price 由 createFromLines 计算
        } else {
            // 购物车结算：指定条目或全部选中条目
            LambdaQueryWrapper<CartItem> wrapper = new LambdaQueryWrapper<CartItem>()
                    .eq(CartItem::getUserId, userId);
            if (form.getCartItemIds() != null && !form.getCartItemIds().isEmpty()) {
                wrapper.in(CartItem::getId, form.getCartItemIds());
            } else {
                wrapper.eq(CartItem::getChecked, 1);
            }
            List<CartItem> cartItems = cartItemMapper.selectList(wrapper);
            if (cartItems.isEmpty()) {
                throw new BizException("请先选择要结算的商品");
            }
            for (CartItem ci : cartItems) {
                lines.add(new OrderLine(ci.getProductId(), ci.getQuantity(), null));
                cartItemIdsToClear.add(ci.getId());
            }
        }

        // 2. 统一下单（透传用户期望配送时间、优惠券、积分抵扣）
        // 下单频控：同一用户 minInterval 内仅允许下一单，防脚本 / 黄牛刷单。
        // 只在「成功下单」后记录时间戳：地址/库存/优惠券等校验失败不应占用窗口，
        // 否则用户点错一次会被无谓锁定 10 秒（原先 put 在创建订单之前，属缺陷）。
        long throttleMs = orderThrottleSeconds * 1000L;
        if (throttleMs > 0) {
            Long lastOrder = LAST_ORDER_AT.get(userId);
            if (lastOrder != null && System.currentTimeMillis() - lastOrder < throttleMs) {
                throw new BizException("下单过于频繁，请 " + orderThrottleSeconds + " 秒后再试");
            }
        }
        List<Long> couponIds = form.getCouponIds() != null && !form.getCouponIds().isEmpty()
                ? form.getCouponIds()
                : (form.getCouponId() != null ? List.of(form.getCouponId()) : List.of());
        OrderVO order = createFromLines(userId, form.getAddressId(), lines, form.getRemark(),
                "NORMAL", null, form.getDeliveryDate(), form.getDeliverySlot(),
                couponIds, form.getUsePoints());
        if (throttleMs > 0) {
            LAST_ORDER_AT.put(userId, System.currentTimeMillis());
        }

        // 3. 清理已结算的购物车条目
        if (!cartItemIdsToClear.isEmpty()) {
            cartItemMapper.deleteBatchIds(cartItemIdsToClear);
        }
        return order;
    }

    @Override
    @Transactional
    public OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark) {
        return createFromLines(userId, addressId, lines, remark, "NORMAL", null);
    }

    @Override
    @Transactional
    public OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                                   String orderType, LocalDateTime expectedDeliveryTime) {
        return createFromLines(userId, addressId, lines, remark, orderType, expectedDeliveryTime, null, null, null, false);
    }

    @Override
    @Transactional
    public OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                                   String orderType, LocalDateTime expectedDeliveryTime,
                                   LocalDate deliveryDate, String deliverySlot) {
        return createFromLines(userId, addressId, lines, remark, orderType, expectedDeliveryTime, deliveryDate, deliverySlot, null, false);
    }

    @Override
    @Transactional
    public OrderVO createFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                                   String orderType, LocalDateTime expectedDeliveryTime,
                                   LocalDate deliveryDate, String deliverySlot,
                                   List<Long> couponIds, Boolean usePoints) {
        if (addressId == null) {
            throw new BizException("请选择收货地址");
        }
        Address address = addressMapper.selectById(addressId);
        if (address == null || !address.getUserId().equals(userId)) {
            throw new BizException("收货地址不存在");
        }
        if (lines == null || lines.isEmpty()) {
            throw new BizException("订单商品不能为空");
        }

        // 1. 查商品（用于库存 / 预售 / 冷链校验）
        List<Long> productIds = lines.stream().map(OrderLine::productId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        Map<Long, DiscountReminder> discountMap = activeDiscounts(productIds);

        // 1.5 促销计算（会员价 / 优惠券 / 积分抵扣）——下单与结算预览的单一真相来源
        List<PromotionLine> promoLines = lines.stream().map(l -> {
            PromotionLine pl = new PromotionLine();
            pl.setProductId(l.productId());
            pl.setQuantity(l.quantity());
            pl.setPrice(l.price()); // 秒杀/预售指定成交价透传，避免被会员价重算覆盖
            return pl;
        }).toList();
        PromotionResult promo = promotionService.calculate(userId, promoLines, couponIds, Boolean.TRUE.equals(usePoints));
        BigDecimal total = promo.getProductTotal();

        boolean needColdChain = false;
        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderLine line : lines) {
            Product p = productMap.get(line.productId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                throw new BizException("商品不存在或已下架");
            }
            // 预售中的商品禁止普通购买：预售须走「产地预售」预约流程（到期统一发货）。
            // 仅拦截普通下单（NORMAL / 秒杀等），放行预售预约本身（orderType=PRESALE）
            if (!"PRESALE".equals(orderType)) {
                Long presaleCount = presaleActivityMapper.selectCount(new LambdaQueryWrapper<PresaleActivity>()
                        .eq(PresaleActivity::getProductId, p.getId())
                        .gt(PresaleActivity::getEndTime, LocalDateTime.now()));
                if (presaleCount != null && presaleCount > 0) {
                    throw new BizException("「" + p.getName() + "」正在预售中，请前往「产地预售」频道预约购买");
                }
            }
            int qty = line.quantity() == null || line.quantity() < 1 ? 1 : line.quantity();
            if (p.getStock() == null || p.getStock() < qty) {
                throw new BizException("「" + p.getName() + "」库存不足（当前库存 " + (p.getStock() == null ? 0 : p.getStock()) + "）");
            }
            if (Integer.valueOf(1).equals(p.getColdChainRequired())) {
                needColdChain = true;
            }
            OrderItem oi = new OrderItem();
            oi.setProductId(p.getId());
            oi.setProductName(p.getName());
            oi.setProductImage(p.getMainImage());
            oi.setPrice(promo.getPerItemPrice().get(p.getId()));
            oi.setQuantity(qty);
            oi.setFreshnessLevel(p.getFreshnessLevel());
            orderItems.add(oi);
        }

        // 2. 冷链配送区域限制：含冷链商品但地址不在冷链覆盖区 → 拦截
        if (needColdChain && !Integer.valueOf(1).equals(address.getInColdZone())) {
            throw new BizException("订单含冷链商品，当前收货地址不在冷链配送覆盖区域，请更换地址");
        }

        // 2.5 库存预占（乐观锁：原子扣减，防超卖；任一商品不足则整单回滚，取消/超时会回补）
        String orderNo = generateOrderNo();
        // 先按商品对齐一次批次存量（同一商品多行时不能逐行对齐：商品库存已扣、批次未扣会误判为"批次多出"）
        for (Product p : productMap.values()) {
            batchStockService.ensureBatches(p);
        }
        for (OrderItem oi : orderItems) {
            int deducted = productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, oi.getProductId())
                    .ge(Product::getStock, oi.getQuantity())
                    .setSql("stock = stock - " + oi.getQuantity()));
            if (deducted == 0) {
                throw new BizException("「" + oi.getProductName() + "」库存不足，下单失败");
            }
            // 记账：下单预占出库
            stockLogService.record(oi.getProductId(), -oi.getQuantity(), "ORDER_RESERVE",
                    orderNo, "下单预占库存", userId);
        }

        // 2.6 优惠核销：券核销 + 积分扣减（订单号已生成，CAS 保证不重复用券/扣积分）
        if (promo.getUsedCoupons() != null) {
            for (com.fresh.entity.UserCoupon uc : promo.getUsedCoupons()) {
                couponService.markUsed(uc.getId(), orderNo);
            }
        }
        if (promo.getPointsUsed() != null && promo.getPointsUsed() > 0) {
            memberService.spendPoints(userId, promo.getPointsUsed(), orderNo);
        }

        // 3. 计算运费（按收货地址城市匹配配送区域；含起送价校验）
        BigDecimal freight = calcFreight(address, total);

        // 3.5 半小时达判定：商家已开通 + 当前在营业时段 + 收货地址在门店覆盖区
        //     命中则订单标记 HALF_HOUR 并计算预计送达时间（拣货 5 分钟 + 配送 25 分钟）
        Long merchantId = productMap.values().iterator().next().getMerchantId();
        String deliveryMode = "STANDARD";
        LocalDateTime expectedArrivalTime = null;
        // R-02：预售订单走「产地预售·到期统一发货」，不享受半小时达即时拣货配送，
        // 故半小时达资格判定的同时必须排除 PRESALE 类型（否则支付后会被 autoPickup 提前发货）。
        if (!"PRESALE".equals(orderType) && halfHourEligible(merchantId, address)) {
            deliveryMode = "HALF_HOUR";
            expectedArrivalTime = LocalDateTime.now().plusMinutes(30);
        }

        // 3.6 地理围栏 + 骑手就近调度 + 简化 ETA（论文 4.4）
        // 门店与收货地址均有坐标时，校验直线距离是否落在配送半径内；越界则拦截。
        Merchant merchant = merchantMapper.selectById(merchantId);
        double distanceKm = -1;
        if (merchant != null && merchant.getLatitude() != null && merchant.getLongitude() != null
                && address.getLatitude() != null && address.getLongitude() != null) {
            distanceKm = geoService.haversine(
                    merchant.getLatitude().doubleValue(), merchant.getLongitude().doubleValue(),
                    address.getLatitude().doubleValue(), address.getLongitude().doubleValue());
            BigDecimal radius = merchant.getDeliveryRadiusKm();
            if (radius != null && radius.doubleValue() > 0
                    && !geoService.withinRadius(distanceKm, radius.doubleValue())) {
                throw new BizException("收货地址超出本店配送范围（地理围栏）：直线距离约 "
                        + Math.round(distanceKm) + " km，超过配送半径 " + radius + " km，请更换收货地址或联系商家。");
            }
        }
        // 就近调度最近空闲骑手，并估算 ETA（坐标缺失时跳过，不影响下单）
        Long riderId = null;
        String riderName = null;
        Integer etaMinutes = null;
        if (distanceKm >= 0 && address.getLatitude() != null && address.getLongitude() != null) {
            List<Rider> idleRiders = riderMapper.selectList(new LambdaQueryWrapper<Rider>()
                    .eq(Rider::getMerchantId, merchantId).eq(Rider::getStatus, "IDLE"));
            Rider rider = geoService.nearestRider(idleRiders,
                    address.getLatitude().doubleValue(), address.getLongitude().doubleValue());
            if (rider != null) {
                riderId = rider.getId();
                riderName = rider.getName();
            }
            etaMinutes = geoService.etaMinutes(distanceKm, "HALF_HOUR".equals(deliveryMode));
            if (!"HALF_HOUR".equals(deliveryMode)) {
                // 标准配送：用估算 ETA 给出预计送达时间（半小时达沿用 30 分钟规则）
                expectedArrivalTime = LocalDateTime.now().plusMinutes(etaMinutes);
            }
        }
        // 预售订单：预计送达时间取活动「发货时间」，不显示普通配送 ETA（R-02 一致性）
        if ("PRESALE".equals(orderType) && expectedDeliveryTime != null) {
            expectedArrivalTime = expectedDeliveryTime;
        }

        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setMerchantId(merchantId);
        order.setAddressId(addressId);
        order.setTotalAmount(total);
        order.setFreightAmount(freight);
        order.setCouponId(promo.getUsedCoupons().isEmpty() ? null : promo.getUsedCoupons().get(0).getId());
        order.setCouponIds(promo.getUsedCoupons().isEmpty() ? null
                : promo.getUsedCoupons().stream().map(uc -> String.valueOf(uc.getId()))
                        .collect(Collectors.joining(",")));
        order.setCouponDiscount(promo.getCouponDiscount());
        order.setMemberDiscount(promo.getMemberDiscount());
        order.setPointsUsed(promo.getPointsUsed());
        order.setPointsDiscount(promo.getPointsDiscount());
        order.setDiscountAmount(promo.getCouponDiscount().add(promo.getMemberDiscount()).add(promo.getPointsDiscount()));
        order.setPayAmount(promo.getPayable().add(freight));
        order.setStatus("CREATED");
        order.setOrderType(orderType == null || orderType.isBlank() ? "NORMAL" : orderType);
        order.setExpectedDeliveryTime(expectedDeliveryTime);
        order.setDeliveryType(needColdChain ? "COLD_CHAIN" : "NORMAL");
        order.setDeliveryMode(deliveryMode);
        order.setExpectedArrivalTime(expectedArrivalTime);
        order.setDeliveryDistanceKm(distanceKm >= 0
                ? BigDecimal.valueOf(Math.round(distanceKm * 100.0) / 100.0) : null);
        order.setEtaMinutes(etaMinutes);
        order.setRiderId(riderId);
        order.setRiderName(riderName);
        order.setReceiverName(address.getReceiver());
        order.setReceiverPhone(address.getPhone());
        order.setReceiverAddress(buildFullAddress(address));
        order.setRemark(remark);
        // 用户期望配送时间（null 表示尽快送达，不限制时段）
        order.setDeliveryDate(deliveryDate);
        order.setDeliverySlot(deliverySlot);
        orderMapper.insert(order);

        for (OrderItem oi : orderItems) {
            oi.setOrderId(order.getId());
        }
        orderItems.forEach(orderItemMapper::insert);

        // 2.7 批次分配（FEFO）：订单行落库后再扣批次，记录"哪一行用了哪些批次"
        for (OrderItem oi : orderItems) {
            batchStockService.deductForOrder(oi.getProductId(), oi.getQuantity(),
                    order.getId(), oi.getId());
        }

        // 行为埋点：下单行为（用于个性化推荐；埋点为旁路能力，失败不影响订单）
        try {
            for (OrderItem oi : orderItems) {
                behaviorService.record(userId, oi.getProductId(), "ORDER", "order");
            }
        } catch (Exception ignored) {
            // 静默
        }

        return detailByOrderNo(userId, order.getOrderNo());
    }

    @Override
    public Page<OrderVO> pageByUser(Long userId, String status, String orderNo, long page, long size) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .orderByDesc(Order::getCreatedAt);
        if (status != null && !status.isBlank()) {
            wrapper.eq(Order::getStatus, status);
        }
        if (orderNo != null && !orderNo.isBlank()) {
            wrapper.eq(Order::getOrderNo, orderNo);
        }
        Page<Order> orderPage = orderMapper.selectPage(new Page<>(page, size), wrapper);
        List<Order> records = orderPage.getRecords();
        if (records.isEmpty()) {
            return new Page<>(orderPage.getCurrent(), orderPage.getSize(), orderPage.getTotal());
        }
        List<Long> orderIds = records.stream().map(Order::getId).toList();
        Map<Long, List<OrderItem>> itemMap = orderItemMapper.selectList(
                        new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));

        Page<OrderVO> voPage = new Page<>(orderPage.getCurrent(), orderPage.getSize(), orderPage.getTotal());
        voPage.setRecords(records.stream().map(o -> {
            OrderVO vo = toVO(o);
            vo.setItems((itemMap.getOrDefault(o.getId(), List.of())).stream().map(this::toItemVO).toList());
            return vo;
        }).toList());
        return voPage;
    }

    @Override
    public OrderVO detailByOrderNo(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        OrderVO vo = toVO(order);
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        vo.setItems(items.stream().map(this::toItemVO).toList());
        return vo;
    }

    @Override
    @Transactional
    public void cancel(Long userId, String orderNo, String reason) {
        Order order = getOwned(userId, orderNo);
        String reasonText = reason == null || reason.isBlank() ? "用户取消" : reason.trim();
        // 待支付：走原取消逻辑（回补库存/释放名额，无资金动作）
        if ("CREATED".equals(order.getStatus())) {
            doCancel(order, reasonText);
            return;
        }
        // P1-3：已支付未发货 → 取消即原路退款（复用退款执行核心，原子回退全部资产）。
        // 已发货（shipTime 非空）或已开始拣货的订单不允许用户直接取消，需走退款申请由商家审核。
        if ("PAID".equals(order.getStatus()) && order.getShipTime() == null && !pickingStarted(order)) {
            cancelPaidUnshipped(order, reasonText);
            return;
        }
        throw new BizException("仅待支付或已支付未发货订单可取消，已发货订单请申请退款");
    }

    /**
     * 商家主动取消（P2-1 缺货关单）：与用户取消共用原子核心，三条路径（用户/商家/系统）
     * 行为一致——待支付直接取消，已支付未发货取消即原路退款，已发货拒绝转退款审核。
     */
    @Override
    @Transactional
    public void merchantCancel(Long merchantId, String orderNo, String reason) {
        // 数据隔离：订单须属于本店（merchantDetail 内部已校验 merchantId）
        merchantDetail(merchantId, orderNo);
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        String reasonText = reason == null || reason.isBlank()
                ? "商家取消（缺货/无法履约）" : reason.trim();
        if ("CREATED".equals(order.getStatus())) {
            // 未支付：直接取消，回补预占库存与名额，无资金动作
            doCancel(order, "商家取消：" + reasonText);
            notificationService.create(order.getUserId(), "ORDER", "订单已取消",
                    "您有一笔尚未支付的订单已被商家取消，原因：" + reasonText + "。库存已释放，可重新下单。",
                    "MERCHANT_CANCEL:" + order.getOrderNo(), "/order/" + order.getOrderNo());
            return;
        }
        // 已支付未发货：取消即原路退款，复用退款执行核心（含资产全回退）。
        // 与用户自主取消的差异：商家自己最清楚能否履约（缺货/商品报废），
        // 因此不校验「是否已开始拣货」，只以 shipTime 为硬闸门——货一旦发出就不能撤。
        if ("PAID".equals(order.getStatus()) && order.getShipTime() == null) {
            cancelPaidUnshipped(order, "商家取消：" + reasonText,
                    "商家主动关单（缺货/无法履约），原路退款");
            return;
        }
        throw new BizException("已发货或已开始拣货的订单不可直接取消，请引导用户申请退款后审核");
    }

    /** 是否已开始拣货（存在「拣货中/已打包」轨迹节点）——拣货中的订单不让用户直接取消 */
    private boolean pickingStarted(Order order) {
        try {
            return logisticsService.listByOrderId(order.getId()).stream()
                    .anyMatch(t -> t.getNode() != null
                            && (t.getNode().contains("拣货") || t.getNode().contains("打包")));
        } catch (Exception e) {
            // 轨迹查询失败不阻断主流程：保守起见按未拣货处理（shipTime 仍是硬闸门）
            return false;
        }
    }

    /**
     * 已支付未发货订单的用户自主取消（P1-3）：CAS 抢占 → 支付单置已退款 → 全套资产回退。
     * 与商家审核退款共用 {@link #executeRefundCore}，保证两条退款路径行为一致。
     */
    private void cancelPaidUnshipped(Order order, String reason) {
        cancelPaidUnshipped(order, reason, "用户取消未发货订单，原路退款");
    }

    /**
     * 已支付未发货的取消核心（用户自主取消 P1-3 / 商家主动关单 P2-1 共用）：
     * CAS 抢占（PAID 且未发货）→ 订单置取消并标记已退款 → 复用退款执行核心回退全部资产。
     *
     * @param auditRemark 写入 refund_audit_remark 的说明，区分操作来源（用户/商家）
     */
    private void cancelPaidUnshipped(Order order, String reason, String auditRemark) {
        String refundNo = genRefundNo();
        // R-01：取消即退款的金额按「剩余可退」计算——同一订单可能先做过部分退款，
        // 按全量实付再退一次会超出累计实付额（资损）。无剩余可退时拒绝取消。
        BigDecimal refundAmount = nz(order.getPayAmount())
                .subtract(nz(order.getPartialRefundAmount())).max(BigDecimal.ZERO);
        if (refundAmount.signum() <= 0) {
            throw new BizException("该订单已无可退金额，无需取消");
        }
        LocalDateTime now = LocalDateTime.now();
        // CAS：仅 PAID 且未发货（shipTime 为空）才允许取消，防与发货/退款审核并发双扣
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "PAID")
                .isNull(Order::getShipTime)
                .set(Order::getStatus, "CANCELLED")
                .set(Order::getCancelReason, reason)
                .set(Order::getRefundStatus, "REFUNDED")
                .set(Order::getRefundNo, refundNo)
                .set(Order::getRefundAmount, refundAmount)
                .set(Order::getRefundReason, reason)
                .set(Order::getRefundApplyTime, now)
                .set(Order::getRefundTime, now)
                .set(Order::getRefundAuditRemark, auditRemark));
        if (rows == 0) {
            throw new BizException("订单状态已变更（可能已发货或已退款），请刷新后重试");
        }
        // 复用退款执行核心：支付单置已退款 + 库存/名额/券/积分/销量回退
        executeRefundCore(order, refundNo, refundAmount, now, reason);
    }

    /**
     * 系统取消（订单超时未支付自动取消等场景，无用户归属校验）。
     * 与用户取消走同一套原子逻辑，保证两条路径行为一致、可重复执行不双倍回补。
     */
    @Override
    @Transactional
    public void systemCancel(String orderNo, String reason) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !"CREATED".equals(order.getStatus())) {
            // 已取消/已支付/不存在：无需处理（幂等）
            return;
        }
        doCancel(order, reason == null || reason.isBlank() ? "系统取消" : reason);
    }

    /**
     * 取消订单的原子核心：
     * 1) CAS 抢占状态（仅 CREATED → CANCELLED 成功才继续），从根上杜绝与支付回调、
     *    超时任务的并发竞态导致「库存双倍回补 / 已支付订单被误取消」；
     * 2) 关联待支付单置 FAILED（支付确认的 CAS 据此拒绝）；
     * 3) 回补预占库存 + 释放秒杀/预售参与名额。
     */
    private void doCancel(Order order, String reason) {
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "CREATED")
                .set(Order::getStatus, "CANCELLED")
                .set(Order::getCancelReason, reason));
        if (rows == 0) {
            // 状态已被并发变更（已支付/已取消）：不再回补，直接告知刷新
            throw new BizException("订单状态已变更，请刷新后重试");
        }
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .eq(Payment::getStatus, "PENDING")
                .set(Payment::getStatus, "FAILED"));
        // 回补预占库存（下单时已扣，取消需归还）
        restoreStock(order.getId(), order.getOrderNo(), reason);
        // 退回本单占用的优惠券与抵扣积分（否则用户取消待支付订单会白丢券和积分）
        couponService.releaseByOrderNo(order.getOrderNo());
        if (order.getPointsUsed() != null && order.getPointsUsed() > 0) {
            memberService.refundPoints(order.getUserId(), order.getPointsUsed(), order.getOrderNo());
        }
        // 释放秒杀/预售参与名额（删除参与记录 + 回补活动库存），允许重新参与
        participationCleaner.releaseByOrderId(order.getId());
    }

    /** 回补订单预占的库存（取消/超时调用，全额回补） */
    private void restoreStock(Long orderId, String orderNo, String reason) {
        restoreStock(orderId, orderNo, reason, Collections.emptyMap());
    }

    /**
     * 回补订单预占的库存（取消/超时/退款调用）。
     *
     * @param refundedQty 各订单行已退数量（退款场景传入；取消/超时场景传空表）——
     *                    只回补剩余数量，避免部分退款后再退剩余时重复回补（R-01）
     */
    private void restoreStock(Long orderId, String orderNo, String reason, Map<Long, Integer> refundedQty) {
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
        for (OrderItem it : items) {
            int remain = nzInt(it.getQuantity())
                    - (refundedQty == null ? 0 : refundedQty.getOrDefault(it.getId(), 0));
            if (remain <= 0) {
                continue; // 该行已在之前的部分退款中全部退过，无剩余可回补
            }
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, it.getProductId())
                    .setSql("stock = stock + " + remain));
            // 记账：取消/超时/退款回补入库
            stockLogService.record(it.getProductId(), remain, "ORDER_CANCEL",
                    orderNo, reason == null || reason.isBlank() ? "取消回补库存" : reason, null);
            // 批次回补：优先回到原批次（历史订单无台账时补回补批次）
            batchStockService.restoreForOrderItem(it.getId(), it.getProductId(), remain);
        }
    }

    /**
     * 汇总该订单历史已退款单中各订单行的已退数量（R-01 增量核算基线）。
     * 只统计状态为 REFUNDED 的退款单——当前正在执行的退款单仍是 APPLIED，不会把自己算进去。
     */
    private Map<Long, Integer> refundedQtyByItem(Long orderId) {
        List<OrderRefund> history = orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, orderId)
                .eq(OrderRefund::getStatus, "REFUNDED"));
        Map<Long, Integer> qty = new java.util.HashMap<>();
        if (history.isEmpty()) {
            return qty;
        }
        List<Long> historyIds = history.stream().map(OrderRefund::getId).collect(Collectors.toList());
        for (OrderRefundItem ri : orderRefundItemMapper.selectList(
                new LambdaQueryWrapper<OrderRefundItem>().in(OrderRefundItem::getRefundId, historyIds))) {
            qty.merge(ri.getOrderItemId(), nzInt(ri.getQuantity()), Integer::sum);
        }
        return qty;
    }

    @Override
    @Transactional
    public void receive(Long userId, String orderNo) {
        Order order = getOwned(userId, orderNo);
        if (!"DELIVERED".equals(order.getStatus())) {
            throw new BizException("仅已送达（待收货）订单可确认收货");
        }
        // CAS：仅 DELIVERED → COMPLETED 成功才生效，防重复收货
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "DELIVERED")
                .set(Order::getStatus, "COMPLETED")
                .set(Order::getReceiveTime, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("订单状态已变更，请刷新后重试");
        }
        // P3-2：确认收货即结算入账——(实付 - 已退款) × (1 - 佣金率) 计入商家可提现余额。
        // 幂等靠 merchant_settlement 唯一键，与自动确认收货任务共用同一入口。
        order.setStatus("COMPLETED");
        merchantFundService.settleOrder(order);
    }

    @Override
    @Transactional
    public void markPaid(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            return;
        }
        // CAS：仅 CREATED → PAID 成功才继续。
        // 已取消（超时任务/用户取消先行）则不置支付，避免把已取消订单翻回已支付；
        // 已支付则幂等跳过。同时避免 updateById 全量更新覆盖并发状态变更。
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, orderId)
                .eq(Order::getStatus, "CREATED")
                .set(Order::getStatus, "PAID")
                .set(Order::getPayTime, LocalDateTime.now()));
        if (rows == 0) {
            return; // 幂等：已支付/已取消不重复处理
        }
        // 支付成功：发放会员积分 + 成长值（幂等，按订单号防重）
        memberService.grantOrderPoints(order);
        // P2-3：支付结果主动触达（bizNo 以订单号幂等，重复回调不会重复通知）
        notificationService.create(order.getUserId(), "ORDER", "支付成功",
                "订单 " + order.getOrderNo() + " 已支付 ¥"
                        + (order.getPayAmount() == null ? "0.00" : order.getPayAmount())
                        + "，我们会尽快为您备货。",
                "PAID:" + order.getOrderNo(), "/order/" + order.getOrderNo());
        // 半小时达订单：支付即自动拣货（商家已接单，跳过手动发货，进入配送状态机）。
        // R-07：资格仅在下单时判定过，支付可能已跨过营业时段（21:59 下单、22:30 支付），
        // 此处复判一次；不再满足（超时段/商家关闭/区域变更）则降级标准配送并通知用户，
        // 避免超时段仍自动拣货、承诺 30 分钟送达却必然违约。
        if ("HALF_HOUR".equals(order.getDeliveryMode())) {
            Address addr = order.getAddressId() == null ? null
                    : addressMapper.selectById(order.getAddressId());
            if (addr != null && halfHourEligible(order.getMerchantId(), addr)) {
                logisticsService.autoPickup(order.getId());
            } else {
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .set(Order::getDeliveryMode, "STANDARD")
                        .set(Order::getExpectedArrivalTime, null));
                notificationService.create(order.getUserId(), "ORDER", "配送方式调整",
                        "订单 " + order.getOrderNo() + " 因超出半小时达服务时段，已为您调整为标准配送，"
                                + "我们会尽快为您发货。",
                        "DELIVERY_DOWNGRADE:" + order.getOrderNo(), "/order/" + order.getOrderNo());
            }
        }
    }

    @Override
    @Transactional
    public void applyRefund(Long userId, String orderNo, String reason, List<RefundLine> lines) {
        Order order = getOwned(userId, orderNo);
        // 准入：已支付未完结（PAID/SHIPPED/DELIVERED）可直接申请；
        // P1-2：已完成订单在售后窗口内（默认 7 天，自收货时间起）也允许申请，
        // 覆盖「确认收货后才发现商品变质」的生鲜高发场景；CREATED 应走取消，
        // CANCELLED/超窗口的 COMPLETED 无退款意义。
        if ("COMPLETED".equals(order.getStatus())) {
            if (afterSaleDays <= 0) {
                throw new BizException("订单已完成，无法申请退款");
            }
            LocalDateTime received = order.getReceiveTime();
            if (received == null || received.isBefore(LocalDateTime.now().minusDays(afterSaleDays))) {
                throw new BizException("订单已完成超过 " + afterSaleDays + " 天，超出售后窗口，无法申请退款");
            }
        } else if (!("PAID".equals(order.getStatus()) || "SHIPPED".equals(order.getStatus())
                || "DELIVERED".equals(order.getStatus()))) {
            throw new BizException("当前订单状态不可申请退款");
        }
        String rs = order.getRefundStatus() == null ? "NONE" : order.getRefundStatus();
        if ("APPLIED".equals(rs) || "APPROVED".equals(rs)) {
            throw new BizException("退款申请审核中，请勿重复提交");
        }

        // ===== P3-1：按行计价（lines 为空即整单全额）=====
        List<OrderItem> allItems = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        if (allItems.isEmpty()) {
            throw new BizException("订单没有商品明细，无法申请退款");
        }
        // 历史已完成退款单（APPLIED/REJECTED 不计，否则并发申请会重复占用可退额度）
        List<OrderRefund> history = orderRefundMapper.selectList(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderId, order.getId())
                .eq(OrderRefund::getStatus, "REFUNDED"));
        BigDecimal alreadyPaid = BigDecimal.ZERO;
        BigDecimal alreadyGoods = BigDecimal.ZERO;
        Map<Long, Integer> refundedQty = new java.util.HashMap<>();
        List<Long> historyIds = new ArrayList<>();
        for (OrderRefund h : history) {
            alreadyPaid = alreadyPaid.add(nz(h.getAmount()));
            historyIds.add(h.getId());
        }
        if (!historyIds.isEmpty()) {
            for (OrderRefundItem ri : orderRefundItemMapper.selectList(
                    new LambdaQueryWrapper<OrderRefundItem>().in(OrderRefundItem::getRefundId, historyIds))) {
                alreadyGoods = alreadyGoods.add(nz(ri.getPrice())
                        .multiply(BigDecimal.valueOf(nzInt(ri.getQuantity()))));
                refundedQty.merge(ri.getOrderItemId(), nzInt(ri.getQuantity()), Integer::sum);
            }
        }
        BigDecimal payAmount = nz(order.getPayAmount());
        BigDecimal goodsTotal = BigDecimal.ZERO;
        for (OrderItem it : allItems) {
            goodsTotal = goodsTotal.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(nzInt(it.getQuantity()))));
        }
        BigDecimal remainingPay = payAmount.subtract(alreadyPaid).max(BigDecimal.ZERO);
        BigDecimal remainingGoods = goodsTotal.subtract(alreadyGoods).max(BigDecimal.ZERO);
        if (remainingPay.signum() <= 0) {
            throw new BizException("该订单已无可退金额");
        }

        List<OrderRefundItem> refundItems = new ArrayList<>();
        Map<Long, OrderItem> byId = allItems.stream()
                .collect(Collectors.toMap(OrderItem::getId, Function.identity(), (a, b) -> a));
        BigDecimal lineGoods = BigDecimal.ZERO;
        if (lines == null || lines.isEmpty()) {
            // 整单：每行退「剩余可退件数」（支持部分退款后再退剩余）
            for (OrderItem it : allItems) {
                int remain = nzInt(it.getQuantity()) - refundedQty.getOrDefault(it.getId(), 0);
                if (remain <= 0) {
                    continue;
                }
                refundItems.add(newRefundItem(it, remain));
                lineGoods = lineGoods.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(remain)));
            }
        } else {
            for (RefundLine line : lines) {
                if (line == null || line.getOrderItemId() == null) {
                    continue;
                }
                OrderItem it = byId.get(line.getOrderItemId());
                if (it == null) {
                    throw new BizException("退款商品不属于该订单");
                }
                int qty = line.getQuantity() == null ? 0 : line.getQuantity();
                if (qty <= 0) {
                    throw new BizException("退款件数必须大于 0");
                }
                int remain = nzInt(it.getQuantity()) - refundedQty.getOrDefault(it.getId(), 0);
                if (qty > remain) {
                    throw new BizException("「" + it.getProductName() + "」最多可退 " + remain + " 件");
                }
                refundItems.add(newRefundItem(it, qty));
                lineGoods = lineGoods.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(qty)));
            }
            if (refundItems.isEmpty()) {
                throw new BizException("请选择要退款的商品");
            }
        }
        if (refundItems.isEmpty() || lineGoods.signum() <= 0) {
            throw new BizException("该订单已无可退商品");
        }

        // 全额判定：本次退完所有剩余商品 → 退剩余实付（含运费），走原「退款即取消订单」链路；
        // 否则按实付比例分摊（运费不退——配送成本已实际发生，符合生鲜即时零售惯例）。
        boolean full = remainingGoods.signum() <= 0 || lineGoods.compareTo(remainingGoods) >= 0;
        String kind = full ? "FULL" : "PARTIAL";
        BigDecimal refundAmount = full ? remainingPay
                : lineGoods.multiply(remainingPay).divide(remainingGoods, 2, RoundingMode.DOWN);
        if (refundAmount.signum() <= 0) {
            throw new BizException("退款金额计算异常，请联系客服");
        }
        // 分摊到行（末行补差，保证明细合计严格等于退款总额，不产生分位误差）
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < refundItems.size(); i++) {
            OrderRefundItem ri = refundItems.get(i);
            BigDecimal row = ri.getPrice().multiply(BigDecimal.valueOf(ri.getQuantity()));
            BigDecimal part = (i == refundItems.size() - 1)
                    ? refundAmount.subtract(allocated)
                    : row.multiply(refundAmount).divide(lineGoods, 2, RoundingMode.DOWN);
            ri.setAmount(part);
            allocated = allocated.add(part);
        }

        String refundNo = genRefundNo();
        // NONE / REJECTED（驳回后可再申请）/ PARTIAL_REFUNDED（部分退款后可再退剩余）→ APPLIED
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .and(w -> w.eq(Order::getRefundStatus, "NONE")
                        .or().eq(Order::getRefundStatus, "REJECTED")
                        .or().eq(Order::getRefundStatus, "PARTIAL_REFUNDED"))
                .set(Order::getRefundStatus, "APPLIED")
                .set(Order::getRefundNo, refundNo)
                .set(Order::getRefundReason, reason == null || reason.isBlank() ? "用户申请退款" : reason.trim())
                .set(Order::getRefundAmount, refundAmount)
                .set(Order::getRefundApplyTime, LocalDateTime.now())
                .set(Order::getRefundAuditRemark, null));
        if (rows == 0) {
            throw new BizException("退款状态已变更，请刷新后重试");
        }
        // 退款单 + 明细留痕（多次部分退款各一条，可完整审计「哪次退了哪些」）
        OrderRefund refund = new OrderRefund();
        refund.setRefundNo(refundNo);
        refund.setOrderId(order.getId());
        refund.setOrderNo(order.getOrderNo());
        refund.setUserId(order.getUserId());
        refund.setMerchantId(order.getMerchantId());
        refund.setKind(kind);
        refund.setAmount(refundAmount);
        refund.setReason(reason == null || reason.isBlank() ? "用户申请退款" : reason.trim());
        refund.setStatus("APPLIED");
        refund.setApplyTime(LocalDateTime.now());
        orderRefundMapper.insert(refund);
        for (OrderRefundItem ri : refundItems) {
            ri.setRefundId(refund.getId());
            orderRefundItemMapper.insert(ri);
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static int nzInt(Integer v) {
        return v == null ? 0 : v;
    }

    private OrderRefundItem newRefundItem(OrderItem it, int qty) {
        OrderRefundItem ri = new OrderRefundItem();
        ri.setOrderItemId(it.getId());
        ri.setProductId(it.getProductId());
        ri.setProductName(it.getProductName());
        ri.setPrice(nz(it.getPrice()));
        ri.setQuantity(qty);
        ri.setAmount(BigDecimal.ZERO);
        return ri;
    }

    @Override
    @Transactional
    public void auditRefund(Long merchantId, String orderNo, boolean approve, String remark) {
        // 商家数据隔离：订单须属于本店（merchantDetail 内部已校验 merchantId）
        OrderVO owned = merchantDetail(merchantId, orderNo);
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        String rs = order.getRefundStatus() == null ? "NONE" : order.getRefundStatus();
        if (!"APPLIED".equals(rs)) {
            if ("REFUNDED".equals(rs)) {
                throw new BizException("该订单已退款，请勿重复操作");
            }
            throw new BizException("当前没有待审核的退款申请");
        }
        String auditRemark = remark == null || remark.isBlank() ? (approve ? "同意退款" : "驳回退款") : remark.trim();
        // P3-1：本次退款单（历史单可能没有 order_refund 记录，退回全额逻辑）
        OrderRefund currentRefund = orderRefundMapper.selectOne(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getRefundNo, order.getRefundNo()).last("limit 1"));
        if (!approve) {
            // 驳回：APPLIED → REJECTED，用户可修改原因后再次申请
            int rows = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getRefundStatus, "APPLIED")
                    .set(Order::getRefundStatus, "REJECTED")
                    .set(Order::getRefundAuditRemark, auditRemark));
            if (rows == 0) {
                throw new BizException("退款状态已变更，请刷新后重试");
            }
            // 退款单同步驳回，否则该条留痕会永远停在 APPLIED
            if (currentRefund != null) {
                orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                        .eq(OrderRefund::getId, currentRefund.getId())
                        .eq(OrderRefund::getStatus, "APPLIED")
                        .set(OrderRefund::getStatus, "REJECTED")
                        .set(OrderRefund::getAuditRemark, auditRemark)
                        .set(OrderRefund::getAuditTime, LocalDateTime.now()));
            }
            // P2-3：驳回结果主动触达，用户才知道可以补充原因后重新申请
            // R-15（口径已确认）：同订单多次驳回只留最新一条——固定 bizNo + 替换式发送，
            // 不再拼时间戳导致每次驳回各留一条刷屏。
            notificationService.replaceByBizNo(order.getUserId(), "ORDER", "退款申请被驳回",
                    "订单 " + order.getOrderNo() + " 的退款申请未通过，商家备注：" + auditRemark
                            + "。您可修改退款原因后重新提交。",
                    "REFUND_REJECT:" + order.getOrderNo(),
                    "/order/" + order.getOrderNo());
            return;
        }
        // 同意：先 CAS 抢占 APPLIED → APPROVED（防商家重复点击/两人同时审核双倍退款）
        int claimed = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getRefundStatus, "APPLIED")
                .set(Order::getRefundStatus, "APPROVED")
                .set(Order::getRefundAuditRemark, auditRemark));
        if (claimed == 0) {
            throw new BizException("退款状态已变更，请刷新后重试");
        }
        if (currentRefund != null && "PARTIAL".equals(currentRefund.getKind())) {
            executePartialRefund(order, currentRefund, auditRemark);
        } else {
            executeRefund(order, auditRemark);
        }
    }

    /**
     * 退款执行（商家审核同意后调用，与 CAS 抢占同事务）。
     * 委托 {@link #executeRefundCore}，取消原因默认记为「退款：+退款原因」。
     */
    private void executeRefund(Order order, String auditRemark) {
        String refundNo = order.getRefundNo();
        BigDecimal refundAmount = order.getRefundAmount() != null ? order.getRefundAmount() : order.getPayAmount();
        executeRefundCore(order, refundNo, refundAmount, LocalDateTime.now(), null);
    }

    /**
     * 部分退款执行（P3-1）。
     *
     * <p>与全额退款的关键差异：<b>订单状态保持不变</b>——商品照常发货、已完成订单仍是已完成，
     * 只按退款明细回补对应行的库存、回退对应销量，并按「退款额 / 实付额」的比例退还抵扣积分、
     * 扣回赠送积分。</p>
     *
     * <p>幂等闸门是退款单 {@code APPLIED → REFUNDED} 的 CAS；支付单的退款额是<b>累加</b>的
     * （支持同一订单多次部分退款），累计达到实付额才置 {@code REFUNDED}，否则
     * {@code PARTIALLY_REFUNDED}。</p>
     */
    private void executePartialRefund(Order order, OrderRefund refund, String auditRemark) {
        LocalDateTime now = LocalDateTime.now();
        int claimed = orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                .eq(OrderRefund::getId, refund.getId())
                .eq(OrderRefund::getStatus, "APPLIED")
                .set(OrderRefund::getStatus, "REFUNDED")
                .set(OrderRefund::getAuditRemark, auditRemark)
                .set(OrderRefund::getAuditTime, now)
                .set(OrderRefund::getRefundTime, now));
        if (claimed == 0) {
            throw new BizException("退款单状态已变更，请刷新后重试");
        }
        BigDecimal amount = nz(refund.getAmount());
        List<OrderRefundItem> items = orderRefundItemMapper.selectList(
                new LambdaQueryWrapper<OrderRefundItem>().eq(OrderRefundItem::getRefundId, refund.getId()));

        // 1. 支付单：累计退款额（多次部分退款累加），到顶才置 REFUNDED
        Payment pay = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .last("limit 1"));
        if (pay == null) {
            // 无成功支付单：把退款单退回 APPROVED，避免留下「已退款但没退到钱」的假记录
            orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                    .eq(OrderRefund::getId, refund.getId())
                    .set(OrderRefund::getStatus, "APPROVED"));
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .set(Order::getRefundStatus, "APPROVED"));
            throw new BizException("未找到该订单的成功支付记录，无法退款");
        }
        BigDecimal totalRefunded = nz(pay.getRefundAmount()).add(amount);
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .set(Payment::getRefundNo, refund.getRefundNo())
                .set(Payment::getRefundAmount, totalRefunded)
                .set(Payment::getRefundTime, now)
                .set(Payment::getStatus,
                        totalRefunded.compareTo(nz(pay.getAmount())) >= 0 ? "REFUNDED" : "PARTIALLY_REFUNDED"));

        // 2. 订单：状态不动，累计部分退款额
        BigDecimal orderPartial = nz(order.getPartialRefundAmount()).add(amount);
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getRefundStatus, "PARTIAL_REFUNDED")
                .set(Order::getPartialRefundAmount, orderPartial)
                .set(Order::getRefundTime, now));

        // 3. 库存回补 + 销量回退（只动退款明细里的行；GREATEST 防风控口径出现负销量）
        for (OrderRefundItem ri : items) {
            int qty = nzInt(ri.getQuantity());
            if (qty <= 0) {
                continue;
            }
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, ri.getProductId())
                    .setSql("stock = stock + " + qty
                            + ", sales = GREATEST(sales - " + qty + ", 0)"));
            stockLogService.record(ri.getProductId(), qty, "REFUND_PARTIAL",
                    order.getOrderNo(), "部分退款回补库存", null);
            // 批次回补：按订单行台账回到原批次
            batchStockService.restoreForOrderItem(ri.getOrderItemId(), ri.getProductId(), qty);
            salesDailyMapper.update(null, new LambdaUpdateWrapper<SalesDaily>()
                    .eq(SalesDaily::getProductId, ri.getProductId())
                    .setSql("quantity = GREATEST(quantity - " + qty + ", 0)"
                            + ", amount = GREATEST(amount - " + nz(ri.getAmount()).toPlainString() + ", 0)"));
        }

        // 4. 积分按比例结算（退款额 / 实付额）
        BigDecimal paid = nz(order.getPayAmount());
        BigDecimal ratio = paid.signum() > 0
                ? amount.divide(paid, 6, RoundingMode.DOWN) : BigDecimal.ZERO;
        if (order.getPointsUsed() != null && order.getPointsUsed() > 0 && ratio.signum() > 0) {
            int pointsBack = BigDecimal.valueOf(order.getPointsUsed()).multiply(ratio)
                    .setScale(0, RoundingMode.DOWN).intValue();
            if (pointsBack > 0) {
                // 带退款单号后缀：后续退剩余时只补差额，累计恰好等于全额退一次（R-01）
                memberService.refundPoints(order.getUserId(), pointsBack, order.getOrderNo(),
                        refund.getRefundNo());
            }
        }
        if (ratio.signum() > 0) {
            memberService.revokeEarnedPointsPartial(order.getUserId(), order.getOrderNo(),
                    ratio, refund.getRefundNo());
        }

        // 5. 商家结算冲回（该单已确认收货入账时才产生负数流水）
        merchantFundService.reverseOnRefund(order.getMerchantId(), order.getOrderNo(), amount,
                refund.getRefundNo());

        // 6. 发票红冲：部分退款后原票金额失真，红冲后可按剩余额重开
        cancelInvoicesOnRefund(order.getId(), "部分退款 ¥" + amount.toPlainString());

        // 7. 站内信（bizNo 带退款单号，多次部分退款各通知一次）
        notificationService.create(order.getUserId(), "ORDER", "部分退款已完成",
                "订单 " + order.getOrderNo() + " 已部分退款 ¥" + amount.toPlainString()
                        + "（共 " + items.stream().mapToInt(r -> nzInt(r.getQuantity())).sum()
                        + " 件商品），订单其余商品不受影响。退款单号：" + refund.getRefundNo(),
                "REFUND_PART_DONE:" + refund.getRefundNo(), "/order/" + order.getOrderNo());
    }

    /** 退款后红冲该订单已开具的发票（一单一票，红冲后释放重开额度） */
    private void cancelInvoicesOnRefund(Long orderId, String remark) {
        invoiceMapper.update(null, new LambdaUpdateWrapper<Invoice>()
                .eq(Invoice::getOrderId, orderId)
                .eq(Invoice::getStatus, "ISSUED")
                .set(Invoice::getStatus, "CANCELLED")
                .set(Invoice::getCancelTime, LocalDateTime.now())
                .set(Invoice::getRemark, remark));
    }

    /**
     * 退款执行核心（商家审核同意 / 用户取消未发货订单两条路径共用）：
     * 1) 支付单 SUCCESS → REFUNDED（CAS，重复执行天然幂等——这是整条链路的幂等闸门）；
     * 2) 订单 → CANCELLED（取消原因默认记为退款原因，走完取消态语义）；
     * 3) 回补预占库存 + 释放秒杀/预售参与名额；
     * 4) 释放优惠券、退还抵扣积分、扣回支付赠送积分；
     * 5) 回退销量与销售日汇总（支付累加的逆向，保持经营数据一致）。
     *
     * @param cancelReasonOverride 非空时用作订单取消原因（用户取消场景传用户原因；
     *                             审核场景传 null，默认「退款：+退款原因」）
     */
    private void executeRefundCore(Order order, String refundNo, BigDecimal refundAmount,
                                   LocalDateTime now, String cancelReasonOverride) {
        // 1. 支付单置已退款（仅 SUCCESS → REFUNDED 成功才继续，保证退款只执行一次）
        // P3-1 兼容：同一订单可能先做过部分退款（支付单已是 PARTIALLY_REFUNDED），
        // 此时剩余金额的全额退款仍须能执行，故 CAS 同时接受两种前态；
        // 退款额按「已退 + 本次」累加，支付单上始终是累计退款总额。
        Payment paying = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .last("limit 1"));
        BigDecimal priorRefunded = paying == null ? BigDecimal.ZERO : nz(paying.getRefundAmount());
        int refunded = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .set(Payment::getStatus, "REFUNDED")
                .set(Payment::getRefundNo, refundNo)
                .set(Payment::getRefundAmount, priorRefunded.add(refundAmount))
                .set(Payment::getRefundTime, now));
        if (refunded == 0) {
            // 无成功支付单（理论异常：未支付订单不应进入退款）——回退审核抢占，交还用户侧
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getRefundStatus, "APPROVED")
                    .set(Order::getRefundStatus, "REJECTED")
                    .set(Order::getRefundAuditRemark, "未找到成功的支付单，无法退款"));
            throw new BizException("未找到该订单的成功支付记录，无法退款");
        }

        // 2. 订单置已取消（原状态可能是 PAID/SHIPPED/DELIVERED/COMPLETED，均允许退款后取消）
        String cancelReason = cancelReasonOverride != null ? cancelReasonOverride
                : "退款：" + (order.getRefundReason() == null ? "用户申请退款" : order.getRefundReason());
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .set(Order::getStatus, "CANCELLED")
                .set(Order::getCancelReason, cancelReason)
                .set(Order::getRefundStatus, "REFUNDED")
                .set(Order::getRefundTime, now));

        // 3. 回补库存 + 释放秒杀/预售名额
        // R-01：只回补「剩余可退数量」——同一订单可能先做过部分退款（已按明细回过
        // 一次），不过滤已退行会导致库存多回补、销量重复回退、积分重复扣回。
        // R-04：shipTime 非空 = 货已出仓，生鲜「仅退款不退货」场景货不会回仓，
        // 若照旧回补会造成库存虚高；只有未发货（PAID 且未发货）退款才回补预占库存。
        Map<Long, Integer> refundedQty = refundedQtyByItem(order.getId());
        if (order.getShipTime() == null) {
            restoreStock(order.getId(), order.getOrderNo(), "退款回补库存", refundedQty);
        }
        participationCleaner.releaseByOrderId(order.getId());

        // 4. 释放优惠券 + 退还抵扣积分 + 扣回支付赠送积分
        couponService.releaseByOrderNo(order.getOrderNo());
        if (order.getPointsUsed() != null && order.getPointsUsed() > 0) {
            // 增量退还：部分退款已按比例退过一部分，这里只补差额（R-01）
            memberService.refundPoints(order.getUserId(), order.getPointsUsed(),
                    order.getOrderNo(), refundNo);
        }
        // 扣回量以「原发放 - 已扣回」为上限闸门，部分退款扣过的不会重复扣（R-01）
        memberService.revokeEarnedPoints(order.getUserId(), order.getOrderNo());

        // 5. 回退销量与销售日汇总（支付确认时累加的逆向；只退剩余数量，
        //    GREATEST 兜底防止风控口径下出现负销量/负销售额，R-06）
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        for (OrderItem item : items) {
            int remain = nzInt(item.getQuantity()) - refundedQty.getOrDefault(item.getId(), 0);
            if (remain <= 0) {
                continue; // 该行已在之前的部分退款中全部退过
            }
            BigDecimal rowAmount = (item.getPrice() == null ? BigDecimal.ZERO : item.getPrice())
                    .multiply(BigDecimal.valueOf(remain));
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, item.getProductId())
                    .setSql("sales = GREATEST(sales - " + remain + ", 0)"));
            salesDailyMapper.update(null, new LambdaUpdateWrapper<SalesDaily>()
                    .eq(SalesDaily::getProductId, item.getProductId())
                    .setSql("quantity = GREATEST(quantity - " + remain + ", 0)"
                            + ", amount = GREATEST(amount - " + rowAmount.toPlainString() + ", 0)"));
        }

        // 5.5 P3 配套：退款单留痕置已退款、商家结算冲回、已开发票红冲
        orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                .eq(OrderRefund::getOrderNo, order.getOrderNo())
                .eq(OrderRefund::getStatus, "APPLIED")
                .set(OrderRefund::getStatus, "REFUNDED")
                .set(OrderRefund::getRefundTime, now));
        merchantFundService.reverseOnRefund(order.getMerchantId(), order.getOrderNo(), refundAmount,
                order.getRefundNo());
        cancelInvoicesOnRefund(order.getId(), "全额退款 ¥" + refundAmount.toPlainString());

        // 6. 站内信：退款结果主动触达（P2-3）。三条退款入口（用户取消 / 商家审核同意 /
        //    商家主动关单）都汇聚到这里，bizNo 以订单号幂等，重复执行不会重复通知。
        notificationService.create(order.getUserId(), "ORDER", "退款已完成",
                "订单 " + order.getOrderNo() + " 已退款 ¥" + refundAmount
                        + "，款项将原路退回支付账户。取消原因：" + cancelReason,
                "REFUND_DONE:" + order.getOrderNo(), "/order/" + order.getOrderNo());
    }

    /** 生成退款单号：R + 时间戳 + 8 位随机大写（申请退款与用户取消未发货共用） */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public String compensate(Long userId, String orderNo, String reason, BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("赔付金额必须大于 0");
        }
        Order order = getOwned(userId, orderNo);
        // 取原支付单渠道作为回款渠道（MOCK 下仅作记录），无则回退 MOCK
        Payment src = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED")
                .last("limit 1"));
        String channel = src == null ? "MOCK" : (src.getChannel() == null ? "MOCK" : src.getChannel());
        String refundNo = genRefundNo();
        Payment comp = new Payment();
        comp.setPayNo("COMP" + System.currentTimeMillis() % 10000000000L);
        comp.setOrderId(order.getId());
        comp.setChannel(channel);
        comp.setAmount(amount);
        comp.setStatus("REFUNDED");
        comp.setMock(1);
        comp.setRefundNo(refundNo);
        comp.setRefundAmount(amount);
        comp.setRefundTime(LocalDateTime.now());
        comp.setCreatedAt(LocalDateTime.now());
        paymentMapper.insert(comp);
        // 注意：不修改订单状态/不回补库存/不释放券与积分——这是「商品还在、只赔瑕疵部分」的精准补偿，
        // 与 executeRefundCore 整单退款路径严格区分，避免把正常订单误取消。
        return refundNo;
    }

    private String genRefundNo() {
        return "R" + new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 8).toUpperCase();
    }

    private Order getOwned(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在");
        }
        return order;
    }

    private Map<Long, DiscountReminder> activeDiscounts(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return discountReminderMapper.selectList(new LambdaQueryWrapper<DiscountReminder>()
                        .in(DiscountReminder::getProductId, productIds)
                        .eq(DiscountReminder::getStatus, 1)
                        .lt(DiscountReminder::getStartTime, LocalDateTime.now())
                        .gt(DiscountReminder::getEndTime, LocalDateTime.now()))
                .stream().collect(Collectors.toMap(DiscountReminder::getProductId,
                        Function.identity(), (a, b) -> a));
    }

    private OrderVO toVO(Order o) {
        OrderVO vo = new OrderVO();
        vo.setId(o.getId());
        vo.setOrderNo(o.getOrderNo());
        vo.setStatus(o.getStatus());
        vo.setStatusText(statusText(o.getStatus()));
        vo.setOrderType(o.getOrderType());
        vo.setOrderTypeText(orderTypeText(o.getOrderType()));
        vo.setExpectedDeliveryTime(o.getExpectedDeliveryTime());
        vo.setDeliveryType(o.getDeliveryType());
        vo.setDeliveryTypeText("COLD_CHAIN".equals(o.getDeliveryType()) ? "冷链配送" : "普通配送");
        vo.setWaybillNo(o.getWaybillNo());
        vo.setDeliveryMode(o.getDeliveryMode());
        vo.setDeliveryModeText("HALF_HOUR".equals(o.getDeliveryMode()) ? "半小时达" : "标准配送");
        vo.setExpectedArrivalTime(o.getExpectedArrivalTime());
        vo.setDeliveryDistanceKm(o.getDeliveryDistanceKm());
        vo.setEtaMinutes(o.getEtaMinutes());
        vo.setRiderName(o.getRiderName());

        // 订单级履约 SLA 徽标：按预计送达时间与实际送达（或当前时间）判定
        LocalDateTime slaExpected = o.getExpectedArrivalTime();
        if (slaExpected == null) {
            vo.setSlaStatus("NORMAL");
        } else {
            LocalDateTime delivered = o.getReceiveTime();
            if (delivered == null && ("DELIVERED".equals(o.getStatus()) || "COMPLETED".equals(o.getStatus()))) {
                delivered = o.getUpdatedAt(); // 模拟配送置态未写 receiveTime，用更新时间兜底
            }
            if (delivered != null) {
                if (delivered.isAfter(slaExpected)) {
                    vo.setSlaStatus("LATE");
                    vo.setDelayMinutes(Duration.between(slaExpected, delivered).toMinutes());
                } else {
                    vo.setSlaStatus("ON_TIME");
                    vo.setDelayMinutes(0L);
                }
            } else if ("SHIPPED".equals(o.getStatus())) {
                LocalDateTime now = LocalDateTime.now();
                if (now.isAfter(slaExpected)) {
                    vo.setSlaStatus("AT_RISK");
                    vo.setDelayMinutes(Duration.between(slaExpected, now).toMinutes());
                } else {
                    vo.setSlaStatus("ON_TIME");
                    vo.setDelayMinutes(0L);
                }
            } else {
                vo.setSlaStatus("NORMAL");
            }
        }
        vo.setTotalAmount(o.getTotalAmount());
        vo.setFreightAmount(o.getFreightAmount());
        vo.setPayAmount(o.getPayAmount());
        vo.setCouponId(o.getCouponId());
        vo.setCouponDiscount(o.getCouponDiscount());
        vo.setMemberDiscount(o.getMemberDiscount());
        vo.setPointsUsed(o.getPointsUsed());
        vo.setPointsDiscount(o.getPointsDiscount());
        vo.setDiscountAmount(o.getDiscountAmount());
        vo.setReceiverName(o.getReceiverName());
        vo.setReceiverPhone(o.getReceiverPhone());
        vo.setReceiverAddress(o.getReceiverAddress());
        vo.setDeliveryDate(o.getDeliveryDate());
        vo.setDeliverySlot(o.getDeliverySlot());
        vo.setRemark(o.getRemark());
        vo.setPayTime(o.getPayTime());
        vo.setShipTime(o.getShipTime());
        vo.setReceiveTime(o.getReceiveTime());
        vo.setCancelReason(o.getCancelReason());
        vo.setRefundStatus(o.getRefundStatus());
        vo.setRefundStatusText(refundStatusText(o.getRefundStatus()));
        vo.setRefundNo(o.getRefundNo());
        vo.setRefundReason(o.getRefundReason());
        vo.setRefundAmount(o.getRefundAmount());
        vo.setPartialRefundAmount(o.getPartialRefundAmount());
        vo.setRefundTime(o.getRefundTime());
        vo.setRefundAuditRemark(o.getRefundAuditRemark());
        vo.setRefundApplyTime(o.getRefundApplyTime());
        vo.setCreatedAt(o.getCreatedAt());
        if ("CREATED".equals(o.getStatus()) && o.getCreatedAt() != null) {
            long deadline = o.getCreatedAt().plusMinutes(timeoutMinutes)
                    .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            long remain = (deadline - System.currentTimeMillis()) / 1000;
            vo.setRemainSeconds(Math.max(remain, 0));
        }
        return vo;
    }

    private OrderItemVO toItemVO(OrderItem item) {
        OrderItemVO vo = new OrderItemVO();
        vo.setId(item.getId());
        vo.setProductId(item.getProductId());
        vo.setProductName(item.getProductName());
        vo.setProductImage(item.getProductImage());
        vo.setPrice(item.getPrice());
        vo.setQuantity(item.getQuantity());
        vo.setSubtotal(item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())));
        vo.setFreshnessLevel(item.getFreshnessLevel());
        vo.setActualWeight(item.getActualWeight());
        return vo;
    }

    private String statusText(String status) {
        return switch (status) {
            case "CREATED" -> "待支付";
            case "PAID" -> "已支付";
            case "SHIPPED" -> "已发货";
            case "DELIVERED" -> "已收货";
            case "COMPLETED" -> "已完成";
            case "CANCELLED" -> "已取消";
            default -> status;
        };
    }

    private String refundStatusText(String refundStatus) {
        if (refundStatus == null) {
            return null;
        }
        return switch (refundStatus) {
            case "APPLIED" -> "退款审核中";
            case "APPROVED" -> "退款处理中";
            case "REJECTED" -> "退款已驳回";
            case "REFUNDED" -> "已退款";
            case "PARTIAL_REFUNDED" -> "部分退款";
            default -> null; // NONE：无退款，前端不展示
        };
    }

    private String orderTypeText(String orderType) {
        return switch (orderType == null ? "NORMAL" : orderType) {
            case "SECKILL" -> "秒杀";
            case "PRESALE" -> "预售";
            default -> "普通";
        };
    }

    private String buildFullAddress(Address a) {
        StringBuilder sb = new StringBuilder();
        if (a.getProvince() != null) sb.append(a.getProvince());
        if (a.getCity() != null) sb.append(a.getCity());
        if (a.getDistrict() != null) sb.append(a.getDistrict());
        sb.append(a.getDetail());
        return sb.toString();
    }

    /**
     * 按收货地址城市匹配配送区域计算运费，并校验起送价。
     * 未命中任何配送区域时运费为 0（兜底，不拦截）。
     */
    /**
     * 半小时达资格判定：商家已开通 + 当前处于营业时段 + 收货地址匹配支持半小时达的配送区域（门店覆盖区）。
     * 三项全部满足才走半小时达，否则降级标准配送。
     */
    private boolean halfHourEligible(Long merchantId, Address address) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null || !Integer.valueOf(1).equals(m.getHalfHourEnabled())) {
            return false;
        }
        LocalTime now = LocalTime.now();
        LocalTime start = m.getBusinessStart() == null ? LocalTime.of(8, 0) : m.getBusinessStart();
        LocalTime end = m.getBusinessEnd() == null ? LocalTime.of(22, 0) : m.getBusinessEnd();
        if (now.isBefore(start) || now.isAfter(end)) {
            return false;
        }
        String city = address.getCity();
        if (city == null || city.isBlank()) {
            return false;
        }
        // 与 calcFreight 同款双向包含匹配（「成都市」↔「成都」）
        return deliveryZoneMapper.selectList(null).stream()
                .anyMatch(z -> Integer.valueOf(1).equals(z.getHalfHourSupported())
                        && z.getCity() != null
                        && (city.contains(z.getCity()) || z.getCity().contains(city)));
    }

    private BigDecimal calcFreight(Address address, BigDecimal total) {
        // R-13 口径（文档批明示）：起送价与满额免邮均按「商品折后总额（券/积分抵扣前）」校验——
        // 防止用大额券把实付压到门槛以下白嫖运费；运费本身也不参与该门槛。
        String city = address.getCity();
        if (city == null || city.isBlank()) {
            return BigDecimal.ZERO;
        }
        List<DeliveryZone> zones = deliveryZoneMapper.selectList(null);
        DeliveryZone zone = zones.stream()
                .filter(z -> z.getCity() != null
                        && (city.contains(z.getCity()) || z.getCity().contains(city)))
                .findFirst().orElse(null);
        if (zone == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal fee = zone.getDeliveryFee() == null ? BigDecimal.ZERO : zone.getDeliveryFee();
        BigDecimal min = zone.getMinOrderAmount() == null ? BigDecimal.ZERO : zone.getMinOrderAmount();
        if (min.compareTo(BigDecimal.ZERO) > 0 && total.compareTo(min) < 0) {
            throw new BizException("订单金额未达到该区域起送价 ¥" + min.stripTrailingZeros().toPlainString()
                    + "，还差 ¥" + min.subtract(total).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
        }
        // 满额免运费：订单总额达到门槛则免运费（门槛由配置 order.free.freight.threshold 控制，<=0 不启用）
        if (freeFreightThreshold != null && freeFreightThreshold.compareTo(BigDecimal.ZERO) > 0
                && total.compareTo(freeFreightThreshold) >= 0) {
            return BigDecimal.ZERO;
        }
        return fee;
    }

    private String generateOrderNo() {
        return "F" + new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 6).toUpperCase();
    }

    @Override
    public Page<OrderVO> pageByMerchant(Long merchantId, String status, String orderNo, long page, long size) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .eq(Order::getMerchantId, merchantId)
                .orderByDesc(Order::getCreatedAt);
        if (status != null && !status.isBlank()) {
            wrapper.eq(Order::getStatus, status);
        }
        // 通知定位：按订单号精确过滤（前端确认存在后分页扫描并高亮）
        if (orderNo != null && !orderNo.isBlank()) {
            wrapper.eq(Order::getOrderNo, orderNo);
        }
        Page<Order> orderPage = orderMapper.selectPage(new Page<>(page, size), wrapper);
        List<Order> records = orderPage.getRecords();
        if (records.isEmpty()) {
            return new Page<>(orderPage.getCurrent(), orderPage.getSize(), orderPage.getTotal());
        }
        List<Long> orderIds = records.stream().map(Order::getId).toList();
        Map<Long, List<OrderItem>> itemMap = orderItemMapper.selectList(
                        new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));

        Page<OrderVO> voPage = new Page<>(orderPage.getCurrent(), orderPage.getSize(), orderPage.getTotal());
        voPage.setRecords(records.stream().map(o -> {
            OrderVO vo = toVO(o);
            vo.setItems((itemMap.getOrDefault(o.getId(), List.of())).stream().map(this::toItemVO).toList());
            return vo;
        }).toList());
        return voPage;
    }

    @Override
    public OrderVO merchantDetail(Long merchantId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getMerchantId().equals(merchantId)) {
            throw new BizException("订单不存在或无权查看");
        }
        OrderVO vo = toVO(order);
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        vo.setItems(items.stream().map(this::toItemVO).toList());
        return vo;
    }

    @Override
    public DispatchMapVO dispatchMap(Long userId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("订单不存在或无权查看");
        }
        DispatchMapVO vo = new DispatchMapVO();
        vo.setDistanceKm(order.getDeliveryDistanceKm());
        vo.setEtaMinutes(order.getEtaMinutes());

        // 门店（含配送半径，画地理围栏圈）
        Merchant merchant = merchantMapper.selectById(order.getMerchantId());
        if (merchant != null && merchant.getLatitude() != null && merchant.getLongitude() != null) {
            DispatchMapVO.MerchantPoint mp = new DispatchMapVO.MerchantPoint();
            mp.setName(merchant.getShopName());
            mp.setLatitude(merchant.getLatitude());
            mp.setLongitude(merchant.getLongitude());
            mp.setRadiusKm(merchant.getDeliveryRadiusKm());
            vo.setMerchant(mp);
        }

        // 收货地址：优先用下单时记录的 addressId，兜底按收货人+电话匹配当前地址
        Address address = null;
        if (order.getAddressId() != null) {
            address = addressMapper.selectById(order.getAddressId());
        }
        if (address == null) {
            address = addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                    .eq(Address::getUserId, order.getUserId())
                    .eq(Address::getReceiver, order.getReceiverName())
                    .eq(Address::getPhone, order.getReceiverPhone())
                    .last("limit 1"));
        }
        if (address != null && address.getLatitude() != null && address.getLongitude() != null) {
            DispatchMapVO.AddressPoint ap = new DispatchMapVO.AddressPoint();
            ap.setText(order.getReceiverAddress());
            ap.setLatitude(address.getLatitude());
            ap.setLongitude(address.getLongitude());
            vo.setAddress(ap);
        }

        // 调度骑手（就近匹配结果）
        if (order.getRiderId() != null) {
            Rider rider = riderMapper.selectById(order.getRiderId());
            if (rider != null) {
                DispatchMapVO.RiderPoint rp = new DispatchMapVO.RiderPoint();
                rp.setName(rider.getName());
                rp.setLatitude(rider.getLatitude());
                rp.setLongitude(rider.getLongitude());
                rp.setStatus(rider.getStatus());
                vo.setRider(rp);
            }
        }
        return vo;
    }
}
