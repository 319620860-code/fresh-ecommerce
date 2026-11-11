package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.algorithm.RecommendAttribution;
import com.fresh.common.BizException;
import com.fresh.common.TokenBlacklist;
import com.fresh.dto.DailySalesTrendVO;
import com.fresh.dto.MerchantAuditVO;
import com.fresh.dto.PlatformAnalyticsVO;
import com.fresh.dto.PlatformOverviewVO;
import com.fresh.dto.RecommendFunnelVO;
import com.fresh.dto.UserAdminVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.ProductBatch;
import com.fresh.entity.User;
import com.fresh.entity.UserBehavior;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.StatsMapper;
import com.fresh.mapper.UserBehaviorMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.AdminConsoleService;
import com.fresh.service.NotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端实现。
 */
@Service
public class AdminConsoleServiceImpl implements AdminConsoleService {

    @Autowired
    private UserMapper userMapper;
    @Autowired
    private MerchantMapper merchantMapper;
    @Autowired
    private com.fresh.service.StoreDataQualityService storeDataQualityService;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private RefundService refundService;
    @Autowired
    private NotificationService notificationService;

    @Autowired
    private StatsMapper statsMapper;

    @Autowired
    private UserBehaviorMapper userBehaviorMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    @Autowired
    private TokenBlacklist tokenBlacklist;

    @Autowired
    private com.fresh.service.OpsAuditService opsAuditService;

    @Autowired
    private com.fresh.mapper.ProductBatchMapper batchMapper;

    @Autowired
    private com.fresh.mapper.StockLogMapper stockLogMapper;

    @Autowired
    private com.fresh.service.OperatingMetricsService operatingMetricsService;

    private static final List<String> PAID_STATUSES = List.of("PAID", "SHIPPED", "DELIVERED", "COMPLETED");

    // ---------- 用户管理 ----------

    @Override
    public Page<UserAdminVO> pageUsers(String keyword, String role, Integer status, long page, long size) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>().orderByDesc(User::getCreatedAt);
        if (StringUtils.hasText(keyword)) {
            wrapper.and(w -> w.like(User::getUsername, keyword).or().like(User::getNickname, keyword));
        }
        if (StringUtils.hasText(role)) {
            wrapper.eq(User::getRole, role);
        }
        if (status != null) {
            wrapper.eq(User::getStatus, status);
        }
        Page<User> p = userMapper.selectPage(new Page<>(page, size), wrapper);
        Page<UserAdminVO> voPage = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        voPage.setRecords(p.getRecords().stream().map(this::toUserVO).toList());
        return voPage;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void setUserStatus(Long operatorId, Long userId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException("非法的状态值");
        }
        if (Objects.equals(operatorId, userId)) {
            throw new BizException("不能操作自己的账号状态");
        }
        User target = userMapper.selectById(userId);
        if (target == null) {
            throw new BizException("用户不存在");
        }
        if ("ADMIN".equals(target.getRole())) {
            throw new BizException("平台管理员不可被禁用");
        }
        Integer beforeStatus = target.getStatus();
        target.setStatus(status);
        userMapper.updateById(target);
        Map<String, Object> beforeChange = new HashMap<>();
        beforeChange.put("status", beforeStatus);
        beforeChange.put("role", target.getRole());
        Map<String, Object> afterChange = new HashMap<>();
        afterChange.put("status", status);
        opsAuditService.record("USER_STATUS_CHANGE", "user#" + userId, operatorId,
                beforeChange, afterChange,
                status == 0 ? "平台禁用账号" : "平台启用账号",
                "账号 " + target.getUsername());
        // 禁用账号时吊销其全部在飞令牌：已泄露的会话立即失效（配合 JwtInterceptor 黑名单校验）。
        // 重新启用（status=1）时清除吊销标记，允许其重新登录。
        if (status == 0) {
            tokenBlacklist.revokeUser(userId);
        } else {
            tokenBlacklist.clearUser(userId);
        }
    }

    private UserAdminVO toUserVO(User u) {
        UserAdminVO vo = new UserAdminVO();
        vo.setId(u.getId());
        vo.setUsername(u.getUsername());
        vo.setNickname(u.getNickname());
        vo.setPhone(u.getPhone());
        vo.setRole(u.getRole());
        vo.setRoleText(roleText(u.getRole()));
        vo.setStatus(u.getStatus());
        vo.setStatusText(Integer.valueOf(1).equals(u.getStatus()) ? "正常" : "已禁用");
        vo.setCreatedAt(u.getCreatedAt());
        return vo;
    }

    private String roleText(String role) {
        return switch (role == null ? "" : role) {
            case "USER" -> "消费者";
            case "MERCHANT" -> "商家";
            case "ADMIN" -> "管理员";
            default -> role;
        };
    }

    // ---------- 商家审核 ----------

    @Override
    public Page<MerchantAuditVO> pageMerchants(String auditStatus, String keyword, long page, long size) {
        LambdaQueryWrapper<Merchant> wrapper = new LambdaQueryWrapper<Merchant>().orderByDesc(Merchant::getCreatedAt);
        if (StringUtils.hasText(auditStatus)) {
            wrapper.eq(Merchant::getAuditStatus, auditStatus);
        }
        if (StringUtils.hasText(keyword)) {
            wrapper.like(Merchant::getShopName, keyword);
        }
        Page<Merchant> p = merchantMapper.selectPage(new Page<>(page, size), wrapper);
        if (p.getRecords().isEmpty()) {
            return new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        }
        Map<Long, String> userNames = userMapper.selectBatchIds(
                        p.getRecords().stream().map(Merchant::getUserId).distinct().toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getUsername, (a, b) -> a));

        Page<MerchantAuditVO> voPage = new Page<>(p.getCurrent(), p.getSize(), p.getTotal());
        voPage.setRecords(p.getRecords().stream().map(m -> {
            MerchantAuditVO vo = new MerchantAuditVO();
            vo.setId(m.getId());
            vo.setUserId(m.getUserId());
            vo.setUsername(userNames.get(m.getUserId()));
            vo.setShopName(m.getShopName());
            vo.setLogo(m.getLogo());
            vo.setDescription(m.getDescription());
            vo.setContactName(m.getContactName());
            vo.setContactPhone(m.getContactPhone());
            vo.setAddress(m.getAddress());
            vo.setStoreFormat(m.getStoreFormat());
            vo.setCoordStatus(m.getCoordStatus());
            vo.setDataCheckedAt(m.getDataCheckedAt());
            vo.setOfflineStart(m.getOfflineStart());
            vo.setOfflineEnd(m.getOfflineEnd());
            vo.setBusinessStart(m.getBusinessStart());
            vo.setBusinessEnd(m.getBusinessEnd());
            vo.setColdChainCertified(m.getColdChainCertified());
            vo.setAuditStatus(m.getAuditStatus());
            vo.setAuditStatusText(auditStatusText(m.getAuditStatus()));
            vo.setAuditRemark(m.getAuditRemark());
            vo.setCreatedAt(m.getCreatedAt());
            return vo;
        }).toList());
        return voPage;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void auditMerchant(Long operatorId, Long merchantId, String action, String remark) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException("商家不存在");
        }
        Map<String, Object> before = new HashMap<>();
        before.put("auditStatus", m.getAuditStatus());
        before.put("auditRemark", m.getAuditRemark());
        before.put("coldChainCertified", m.getColdChainCertified());
        if ("approve".equalsIgnoreCase(action)) {
            // 门店主数据闸门：审核通过时同步校验，阻断项直接回传平台审核页
            com.fresh.algorithm.StoreDataQualityRules.Outcome quality =
                    storeDataQualityService.checkMerchant(merchantId);
            if (quality.hasBlocking()) {
                throw new BizException("门店主数据校验未通过，不能通过审核：" + quality.blockingText());
            }
            // 证据与纠正结果已在 REQUIRES_NEW 独立事务提交；外层事务快照可能读不到，
            // 这里直接把校验结果写回实体，避免 updateById 用旧坐标覆盖纠正值
            m.setLatitude(quality.latitude());
            m.setLongitude(quality.longitude());
            m.setCoordStatus(quality.coordStatus());
            m.setDataCheckedAt(java.time.LocalDateTime.now());
            m.setAuditStatus("APPROVED");
        } else if ("reject".equalsIgnoreCase(action)) {
            m.setAuditStatus("REJECTED");
        } else {
            throw new BizException("非法的审核动作");
        }
        m.setAuditRemark(remark);
        merchantMapper.updateById(m);
        Map<String, Object> after = new HashMap<>();
        after.put("auditStatus", m.getAuditStatus());
        after.put("auditRemark", m.getAuditRemark());
        opsAuditService.record("MERCHANT_AUDIT", "merchant#" + merchantId, operatorId,
                before, after,
                StringUtils.hasText(remark) ? remark : ("approve".equalsIgnoreCase(action) ? "入驻审核通过" : "入驻审核驳回"),
                m.getShopName());
        // 审核结果主动触达商家（与演示镜像 admin.js auditMerchant 同一口径）：
        // 通过/驳回都必须发，否则商家只能在列表里自己猜结果。
        if ("APPROVED".equals(m.getAuditStatus())) {
            notificationService.create(m.getUserId(), "SYSTEM", "入驻审核通过",
                    "恭喜！「" + m.getShopName() + "」已通过平台审核，可以开始经营了",
                    "/merchant", "AUDIT:" + m.getId());
        } else {
            notificationService.create(m.getUserId(), "SYSTEM", "入驻审核未通过",
                    "很抱歉，「" + m.getShopName() + "」未通过审核："
                            + (StringUtils.hasText(remark) ? remark : "资质不符"),
                    "/merchant", "AUDIT:" + m.getId());
        }
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void setMerchantColdChain(Long operatorId, Long merchantId, Integer certified) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException("商家不存在");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("未通过审核的商家不能认证冷链资质");
        }
        Integer beforeCertified = m.getColdChainCertified();
        m.setColdChainCertified(Integer.valueOf(1).equals(certified) ? 1 : 0);
        merchantMapper.updateById(m);
        Map<String, Object> before = new HashMap<>();
        before.put("coldChainCertified", beforeCertified);
        Map<String, Object> after = new HashMap<>();
        after.put("coldChainCertified", m.getColdChainCertified());
        opsAuditService.record("MERCHANT_COLD_CHAIN_CERT", "merchant#" + merchantId, operatorId,
                before, after,
                Integer.valueOf(1).equals(certified) ? "平台认证冷链资质" : "平台取消冷链资质",
                m.getShopName());
        // 冷链资质变更触达商家（与演示镜像 admin.js 同一口径）
        notificationService.create(m.getUserId(), "SYSTEM", "冷链资质变更",
                m.getColdChainCertified() == 1
                        ? "平台已认证你的冷链资质，商品页会展示冷链认证标识"
                        : "平台已取消你的冷链资质",
                "/merchant/shop", "COLD:" + m.getId());
    }

    private String auditStatusText(String s) {
        return switch (s == null ? "" : s) {
            case "PENDING" -> "待审核";
            case "APPROVED" -> "已通过";
            case "REJECTED" -> "已驳回";
            default -> s;
        };
    }

    // ---------- 平台总览 ----------

    @Override
    public PlatformOverviewVO overview() {
        PlatformOverviewVO vo = new PlatformOverviewVO();
        vo.setTotalUsers(userMapper.selectCount(null));
        vo.setTotalMerchants(merchantMapper.selectCount(null));
        vo.setApprovedMerchants(merchantMapper.selectCount(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getAuditStatus, "APPROVED")));
        vo.setPendingMerchants(merchantMapper.selectCount(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getAuditStatus, "PENDING")));
        vo.setTotalProducts(productMapper.selectCount(null));
        vo.setTotalOrders(orderMapper.selectCount(null));

        List<Order> orders = orderMapper.selectList(null);
        Map<Long, BigDecimal> outflowByOrder = refundService.outflowByOrderId(orders);
        BigDecimal grossSales = BigDecimal.ZERO;
        BigDecimal netSales = BigDecimal.ZERO;
        BigDecimal todaySales = BigDecimal.ZERO;
        BigDecimal todayNetSales = BigDecimal.ZERO;
        long todayOrders = 0;
        LocalDate today = LocalDate.now();
        // 支付过即计入累计（含已整单退款/取消的订单）：净额 = 实付 − 该单累计出金（退款 + 赔付），
        // 全退单自然归零；不再对 COMP 做全局二次扣减，避免「先赔付、后整单退款」被扣两遍。
        for (Order o : orders) {
            if (o.getPayTime() == null || o.getPayAmount() == null) {
                continue;
            }
            BigDecimal pay = o.getPayAmount();
            BigDecimal outflow = outflowByOrder.getOrDefault(o.getId(), BigDecimal.ZERO);
            grossSales = grossSales.add(pay);
            netSales = netSales.add(pay).subtract(outflow);
            // 今日口径：按支付日归属（与商家看板 payTime 一致），出金按截至当前的累计扣减
            if (o.getPayTime().toLocalDate().equals(today)) {
                todayOrders++;
                todaySales = todaySales.add(pay);
                todayNetSales = todayNetSales.add(pay).subtract(outflow);
            }
        }
        vo.setTotalSales(grossSales);
        vo.setGrossSales(grossSales);
        vo.setNetSales(netSales);
        vo.setTodaySales(todaySales);
        vo.setTodayNetSales(todayNetSales);
        vo.setTodayOrders(todayOrders);

        // 总览页展示指标：与商家端共用同一套算法（分母为 0 返回 null，前端显示「—」）
        com.fresh.dto.OperatingMetricsVO metrics =
                operatingMetricsService.compute(null, com.fresh.common.ScheduleZone.today(), 30);
        vo.setTodayPaidOrders(metrics.getTodayPaidOrders());
        vo.setTodayAvgOrderValue(metrics.getTodayAvgOrderValue());
        vo.setNearExpiryValue(metrics.getNearExpiryValue());
        vo.setPendingShipment(metrics.getPendingShipment());
        vo.setLossAmount(metrics.getLossAmount());
        vo.setPurchaseAmount(metrics.getPurchaseAmount());
        vo.setLossRate(metrics.getLossRate());
        vo.setSlowMovingSkuCount(metrics.getSlowMovingSkuCount());
        vo.setSlowMovingStockValue(metrics.getSlowMovingStockValue());
        return vo;
    }

    /**
     * 平台运营数据分析：全部走 StatsMapper 的多表关联查询（SQL 写在 XML 中），
     * 相比 overview() 的「全表查询 + 内存聚合」，这里把聚合下沉到数据库完成。
     */
    @Override
    public PlatformAnalyticsVO analytics() {
        PlatformAnalyticsVO vo = new PlatformAnalyticsVO();
        vo.setProductRank(statsMapper.productSalesRank(10));
        vo.setCategorySales(statsMapper.categorySales());
        vo.setMerchantRank(statsMapper.merchantRank());
        vo.setUserRank(statsMapper.userConsumeRank(10));
        vo.setReviewStat(statsMapper.productReviewStat(10));

        // 近 7 日趋势：数据库只返回有订单的日期，这里补零保证图表连续
        int days = 7;
        Map<LocalDate, DailySalesTrendVO> trendMap = statsMapper.dailyTrend(days).stream()
                .collect(Collectors.toMap(DailySalesTrendVO::getStatDate, Function.identity(), (a, b) -> a));
        List<DailySalesTrendVO> trend = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) {
            LocalDate d = LocalDate.now().minusDays(i);
            DailySalesTrendVO item = trendMap.get(d);
            if (item == null) {
                item = new DailySalesTrendVO();
                item.setStatDate(d);
                item.setOrderCount(0L);
                item.setSalesAmount(BigDecimal.ZERO);
            }
            trend.add(item);
        }
        vo.setDailyTrend(trend);
        vo.setConversionFunnel(buildFunnel(30));
        return vo;
    }

    @Override
    public com.fresh.dto.ConversionFunnelVO conversionFunnel(int days) {
        return buildFunnel(days);
    }

    /** P1-3 转化漏斗装配：比率服务层计算 + 样本量披露（样本 &lt; 5 不给比率，防小样本误导） */
    private com.fresh.dto.ConversionFunnelVO buildFunnel(int days) {
        int window = Math.max(1, Math.min(days, 365));
        com.fresh.dto.ConversionFunnelVO f = statsMapper.conversionFunnel(window);
        f.setWindowDays(window);
        long views = f.getViewUsers() == null ? 0 : f.getViewUsers();
        long carts = f.getCartUsers() == null ? 0 : f.getCartUsers();
        long ords = f.getOrderUsers() == null ? 0 : f.getOrderUsers();
        StringBuilder note = new StringBuilder("近 " + window + " 天 · 样本 " + f.getUserCount()
                + " 人（去重）；「下单」为提交订单口径（含未支付），比率样本 <5 人不展示");
        // 埋点覆盖校验：ORDER 在下单事务内全量埋点，VIEW 仅部分端点埋点——
        // 下游人数 > 上游人数说明埋点覆盖不完整，比率必 >100%，属不可信指标，按 D1 原则隐藏并披露原因
        boolean badCoverage = ords > views || carts > views;
        if (badCoverage) {
            f.setViewToCartRate(null);
            f.setCartToOrderRate(null);
            f.setViewToOrderRate(null);
            note.append("；⚠ 检测到下游行为人数多于上游（VIEW 埋点覆盖不完整），漏斗比率暂不可信已隐藏，"
                    + "补齐 VIEW 埋点后自动恢复");
        } else {
            f.setViewToCartRate(views >= 5 ? round1(carts * 100.0 / views) : null);
            f.setCartToOrderRate(carts >= 5 ? round1(ords * 100.0 / carts) : null);
            f.setViewToOrderRate(views >= 5 ? round1(ords * 100.0 / views) : null);
        }
        f.setSampleNote(note.toString());
        return f;
    }

    private Double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /** 归因时间窗：点击后 7 天内支付才算推荐带来的成交 */
    private static final Duration ATTRIBUTION_WINDOW = Duration.ofDays(7);

    @Override
    public RecommendFunnelVO recommendFunnel(int days) {
        int window = Math.max(1, Math.min(days, 90));
        LocalDateTime since = LocalDate.now().minusDays(window - 1L).atStartOfDay();

        List<UserBehavior> behaviors = userBehaviorMapper.selectList(new LambdaQueryWrapper<UserBehavior>()
                .ge(UserBehavior::getCreatedAt, since));
        List<Order> paidOrders = orderMapper.selectList(new LambdaQueryWrapper<Order>()
                .in(Order::getStatus, PAID_STATUSES)
                .isNotNull(Order::getPayTime)
                .ge(Order::getPayTime, since));

        Map<Long, List<Long>> itemsByOrder = new HashMap<>();
        if (!paidOrders.isEmpty()) {
            List<Long> orderIds = paidOrders.stream().map(Order::getId).toList();
            List<OrderItem> items = orderItemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                    .in(OrderItem::getOrderId, orderIds)
                    .orderByAsc(OrderItem::getId));
            for (OrderItem it : items) {
                itemsByOrder.computeIfAbsent(it.getOrderId(), k -> new ArrayList<>()).add(it.getProductId());
            }
        }

        List<RecommendAttribution.Event> events = behaviors.stream()
                .map(b -> new RecommendAttribution.Event(
                        b.getUserId(), b.getProductId(), b.getBehaviorType(), b.getSource(), b.getCreatedAt()))
                .toList();
        List<RecommendAttribution.PaidOrder> orders = paidOrders.stream()
                .map(o -> new RecommendAttribution.PaidOrder(
                        o.getId(), o.getUserId(), o.getPayAmount(), o.getPayTime(),
                        itemsByOrder.getOrDefault(o.getId(), List.of())))
                .toList();

        RecommendAttribution.Result r = RecommendAttribution.summarize(events, orders, ATTRIBUTION_WINDOW);

        RecommendFunnelVO vo = new RecommendFunnelVO();
        vo.setDays(window);
        vo.setExposures(r.exposures());
        vo.setClicks(r.clicks());
        vo.setCtr(r.ctr());
        vo.setConvertedOrders(r.convertedOrders());
        vo.setConversionRate(r.conversionRate());
        vo.setRecommendGmv(r.recommendGmv());
        vo.setTotalGmv(r.totalGmv());
        vo.setGmvShare(r.gmvShare());
        List<RecommendFunnelVO.Source> sources = new ArrayList<>();
        for (RecommendAttribution.Row row : r.rows()) {
            RecommendFunnelVO.Source s = new RecommendFunnelVO.Source();
            s.setSource(row.source());
            s.setExposures(row.exposures());
            s.setClicks(row.clicks());
            s.setOrders(row.orders());
            s.setGmv(row.gmv());
            s.setCtr(row.ctr());
            sources.add(s);
        }
        vo.setSources(sources);
        vo.setNote("成交归因口径：点击后 7 天内支付且订单含该商品；一单只归因到最后一次推荐点击"
                + "（近 " + window + " 天推荐埋点 " + behaviors.size() + " 条、已支付订单 " + paidOrders.size() + " 笔）");
        return vo;
    }
}
