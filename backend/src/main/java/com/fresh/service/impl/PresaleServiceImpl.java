package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fresh.common.BizException;
import com.fresh.common.UserContext;
import com.fresh.dto.OrderLine;
import com.fresh.dto.OrderVO;
import com.fresh.dto.PresaleActivityVO;
import com.fresh.entity.Address;
import com.fresh.entity.PresaleActivity;
import com.fresh.entity.PresaleOrder;
import com.fresh.entity.Product;
import com.fresh.entity.Order;
import com.fresh.mapper.AddressMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.PresaleActivityMapper;
import com.fresh.mapper.PresaleOrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.service.OrderService;
import com.fresh.service.PresaleService;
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
 * <p>R-12 设计取舍（文档批明示）：预售 {@code presale_stock} 与商品总库存 {@code product.stock} 双轨——
 * 预售名额不从总库存划拨，普通订单可先买光现货。这是「产地预售、到货前凭预约记录发货」的
 * 业务模型使然（预售名额 = 商家承诺的供货量，与本地现货无关）；两轨各自有原子扣减兜底，不会超卖。</p>
 */
@Service
public class PresaleServiceImpl implements PresaleService {

    @Autowired
    private PresaleActivityMapper presaleActivityMapper;
    @Autowired
    private PresaleOrderMapper presaleOrderMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private AddressMapper addressMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private OrderService orderService;

    @Override
    public List<PresaleActivityVO> listActivities() {
        List<PresaleActivity> activities = presaleActivityMapper.selectList(
                new LambdaQueryWrapper<PresaleActivity>()
                        .eq(PresaleActivity::getStatus, 1)
                        .orderByAsc(PresaleActivity::getStartTime));
        if (activities.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = activities.stream().map(PresaleActivity::getProductId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        // 一次 group by 聚合替代逐场 selectCount，避免活动列表 N+1
        List<Long> activityIds = activities.stream().map(PresaleActivity::getId).toList();
        Map<Long, Long> soldMap = soldCounts(activityIds);
        LocalDateTime now = LocalDateTime.now();
        Long userId = UserContext.getUserId();
        Map<Long, Integer> myMap = myActiveCounts(userId, activityIds);
        return activities.stream()
                .map(a -> toVO(a, productMap.get(a.getProductId()),
                        soldMap.getOrDefault(a.getId(), 0L).intValue(), now,
                        myMap.getOrDefault(a.getId(), 0)))
                .toList();
    }

    /** 一次聚合：各活动已预约数量（group by activity_id） */
    private Map<Long, Long> soldCounts(List<Long> activityIds) {
        if (activityIds.isEmpty()) {
            return Map.of();
        }
        QueryWrapper<PresaleOrder> qw = new QueryWrapper<>();
        qw.select("activity_id", "COUNT(*) AS cnt")
                .in("activity_id", activityIds)
                .groupBy("activity_id");
        Map<Long, Long> out = new HashMap<>();
        for (Map<String, Object> row : presaleOrderMapper.selectMaps(qw)) {
            Object id = row.get("activity_id");
            Object cnt = row.get("cnt");
            if (id instanceof Number n && cnt instanceof Number c) {
                out.put(n.longValue(), c.longValue());
            }
        }
        return out;
    }

    /** 一次 IN 查询：当前用户在各活动的有效预约数（已取消订单不占名额） */
    private Map<Long, Integer> myActiveCounts(Long userId, List<Long> activityIds) {
        if (userId == null || activityIds.isEmpty()) {
            return Map.of();
        }
        List<PresaleOrder> mine = presaleOrderMapper.selectList(new LambdaQueryWrapper<PresaleOrder>()
                .eq(PresaleOrder::getUserId, userId)
                .in(PresaleOrder::getActivityId, activityIds));
        if (mine.isEmpty()) {
            return Map.of();
        }
        List<Long> orderIds = mine.stream().map(PresaleOrder::getOrderId)
                .filter(Objects::nonNull).distinct().toList();
        Set<Long> active = orderIds.isEmpty() ? Set.of()
                : orderMapper.selectList(new LambdaQueryWrapper<Order>()
                        .select(Order::getId)
                        .in(Order::getId, orderIds)
                        .ne(Order::getStatus, "CANCELLED"))
                  .stream().map(Order::getId).collect(Collectors.toSet());
        Map<Long, Integer> out = new HashMap<>();
        for (PresaleOrder r : mine) {
            int c = (r.getOrderId() == null || active.contains(r.getOrderId())) ? 1 : 0;
            out.merge(r.getActivityId(), c, Integer::sum);
        }
        return out;
    }

    @Override
    public PresaleActivityVO detail(Long activityId) {
        PresaleActivity activity = presaleActivityMapper.selectById(activityId);
        if (activity == null || !Integer.valueOf(1).equals(activity.getStatus())) {
            throw new BizException("预售活动不存在或已停用");
        }
        Product product = productMapper.selectById(activity.getProductId());
        long sold = presaleOrderMapper.selectCount(new LambdaQueryWrapper<PresaleOrder>()
                .eq(PresaleOrder::getActivityId, activityId));
        Long currentUser = UserContext.getUserId();
        int myReserved = currentUser == null ? 0 : countMyActive(currentUser, activityId);
        return toVO(activity, product, (int) sold, LocalDateTime.now(), myReserved);
    }

    @Override
    @Transactional
    public OrderVO reserve(Long userId, Long activityId) {
        return reserve(userId, activityId, null);
    }

    @Override
    @Transactional
    public OrderVO reserve(Long userId, Long activityId, Long addressId) {
        // 悲观行锁：锁定活动行直至事务提交，使下方「名额统计 + 库存扣减 + 写入」串行化，
        // 杜绝并发下非原子读后写导致的限购被击穿（见并发压测 BUG-03 关联项）。
        PresaleActivity activity = presaleActivityMapper.selectForUpdate(activityId);
        if (activity == null || !Integer.valueOf(1).equals(activity.getStatus())) {
            throw new BizException("预售活动不存在或已停用");
        }
        LocalDateTime now = LocalDateTime.now();
        // 产地预售 = 开售前锁价预约：UPCOMING 阶段也允许预约，只有活动结束才拒绝。
        // 秒杀仍严格限定 ONGOING（见 SeckillServiceImpl.kill），两种活动开售口径不同；
        // 结束判定用半开区间 [start, end)，与秒杀及镜像 activityWindow 的 now >= end 同口径。
        // 与镜像 routes/activity.js 的 POST /api/presales/:id/reserve 完全同口径。
        if (!now.isBefore(activity.getEndTime())) {
            throw new BizException("预售已结束");
        }
        Product product = productMapper.selectById(activity.getProductId());
        if (product == null || !Integer.valueOf(1).equals(product.getStatus())) {
            throw new BizException("预售商品已下架");
        }

        // 1. 限购校验（只统计未取消的参与：已取消订单的名额已释放，不占限购）
        List<PresaleOrder> myRecords = presaleOrderMapper.selectList(new LambdaQueryWrapper<PresaleOrder>()
                .eq(PresaleOrder::getActivityId, activityId)
                .eq(PresaleOrder::getUserId, userId));
        long reserved = countActiveParticipations(myRecords);
        int limit = activity.getLimitPerUser() == null || activity.getLimitPerUser() < 1 ? 1 : activity.getLimitPerUser();
        if (reserved >= limit) {
            throw new BizException("每人限购 " + limit + " 件，您已参与过本场预售");
        }

        // 2. 扣减预售库存（乐观锁防超卖）
        int rows = presaleActivityMapper.update(null, new LambdaUpdateWrapper<PresaleActivity>()
                .eq(PresaleActivity::getId, activityId)
                .ge(PresaleActivity::getPresaleStock, 1)
                .setSql("presale_stock = presale_stock - 1"));
        if (rows == 0) {
            throw new BizException("预售已抢光，敬请关注下一场");
        }

        // 3. 预售价下单（addressId 非空=用户自选地址；为空=默认地址；订单类型 PRESALE + 预计发货时间）
        Address address = resolveAddress(userId, addressId);
        OrderVO order = orderService.createFromLines(userId, address.getId(),
                List.of(new OrderLine(product.getId(), 1, activity.getPresalePrice())),
                "预售活动：" + activity.getTitle(),
                "PRESALE", activity.getDeliveryTime());

        // 4. 记录预售订单（防重）
        try {
            PresaleOrder presaleOrder = new PresaleOrder();
            presaleOrder.setActivityId(activityId);
            presaleOrder.setUserId(userId);
            presaleOrder.setOrderId(order.getId());
            presaleOrderMapper.insert(presaleOrder);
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
    private long countActiveParticipations(List<PresaleOrder> records) {
        if (records == null || records.isEmpty()) {
            return 0;
        }
        List<Long> orderIds = records.stream()
                .map(PresaleOrder::getOrderId)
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

    /** 当前用户在某场预售的已预约数量（只算未取消订单，名额已释放的不计） */
    private int countMyActive(Long userId, Long activityId) {
        List<PresaleOrder> records = presaleOrderMapper.selectList(new LambdaQueryWrapper<PresaleOrder>()
                .eq(PresaleOrder::getUserId, userId)
                .eq(PresaleOrder::getActivityId, activityId));
        return (int) countActiveParticipations(records);
    }

    private PresaleActivityVO toVO(PresaleActivity a, Product p, int soldCount, LocalDateTime now, int myReservedCount) {
        PresaleActivityVO vo = new PresaleActivityVO();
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
        vo.setPresalePrice(a.getPresalePrice());
        vo.setMyReservedCount(myReservedCount);
        vo.setSoldCount(soldCount);
        vo.setPresaleStock(a.getPresaleStock());
        int total = soldCount + (a.getPresaleStock() == null ? 0 : a.getPresaleStock());
        vo.setProgressPercent(total <= 0 ? 0 : Math.min(100, soldCount * 100 / total));
        vo.setLimitPerUser(a.getLimitPerUser());
        vo.setStartTime(a.getStartTime());
        vo.setEndTime(a.getEndTime());
        vo.setDeliveryTime(a.getDeliveryTime());

        if (now.isBefore(a.getStartTime())) {
            vo.setActivityStatus("UPCOMING");
            vo.setStatusText("即将开始");
            vo.setRemainSeconds(Duration.between(now, a.getStartTime()).getSeconds());
        } else if (now.isAfter(a.getEndTime())) {
            vo.setActivityStatus("ENDED");
            vo.setStatusText("已结束");
            vo.setRemainSeconds(0L);
        } else {
            vo.setActivityStatus("ONGOING");
            vo.setStatusText("预售中");
            vo.setRemainSeconds(Duration.between(now, a.getEndTime()).getSeconds());
        }
        return vo;
    }
}
