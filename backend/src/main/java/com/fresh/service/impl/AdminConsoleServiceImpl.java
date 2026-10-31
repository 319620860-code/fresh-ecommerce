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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    private ProductMapper productMapper;
    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private StatsMapper statsMapper;

    @Autowired
    private UserBehaviorMapper userBehaviorMapper;

    @Autowired
    private OrderItemMapper orderItemMapper;

    @Autowired
    private TokenBlacklist tokenBlacklist;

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
        target.setStatus(status);
        userMapper.updateById(target);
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
    public void auditMerchant(Long merchantId, String action, String remark) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException("商家不存在");
        }
        if ("approve".equalsIgnoreCase(action)) {
            m.setAuditStatus("APPROVED");
        } else if ("reject".equalsIgnoreCase(action)) {
            m.setAuditStatus("REJECTED");
        } else {
            throw new BizException("非法的审核动作");
        }
        m.setAuditRemark(remark);
        merchantMapper.updateById(m);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void setMerchantColdChain(Long merchantId, Integer certified) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) {
            throw new BizException("商家不存在");
        }
        if (!"APPROVED".equals(m.getAuditStatus())) {
            throw new BizException("未通过审核的商家不能认证冷链资质");
        }
        m.setColdChainCertified(Integer.valueOf(1).equals(certified) ? 1 : 0);
        merchantMapper.updateById(m);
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
        BigDecimal totalSales = BigDecimal.ZERO;
        BigDecimal todaySales = BigDecimal.ZERO;
        long todayOrders = 0;
        LocalDate today = LocalDate.now();
        for (Order o : orders) {
            if (PAID_STATUSES.contains(o.getStatus()) && o.getPayAmount() != null) {
                totalSales = totalSales.add(o.getPayAmount());
                if (o.getCreatedAt() != null && !o.getCreatedAt().toLocalDate().isBefore(today)) {
                    todaySales = todaySales.add(o.getPayAmount());
                    todayOrders++;
                }
            }
        }
        vo.setTotalSales(totalSales);
        vo.setTodaySales(todaySales);
        vo.setTodayOrders(todayOrders);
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
