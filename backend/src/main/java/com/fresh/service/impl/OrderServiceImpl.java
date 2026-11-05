package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.CreateOrderForm;
import com.fresh.dto.DispatchMapVO;
import com.fresh.dto.GroupPageRow;
import com.fresh.dto.OrderGroupVO;
import com.fresh.dto.OrderItemVO;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;
import com.fresh.dto.ColdChainIssueVO;
import com.fresh.dto.RefundLine;
import com.fresh.entity.Address;
import com.fresh.entity.CartItem;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Invoice;
import com.fresh.entity.Merchant;
import com.fresh.entity.MerchantSettlement;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderRefund;
import com.fresh.entity.OrderRefundItem;
import com.fresh.entity.Payment;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.entity.Rider;
import com.fresh.entity.SalesDaily;
import com.fresh.mapper.AddressMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.ColdChainZoneService;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.InvoiceMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.MerchantSettlementMapper;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.OrderRefundItemMapper;
import com.fresh.mapper.OrderRefundMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.AmapWebService;
import com.fresh.service.GeoService;
import com.fresh.service.LogisticsService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.OrderService;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.RiderCapacityService;
import com.fresh.service.StockLogService;
import com.fresh.service.BatchStockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;
import com.fresh.service.PromotionService;
import com.fresh.service.BehaviorService;
import com.fresh.service.CouponService;
import com.fresh.service.ColdChainService;
import com.fresh.service.MemberService;
import com.fresh.service.NotificationService;
import com.fresh.service.PlatformDeliveryService;
import org.springframework.scheduling.annotation.Scheduled;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class OrderServiceImpl implements OrderService {

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private OrderGroupMapper orderGroupMapper;

    @Autowired
    private com.fresh.mapper.UserMapper userMapper;

    @Autowired
    private ColdChainZoneService coldChainZoneService;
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
    private com.fresh.service.PurchaseService purchaseService;

    @Autowired
    private MerchantMapper merchantMapper;

    @Autowired
    private LogisticsService logisticsService;

    @Autowired
    private GeoService geoService;

    @Autowired
    private AmapWebService amapWebService;

    @Autowired
    private AlipayGatewayService alipayGatewayService;

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(OrderServiceImpl.class);

    @Autowired
    private RiderMapper riderMapper;

    @Autowired
    private RiderCapacityService riderCapacityService;

    @Autowired
    private PlatformDeliveryService platformDeliveryService;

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
    private ColdChainService coldChainService;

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

    @Autowired
    private com.fresh.service.InviteService inviteService;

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
    public OrderGroupVO create(Long userId, CreateOrderForm form) {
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
        // 原子占位：先 compute 抢占时间窗再下单。原实现是「get 校验 → 下单 → put」的 check-then-act，
        // N 个并发请求会同时读到旧值全部放行（第十一轮红队实证：5 并发 0 秒内落 5 单）。
        // 校验失败时按「值仍是本次 ts」条件释放占位，既不占用窗口，也不误删后来者的占位。
        long throttleMs = orderThrottleSeconds * 1000L;
        long throttleTs = System.currentTimeMillis();
        boolean[] throttleAcquired = {false};
        if (throttleMs > 0) {
            LAST_ORDER_AT.compute(userId, (k, prev) -> {
                if (prev != null && throttleTs - prev < throttleMs) {
                    return prev;
                }
                throttleAcquired[0] = true;
                return throttleTs;
            });
            if (!throttleAcquired[0]) {
                // 可恢复提示：上一单仍待支付时直接告诉用户去支付哪一单，而不是笼统说「操作频繁」
                Order latest = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                        .eq(Order::getUserId, userId)
                        .orderByDesc(Order::getId)
                        .last("limit 1"));
                if (latest != null && "CREATED".equals(latest.getStatus())) {
                    throw new BizException("你刚刚已提交成功，订单 " + latest.getOrderNo()
                            + " 待支付；请完成支付或等待订单关闭后再下单");
                }
                throw new BizException("下单过于频繁，请 " + orderThrottleSeconds + " 秒后再试");
            }
        }
        List<Long> couponIds = form.getCouponIds() != null && !form.getCouponIds().isEmpty()
                ? form.getCouponIds()
                : (form.getCouponId() != null ? List.of(form.getCouponId()) : List.of());

        // 店铺数判定：按商品所属 merchantId 去重（跨店则拆单，单店保持原有单订单行为）
        Set<Long> merchantKeys = new LinkedHashSet<>();
        List<Long> productIds = lines.stream().map(OrderLine::productId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        for (OrderLine line : lines) {
            Product p = productMap.get(line.productId());
            merchantKeys.add(p == null ? null : p.getMerchantId());
        }

        OrderGroupVO result;
        try {
            if (merchantKeys.size() <= 1) {
                // 单店铺：沿用原下单路径（券/积分一次性核销），组号=自身订单号
                OrderVO order = createFromLines(userId, form.getAddressId(), lines, form.getRemark(),
                        "NORMAL", null, form.getDeliveryDate(), form.getDeliverySlot(),
                        couponIds, form.getUsePoints());
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .set(Order::getGroupNo, order.getOrderNo()));
                order.setGroupNo(order.getOrderNo());
                result = wrapSingleStore(order);
            } else {
                // 多店铺：按 merchantId 拆子单，券/积分按商品金额比例分摊
                result = createGroupFromLines(userId, form.getAddressId(), lines, form.getRemark(),
                        form.getDeliveryDate(), form.getDeliverySlot(),
                        couponIds, Boolean.TRUE.equals(form.getUsePoints()));
            }
        } catch (RuntimeException e) {
            if (throttleAcquired[0]) {
                LAST_ORDER_AT.remove(userId, throttleTs);
            }
            throw e;
        }

        // 3. 清理已结算的购物车条目
        if (!cartItemIdsToClear.isEmpty()) {
            cartItemMapper.deleteBatchIds(cartItemIdsToClear);
        }
        return result;
    }

    /** 单店铺结果包装为订单组（1 张子单，orderNo/id 与子单一致，兼容旧前端）。 */
    private OrderGroupVO wrapSingleStore(OrderVO order) {
        OrderGroupVO vo = new OrderGroupVO();
        vo.setGroupNo(order.getOrderNo());
        vo.setMerchantCount(1);
        vo.setOrderNo(order.getOrderNo());
        vo.setId(order.getId());
        vo.setStatus(order.getStatus());
        vo.setPayAmount(order.getPayAmount());
        vo.setTotalAmount(order.getTotalAmount());
        vo.setFreightAmount(order.getFreightAmount());
        vo.setCouponDiscount(order.getCouponDiscount());
        vo.setMemberDiscount(order.getMemberDiscount());
        vo.setPointsUsed(order.getPointsUsed());
        vo.setPointsDiscount(order.getPointsDiscount());
        vo.setDiscountAmount(order.getDiscountAmount());
        vo.setRemainSeconds(order.getRemainSeconds());
        vo.setOrders(List.of(order));
        return vo;
    }

    @Override
    @Transactional
    public OrderGroupVO createGroupFromLines(Long userId, Long addressId, List<OrderLine> lines, String remark,
                                             LocalDate deliveryDate, String deliverySlot,
                                             List<Long> couponIds, boolean usePoints) {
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

        // 1. 商品有效性（与 createFromLines 同口径，先于分组校验）
        List<Long> productIds = lines.stream().map(OrderLine::productId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        for (OrderLine line : lines) {
            Product p = productMap.get(line.productId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                throw new BizException("商品不存在或已下架");
            }
        }

        // 2. 优惠整单只算一次（券/会员/积分）；校验失败由 promotionService 抛 BizException
        List<PromotionLine> promoLines = lines.stream().map(l -> {
            PromotionLine pl = new PromotionLine();
            pl.setProductId(l.productId());
            pl.setQuantity(l.quantity());
            pl.setPrice(l.price());
            return pl;
        }).toList();
        PromotionResult promo = promotionService.calculate(userId, promoLines, couponIds, usePoints);
        BigDecimal couponTotal = nz(promo.getCouponDiscount());
        BigDecimal pointsDiscountTotal = nz(promo.getPointsDiscount());
        int pointsUsedTotal = nzInt(promo.getPointsUsed());
        BigDecimal memberTotal = nz(promo.getMemberDiscount());

        // 3. 按 merchantId 分组（LinkedHashMap 保证输出顺序稳定）
        Map<Long, List<OrderLine>> groups = new LinkedHashMap<>();
        for (OrderLine line : lines) {
            Long mid = productMap.get(line.productId()).getMerchantId();
            groups.computeIfAbsent(mid, k -> new ArrayList<>()).add(line);
        }
        List<Long> merchantKeys = new ArrayList<>(groups.keySet());

        // 4. 各组商品金额基数 = Σ(perItemPrice * quantity)；组总额 = Σ 基数
        List<BigDecimal> childBases = new ArrayList<>();
        BigDecimal groupBase = BigDecimal.ZERO;
        for (Long mid : merchantKeys) {
            BigDecimal base = BigDecimal.ZERO;
            for (OrderLine line : groups.get(mid)) {
                int qty = line.quantity() == null || line.quantity() < 1 ? 1 : line.quantity();
                base = base.add(nz(promo.getPerItemPrice().get(line.productId()))
                        .multiply(BigDecimal.valueOf(qty)));
            }
            childBases.add(base);
            groupBase = groupBase.add(base);
        }

        // 5. 「最大子单」：商品金额基数最大者，基数相同取分组顺序第一张
        int maxIdx = 0;
        for (int i = 1; i < childBases.size(); i++) {
            if (childBases.get(i).compareTo(childBases.get(maxIdx)) > 0) {
                maxIdx = i;
            }
        }

        // 6. 分摊（金额 HALF_UP 2 位 / 积分数量 floor，尾差全并入最大子单，保证合计守恒）
        List<BigDecimal> couponShares = allocateAmount(couponTotal, childBases, groupBase, maxIdx);
        List<BigDecimal> pointsDiscountShares = allocateAmount(pointsDiscountTotal, childBases, groupBase, maxIdx);
        List<Integer> pointsShares = allocatePoints(pointsUsedTotal, childBases, groupBase, maxIdx);

        // 7. 逐店铺建子单（不传券/积分，避免每店各算一次），再回填分摊结果
        String groupNo = generateGroupNo();
        List<OrderVO> orderVOs = new ArrayList<>();
        BigDecimal groupTotal = BigDecimal.ZERO;
        BigDecimal groupFreight = BigDecimal.ZERO;
        BigDecimal groupPay = BigDecimal.ZERO;
        for (int i = 0; i < merchantKeys.size(); i++) {
            List<OrderLine> subLines = groups.get(merchantKeys.get(i));
            OrderVO sub = this.createFromLines(userId, addressId, subLines, remark, "NORMAL", null,
                    deliveryDate, deliverySlot, null, false);

            BigDecimal couponShare = couponShares.get(i);
            BigDecimal pointsDiscountShare = pointsDiscountShares.get(i);
            int pointsShare = pointsShares.get(i);
            // 会员折扣按子单自身口径（会员价已体现在 total_amount，此处仅统计）
            BigDecimal memberShare = nz(sub.getMemberDiscount());
            BigDecimal discount = couponShare.add(memberShare).add(pointsDiscountShare);
            // 实付 = 该单商品总额 + 该店运费 - 分摊券 - 分摊积分
            BigDecimal pay = nz(sub.getTotalAmount()).add(nz(sub.getFreightAmount()))
                    .subtract(couponShare).subtract(pointsDiscountShare);

            LambdaUpdateWrapper<Order> uw = new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, sub.getId())
                    .set(Order::getGroupNo, groupNo)
                    .set(Order::getCouponDiscount, couponShare)
                    .set(Order::getMemberDiscount, memberShare)
                    .set(Order::getPointsUsed, pointsShare)
                    .set(Order::getPointsDiscount, pointsDiscountShare)
                    .set(Order::getDiscountAmount, discount)
                    .set(Order::getPayAmount, pay);
            if (i == maxIdx) {
                // 券与积分只在最大子单核销：整组回滚时取消该子单即可释放券/积分
                List<com.fresh.entity.UserCoupon> usedCoupons = promo.getUsedCoupons();
                if (usedCoupons != null) {
                    for (com.fresh.entity.UserCoupon uc : usedCoupons) {
                        couponService.markUsed(uc.getId(), sub.getOrderNo());
                    }
                    if (!usedCoupons.isEmpty()) {
                        uw.set(Order::getCouponId, usedCoupons.get(0).getId())
                                .set(Order::getCouponIds, usedCoupons.stream()
                                        .map(uc -> String.valueOf(uc.getId()))
                                        .collect(Collectors.joining(",")));
                    }
                }
                if (pointsUsedTotal > 0) {
                    memberService.spendPoints(userId, pointsUsedTotal, sub.getOrderNo());
                }
            }
            orderMapper.update(null, uw);

            // 响应回填，保证与库内一致
            sub.setCouponDiscount(couponShare);
            sub.setMemberDiscount(memberShare);
            sub.setPointsUsed(pointsShare);
            sub.setPointsDiscount(pointsDiscountShare);
            sub.setDiscountAmount(discount);
            sub.setPayAmount(pay);
            sub.setGroupNo(groupNo);

            orderVOs.add(sub);
            groupTotal = groupTotal.add(nz(sub.getTotalAmount()));
            groupFreight = groupFreight.add(nz(sub.getFreightAmount()));
            groupPay = groupPay.add(pay);
        }

        // 8. 组账单落库（实付按子单求和，不用 promo 公式反推，避免尾差漂移）
        OrderGroup og = new OrderGroup();
        og.setGroupNo(groupNo);
        og.setUserId(userId);
        og.setMerchantCount(merchantKeys.size());
        og.setTotalAmount(groupTotal);
        og.setFreightAmount(groupFreight);
        og.setCouponDiscount(couponTotal);
        og.setMemberDiscount(memberTotal);
        og.setPointsUsed(pointsUsedTotal);
        og.setPointsDiscount(pointsDiscountTotal);
        og.setDiscountAmount(couponTotal.add(memberTotal).add(pointsDiscountTotal));
        og.setPayAmount(groupPay);
        og.setStatus(OrderGroup.STATUS_CREATED);
        og.setRemark(remark);
        og.setCreateTime(LocalDateTime.now());
        orderGroupMapper.insert(og);

        // 9. 组装响应（orders 按分组顺序）
        OrderVO first = orderVOs.get(0);
        OrderGroupVO vo = new OrderGroupVO();
        vo.setGroupNo(groupNo);
        vo.setMerchantCount(merchantKeys.size());
        vo.setOrderNo(first.getOrderNo());
        vo.setId(first.getId());
        vo.setStatus(OrderGroup.STATUS_CREATED);
        vo.setPayAmount(groupPay);
        vo.setTotalAmount(groupTotal);
        vo.setFreightAmount(groupFreight);
        vo.setCouponDiscount(couponTotal);
        vo.setMemberDiscount(memberTotal);
        vo.setPointsUsed(pointsUsedTotal);
        vo.setPointsDiscount(pointsDiscountTotal);
        vo.setDiscountAmount(couponTotal.add(memberTotal).add(pointsDiscountTotal));
        vo.setRemainSeconds(first.getRemainSeconds());
        vo.setOrders(orderVOs);
        return vo;
    }

    @Override
    public OrderGroupVO groupDetail(Long userId, String groupNo) {
        if (groupNo == null || groupNo.isBlank()) {
            throw new BizException("账单不存在");
        }
        OrderGroup group = orderGroupMapper.selectOne(new LambdaQueryWrapper<OrderGroup>()
                .eq(OrderGroup::getGroupNo, groupNo).last("limit 1"));
        if (group == null || !group.getUserId().equals(userId)) {
            throw new BizException("账单不存在");
        }
        List<Order> children = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getGroupNo, groupNo).orderByAsc(Order::getId));
        Map<Long, List<OrderItem>> itemMap = children.isEmpty() ? Map.of()
                : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .in(OrderItem::getOrderId, children.stream().map(Order::getId).toList()))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
        OrderGroupVO vo = new OrderGroupVO();
        vo.setGroupNo(group.getGroupNo());
        vo.setMerchantCount(group.getMerchantCount());
        vo.setStatus(group.getStatus());
        vo.setPayAmount(group.getPayAmount());
        vo.setTotalAmount(group.getTotalAmount());
        vo.setFreightAmount(group.getFreightAmount());
        vo.setCouponDiscount(group.getCouponDiscount());
        vo.setMemberDiscount(group.getMemberDiscount());
        vo.setPointsUsed(group.getPointsUsed());
        vo.setPointsDiscount(group.getPointsDiscount());
        vo.setDiscountAmount(group.getDiscountAmount());
        List<OrderVO> orderVOs = children.stream().map(o -> {
            OrderVO ov = toVO(o);
            ov.setItems(itemMap.getOrDefault(o.getId(), List.of()).stream().map(this::toItemVO).toList());
            return ov;
        }).collect(Collectors.toList());
        fillMerchantNames(orderVOs);
        if (!orderVOs.isEmpty()) {
            vo.setOrderNo(orderVOs.get(0).getOrderNo());
            vo.setId(orderVOs.get(0).getId());
        }
        vo.setOrders(orderVOs);
        return vo;
    }

    /** 金额按商品金额基数比例分摊（HALF_UP 2 位），尾差全部并入最大子单，保证 Σ分摊 == 总额。 */
    private List<BigDecimal> allocateAmount(BigDecimal total, List<BigDecimal> bases,
                                            BigDecimal groupBase, int maxIdx) {
        List<BigDecimal> shares = new ArrayList<>(bases.size());
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal base : bases) {
            BigDecimal share = groupBase.compareTo(BigDecimal.ZERO) == 0
                    ? BigDecimal.ZERO
                    : total.multiply(base).divide(groupBase, 2, RoundingMode.HALF_UP);
            shares.add(share);
            sum = sum.add(share);
        }
        shares.set(maxIdx, shares.get(maxIdx).add(total.subtract(sum)));
        return shares;
    }

    /** 积分数量按商品金额基数比例分摊（向下取整），尾差全部并入最大子单，保证 Σ分摊 == 总额。 */
    private List<Integer> allocatePoints(int total, List<BigDecimal> bases,
                                         BigDecimal groupBase, int maxIdx) {
        List<Integer> shares = new ArrayList<>(bases.size());
        int sum = 0;
        for (BigDecimal base : bases) {
            int share = groupBase.compareTo(BigDecimal.ZERO) == 0
                    ? 0
                    : BigDecimal.valueOf(total).multiply(base)
                            .divide(groupBase, 0, RoundingMode.FLOOR).intValue();
            shares.add(share);
            sum += share;
        }
        shares.set(maxIdx, shares.get(maxIdx) + (total - sum));
        return shares;
    }

    /** 组号：G + 时间戳 + 6 位随机，21 位（≤32），uk_group_no 唯一。 */
    private String generateGroupNo() {
        return "G" + new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new java.util.Date())
                + UUID.randomUUID().toString().replaceAll("-", "").substring(0, 6).toUpperCase();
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

    /**
     * 冷链覆盖判定：由城市 + 区县对照配送区域表算出（ColdChainService），不再采信 inColdZone。
     * 旧实现只校验「地址勾了 + 城市在表里」，于是 coldChainSupported=0 的区县（如成都近郊）
     * 照样能下冷链单；现在区县未命中任何区域一律按不覆盖处理。
     */
    private boolean coldChainCovered(Address address) {
        if (address == null) {
            return false;
        }
        return coldChainZoneService.evaluate(address.getCity(), address.getDistrict()).covered();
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

        // 1.4 跨店校验（H3）：订单只有一个 merchant_id，混合店铺会导致结算把整单实付打给其中一家、
        //     商家订单列表串店、配送按错误门店判定。
        // TODO(跨店拆单)：正式方案改为父订单 + 按商家子订单，结算/退款/发货按子单归属；
        //                 当前先在「下单」与「加购」两处强校验拒绝，避免资金错付。
        Long orderMerchantId = null;
        for (Product product : productMap.values()) {
            if (product.getMerchantId() == null) {
                continue;
            }
            if (orderMerchantId == null) {
                orderMerchantId = product.getMerchantId();
            } else if (!orderMerchantId.equals(product.getMerchantId())) {
                throw new BizException("购物车包含多个店铺的商品，暂不支持跨店合并结算，请分店铺分别下单");
            }
        }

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
        // P0-1 零库存现采现发：订单任一行为直发商品 → 整单 DROPSHIP（跳过平台库存扣减，向供应商下发采购单）
        boolean anyDropship = false;
        boolean allDropship = true;
        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderLine line : lines) {
            Product p = productMap.get(line.productId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                throw new BizException("商品不存在或已下架");
            }
            boolean dropship = "DROPSHIP".equals(p.getFulfillmentMode());
            anyDropship = anyDropship || dropship;
            allDropship = allDropship && dropship;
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
            // P0-1 产地直发：库存管理上移到供应商产能/今日可发量，跳过平台现货校验（产能预占=直发采购单）
            if (!dropship && (p.getStock() == null || p.getStock() < qty)) {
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
        if (needColdChain && !coldChainCovered(address)) {
            throw new BizException("订单含冷链商品，当前收货地址不在冷链配送覆盖区域，请更换地址");
        }
        // 2.1 冷链温控前置拦截（与发货拦截同口径）：异常时下单即提示，避免付款后才发现无法履约
        //     产地直发订单不经门店仓，本地温控记录不适用，跳过门店复检拦截
        if (needColdChain && !allDropship) {
            ColdChainIssueVO issue = coldChainService.findBreach(productIds);
            if (issue != null) {
                throw new BizException("冷链温控异常：「" + issue.getProductName() + "」当前 " + issue.getTemp()
                        + "℃，合规区间 " + issue.getZoneMin() + "~" + issue.getZoneMax()
                        + "℃，门店复检中；请稍后重试或移除该商品");
            }
        }

        // 2.5 库存预占（乐观锁：原子扣减，防超卖；任一商品不足则整单回滚，取消/超时会回补）
        String orderNo = generateOrderNo();
        // 先按商品对齐一次批次存量（同一商品多行时不能逐行对齐：商品库存已扣、批次未扣会误判为"批次多出"）
        for (Product p : productMap.values()) {
            if (!"DROPSHIP".equals(p.getFulfillmentMode())) {
                batchStockService.ensureBatches(p);
            }
        }
        for (OrderItem oi : orderItems) {
            Product dp = productMap.get(oi.getProductId());
            if (dp != null && "DROPSHIP".equals(dp.getFulfillmentMode())) {
                continue; // P0-1 直发：不扣平台库存（供应商产能预占由直发采购单承接）
            }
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
        //    秒杀/预售豁免起送价：活动价本身就低于区域起送价（种子里秒杀 6.9~25.9，起送 29/39/49），
        //    不豁免会让多数活动场次在真后端永远下不了单；镜像 activity.js 一直按豁免处理。
        //    只豁免起送价——配送范围校验与满额免邮照旧，不放开第十一轮红队补的那道门。
        BigDecimal freight = calcFreight(address, total,
                "SECKILL".equals(orderType) || "PRESALE".equals(orderType));

        // 3.5 半小时达判定：商家已开通 + 当前在营业时段 + 收货地址在门店覆盖区
        //     命中则订单标记 HALF_HOUR 并计算预计送达时间（拣货 5 分钟 + 配送 25 分钟）
        // 1.4 已强校验所有商品同商家，此处必然一致；TODO(跨店拆单) 后改为按子单归属
        Long merchantId = orderMerchantId != null
                ? orderMerchantId
                : productMap.values().iterator().next().getMerchantId();
        String deliveryMode = "STANDARD";
        LocalDateTime expectedArrivalTime = null;
        // R-02：预售订单走「产地预售·到期统一发货」，不享受半小时达即时拣货配送，
        // 故半小时达资格判定的同时必须排除 PRESALE 类型（否则支付后会被 autoPickup 提前发货）。
        // P0-1 分层原则：产地直发（DROPSHIP）跨省市 1-3 天，物理上不可能 30 分钟达，必须排除。
        if (!"PRESALE".equals(orderType) && !anyDropship && halfHourEligible(merchantId, address)) {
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
        // 配送渠道分流（市场化运力对接）：商家选「平台运力」时发单给平台（mock 达达），
        // 自有骑手池（RiderCapacity 调度引擎，论文 4.4）降级为兜底渠道——平台不可用时自动接管。
        // 渠道快照写在订单上（NULL=历史单，按 SELF 理解）。
        boolean platformChannel = "PLATFORM".equals(merchant == null ? null : merchant.getDeliveryChannel());
        boolean halfHour = "HALF_HOUR".equals(deliveryMode);
        // 就近调度并占用一名运力（在线 + 有并单余量 + 服务半径内 + 赶得上承诺时间），
        // 未命中时订单照常创建，商家端运力视图会给出未挂骑手的原因
        Long riderId = null;
        String riderName = null;
        Integer etaMinutes = null;
        if (distanceKm >= 0 && address.getLatitude() != null && address.getLongitude() != null) {
            etaMinutes = geoService.etaMinutes(distanceKm, halfHour);
            if (!platformChannel) {
                // 半小时达的硬承诺是 30 分钟；标准配送的送达时间由 ETA 推导，不额外设约束
                int promiseMinutes = halfHour ? 30 : 0;
                RiderCapacityService.ClaimOutcome claimed = riderCapacityService.claim(merchantId,
                        address.getLatitude().doubleValue(), address.getLongitude().doubleValue(),
                        etaMinutes, promiseMinutes);
                if (claimed.rider() != null) {
                    riderId = claimed.rider().getId();
                    riderName = claimed.rider().getName();
                }
            }
            if (!halfHour) {
                // 标准配送：用估算 ETA 给出预计送达时间（半小时达沿用 30 分钟规则）。
                // R-14 营业时段顺延：商家打烊时标准单不能按「即时拣配」承诺——
                // 深夜单若仍按 now+ETA 承诺，商家次日营业后才发货，SLA/D4 扫描会用绝对
                // expected_arrival_time 立即判超时并自动赔付（夜间单变「稳赔单」）。
                // 故非营业时段下单时，基准点顺延到下一营业开始时间（早于开始→当日 start，
                // 晚于结束→次日 start），ETA 从该基准起算，承诺真实可达。
                LocalDateTime base = LocalDateTime.now();
                LocalTime openStart = merchant == null || merchant.getBusinessStart() == null
                        ? LocalTime.of(8, 0) : merchant.getBusinessStart();
                LocalTime openEnd = merchant == null || merchant.getBusinessEnd() == null
                        ? LocalTime.of(22, 0) : merchant.getBusinessEnd();
                LocalTime nowClock = base.toLocalTime();
                if (nowClock.isBefore(openStart)) {
                    base = base.toLocalDate().atTime(openStart);
                } else if (nowClock.isAfter(openEnd)) {
                    base = base.toLocalDate().plusDays(1).atTime(openStart);
                }
                expectedArrivalTime = base.plusMinutes(etaMinutes);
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
        // P0-1：整单履约模式快照（含直发单，供商家直发看板与物流口径使用）
        order.setFulfillmentMode(anyDropship ? "DROPSHIP" : "HOLD");
        order.setExpectedArrivalTime(expectedArrivalTime);
        order.setDeliveryDistanceKm(distanceKm >= 0
                ? BigDecimal.valueOf(Math.round(distanceKm * 100.0) / 100.0) : null);
        order.setEtaMinutes(etaMinutes);
        order.setRiderId(riderId);
        order.setRiderName(riderName);
        order.setDeliveryChannel(platformChannel ? "PLATFORM" : "SELF");
        // 渠道标记来自请求上下文（?src= → X-Traffic-Source），四条建单流在此一处落库
        order.setTrafficSource(com.fresh.common.TrafficSourceContext.get());
        order.setReceiverName(address.getReceiver());
        order.setReceiverPhone(address.getPhone());
        order.setReceiverAddress(buildFullAddress(address));
        order.setRemark(remark);
        // 用户期望配送时间（null 表示尽快送达，不限制时段）
        order.setDeliveryDate(deliveryDate);
        order.setDeliverySlot(deliverySlot);
        orderMapper.insert(order);

        // 平台运力发单（mock 达达）：成功即挂平台骑手；平台不可用时自动降级自有运力
        // 调度引擎（RiderCapacity，论文 4.4）兜底——「市场化运力优先，自有运力兜底」双通道闭环。
        if (platformChannel) {
            try {
                platformDeliveryService.dispatch(order);
            } catch (PlatformDeliveryService.PlatformDeliveryException e) {
                log.warn("平台运力发单失败，降级自有运力 orderNo={} 原因={}", orderNo, e.getMessage());
                if (distanceKm >= 0 && address.getLatitude() != null && address.getLongitude() != null) {
                    int promiseMinutes = halfHour ? 30 : 0;
                    RiderCapacityService.ClaimOutcome claimed = riderCapacityService.claim(merchantId,
                            address.getLatitude().doubleValue(), address.getLongitude().doubleValue(),
                            etaMinutes, promiseMinutes);
                    if (claimed.rider() != null) {
                        order.setDeliveryChannel("SELF");
                        order.setRiderId(claimed.rider().getId());
                        order.setRiderName(claimed.rider().getName());
                        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                                .eq(Order::getId, order.getId())
                                .set(Order::getDeliveryChannel, "SELF")
                                .set(Order::getRiderId, order.getRiderId())
                                .set(Order::getRiderName, order.getRiderName()));
                    }
                }
                // 平台与自有都不可用：订单保持 PLATFORM 标记但不挂运力，
                // 商家端可手动发货（与无骑手旧口径一致），不做阻断
            }
        }

        for (OrderItem oi : orderItems) {
            oi.setOrderId(order.getId());
        }
        orderItems.forEach(orderItemMapper::insert);

        // 2.7 批次分配（FEFO）：订单行落库后再扣批次，记录"哪一行用了哪些批次"
        for (OrderItem oi : orderItems) {
            Product dp = productMap.get(oi.getProductId());
            if (dp != null && "DROPSHIP".equals(dp.getFulfillmentMode())) {
                continue; // P0-1 直发：货不经门店仓，无本地批次可分配
            }
            batchStockService.deductForOrder(oi.getProductId(), oi.getQuantity(),
                    order.getId(), oi.getId());
        }

        // 2.8 P0-1 产地直发：向供应商下发采购单（现采现发；供应商沿用该商品最近一次采购，
        //     资质过期/缺失时落「待补选」，绝不静默挂到无效供应商——入库/发运链路再校验）
        if (anyDropship) {
            for (OrderItem oi : orderItems) {
                Product dp = productMap.get(oi.getProductId());
                if (dp != null && "DROPSHIP".equals(dp.getFulfillmentMode())) {
                    purchaseService.dispatch(merchantId, dp.getId(), oi.getQuantity(), orderNo);
                }
            }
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
        long pageNo = page < 1 ? 1 : page;
        long pageSize = size < 1 ? 10 : size;
        String statusFilter = status != null && !status.isBlank() ? status : null;
        String orderNoFilter = orderNo != null && !orderNo.isBlank() ? orderNo : null;

        // 分页单位是「组」而不是「子单」：跨店合单的两张子单必须落在同一页，
        // 否则用户会看到半边账单（组头合计对不上、按钮状态也错）。total 同步改为账单数。
        long groupTotal = orderMapper.countGroupPage(userId, statusFilter, orderNoFilter);
        Page<OrderVO> voPage = new Page<>(pageNo, pageSize, groupTotal);
        long offset = (pageNo - 1) * pageSize;
        if (groupTotal == 0 || offset >= groupTotal) {
            return voPage;
        }
        List<GroupPageRow> rows = orderMapper.selectGroupPage(userId, statusFilter, orderNoFilter, offset, pageSize);
        if (rows.isEmpty()) {
            return voPage;
        }
        List<String> groupNos = rows.stream().map(GroupPageRow::getGroupNo).toList();

        // 回查这些组内的全部子单（不再叠加状态过滤）：一笔账单要么整组返回，要么不返回
        List<Order> children = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .and(w -> w.in(Order::getGroupNo, groupNos).or().in(Order::getOrderNo, groupNos))
                .orderByAsc(Order::getCreatedAt)
                .orderByAsc(Order::getId));
        Map<String, List<Order>> byGroup = children.stream().collect(Collectors.groupingBy(
                o -> o.getGroupNo() == null ? o.getOrderNo() : o.getGroupNo()));
        // 按「组」的排序回放，组内保持创建时间升序，保证同组子单在列表中连续
        List<Order> records = new ArrayList<>();
        for (GroupPageRow row : rows) {
            records.addAll(byGroup.getOrDefault(row.getGroupNo(), List.of()));
        }
        if (records.isEmpty()) {
            return voPage;
        }

        List<Long> orderIds = records.stream().map(Order::getId).toList();
        Map<Long, List<OrderItem>> itemMap = orderItemMapper.selectList(
                        new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));

        List<OrderVO> vos = records.stream().map(o -> {
            OrderVO vo = toVO(o);
            vo.setItems((itemMap.getOrDefault(o.getId(), List.of())).stream().map(this::toItemVO).toList());
            return vo;
        }).collect(Collectors.toList());
        // 跨店合单要按店铺分组展示，店铺名一次批量补齐（避免 N+1）
        fillMerchantNames(vos);
        voPage.setRecords(vos);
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
        fillMerchantNames(List.of(vo));
        return vo;
    }

    @Override
    @Transactional
    public void cancel(Long userId, String orderNo, String reason) {
        Order order = getOwned(userId, orderNo);
        // 跨店合单的待支付子单不允许单张取消：取消一张会让整组凑不齐、永远付不了款，
        // 必须走整组取消（cancelGroup）才能一次性回补全部资产并把组置 CLOSED。
        if ("CREATED".equals(order.getStatus()) && isGroupChild(order)) {
            throw new BizException("该订单属于合单，请取消整单");
        }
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
     * 取消整组（跨店合单待支付阶段）：组内全部 CREATED 子单一一次性取消，库存/券/积分/名额
     * 按现有取消链路回补（券只在最大子单核销、积分按子单分摊回退，合计恰好等于整组一次），
     * 组置 CLOSED（close_reason=USER_CANCEL）。
     *
     * <p>组级 CAS（CREATED→CLOSED）先抢占再动子单：与支付确认的 CREATED→PAID 互斥，
     * 要么整组被取消、要么整组被支付，不会出现「取消一半」。已支付/混入已支付子单明确拒绝，
     * 引导走按店铺退款；重复取消（组已 CLOSED）直接返回，幂等且不重复回补。</p>
     */
    @Override
    @Transactional
    public void cancelGroup(Long userId, String groupNo, String reason) {
        if (groupNo == null || groupNo.isBlank()) {
            throw new BizException("账单不存在");
        }
        OrderGroup group = orderGroupMapper.selectOne(new LambdaQueryWrapper<OrderGroup>()
                .eq(OrderGroup::getGroupNo, groupNo).last("limit 1"));
        if (group == null || !group.getUserId().equals(userId)) {
            throw new BizException("账单不存在");
        }
        if (OrderGroup.STATUS_PAID.equals(group.getStatus())) {
            throw new BizException("账单已支付，请按店铺申请退款");
        }
        // 幂等：已关闭（重复点击、或已被超时任务关单）直接返回，不再回补一次
        if (OrderGroup.STATUS_CLOSED.equals(group.getStatus())) {
            return;
        }

        List<Order> children = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .eq(Order::getGroupNo, groupNo)
                .orderByAsc(Order::getId));
        if (children.isEmpty()) {
            throw new BizException("账单内没有订单");
        }
        if (children.stream().anyMatch(o -> "PAID".equals(o.getStatus()))) {
            throw new BizException("账单内已有店铺订单支付成功，无法整单取消，请按店铺申请退款");
        }

        // 组级 CAS：只有 CREATED→CLOSED 抢占成功才继续，与支付回调互斥
        int claimed = orderGroupMapper.update(null, new LambdaUpdateWrapper<OrderGroup>()
                .eq(OrderGroup::getId, group.getId())
                .eq(OrderGroup::getStatus, OrderGroup.STATUS_CREATED)
                .set(OrderGroup::getStatus, OrderGroup.STATUS_CLOSED)
                .set(OrderGroup::getCloseReason, OrderGroup.CLOSE_REASON_USER_CANCEL)
                .set(OrderGroup::getUpdateTime, LocalDateTime.now()));
        if (claimed == 0) {
            OrderGroup latest = orderGroupMapper.selectById(group.getId());
            if (latest != null && OrderGroup.STATUS_CLOSED.equals(latest.getStatus())) {
                return; // 并发下已被关闭：幂等返回
            }
            if (latest != null && OrderGroup.STATUS_PAID.equals(latest.getStatus())) {
                throw new BizException("账单已支付，请按店铺申请退款");
            }
            throw new BizException("账单状态已变更，请刷新后重试");
        }

        String reasonText = reason == null || reason.isBlank() ? "用户取消合单" : reason.trim();
        for (Order child : children) {
            // 已是 CANCELLED/其他终态的子单跳过（其资产此前已回补，不能重复归还）
            if ("CREATED".equals(child.getStatus())) {
                doCancel(child, reasonText);
            }
        }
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

    /** 是否已完成拣货打包（存在「已打包」轨迹节点） */
    private boolean packed(Order order) {
        try {
            return logisticsService.listByOrderId(order.getId()).stream()
                    .anyMatch(t -> t.getNode() != null && t.getNode().contains("打包"));
        } catch (Exception e) {
            return false;
        }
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
        // 已有退款在审时不得再开第二笔（剩余可退额度不扣待审核退款，会重复退）
        if ("APPLIED".equals(order.getRefundStatus()) || "APPROVED".equals(order.getRefundStatus())) {
            throw new BizException("退款申请正在审核中，请勿重复申请");
        }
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
        Payment alipayPending = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .eq(Payment::getChannel, "ALIPAY")
                .eq(Payment::getStatus, "PENDING")
                .last("limit 1"));
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .eq(Payment::getStatus, "PENDING")
                .set(Payment::getStatus, "FAILED"));
        if (alipayPending != null && alipayGatewayService.enabled()) {
            // 未支付订单取消后同步关闭支付宝交易；关单失败仅记录，本地取消与库存回补不回滚
            try {
                boolean closed = alipayGatewayService.close(alipayPending.getPayNo());
                if (!closed) {
                    log.warn("支付宝关单未成功，需人工核对 payNo={}", alipayPending.getPayNo());
                }
            } catch (Exception e) {
                log.warn("支付宝关单异常 payNo={}: {}", alipayPending.getPayNo(), e.getMessage());
            }
        }
        // 回补预占库存（下单时已扣，取消需归还）
        restoreStock(order.getId(), order.getOrderNo(), reason);
        // 退回本单占用的优惠券与抵扣积分（否则用户取消待支付订单会白丢券和积分）
        couponService.releaseByOrderNo(order.getOrderNo());
        if (order.getPointsUsed() != null && order.getPointsUsed() > 0) {
            memberService.refundPoints(order.getUserId(), order.getPointsUsed(), order.getOrderNo());
        }
        // 释放秒杀/预售参与名额（删除参与记录 + 回补活动库存），允许重新参与
        participationCleaner.releaseByOrderId(order.getId());
        // 释放占用的骑手运力（本单已取消，骑手名下无其他在途单即回空闲）
        riderCapacityService.release(order.getRiderId());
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
        Map<Long, Product> products = loadProducts(items.stream().map(OrderItem::getProductId).distinct().toList());
        for (OrderItem it : items) {
            int remain = nzInt(it.getQuantity())
                    - (refundedQty == null ? 0 : refundedQty.getOrDefault(it.getId(), 0));
            if (remain <= 0) {
                continue; // 该行已在之前的部分退款中全部退过，无剩余可回补
            }
            // 产地直发（DROPSHIP）商品下单时未占用库存，取消/退款也不得回补，
            // 否则会凭空增加 stock 与批次可用量，长期累积后导致超卖。
            if (isDropship(products.get(it.getProductId()))) {
                continue;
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

    /** 批量取商品（取消/退款回补时用于判定履约模式） */
    private Map<Long, Product> loadProducts(List<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
    }

    /** 产地直发：下单不占库存，取消/退款也不能回补库存 */
    private boolean isDropship(Product product) {
        return product != null && "DROPSHIP".equals(product.getFulfillmentMode());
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

    /**
     * 日销汇总逆向：只回退「支付当日」那一行。
     * 正向 PaymentConfirmProcessor.accumulateDailySales 以 (statDate=支付日, productId) 累加，
     * 逆向若只按 productId 过滤会命中该商品全部历史行——实测一次 2 件退款把近 60 天
     * 每天各抽走 2 件、金额各抽走 97.86 元，日均销量与以销定采采购量随之系统性失真（T21）。
     */
    private void rollbackDailySales(Long productId, int qty, BigDecimal amount, LocalDateTime payTime) {
        if (productId == null || qty <= 0 || payTime == null) {
            return; // 未支付过的订单，正向从未累加，无需回退
        }
        BigDecimal amt = amount == null ? BigDecimal.ZERO : amount;
        salesDailyMapper.update(null, new LambdaUpdateWrapper<SalesDaily>()
                .eq(SalesDaily::getProductId, productId)
                .eq(SalesDaily::getStatDate, payTime.toLocalDate())
                .setSql("quantity = GREATEST(quantity - " + qty + ", 0)"
                        + ", amount = GREATEST(amount - " + amt.toPlainString() + ", 0)"));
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
        // 履约完成：释放该单占用的骑手运力
        riderCapacityService.release(order.getRiderId());
        // 邀请奖励改为「首单完成后」发放（幂等：rewarded 标记 + bizNo 唯一键），失败不影响履约完成
        try {
            inviteService.rewardOnFirstCompleted(order.getUserId());
        } catch (Exception e) {
            log.warn("邀请奖励发放失败 orderNo={}: {}", order.getOrderNo(), e.getMessage());
        }
    }

    @Override
    @Transactional
    public boolean markPaid(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            return false;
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
            // 失败必须让调用方感知：已取消的单不能再把支付单置成功（否则就是「钱收了、单没了」）
            return false;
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
        return true;
    }

    /**
     * 支付确认时订单已关闭的补偿退款（H2）。
     *
     * <p>典型场景：支付通知/回查与超时取消并发，订单已被取消、库存已回补，
     * 但支付渠道确实收到了钱。此时不能把订单翻回已支付（货已释放），
     * 必须在独立事务里把支付单置 REFUNDING 并原路退回，避免「钱收了、单没了」。</p>
     *
     * <p>REQUIRES_NEW 的原因：调用方随后会抛业务异常回滚外层事务，补偿必须先行落库。</p>
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean refundClosedOrder(String orderNo, String payNo, String reason) {
        Payment payment = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getPayNo, payNo).last("limit 1"));
        if (payment == null) {
            return false;
        }
        if ("REFUNDED".equals(payment.getStatus())) {
            return true; // 已退款，幂等
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order != null && "CREATED".equals(order.getStatus())) {
            return false; // 订单仍待支付，不应触发退款
        }
        String refundNo = order == null ? "PC" + payNo : "PC" + order.getOrderNo();
        LocalDateTime now = LocalDateTime.now();
        int rows = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getPayNo, payNo)
                .in(Payment::getStatus, "PENDING", "FAILED", "SUCCESS", "REFUNDING")
                .set(Payment::getStatus, "REFUNDING")
                .set(Payment::getRefundNo, refundNo)
                .set(Payment::getRefundAmount, payment.getAmount())
                .set(Payment::getRefundTime, now));
        if (rows == 0) {
            // 并发下已被其他退款流程置 REFUNDED/REFUNDING
            Payment latest = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo).last("limit 1"));
            return latest != null && ("REFUNDED".equals(latest.getStatus())
                    || "REFUNDING".equals(latest.getStatus()));
        }

        // 支付宝真实退款：outRequestNo 复用 refundNo，网络异常/重试可幂等重放。
        // 演示渠道或未配置支付宝时直接按本地已退款处理（该渠道本来就没有真实出金）。
        boolean refunded = !"ALIPAY".equals(payment.getChannel()) || !alipayGatewayService.enabled();
        if (!refunded) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    payNo, payment.getAmount(), refundNo, reason);
            if (result.success() && "Y".equals(result.fundChange())) {
                refunded = true;
            } else if (result.success()) {
                // fund_change 非 Y 时必须用退款查询确认，不能推断退款成功
                refunded = alipayGatewayService.refundQuery(payNo, refundNo).refundSucceeded();
            }
            if (!refunded) {
                notifyAdminsRefundReview(orderNo, payment.getAmount(), refundNo,
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            }
        }
        if (refunded) {
            paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                    .eq(Payment::getPayNo, payNo)
                    .eq(Payment::getStatus, "REFUNDING")
                    .set(Payment::getStatus, "REFUNDED"));
        } else {
            log.error("订单关闭退款未确认，支付单保持 REFUNDING 待人工核对 payNo={} orderNo={}", payNo, orderNo);
        }

        if (order != null) {
            LambdaUpdateWrapper<Order> uw = new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getStatus, "CANCELLED")
                    .set(Order::getRefundStatus, refunded ? "REFUNDED" : "REFUNDING")
                    .set(Order::getRefundNo, refundNo)
                    .set(Order::getRefundAmount, payment.getAmount())
                    .set(Order::getRefundReason, reason);
            if (refunded) {
                uw.set(Order::getRefundTime, now);
            }
            orderMapper.update(null, uw);
            // 异常事件告警：订单已关闭却收到钱，即使自动退款成功也要让管理员看到资金链路
            notifyAdminsClosedPaid(orderNo, payment.getAmount(), refundNo, refunded);
            notificationService.create(order.getUserId(), "ORDER", "支付款将原路退回",
                    "订单 " + orderNo + " 已关闭，支付金额 ¥" + payment.getAmount()
                            + " 将原路退回；到账时间以支付渠道为准。",
                    "CLOSED_PAID:" + orderNo, "/order/" + orderNo);
        }
        return true;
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
            // 同一商品可能被拆成多行提交，先按 orderItemId 汇总再校验剩余件数，
            // 否则逐行校验会各自通过、累计退款件数超卖（T4.1：1 件商品退 2 件款）
            Map<Long, Integer> qtyByItem = new java.util.LinkedHashMap<>();
            for (RefundLine line : lines) {
                if (line == null || line.getOrderItemId() == null) {
                    continue;
                }
                int qty = line.getQuantity() == null ? 0 : line.getQuantity();
                if (qty <= 0) {
                    throw new BizException("退款件数必须大于 0");
                }
                qtyByItem.merge(line.getOrderItemId(), qty, Integer::sum);
            }
            for (Map.Entry<Long, Integer> e : qtyByItem.entrySet()) {
                OrderItem it = byId.get(e.getKey());
                if (it == null) {
                    throw new BizException("退款商品不属于该订单");
                }
                int remain = nzInt(it.getQuantity()) - refundedQty.getOrDefault(it.getId(), 0);
                if (e.getValue() > remain) {
                    throw new BizException("「" + it.getProductName() + "」最多可退 " + remain + " 件");
                }
                refundItems.add(newRefundItem(it, e.getValue()));
                lineGoods = lineGoods.add(nz(it.getPrice()).multiply(BigDecimal.valueOf(e.getValue())));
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
                            + "。您可修改退款原因后重新提交，或申请平台介入。",
                    "REFUND_REJECT:" + order.getOrderNo(),
                    "/order/" + order.getOrderNo() + "?escalate=1");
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
        // 审核时二次封顶：申请提交后订单可能又发生补偿（SLA 超时赔 / 售后 / 平台介入），
        // 本次实退不得超过「实付 - 已退/已补偿」，否则两条资金通道合计会超过实付
        BigDecimal remaining = compensableRemaining(order);
        if (remaining.signum() <= 0) {
            throw new BizException("该订单累计退款/补偿已达实付金额，无法继续退款");
        }
        if (currentRefund != null) {
            BigDecimal wanted = nz(currentRefund.getAmount());
            BigDecimal capped = wanted.min(remaining);
            if (capped.compareTo(wanted) < 0) {
                orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                        .eq(OrderRefund::getId, currentRefund.getId())
                        .set(OrderRefund::getAmount, capped));
                currentRefund.setAmount(capped);
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .set(Order::getRefundAmount, capped));
                order.setRefundAmount(capped);
            }
        } else if (nz(order.getRefundAmount()).compareTo(remaining) > 0) {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .set(Order::getRefundAmount, remaining));
            order.setRefundAmount(remaining);
        }
        if (currentRefund != null && "PARTIAL".equals(currentRefund.getKind())) {
            executePartialRefund(order, currentRefund, auditRemark);
        } else {
            executeRefund(order, auditRemark);
        }
    }

    @Override
    @Transactional
    public String platformApproveRefund(String orderNo, String refundNo, String remark) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        if (!"REJECTED".equals(order.getRefundStatus())) {
            throw new BizException("订单退款状态已变化（用户可能已重新申请），请刷新后重新核实");
        }
        OrderRefund refund = orderRefundMapper.selectOne(new LambdaQueryWrapper<OrderRefund>()
                .eq(OrderRefund::getRefundNo, refundNo).last("limit 1"));
        if (refund == null || !"REJECTED".equals(refund.getStatus())) {
            throw new BizException("原退款单不存在或状态已变更，无法执行平台判退");
        }
        String kind = refund.getKind() == null ? "FULL" : refund.getKind();
        // 抢占：REJECTED → APPLIED（最终由执行内核 CAS APPLIED → REFUNDED，防重复退款）
        int orderClaimed = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getRefundStatus, "REJECTED")
                .set(Order::getRefundStatus, "APPROVED")
                .set(Order::getRefundAuditRemark, remark));
        if (orderClaimed == 0) {
            throw new BizException("退款状态已变更，请刷新后重试");
        }
        int refundClaimed = orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                .eq(OrderRefund::getId, refund.getId())
                .eq(OrderRefund::getStatus, "REJECTED")
                .set(OrderRefund::getStatus, "APPLIED"));
        if (refundClaimed == 0) {
            throw new BizException("退款单状态已变更，请刷新后重试");
        }
        // 平台判退同样二次封顶：驳回期间可能已发生售后补偿/SLA 赔付
        BigDecimal remaining = compensableRemaining(order);
        if (remaining.signum() <= 0) {
            throw new BizException("该订单累计退款/补偿已达实付金额，无法继续退款");
        }
        if ("PARTIAL".equals(kind)) {
            BigDecimal capped = nz(refund.getAmount()).min(remaining);
            if (capped.compareTo(nz(refund.getAmount())) < 0) {
                orderRefundMapper.update(null, new LambdaUpdateWrapper<OrderRefund>()
                        .eq(OrderRefund::getId, refund.getId())
                        .set(OrderRefund::getAmount, capped));
                refund.setAmount(capped);
            }
            executePartialRefund(order, refund, remark);
        } else {
            BigDecimal amount = nz(refund.getAmount()).compareTo(BigDecimal.ZERO) > 0
                    ? nz(refund.getAmount()) : nz(order.getPayAmount());
            amount = amount.min(remaining);
            executeRefundCore(order, refund.getRefundNo(), amount, LocalDateTime.now(), null);
        }
        return refund.getRefundNo();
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

        // 1. 支付单：退款额在 SQL 内自增（并发两笔部分退款各自基于旧值时，读改写会丢一笔）
        Payment pay = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .last("limit 1"));
        if (pay == null) {
            throw new BizException("未找到该订单的成功支付记录，无法退款");
        }
        int payUpdated = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .set(Payment::getRefundNo, refund.getRefundNo())
                .set(Payment::getRefundTime, now)
                .setSql("refund_amount = COALESCE(refund_amount, 0) + " + amount.toPlainString()));
        if (payUpdated == 0) {
            throw new BizException("支付单状态已变更，请刷新后重试");
        }
        Payment paidAfter = paymentMapper.selectById(pay.getId());
        BigDecimal totalRefunded = nz(paidAfter.getRefundAmount());
        // 状态更新以「刚写入的累计额」为 CAS 条件：若期间又有退款累加，交给那一笔决定终态
        paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getId, pay.getId())
                .eq(Payment::getRefundAmount, totalRefunded)
                .set(Payment::getStatus,
                        totalRefunded.compareTo(nz(pay.getAmount())) >= 0 ? "REFUNDED" : "PARTIALLY_REFUNDED"));

        // 2. 订单：状态不动，累计部分退款额同样是 SQL 自增
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .ne(Order::getStatus, "CANCELLED")
                .set(Order::getRefundStatus, "PARTIAL_REFUNDED")
                .set(Order::getRefundTime, now)
                .setSql("partial_refund_amount = COALESCE(partial_refund_amount, 0) + "
                        + amount.toPlainString()));

        // 3. 库存回补 + 销量回退（只动退款明细里的行；GREATEST 防风控口径出现负销量）
        //    两条口径必须分开：货已出仓（shipTime 非空）时生鲜「仅退款不退货」，商品不回仓，
        //    回补即库存虚高 → 超卖（R-04，与全额退款第 3 步同一门控）；而销量是需求口径，
        //    退款成交不该再计一次，无论是否发货都要回退（R-06）。
        Map<Long, Product> products = loadProducts(
                items.stream().map(OrderRefundItem::getProductId).distinct().toList());
        for (OrderRefundItem ri : items) {
            int qty = nzInt(ri.getQuantity());
            if (qty <= 0) {
                continue;
            }
            // 产地直发商品下单时未扣库存，退款也不回补（与全额退款 restoreStock 同口径）
            if (order.getShipTime() == null && !isDropship(products.get(ri.getProductId()))) {
                productMapper.update(null, new LambdaUpdateWrapper<Product>()
                        .eq(Product::getId, ri.getProductId())
                        .setSql("stock = stock + " + qty));
                stockLogService.record(ri.getProductId(), qty, "REFUND_PARTIAL",
                        order.getOrderNo(), "部分退款回补库存", null);
                // 批次回补：按订单行台账回到原批次
                batchStockService.restoreForOrderItem(ri.getOrderItemId(), ri.getProductId(), qty);
            }
            productMapper.update(null, new LambdaUpdateWrapper<Product>()
                    .eq(Product::getId, ri.getProductId())
                    .setSql("sales = GREATEST(sales - " + qty + ", 0)"));
            rollbackDailySales(ri.getProductId(), qty, nz(ri.getAmount()), order.getPayTime());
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

    /** 退款/赔付后作废该订单的发票（一单一票，作废后按新净额重开）。
     *  APPLIED 也要作废：只红冲 ISSUED 会让「先申请开票、后退款」的票按原实付开出（T14）。 */
    private void cancelInvoicesOnRefund(Long orderId, String remark) {
        invoiceMapper.update(null, new LambdaUpdateWrapper<Invoice>()
                .eq(Invoice::getOrderId, orderId)
                .in(Invoice::getStatus, "APPLIED", "ISSUED")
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
        // 先定位真实渠道支付单（后续会把支付单置 REFUNDED，必须在更新前取渠道）
        Payment alipayPaid = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .eq(Payment::getChannel, "ALIPAY")
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .last("limit 1"));
        // 1. 支付单置已退款（仅 SUCCESS → REFUNDED 成功才继续，保证退款只执行一次）
        // P3-1 兼容：同一订单可能先做过部分退款（支付单已是 PARTIALLY_REFUNDED），
        // 此时剩余金额的全额退款仍须能执行，故 CAS 同时接受两种前态；
        // 退款额按「已退 + 本次」累加，支付单上始终是累计退款总额。
        // 退款额按「已退 + 本次」在 SQL 内累加：并发部分退款先提交时，读到的旧值不能覆盖其增量
        int refunded = paymentMapper.update(null, new LambdaUpdateWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED")
                .set(Payment::getStatus, "REFUNDED")
                .set(Payment::getRefundNo, refundNo)
                .set(Payment::getRefundTime, now)
                .setSql("refund_amount = COALESCE(refund_amount, 0) + " + refundAmount.toPlainString()));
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
        // 全额退款后订单已置取消，不再需要履约：释放占用的骑手运力
        riderCapacityService.release(order.getRiderId());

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
            rollbackDailySales(item.getProductId(), remain, rowAmount, order.getPayTime());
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

        // 支付宝真实退款：outRequestNo 复用本地 refundNo，网络异常/重试可幂等重放
        if (alipayPaid != null && alipayGatewayService.enabled()) {
            AlipayGatewayService.RefundResult result = alipayGatewayService.refund(
                    alipayPaid.getPayNo(), refundAmount, refundNo, cancelReason);
            if (!result.success()) {
                log.error("支付宝退款失败，本地已标记退款，需人工核对 payNo={} outRequestNo={} subCode={}",
                        alipayPaid.getPayNo(), refundNo, result.subCode());
                notifyAdminsRefundReview(order.getOrderNo(), refundAmount, refundNo,
                        "网关未受理：" + (result.subMsg() == null ? result.subCode() : result.subMsg()));
            } else if (!"Y".equals(result.fundChange())) {
                // fund_change 非 Y 时必须用退款查询确认，不能推断退款成功
                AlipayGatewayService.RefundQueryResult query =
                        alipayGatewayService.refundQuery(alipayPaid.getPayNo(), refundNo);
                if (query.refundSucceeded()) {
                    log.info("支付宝退款查询确认成功 payNo={} outRequestNo={}", alipayPaid.getPayNo(), refundNo);
                } else {
                    log.warn("支付宝退款受理但资金未确认变化，需人工核对 payNo={} outRequestNo={} refundStatus={}",
                            alipayPaid.getPayNo(), refundNo, query.refundStatus());
                    notifyAdminsRefundReview(order.getOrderNo(), refundAmount, refundNo,
                            "受理但资金未确认（refundStatus=" + query.refundStatus() + "）");
                }
            }
        }
    }

    /**
     * 支付宝出金未确认时通知全部管理员人工核对（与演示镜像 lib/refund.js 同一口径）：
     * 本地台账已按业务规则标记退款，但钱是否真退出去必须由人复核，不能静默。
     */
    private void notifyAdminsRefundReview(String orderNo, java.math.BigDecimal amount, String refundNo, String why) {
        try {
            for (com.fresh.entity.User admin : userMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.User>().eq(com.fresh.entity.User::getRole, "ADMIN"))) {
                notificationService.create(admin.getId(), "SYSTEM", "退款需人工核对",
                        String.format("订单 %s 业务侧已退款 ¥%s（退款单 %s），但支付宝未确认出金：%s。"
                                + "请到支付宝商户平台核对后手工退款。", orderNo, amount.toPlainString(), refundNo, why),
                        "REFUND_REVIEW:" + refundNo, "/admin/finance");
            }
        } catch (Exception e) {
            log.warn("退款人工核对通知发送失败 orderNo={}: {}", orderNo, e.getMessage());
        }
    }

    /**
     * 告警：订单已关闭但收到了支付（H2 竞态），即使已自动退款也要留痕给管理员。
     * bizNo 按订单号幂等，重复回调不会重复通知。
     */
    private void notifyAdminsClosedPaid(String orderNo, BigDecimal amount, String refundNo, boolean refunded) {
        try {
            for (com.fresh.entity.User admin : userMapper.selectList(
                    new LambdaQueryWrapper<com.fresh.entity.User>()
                            .eq(com.fresh.entity.User::getRole, "ADMIN"))) {
                notificationService.create(admin.getId(), "SYSTEM", "已关闭订单收到支付",
                        String.format("订单 %s 已关闭但收到支付 ¥%s，系统已发起原路退款（退款单 %s，当前状态：%s）。"
                                        + "请关注资金是否到账。",
                                orderNo, amount.toPlainString(), refundNo, refunded ? "已退款" : "退款中/待人工核对"),
                        "CLOSED_PAID_ALERT:" + orderNo, "/admin/finance");
            }
        } catch (Exception e) {
            log.warn("已关闭订单支付告警发送失败 orderNo={}: {}", orderNo, e.getMessage());
        }
    }

    /** 生成退款单号：R + 时间戳 + 8 位随机大写（申请退款与用户取消未发货共用） */
    @Override
    @org.springframework.transaction.annotation.Transactional
    public String compensate(Long userId, String orderNo, String reason, BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("赔付金额必须大于 0");
        }
        Order order = getOwned(userId, orderNo);
        // 订单行锁：同一订单的并发补偿/退款串行化，下面的累计封顶才有意义
        order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getId, order.getId()).last("FOR UPDATE"));
        BigDecimal remaining = compensableRemaining(order);
        if (remaining.signum() <= 0) {
            throw new BizException("该订单累计退款/补偿已达实付金额，无法继续赔付");
        }
        if (amount.compareTo(remaining) > 0) {
            throw new BizException("赔付金额超过订单剩余可赔额度 ¥"
                    + remaining.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        }
        // 取原支付单渠道作为回款渠道（MOCK 下仅作记录），无则回退 MOCK
        Payment src = paymentMapper.selectOne(new LambdaQueryWrapper<Payment>()
                .eq(Payment::getOrderId, order.getId())
                .in(Payment::getStatus, "SUCCESS", "PARTIALLY_REFUNDED", "REFUNDED")
                .last("limit 1"));
        String channel = src == null ? "MOCK" : (src.getChannel() == null ? "MOCK" : src.getChannel());
        String refundNo = genRefundNo();
        Payment comp = new Payment();
        // 纯毫秒时间戳并发同毫秒会撞 uk_pay_no，补 4 位随机后缀
        comp.setPayNo("COMP" + System.currentTimeMillis() % 10000000000L
                + UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase());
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
        // 赔付改变净支付额：待开/已开的发票金额随之失真，作废后按新净额重开（T14）
        cancelInvoicesOnRefund(order.getId(), "赔付 ¥" + amount.toPlainString());
        // 注意：不修改订单状态/不回补库存/不释放券与积分——这是「商品还在、只赔瑕疵部分」的精准补偿，
        // 与 executeRefundCore 整单退款路径严格区分，避免把正常订单误取消。
        return refundNo;
    }

    @Override
    public BigDecimal compensableRemaining(Long orderId) {
        Order order = orderMapper.selectById(orderId);
        return order == null ? BigDecimal.ZERO : compensableRemaining(order);
    }

    /** 实付 - 已退款/已补偿累计；所有赔付出口（售后、平台介入、SLA 超时赔）共用的硬天花板 */
    private BigDecimal compensableRemaining(Order order) {
        BigDecimal refunded = paymentMapper.selectList(new LambdaQueryWrapper<Payment>()
                        .eq(Payment::getOrderId, order.getId()))
                .stream()
                .map(p -> nz(p.getRefundAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return nz(order.getPayAmount()).subtract(refunded).max(BigDecimal.ZERO);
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

    /** 是否跨店合单的子单：组号 ≠ 本单号（单店铺订单的 group_no 已回填为自身订单号） */
    private boolean isGroupChild(Order order) {
        String groupNo = order.getGroupNo();
        return groupNo != null && !groupNo.isBlank() && !groupNo.equals(order.getOrderNo());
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

    /** 批量补齐订单所属店铺名（跨店合单列表/详情按店铺分组展示用；一次查询避免 N+1） */
    private void fillMerchantNames(List<OrderVO> vos) {
        List<Long> merchantIds = vos.stream().map(OrderVO::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        if (merchantIds.isEmpty()) {
            return;
        }
        Map<Long, Merchant> merchantMap = merchantMapper.selectBatchIds(merchantIds).stream()
                .collect(Collectors.toMap(Merchant::getId, Function.identity(), (a, b) -> a));
        for (OrderVO vo : vos) {
            Merchant m = vo.getMerchantId() == null ? null : merchantMap.get(vo.getMerchantId());
            if (m != null) {
                vo.setMerchantName(m.getShopName());
            }
        }
    }

    private OrderVO toVO(Order o) {
        OrderVO vo = new OrderVO();
        vo.setId(o.getId());
        vo.setOrderNo(o.getOrderNo());
        vo.setGroupNo(o.getGroupNo());
        vo.setMerchantId(o.getMerchantId());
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
        vo.setDeliveryChannel(o.getDeliveryChannel());
        vo.setPlatformShipNo(o.getPlatformShipNo());
        vo.setPlatformRider(o.getPlatformRider());
        vo.setTrafficSource(o.getTrafficSource());
        vo.setPickingStarted(pickingStarted(o));
        vo.setPacked(packed(o));

        // 已支付未发货的冷链单：温控异常时给两端同一份「暂缓发货」依据
        if ("PAID".equals(o.getStatus()) && "COLD_CHAIN".equals(o.getDeliveryType())) {
            List<Long> coldProductIds = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                            .eq(OrderItem::getOrderId, o.getId()))
                    .stream().map(OrderItem::getProductId).toList();
            ColdChainIssueVO coldHold = coldChainService.findBreach(coldProductIds);
            if (coldHold != null) {
                vo.setColdBlocked(true);
                vo.setColdHold(coldHold);
            }
        }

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
        return calcFreight(address, total, false);
    }

    /** allowBelowMin：活动单（秒杀/预售）豁免起送价，其余校验一律照旧 */
    private BigDecimal calcFreight(Address address, BigDecimal total, boolean allowBelowMin) {
        // R-13 口径（文档批明示）：起送价与满额免邮均按「商品折后总额（券/积分抵扣前）」校验——
        // 防止用大额券把实付压到门槛以下白嫖运费；运费本身也不参与该门槛。
        String city = address.getCity();
        List<DeliveryZone> zones = deliveryZoneMapper.selectList(null);
        DeliveryZone zone = city == null || city.isBlank() ? null : zones.stream()
                .filter(z -> z.getCity() != null
                        && (city.contains(z.getCity()) || z.getCity().contains(city)))
                .findFirst().orElse(null);
        // 第十一轮红队：地址城市不落在任何配送区域时曾被当作「免运费+免起送价」放行，
        // 任何不在覆盖范围内的地址都能零运费下单。这里必须显式拒绝。
        if (zone == null) {
            throw new BizException("当前收货地址不在配送范围内，请更换地址后再下单");
        }
        BigDecimal fee = zone.getDeliveryFee() == null ? BigDecimal.ZERO : zone.getDeliveryFee();
        BigDecimal min = zone.getMinOrderAmount() == null ? BigDecimal.ZERO : zone.getMinOrderAmount();
        if (!allowBelowMin && min.compareTo(BigDecimal.ZERO) > 0 && total.compareTo(min) < 0) {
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

    /** 导出 CSV 的时间列格式：与前端既有导出（formatTime）一致，精确到分钟 */
    private static final DateTimeFormatter MERCHANT_EXPORT_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Override
    public long countMerchantOrders(Long merchantId, String status) {
        return orderMapper.selectCount(merchantExportWrapper(merchantId, status));
    }

    @Override
    public long exportMerchantOrdersCsv(Long merchantId, String status, long maxRows, OutputStream out) {
        try {
            Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
            // BOM：Excel 直接打开中文不乱码，与前端既有导出一致
            writer.write('\ufeff');
            writer.write("\"订单号\",\"状态\",\"类型\",\"实付金额\",\"收货人\",\"电话\",\"下单时间\"\r\n");
            long written = 0;
            long pageNo = 1;
            boolean truncated = false;
            // 逐页查询、逐行写出：内存中只保留当前页（500 行），不累积全量
            while (true) {
                // searchCount=false：翻页循环不需要每页都做一次 count
                List<Order> records = orderMapper.selectPage(
                        new Page<>(pageNo, MERCHANT_EXPORT_PAGE_SIZE, false),
                        merchantExportWrapper(merchantId, status)).getRecords();
                if (records.isEmpty()) {
                    break;
                }
                for (Order order : records) {
                    if (written >= maxRows) {
                        // 本页还有未写出的行 → 命中上限，稍后追加显式截断说明
                        truncated = true;
                        break;
                    }
                    writer.write(csvRow(order));
                    written++;
                }
                if (truncated || records.size() < MERCHANT_EXPORT_PAGE_SIZE) {
                    break;
                }
                pageNo++;
            }
            if (truncated) {
                writer.write("\"# 已按上限截断：本次最多导出 " + maxRows
                        + " 条，请缩小筛选条件（状态）后分批导出\"\r\n");
            }
            writer.flush();
            return written;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 导出查询条件：商家隔离 + 可选状态过滤；排序固定 created_at desc, id desc，保证翻页不重不漏 */
    private LambdaQueryWrapper<Order> merchantExportWrapper(Long merchantId, String status) {
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .eq(Order::getMerchantId, merchantId)
                .orderByDesc(Order::getCreatedAt)
                .orderByDesc(Order::getId);
        if (status != null && !status.isBlank()) {
            wrapper.eq(Order::getStatus, status);
        }
        return wrapper;
    }

    /** 一行 CSV：字段与列序与前端既有导出保持一致（订单号/状态/类型/实付/收货人/电话/下单时间） */
    private String csvRow(Order order) {
        String[] cells = {
                order.getOrderNo(),
                statusText(order.getStatus()),
                orderTypeText(order.getOrderType()),
                order.getPayAmount() == null ? "" : order.getPayAmount().toPlainString(),
                order.getReceiverName(),
                order.getReceiverPhone(),
                order.getCreatedAt() == null ? "" : order.getCreatedAt().format(MERCHANT_EXPORT_TIME_FORMAT)
        };
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                line.append(',');
            }
            line.append(csvCell(cells[i]));
        }
        return line.append("\r\n").toString();
    }

    /** 单元格转义：整体加引号、内部双引号翻倍，null 输出空串，避免逗号/换行破坏列结构 */
    private String csvCell(String value) {
        if (value == null) {
            return "\"\"";
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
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
        fillMerchantNames(List.of(vo));
        return vo;
    }

    @Override
    public OrderVO redispatch(Long merchantId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getMerchantId().equals(merchantId)) {
            throw new BizException("订单不存在或无权操作");
        }
        if ("PLATFORM".equals(order.getDeliveryChannel())) {
            throw new BizException("平台运力单由平台派送，无需重新派单");
        }
        if (order.getRiderId() != null) {
            throw new BizException("该订单已挂上骑手（" + order.getRiderName() + "），无需重新派单");
        }
        String status = order.getStatus();
        if (!"CREATED".equals(status) && !"PAID".equals(status)) {
            throw new BizException("当前状态不支持重新派单，仅待支付/待发货订单可重派");
        }
        Address address = order.getAddressId() == null ? null : addressMapper.selectById(order.getAddressId());
        if (address == null || address.getLatitude() == null || address.getLongitude() == null) {
            throw new BizException("订单收货地址缺少坐标，无法参与派单");
        }
        // ETA 口径与自动补派共用同一个方法，避免「手动派得出去、定时任务永远跳过」两套判据漂移
        boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
        Integer etaMinutes = resolveDispatchEta(order, address);
        if (etaMinutes == null) {
            throw new BizException("订单缺少配送距离快照，且商家或收货坐标不全，无法估算送达时效");
        }
        // 复用调度引擎（论文 4.4）：四硬门槛 + 就近 + 行锁复核，成功即占用运力并回写骑手
        RiderCapacityService.ClaimOutcome claimed = riderCapacityService.claim(merchantId,
                address.getLatitude().doubleValue(), address.getLongitude().doubleValue(),
                etaMinutes, halfHour ? 30 : 0);
        if (claimed.rider() == null) {
            // 失败原因已由 claim 记入本店 lastDegrade（运力卡同步可见），这里透传给商家。
            // 结构性原因（超服务半径 / 本店无骑手）不是运力波动，重试同一套硬门槛永远失败，
            // 要明确把商家引导到降级或退款终态，避免「一直点重新派单」。
            String hint = (claimed.reason() != null && !claimed.reason().recoverable())
                    ? "；该原因属结构性不可派，重试无效，请改用「转平台运力」或「取消订单」全额退款"
                    : "";
            throw new BizException("仍未挂上骑手：" + claimed.detail() + hint);
        }
        order.setRiderId(claimed.rider().getId());
        order.setRiderName(claimed.rider().getName());
        orderMapper.updateById(order);
        return merchantDetail(merchantId, orderNo);
    }

    @Override
    public OrderVO fallbackToPlatform(Long merchantId, String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null || !order.getMerchantId().equals(merchantId)) {
            throw new BizException("订单不存在或无权操作");
        }
        if ("PLATFORM".equals(order.getDeliveryChannel()) || order.getPlatformShipNo() != null) {
            throw new BizException("该订单已转平台运力，无需重复操作");
        }
        if (order.getRiderId() != null) {
            throw new BizException("该订单已挂上骑手，无需转平台运力");
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException("仅已支付且未发货的订单可转平台运力；待支付订单超时会自动取消");
        }
        doFallback(order);
        return merchantDetail(merchantId, orderNo);
    }

    /**
     * 自有运力结构性不可派时的降级内核：CAS 抢占 → 平台发单 → 幂等站内信。
     * 手动按钮与自动补派任务共用，保证两条路径行为一致；平台不可用时回滚渠道，
     * 把订单留给超时终态任务关单退款，不留下「渠道是 PLATFORM 却没有运单」的脏状态。
     */
    private void doFallback(Order order) {
        int switched = orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, order.getId())
                .eq(Order::getStatus, "PAID")
                .isNull(Order::getRiderId)
                .isNull(Order::getPlatformShipNo)
                .set(Order::getDeliveryChannel, "PLATFORM"));
        if (switched == 0) {
            throw new BizException("订单状态已变更（可能刚挂上骑手），请刷新后重试");
        }
        try {
            platformDeliveryService.dispatch(order);
        } catch (RuntimeException e) {
            orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                    .eq(Order::getId, order.getId())
                    .eq(Order::getDeliveryChannel, "PLATFORM")
                    .isNull(Order::getPlatformShipNo)
                    .set(Order::getDeliveryChannel, "SELF"));
            throw new BizException("平台运力发单失败：" + e.getMessage()
                    + "；可稍后重试，或取消订单全额退款");
        }
        notificationService.createOnce(order.getUserId(), "ORDER", "配送已转平台运力",
                "订单 " + order.getOrderNo() + " 超出本店骑手服务半径，已改由平台骑手配送，请留意配送进度。",
                "DISPATCH_FALLBACK:" + order.getOrderNo(), "/order/" + order.getOrderNo());
        log.info("超半径订单降级平台运力: orderNo={} merchantId={}", order.getOrderNo(), order.getMerchantId());
    }

    @Override
    public int autoRetryDispatch() {
        // 下单瞬间调度未命中的自有单（含历史 null 渠道行）：未挂骑手 + 待支付/待发货
        List<Order> pending = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .isNull(Order::getRiderId)
                .and(w -> w.ne(Order::getDeliveryChannel, "PLATFORM").or().isNull(Order::getDeliveryChannel))
                .in(Order::getStatus, "CREATED", "PAID")
                .orderByAsc(Order::getId)
                .last("limit 50"));
        int n = 0;
        int skipped = 0;
        int degraded = 0;
        int structural = 0;
        for (Order order : pending) {
            Address address = order.getAddressId() == null ? null : addressMapper.selectById(order.getAddressId());
            if (address == null || address.getLatitude() == null || address.getLongitude() == null) {
                skipped++;
                continue;
            }
            // 与 redispatch 同一个方法：时效快照缺失就按商家↔收货坐标现算，不再静默跳过
            boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
            Integer etaMinutes = resolveDispatchEta(order, address);
            if (etaMinutes == null) {
                skipped++;
                continue;
            }
            RiderCapacityService.ClaimOutcome claimed = riderCapacityService.claim(order.getMerchantId(),
                    address.getLatitude().doubleValue(), address.getLongitude().doubleValue(),
                    etaMinutes, halfHour ? 30 : 0);
            if (claimed.rider() != null) {
                order.setRiderId(claimed.rider().getId());
                order.setRiderName(claimed.rider().getName());
                orderMapper.updateById(order);
                n++;
                continue;
            }
            // 结构性不可派（超服务半径 / 本店无骑手）：每分钟重试同一套硬门槛永远不会成功，
            // 已支付单直接降级平台运力；平台也不可用时不再重试，交给超时终态任务关单退款。
            if (claimed.reason() != null && !claimed.reason().recoverable()) {
                structural++;
                // 剧本化演示单是答辩锚点：不自动改渠道、不发平台运单，
                // 商家仍可在订单页手动点「转平台运力」演示降级。
                boolean scripted = order.getOrderNo() != null && order.getOrderNo().startsWith("FDEMO");
                if ("PAID".equals(order.getStatus()) && order.getPlatformShipNo() == null && !scripted) {
                    try {
                        doFallback(order);
                        degraded++;
                    } catch (RuntimeException e) {
                        log.warn("结构性未派单降级失败 orderNo={}: {}", order.getOrderNo(), e.getMessage());
                    }
                }
            }
        }
        if (skipped > 0 || structural > 0) {
            log.info("自有运力自动补派: 扫描 {} 单，补派 {} 单，跳过 {} 单（坐标/时效不全），"
                            + "结构性不可派 {} 单（降级平台运力 {} 单，其余留给超时终态）",
                    pending.size(), n, skipped, structural, degraded);
        }
        return n;
    }

    /**
     * 派单用送达时效：优先下单快照，其次距离快照，最后按商家坐标↔收货坐标现算。
     * 返回 null 表示坐标不全、无法估时效，由调用方决定报错还是跳过。
     */
    Integer resolveDispatchEta(Order order, Address address) {
        Integer etaMinutes = order.getEtaMinutes();
        if (etaMinutes != null && etaMinutes > 0) {
            return etaMinutes;
        }
        boolean halfHour = "HALF_HOUR".equals(order.getDeliveryMode());
        BigDecimal distanceKm = order.getDeliveryDistanceKm();
        if (distanceKm == null || distanceKm.doubleValue() <= 0) {
            Merchant merchant = order.getMerchantId() == null ? null : merchantMapper.selectById(order.getMerchantId());
            if (merchant == null || merchant.getLatitude() == null || merchant.getLongitude() == null
                    || address == null || address.getLatitude() == null || address.getLongitude() == null) {
                return null;
            }
            double km = geoService.haversine(merchant.getLatitude().doubleValue(), merchant.getLongitude().doubleValue(),
                    address.getLatitude().doubleValue(), address.getLongitude().doubleValue());
            distanceKm = BigDecimal.valueOf(km);
        }
        return geoService.etaMinutes(distanceKm.doubleValue(), halfHour);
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

        // 调度骑手（就近匹配结果）：只有已发货才把骑手位置下发，
        // 付款后只是「已调度」，货还在店里备着，提前画骑手会与订单进度自相矛盾
        boolean shipped = "SHIPPED".equals(order.getStatus()) || "DELIVERED".equals(order.getStatus())
                || "COMPLETED".equals(order.getStatus());
        if (shipped && order.getRiderId() != null) {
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

        // 真实驾车路径（高德 Web 服务）：仅门店/收货坐标齐全时计算，失败时前端回退直线
        if (merchant != null && merchant.getLatitude() != null && merchant.getLongitude() != null
                && address != null && address.getLatitude() != null && address.getLongitude() != null) {
            AmapWebService.RouteResult route = amapWebService.driving(
                    merchant.getLongitude().doubleValue(), merchant.getLatitude().doubleValue(),
                    address.getLongitude().doubleValue(), address.getLatitude().doubleValue());
            if (route != null && !route.polyline().isEmpty()) {
                DispatchMapVO.RouteInfo ri = new DispatchMapVO.RouteInfo();
                ri.setDistanceKm(BigDecimal.valueOf(route.distanceKm()));
                ri.setDurationMinutes(route.durationMinutes());
                ri.setSource("amap");
                ri.setPolyline(route.polyline());
                vo.setRoute(ri);
            }
        }

        // 骑手位置：有真实路网时按「已发货时长 ÷ 预计时长」沿路径插值，让地图上的人真的在走；
        // 没有路径可插值才回落到骑手表里的登记坐标
        if (vo.getRider() != null && vo.getRoute() != null
                && vo.getRoute().getPolyline() != null && !vo.getRoute().getPolyline().isEmpty()
                && order.getShipTime() != null) {
            int eta = order.getEtaMinutes() == null || order.getEtaMinutes() <= 0
                    ? Math.max(1, vo.getRoute().getDurationMinutes() == null ? 30 : vo.getRoute().getDurationMinutes())
                    : order.getEtaMinutes();
            long elapsedMin = java.time.Duration.between(order.getShipTime(), LocalDateTime.now()).toMinutes();
            double ratio = Math.max(0, Math.min(1, elapsedMin / (double) eta));
            double[] pt = AmapWebService.interpolate(vo.getRoute().getPolyline(), ratio);
            if (pt != null) {
                vo.getRider().setLatitude(BigDecimal.valueOf(pt[1]).setScale(6, java.math.RoundingMode.HALF_UP));
                vo.getRider().setLongitude(BigDecimal.valueOf(pt[0]).setScale(6, java.math.RoundingMode.HALF_UP));
                vo.getRider().setProgress(Math.round(ratio * 100) / 100.0);
                vo.getRider().setPositionSource("route");
            }
        }
        return vo;
    }
}
