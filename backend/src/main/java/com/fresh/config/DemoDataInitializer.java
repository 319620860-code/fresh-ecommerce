package com.fresh.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.algorithm.SolarTerm;
import com.fresh.entity.Address;
import com.fresh.entity.Banner;
import com.fresh.entity.BlindBox;
import com.fresh.entity.BlindBoxItem;
import com.fresh.entity.CardKey;
import com.fresh.entity.CardKeyBatch;
import com.fresh.entity.CartItem;
import com.fresh.entity.Category;
import com.fresh.entity.CouponTemplate;
import com.fresh.entity.DeliveryZone;
import com.fresh.entity.DiscountReminder;
import com.fresh.entity.GreenLedger;
import com.fresh.entity.InviteRecord;
import com.fresh.entity.MemberLevel;
import com.fresh.entity.Merchant;
import com.fresh.entity.Notification;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Payment;
import com.fresh.entity.LogisticsTrace;
import com.fresh.entity.PointsLedger;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.PurchaseOrder;
import com.fresh.entity.StockLog;
import com.fresh.entity.Rider;
import com.fresh.entity.Review;
import com.fresh.entity.SalesDaily;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SlaAlert;
import com.fresh.entity.StockAlert;
import com.fresh.entity.TemperatureRecord;
import com.fresh.entity.User;
import com.fresh.entity.UserCoupon;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.BannerMapper;
import com.fresh.mapper.BlindBoxItemMapper;
import com.fresh.mapper.BlindBoxMapper;
import com.fresh.mapper.CartItemMapper;
import com.fresh.mapper.CategoryMapper;
import com.fresh.mapper.CouponTemplateMapper;
import com.fresh.mapper.DeliveryZoneMapper;
import com.fresh.mapper.DiscountReminderMapper;
import com.fresh.mapper.GreenLedgerMapper;
import com.fresh.mapper.InviteRecordMapper;
import com.fresh.mapper.MemberLevelMapper;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.NotificationMapper;
import com.fresh.mapper.LogisticsTraceMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PaymentMapper;
import com.fresh.mapper.PointsLedgerMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.PresaleOrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ProductBatchMapper;
import com.fresh.mapper.PurchaseOrderMapper;
import com.fresh.mapper.StockLogMapper;
import com.fresh.mapper.RiderMapper;
import com.fresh.mapper.UserCouponMapper;
import com.fresh.mapper.ReviewMapper;
import com.fresh.mapper.SalesDailyMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SlaAlertMapper;
import com.fresh.mapper.SeckillOrderMapper;
import com.fresh.mapper.StockAlertMapper;
import com.fresh.mapper.TemperatureRecordMapper;
import com.fresh.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 演示数据初始化器（幂等）：商家、分类、商品、配送区域、轮播图、临期折扣、活动与演示订单。
 * 与 DataInitializer（用户账号）互补：判存一律按「业务键逐行」做，不按整表是否为空——
 * 表级守卫会让被部分删除/被真实任务推走状态的库永久补不回来（台账 ㊱）。
 */
@Component
public class DemoDataInitializer implements CommandLineRunner {

    /** 与 sql/seed_demo_data.sql、web-preview 镜像同口径的固定演示单号 */
    private static final String DEMO_CREATED_ORDER_NO = "FDEMO0002CREA";
    private static final String DEMO_SHIPPED_ORDER_NO = "FDEMO0001SHIP";
    /** 评价锚单：已签收演示单，种子第 6 节与纯 Java 冷启补种共用这一单号 */
    private static final String DEMO_REVIEW_ORDER_NO = "FDEMO0007REVK";
    /** 绿色账本锚单：按临期折扣价成交的已支付演示单，账本行只挂在这一单上 */
    private static final String DEMO_GREEN_ORDER_NO = "FDEMO0008GREEN";
    /** 锚单买几件——账本行的件数、减碳量、绿积分都由它推，两处必须同一个数 */
    private static final int GREEN_SEED_QTY = 2;
    /** 一件代发演示单：只由供应商直发的已支付单，商家端「直发订单」靠它展示 */
    private static final String DEMO_DROPSHIP_ORDER_NO = "FDEMO0009DROP";

    @Autowired
    private UserMapper userMapper;
    @Autowired
    private org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder bCryptPasswordEncoder;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private LogisticsTraceMapper logisticsTraceMapper;
    @Autowired
    private SlaAlertMapper slaAlertMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private CategoryMapper categoryMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private ProductBatchMapper productBatchMapper;
    @Autowired
    private DeliveryZoneMapper deliveryZoneMapper;
    @Autowired
    private BannerMapper bannerMapper;
    @Autowired
    private DiscountReminderMapper discountReminderMapper;
    @Autowired
    private AddressMapper addressMapper;
    @Autowired
    private CartItemMapper cartItemMapper;
    @Autowired
    private SeckillActivityMapper seckillActivityMapper;
    @Autowired
    private SeckillOrderMapper seckillOrderMapper;
    @Autowired
    private ReviewMapper reviewMapper;
    @Autowired
    private PaymentMapper paymentMapper;
    @Autowired
    private PresaleActivityMapper presaleActivityMapper;
    @Autowired
    private PresaleOrderMapper presaleOrderMapper;
    @Autowired
    private StockAlertMapper stockAlertMapper;
    @Autowired
    private StockLogMapper stockLogMapper;
    @Autowired
    private PurchaseOrderMapper purchaseOrderMapper;
    @Autowired
    private SalesDailyMapper salesDailyMapper;
    @Autowired
    private TemperatureRecordMapper tempRecordMapper;
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class);

    /** 种子账号初始口令：设置后统一使用；留空则逐账号随机生成，仅创建时打印一次 */
    @Value("${seed.default-password:}")
    private String seedPassword;

    /** 取种子账号初始口令：环境配置优先，否则随机 14 位并只在首启创建时打印一次 */
    private String seedRawPassword(String username) {
        if (seedPassword != null && !seedPassword.isBlank()) {
            return seedPassword.trim();
        }
        StringBuilder sb = new StringBuilder(14);
        String alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        for (int i = 0; i < 14; i++) {
            sb.append(alphabet.charAt(new Random().nextInt(alphabet.length())));
        }
        log.warn("[初始化] 账号 {} 未配置初始口令，已随机生成：{} （仅本次打印，登录后请立即修改）", username, sb);
        return sb.toString();
    }

    @Autowired
    private RiderMapper riderMapper;
    @Autowired
    private MemberLevelMapper memberLevelMapper;
    @Autowired
    private CouponTemplateMapper couponTemplateMapper;
    @Autowired
    private UserCouponMapper userCouponMapper;
    @Autowired
    private PointsLedgerMapper pointsLedgerMapper;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private com.fresh.mapper.CardKeyBatchMapper cardKeyBatchMapper;
    @Autowired
    private com.fresh.mapper.CardKeyMapper cardKeyMapper;
    @Autowired
    private BlindBoxMapper blindBoxMapper;
    @Autowired
    private BlindBoxItemMapper blindBoxItemMapper;
    @Autowired
    private GreenLedgerMapper greenLedgerMapper;
    @Autowired
    private InviteRecordMapper inviteRecordMapper;

    @Override
    public void run(String... args) {
        Long merchantId = initMerchant();
        Map<String, Long> categoryIds = initCategories();
        initProducts(merchantId, categoryIds);
        initNewbieStore(categoryIds);
        healCategoryStructure();
        initProductSpecs();
        initDeliveryZones();
        initBanners();
        initDiscountReminder(categoryIds);
        initAddressAndCart();
        initSeckillActivities();
        initPresaleActivities();
        initReviews();
        initStockAlerts();
        initSalesDaily();
        initMemberAndCoupons();
        initCardKeys();
        initBlindBoxes();
        initGreenLedger();
        initInviteRecords();
        initOrderTemperatureTraces();
        initCardKeyRedeem();
        initDropshipOrder();
        ensureLossAndSupplierFixtures(merchantId);
        backfillTempZone();
        seedInitialTemperatures();
        backfillMerchantCoords();
        backfillAddressCoords();
        seedRiders();
        seedRiderAccounts();
        refreshExpiredDemoActivities();
        rearmDemoOrders();
        rebalanceRiderLoad();
    }

    /**
     * 报损归因流水 + 供应商历史退货量的演示前置（与镜像 lib/demo-extras.js 的
     * ensureLossAndSupplierFixtures 同口径）。本轮新加的两张「反哺」屏在净种子里都是零差异状态：
     *   · 损耗结构表：全库只有 1 条 DAMAGE 流水且不带原因码 → 五种原因一个都没有，
     *     「改哪一环」的结论无从展示；
     *   · 供应商履约评分：returned_qty 全是 0 → scorecard 人人 100 分 A 级，
     *     「差供应商降权」这条闭环没有可演示的证据。
     * 单元测试喂的是合成数据，这两屏空着也照样全绿——正是体检清单要拦的假绿。
     * 货损率不补：两侧口径都是「此刻还没处理掉的过期量」快照，报废任务一跑就清零，
     * 补了反而半小时后穿帮（详见 lib/supplier-score.js 头注的已知边界）。
     */
    private static final String[][] LOSS_FIXTURES = {
        // bizNo、业务类型、数量、原因码、几天前、备注
        {"DEMOLOSS-F1", "EXPIRE", "4", "SLOW_SHELF", "1", "陈列末位、到点没折扣出去"},
        {"DEMOLOSS-F2", "EXPIRE", "2", "STORAGE", "2", "冷柜后段温度偏高，叶菜与奶品先受影响"},
        {"DEMOLOSS-F3", "DAMAGE", "5", "INCOMING_QUALITY", "4", "到货即有压伤，需向供应商退货并计入评分"},
        {"DEMOLOSS-F4", "DAMAGE", "3", "CUSTOMER", "6", "拣货与包装防护不足造成的破损"},
        {"DEMOLOSS-F5", "EXPIRE", "2", "OVER_ORDER", "18", "补货量高于动销，整盒压到期"}
    };

    private void ensureLossAndSupplierFixtures(Long merchantId) {
        int loss = ensureLossReasonFixtures(merchantId);
        int returns = ensureSupplierReturnFixture(merchantId);
        if (loss > 0 || returns > 0) {
            System.out.println("[DemoDataInitializer] 演示前置补齐：报损归因流水 " + loss
                    + " 条、供应商历史退货 " + returns + " 张采购单");
        }
    }

    /** 五类报损原因各补一条流水，按固定 bizNo 判存；末值落回商品当前库存，与既有种子流水同式。 */
    private int ensureLossReasonFixtures(Long merchantId) {
        List<Product> pool = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getMerchantId, merchantId)
                .eq(Product::getStatus, 1)
                .ge(Product::getStock, 6)
                .orderByAsc(Product::getId));
        int added = 0;
        for (int i = 0; i < LOSS_FIXTURES.length && i < pool.size(); i++) {
            String[] f = LOSS_FIXTURES[i];
            Long existed = stockLogMapper.selectCount(new LambdaQueryWrapper<StockLog>()
                    .eq(StockLog::getBizNo, f[0]));
            if (existed != null && existed > 0) {
                continue;
            }
            Product p = pool.get(i);
            int qty = Integer.parseInt(f[2]);
            int stock = p.getStock() == null ? 0 : p.getStock();
            StockLog log = new StockLog();
            log.setMerchantId(merchantId);
            log.setProductId(p.getId());
            log.setChangeQty(-qty);
            log.setBeforeStock(stock + qty);
            log.setAfterStock(stock);
            log.setBizType(f[1]);
            log.setBizNo(f[0]);
            log.setReasonCode(f[3]);
            log.setRemark(com.fresh.algorithm.LossReasons.label(f[3]) + "：" + f[5]);
            log.setCreatedAt(LocalDateTime.now().minusDays(Long.parseLong(f[4])));
            stockLogMapper.insert(log);
            added++;
        }
        return added;
    }

    /**
     * 给「采购总量最大且从未记过退货」的一家补 20% 历史退货量（刻意越过 10% 观察线，
     * 使评级落到 B 并被标记需关注，补货建议随之给出降权提示）。
     * 判存条件本身就是幂等闸门：一旦该家已有退货量就不再改动，商家真实录入的退货不会被覆盖。
     */
    private int ensureSupplierReturnFixture(Long merchantId) {
        List<PurchaseOrder> stocked = purchaseOrderMapper.selectList(new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getMerchantId, merchantId)
                .eq(PurchaseOrder::getStatus, "STOCKED")
                .isNotNull(PurchaseOrder::getSupplierId));
        if (stocked.size() < 2) {
            return 0;
        }
        Map<Long, List<PurchaseOrder>> bySupplier = new java.util.LinkedHashMap<>();
        for (PurchaseOrder po : stocked) {
            bySupplier.computeIfAbsent(po.getSupplierId(), k -> new ArrayList<>()).add(po);
        }
        Map.Entry<Long, List<PurchaseOrder>> top = null;
        int topQty = 0;
        for (Map.Entry<Long, List<PurchaseOrder>> e : bySupplier.entrySet()) {
            int qty = 0;
            boolean anyReturned = false;
            for (PurchaseOrder po : e.getValue()) {
                qty += po.getQuantity() == null ? 0 : po.getQuantity();
                if (po.getReturnedQty() != null && po.getReturnedQty() > 0) {
                    anyReturned = true;
                }
            }
            if (!anyReturned && e.getValue().size() >= 2 && qty > topQty) {
                top = e;
                topQty = qty;
            }
        }
        if (top == null) {
            return 0;
        }
        List<PurchaseOrder> rows = new ArrayList<>(top.getValue());
        rows.sort((a, b) -> (b.getQuantity() == null ? 0 : b.getQuantity())
                - (a.getQuantity() == null ? 0 : a.getQuantity()));
        int left = (int) Math.round(topQty * 0.2);
        int touched = 0;
        for (int i = 0; i < Math.min(2, rows.size()) && left > 0; i++) {
            PurchaseOrder po = rows.get(i);
            int qty = po.getQuantity() == null ? 0 : po.getQuantity();
            int take = Math.min(left, Math.max(1, (int) Math.floor(qty * 0.35)));
            purchaseOrderMapper.update(null, new LambdaUpdateWrapper<PurchaseOrder>()
                    .eq(PurchaseOrder::getId, po.getId())
                    .set(PurchaseOrder::getReturnedQty, take));
            left -= take;
            touched++;
        }
        return touched;
    }

    /**
     * 骑手运力数据自愈：运力口径是「一名骑手同一时刻只承载一单」，但种子/历史数据里
     * 多条占用中的订单都挂在同一个骑手，运力页会显示「一人挂多单」，与口径自相矛盾。
     * 按订单 id 顺序把多余的占用单挪给没有在途单的骑手；都没有空位就解绑（发货时会重新就近挂单）。
     * 与镜像 web-preview/lib/store.js 的 rebalanceRiderLoad 同口径。
     */
    private void rebalanceRiderLoad() {
        List<com.fresh.entity.Rider> riders = riderMapper.selectList(null);
        if (riders.isEmpty()) {
            return;
        }
        List<com.fresh.entity.Order> orders = orderMapper.selectList(
                new LambdaQueryWrapper<com.fresh.entity.Order>()
                        .in(com.fresh.entity.Order::getStatus, "CREATED", "PAID", "SHIPPED", "DELIVERED")
                        .isNotNull(com.fresh.entity.Order::getRiderId)
                        .orderByAsc(com.fresh.entity.Order::getId));
        Map<Long, Integer> load = new HashMap<>();
        Map<Long, Integer> caps = new HashMap<>();
        for (com.fresh.entity.Rider r : riders) {
            caps.put(r.getId(), com.fresh.algorithm.RiderCapacity.normalizeMaxLoad(r.getMaxLoad()));
        }
        int moved = 0;
        for (com.fresh.entity.Order o : orders) {
            Long rid = o.getRiderId();
            int cur = load.getOrDefault(rid, 0);
            int cap = caps.getOrDefault(rid, 1);
            if (cur < cap) {
                load.put(rid, cur + 1);
                continue;
            }
            com.fresh.entity.Rider free = riders.stream()
                    .filter(r -> load.getOrDefault(r.getId(), 0) < caps.getOrDefault(r.getId(), 1))
                    .findFirst().orElse(null);
            if (free != null) {
                o.setRiderId(free.getId());
                o.setRiderName(free.getName());
                load.put(free.getId(), load.getOrDefault(free.getId(), 0) + 1);
            } else {
                o.setRiderId(null);
                o.setRiderName(null);
            }
            orderMapper.updateById(o);
            moved++;
        }
        if (moved > 0) {
            log.info("骑手运力已按并单容量纠偏 {} 单", moved);
        }
    }

    /**
     * 时间敏感演示数据自愈：秒杀/预售/临期折扣若已过期，按设计窗口重新武装。
     * 老库（很久前种的）或长时间不重启的库，不会出现「秒杀/预售全部已结束」的演示事故。
     */
    private void refreshExpiredDemoActivities() {
        try {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime hourStart = now.withMinute(0).withSecond(0).withNano(0);
            LocalDateTime tomorrow10 = now.plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
            LocalDateTime tomorrow14 = now.plusDays(1).withHour(14).withMinute(0).withSecond(0).withNano(0);
            LocalDateTime dayAfter10 = now.plusDays(2).withHour(10).withMinute(0).withSecond(0).withNano(0);
            // 秒杀：今天整点场(进行中：草莓/蓝莓/白虾) / +2小时场(即将开始：大闸蟹/鲜牛奶/土鸡蛋) / 明天10点场(早市)
            // 昨晚22点场（菠菜/羔羊腿）故意不续期——保持「已结束」供演示结束态
            rearmSeckill("草莓", hourStart, hourStart.plusHours(2));
            rearmSeckill("蓝莓", hourStart, hourStart.plusHours(2));
            rearmSeckill("白虾", hourStart, hourStart.plusHours(2));
            rearmSeckill("大闸蟹", hourStart.plusHours(2), hourStart.plusHours(6));
            rearmSeckill("鲜牛奶", hourStart.plusHours(2), hourStart.plusHours(6));
            rearmSeckill("土鸡蛋", hourStart.plusHours(2), hourStart.plusHours(6));
            rearmSeckill("苹果", tomorrow10, tomorrow10.plusHours(4));
            rearmSeckill("香梨", tomorrow10, tomorrow10.plusHours(4));
            rearmSeckill("虾饺", tomorrow10, tomorrow10.plusHours(4));
            // 节气专场三场：与消费者端「节气秒杀专场」页同生死——页头按当天算节气，
            // 场次若过期不续期，专场页就会退化成空屏。
            rearmSeckill("秋果", hourStart, hourStart.plusHours(2));
            rearmSeckill("冬储", hourStart, hourStart.plusHours(2));
            rearmSeckill("温补", hourStart, hourStart.plusHours(2));
            // 预售：榴莲/西红柿(预订中，窗口必须包住当前时刻) / 羔羊腿(明天14点) / 清远鸡(后天10点)
            rearmPresale("榴莲", now.minusHours(2), now.plusDays(3), now.plusDays(3));
            rearmPresale("西红柿", now.minusHours(2), now.plusDays(3), now.plusDays(3));
            rearmPresale("羔羊腿", tomorrow14, tomorrow14.plusDays(5), tomorrow14.plusDays(6));
            rearmPresale("清远鸡", dayAfter10, dayAfter10.plusDays(5), dayAfter10.plusDays(6));
            // 临期折扣：蓝莓七折（过期则续期一天窗口）
            Product blueberry = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                    .like(Product::getName, "蓝莓").last("limit 1"));
            if (blueberry != null) {
                DiscountReminder dr = discountReminderMapper.selectOne(
                        new LambdaQueryWrapper<DiscountReminder>()
                                .eq(DiscountReminder::getProductId, blueberry.getId())
                                .last("limit 1"));
                if (dr != null && dr.getEndTime() != null && dr.getEndTime().isBefore(now)) {
                    dr.setStartTime(now.minusHours(1));
                    dr.setEndTime(now.plusDays(2));
                    dr.setStatus(1);
                    discountReminderMapper.updateById(dr);
                    System.out.println("[DemoDataInitializer] 临期折扣已续期: 蓝莓");
                }
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class)
                    .warn("演示活动续期失败（不影响启动）", e);
        }
    }

    /**
     * 演示订单时间窗自愈（与秒杀/预售续期同一思路）：固定单号的演示单会被真实任务推走状态——
     * 待支付单 30 分钟被超时任务取消、在途单沿状态机走到已签收，而 sql/seed_demo_data.sql
     * 按固定单号 NOT EXISTS 判存，被推走之后永远不会再种回来，「支付 / 超时取消」和
     * 「冷链在途轨迹」两屏就此长期空白。启动时把状态与时间窗钉回设计值。
     * 超时取消与配送自动推进任务已按 FDEMO 前缀放行，这里负责修复放行之前就已漂移的存量状态。
     */
    private void rearmDemoOrders() {
        try {
            User demo = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, "user").last("limit 1"));
            Address addr = demo == null ? null
                    : addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                            .eq(Address::getUserId, demo.getId())
                            .eq(Address::getIsDefault, 1)
                            .last("limit 1"));
            rearmCreatedOrder(demo, addr);
            rearmShippedOrder();
            rearmSlaAlerts();
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class)
                    .warn("演示订单重新武装失败（不影响启动）", e);
        }
    }

    /** 待支付演示单：超时取消后重置回 CREATED，库里没有这一单时（纯 Java 起的新库）补种一条 */
    private void rearmCreatedOrder(User demo, Address addr) {
        if (demo == null || addr == null) {
            return;
        }
        Product product = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .like(Product::getName, "苹果")
                .eq(Product::getStatus, 1)
                .last("limit 1"));
        if (product == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        Order o = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, DEMO_CREATED_ORDER_NO).last("limit 1"));
        if (o == null) {
            o = new Order();
            o.setOrderNo(DEMO_CREATED_ORDER_NO);
            o.setUserId(demo.getId());
            o.setMerchantId(product.getMerchantId());
            o.setAddressId(addr.getId());
            o.setTotalAmount(product.getPrice());
            o.setFreightAmount(BigDecimal.ZERO);
            o.setPayAmount(product.getPrice());
            o.setStatus("CREATED");
            o.setOrderType("NORMAL");
            o.setDeliveryType("NORMAL");
            o.setDeliveryMode("RIDER");
            o.setExpectedArrivalTime(now.plusMinutes(60));
            o.setDeliveryDistanceKm(new BigDecimal("2.80"));
            o.setEtaMinutes(60);
            o.setReceiverName(addr.getReceiver());
            o.setReceiverPhone(addr.getPhone());
            o.setReceiverAddress(addr.getProvince() + addr.getCity() + addr.getDistrict() + addr.getDetail());
            o.setRemark("普通配送");
            o.setCreatedAt(now);
            o.setUpdatedAt(now);
            orderMapper.insert(o);
            ensureDemoOrderItem(o, product);
            System.out.println("[DemoDataInitializer] 待支付演示单已补种: " + DEMO_CREATED_ORDER_NO);
            return;
        }
        // 只处理「超时取消」这一种漂移：演示里真的把它付掉了，就别把已支付的单倒回待支付
        if (!"CANCELLED".equals(o.getStatus())) {
            return;
        }
        // 取消原因必须显式置空：updateById 对 null 字段是「忽略不更新」语义，会留下待支付却带取消原因的矛盾行
        orderMapper.update(null, new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, o.getId())
                .set(Order::getStatus, "CREATED")
                .set(Order::getCancelReason, null)
                .set(Order::getPayTime, null)
                .set(Order::getReceiveTime, null)
                .set(Order::getCreatedAt, now)
                .set(Order::getUpdatedAt, now)
                .set(Order::getExpectedArrivalTime, now.plusMinutes(60)));
        ensureDemoOrderItem(o, product);
        System.out.println("[DemoDataInitializer] 待支付演示单已重新武装: " + DEMO_CREATED_ORDER_NO);
    }

    /** 在途演示单：被签收/自动收货推走后钉回 SHIPPED，并删掉超出剧本的尾部轨迹节点，避免「在途单已签收」穿帮。
     *  送达窗口钉在「已过 135 分钟」而不是未来：这条单同时是 SLA 超时告警的锚点，改成准点送达会和待处理告警自相矛盾。
     *  状态没漂移也要重锚预计送达：告警行有 rearmSlaAlerts 每天平移，但扫描算超时用的是订单字段，
     *  只重锚告警不重锚订单的话，服务挂几天就变成「超时 5563 分钟」（实测），赔付通知与告警页一起穿帮。*/
    private void rearmShippedOrder() {
        Order o = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, DEMO_SHIPPED_ORDER_NO).last("limit 1"));
        if (o == null) {
            return;
        }
        boolean drifted = "DELIVERED".equals(o.getStatus()) || "COMPLETED".equals(o.getStatus());
        LocalDateTime now = LocalDateTime.now();
        // 超时分钟数取该单待处理告警的原值（两侧种子不同：镜像 135、MySQL 45），
        // 订单送达窗口必须跟告警一致，否则「告警说超时 45 分钟」配「通知说超时 135 分钟」。
        long overdueMinutes = 135L;
        SlaAlert anchorAlert = slaAlertMapper.selectOne(new LambdaQueryWrapper<SlaAlert>()
                .eq(SlaAlert::getOrderId, o.getId()).eq(SlaAlert::getStatus, "PENDING").last("limit 1"));
        if (anchorAlert != null && anchorAlert.getOverdueMinutes() != null && anchorAlert.getOverdueMinutes() > 0) {
            overdueMinutes = anchorAlert.getOverdueMinutes();
        }
        LocalDateTime overdueEta = now.minusMinutes(overdueMinutes);
        boolean etaStale = o.getExpectedArrivalTime() == null
                || java.time.Duration.between(o.getExpectedArrivalTime(), overdueEta).abs().toMinutes() > 2;
        if (!drifted && !etaStale) {
            return;
        }
        if (!drifted && !"SHIPPED".equals(o.getStatus())) {
            return;
        }
        LambdaUpdateWrapper<Order> up = new LambdaUpdateWrapper<Order>()
                .eq(Order::getId, o.getId())
                .set(Order::getUpdatedAt, now)
                .set(Order::getExpectedArrivalTime, overdueEta)
                .set(Order::getExpectedDeliveryTime, overdueEta);
        if (drifted) {
            up.set(Order::getStatus, "SHIPPED")
                    .set(Order::getReceiveTime, null)
                    .set(Order::getPayTime, now.minusHours(4))
                    .set(Order::getShipTime, now.minusHours(3))
                    .set(Order::getCreatedAt, now.minusHours(4));
        }
        orderMapper.update(null, up);
        if (drifted) {
            logisticsTraceMapper.delete(new LambdaQueryWrapper<LogisticsTrace>()
                    .eq(LogisticsTrace::getOrderId, o.getId())
                    .notIn(LogisticsTrace::getNode, "PAID", "PACKED", "SHIPPED", "DELIVERING"));
        }
        System.out.println("[DemoDataInitializer] 在途演示单已重新武装: " + DEMO_SHIPPED_ORDER_NO
                + (drifted ? "（状态钉回 SHIPPED + 尾部轨迹清理）" : "（仅重锚预计送达时间窗）"));
    }

    /**
     * SLA 超时告警时间窗自愈：待处理告警按「预计送达 = 当前时间 - 超时分钟数」重锚。
     * 告警行是种子/迁移一次性写死的，隔天再演示就会出现「超时 45 分钟」配着昨天的送达时间这种穿帮；
     * 超时分钟数保持原值，只将预计送达时间平移，演示口径不变。
     */
    private void rearmSlaAlerts() {
        List<SlaAlert> pending = slaAlertMapper.selectList(new LambdaQueryWrapper<SlaAlert>()
                .eq(SlaAlert::getStatus, "PENDING"));
        LocalDateTime now = LocalDateTime.now();
        for (SlaAlert a : pending) {
            long overdue = a.getOverdueMinutes() == null ? 45L : a.getOverdueMinutes();
            LocalDateTime eta = now.minusMinutes(overdue);
            if (a.getExpectedArrivalTime() != null
                    && java.time.Duration.between(a.getExpectedArrivalTime(), eta).abs().toMinutes() < 2) {
                continue;
            }
            slaAlertMapper.update(null, new LambdaUpdateWrapper<SlaAlert>()
                    .eq(SlaAlert::getId, a.getId())
                    .set(SlaAlert::getExpectedArrivalTime, eta));
        }
        if (!pending.isEmpty()) {
            System.out.println("[DemoDataInitializer] SLA 待处理告警时间窗已重锚 " + pending.size() + " 条");
        }
    }

    private void ensureDemoOrderItem(Order o, Product product) {
        if (orderItemMapper.selectCount(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, o.getId())) > 0) {
            return;
        }
        OrderItem item = new OrderItem();
        item.setOrderId(o.getId());
        item.setProductId(product.getId());
        item.setProductName(product.getName());
        item.setProductImage(product.getMainImage());
        item.setPrice(product.getPrice());
        item.setQuantity(1);
        item.setFreshnessLevel(product.getFreshnessLevel());
        item.setCreatedAt(LocalDateTime.now());
        orderItemMapper.insert(item);
    }

    private void rearmSeckill(String keyword, LocalDateTime start, LocalDateTime end) {
        SeckillActivity a = seckillActivityMapper.selectOne(new LambdaQueryWrapper<SeckillActivity>()
                .like(SeckillActivity::getTitle, keyword).last("limit 1"));
        if (a != null && a.getEndTime() != null && a.getEndTime().isBefore(LocalDateTime.now())) {
            a.setStartTime(start);
            a.setEndTime(end);
            seckillActivityMapper.updateById(a);
            System.out.println("[DemoDataInitializer] 秒杀活动已重新武装: " + a.getTitle());
        }
    }

    private void rearmPresale(String keyword, LocalDateTime start, LocalDateTime end, LocalDateTime delivery) {
        PresaleActivity a = presaleActivityMapper.selectOne(new LambdaQueryWrapper<PresaleActivity>()
                .like(PresaleActivity::getTitle, keyword).last("limit 1"));
        if (a != null && a.getEndTime() != null && a.getEndTime().isBefore(LocalDateTime.now())) {
            a.setStartTime(start);
            a.setEndTime(end);
            a.setDeliveryTime(delivery);
            presaleActivityMapper.updateById(a);
            System.out.println("[DemoDataInitializer] 预售活动已重新武装: " + a.getTitle());
        }
    }

    /**
     * 温区回填（论文 4.3 多温区）：老库商品 temp_zone 为空时，按新鲜度推导补全，
     * 保证「多温区主数据」在既有数据上也能生效。
     *
     * <p>同时纠存量「需冷链却被标成常温」的商品——这类行的把关区间是 0~25℃，
     * 30℃ 也判合规，超温拦截对该商品完全失效。口径与
     * `sql/migration_forecast_coldchain_fulfillment.sql` 第 4.3 节的纠偏语句一致，
     * 也与演示镜像 `web-preview/data/seed.js` 的 zoneOf 同一条规则。
     * 幂等：只扫 temp_zone 为空、或（常温且需冷链）两类行。
     */
    private void backfillTempZone() {
        List<Product> products = productMapper.selectList(
                new LambdaQueryWrapper<Product>().isNull(Product::getTempZone)
                        .or(w -> w.eq(Product::getTempZone, "NORMAL")
                                .eq(Product::getColdChainRequired, 1)));
        for (Product p : products) {
            p.setTempZone(deriveZone(p.getFreshnessLevel(), p.getColdChainRequired()));
            productMapper.updateById(p);
        }
    }

    /**
     * 初始温度记录播种（模拟 IoT 探针首次采样）：仅对尚无任何温度记录的冷链商品写一条
     * 落在温区内的采样，供「全程温控追溯」与「超温拦截」演示。幂等：已有记录则跳过，避免重启堆积。
     */
    private void seedInitialTemperatures() {
        List<Product> cold = productMapper.selectList(
                new LambdaQueryWrapper<Product>().eq(Product::getColdChainRequired, 1));
        for (Product p : cold) {
            Long cnt = tempRecordMapper.selectCount(new LambdaQueryWrapper<TemperatureRecord>()
                    .eq(TemperatureRecord::getProductId, p.getId()));
            if (cnt != null && cnt > 0) {
                continue;
            }
            String zone = p.getTempZone() != null && !p.getTempZone().isBlank()
                    ? p.getTempZone() : deriveZone(p.getFreshnessLevel(), p.getColdChainRequired());
            double center = "FROZEN".equals(zone) ? -18.0 : 2.0;
            TemperatureRecord rec = new TemperatureRecord();
            rec.setProductId(p.getId());
            rec.setMerchantId(p.getMerchantId());
            rec.setZone(zone);
            rec.setTemp(new BigDecimal(String.valueOf(center)));
            rec.setSource("IOT_MOCK");
            rec.setStatus("OK");
            rec.setRecordedAt(LocalDateTime.now());
            tempRecordMapper.insert(rec);
        }
    }

    /** 由新鲜度推导存储温区（FROZEN→FROZEN，COLD→COLD，其余→NORMAL） */
    private String deriveZone(String freshnessLevel) {
        if ("FROZEN".equals(freshnessLevel)) {
            return "FROZEN";
        }
        if ("COLD".equals(freshnessLevel)) {
            return "COLD";
        }
        return "NORMAL";
    }

    /**
     * 需冷链的商品不得停在常温区间：新鲜度分不出冷藏/冷冻时（如草莓、蓝莓这类 FRESH 冷链品）
     * 统一按冷藏 0~4℃ 把关，避免用 0~25℃ 判定而漏报超温。
     */
    private String deriveZone(String freshnessLevel, Integer coldChainRequired) {
        String zone = deriveZone(freshnessLevel);
        return "NORMAL".equals(zone) && Integer.valueOf(1).equals(coldChainRequired) ? "COLD" : zone;
    }

    /**
     * 门店坐标回填（论文 4.4 地理围栏）：老库 merchant 坐标为空时补全成都双流坐标与配送半径。
     * 幂等：仅更新坐标为空的行。
     */
    private void backfillMerchantCoords() {
        List<Merchant> merchants = merchantMapper.selectList(
                new LambdaQueryWrapper<Merchant>().isNull(Merchant::getLatitude));
        for (Merchant m : merchants) {
            m.setLatitude(new BigDecimal("30.5789"));
            m.setLongitude(new BigDecimal("103.9476"));
            m.setDeliveryRadiusKm(new BigDecimal("30.00"));
            merchantMapper.updateById(m);
        }
    }

    /**
     * 收货地址坐标回填（论文 4.4 地理围栏）：老库地址坐标为空时按区粗略映射成都坐标。幂等。
     */
    private void backfillAddressCoords() {
        List<Address> addresses = addressMapper.selectList(
                new LambdaQueryWrapper<Address>().isNull(Address::getLatitude));
        for (Address a : addresses) {
            // 演示用「无坐标」地址：保持空坐标，供结算页演示 NO_COORD 降级，不参与老库回填
            if (a.getDetail() != null && a.getDetail().contains("无坐标演示")) {
                continue;
            }
            if ("双流区".equals(a.getDistrict())) {
                a.setLatitude(new BigDecimal("30.5789"));
                a.setLongitude(new BigDecimal("103.9476"));
            } else {
                a.setLatitude(new BigDecimal("30.6394"));
                a.setLongitude(new BigDecimal("104.0633"));
            }
            addressMapper.updateById(a);
        }
    }

    /**
     * 骑手运力池播种（论文 4.4 骑手调度）：为演示商家写入 5 名带坐标的在线骑手，
     * 号码统一用骑手专属号段 1391xxxxxxx，避免与 admin/shop/user 的手机号撞号
     * （撞号会让「按手机号找人」的验证码登录与告警收件人解析出现二义性）。
     * 幂等：按骑手姓名逐行判存（表级守卫会让「删了一名骑手」的库永远补不回）。
     */
    private void seedRiders() {
        Long merchantId = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>().last("limit 1")).getId();
        rider("骑手小鲜", "13910000001", merchantId, "30.6000", "103.9800", 3, "3.00");
        rider("骑手阿冷", "13910000002", merchantId, "30.6200", "104.0200", 3, "3.00");
        rider("骑手老周", "13910000003", merchantId, "30.5700", "103.9300", 3, "3.00");
        rider("骑手阿速", "13910000004", merchantId, "30.6586", "104.0650", 4, "5.00");
        rider("骑手小满", "13910000005", merchantId, "30.5500", "104.0000", 2, "2.50");
        // 绿色冷鲜坊（id=3）走「自有运力 SELF」渠道，是「平台优先、自有骑手兜底」设计里的兜底演示店。
        // 必须配自有骑手，否则 SELF 订单支付后会被 SelfDispatchRetryTask 因「本店无骑手」结构性不可派
        // 自动降级为 PLATFORM，既破坏演示意图，也让 L0 端到端（商家手动履约→用户收货→评价）链断裂。
        // 骑手落在演示消费者默认地址（30.6394,104.0633）覆盖区内、半径给足，保证下单即可命中、订单稳定保持 SELF。
        rider("骑手冷锋", "13910000006", 3L, "30.6394", "104.0633", 3, "30.00");
    }

    /**
     * 骑手端账号播种：每名骑手对应一个 role=RIDER 的登录账号（rider01…，初始密码 123456），
     * 并把 user.id 回填到 rider.user_id——骑手端接口的归属校验依赖这条链路。
     */
    private void seedRiderAccounts() {
        List<Rider> riders = riderMapper.selectList(new LambdaQueryWrapper<Rider>().orderByAsc(Rider::getId));
        int idx = 1;
        for (Rider r : riders) {
            String username = String.format("rider%02d", idx++);
            User account = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, username).last("limit 1"));
            if (account == null) {
                account = new User();
                account.setUsername(username);
                account.setPassword(bCryptPasswordEncoder.encode(seedRawPassword(username)));
                account.setNickname(r.getName());
                // 手机号只在没被别的账号占用时才带上：同号会让「按手机号找人」的
                // 验证码登录与告警收件人解析出现二义性，宁可留空（骑手端按用户名登录）
                boolean phoneTaken = r.getPhone() != null && userMapper.selectCount(
                        new LambdaQueryWrapper<User>().eq(User::getPhone, r.getPhone())) > 0;
                account.setPhone(phoneTaken ? null : r.getPhone());
                account.setEmail(username + "@fresh.local");
                account.setRole("RIDER");
                account.setStatus(1);
                userMapper.insert(account);
                log.info("骑手端账号已开通：{}（{}）", username, r.getName());
            }
            if (!account.getId().equals(r.getUserId())) {
                r.setUserId(account.getId());
                riderMapper.updateById(r);
            }
        }
    }

    private void rider(String name, String phone, Long merchantId, String lat, String lng,
                       int maxLoad, String radiusKm) {
        Rider existing = riderMapper.selectOne(new LambdaQueryWrapper<Rider>()
                .eq(Rider::getName, name).last("limit 1"));
        if (existing != null) {
            // 行级自愈：老库补并单容量、服务半径，并把撞号的老手机号换成骑手专属号段
            boolean dirty = existing.getMaxLoad() == null || existing.getServiceRadiusKm() == null
                    || !phone.equals(existing.getPhone());
            if (dirty) {
                existing.setMaxLoad(existing.getMaxLoad() == null
                        ? maxLoad : existing.getMaxLoad());
                existing.setServiceRadiusKm(existing.getServiceRadiusKm() == null
                        ? new BigDecimal(radiusKm) : existing.getServiceRadiusKm());
                if (!phone.equals(existing.getPhone())
                        && userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getPhone, phone)) == 0) {
                    existing.setPhone(phone);
                }
                riderMapper.updateById(existing);
            }
            return;
        }
        Rider r = new Rider();
        r.setMerchantId(merchantId);
        r.setName(name);
        r.setPhone(phone);
        r.setLatitude(new BigDecimal(lat));
        r.setLongitude(new BigDecimal(lng));
        r.setMaxLoad(maxLoad);
        r.setServiceRadiusKm(new BigDecimal(radiusKm));
        r.setStatus("IDLE");
        riderMapper.insert(r);
    }

    /**
     * 销量日汇总（销量预测数据源）：以商品累计销量为规模，生成最近 60 天的日销量。
     * 含周末走高（周期 7）+ 轻微上升趋势 + 随机波动，保证预测与图表有意义。幂等：表非空则跳过。
     */
    private void initSalesDaily() {
        List<Product> products = productMapper.selectList(null);
        if (products.isEmpty()) {
            return;
        }
        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(60);
        // 查缺补漏：已存在的 (日期, 商品) 组合保留（含支付实时写入的真实记录），缺失的按同款模式补齐。
        // 这样「模拟历史 → 真实增量」的衔接处不会出现量级断崖（曾导致预测 MAPE 高达 558%）。
        java.util.Set<String> existing = new java.util.HashSet<>();
        for (SalesDaily sd : salesDailyMapper.selectList(
                new LambdaQueryWrapper<SalesDaily>().ge(SalesDaily::getStatDate, start))) {
            existing.add(sd.getStatDate() + "_" + sd.getProductId());
        }
        Random rnd = new Random(20261014L);
        int days = 60;
        int total = 0;
        for (Product p : products) {
            int salesTotal = p.getSales() == null ? 0 : p.getSales();
            double avg = Math.max(1.0, salesTotal / 90.0);
            double vol = 0.16 + (p.getId() % 4) * 0.02;
            BigDecimal price = p.getPrice() == null ? BigDecimal.ZERO : p.getPrice();
            for (LocalDate d = start; d.isBefore(today); d = d.plusDays(1)) {
                if (existing.contains(d + "_" + p.getId())) {
                    continue;
                }
                int dow = d.getDayOfWeek().getValue();
                double week = dow >= 6 ? 1.25 : (dow == 5 ? 1.12 : 0.95);
                double trend = 1.0 + (days - java.time.temporal.ChronoUnit.DAYS.between(d, today)) * 0.004;
                double noise = 1.0 + (rnd.nextDouble() - 0.5) * 2 * vol;
                int qty = (int) Math.max(0, Math.round(avg * week * trend * noise));
                SalesDaily sd = new SalesDaily();
                sd.setStatDate(d);
                sd.setProductId(p.getId());
                sd.setMerchantId(p.getMerchantId());
                sd.setQuantity(qty);
                sd.setAmount(price.multiply(BigDecimal.valueOf(qty)));
                try {
                    salesDailyMapper.insert(sd);
                } catch (org.springframework.dao.DuplicateKeyException race) {
                    // 多实例并发启动：两个 JVM 同时看到同一 (stat_date, product_id) 缺口并各自 INSERT，
                    // 后到的必撞 uk_date_product。历史销量按天幂等，跳过即可，不能让启动初始化失败把实例带停。
                    continue;
                }
                total++;
            }
        }
        if (total > 0) {
            System.out.println("[DemoDataInitializer] 销量历史生成/补齐 " + total + " 条（"
                    + products.size() + " 个商品 × 近 60 天缺口）");
        }
    }

    /** 预售活动：榴莲/西红柿（预订中）+ 羔羊腿（明天14点）+ 清远鸡（后天10点），共 4 场 */
    private void initPresaleActivities() {
        // 同秒杀：判存在 presale() 里按标题逐行做，表级守卫会让只剩一场的库永远补不回其余场次
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime yesterday10 = now.minusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
        LocalDateTime tomorrow14 = now.plusDays(1).withHour(14).withMinute(0).withSecond(0).withNano(0);
        LocalDateTime dayAfter10 = now.plusDays(2).withHour(10).withMinute(0).withSecond(0).withNano(0);
        // 昨天10点场（预订中，与「今天整点秒杀场」错开小时，避免合并成同一场）
        presale("金枕榴莲整箱预售 · 产地直发", "榴莲", "79.90", 50, 2,
                yesterday10, yesterday10.plusDays(3), yesterday10.plusDays(3));
        presale("有机西红柿预售 · 沙瓤多汁2kg", "西红柿", "12.90", 60, 3,
                yesterday10, yesterday10.plusDays(3), yesterday10.plusDays(3));
        // 明天14点场（即将开始）
        presale("草原羔羊腿年货预售 · 提前锁价", "羔羊腿", "148.00", 20, 3,
                tomorrow14, tomorrow14.plusDays(5), tomorrow14.plusDays(6));
        // 后天10点场（即将开始）
        presale("清远鸡预售 · 现宰直发1只", "清远鸡", "49.90", 30, 2,
                dayAfter10, dayAfter10.plusDays(5), dayAfter10.plusDays(6));
    }

    private void presale(String title, String productKeyword, String price,
                         int stock, int limit, LocalDateTime start, LocalDateTime end, LocalDateTime delivery) {
        if (presaleActivityMapper.selectCount(new LambdaQueryWrapper<PresaleActivity>()
                .eq(PresaleActivity::getTitle, title)) > 0) {
            return;
        }
        Product product = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .like(Product::getName, productKeyword)
                .eq(Product::getStatus, 1)
                .last("limit 1"));
        if (product == null) {
            return;
        }
        PresaleActivity activity = new PresaleActivity();
        activity.setTitle(title);
        activity.setProductId(product.getId());
        activity.setPresalePrice(new BigDecimal(price));
        activity.setPresaleStock(stock);
        activity.setLimitPerUser(limit);
        activity.setStartTime(start);
        activity.setEndTime(end);
        activity.setDeliveryTime(delivery);
        activity.setStatus(1);
        presaleActivityMapper.insert(activity);
    }

    /**
     * 库存预警样本：挑「库存 ≤ 预警阈值」的在售商品补一条待处理低库存预警，按（商品, 类型）逐行判存。
     * 老写法是表级判存 + 锚死大闸蟹：那件商品库存 20 已高于阈值 10，种出来是一条自相矛盾的预警；
     * 而库里一旦有扫描任务生成的临期预警，表级守卫又把真正的低库存预警永久挡在门外。
     * 目录里没有低于阈值的商品时就不补——低库存这一屏交给 StockScanTask 每 5 分钟真实扫出，不伪造。
     */
    private void initStockAlerts() {
        List<Product> low = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .isNotNull(Product::getAlertThreshold)
                .apply("stock <= alert_threshold")
                .orderByAsc(Product::getId)
                .last("limit 5"));
        for (Product p : low) {
            if (stockAlertMapper.selectCount(new LambdaQueryWrapper<StockAlert>()
                    .eq(StockAlert::getProductId, p.getId())
                    .eq(StockAlert::getAlertType, "LOW_STOCK")) > 0) {
                continue;
            }
            StockAlert alert = new StockAlert();
            alert.setProductId(p.getId());
            alert.setAlertType("LOW_STOCK");
            alert.setAlertThreshold(p.getAlertThreshold());
            alert.setCurrentStock(p.getStock());
            alert.setStatus("PENDING");
            stockAlertMapper.insert(alert);
        }
    }

    /** 秒杀活动：今天整点场（进行中）+ +2小时场（即将开始）+ 明天10点早市场 + 昨晚22点场（已结束），共 11 个活动 */
    private void initSeckillActivities() {
        // 判存在 seckill() 里按活动标题逐行做：表级守卫下，只要库里还剩一场（历史原因常见），
        // 其余场次永远补不回来（实测演示库只剩 2 场 / 设计 11 场，秒杀页几乎空白）。
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime hourStart = now.withMinute(0).withSecond(0).withNano(0);
        LocalDateTime tomorrow10 = now.plusDays(1).withHour(10).withMinute(0).withSecond(0).withNano(0);
        LocalDateTime yesterday22 = now.minusDays(1).withHour(22).withMinute(0).withSecond(0).withNano(0);
        // 今天当前整点场（进行中）：草莓 / 蓝莓 / 白虾
        seckill("草莓秒杀 · 丹东99 直降 20 元", "草莓", "49.90", 100, 1,
                hourStart, hourStart.plusHours(2));
        seckill("蓝莓秒杀 · 云南12盒中大果", "蓝莓", "59.90", 80, 1,
                hourStart, hourStart.plusHours(2));
        seckill("白虾秒杀 · 厄瓜多尔40/50大规格", "白虾", "99.00", 60, 1,
                hourStart, hourStart.plusHours(2));
        // 今天 +2 小时场（即将开始，与进行时场首尾相接）：大闸蟹 / 鲜牛奶 / 土鸡蛋
        seckill("大闸蟹早鸟秒杀 · 限时预约", "大闸蟹", "299.00", 100, 1,
                hourStart.plusHours(2), hourStart.plusHours(6));
        seckill("鲜牛奶秒杀 · 低温醇香2提", "鲜牛奶", "39.90", 100, 1,
                hourStart.plusHours(2), hourStart.plusHours(6));
        seckill("土鸡蛋秒杀 · 散养30枚", "土鸡蛋", "25.90", 100, 1,
                hourStart.plusHours(2), hourStart.plusHours(6));
        // 明天10点早市场（即将开始）：苹果 / 香梨 / 虾饺皇
        seckill("早市秒杀 · 红富士苹果礼盒", "苹果", "29.90", 100, 1,
                tomorrow10, tomorrow10.plusHours(4));
        seckill("早市秒杀 · 库尔勒香梨5kg", "香梨", "19.90", 100, 1,
                tomorrow10, tomorrow10.plusHours(4));
        seckill("早市秒杀 · 手工虾饺皇24只", "虾饺", "29.90", 100, 1,
                tomorrow10, tomorrow10.plusHours(4));
        // 昨晚22点场（已结束，演示结束态；不纳入 refreshExpiredDemoActivities 续期）
        seckill("晚间秒杀 · 有机菠菜300g", "菠菜", "6.90", 20, 1,
                yesterday22, yesterday22.plusHours(1));
        seckill("晚间秒杀 · 草原羔羊腿2kg", "羔羊腿", "99.00", 20, 1,
                yesterday22, yesterday22.plusHours(1));
        // 节气专场三场（进行中）：与「商家在活动推荐里采纳节气推荐」落库的形态一致——
        // 同一条 source='solar-term' 标记，消费者端「节气秒杀专场」页与卡片角标都只认这个字段。
        // 标题各带一个唯一令牌（秋果/冬储/温补），时间窗自愈按令牌精确命中，
        // 不会误伤同名商品的普通场次（例如「早市秒杀 · 红富士苹果礼盒」）。
        seckill("节气专场 · 秋果红富士苹果礼盒", "苹果", "29.90", 60, 1,
                hourStart, hourStart.plusHours(2), SolarTerm.SOURCE_SOLAR_TERM);
        seckill("节气专场 · 冬储厄瓜多尔白虾40/50", "白虾", "89.00", 40, 1,
                hourStart, hourStart.plusHours(2), SolarTerm.SOURCE_SOLAR_TERM);
        seckill("节气专场 · 温补草原羔羊腿2kg", "羔羊腿", "89.00", 30, 1,
                hourStart, hourStart.plusHours(2), SolarTerm.SOURCE_SOLAR_TERM);
    }

    private void seckill(String title, String productKeyword, String price,
                         int stock, int limit, LocalDateTime start, LocalDateTime end) {
        seckill(title, productKeyword, price, stock, limit, start, end, null);
    }

    private void seckill(String title, String productKeyword, String price,
                         int stock, int limit, LocalDateTime start, LocalDateTime end, String source) {
        if (seckillActivityMapper.selectCount(new LambdaQueryWrapper<SeckillActivity>()
                .eq(SeckillActivity::getTitle, title)) > 0) {
            return;
        }
        Product product = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .like(Product::getName, productKeyword)
                .eq(Product::getStatus, 1)
                .last("limit 1"));
        if (product == null) {
            return;
        }
        SeckillActivity activity = new SeckillActivity();
        activity.setTitle(title);
        activity.setProductId(product.getId());
        activity.setSeckillPrice(new BigDecimal(price));
        activity.setSeckillStock(stock);
        activity.setLimitPerUser(limit);
        activity.setStartTime(start);
        activity.setEndTime(end);
        activity.setStatus(1);
        activity.setSource(source);
        seckillActivityMapper.insert(activity);
    }

    /**
     * 演示评价（买家「我的评价」/ 商家「评价管理」/ 商品详情评分）。
     * 早期写法给每条评价自造 order_id=900001…，而 review 表没有外键，于是库里静默多出几条
     * 「订单号空白、订单详情查不到」的无主行 —— 行数体检抓到过两次（台账 ㊱），主库补齐时又复现。
     * 现改为只往已签收演示单（{@value #DEMO_REVIEW_ORDER_NO}）的真实明细上挂：
     * review.order_item_id 是唯一索引，「一个明细一条评价」既是业务规则也是这里的幂等键。
     * 挂不住就跳过，宁可少几条也不造孤儿。文案与种子 SQL 第 6 节逐字一致，两侧共用一套判存。
     */
    private void initReviews() {
        try {
            User demoUser = userMapper.selectOne(
                    new LambdaQueryWrapper<User>().eq(User::getUsername, "user"));
            if (demoUser == null) {
                return;
            }
            Order anchor = ensureReviewAnchorOrder(demoUser);
            if (anchor == null) {
                return;
            }
            List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .eq(OrderItem::getOrderId, anchor.getId())
                    .orderByAsc(OrderItem::getId));
            int inserted = 0;
            for (OrderItem item : items) {
                if (reviewMapper.selectCount(new LambdaQueryWrapper<Review>()
                        .eq(Review::getOrderItemId, item.getId())) > 0) {
                    continue;
                }
                reviewMapper.insert(demoReview(anchor, item, reviewCopy(item.getProductName())));
                inserted++;
            }
            if (inserted > 0) {
                System.out.println("[DemoDataInitializer] 演示评价已补种 " + inserted
                        + " 条（挂在 " + DEMO_REVIEW_ORDER_NO + " 的明细上）");
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class)
                    .warn("演示评价种子失败（不影响启动）", e);
        }
    }

    /** 演示评价文案位：星级 / 文案 / 图片 / 匿名 / 商家回复 / 签收后几小时评 */
    private record ReviewCopy(int rating, String content, String images, int anonymous,
                              String reply, long hoursAfterReceipt) {
    }

    /**
     * 评价文案按商品名取，与 sql/seed_demo_data.sql 第 6 节逐字一致（含星级/匿名/商家回复/签收后间隔），
     * 两侧共用一套文案才不会各插一遍、互相看不见。
     */
    private static ReviewCopy reviewCopy(String productName) {
        String name = productName == null ? "" : productName;
        if (name.contains("苹果")) {
            return new ReviewCopy(5, "苹果非常新鲜，又大又甜，包装也很好，物流很快，冷链配送很到位！",
                    "/products/apple.jpg", 0, null, 2);
        }
        if (name.contains("榴莲")) {
            return new ReviewCopy(5, "干苞黄肉，榴莲味浓郁，开了四房肉，值得。", null, 0, null, 8);
        }
        if (name.contains("草莓")) {
            return new ReviewCopy(4, "草莓个头挺大，甜度可以，就是有点压痕，希望包装再加强。",
                    null, 1, "感谢支持，会持续把控品质！", 20);
        }
        return new ReviewCopy(4, "生鲜品质不错，生产日期新鲜，包装也到位，会考虑回购。", null, 0, null, 20);
    }

    /** 评价时间一律取「签收之后」：早于签收会在订单详情与评价管理两处互相矛盾，体检判据专门盯这一条 */
    private Review demoReview(Order anchor, OrderItem item, ReviewCopy copy) {
        Review review = new Review();
        review.setOrderId(anchor.getId());
        review.setOrderItemId(item.getId());
        review.setProductId(item.getProductId());
        review.setUserId(anchor.getUserId());
        review.setRating(copy.rating());
        review.setContent(copy.content());
        review.setImages(copy.images());
        review.setAnonymous(copy.anonymous());
        review.setReply(copy.reply());
        LocalDateTime received = anchor.getReceiveTime();
        review.setCreatedAt(received == null
                ? LocalDateTime.now() : received.plusHours(copy.hoursAfterReceipt()));
        return review;
    }

    /**
     * 评价锚单：已签收演示单，与 sql/seed_demo_data.sql 第 6 节同一单号、同一时间口径
     * （前 5 天下单 → 前 4 天发货 → 前 2 天签收，货款取在售前 3 件商品）。
     * 纯 Java 起的新库里没有这一单，评价就没有能挂的明细，所以这里连单带明细、支付流水、
     * 签收轨迹一起补；SQL 已经播过时直接复用，不改它的状态与金额。
     */
    private Order ensureReviewAnchorOrder(User demo) {
        Order anchor = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, DEMO_REVIEW_ORDER_NO).last("limit 1"));
        if (anchor != null) {
            return anchor;
        }
        Address addr = addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                .eq(Address::getUserId, demo.getId())
                .orderByDesc(Address::getIsDefault)
                .orderByAsc(Address::getId)
                .last("limit 1"));
        List<Product> products = productMapper.selectList(new LambdaQueryWrapper<Product>()
                .eq(Product::getStatus, 1)
                .orderByAsc(Product::getId)
                .last("limit 3"));
        if (addr == null || products.isEmpty()) {
            return null;
        }
        LocalDateTime paidAt = LocalDateTime.now().minusDays(5);
        LocalDateTime receivedAt = LocalDateTime.now().minusDays(2);

        anchor = newAnchorOrder(demo, addr, products, paidAt, receivedAt);
        orderMapper.insert(anchor);
        for (Product p : products) {
            orderItemMapper.insert(newAnchorItem(anchor, p, paidAt));
        }
        paymentMapper.insert(newAnchorPayment(anchor, demo.getId(), paidAt));

        trace(anchor.getId(), "PAID", "订单支付成功，等待商家备货", paidAt);
        trace(anchor.getId(), "PACKED", "商品已完成打包，冷链锁鲜出库", paidAt.plusHours(36));
        trace(anchor.getId(), "SHIPPED", "冷链车已揽收发出，全程 0-4℃ 控温", paidAt.plusDays(1));
        trace(anchor.getId(), "SIGNED", "收件人已当面签收，订单完成", receivedAt);
        System.out.println("[DemoDataInitializer] 评价锚单已补种: " + DEMO_REVIEW_ORDER_NO);
        return anchor;
    }

    /** 货款取这 3 件商品当前售价、运费 6 元，实付 = 货款 + 运费（体检判据「演示订单金额自洽」同口径） */
    private Order newAnchorOrder(User demo, Address addr, List<Product> products,
                                 LocalDateTime paidAt, LocalDateTime receivedAt) {
        BigDecimal goods = products.stream().map(Product::getPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal freight = new BigDecimal("6.00");
        Order anchor = new Order();
        anchor.setOrderNo(DEMO_REVIEW_ORDER_NO);
        anchor.setUserId(demo.getId());
        anchor.setMerchantId(products.get(0).getMerchantId());
        anchor.setAddressId(addr.getId());
        anchor.setTotalAmount(goods);
        anchor.setFreightAmount(freight);
        anchor.setPayAmount(goods.add(freight));
        anchor.setStatus("COMPLETED");
        anchor.setOrderType("NORMAL");
        anchor.setDeliveryType("COLD_CHAIN");
        anchor.setDeliveryMode("RIDER");
        anchor.setReceiverName(addr.getReceiver());
        anchor.setReceiverPhone(addr.getPhone());
        anchor.setReceiverAddress(addr.getProvince() + addr.getCity() + addr.getDistrict() + addr.getDetail());
        anchor.setRemark("冷链配送 · 已当面签收");
        anchor.setPayTime(paidAt);
        anchor.setShipTime(paidAt.plusDays(1));
        anchor.setReceiveTime(receivedAt);
        anchor.setCreatedAt(paidAt);
        anchor.setUpdatedAt(receivedAt);
        return anchor;
    }

    private OrderItem newAnchorItem(Order anchor, Product p, LocalDateTime paidAt) {
        OrderItem item = new OrderItem();
        item.setOrderId(anchor.getId());
        item.setProductId(p.getId());
        item.setProductName(p.getName());
        item.setProductImage(p.getMainImage());
        item.setPrice(p.getPrice());
        item.setQuantity(1);
        item.setFreshnessLevel(p.getFreshnessLevel());
        item.setCreatedAt(paidAt);
        return item;
    }

    /** 已签收单必须有成功支付，否则详情页「已支付」与流水自相矛盾（与种子第 6 节同一单号） */
    private Payment newAnchorPayment(Order anchor, Long userId, LocalDateTime paidAt) {
        Payment payment = new Payment();
        payment.setPayNo("PDEMO0003REVK");
        payment.setOrderId(anchor.getId());
        payment.setUserId(userId);
        payment.setChannel("WECHAT");
        payment.setAmount(anchor.getPayAmount());
        payment.setStatus("SUCCESS");
        payment.setMock(1);
        payment.setTransactionId("MOCKDEMO0003REVKTX");
        payment.setCodeUrl("mockpay://pay/PDEMO0003REVK");
        payment.setCreatedAt(paidAt);
        payment.setPaidAt(paidAt);
        return payment;
    }

    /** 轨迹节点按「单号 + 节点」判存：SQL 第 6 节播过同样四个节点，这里不重复插 */
    private void trace(Long orderId, String node, String description, LocalDateTime at) {
        if (logisticsTraceMapper.selectCount(new LambdaQueryWrapper<LogisticsTrace>()
                .eq(LogisticsTrace::getOrderId, orderId)
                .eq(LogisticsTrace::getNode, node)) > 0) {
            return;
        }
        LogisticsTrace t = new LogisticsTrace();
        t.setOrderId(orderId);
        t.setNode(node);
        t.setDescription(description);
        t.setLocation("成都仓 → 锦江区");
        t.setTraceTime(at);
        t.setCreatedAt(at);
        logisticsTraceMapper.insert(t);
    }

    /**
     * 会员等级 / 优惠券模板 / 券包 / 积分流水 / 站内信：新库「开箱即用」的演示底座。
     * 全部幂等（表空才插、按唯一码判重、券包已有则跳过），重复启动不产生脏数据。
     */
    private void initMemberAndCoupons() {
        try {
            // 1) 会员等级三档：普通 / 银卡 / 金卡
            if (memberLevelMapper.selectCount(null) == 0) {
                memberLevel(1, "普通会员", 0, "1.00", "1.00");
                memberLevel(2, "银卡会员", 500, "0.95", "1.20");
                memberLevel(3, "金卡会员", 2000, "0.90", "1.50");
            }
            // 2) 优惠券模板（按 template_code 幂等补齐）
            couponTemplate("NEW30_10", "新人专享 满30减10", "FULL_REDUCTION", "30", "10", "1.00", "0", 1);
            couponTemplate("FULL99_15", "满99减15 全场券", "FULL_REDUCTION", "99", "15", "1.00", "0", 2);
            couponTemplate("FULL199_40", "满199减40 全场券", "FULL_REDUCTION", "199", "40", "1.00", "0", 1);
            couponTemplate("DISCOUNT90", "全场9折券（无门槛）", "DISCOUNT", "0", "0", "0.90", "30", 1);
            couponTemplate("SILVER59_12", "银卡专享 满59减12", "FULL_REDUCTION", "59", "12", "1.00", "0", 1, 2);
            couponTemplate("GOLD29_8", "金卡专享 满29减8", "FULL_REDUCTION", "29", "8", "1.00", "0", 1, 3);

            // 3) 演示账号会员态：银卡 + 200 积分 + 600 成长值（仅当尚未发过积分）
            User demo = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, "user").last("limit 1"));
            if (demo == null) {
                return;
            }
            boolean freshPoints = demo.getPoints() == null || demo.getPoints() == 0L;
            if (freshPoints) {
                demo.setPoints(200L);
                demo.setGrowth(600);
                demo.setMemberLevelId(2L);
                userMapper.updateById(demo);
            }

            // 4) 券包：一张未使用的券都没有时，按模板发 3 张
            Long myCoupons = userCouponMapper.selectCount(new LambdaQueryWrapper<UserCoupon>()
                    .eq(UserCoupon::getUserId, demo.getId())
                    .eq(UserCoupon::getStatus, "UNUSED"));
            if (myCoupons == null || myCoupons == 0) {
                issueCoupon(demo.getId(), "NEW30_10");
                issueCoupon(demo.getId(), "FULL99_15");
                issueCoupon(demo.getId(), "DISCOUNT90");
            }

            // 5) 积分流水：个人中心「积分明细」不能空白
            Long ledgers = pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                    .eq(PointsLedger::getUserId, demo.getId()));
            if (ledgers == null || ledgers == 0) {
                PointsLedger ledger = new PointsLedger();
                ledger.setUserId(demo.getId());
                ledger.setChangeType("EARN");
                ledger.setPoints(demo.getPoints() == null ? 0 : demo.getPoints().intValue());
                ledger.setBalance(ledger.getPoints());
                ledger.setBizNo("DEMO_POINTS_" + demo.getId());
                ledger.setRemark("演示数据：新人积分发放");
                ledger.setCreatedAt(LocalDateTime.now().minusDays(7));
                pointsLedgerMapper.insert(ledger);
            }

            // 6) 站内信：铃铛与消息中心有未读 / 已读样例
            Long notes = notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                    .eq(Notification::getUserId, demo.getId()));
            if (notes == null || notes == 0) {
                notification(demo.getId(), "ORDER", "订单已发货",
                        "您的订单已由骑手取货，冷链配送中，请注意接听电话。", 0,
                        "DEMO_MSG_SHIP_" + demo.getId(), "/orders");
                notification(demo.getId(), "COUPON", "优惠券到账提醒",
                        "「满99减15 全场券」已存入您的券包，有效期内下单可直接抵扣。", 1,
                        "DEMO_MSG_COUPON_" + demo.getId(), "/profile");
            }
        } catch (Exception e) {
            // 会员/券种子失败不阻断应用启动
            org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class)
                    .warn("会员/优惠券演示数据初始化失败（不影响启动）", e);
        }
    }

    private void memberLevel(int level, String name, int growthMin, String discountRate, String pointsRate) {
        MemberLevel ml = new MemberLevel();
        ml.setLevel(level);
        ml.setName(name);
        ml.setGrowthMin(growthMin);
        ml.setDiscountRate(new BigDecimal(discountRate));
        ml.setPointsRate(new BigDecimal(pointsRate));
        memberLevelMapper.insert(ml);
    }

    private void couponTemplate(String code, String name, String type, String threshold, String amount,
                                String discountRate, String discountCap, int perLimit) {
        couponTemplate(code, name, type, threshold, amount, discountRate, discountCap, perLimit, 0);
    }

    /** memberLevelId：0-全部用户 2-银卡及以上 3-金卡及以上 */
    private void couponTemplate(String code, String name, String type, String threshold, String amount,
                                String discountRate, String discountCap, int perLimit, int memberLevelId) {
        Long exists = couponTemplateMapper.selectCount(new LambdaQueryWrapper<CouponTemplate>()
                .eq(CouponTemplate::getTemplateCode, code));
        if (exists != null && exists > 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        CouponTemplate t = new CouponTemplate();
        t.setTemplateCode(code);
        t.setName(name);
        t.setType(type);
        t.setThreshold(new BigDecimal(threshold));
        t.setAmount(new BigDecimal(amount));
        t.setDiscountRate(new BigDecimal(discountRate));
        t.setDiscountCap(new BigDecimal(discountCap));
        t.setTotalCount(9999);
        t.setClaimedCount(0);
        t.setPerLimit(perLimit);
        t.setScope("ALL");
        t.setMemberLevelId(memberLevelId);
        t.setStartTime(now.minusDays(1));
        t.setEndTime(now.plusDays(30));
        t.setValidDays(30);
        t.setStatus(1);
        couponTemplateMapper.insert(t);
    }

    private void issueCoupon(Long userId, String templateCode) {
        CouponTemplate t = couponTemplateMapper.selectOne(new LambdaQueryWrapper<CouponTemplate>()
                .eq(CouponTemplate::getTemplateCode, templateCode).last("limit 1"));
        if (t == null) {
            return;
        }
        UserCoupon uc = new UserCoupon();
        uc.setUserId(userId);
        uc.setTemplateId(t.getId());
        uc.setCouponCode("DEMO" + t.getId() + "-" + userId);
        uc.setStatus("UNUSED");
        uc.setClaimedAt(LocalDateTime.now());
        uc.setExpireAt(LocalDateTime.now().plusDays(t.getValidDays() == null ? 30 : t.getValidDays()));
        userCouponMapper.insert(uc);
    }

    /**
     * 卡密演示批次：会员激活码 / 积分卡 / 专享券卡三批，按 batchNo 判存补行（幂等，不重建表）。
     * 码随机生成，答辩时从后台「卡密管理」复制一个未兑换码现场核销。
     */
    private void initCardKeys() {
        try {
            cardKeyBatch("CARD-DEMO-VIP30", "金卡会员 30 天激活码", "MEMBER", "VIP", 20, 3L, 30, null, null);
            cardKeyBatch("CARD-DEMO-PTS500", "500 积分补给卡密", "POINTS", "PTS", 10, null, null, 500, null);
            CouponTemplate tpl = couponTemplateMapper.selectOne(new LambdaQueryWrapper<CouponTemplate>()
                    .eq(CouponTemplate::getStatus, 1).orderByAsc(CouponTemplate::getId).last("limit 1"));
            if (tpl != null) {
                cardKeyBatch("CARD-DEMO-CPN10", "会员专享券激活码", "COUPON", "CPN", 10, null, null, null, tpl.getId());
            }
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 卡密演示批次补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    private void cardKeyBatch(String batchNo, String name, String benefitType, String prefix, int quantity,
                              Long memberLevelId, Integer durationDays, Integer points, Long couponTemplateId) {
        Long exists = cardKeyBatchMapper.selectCount(new LambdaQueryWrapper<CardKeyBatch>()
                .eq(CardKeyBatch::getBatchNo, batchNo));
        if (exists != null && exists > 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        CardKeyBatch batch = new CardKeyBatch();
        batch.setBatchNo(batchNo);
        batch.setName(name);
        batch.setBenefitType(benefitType);
        batch.setCodePrefix(prefix);
        batch.setQuantity(quantity);
        batch.setMemberLevelId(memberLevelId);
        batch.setDurationDays(durationDays);
        batch.setPoints(points);
        batch.setCouponTemplateId(couponTemplateId);
        batch.setStartAt(now.minusDays(1));
        batch.setEndAt(now.plusDays(90));
        batch.setRemark("演示批次");
        batch.setStatus(1);
        cardKeyBatchMapper.insert(batch);
        for (int i = 0; i < quantity; i++) {
            CardKey key = new CardKey();
            key.setCode(com.fresh.service.CardKeyService.generateCode(prefix));
            key.setBatchId(batch.getId());
            key.setStatus("UNUSED");
            key.setExpireAt(batch.getEndAt());
            key.setCreatedAt(now);
            cardKeyMapper.insert(key);
        }
        System.out.println("[DemoDataInitializer] 已补种卡密演示批次: " + batchNo + " (" + quantity + " 个码)");
    }

    /**
     * 商品竞争力字段（标重 / 允许偏差 / 份量标签 / 质检报告）。镜像那批 D2/D3/D6 优化给
     * 12 件商品播了标重、4 件播了质检报告，Java 侧一直没补：主库这三列全 NULL，
     * 「缺重申诉」「一人份 / 家庭装」「质检报告」三个入口在自己的主后端上是空的，
     * 绿色账本的减碳也只能按 500g/件兜底（算出 1.000kg，与镜像按 1440g 标重算出的 2.880kg 对不上）。
     * 按名字匹配（目录重灌后 id 会漂），且只填 NULL——商家自己改过的值不覆盖。
     */
    private void initProductSpecs() {
        try {
            int filled = 0;
            filled += fillSpec("苹果", 5000, "0.05", "FAMILY", null, null);
            filled += fillSpec("草莓", 500, "0.08", "SMALL",
                    "2026-10 批次农残检测报告（丹东 99 草莓）", "/products/strawberry.jpg");
            filled += fillSpec("蓝莓", 1440, "0.06", "FAMILY", null, null);
            filled += fillSpec("香梨", 5000, "0.05", "FAMILY", null, null);
            filled += fillSpec("羔羊腿", 2000, "0.05", "FAMILY", null, null);
            filled += fillSpec("土鸡蛋", 1650, "0.06", "FAMILY", null, null);
            filled += fillSpec("清远鸡", 1100, "0.08", "SMALL", null, null);
            filled += fillSpec("白虾", 2000, "0.04", "FAMILY",
                    "2026-Q4 出入境检验检疫报告（冻白虾）", "/products/shrimp.jpg");
            filled += fillSpec("虾饺", 480, "0.06", "FAMILY", null, null);
            filled += fillSpec("菠菜", 300, "0.08", "SMALL",
                    "有机产品认证与农残检测报告（菠菜）", "/products/spinach.jpg");
            filled += fillSpec("西红柿", 2000, "0.06", "FAMILY", null, null);
            filled += fillSpec("鲜牛奶", 1956, "0.03", "FAMILY",
                    "乳品蛋白质与微生物检测报告（鲜牛奶）", "/products/milk.jpg");
            if (filled > 0) {
                System.out.println("[DemoDataInitializer] 商品标重/质检报告已补齐 " + filled + " 件");
            }
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 商品竞争力字段补齐失败（不阻断启动）: " + e.getMessage());
        }
    }

    private int fillSpec(String keyword, int grams, String tolerance, String servingTag,
                         String reportName, String reportUrl) {
        Product p = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .like(Product::getName, keyword).orderByAsc(Product::getId).last("limit 1"));
        if (p == null) {
            return 0;
        }
        boolean needSpec = p.getSpecWeight() == null;
        boolean needReport = reportName != null && p.getQualityReportName() == null;
        if (!needSpec && !needReport) {
            return 0;
        }
        LambdaUpdateWrapper<Product> up = new LambdaUpdateWrapper<Product>().eq(Product::getId, p.getId());
        if (needSpec) {
            up.set(Product::getSpecWeight, grams)
                    .set(Product::getWeightTolerance, new BigDecimal(tolerance))
                    .set(Product::getServingTag, servingTag);
        }
        if (needReport) {
            up.set(Product::getQualityReportName, reportName)
                    .set(Product::getQualityReportUrl, reportUrl);
        }
        productMapper.update(null, up);
        return 1;
    }

    /**
     * 惜食盲盒演示盒。此前只有镜像侧有种子（store.js 补 2 个盒），Java 侧一块没有：
     * 主库 blind_box 0 行，而 publicList() 过滤「status=1 且 stock>0」，用 Java 后端时
     * 买家「惜食盲盒」整页「暂无在售盲盒」——毕设的自主创新点在自己的主后端上打不开。
     * 盒按 title 判存、内含明细按 (box_id, product_id) 判存；商品按名字取而不是按 id，
     * 目录重灌后 id 会重新分配（临期折扣行漂移那次同因）。
     * 盒里只放常温/生鲜品：含冷链品时，买家默认地址不在冷链覆盖区会被下单拦下，
     * 演示当场变成「能看不能买」。
     */
    private void initBlindBoxes() {
        try {
            int seeded = 0;
            seeded += blindBox("临期蔬菜惜食盒", "当日分拣的临期蔬菜蛋品组合（随机 2 样），卖完即止",
                    new String[]{"菠菜", "土鸡蛋"}, 10);
            seeded += blindBox("鲜果惜食盒", "颜值稍逊但风味不打折的临期水果组合（随机 2 样）",
                    new String[]{"草莓", "蓝莓"}, 6);
            if (seeded > 0) {
                System.out.println("[DemoDataInitializer] 惜食盲盒已补种 " + seeded + " 个");
            }
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 惜食盲盒补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    /** @return 1 表示这次补了一个盒；0 表示已有，或凑不出两样同店可卖商品 */
    private int blindBox(String title, String description, String[] keywords, int stock) {
        if (blindBoxMapper.selectCount(new LambdaQueryWrapper<BlindBox>()
                .eq(BlindBox::getTitle, title)) > 0) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        List<Product> picked = new ArrayList<>();
        Long merchantId = null;
        for (String keyword : keywords) {
            Product p = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                    .eq(Product::getStatus, 1)
                    .like(Product::getName, keyword)
                    .orderByAsc(Product::getId)
                    .last("limit 1"));
            if (p == null || p.getPrice() == null || p.getStock() == null || p.getStock() < 1) {
                continue;
            }
            // 预售中的商品走普通下单链路会被拦，放进盲盒就是「能建不能买」（与 create() 同一道校验）
            if (presaleActivityMapper.selectCount(new LambdaQueryWrapper<PresaleActivity>()
                    .eq(PresaleActivity::getProductId, p.getId())
                    .eq(PresaleActivity::getStatus, 1)
                    .le(PresaleActivity::getStartTime, now)
                    .ge(PresaleActivity::getEndTime, now)) > 0) {
                continue;
            }
            // 商家侧列表按 merchant_id 过滤，跨店组盒会让商家自己看不见这个盒
            if (merchantId != null && !merchantId.equals(p.getMerchantId())) {
                continue;
            }
            merchantId = p.getMerchantId();
            picked.add(p);
        }
        if (picked.size() < 2 || merchantId == null) {
            return 0;
        }
        BigDecimal original = picked.stream().map(Product::getPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, java.math.RoundingMode.HALF_UP);
        // 盒价 = 内含原价合计的 65 折，向下取整保证严格低于原价合计（create() 里也是这条硬规则）
        BigDecimal price = original.multiply(new BigDecimal("0.65"))
                .setScale(2, java.math.RoundingMode.DOWN);
        if (price.compareTo(BigDecimal.ZERO) <= 0) {
            return 0;
        }
        BlindBox box = newDemoBox(merchantId, title, description, price, original, stock,
                picked.get(0).getMainImage(), now.minusDays(3));
        blindBoxMapper.insert(box);
        for (Product p : picked) {
            blindBoxItemMapper.insert(newDemoBoxItem(box.getId(), p));
        }
        return 1;
    }

    private BlindBox newDemoBox(Long merchantId, String title, String description, BigDecimal price,
                                BigDecimal originalTotal, int stock, String coverImage, LocalDateTime createdAt) {
        BlindBox box = new BlindBox();
        box.setMerchantId(merchantId);
        box.setTitle(title);
        box.setDescription(description);
        box.setPrice(price);
        box.setOriginalTotal(originalTotal);
        box.setStock(stock);
        box.setCoverImage(coverImage);
        box.setStatus(1);
        box.setCreatedAt(createdAt);
        box.setUpdatedAt(createdAt);
        return box;
    }

    /** 内含商品记下单时的名称与售价快照（同 order_item 口径），件数固定 1 */
    private BlindBoxItem newDemoBoxItem(Long boxId, Product p) {
        BlindBoxItem item = new BlindBoxItem();
        item.setBoxId(boxId);
        item.setProductId(p.getId());
        item.setProductName(p.getName());
        item.setPrice(p.getPrice());
        item.setQuantity(1);
        return item;
    }

    /**
     * 绿色账本演示行。两侧都只在「支付时成交价命中生效中的临期折扣」时当场记账，
     * 冷启库里因此一条也没有，个人中心「绿色账本」整页空。这里按 GreenService 的同一口径
     * 补一笔真实成交：自建一笔只买那件折扣商品的已支付单（成交价取 discount_price 而非原价），
     * 减碳与绿积分用它的常量算，并把积分流水与账号积分一起落——
     * 只补账本行会让「惜食减碳 10 分」在积分明细里查无此事，正是评价无主行那一类矛盾。
     * 库里没有生效中的折扣时直接跳过：没有依据的减碳数字就是造数。
     */
    private void initGreenLedger() {
        try {
            User demo = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, "user").last("limit 1"));
            LocalDateTime now = LocalDateTime.now();
            DiscountReminder dr = discountReminderMapper.selectOne(new LambdaQueryWrapper<DiscountReminder>()
                    .eq(DiscountReminder::getStatus, 1)
                    .le(DiscountReminder::getStartTime, now)
                    .ge(DiscountReminder::getEndTime, now)
                    .orderByAsc(DiscountReminder::getId)
                    .last("limit 1"));
            if (demo == null || dr == null || dr.getProductId() == null || dr.getDiscountPrice() == null) {
                return;
            }
            Product p = productMapper.selectById(dr.getProductId());
            if (p == null || !Integer.valueOf(1).equals(p.getStatus())) {
                return;
            }
            if (greenLedgerMapper.selectCount(new LambdaQueryWrapper<GreenLedger>()
                    .eq(GreenLedger::getOrderNo, DEMO_GREEN_ORDER_NO)) > 0) {
                return;
            }
            Order anchor = ensureGreenAnchorOrder(demo, p, dr);
            if (anchor == null) {
                return;
            }
            // 以下三个常量与 GreenService.awardForOrder 一致：无标重 500g/件、2.5 kgCO₂e/kg、5 分/件
            BigDecimal unitKg = p.getSpecWeight() != null && p.getSpecWeight() > 0
                    ? BigDecimal.valueOf(p.getSpecWeight())
                        .divide(BigDecimal.valueOf(1000), 3, java.math.RoundingMode.HALF_UP)
                    : new BigDecimal("0.500");
            BigDecimal weight = unitKg.multiply(BigDecimal.valueOf(GREEN_SEED_QTY))
                    .setScale(3, java.math.RoundingMode.HALF_UP);
            BigDecimal co2 = weight.multiply(new BigDecimal("2.5"))
                    .setScale(3, java.math.RoundingMode.HALF_UP);
            int points = GREEN_SEED_QTY * 5;
            greenLedgerMapper.insert(newGreenRow(demo.getId(), anchor, p.getMerchantId(),
                    weight, co2, points, anchor.getPayTime()));
            awardPoints(demo.getId(), "GREEN:" + DEMO_GREEN_ORDER_NO,
                    "惜食减碳奖励（" + GREEN_SEED_QTY + " 件临期好物）", points, null);
            System.out.println("[DemoDataInitializer] 绿色账本已补种: " + DEMO_GREEN_ORDER_NO
                    + "（" + p.getName() + " × " + GREEN_SEED_QTY + "，减碳 " + co2 + " kgCO₂e，"
                    + points + " 绿积分）");
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 绿色账本补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    /** 锚单已存在就复用（SQL 第 17 节播过同一单号），不改动它的状态与金额 */
    private Order ensureGreenAnchorOrder(User demo, Product p, DiscountReminder dr) {
        Order exist = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, DEMO_GREEN_ORDER_NO).last("limit 1"));
        if (exist != null) {
            return exist;
        }
        Address addr = addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                .eq(Address::getUserId, demo.getId())
                .orderByDesc(Address::getIsDefault)
                .orderByAsc(Address::getId)
                .last("limit 1"));
        if (addr == null) {
            return null;
        }
        LocalDateTime paidAt = LocalDateTime.now().minusDays(1);
        BigDecimal goods = dr.getDiscountPrice().multiply(BigDecimal.valueOf(GREEN_SEED_QTY))
                .setScale(2, java.math.RoundingMode.HALF_UP);
        BigDecimal freight = new BigDecimal("6.00");
        Order anchor = newGreenOrder(demo, addr, p, goods, freight, paidAt);
        orderMapper.insert(anchor);
        orderItemMapper.insert(newGreenItem(anchor.getId(), p, dr.getDiscountPrice(), paidAt));
        paymentMapper.insert(newGreenPayment(anchor, demo.getId(), paidAt));
        trace(anchor.getId(), "PAID", "订单支付成功，等待商家备货", paidAt);
        System.out.println("[DemoDataInitializer] 绿色账本锚单已补种: " + DEMO_GREEN_ORDER_NO);
        return anchor;
    }

    private Order newGreenOrder(User demo, Address addr, Product p, BigDecimal goods,
                                BigDecimal freight, LocalDateTime paidAt) {
        Order anchor = new Order();
        anchor.setOrderNo(DEMO_GREEN_ORDER_NO);
        anchor.setUserId(demo.getId());
        anchor.setMerchantId(p.getMerchantId());
        anchor.setAddressId(addr.getId());
        anchor.setTotalAmount(goods);
        anchor.setFreightAmount(freight);
        anchor.setPayAmount(goods.add(freight));
        anchor.setStatus("PAID");
        anchor.setOrderType("NORMAL");
        anchor.setDeliveryType("NORMAL");
        anchor.setDeliveryMode("STANDARD");
        anchor.setReceiverName(addr.getReceiver());
        anchor.setReceiverPhone(addr.getPhone());
        anchor.setReceiverAddress(addr.getProvince() + addr.getCity() + addr.getDistrict() + addr.getDetail());
        anchor.setRemark("临期折扣成交 · 绿色账本锚单");
        anchor.setPayTime(paidAt);
        anchor.setCreatedAt(paidAt);
        anchor.setUpdatedAt(paidAt);
        return anchor;
    }

    /** 成交价必须是折扣价：账本口径按「成交价 == 生效折扣价」认临期成交，写原价这条账就不成立 */
    private OrderItem newGreenItem(Long orderId, Product p, BigDecimal dealPrice, LocalDateTime paidAt) {
        OrderItem item = new OrderItem();
        item.setOrderId(orderId);
        item.setProductId(p.getId());
        item.setProductName(p.getName());
        item.setProductImage(p.getMainImage());
        item.setPrice(dealPrice);
        item.setQuantity(GREEN_SEED_QTY);
        item.setFreshnessLevel(p.getFreshnessLevel());
        item.setCreatedAt(paidAt);
        return item;
    }

    private Payment newGreenPayment(Order anchor, Long userId, LocalDateTime paidAt) {
        Payment payment = new Payment();
        payment.setPayNo("PDEMO0004GREEN");
        payment.setOrderId(anchor.getId());
        payment.setUserId(userId);
        payment.setChannel("ALIPAY");
        payment.setAmount(anchor.getPayAmount());
        payment.setStatus("SUCCESS");
        payment.setMock(1);
        payment.setTransactionId("MOCKDEMO0004GREENTX");
        payment.setCodeUrl("mockpay://pay/PDEMO0004GREEN");
        payment.setCreatedAt(paidAt);
        payment.setPaidAt(paidAt);
        return payment;
    }

    private GreenLedger newGreenRow(Long userId, Order anchor, Long merchantId, BigDecimal weight,
                                    BigDecimal co2, int points, LocalDateTime at) {
        GreenLedger g = new GreenLedger();
        g.setUserId(userId);
        g.setOrderId(anchor.getId());
        g.setOrderNo(anchor.getOrderNo());
        g.setMerchantId(merchantId);
        g.setItemsCount(GREEN_SEED_QTY);
        g.setWeightKg(weight);
        g.setCo2Kg(co2);
        g.setPoints(points);
        g.setCreatedAt(at);
        return g;
    }

    /**
     * 邀请有礼演示关系：GET /api/invite/my 数的是「我邀请了几个人」，冷启库 0 行 →
     * 个人中心只显示 0 人 0 分，这个拉新闭环在本地演示时看不出效果。
     * rewarded=1（奖励已发）只在被邀请人确实有已支付订单时才给——否则页面那句
     * 「好友已完成首单」就是假话；给了就按 InviteService 口径把双向 50 分同时写进账号积分与流水。
     * 判存用唯一键 invitee_id（一人只能被邀请一次），重复启动零增长。
     * 候选里跳过 qa_/e2e_/rt 前缀，那是测试套件的一次性账号，不该出现在演示账上。
     */
    private void initInviteRecords() {
        try {
            User inviter = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, "user").last("limit 1"));
            if (inviter == null) {
                return;
            }
            String code = com.fresh.service.InviteService.codeOf(inviter.getId());
            List<User> candidates = userMapper.selectList(new LambdaQueryWrapper<User>()
                    .eq(User::getRole, "USER")
                    .ne(User::getId, inviter.getId())
                    .orderByAsc(User::getId)
                    .last("limit 20"));
            int seeded = 0;
            for (User invitee : candidates) {
                if (seeded >= 2) {
                    break;
                }
                String name = invitee.getUsername() == null ? "" : invitee.getUsername();
                if (name.startsWith("qa_") || name.startsWith("e2e_") || name.startsWith("rt")) {
                    continue;
                }
                if (inviteRecordMapper.selectCount(new LambdaQueryWrapper<InviteRecord>()
                        .eq(InviteRecord::getInviteeId, invitee.getId())) > 0) {
                    continue;
                }
                // 这里用列名而不是 lambda：MP 的 lambda→列名解析依赖 TableInfo 注册表，
                // 纯单测里没有 MyBatis 上下文，`in(Order::getStatus, …)` 会在造 wrapper 时抛
                // 「can not find lambda cache for this entity」，把这块种子整段吞进 catch。
                Long paidOrders = orderMapper.selectCount(new com.baomidou.mybatisplus.core.conditions
                        .query.QueryWrapper<Order>()
                        .eq("user_id", invitee.getId())
                        .in("status", "PAID", "SHIPPED", "COMPLETED"));
                boolean rewarded = paidOrders != null && paidOrders > 0;
                LocalDateTime at = LocalDateTime.now().minusDays(seeded == 0 ? 7 : 2);
                inviteRecordMapper.insert(newInviteRow(inviter.getId(), invitee.getId(), code, rewarded, at));
                if (rewarded) {
                    awardPoints(inviter.getId(), "INVITE:" + invitee.getId(), "邀请新用户奖励", 50,
                            at.plusDays(365));
                    awardPoints(invitee.getId(), "INVITED:" + invitee.getId(), "接受邀请新人奖励", 50,
                            at.plusDays(365));
                }
                seeded++;
            }
            if (seeded > 0) {
                System.out.println("[DemoDataInitializer] 邀请关系已补种 " + seeded + " 条（邀请码 " + code + "）");
            }
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 邀请关系补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    private InviteRecord newInviteRow(Long inviterId, Long inviteeId, String code, boolean rewarded,
                                      LocalDateTime at) {
        InviteRecord record = new InviteRecord();
        record.setInviterId(inviterId);
        record.setInviteeId(inviteeId);
        record.setCode(code);
        record.setRewarded(rewarded ? 1 : 0);
        record.setCreatedAt(at);
        return record;
    }

    /**
     * 加积分与写流水必须一起做：只写流水，个人中心余额不变、明细多一条对不上的记录；
     * 只加积分，明细里查无此事。bizNo 判存，重复启动既不加第二遍分也不插第二行。
     */
    private void awardPoints(Long userId, String bizNo, String remark, int points, LocalDateTime expireAt) {
        if (pointsLedgerMapper.selectCount(new LambdaQueryWrapper<PointsLedger>()
                .eq(PointsLedger::getBizNo, bizNo)) > 0) {
            return;
        }
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, userId)
                .setSql("points = COALESCE(points,0) + " + points));
        User after = userMapper.selectById(userId);
        pointsLedgerMapper.insert(newPointsRow(userId, bizNo, remark, points,
                after == null || after.getPoints() == null ? 0 : (int) (long) after.getPoints(), expireAt));
    }

    private PointsLedger newPointsRow(Long userId, String bizNo, String remark, int points,
                                      int balance, LocalDateTime expireAt) {
        PointsLedger ledger = new PointsLedger();
        ledger.setUserId(userId);
        ledger.setChangeType("EARN");
        ledger.setPoints(points);
        ledger.setBalance(balance);
        ledger.setBizNo(bizNo);
        ledger.setRemark(remark);
        ledger.setExpired(0);
        ledger.setExpireAt(expireAt);
        return ledger;
    }

    /**
     * 订单级冷链温度轨迹。temperature_record 里绝大多数是「未绑定订单的巡检采样」，
     * 演示在途单与已签收单都没有订单级温度点，于是订单详情「冷链温控追溯」和商家冷链监控的
     * 在途曲线是空的。给这两单各补一条序列，温度一律落在 0-4℃ 合规区间——
     * 造超温会同时触发 SLA 告警与冷链拦截口径，两个页面立刻互相矛盾。
     * 判存：该单已有订单级温度记录就整单跳过；常温单没有温控可追溯，不硬造。
     */
    private void initOrderTemperatureTraces() {
        try {
            int added = 0;
            added += orderTemperature("FDEMO0001SHIP", 6, 20);
            added += orderTemperature("FDEMO0007REVK", 4, 30);
            if (added > 0) {
                System.out.println("[DemoDataInitializer] 订单级冷链温度点已补种 " + added + " 个");
            }
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 订单温控补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    /** @return 本次插入的温度点数 */
    private int orderTemperature(String orderNo, int points, int stepMinutes) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("limit 1"));
        if (order == null) {
            return 0;
        }
        if (tempRecordMapper.selectCount(new LambdaQueryWrapper<TemperatureRecord>()
                .eq(TemperatureRecord::getOrderId, order.getId())) > 0) {
            return 0;
        }
        Product cold = traceProductOf(order);
        if (cold == null) {
            return 0;
        }
        LocalDateTime end = order.getReceiveTime() != null ? order.getReceiveTime() : LocalDateTime.now();
        for (int i = points; i >= 1; i--) {
            LocalDateTime at = end.minusMinutes((long) stepMinutes * i);
            TemperatureRecord t = new TemperatureRecord();
            t.setProductId(cold.getId());
            t.setMerchantId(order.getMerchantId());
            t.setOrderId(order.getId());
            t.setZone("COLD");
            t.setTemp(new BigDecimal("3.0").add(new BigDecimal("0.4").multiply(BigDecimal.valueOf(i % 3))));
            t.setSource("IOT");
            t.setStatus("NORMAL");
            t.setRecordedAt(at);
            t.setCreatedAt(at);
            tempRecordMapper.insert(t);
        }
        return points;
    }

    /**
     * 温控点挂在车上、按该单的装载商品落库：优先取冷链必需品，退而取该单第一件商品。
     * 冷链单里装的全是常温品（现有演示单 FDEMO0001SHIP 就是这样）时也必须出曲线——
     * 「冷链配送单点进去没有温控记录」比「常温品走冷链车」穿帮得多。
     */
    private Product traceProductOf(Order order) {
        Product first = null;
        for (OrderItem item : orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                .eq(OrderItem::getOrderId, order.getId()).orderByAsc(OrderItem::getId))) {
            Product p = productMapper.selectById(item.getProductId());
            if (p == null) {
                continue;
            }
            if (first == null) {
                first = p;
            }
            if (Integer.valueOf(1).equals(p.getColdChainRequired())) {
                return p;
            }
        }
        return first;
    }

    /**
     * 卡密核销演示。卡密表里 40 个码全是 UNUSED，「我的卡密 / 兑换记录」页因此空着。
     * 核销一张积分卡给演示账号，按 CardKeyService 的 POINTS 分支同口径到账（bizNo=CARDKEY:码，
     * 账号积分与流水一起落）。**故意不核销会员卡**：演示账号是银卡 95 折，VIP 码会把它升成金卡 9 折，
     * 全站价格一起变，把「银卡 95 折」的既有回归断言打穿（2026-11-02 实测踩到）。
     * 判存：演示账号已有任何核销记录就跳过。
     */
    private void initCardKeyRedeem() {
        try {
            User demo = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, "user").last("limit 1"));
            if (demo == null) {
                return;
            }
            // 用列名而不是 lambda：MP 的 lambda→列名解析依赖 TableInfo 注册表，
            // 纯单测里没有 MyBatis 上下文会抛「can not find lambda cache for this entity」，
            // 异常被 catch 吞掉后表现为「种子静默不落地」（同日邀请种子踩过同一个坑）。
            if (cardKeyMapper.selectCount(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CardKey>()
                    .eq("user_id", demo.getId())) > 0) {
                return;
            }
            CardKeyBatch batch = cardKeyBatchMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CardKeyBatch>()
                            .eq("batch_no", "CARD-DEMO-PTS500").last("limit 1"));
            LocalDateTime now = LocalDateTime.now();
            if (batch == null || batch.getStatus() == null || batch.getStatus() != 1) {
                return;
            }
            CardKey key = cardKeyMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<CardKey>()
                            .eq("batch_id", batch.getId())
                            .eq("status", "UNUSED")
                            .gt("expire_at", now)
                            .orderByAsc("id")
                            .last("limit 1"));
            if (key == null) {
                return;
            }
            int rows = cardKeyMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<CardKey>()
                            .eq("id", key.getId())
                            .eq("status", "UNUSED")
                            .set("status", "USED")
                            .set("user_id", demo.getId())
                            .set("redeemed_at", now.minusDays(2))
                            .set("redeem_ip", "127.0.0.1"));
            if (rows == 0) {
                return;
            }
            // 列名而不是 lambda：MP 的 `set(SFunction, v)` 会当场解析列名（eq/gt 是延迟解析），
            // 纯单测没有 TableInfo 注册表时会抛「can not find lambda cache」，异常被 catch 吞掉
            // 后表现为「种子静默不落地」——与邀请种子踩的是同一个坑。
            // 选积分卡而不是会员卡：演示账号是银卡（95 折），核销 VIP 码会把它升成金卡（9 折），
            // 全站价格与个人中心会员卡一起变，把「银卡 95 折」的既有回归断言打穿。
            // 到账口径抄 CardKeyService 的 POINTS 分支：bizNo=CARDKEY:<码>，流水与余额同落。
            int points = batch.getPoints() == null ? 0 : batch.getPoints();
            awardPoints(demo.getId(), "CARDKEY:" + key.getCode(), "卡密兑换到账", points,
                    LocalDateTime.now().plusDays(365));
            System.out.println("[DemoDataInitializer] 卡密核销演示已补种: " + key.getCode()
                    + "（演示账号兑换 " + points + " 积分）");
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 卡密核销演示补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    /**
     * 一件代发演示单。order.fulfillment_mode 只有 STANDARD / RIDER，商家端「供应商直发」页因此空着。
     * 补一笔只由供应商发货的已支付单 + 对应直发采购单：页面靠「采购单备注里带订单号」把两者关联，
     * 所以备注必须写单号；供应商信息沿用已有采购单，避免凭空造一个不存在的供应商。
     * 判存按单号，重复启动零增长。
     */
    private void initDropshipOrder() {
        try {
            Order exist = orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                    .eq(Order::getOrderNo, DEMO_DROPSHIP_ORDER_NO).last("limit 1"));
            if (exist != null) {
                return;
            }
            User demo = userMapper.selectOne(new LambdaQueryWrapper<User>()
                    .eq(User::getUsername, "user").last("limit 1"));
            Address addr = demo == null ? null : addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                    .eq(Address::getUserId, demo.getId())
                    .orderByDesc(Address::getIsDefault)
                    .orderByAsc(Address::getId)
                    .last("limit 1"));
            Product p = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                    .eq(Product::getStatus, 1)
                    .like(Product::getName, "羔羊腿")
                    .last("limit 1"));
            PurchaseOrder donor = purchaseOrderMapper.selectOne(new LambdaQueryWrapper<PurchaseOrder>()
                    .notLike(PurchaseOrder::getSupplier, "E2E")
                    .isNotNull(PurchaseOrder::getSupplierId)
                    .orderByAsc(PurchaseOrder::getId)
                    .last("limit 1"));
            if (demo == null || addr == null || p == null || donor == null) {
                return;
            }
            LocalDateTime paidAt = LocalDateTime.now().minusHours(6);
            BigDecimal freight = BigDecimal.ZERO;
            Order order = newDropshipOrder(demo, addr, p, freight, paidAt);
            orderMapper.insert(order);
            orderItemMapper.insert(newDropshipItem(order.getId(), p, paidAt));
            paymentMapper.insert(newDropshipPayment(order, demo.getId(), paidAt));
            trace(order.getId(), "PAID", "订单支付成功，已下发供应商直发", paidAt);
            purchaseOrderMapper.insert(newDropshipPurchase(donor, order, p, paidAt));
            System.out.println("[DemoDataInitializer] 一件代发演示单已补种: " + DEMO_DROPSHIP_ORDER_NO
                    + "（供应商 " + donor.getSupplier() + "）");
        } catch (Exception e) {
            System.out.println("[DemoDataInitializer] 一件代发演示单补种失败（不阻断启动）: " + e.getMessage());
        }
    }

    private Order newDropshipOrder(User demo, Address addr, Product p, BigDecimal freight, LocalDateTime paidAt) {
        Order o = new Order();
        o.setOrderNo(DEMO_DROPSHIP_ORDER_NO);
        o.setUserId(demo.getId());
        o.setMerchantId(p.getMerchantId());
        o.setAddressId(addr.getId());
        o.setTotalAmount(p.getPrice());
        o.setFreightAmount(freight);
        o.setPayAmount(p.getPrice().add(freight));
        o.setStatus("PAID");
        o.setOrderType("NORMAL");
        o.setDeliveryType("NORMAL");
        o.setDeliveryMode("STANDARD");
        o.setFulfillmentMode("DROPSHIP");
        o.setReceiverName(addr.getReceiver());
        o.setReceiverPhone(addr.getPhone());
        o.setReceiverAddress(addr.getProvince() + addr.getCity() + addr.getDistrict() + addr.getDetail());
        o.setRemark("供应商直发 · 产地一件代发");
        o.setPayTime(paidAt);
        o.setCreatedAt(paidAt);
        o.setUpdatedAt(paidAt);
        return o;
    }

    /** 直发单固定 1 件，与直发采购单的 quantity 对齐，否则订单金额与采购量对不上 */
    private OrderItem newDropshipItem(Long orderId, Product p, LocalDateTime paidAt) {
        OrderItem item = new OrderItem();
        item.setOrderId(orderId);
        item.setProductId(p.getId());
        item.setProductName(p.getName());
        item.setProductImage(p.getMainImage());
        item.setPrice(p.getPrice());
        item.setQuantity(1);
        item.setFreshnessLevel(p.getFreshnessLevel());
        item.setCreatedAt(paidAt);
        return item;
    }

    private Payment newDropshipPayment(Order order, Long userId, LocalDateTime paidAt) {        Payment payment = new Payment();
        payment.setPayNo("PDEMO0005DROP");
        payment.setOrderId(order.getId());
        payment.setUserId(userId);
        payment.setChannel("ALIPAY");
        payment.setAmount(order.getPayAmount());
        payment.setStatus("SUCCESS");
        payment.setMock(1);
        payment.setTransactionId("MOCKDEMO0005DROPTX");
        payment.setCodeUrl("mockpay://pay/PDEMO0005DROP");
        payment.setCreatedAt(paidAt);
        payment.setPaidAt(paidAt);
        return payment;
    }

    /** 直发采购单：备注带订单号是商家端关联展示的依据；状态 PENDING = 已下发待供应商发货 */
    private PurchaseOrder newDropshipPurchase(PurchaseOrder donor, Order order, Product p, LocalDateTime at) {
        PurchaseOrder po = new PurchaseOrder();
        po.setPurchaseNo("CGDROPSHIP0001");
        po.setMerchantId(order.getMerchantId());
        po.setProductId(p.getId());
        po.setQuantity(1);
        po.setSupplierId(donor.getSupplierId());
        po.setSupplier(donor.getSupplier());
        po.setUnitPrice(p.getCostPrice() == null ? p.getPrice() : p.getCostPrice());
        po.setStatus("PENDING");
        po.setRemark("供应商直发 · 订单 " + order.getOrderNo());
        po.setCreatedAt(at);
        return po;
    }

    private void notification(Long userId, String type, String title, String content,
                              int readFlag, String bizNo, String link) {
        Notification n = new Notification();
        n.setUserId(userId);
        n.setType(type);
        n.setTitle(title);
        n.setContent(content);
        n.setReadFlag(readFlag);
        n.setBizNo(bizNo);
        n.setLink(link);
        n.setCreatedAt(LocalDateTime.now().minusHours(2));
        notificationMapper.insert(n);
    }

    /** 演示消费者地址（冷链覆盖区）+ 购物车预置商品 */
    private void initAddressAndCart() {
        // 三个演示账号都确保有一个默认地址，避免商家/管理员秒杀预售下单被
        // 「请先在个人中心添加收货地址」拦截（幂等：已有地址则跳过）
        seedAddressIfAbsent("user", "演示消费者", "13800000003",
                "四川省", "成都市", "武侯区", "天府大道北段 100 号 鲜达大厦 808 室");
        seedAddressIfAbsent("shop", "王店长", "13800000002",
                "四川省", "成都市", "双流区", "航空港南路 88 号 优选生鲜旗舰店");
        seedAddressIfAbsent("admin", "平台管理员", "13800000001",
                "四川省", "成都市", "武侯区", "天府大道北段 100 号 鲜达生鲜运营中心");

        // 购物车预置商品（仅演示消费者）
        User demoUser = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, "user"));
        if (demoUser == null) {
            return;
        }
        if (cartItemMapper.selectCount(new LambdaQueryWrapper<CartItem>()
                .eq(CartItem::getUserId, demoUser.getId())) == 0) {
            addCart(demoUser.getId(), "苹果", 2);
            addCart(demoUser.getId(), "草莓", 1);
        }
    }

    /** 给指定用户名账号补一个冷链区默认地址（该账号无任何地址时才插入） */
    private void seedAddressIfAbsent(String username, String receiver, String phone,
                                     String province, String city, String district, String detail) {
        User u = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (u == null) {
            return;
        }
        if (addressMapper.selectCount(new LambdaQueryWrapper<Address>()
                .eq(Address::getUserId, u.getId())) > 0) {
            return;
        }
        Address address = new Address();
        address.setUserId(u.getId());
        address.setReceiver(receiver);
        address.setPhone(phone);
        address.setProvince(province);
        address.setCity(city);
        address.setDistrict(district);
        address.setDetail(detail);
        address.setIsDefault(1);
        address.setInColdZone(1); // 冷链覆盖区，可下单冷链商品
        // 收货地址坐标（论文 4.4 地理围栏/骑手调度）：按区粗略映射成都坐标
        if ("双流区".equals(district)) {
            address.setLatitude(new BigDecimal("30.5789"));
            address.setLongitude(new BigDecimal("103.9476"));
        } else {
            address.setLatitude(new BigDecimal("30.6394"));
            address.setLongitude(new BigDecimal("104.0633"));
        }
        addressMapper.insert(address);
    }

    private void addCart(Long userId, String productNameKeyword, int quantity) {
        Product product = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .like(Product::getName, productNameKeyword)
                .eq(Product::getStatus, 1)
                .last("limit 1"));
        if (product == null) {
            return;
        }
        CartItem item = new CartItem();
        item.setUserId(userId);
        item.setProductId(product.getId());
        item.setQuantity(quantity);
        item.setChecked(1);
        cartItemMapper.insert(item);
    }

    /** 商家：把演示账号 shop 绑定为「优选生鲜旗舰店」（按 shop 账号自己的店铺判存，不按整表） */
    private Long initMerchant() {
        User shopUser = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, "shop"));
        Long shopUserId = shopUser != null ? shopUser.getId() : 2L;
        // 表级判存 + 「取任意一家」在有多家门店的库里会把商品挂到别家门店上（iso 库的 shop2 就是这样），
        // 改成只认 shop 账号名下那一家，没有就建。
        Merchant existing = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, shopUserId)
                .last("limit 1"));
        if (existing != null) {
            // 双端同步：演示旗舰店默认走「平台运力」主通道（与 web-preview 演示站 seed 对齐），
            // 自有骑手作为兜底；存量库若仍停留 SELF/ NULL 则补齐为 PLATFORM，保证两部署端体验一致。
            if (!"PLATFORM".equals(existing.getDeliveryChannel())) {
                existing.setDeliveryChannel("PLATFORM");
                merchantMapper.updateById(existing);
            }
            // 双端同步：旗舰店入驻时间钉在「60 天前」（对齐 mock seed 的 daysAgo(60)）。
            // 不钉的话 created_at = 建库时间（DB 默认 CURRENT_TIMESTAMP），新建演示库 7 天内
            // 会被新店扶持判定误标为「新店」，角标满屏穿帮。
            java.time.LocalDateTime anchor = java.time.LocalDateTime.now().minusDays(60);
            if (existing.getCreatedAt() == null || existing.getCreatedAt().isAfter(anchor.plusDays(53))) {
                existing.setCreatedAt(anchor);
                merchantMapper.updateById(existing);
            }
            return existing.getId();
        }
        Merchant merchant = new Merchant();
        merchant.setUserId(shopUserId);
        merchant.setShopName("优选生鲜旗舰店");
        merchant.setLogo("🏪");
        merchant.setDescription("产地直供，全程冷链，当日采当日发。");
        merchant.setContactName("王店长");
        merchant.setContactPhone("13800000002");
        merchant.setAddress("四川省成都市双流区航空港南路 88 号");
        merchant.setColdChainCertified(1);
        merchant.setAuditStatus("APPROVED");
        // 门店坐标 + 配送半径（论文 4.4 地理围栏/骑手调度）
        merchant.setLatitude(new BigDecimal("30.5789"));
        merchant.setLongitude(new BigDecimal("103.9476"));
        merchant.setDeliveryRadiusKm(new BigDecimal("30.00"));
        // 双端同步：与 mock 演示站一致，旗舰店默认平台运力（PLATFORM）+ 自有骑手兜底
        merchant.setDeliveryChannel("PLATFORM");
        // 入驻时间钉 60 天前：新建库不因 created_at=今天 被新店扶持判定误标（对齐 mock daysAgo(60)）
        merchant.setCreatedAt(java.time.LocalDateTime.now().minusDays(60));
        merchantMapper.insert(merchant);
        return merchant.getId();
    }

    /**
     * 冷启动扶持演示店（shop2「山语鲜果新店」）：
     * 入驻时间每次启动刷新为「昨天」，保证新店加权/角标在任意长的演示周期内始终可见；
     * 挂 2 个商品进推荐池，配合 @ScheduledLocked 体系外的推荐打分（新店 +25 分）做端到端演示。
     */
    private void initNewbieStore(Map<String, Long> cat) {
        User shop2User = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, "shop2"));
        if (shop2User == null) {
            // 自愈：存量演示库没有 shop2 账号（DataInitializer 只在空库时建号），这里补建，
            // 与 DataInitializer 的演示账号口径一致（手机号唯一；口令取 SEED_DEFAULT_PASSWORD，
            // 未配置时随机生成并仅首启打印，本地演示脚本默认设为 123456）
            User u = new User();
            u.setUsername("shop2");
            u.setPassword(bCryptPasswordEncoder.encode(seedRawPassword("shop2")));
            u.setNickname("山语鲜果新店");
            u.setPhone("13800000004");
            u.setEmail("shop2@fresh.local");
            u.setRole("MERCHANT");
            u.setStatus(1);
            userMapper.insert(u);
            shop2User = u;
            System.out.println("[DemoDataInitializer] 已补建冷启动演示商家账号 shop2（存量库自愈）");
        }
        Merchant existing = merchantMapper.selectOne(new LambdaQueryWrapper<Merchant>()
                .eq(Merchant::getUserId, shop2User.getId())
                .last("limit 1"));
        Long storeId;
        if (existing != null) {
            storeId = existing.getId();
        } else {
            Merchant m = new Merchant();
            m.setUserId(shop2User.getId());
            m.setShopName("山语鲜果新店");
            m.setLogo("🌱");
            m.setDescription("新入驻鲜达 · 产地直采当季鲜果，新店开业全场尝鲜价。");
            m.setContactName("李店长");
            m.setContactPhone("13800000004");
            m.setAddress("四川省成都市锦江区晨辉北路 26 号");
            m.setColdChainCertified(1);
            m.setAuditStatus("APPROVED");
            m.setLatitude(new BigDecimal("30.6150"));
            m.setLongitude(new BigDecimal("104.0830"));
            m.setDeliveryRadiusKm(new BigDecimal("30.00"));
            m.setDeliveryChannel("PLATFORM");
            m.setCreatedAt(java.time.LocalDateTime.now().minusDays(1));
            merchantMapper.insert(m);
            storeId = m.getId();
            System.out.println("[DemoDataInitializer] 已创建冷启动扶持演示店：山语鲜果新店（shop2）");
        }
        // 新鲜度保鲜：无论新建还是存量，把入驻时间刷回「昨天」，演示效果不随库龄衰减
        if (existing == null || existing.getCreatedAt() == null
                || existing.getCreatedAt().isBefore(java.time.LocalDateTime.now().minusDays(7))) {
            Merchant fresh = existing != null ? existing : merchantMapper.selectById(storeId);
            fresh.setCreatedAt(java.time.LocalDateTime.now().minusDays(1));
            merchantMapper.updateById(fresh);
        }
        LocalDate today = LocalDate.now();
        insert(storeId, cat.get("浆果类"), "智利车厘子 JJ 级 2kg 新店尝鲜",
                "新店开业 · 空运直达 · 甜度 20+", "/products/cherry.jpg", "139.00", "179.00",
                50, "箱", "智利圣地亚哥", 14, today.minusDays(2), today.plusDays(12),
                "COLD", 1, 60, "新店开业尝鲜价，冷链配送，坏果包赔。");
        // 自愈：早期种子把新店商品图错配成旧店同款图（车厘子=草莓图、富士=旧苹果图），修正存量库
        fixLegacyImage("智利车厘子 JJ 级 2kg 新店尝鲜", "/products/strawberry.jpg", "/products/cherry.jpg");
        fixLegacyImage("山西运城富士苹果 3kg 新店特惠", "/products/apple.jpg", "/products/apple-fuji.jpg");
        insert(storeId, cat.get("苹果梨"), "山西运城富士苹果 3kg 新店特惠",
                "新店开业 · 脆甜多汁 · 产地直发", "/products/apple-fuji.jpg", "25.90", "35.90",
                120, "箱", "山西运城", 30, today.minusDays(3), today.plusDays(27),
                "FRESH", 0, 45, "新店开业特惠，单果 75mm+，现摘现发。");
    }

    /** 新店商品图错配自愈：商品存在且主图仍是错配的旧图 → 改为正确新图 */
    private void fixLegacyImage(String name, String legacyImage, String correctImage) {
        Product p = productMapper.selectOne(new LambdaQueryWrapper<Product>().eq(Product::getName, name));
        if (p != null && legacyImage.equals(p.getMainImage())) {
            p.setMainImage(correctImage);
            p.setImages(correctImage);
            productMapper.updateById(p);
            System.out.println("[DemoDataInitializer] 已修正商品图错配（" + name + "）");
        }
    }

    /**
     * 分类结构自愈（论文 3.x 商品分类主数据）：修正演示库历史数据中的子类建模缺陷。
     * 1) 旧库「苹果香蕉」语义过窄且混入了梨与榴莲 → 更名为「苹果梨」（苹果+梨同属仁果类，分类正确）。
     * 2) 补建「热带水果」「鱼类」二级分类，使 时令水果 / 海鲜水产 的子类覆盖与 肉禽蛋品 一致。
     * 3) 将误置于「苹果香蕉/苹果梨」下的榴莲类商品迁移到「热带水果」。
     * 幂等：基于分类名判定，重复执行不会产生脏数据；全新库（已是新结构）执行后无任何改动。
     */
    private void healCategoryStructure() {
        try {
            // 1) 更名 苹果香蕉 → 苹果梨
            Category appleBanana = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                    .eq(Category::getName, "苹果香蕉").last("limit 1"));
            if (appleBanana != null) {
                appleBanana.setName("苹果梨");
                appleBanana.setIcon("🍐");
                categoryMapper.updateById(appleBanana);
                System.out.println("[DemoDataInitializer] 分类自愈：苹果香蕉 → 苹果梨");
            }
            // 2) 补建 热带水果 / 鱼类（若不存在）
            Category fruitParent = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                    .eq(Category::getName, "时令水果").last("limit 1"));
            Category seafoodParent = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                    .eq(Category::getName, "海鲜水产").last("limit 1"));
            if (fruitParent != null) {
                ensureChildCategory("热带水果", "🥭", fruitParent.getId());
            }
            if (seafoodParent != null) {
                ensureChildCategory("鱼类", "🐟", seafoodParent.getId());
            }
            // 2.5) 补建 禽类 / 禽蛋（肉禽蛋品下，与 mock seed 对齐）
            Category meatParent = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                    .eq(Category::getName, "肉禽蛋品").last("limit 1"));
            if (meatParent != null) {
                ensureChildCategory("禽类", "🐔", meatParent.getId());
                ensureChildCategory("禽蛋", "🥚", meatParent.getId());
                // 迁移商品：清远鸡→禽类、鸡蛋→禽蛋（老库直接挂父类的商品归位）
                Category poultry = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                        .eq(Category::getName, "禽类").last("limit 1"));
                Category eggs = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                        .eq(Category::getName, "禽蛋").last("limit 1"));
                if (poultry != null) {
                    List<Product> chickens = productMapper.selectList(new LambdaQueryWrapper<Product>()
                            .like(Product::getName, "清远鸡").ne(Product::getCategoryId, poultry.getId()));
                    for (Product p : chickens) {
                        p.setCategoryId(poultry.getId());
                        productMapper.updateById(p);
                    }
                    if (!chickens.isEmpty()) {
                        System.out.println("[DemoDataInitializer] 分类自愈：迁移 " + chickens.size()
                                + " 个清远鸡类商品到 禽类");
                    }
                }
                if (eggs != null) {
                    List<Product> eggProducts = productMapper.selectList(new LambdaQueryWrapper<Product>()
                            .like(Product::getName, "鸡蛋").ne(Product::getCategoryId, eggs.getId()));
                    for (Product p : eggProducts) {
                        p.setCategoryId(eggs.getId());
                        productMapper.updateById(p);
                    }
                    if (!eggProducts.isEmpty()) {
                        System.out.println("[DemoDataInitializer] 分类自愈：迁移 " + eggProducts.size()
                                + " 个鸡蛋类商品到 禽蛋");
                    }
                }
            }
            // 3) 迁移榴莲类商品 → 热带水果
            Category tropical = categoryMapper.selectOne(new LambdaQueryWrapper<Category>()
                    .eq(Category::getName, "热带水果").last("limit 1"));
            if (tropical != null) {
                List<Product> durians = productMapper.selectList(new LambdaQueryWrapper<Product>()
                        .like(Product::getName, "榴莲").ne(Product::getCategoryId, tropical.getId()));
                for (Product p : durians) {
                    p.setCategoryId(tropical.getId());
                    productMapper.updateById(p);
                }
                if (!durians.isEmpty()) {
                    System.out.println("[DemoDataInitializer] 分类自愈：迁移 " + durians.size()
                            + " 个榴莲类商品到 热带水果");
                }
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class)
                    .warn("分类结构自愈失败（不影响启动）", e);
        }
    }

    /** 确保某父类下存在指定名称的二级分类（不存在才插入，幂等） */
    private void ensureChildCategory(String name, String icon, Long parentId) {
        Long cnt = categoryMapper.selectCount(
                new LambdaQueryWrapper<Category>().eq(Category::getName, name));
        if (cnt != null && cnt > 0) {
            return;
        }
        Category c = new Category();
        c.setName(name);
        c.setIcon(icon);
        c.setParentId(parentId);
        c.setSort(99);
        categoryMapper.insert(c);
        System.out.println("[DemoDataInitializer] 分类自愈：补建二级分类 " + name);
    }

    /** 分类：6 个一级 + 8 个二级（按分类名逐行判存，缺哪个补哪个） */
    private Map<String, Long> initCategories() {
        Map<String, Long> ids = new HashMap<>();
        categoryMapper.selectList(null).forEach(c -> ids.put(c.getName(), c.getId()));
        String[][] parents = {
                {"时令水果", "🍎"}, {"肉禽蛋品", "🥩"}, {"海鲜水产", "🦐"},
                {"冷冻面点", "🥟"}, {"蔬菜豆制品", "🥬"}, {"乳品烘焙", "🥛"}
        };
        int sort = ids.size() + 1;
        for (String[] p : parents) {
            if (ids.containsKey(p[0])) {
                continue;
            }
            Category c = new Category();
            c.setName(p[0]);
            c.setIcon(p[1]);
            c.setParentId(0L);
            c.setSort(sort++);
            categoryMapper.insert(c);
            ids.put(p[0], c.getId());
        }
        String[][] children = {
                {"苹果梨", "🍐", "时令水果"},
                {"浆果类", "🫐", "时令水果"},
                {"热带水果", "🥭", "时令水果"},
                {"牛排羊肉", "🥩", "肉禽蛋品"},
                {"禽类", "🐔", "肉禽蛋品"},
                {"禽蛋", "🥚", "肉禽蛋品"},
                {"虾蟹贝类", "🦐", "海鲜水产"},
                {"鱼类", "🐟", "海鲜水产"}
        };
        for (String[] ch : children) {
            if (ids.containsKey(ch[0])) {
                continue;
            }
            Category c = new Category();
            c.setName(ch[0]);
            c.setIcon(ch[1]);
            c.setParentId(ids.get(ch[2]));
            c.setSort(sort++);
            categoryMapper.insert(c);
            ids.put(ch[0], c.getId());
        }
        return ids;
    }

    /** 商品：14 个，覆盖 FRESH/COLD/FROZEN 三级新鲜度与冷链/非冷链 */
    private void initProducts(Long merchantId, Map<String, Long> cat) {
        migrateLegacyEmojiImages();
        // 判存在 insert() 里按商品名逐行做，不在这里整表短路：表级守卫下，目录被删掉一部分的库
        // 永远补不回来（实测演示库 14 件被一次夹具清理波及到只剩 3 件，重启也不会补齐）。
        LocalDate today = LocalDate.now();
        insert(merchantId, cat.get("苹果梨"), "山东烟台红富士苹果 5kg 礼盒装",
                "脆甜多汁 · 霜降后采摘 · 果园直发", "/products/apple.jpg", "39.90", "59.90",
                200, "箱", "山东烟台", 30, today.minusDays(3), today.plusDays(27),
                "FRESH", 0, 1520, "果径 80mm+，泡沫网格包装，坏果包赔。");
        insert(merchantId, cat.get("热带水果"), "泰国金枕榴莲 1个（约3-4斤）",
                "干苞黄肉 · 奶香浓郁 · 顺丰包邮", "/products/durian.jpg", "89.90", "109.90",
                56, "个", "泰国东部", 7, today.minusDays(1), today.plusDays(6),
                "FRESH", 0, 320, "生熟可控，到货偏生可常温放置 1-2 天。");
        insert(merchantId, cat.get("浆果类"), "丹东 99 草莓 2盒装",
                "空中草莓 · 甜度 12+ · 当日采当日发", "/products/strawberry.jpg", "69.90", "99.90",
                80, "组", "辽宁丹东", 5, today.minusDays(1), today.plusDays(4),
                "FRESH", 1, 890, "冷链配送，收到后请冷藏并尽快食用。");
        insert(merchantId, cat.get("浆果类"), "云南蓝莓 12盒（中大果）",
                "高原蓝莓 · 果粉厚 · 脆甜", "/products/blueberry.jpg", "79.90", "99.90",
                40, "组", "云南澄江", 5, today.minusDays(1), today.plusDays(4),
                "FRESH", 1, 210, "冷链配送。临期特惠进行中，详见商品页。");
        insert(merchantId, cat.get("苹果梨"), "新疆库尔勒香梨 5kg",
                "皮薄汁多 · 库尔勒核心产区", "/products/pear.jpg", "29.90", "39.90",
                150, "箱", "新疆库尔勒", 45, today.minusDays(5), today.plusDays(40),
                "FRESH", 0, 760, "自然成熟，常温储存即可。");
        insert(merchantId, cat.get("牛排羊肉"), "内蒙古草原羔羊腿 2kg",
                "草饲羔羊 · 原切不拼接 · 冷库直发", "/products/lamb.jpg", "168.00", "199.00",
                30, "件", "内蒙古锡林郭勒", 365, today.minusDays(10), today.plusDays(355),
                "FROZEN", 1, 96, "冷冻发货，解冻后请勿二次冷冻。");
        insert(merchantId, cat.get("禽蛋"), "散养土鸡蛋 30枚",
                "林下散养 · 小个头 · 蛋黄橙红", "/products/egg.jpg", "35.80", "42.80",
                300, "盒", "湖北黄冈", 30, today.minusDays(2), today.plusDays(28),
                "FRESH", 0, 2300, "泡沫蛋托包装，运输破损包赔。");
        insert(merchantId, cat.get("禽类"), "清远鸡 1只（约2.2斤）",
                "冰鲜三黄鸡 · 宰杀净膛 · 冷链", "/products/chicken.jpg", "68.00", "78.00",
                60, "只", "广东清远", 7, today, today.plusDays(7),
                "COLD", 1, 450, "0-4℃ 冰鲜运输，适合白切/煲汤。");
        insert(merchantId, cat.get("虾蟹贝类"), "厄瓜多尔冻白虾 2kg（40/50规格）",
                "单冻南美白虾 · 壳薄肉厚 · 活虾速冻", "/products/shrimp.jpg", "139.00", "169.00",
                45, "箱", "厄瓜多尔", 365, today.minusDays(30), today.plusDays(335),
                "FROZEN", 1, 610, "冷链运输，化冻后请勿复冻。");
        insert(merchantId, cat.get("虾蟹贝类"), "阳澄湖大闸蟹 8只礼盒（公3.5母2.5）",
                "湖核心产区 · 蟹扣可查 · 顺丰冷链", "/products/crab.jpg", "398.00", "458.00",
                20, "盒", "江苏苏州阳澄湖", 7, today, today.plusDays(7),
                "COLD", 1, 88, "死蟹包赔，附赠蟹醋与工具。");
        insert(merchantId, cat.get("冷冻面点"), "手工虾饺皇 1袋（24只）",
                "整虾入馅 · 水晶皮 · 速冻", "/products/dumpling.jpg", "39.90", "49.90",
                120, "袋", "广东广州", 180, today.minusDays(15), today.plusDays(165),
                "FROZEN", 1, 340, "-18℃ 冷冻保存，蒸 8 分钟即食。");
        insert(merchantId, cat.get("蔬菜豆制品"), "有机菠菜 300g",
                "高山有机 · 现摘现发 · 免洗", "/products/spinach.jpg", "9.90", "13.90",
                80, "份", "四川彭州", 3, today, today.plusDays(3),
                "FRESH", 0, 990, "叶菜类保鲜期短，建议到货当日食用。");
        insert(merchantId, cat.get("蔬菜豆制品"), "有机西红柿 2kg",
                "沙瓤多汁 · 自然熟 · 可做酱", "/products/tomato.jpg", "19.90", "29.90",
                100, "箱", "山东寿光", 10, today.minusDays(1), today.plusDays(9),
                "FRESH", 0, 1200, "泡沫箱+网格，运输破损包赔。");
        insert(merchantId, cat.get("乳品烘焙"), "低温鲜牛奶 2提（12盒）",
                "72℃ 巴氏杀菌 · 冷链 · 7 天短保", "/products/milk.jpg", "59.90", "69.90",
                70, "提", "四川眉山", 15, today, today.plusDays(15),
                "COLD", 1, 540, "2-6℃ 冷藏，开封后 24 小时内饮用。");
    }

    /** 旧库自愈：emoji 主图 → 本地真实图片路径（老库已种过数据时，启动时自动迁移） */
    private static final Map<String, String> LEGACY_IMAGE_MAP = new HashMap<>();
    /** 已随「商品图单一来源」下线的抠图文件名 → 现用主图（老库里存的是这些路径时同样要回写） */
    private static final Map<String, String> RETIRED_IMAGE_MAP = new HashMap<>();
    static {
        LEGACY_IMAGE_MAP.put("苹果", "/products/apple.jpg");
        LEGACY_IMAGE_MAP.put("榴莲", "/products/durian.jpg");
        LEGACY_IMAGE_MAP.put("草莓", "/products/strawberry.jpg");
        LEGACY_IMAGE_MAP.put("蓝莓", "/products/blueberry.jpg");
        LEGACY_IMAGE_MAP.put("香梨", "/products/pear.jpg");
        LEGACY_IMAGE_MAP.put("羔羊腿", "/products/lamb.jpg");
        LEGACY_IMAGE_MAP.put("土鸡蛋", "/products/egg.jpg");
        LEGACY_IMAGE_MAP.put("清远鸡", "/products/chicken.jpg");
        LEGACY_IMAGE_MAP.put("白虾", "/products/shrimp.jpg");
        LEGACY_IMAGE_MAP.put("大闸蟹", "/products/crab.jpg");
        LEGACY_IMAGE_MAP.put("虾饺", "/products/dumpling.jpg");
        LEGACY_IMAGE_MAP.put("菠菜", "/products/spinach.jpg");
        LEGACY_IMAGE_MAP.put("西红柿", "/products/tomato.jpg");
        LEGACY_IMAGE_MAP.put("鲜牛奶", "/products/milk.jpg");
        // 抠图主图（*-matte.png）已从静态资源里删掉，只留 .jpg + 派生的 -300/-600 多尺寸；
        // 库里若还存着这些路径，LazyImg 会按主图名派生出 *-300.avif 去请求，直接 404 白图。
        RETIRED_IMAGE_MAP.put("/products/apple-matte.png", "/products/apple.jpg");
        RETIRED_IMAGE_MAP.put("/products/durian-matte.png", "/products/durian.jpg");
        RETIRED_IMAGE_MAP.put("/products/crab-matte.png", "/products/crab.jpg");
    }

    private void migrateLegacyEmojiImages() {
        try {
            List<Product> products = productMapper.selectList(null);
            int fixed = 0;
            for (Product p : products) {
                String img = p.getMainImage();
                String retired = img == null ? null : RETIRED_IMAGE_MAP.get(img);
                if (retired != null) {
                    p.setMainImage(retired);
                    p.setImages(RETIRED_IMAGE_MAP.getOrDefault(p.getImages(), p.getImages()));
                    productMapper.updateById(p);
                    fixed++;
                    continue;
                }
                if (img != null && (img.startsWith("/") || img.startsWith("http"))) {
                    continue;
                }
                String target = null;
                for (Map.Entry<String, String> e : LEGACY_IMAGE_MAP.entrySet()) {
                    if (p.getName() != null && p.getName().contains(e.getKey())) {
                        target = e.getValue();
                        break;
                    }
                }
                if (target == null) {
                    continue;
                }
                p.setMainImage(target);
                String images = p.getImages();
                if (images == null || !(images.startsWith("/") || images.startsWith("http"))) {
                    p.setImages(target);
                }
                productMapper.updateById(p);
                fixed++;
            }
            if (fixed > 0) {
                System.out.println("[DemoDataInitializer] 已回写 " + fixed
                        + " 个商品主图（emoji 或已下线的抠图路径 → /products/*.jpg）");
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(DemoDataInitializer.class)
                    .warn("旧图迁移失败（不影响启动）", e);
        }
    }

    private void insert(Long merchantId, Long categoryId, String name, String subtitle,
                        String image, String price, String originalPrice,
                        int stock, String unit, String origin, int shelfLifeDays,
                        LocalDate productionDate, LocalDate expiryDate,
                        String freshnessLevel, int coldChain, int sales, String description) {
        // 同名商品已在＝这一件不缺，直接跳过（连期初批次也不补，重跑零增长）
        if (productMapper.selectCount(new LambdaQueryWrapper<Product>().eq(Product::getName, name)) > 0) {
            return;
        }
        if (categoryId == null) {
            System.out.println("[DemoDataInitializer] 跳过商品「" + name + "」：分类 "
                    + "未建，建分类那一步先失败了");
            return;
        }
        Product p = new Product();
        p.setMerchantId(merchantId);
        p.setCategoryId(categoryId);
        p.setName(name);
        p.setSubtitle(subtitle);
        p.setMainImage(image);
        p.setImages(image);
        p.setPrice(new BigDecimal(price));
        p.setOriginalPrice(new BigDecimal(originalPrice));
        p.setStock(stock);
        p.setUnit(unit);
        p.setOriginPlace(origin);
        p.setShelfLifeDays(shelfLifeDays);
        p.setProductionDate(productionDate);
        p.setExpiryDate(expiryDate);
        p.setFreshnessLevel(freshnessLevel);
        p.setTempZone(deriveZone(freshnessLevel, coldChain));
        p.setColdChainRequired(coldChain);
        p.setSales(sales);
        p.setStatus(1);
        p.setDescription(description);
        productMapper.insert(p);
        // 期初批次：演示商品的初始库存也要有批次明细，保证 FEFO/报废可直接演示
        ProductBatch batch = new ProductBatch();
        batch.setMerchantId(merchantId);
        batch.setProductId(p.getId());
        batch.setBatchNo("INIT");
        batch.setQuantity(stock);
        batch.setAvailableQty(stock);
        batch.setProducedAt(productionDate);
        batch.setExpiresAt(expiryDate);
        batch.setStatus(1);
        productBatchMapper.insert(batch);
    }

    /** 配送区域：含冷链/非冷链各一（按区域名逐行判存） */
    private void initDeliveryZones() {
        zone("成都市主城区（五城区+高新）", "成都", 1, 1, "0.00", "29.00");
        zone("成都市近郊（双流/温江/郫都）", "成都", 1, 0, "6.00", "39.00");
        zone("北京市朝阳区", "北京", 1, 0, "8.00", "49.00");
    }

    private void zone(String name, String city, int coldChain, int halfHour, String fee, String min) {
        DeliveryZone exist = deliveryZoneMapper.selectOne(new LambdaQueryWrapper<DeliveryZone>()
                .eq(DeliveryZone::getZoneName, name).last("limit 1"));
        if (exist != null) {
            // 存量行按种子校正：冷链支持 + 半小时达开关都要回正，否则老库首页永远落在「标准配送」分支
            boolean dirty = false;
            if (!Integer.valueOf(coldChain).equals(exist.getColdChainSupported())) {
                exist.setColdChainSupported(coldChain);
                dirty = true;
            }
            if (!Integer.valueOf(halfHour).equals(exist.getHalfHourSupported())) {
                exist.setHalfHourSupported(halfHour);
                dirty = true;
            }
            if (dirty) {
                deliveryZoneMapper.updateById(exist);
            }
            return;
        }
        DeliveryZone z = new DeliveryZone();
        z.setZoneName(name);
        z.setCity(city);
        z.setColdChainSupported(coldChain);
        z.setHalfHourSupported(halfHour);
        z.setDeliveryFee(new BigDecimal(fee));
        z.setMinOrderAmount(new BigDecimal(min));
        deliveryZoneMapper.insert(z);
    }

    /** 轮播图（按标题逐行判存） */
    private void initBanners() {
        banner("每日鲜采 · 产地直发", "🌅", "/products?freshnessLevel=FRESH", 1);
        banner("冷链专区 · 锁鲜送达", "❄️", "/products?coldChain=true", 2);
    }

    private void banner(String title, String emoji, String link, int sort) {
        if (bannerMapper.selectCount(new LambdaQueryWrapper<Banner>().eq(Banner::getTitle, title)) > 0) {
            return;
        }
        Banner b = new Banner();
        b.setTitle(title);
        b.setImageUrl(emoji);
        b.setLinkUrl(link);
        b.setSort(sort);
        b.setStatus(1);
        bannerMapper.insert(b);
    }

    /** 临期折扣：给「云南蓝莓」生成一条生效中的七折折扣（演示临期折扣提醒功能），按商品逐行判存 */
    private void initDiscountReminder(Map<String, Long> cat) {
        Long blueberryCatId = cat.get("浆果类");
        if (blueberryCatId == null) {
            return;
        }
        Product blueberry = productMapper.selectOne(new LambdaQueryWrapper<Product>()
                .eq(Product::getCategoryId, blueberryCatId)
                .like(Product::getName, "蓝莓")
                .last("limit 1"));
        if (blueberry == null) {
            return;
        }
        // 目录重灌后商品 id 重新分配，种子折扣行会跟着 id「漂移」到别的商品上（T29-C）：
        // 先回收指向非目标商品的种子折扣行，否则被错标的商品凭空多出一个 7 折。
        discountReminderMapper.update(null, new LambdaUpdateWrapper<DiscountReminder>()
                .eq(DiscountReminder::getReason, "NEAR_EXPIRY")
                .eq(DiscountReminder::getStatus, 1)
                .ne(DiscountReminder::getProductId, blueberry.getId())
                .set(DiscountReminder::getStatus, 0));
        // 判存只看「生效中」：商家改价或手动撤销会把折扣置为失效，重启时应重新武装演示折扣
        if (discountReminderMapper.selectCount(new LambdaQueryWrapper<DiscountReminder>()
                .eq(DiscountReminder::getProductId, blueberry.getId())
                .eq(DiscountReminder::getStatus, 1)) > 0) {
            return;
        }
        DiscountReminder reminder = new DiscountReminder();
        reminder.setProductId(blueberry.getId());
        reminder.setOriginalPrice(blueberry.getPrice());
        reminder.setDiscountRate(new BigDecimal("0.70"));
        reminder.setDiscountPrice(blueberry.getPrice().multiply(new BigDecimal("0.70"))
                .setScale(2, java.math.RoundingMode.HALF_UP));
        reminder.setReason("NEAR_EXPIRY");
        reminder.setStartTime(LocalDateTime.now().minusHours(1));
        reminder.setEndTime(LocalDateTime.now().plusDays(2));
        reminder.setStatus(1);
        discountReminderMapper.insert(reminder);
    }
}
