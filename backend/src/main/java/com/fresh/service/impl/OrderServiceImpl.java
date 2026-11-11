package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.common.DeliveryMode;
import com.fresh.common.DeliveryReasonCode;
import com.fresh.common.PrivacyMask;
import com.fresh.dto.CreateOrderForm;
import com.fresh.dto.DeliveryEligibilityVO;
import com.fresh.dto.DispatchMapVO;
import com.fresh.dto.GroupPageRow;
import com.fresh.dto.GroupCancelVO;
import com.fresh.dto.OrderGroupVO;
import com.fresh.dto.OrderItemVO;
import com.fresh.dto.OrderItemPromoVO;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;
import com.fresh.dto.ColdChainIssueVO;
import com.fresh.dto.RefundLine;
import com.fresh.entity.Address;
import com.fresh.entity.AfterSaleTicket;
import com.fresh.entity.CartItem;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderGroup;
import com.fresh.entity.OrderItem;
import com.fresh.entity.OrderItemPromo;
import com.fresh.entity.Payment;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.AfterSaleTicketMapper;
import com.fresh.service.ColdChainService;
import com.fresh.service.ColdChainZoneService;
import com.fresh.service.DeliveryCapacityRiskService;
import com.fresh.service.DeliveryEligibilityService;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderGroupMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.AlipayGatewayService;
import com.fresh.service.GeoService;
import com.fresh.service.LogisticsService;
import com.fresh.service.MerchantFundService;
import com.fresh.service.OrderService;
import com.fresh.service.OrderStateMachine;
import com.fresh.service.ParticipationCleaner;
import com.fresh.service.RiderCapacityService;
import com.fresh.service.StockLogService;
import com.fresh.service.BatchStockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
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
import com.fresh.service.OrderItemPromoAttributionService;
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
    private OrderStateMachine orderStateMachine;

    @Autowired
    private RefundService refundService;

    @Autowired
    private DeliveryService deliveryService;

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
    private com.fresh.mapper.ProductSpecMapper productSpecMapper;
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
    private AlipayGatewayService alipayGatewayService;

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(OrderServiceImpl.class);

    @Autowired
    private RiderCapacityService riderCapacityService;

    @Autowired
    private DeliveryEligibilityService deliveryEligibilityService;

    /** 支付后运力风险回写（只打标，不撤销承诺） */
    @Autowired
    private DeliveryCapacityRiskService deliveryCapacityRiskService;

    @Autowired
    private PlatformDeliveryService platformDeliveryService;

    @Autowired
    private PromotionService promotionService;
    /** P3-C3 订单行优惠归属快照（只做归属记录，不改优惠计算） */
    @Autowired
    private OrderItemPromoAttributionService orderItemPromoService;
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
    private MerchantFundService merchantFundService;

    @Autowired
    private AfterSaleTicketMapper afterSaleTicketMapper;

    @Autowired
    private com.fresh.service.InviteService inviteService;

    /** 平台操作审计：管理端查看收货人明文等敏感动作留痕 */
    @Autowired
    private com.fresh.service.OpsAuditService opsAuditService;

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
            // 直接购买（可选规格：specId 为空走商品默认价）
            lines.add(new OrderLine(form.getProductId(), form.getSpecId(), form.getQuantity(), null)); // price 由 createFromLines 计算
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
            pl.setSpecId(l.specId());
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
                base = base.add(nz(lineUnitPrice(promo, line, line.productId()))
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

            // P3-C3：子单建单时未传券，券分摊只落在订单级；按子单券分摊额补写行级归属
            orderItemPromoService.attributeCouponShare(sub.getId(), couponShare, promo.getUsedCoupons());

            // 响应回填，保证与库内一致
            sub.setCouponDiscount(couponShare);
            sub.setMemberDiscount(memberShare);
            sub.setPointsUsed(pointsShare);
            sub.setPointsDiscount(pointsDiscountShare);
            sub.setDiscountAmount(discount);
            sub.setPayAmount(pay);
            sub.setGroupNo(groupNo);

            // P3-C3：子单行级归属已在上面补写，响应按库内最新值重映射，避免创建响应与后续查询不一致
            List<OrderItem> subItems = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .eq(OrderItem::getOrderId, sub.getId()));
            Map<Long, List<OrderItemPromo>> subPromoMap = orderItemPromoService.detailsByOrderId(sub.getId());
            sub.setItems(subItems.stream()
                    .map(it -> toItemVO(it, subPromoMap.getOrDefault(it.getId(), List.of())))
                    .toList());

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

    /**
     * 金额按商品金额基数比例分摊（HALF_UP 2 位），尾差并入最大子单，保证 Σ分摊 == 总额。
     * <p>分摊额硬性封顶在该行商品金额：券恰好覆盖整组时，尾差加在最大子单可能使其分摊额
     * 超过自身基数，子单实付被摊成 -0.01。被截掉的部分再逐分补回有额度的行，守恒不变。</p>
     */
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
        // 单行不得超过自身商品金额；截下来的金额补到还有额度的行
        BigDecimal excess = BigDecimal.ZERO;
        for (int i = 0; i < shares.size(); i++) {
            if (shares.get(i).compareTo(bases.get(i)) > 0) {
                excess = excess.add(shares.get(i).subtract(bases.get(i)));
                shares.set(i, bases.get(i));
            }
        }
        int guard = 0;
        while (excess.compareTo(BigDecimal.ZERO) > 0 && guard++ < 4 * shares.size() + 4) {
            boolean progressed = false;
            for (int k = 0; k < shares.size() && excess.compareTo(BigDecimal.ZERO) > 0; k++) {
                int i = (maxIdx + k) % shares.size();
                if (shares.get(i).compareTo(bases.get(i)) < 0) {
                    shares.set(i, shares.get(i).add(new BigDecimal("0.01")));
                    excess = excess.subtract(new BigDecimal("0.01"));
                    progressed = true;
                }
            }
            if (!progressed) {
                break;
            }
        }
        // 极端异常入参（总量超过全部基数）仍保持守恒：剩余金额并入最大子单
        if (excess.compareTo(BigDecimal.ZERO) > 0) {
            shares.set(maxIdx, shares.get(maxIdx).add(excess));
        }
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

        // 1.1 轻量规格（P2-C2）：订单行落到具体规格；库存不在这里扣，仍由商品共享库存统一扣减
        List<Long> specIds = lines.stream().map(OrderLine::specId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, com.fresh.entity.ProductSpec> specMap = specIds.isEmpty()
                ? Map.of()
                : productSpecMapper.selectBatchIds(specIds).stream()
                .collect(Collectors.toMap(com.fresh.entity.ProductSpec::getId, Function.identity(), (a, b) -> a));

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

        // 1.2 下单前置校验（P2-C2 可见性）：商品上下架、规格有效性必须在计价前拦截，
        //     与商品详情 purchasable / 规格 available 口径一致；409 让前端能识别业务拒绝。
        for (OrderLine line : lines) {
            Product p = productMap.get(line.productId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                throw new BizException(409, "商品不存在或已下架");
            }
            if (line.specId() != null) {
                com.fresh.entity.ProductSpec spec = specMap.get(line.specId());
                if (spec == null || !Objects.equals(spec.getProductId(), p.getId())
                        || !Integer.valueOf(1).equals(spec.getStatus())) {
                    throw new BizException(409, "规格不存在或已下架");
                }
            }
        }
        // 1.3 店铺审核状态：未过审店铺的商品用户端不可购买（与详情 purchasable=false 同口径）
        if (orderMerchantId != null) {
            Merchant orderMerchant = merchantMapper.selectById(orderMerchantId);
            if (orderMerchant != null && !"APPROVED".equals(orderMerchant.getAuditStatus())) {
                throw new BizException(409, "店铺未通过平台审核，暂不可购买");
            }
        }

        Map<Long, DiscountReminder> discountMap = activeDiscounts(productIds);

        // 1.5 促销计算（会员价 / 优惠券 / 积分抵扣）——下单与结算预览的单一真相来源
        List<PromotionLine> promoLines = lines.stream().map(l -> {
            PromotionLine pl = new PromotionLine();
            pl.setProductId(l.productId());
            pl.setSpecId(l.specId()); // 规格价参与会员价计算（价格权重仍由 PromotionService 权威计算）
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
                throw new BizException(409, "商品不存在或已下架");
            }
            com.fresh.entity.ProductSpec spec = null;
            if (line.specId() != null) {
                spec = specMap.get(line.specId());
                if (spec == null || !Objects.equals(spec.getProductId(), p.getId())
                        || !Integer.valueOf(1).equals(spec.getStatus())) {
                    throw new BizException(409, "规格不存在或已下架");
                }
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
            if (spec != null) {
                // 规格快照：规格后续改名/删除不影响历史订单；销量仍按 product_id 汇总
                oi.setSpecId(spec.getId());
                oi.setSpecName(spec.getSpecName());
                oi.setSpecWeight(spec.getSpecWeight());
            }
            oi.setProductName(p.getName());
            oi.setProductImage(p.getMainImage());
            oi.setPrice(lineUnitPrice(promo, line, p.getId()));
            oi.setQuantity(qty);
            oi.setFreshnessLevel(p.getFreshnessLevel());
            orderItems.add(oi);
        }

        // 1.6 优惠归属快照（P3-C3）：按现有 PromotionResult 的分摊结果固定每行的优惠归属，
        //     随 order_item 一起留存；逐项金额在订单行落库后写 order_item_promo。
        //     规格行以规格价 + perSpecPrice 为基准，specMap 用于取规格折前价
        List<OrderItemPromo> itemPromoDetails = orderItemPromoService.attribute(
                orderItems, lines, promo, discountMap, productMap, specMap, orderType);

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

        // 3.5 配送资格统一判定（P0-2）：坐标完整性 → 门店半径 → 城市配送区域 → 区县冷链覆盖
        //     → 营业时段 → 运力可派。城市只决定「能否配送」，门店半径决定「是否半小时达」；
        //     不可达降级 STANDARD 并落原因码，只有城市完全不支持配送才拒单（旧实现超半径整单抛错）。
        // 1.4 已强校验所有商品同商家，此处必然一致；TODO(跨店拆单) 后改为按子单归属
        Long merchantId = orderMerchantId != null
                ? orderMerchantId
                : productMap.values().iterator().next().getMerchantId();
        Merchant merchant = merchantMapper.selectById(merchantId);
        // 冷链需求参与区县覆盖判定；产地直发订单不经本地冷链，按普通履约判定
        boolean requireColdChain = needColdChain && !anyDropship;
        DeliveryEligibilityVO eligibility =
                deliveryEligibilityService.evaluate(merchantId, address, requireColdChain);
        if (!eligibility.isOrderable()) {
            throw new BizException(eligibility.getMessage());
        }
        double distanceKm = eligibility.getDistanceKm() == null
                ? -1 : eligibility.getDistanceKm().doubleValue();
        // R-02：预售订单走「产地预售·到期统一发货」，不享受半小时达即时拣货配送，
        // 故半小时达资格判定的同时必须排除 PRESALE 类型（否则支付后会被 autoPickup 提前发货）。
        // P0-1 分层原则：产地直发（DROPSHIP）跨省市 1-3 天，物理上不可能 30 分钟达，必须排除。
        boolean halfHour = DeliveryMode.HALF_HOUR.code().equals(eligibility.getMode())
                && !"PRESALE".equals(orderType) && !anyDropship;
        String deliveryMode = halfHour ? DeliveryMode.HALF_HOUR.code() : DeliveryMode.STANDARD.code();
        // 预售/直发不走半小时达，不把半小时达判定的原因码挂到这些订单上
        String deliveryReasonCode = halfHour || "PRESALE".equals(orderType) || anyDropship
                ? null : eligibility.getReasonCode();
        LocalDateTime expectedArrivalTime = halfHour ? LocalDateTime.now().plusMinutes(30) : null;

        // 3.6 配送渠道分流 + 骑手就近调度 + 简化 ETA（论文 4.4）
        // 配送渠道分流（市场化运力对接）：商家选「平台运力」时发单给平台（mock 达达），
        // 自有骑手池（RiderCapacity 调度引擎，论文 4.4）降级为兜底渠道——平台不可用时自动接管。
        // 渠道快照写在订单上（NULL=历史单，按 SELF 理解）。
        boolean platformChannel = !anyDropship
                && "PLATFORM".equals(merchant == null ? null : merchant.getDeliveryChannel());
        // 就近调度并占用一名运力（在线 + 有并单余量 + 服务半径内 + 赶得上承诺时间），
        // 未命中时订单照常创建，商家端运力视图会给出未挂骑手的原因
        Long riderId = null;
        String riderName = null;
        Integer etaMinutes = null;
        // 产地直发不经本地门店/骑手，不参与同城 ETA 与运力占用
        if (!anyDropship && distanceKm >= 0 && address.getLatitude() != null && address.getLongitude() != null) {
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
                } else if (halfHour) {
                    // 运力可派是半小时达的硬前提：实际 claim 派不出骑手即降级，
                    // 避免留下「承诺 30 分钟却必然违约」的订单（资格预判与真实占位在此复核）。
                    halfHour = false;
                    deliveryMode = DeliveryMode.STANDARD.code();
                    deliveryReasonCode = DeliveryReasonCode.NO_RIDER.code();
                    etaMinutes = geoService.etaMinutes(distanceKm, false);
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
        // 产地直发跨省市 1-3 天：不能沿用本地即时配送的 ETA/同城承诺，单独给 2 天预计送达
        if (anyDropship) {
            expectedArrivalTime = LocalDateTime.now().plusDays(2);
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
        order.setDeliveryType(needColdChain && !anyDropship ? "COLD_CHAIN" : "NORMAL");
        order.setDeliveryMode(deliveryMode);
        order.setDeliveryReasonCode(deliveryReasonCode);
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

        // P3-C3：优惠归属明细落库（此时 order_item.id 已生成）
        orderItemPromoService.persist(order.getId(), orderItems, itemPromoDetails);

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
        // 开票弹窗金额预览：直接回传服务端核算口径（实付 − 累计退款 − 赔付），
        // 前端不再自行推算，避免赔付未计入导致「预览高于实际开票额」
        vo.setInvoiceableAmount(refundService.compensableRemaining(order.getId()));
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        // P3-C3：一次查询带出逐项优惠归属明细，按订单行分组后随行返回
        Map<Long, List<OrderItemPromo>> promoMap = orderItemPromoService.detailsByOrderId(order.getId());
        vo.setItems(items.stream()
                .map(i -> toItemVO(i, promoMap.getOrDefault(i.getId(), List.of())))
                .toList());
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
            refundService.cancelPaidUnshipped(order, reasonText);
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
     * 引导走按店铺退款；重复取消（组已 CLOSED）不回补任何资产，返回 alreadyClosed=true
     * 让前端明确提示「该账单已取消」。</p>
     */
    @Override
    @Transactional
    public GroupCancelVO cancelGroup(Long userId, String groupNo, String reason) {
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
        // 已关闭（重复点击、或已被超时任务关单）：不回补第二次，但明确告知「已取消」
        if (OrderGroup.STATUS_CLOSED.equals(group.getStatus())) {
            return GroupCancelVO.alreadyClosed(groupNo);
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
        int claimed = orderStateMachine.closeGroupCreated(group, OrderGroup.CLOSE_REASON_USER_CANCEL,
                LocalDateTime.now());
        if (claimed == 0) {
            OrderGroup latest = orderGroupMapper.selectById(group.getId());
            if (latest != null && OrderGroup.STATUS_CLOSED.equals(latest.getStatus())) {
                return GroupCancelVO.alreadyClosed(groupNo); // 并发下已被关闭：不重复回补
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
        return GroupCancelVO.cancelled(groupNo);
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
            refundService.cancelPaidUnshipped(order, "商家取消：" + reasonText,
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

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** 行成交单价：有规格走规格价，否则走商品价；两者均由优惠引擎统一计算（含会员价/活动价）。 */
    private static BigDecimal lineUnitPrice(PromotionResult promo, OrderLine line, Long productId) {
        if (line.specId() != null) {
            BigDecimal specPrice = promo.getPerSpecPrice() == null
                    ? null : promo.getPerSpecPrice().get(line.specId());
            if (specPrice != null) {
                return specPrice;
            }
        }
        return promo.getPerItemPrice().get(productId);
    }

    private static int nzInt(Integer v) {
        return v == null ? 0 : v;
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
        // P1-3：合单子单超时逐个取消后，组账单必须跟着关闭，不能永远停在 CREATED
        closeGroupIfAllChildrenCancelled(order);
    }

    /**
     * 合单组状态跟随：组内子单全部取消后把 order_group 从 CREATED 置 CLOSED。
     * 只在系统取消（超时）路径收尾调用；组内仍有任一未取消子单时不动，保证部分取消不误关整组。
     */
    private void closeGroupIfAllChildrenCancelled(Order order) {
        String groupNo = order.getGroupNo();
        if (groupNo == null || groupNo.isBlank() || groupNo.equals(order.getOrderNo())) {
            return; // 非合单子单
        }
        OrderGroup group = orderGroupMapper.selectOne(new LambdaQueryWrapper<OrderGroup>()
                .eq(OrderGroup::getGroupNo, groupNo).last("limit 1"));
        if (group == null || !OrderGroup.STATUS_CREATED.equals(group.getStatus())) {
            return; // 已支付/已关闭：不重复处理
        }
        boolean anyAlive = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                        .eq(Order::getGroupNo, groupNo))
                .stream()
                .anyMatch(o -> !"CANCELLED".equals(o.getStatus()));
        if (anyAlive) {
            return;
        }
        orderStateMachine.closeGroupCreated(group, "TIMEOUT", LocalDateTime.now());
    }

    /**
     * 取消订单的原子核心：
     * 1) CAS 抢占状态（仅 CREATED → CANCELLED 成功才继续），从根上杜绝与支付回调、
     *    超时任务的并发竞态导致「库存双倍回补 / 已支付订单被误取消」；
     * 2) 关联待支付单置 FAILED（支付确认的 CAS 据此拒绝）；
     * 3) 回补预占库存 + 释放秒杀/预售参与名额。
     */
    private void doCancel(Order order, String reason) {
        int rows = orderStateMachine.cancelCreated(order, reason);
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
        refundService.restoreStock(order.getId(), order.getOrderNo(), reason);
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

    @Override
    @Transactional
    public void receive(Long userId, String orderNo) {
        Order order = getOwned(userId, orderNo);
        if (!"DELIVERED".equals(order.getStatus())) {
            throw new BizException("仅已送达（待收货）订单可确认收货");
        }
        // 售后/退款审核中不得确认收货：确认即触发商家结算并进入已完成，
        // 审核中的退款会与「已完成」状态、结算金额互相打架（P1）。
        Long pendingTickets = afterSaleTicketMapper.selectCount(new LambdaQueryWrapper<AfterSaleTicket>()
                .eq(AfterSaleTicket::getOrderId, order.getId())
                .in(AfterSaleTicket::getStatus, "PENDING", "REFUNDING"));
        if (pendingTickets != null && pendingTickets > 0) {
            throw new BizException("该订单有售后申请正在处理中，请等待处理完成后再确认收货");
        }
        if ("APPLIED".equals(order.getRefundStatus()) || "APPROVED".equals(order.getRefundStatus())) {
            throw new BizException("该订单的退款申请正在审核中，请等待审核完成后再确认收货");
        }
        // CAS：仅 DELIVERED → COMPLETED 成功才生效，防重复收货
        int rows = orderStateMachine.completeDelivered(order, LocalDateTime.now());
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
        int rows = orderStateMachine.markPaid(orderId, LocalDateTime.now());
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
        // 平台运力单不自动拣货：取货必须由平台骑手按运单 CAS(PAID→SHIPPED) 完成，
        // 否则订单先变 SHIPPED，PlatformDeliveryTask 会把运单判为「状态变更」直接作废。
        if ("HALF_HOUR".equals(order.getDeliveryMode())
                && !"PLATFORM".equals(order.getDeliveryChannel())) {
            Address addr = order.getAddressId() == null ? null
                    : addressMapper.selectById(order.getAddressId());
            // 复判跳过运力步骤：骑手短暂离线交给实际派单与补派任务，不据此撤销已成立的 30 分钟承诺
            DeliveryEligibilityVO recheck = addr == null ? null
                    : deliveryEligibilityService.evaluate(order.getMerchantId(), addr, false, false);
            if (recheck != null && DeliveryMode.HALF_HOUR.code().equals(recheck.getMode())) {
                logisticsService.autoPickup(order.getId());
            } else {
                String reasonCode = recheck == null
                        ? DeliveryReasonCode.NO_COORD.code() : recheck.getReasonCode();
                DeliveryReasonCode reason = DeliveryReasonCode.fromCode(reasonCode);
                // 降级为标准配送后必须重新给出可达 ETA：清空预计送达时间会让用户端「承诺时间」凭空消失，
                // 且与仍在按标准配送推进的轨迹口径不一致。
                BigDecimal distance = recheck != null && recheck.getDistanceKm() != null
                        ? recheck.getDistanceKm() : order.getDeliveryDistanceKm();
                Integer standardEta = null;
                LocalDateTime standardArrival = null;
                if (distance != null && distance.compareTo(BigDecimal.ZERO) > 0) {
                    standardEta = geoService.etaMinutes(distance.doubleValue(), false);
                    Merchant merchant = merchantMapper.selectById(order.getMerchantId());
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
                    standardArrival = base.plusMinutes(standardEta);
                }
                orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                        .eq(Order::getId, order.getId())
                        .set(Order::getDeliveryMode, DeliveryMode.STANDARD.code())
                        .set(Order::getDeliveryReasonCode, reasonCode)
                        .set(Order::getEtaMinutes, standardEta)
                        .set(Order::getExpectedArrivalTime, standardArrival));
                notificationService.create(order.getUserId(), "ORDER", "配送方式调整",
                        "订单 " + order.getOrderNo() + " 因「"
                                + (reason == null ? "配送条件变化" : reason.label())
                                + "」，已为您调整为标准配送，我们会尽快为您发货。",
                        "DELIVERY_DOWNGRADE:" + order.getOrderNo(), "/order/" + order.getOrderNo());
            }
            // 承诺已成立，不因运力变化撤销或改写；只回写风险标记，供后台筛单主动干预。
            // 标记失败不能影响支付事务，异常仅告警。
            try {
                deliveryCapacityRiskService.refreshMerchant(order.getMerchantId());
            } catch (Exception e) {
                log.warn("支付后运力风险复核失败 orderNo={}: {}", order.getOrderNo(), e.getMessage());
            }
        }
        return true;
    }

    /** 支付确认时订单已关闭的补偿退款：门面转发，REQUIRES_NEW 事务边界由 RefundService 承载 */
    @Override
    public boolean refundClosedOrder(String orderNo, String payNo, String reason) {
        return refundService.refundClosedOrder(orderNo, payNo, reason);
    }

    @Override
    public void applyRefund(Long userId, String orderNo, String reason, List<RefundLine> lines) {
        refundService.applyRefund(userId, orderNo, reason, lines);
    }

    @Override
    public void applyRefund(Long userId, String orderNo, String reason, List<RefundLine> lines,
                            Long excludeTicketId) {
        refundService.applyRefund(userId, orderNo, reason, lines, excludeTicketId);
    }

    @Override
    public void auditRefund(Long merchantId, String orderNo, boolean approve, String remark) {
        refundService.auditRefund(merchantId, orderNo, approve, remark);
    }

    @Override
    public String platformApproveRefund(String orderNo, String refundNo, String remark) {
        return refundService.platformApproveRefund(orderNo, refundNo, remark);
    }

    @Override
    public String compensate(Long userId, String orderNo, String reason, BigDecimal amount) {
        return refundService.compensate(userId, orderNo, reason, amount);
    }

    @Override
    public BigDecimal compensableRemaining(Long orderId) {
        return refundService.compensableRemaining(orderId);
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
        vo.setDeliveryModeText("DROPSHIP".equals(o.getFulfillmentMode())
                ? "产地直发（跨省市 1-3 天）"
                : ("HALF_HOUR".equals(o.getDeliveryMode()) ? "半小时达" : "标准配送"));
        vo.setFulfillmentMode(o.getFulfillmentMode());
        vo.setDeliveryReasonCode(o.getDeliveryReasonCode());
        DeliveryReasonCode reason = DeliveryReasonCode.fromCode(o.getDeliveryReasonCode());
        vo.setDeliveryReasonText(reason == null ? null : reason.label());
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

        // 冷链在途/已送达：最近 3 条订单探针出现 WARN 即标记异常，供消费者端提示
        boolean coldAbnormal = false;
        if ("COLD_CHAIN".equals(o.getDeliveryType())
                && !"CREATED".equals(o.getStatus()) && !"CANCELLED".equals(o.getStatus())) {
            coldAbnormal = coldChainService.recentByOrder(o.getId(), 3).stream()
                    .anyMatch(r -> "WARN".equals(r.getStatus()));
        }
        vo.setColdAbnormal(coldAbnormal);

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
        BigDecimal compensate = refundService.compensationOf(o);
        vo.setRefundAmount(refundDisplayAmount(o, compensate));
        vo.setPartialRefundAmount(o.getPartialRefundAmount());
        vo.setCompensateAmount(compensate);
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

    /**
     * 用户端「已退款」金额应展示累计出金：同一订单可能「先部分退款、再整单退款」，还可能有独立 COMP 赔付单。
     * {@code order.refund_amount} 只记最后一次申请的金额（如 37.81），
     * 叠加 {@code partial_refund_amount} 与 COMP 赔付后才是实际累计出金（如 75.62 + 20）。
     * 只影响展示，不改状态机、不改库内语义。
     */
    private BigDecimal refundDisplayAmount(Order o, BigDecimal compensate) {
        BigDecimal amount = o.getRefundAmount() == null ? BigDecimal.ZERO : o.getRefundAmount();
        BigDecimal partial = o.getPartialRefundAmount() == null
                ? BigDecimal.ZERO : o.getPartialRefundAmount();
        BigDecimal refund = "REFUNDED".equals(o.getRefundStatus()) ? amount.add(partial) : amount;
        return refund.add(compensate == null ? BigDecimal.ZERO : compensate);
    }

    private OrderItemVO toItemVO(OrderItem item) {
        OrderItemVO vo = new OrderItemVO();
        vo.setId(item.getId());
        vo.setProductId(item.getProductId());
        vo.setSpecId(item.getSpecId());
        vo.setSpecName(item.getSpecName());
        vo.setSpecWeight(item.getSpecWeight());
        vo.setProductName(item.getProductName());
        vo.setProductImage(item.getProductImage());
        vo.setPrice(item.getPrice());
        vo.setQuantity(item.getQuantity());
        vo.setSubtotal(item.getPrice().multiply(BigDecimal.valueOf(item.getQuantity())));
        vo.setFreshnessLevel(item.getFreshnessLevel());
        vo.setActualWeight(item.getActualWeight());
        // P3-C3 优惠归属快照：历史订单无值按 NONE/0 兜底，避免前端出现 null
        vo.setDiscountAmount(item.getDiscountAmount() == null ? BigDecimal.ZERO : item.getDiscountAmount());
        vo.setPromoType(item.getPromoType() == null ? OrderItemPromoAttributionService.NONE : item.getPromoType());
        vo.setPromoRefId(item.getPromoRefId());
        return vo;
    }

    /** 订单详情用：在行摘要之外带上逐项优惠归属明细。 */
    private OrderItemVO toItemVO(OrderItem item, List<OrderItemPromo> details) {
        OrderItemVO vo = toItemVO(item);
        if (details != null && !details.isEmpty()) {
            vo.setPromoDetails(details.stream().map(d -> {
                OrderItemPromoVO pv = new OrderItemPromoVO();
                pv.setPromoType(d.getPromoType());
                pv.setPromoRefId(d.getPromoRefId());
                pv.setDiscountAmount(d.getDiscountAmount());
                pv.setSortNo(d.getSortNo());
                return pv;
            }).toList());
        }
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
            // 商家端默认只出脱敏值：明文必须走 reveal-receiver 并写审计
            vo.setReceiverName(PrivacyMask.maskName(o.getReceiverName()));
            vo.setReceiverPhone(PrivacyMask.maskPhone(o.getReceiverPhone()));
            vo.setReceiverAddress(PrivacyMask.maskAddress(o.getReceiverAddress()));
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
                PrivacyMask.maskName(order.getReceiverName()),
                PrivacyMask.maskPhone(order.getReceiverPhone()),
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
        // 商家端详情同样默认脱敏，明文只能通过 reveal-receiver 获取
        vo.setReceiverName(PrivacyMask.maskName(order.getReceiverName()));
        vo.setReceiverPhone(PrivacyMask.maskPhone(order.getReceiverPhone()));
        vo.setReceiverAddress(PrivacyMask.maskAddress(order.getReceiverAddress()));
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        vo.setItems(items.stream().map(this::toItemVO).toList());
        fillMerchantNames(List.of(vo));
        return vo;
    }

    // ---------- 平台管理端：订单管理 ----------

    /** 管理端揭示审计的原因前缀：与商家端口径一致，注明本次揭示了哪些字段 */
    private static final String ADMIN_REVEAL_FIELDS_PREFIX = "[查看字段:收货人姓名,收货人电话,收货人地址] ";
    private static final int ADMIN_REVEAL_REASON_MAX = 200;

    @Override
    public Page<OrderVO> adminPage(String status, String orderNo, Long merchantId,
                                   LocalDateTime startTime, LocalDateTime endTime, long page, long size) {
        // 全平台视角：不加商家隔离；默认创建时间倒序，id 兜底保证翻页稳定
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .orderByDesc(Order::getCreatedAt)
                .orderByDesc(Order::getId);
        if (status != null && !status.isBlank()) {
            wrapper.eq(Order::getStatus, status);
        }
        if (orderNo != null && !orderNo.isBlank()) {
            wrapper.eq(Order::getOrderNo, orderNo.trim());
        }
        if (merchantId != null) {
            wrapper.eq(Order::getMerchantId, merchantId);
        }
        if (startTime != null) {
            wrapper.ge(Order::getCreatedAt, startTime);
        }
        if (endTime != null) {
            wrapper.le(Order::getCreatedAt, endTime);
        }
        Page<Order> orderPage = orderMapper.selectPage(new Page<>(page, size), wrapper);
        List<Order> records = orderPage.getRecords();
        Page<OrderVO> voPage = new Page<>(orderPage.getCurrent(), orderPage.getSize(), orderPage.getTotal());
        if (records.isEmpty()) {
            return voPage;
        }
        List<Long> orderIds = records.stream().map(Order::getId).toList();
        Map<Long, List<OrderItem>> itemMap = orderItemMapper.selectList(
                        new LambdaQueryWrapper<OrderItem>().in(OrderItem::getOrderId, orderIds))
                .stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
        List<OrderVO> vos = records.stream().map(o -> {
            OrderVO vo = toVO(o);
            // 管理端列表与商家端同口径：默认只出脱敏值
            vo.setReceiverName(PrivacyMask.maskName(o.getReceiverName()));
            vo.setReceiverPhone(PrivacyMask.maskPhone(o.getReceiverPhone()));
            vo.setReceiverAddress(PrivacyMask.maskAddress(o.getReceiverAddress()));
            vo.setItems(itemMap.getOrDefault(o.getId(), List.of()).stream().map(this::toItemVO).toList());
            return vo;
        }).toList();
        fillMerchantNames(vos);
        voPage.setRecords(vos);
        return voPage;
    }

    @Override
    public OrderVO adminDetail(String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        OrderVO vo = toVO(order);
        // 详情默认脱敏；明文只能通过管理端 reveal-receiver 获取
        vo.setReceiverName(PrivacyMask.maskName(order.getReceiverName()));
        vo.setReceiverPhone(PrivacyMask.maskPhone(order.getReceiverPhone()));
        vo.setReceiverAddress(PrivacyMask.maskAddress(order.getReceiverAddress()));
        List<OrderItem> items = orderItemMapper.selectList(
                new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
        vo.setItems(items.stream().map(this::toItemVO).toList());
        fillMerchantNames(List.of(vo));
        return vo;
    }

    @Override
    public Map<String, Object> adminRevealReceiver(Long operatorId, String orderNo, String reason) {
        String why = reason == null ? "" : reason.trim();
        if (why.length() < 2) {
            throw new BizException("请填写查看明文的业务原因（至少 2 个字）");
        }
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        // 读的是订单实体里的原始值，不经过上面 VO 的脱敏，避免「在脱敏值上再脱敏」
        String auditReason = ADMIN_REVEAL_FIELDS_PREFIX + why;
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("fields", List.of("receiverName", "receiverPhone", "receiverAddress"));
        opsAuditService.record("ADMIN_ORDER_RECEIVER_REVEAL", "order#" + order.getOrderNo(), operatorId,
                null, after,
                auditReason.length() > ADMIN_REVEAL_REASON_MAX
                        ? auditReason.substring(0, ADMIN_REVEAL_REASON_MAX) : auditReason,
                order.getOrderNo());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderNo", order.getOrderNo());
        out.put("receiverName", order.getReceiverName());
        out.put("receiverPhone", order.getReceiverPhone());
        out.put("receiverAddress", order.getReceiverAddress());
        out.put("revealedAt", LocalDateTime.now().withNano(0)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        return out;
    }

    @Override
    public OrderVO redispatch(Long merchantId, String orderNo) {
        deliveryService.redispatch(merchantId, orderNo);
        return merchantDetail(merchantId, orderNo);
    }

    @Override
    public OrderVO fallbackToPlatform(Long merchantId, String orderNo) {
        deliveryService.fallbackToPlatform(merchantId, orderNo);
        return merchantDetail(merchantId, orderNo);
    }

    @Override
    public int autoRetryDispatch() {
        return deliveryService.autoRetryDispatch();
    }

    @Override
    public DispatchMapVO dispatchMap(Long userId, String orderNo) {
        return deliveryService.dispatchMap(userId, orderNo);
    }
}