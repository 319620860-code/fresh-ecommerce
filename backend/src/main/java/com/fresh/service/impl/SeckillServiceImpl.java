package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.algorithm.SolarTerm;
import com.fresh.common.BizException;
import com.fresh.common.RiskRejectException;
import com.fresh.common.UserContext;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;
import com.fresh.dto.SeckillActivityVO;
import com.fresh.dto.SolarTermSeckillVO;
import com.fresh.entity.Address;
import com.fresh.entity.Order;
import com.fresh.entity.Product;
import com.fresh.entity.SeckillActivity;
import com.fresh.entity.SeckillOrder;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.SeckillActivityMapper;
import com.fresh.mapper.SeckillOrderMapper;
import com.fresh.service.OrderService;
import com.fresh.service.RiskEventService;
import com.fresh.service.SeckillService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * <p>R-12 设计取舍（文档批明示）：秒杀 {@code seckill_stock} 与商品总库存 {@code product.stock} 双轨，
 * 名额不从总库存划拨，普通订单可先买光现货——秒杀名额是独立投放的营销额度，先到先得；
 * 两轨各自有原子扣减 + 乐观兜底，不会超卖（并发专项已验证）。</p>
 */
@Service
public class SeckillServiceImpl implements SeckillService {

    private static final Logger log = LoggerFactory.getLogger(SeckillServiceImpl.class);

    private static final String SCENE_SECKILL = "SECKILL";

    @Autowired
    private SeckillActivityMapper seckillActivityMapper;
    @Autowired
    private SeckillOrderMapper seckillOrderMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private AddressMapper addressMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderService orderService;
    @Autowired
    private RiskEventService riskEventService;

    /** D3 风控阈值：同一用户当日最多参与秒杀次数（<=0 关闭该规则） */
    @Value("${risk.seckill.kill.daily-per-user:10}")
    private int seckillUserDailyMax;

    /** D3 风控阈值：同一设备当日最多参与秒杀次数（<=0 关闭该规则） */
    @Value("${risk.seckill.kill.daily-per-device:10}")
    private int seckillDeviceDailyMax;

    @Override
    public List<SeckillActivityVO> listActivities() {
        List<SeckillActivity> activities = seckillActivityMapper.selectList(
                new LambdaQueryWrapper<SeckillActivity>()
                        .eq(SeckillActivity::getStatus, 1)
                        .orderByDesc(SeckillActivity::getStartTime));
        if (activities.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = activities.stream().map(SeckillActivity::getProductId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));

        // 一次 group by 聚合替代逐场 selectCount，避免活动列表 N+1
        List<Long> activityIds = activities.stream().map(SeckillActivity::getId).toList();
        Map<Long, Long> soldMap = soldCounts(activityIds);

        LocalDateTime now = LocalDateTime.now();
        Long userId = UserContext.getUserId();
        Map<Long, Integer> myMap = myActiveCounts(userId, activityIds);
        return activities.stream().map(a -> {
            Product p = productMap.get(a.getProductId());
            return toVO(a, p, soldMap.getOrDefault(a.getId(), 0L).intValue(), now,
                    myMap.getOrDefault(a.getId(), 0));
        }).toList();
    }

    /** 一次聚合：各活动已抢数量（group by activity_id） */
    private Map<Long, Long> soldCounts(List<Long> activityIds) {
        if (activityIds.isEmpty()) {
            return Map.of();
        }
        QueryWrapper<SeckillOrder> qw = new QueryWrapper<>();
        qw.select("activity_id", "COUNT(*) AS cnt")
                .in("activity_id", activityIds)
                .groupBy("activity_id");
        Map<Long, Long> out = new HashMap<>();
        for (Map<String, Object> row : seckillOrderMapper.selectMaps(qw)) {
            Object id = row.get("activity_id");
            Object cnt = row.get("cnt");
            if (id instanceof Number n && cnt instanceof Number c) {
                out.put(n.longValue(), c.longValue());
            }
        }
        return out;
    }

    /** 一次 IN 查询：当前用户在各活动的有效参与数（已取消订单不占名额） */
    private Map<Long, Integer> myActiveCounts(Long userId, List<Long> activityIds) {
        if (userId == null || activityIds.isEmpty()) {
            return Map.of();
        }
        List<SeckillOrder> mine = seckillOrderMapper.selectList(new LambdaQueryWrapper<SeckillOrder>()
                .eq(SeckillOrder::getUserId, userId)
                .in(SeckillOrder::getActivityId, activityIds));
        if (mine.isEmpty()) {
            return Map.of();
        }
        List<Long> orderIds = mine.stream().map(SeckillOrder::getOrderId)
                .filter(Objects::nonNull).distinct().toList();
        Set<Long> active = orderIds.isEmpty() ? Set.of()
                : orderMapper.selectList(new LambdaQueryWrapper<Order>()
                        .select(Order::getId)
                        .in(Order::getId, orderIds)
                        .ne(Order::getStatus, "CANCELLED"))
                  .stream().map(Order::getId).collect(Collectors.toSet());
        Map<Long, Integer> out = new HashMap<>();
        for (SeckillOrder r : mine) {
            int c = (r.getOrderId() == null || active.contains(r.getOrderId())) ? 1 : 0;
            out.merge(r.getActivityId(), c, Integer::sum);
        }
        return out;
    }

    @Override
    public SolarTermSeckillVO solarTermPage() {
        SolarTerm.Current c = SolarTerm.current(java.time.LocalDate.now());
        SolarTermSeckillVO vo = new SolarTermSeckillVO();
        vo.setTermName(c.term().name());
        vo.setSeason(c.term().season());
        vo.setSeasonLabel(c.term().seasonLabel());
        vo.setTheme(c.term().theme());
        vo.setTip(c.term().tip());
        vo.setNextTermName(c.nextName());
        vo.setDisplayName(SolarTerm.displayName(c));
        // 专场只收「采纳时带来源标记」的场次，且剔除已结束：把过期场次放进专场，
        // 会让页头的当季节气与卡片节令自相矛盾。
        List<SeckillActivityVO> items = listActivities().stream()
                .filter(a -> SolarTerm.SOURCE_SOLAR_TERM.equals(a.getSource()))
                .filter(a -> !"ENDED".equals(a.getActivityStatus()))
                .toList();
        vo.setItems(items);
        vo.setMatchedCount(items.size());
        return vo;
    }

    @Override
    public SeckillActivityVO detail(Long activityId) {
        SeckillActivity activity = seckillActivityMapper.selectById(activityId);
        if (activity == null || !Integer.valueOf(1).equals(activity.getStatus())) {
            throw new BizException("秒杀活动不存在或已停用");
        }
        Product product = productMapper.selectById(activity.getProductId());
        long sold = seckillOrderMapper.selectCount(new LambdaQueryWrapper<SeckillOrder>()
                .eq(SeckillOrder::getActivityId, activityId));
        Long userId = UserContext.getUserId();
        int myKilled = userId == null ? 0 : countMyActive(userId, activityId);
        return toVO(activity, product, (int) sold, LocalDateTime.now(), myKilled);
    }

    @Override
    @Transactional
    public OrderVO kill(Long userId, Long activityId) {
        return kill(userId, activityId, null, null);
    }

    @Override
    @Transactional
    public OrderVO kill(Long userId, Long activityId, Long addressId) {
        return kill(userId, activityId, addressId, null);
    }

    @Override
    @Transactional
    public OrderVO kill(Long userId, Long activityId, Long addressId, String deviceId) {
        // 悲观行锁：锁定活动行直至事务提交，使下方「名额统计 + 库存扣减 + 写入」串行化，
        // 杜绝并发下非原子读后写导致的限购被击穿（见并发压测 BUG-03 关联项）。
        SeckillActivity activity = seckillActivityMapper.selectForUpdate(activityId);
        if (activity == null || !Integer.valueOf(1).equals(activity.getStatus())) {
            throw new BizException("秒杀活动不存在或已停用");
        }
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(activity.getStartTime())) {
            throw new BizException("秒杀尚未开始，请稍候");
        }
        // P1-5 活动区间统一为半开区间 [start, end)：end 时刻即视为结束，避免「刚好整点」仍可下单
        if (!now.isBefore(activity.getEndTime())) {
            throw new BizException("秒杀已结束");
        }
        Product product = productMapper.selectById(activity.getProductId());
        if (product == null || !Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException("秒杀商品已下架");
        }

        // 0. D3 风控：同 user / 同 device 当日秒杀次数阈值。
        //    用户维度取 seckill_order 当日真实参与记录；设备维度取 risk_event 当日事件
        //    （成功抢购会写 PASS，拒绝会写 REJECT，二者都计入次数）。
        //    命中后只抛携带审计字段的拒绝异常，由控制器在事务回滚、连接归还后补写 REJECT：
        //    本方法持有活动行锁与一条连接，用 REQUIRES_NEW 落审计会申请第二条连接，
        //    高并发拒绝场景下会互相等待直至抽干连接池。
        String device = normalizeDevice(deviceId);
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        if (seckillUserDailyMax > 0) {
            Long userTodayCount = seckillOrderMapper.selectCount(new LambdaQueryWrapper<SeckillOrder>()
                    .eq(SeckillOrder::getUserId, userId)
                    .ge(SeckillOrder::getCreatedAt, dayStart));
            long todayCount = userTodayCount == null ? 0L : userTodayCount;
            if (todayCount >= seckillUserDailyMax) {
                throw new RiskRejectException("今日秒杀参与次数已达上限，请明天再来",
                        SCENE_SECKILL, "USER", String.valueOf(userId), "SECKILL_USER_DAILY_LIMIT",
                        "activityId=" + activityId + ",todayCount=" + todayCount
                                + ",threshold=" + seckillUserDailyMax
                                + (device == null ? "" : ",device=" + device));
            }
        }
        if (device != null && seckillDeviceDailyMax > 0) {
            long deviceTodayCount = riskEventService.countToday(SCENE_SECKILL, "DEVICE", device);
            if (deviceTodayCount >= seckillDeviceDailyMax) {
                throw new RiskRejectException("该设备今日秒杀参与次数已达上限",
                        SCENE_SECKILL, "DEVICE", device, "SECKILL_DEVICE_DAILY_LIMIT",
                        "userId=" + userId + ",activityId=" + activityId
                                + ",todayCount=" + deviceTodayCount
                                + ",threshold=" + seckillDeviceDailyMax);
            }
        }

        // 1. 限购校验（只统计未取消的参与：已取消订单的名额已释放，不占限购）
        List<SeckillOrder> myRecords = seckillOrderMapper.selectList(new LambdaQueryWrapper<SeckillOrder>()
                .eq(SeckillOrder::getActivityId, activityId)
                .eq(SeckillOrder::getUserId, userId));
        long bought = countActiveParticipations(myRecords);
        int limit = activity.getLimitPerUser() == null || activity.getLimitPerUser() < 1 ? 1 : activity.getLimitPerUser();
        if (bought >= limit) {
            throw new BizException("每人限购 " + limit + " 件，您已参与过本场秒杀");
        }

        // 2. 扣减秒杀库存（乐观条件：剩余 >= 1 才更新，防超卖）
        int rows = seckillActivityMapper.update(null, new LambdaUpdateWrapper<SeckillActivity>()
                .eq(SeckillActivity::getId, activityId)
                .ge(SeckillActivity::getSeckillStock, 1)
                .setSql("seckill_stock = seckill_stock - 1"));
        if (rows == 0) {
            // 售罄审计不能在当前事务内落库：本方法抛异常会回滚，写进去的记录也会丢；
            // 若改用 REQUIRES_NEW 又会为每个失败请求多占一条连接，高并发下抽干连接池。
            // 因此把库存上下文带出事务，由调用方在事务结束后写一条 REJECT 事件。
            int remaining = activity.getSeckillStock() == null ? 0 : activity.getSeckillStock();
            throw new SoldOutException(activityId, product.getId(), remaining);
        }

        // 3. 以秒杀价创建订单（addressId 非空=用户自选地址；为空=默认地址；冷链校验在下单内完成）
        //    orderType 显式传 SECKILL：否则走 4 参重载会落成 NORMAL，订单类型/统计口径丢失
        Address address = resolveAddress(userId, addressId);
        OrderVO order = orderService.createFromLines(userId, address.getId(),
                List.of(new OrderLine(product.getId(), 1, activity.getSeckillPrice())),
                "秒杀活动：" + activity.getTitle(),
                "SECKILL", null);

        // 4. 记录秒杀订单（防重）
        try {
            SeckillOrder seckillOrder = new SeckillOrder();
            seckillOrder.setActivityId(activityId);
            seckillOrder.setUserId(userId);
            seckillOrder.setOrderId(order.getId());
            seckillOrderMapper.insert(seckillOrder);
        } catch (DuplicateKeyException e) {
            throw new BizException("每人限购 " + limit + " 件，请勿重复抢购");
        }

        // 5. D3 风控放行留痕：用户维度 + 设备维度各一条 PASS。
        //    设备维度的 PASS 同时是「同设备当日次数」的计数来源，故必须在抢购成功后写入。
        safeRecordPass("USER", String.valueOf(userId), "SECKILL_KILL",
                "activityId=" + activityId + ",orderId=" + order.getId()
                        + (device == null ? "" : ",device=" + device));
        if (device != null) {
            safeRecordPass("DEVICE", device, "SECKILL_KILL",
                    "userId=" + userId + ",activityId=" + activityId + ",orderId=" + order.getId());
        }
        return order;
    }

    /**
     * 解析下单地址：addressId 非空 → 必须是该用户自己的地址（无效则抛错，绝不静默落到别的地址）；
     * addressId 为空 → 默认地址，没有则引导去添加。
     */
    private Address resolveAddress(Long userId, Long addressId) {
        if (addressId != null) {
            Address a = addressMapper.selectById(addressId);
            if (a == null || !a.getUserId().equals(userId)) {
                throw new BizException("收货地址不存在或已被删除，请刷新后重试");
            }
            return a;
        }
        Address address = addressMapper.selectOne(new LambdaQueryWrapper<Address>()
                .eq(Address::getUserId, userId)
                .orderByDesc(Address::getIsDefault)
                .last("limit 1"));
        if (address == null) {
            throw new BizException("请先在个人中心添加收货地址");
        }
        return address;
    }

    /** 统计有效参与数：已取消订单对应的参与记录不计数（名额已释放） */
    private long countActiveParticipations(List<SeckillOrder> records) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        List<Long> orderIds = records.stream()
                .map(SeckillOrder::getOrderId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        long active = orderIds.isEmpty() ? 0 : orderMapper.selectCount(new LambdaQueryWrapper<Order>()
                .in(Order::getId, orderIds)
                .ne(Order::getStatus, "CANCELLED"));
        // 无关联订单的参与记录（异常态）保守计数
        long dangling = records.stream().filter(r -> r.getOrderId() == null).count();
        return active + dangling;
    }

    /** 当前用户在某场秒杀的已抢数量（只算未取消订单，名额已释放的不计） */
    private int countMyActive(Long userId, Long activityId) {
        List<SeckillOrder> records = seckillOrderMapper.selectList(new LambdaQueryWrapper<SeckillOrder>()
                .eq(SeckillOrder::getUserId, userId)
                .eq(SeckillOrder::getActivityId, activityId));
        return (int) countActiveParticipations(records);
    }

    private SeckillActivityVO toVO(SeckillActivity a, Product p, int soldCount, LocalDateTime now, int myKilledCount) {
        SeckillActivityVO vo = new SeckillActivityVO();
        vo.setId(a.getId());
        vo.setTitle(a.getTitle());
        vo.setProductId(a.getProductId());
        if (p != null) {
            vo.setProductName(p.getName());
            vo.setProductSubtitle(p.getSubtitle());
            vo.setProductImage(p.getMainImage());
            vo.setOriginalPrice(p.getOriginalPrice());
            vo.setFreshnessLevel(p.getFreshnessLevel());
            vo.setColdChainRequired(p.getColdChainRequired());
        }
        vo.setSeckillPrice(a.getSeckillPrice());
        vo.setMyKilledCount(myKilledCount);
        vo.setSource(a.getSource());
        vo.setSoldCount(soldCount);
        vo.setSeckillStock(a.getSeckillStock());
        int total = soldCount + (a.getSeckillStock() == null ? 0 : a.getSeckillStock());
        vo.setProgressPercent(total <= 0 ? 0 : Math.min(100, soldCount * 100 / total));
        vo.setLimitPerUser(a.getLimitPerUser());
        vo.setStartTime(a.getStartTime());
        vo.setEndTime(a.getEndTime());

        if (now.isBefore(a.getStartTime())) {
            vo.setActivityStatus("UPCOMING");
            vo.setStatusText("即将开始");
            vo.setRemainSeconds(secondsBetween(now, a.getStartTime()));
        // 半开区间 [start, end)：end 时刻已结束
        } else if (!now.isBefore(a.getEndTime())) {
            vo.setActivityStatus("ENDED");
            vo.setStatusText("已结束");
            vo.setRemainSeconds(0L);
        } else {
            vo.setActivityStatus("ONGOING");
            vo.setStatusText("进行中");
            vo.setRemainSeconds(secondsBetween(now, a.getEndTime()));
        }
        return vo;
    }

    private long secondsBetween(LocalDateTime from, LocalDateTime to) {
        return Duration.between(from, to).getSeconds();
    }

    /** 设备标识归一：去空白、空串视为未提供，超长截断到列宽（64） */
    private String normalizeDevice(String deviceId) {
        if (deviceId == null) {
            return null;
        }
        String dev = deviceId.trim();
        if (dev.isEmpty()) {
            return null;
        }
        return dev.length() <= 64 ? dev : dev.substring(0, 64);
    }

    /** 放行留痕失败不影响抢购结果 */
    private void safeRecordPass(String subjectType, String subjectId, String ruleCode, String evidence) {
        try {
            riskEventService.recordPass(SCENE_SECKILL, subjectType, subjectId, ruleCode, evidence);
        } catch (Exception e) {
            log.warn("风控放行事件落库失败 scene={} rule={} subject={}", SCENE_SECKILL, ruleCode, subjectId, e);
        }
    }

    /**
     * 售罄拒绝：携带审计所需的库存上下文，供调用方在事务结束后落库。
     *
     * <p>文案与普通 {@link BizException} 一致，前端无感知；携带 activityId / productId /
     * 加锁后读到的剩余库存，保证审计记录可复盘到具体场次与库存快照。</p>
     */
    public static class SoldOutException extends BizException {

        private final Long activityId;
        private final Long productId;
        private final int remainingStock;

        public SoldOutException(Long activityId, Long productId, int remainingStock) {
            super("已抢光，下次手速要快");
            this.activityId = activityId;
            this.productId = productId;
            this.remainingStock = remainingStock;
        }

        public Long getActivityId() {
            return activityId;
        }

        public Long getProductId() {
            return productId;
        }

        public int getRemainingStock() {
            return remainingStock;
        }
    }
}
