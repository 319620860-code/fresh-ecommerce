package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.algorithm.SolarTerm;
import com.fresh.common.BizException;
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
import com.fresh.service.SeckillService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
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
        return kill(userId, activityId, null);
    }

    @Override
    @Transactional
    public OrderVO kill(Long userId, Long activityId, Long addressId) {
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
        if (now.isAfter(activity.getEndTime())) {
            throw new BizException("秒杀已结束");
        }
        Product product = productMapper.selectById(activity.getProductId());
        if (product == null || !Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException("秒杀商品已下架");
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
            throw new BizException("已抢光，下次手速要快");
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
        } else if (now.isAfter(a.getEndTime())) {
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
}
