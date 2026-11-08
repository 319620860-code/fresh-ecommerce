package com.fresh.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.common.BizException;
import com.fresh.dto.ProductReviewPageVO;
import com.fresh.dto.ReviewAdminVO;
import com.fresh.dto.ReviewSummaryVO;
import com.fresh.dto.ReviewVO;
import com.fresh.entity.Merchant;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.Review;
import com.fresh.entity.User;
import com.fresh.mapper.MerchantMapper;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.ReviewMapper;
import com.fresh.mapper.UserMapper;
import com.fresh.service.ReviewService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ReviewServiceImpl implements ReviewService {

    @Autowired
    private ReviewMapper reviewMapper;
    @Autowired
    private OrderItemMapper orderItemMapper;
    @Autowired
    private OrderMapper orderMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private ProductMapper productMapper;
    @Autowired
    private MerchantMapper merchantMapper;

    @Override
    @Transactional
    public void create(Long userId, Long orderItemId, Integer rating, String content, String images, Integer anonymous) {
        if (rating == null || rating < 1 || rating > 5) {
            throw new BizException("评分需为 1-5 星");
        }
        if (!StringUtils.hasText(content)) {
            throw new BizException("请填写评价内容");
        }
        OrderItem orderItem = orderItemMapper.selectById(orderItemId);
        if (orderItem == null) {
            throw new BizException("订单明细不存在");
        }
        Order order = orderMapper.selectById(orderItem.getOrderId());
        if (order == null || !order.getUserId().equals(userId)) {
            throw new BizException("无权评价该订单商品");
        }
        if (!"DELIVERED".equals(order.getStatus()) && !"COMPLETED".equals(order.getStatus())) {
            throw new BizException("确认收货后才能评价");
        }
        Long exist = reviewMapper.selectCount(new LambdaQueryWrapper<Review>()
                .eq(Review::getOrderItemId, orderItemId));
        if (exist != null && exist > 0) {
            throw new BizException("该商品已评价，不能重复评价");
        }

        Review review = new Review();
        review.setOrderId(order.getId());
        review.setOrderItemId(orderItem.getId());
        review.setProductId(orderItem.getProductId());
        review.setUserId(userId);
        review.setRating(rating);
        review.setContent(content.trim());
        review.setImages(images);
        review.setAnonymous(anonymous == null ? 0 : anonymous);
        reviewMapper.insert(review);
    }

    @Override
    public ProductReviewPageVO pageByProduct(Long productId, long page, long size) {
        // 汇总（一次全量统计，数据量可控）
        List<Review> all = reviewMapper.selectList(new LambdaQueryWrapper<Review>()
                .eq(Review::getProductId, productId));
        ReviewSummaryVO summary = new ReviewSummaryVO();
        summary.setTotalCount((long) all.size());
        if (all.isEmpty()) {
            summary.setAvgRating(BigDecimal.ZERO);
            summary.setGoodRate(100);
            // 空评价也要给出完整星级分布，避免前端评分条读到 null
            summary.setStar5(0L);
            summary.setStar4(0L);
            summary.setStar3(0L);
            summary.setStar2(0L);
            summary.setStar1(0L);
        } else {
            Map<Integer, Long> dist = all.stream()
                    .collect(Collectors.groupingBy(Review::getRating, Collectors.counting()));
            summary.setStar5(dist.getOrDefault(5, 0L));
            summary.setStar4(dist.getOrDefault(4, 0L));
            summary.setStar3(dist.getOrDefault(3, 0L));
            summary.setStar2(dist.getOrDefault(2, 0L));
            summary.setStar1(dist.getOrDefault(1, 0L));
            BigDecimal sum = all.stream()
                    .map(r -> BigDecimal.valueOf(r.getRating()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            summary.setAvgRating(sum.divide(BigDecimal.valueOf(all.size()), 1, RoundingMode.HALF_UP));
            long good = dist.getOrDefault(5, 0L) + dist.getOrDefault(4, 0L);
            summary.setGoodRate((int) (good * 100 / all.size()));
        }

        // 分页列表（新→旧）
        Page<Review> reviewPage = reviewMapper.selectPage(new Page<>(page, size),
                new LambdaQueryWrapper<Review>()
                        .eq(Review::getProductId, productId)
                        .orderByDesc(Review::getCreatedAt));
        List<Long> userIds = reviewPage.getRecords().stream().map(Review::getUserId).distinct().toList();
        Map<Long, String> nicknameMap = userIds.isEmpty() ? Collections.emptyMap()
                : userMapper.selectBatchIds(userIds).stream()
                        .collect(Collectors.toMap(User::getId, User::getNickname, (a, b) -> a));

        ProductReviewPageVO vo = new ProductReviewPageVO();
        vo.setSummary(summary);
        vo.setTotal(reviewPage.getTotal());
        vo.setRecords(reviewPage.getRecords().stream().map(r -> {
            ReviewVO rv = new ReviewVO();
            rv.setId(r.getId());
            rv.setRating(r.getRating());
            rv.setContent(r.getContent());
            rv.setImages(StringUtils.hasText(r.getImages())
                    ? List.of(r.getImages().split(",")) : Collections.emptyList());
            rv.setAnonymous(r.getAnonymous());
            boolean anon = Integer.valueOf(1).equals(r.getAnonymous());
            rv.setUserNickname(anon ? "匿名用户" : maskNickname(nicknameMap.get(r.getUserId())));
            rv.setReply(r.getReply());
            rv.setCreatedAt(r.getCreatedAt());
            return rv;
        }).toList());
        return vo;
    }

    @Override
    public ReviewVO getByOrderItem(Long userId, Long orderItemId) {
        // 对象级鉴权：明细必须属于当前用户，否则按「未评价」返回 null。
        // 该接口给订单详情页回填「我的评价」，不对外；缺了这一步就能按 orderItemId 遍历他人评价。
        OrderItem item = orderItemMapper.selectById(orderItemId);
        if (item == null) {
            return null;
        }
        Order order = orderMapper.selectById(item.getOrderId());
        if (order == null || userId == null || !userId.equals(order.getUserId())) {
            return null;
        }
        Review review = reviewMapper.selectOne(new LambdaQueryWrapper<Review>()
                .eq(Review::getOrderItemId, orderItemId).last("limit 1"));
        if (review == null) {
            return null;
        }
        ReviewVO vo = new ReviewVO();
        vo.setId(review.getId());
        vo.setRating(review.getRating());
        vo.setContent(review.getContent());
        vo.setAnonymous(review.getAnonymous());
        vo.setReply(review.getReply());
        vo.setCreatedAt(review.getCreatedAt());
        return vo;
    }

    // ==================== 商家端：评价管理 ====================

    @Override
    @Transactional
    public void reply(Long merchantUserId, Long reviewId, String content) {
        if (!org.springframework.util.StringUtils.hasText(content)) {
            throw new BizException("请填写回复内容");
        }
        Long merchantId = resolveMerchantId(merchantUserId);
        Review review = reviewMapper.selectById(reviewId);
        if (review == null) {
            throw new BizException("评价不存在");
        }
        Product product = productMapper.selectById(review.getProductId());
        if (product == null || !merchantId.equals(product.getMerchantId())) {
            throw new BizException("无权回复该评价（仅限本店商品）");
        }
        Review update = new Review();
        update.setId(reviewId);
        update.setReply(content.trim());
        reviewMapper.updateById(update);
    }

    @Override
    public Page<ReviewAdminVO> pageByMerchant(Long merchantUserId, Integer rating, Integer hasReply,
                                              long page, long size) {
        Long merchantId = resolveMerchantId(merchantUserId);
        List<Long> productIds = productMapper.selectList(new LambdaQueryWrapper<Product>()
                        .eq(Product::getMerchantId, merchantId))
                .stream().map(Product::getId).toList();
        if (productIds.isEmpty()) {
            return new Page<>(page, size);
        }

        LambdaQueryWrapper<Review> wrapper = new LambdaQueryWrapper<Review>()
                .in(Review::getProductId, productIds)
                .eq(rating != null, Review::getRating, rating)
                .orderByDesc(Review::getCreatedAt);
        if (hasReply != null) {
            if (hasReply == 1) {
                wrapper.isNotNull(Review::getReply).ne(Review::getReply, "");
            } else {
                wrapper.and(w -> w.isNull(Review::getReply).or().eq(Review::getReply, ""));
            }
        }
        Page<Review> reviewPage = reviewMapper.selectPage(new Page<>(page, size), wrapper);
        if (reviewPage.getRecords().isEmpty()) {
            return new Page<>(page, size, reviewPage.getTotal());
        }

        List<Long> rProductIds = reviewPage.getRecords().stream()
                .map(Review::getProductId).distinct().toList();
        Map<Long, Product> productMap = productMapper.selectBatchIds(rProductIds).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        List<Long> userIds = reviewPage.getRecords().stream()
                .map(Review::getUserId).filter(Objects::nonNull).distinct().toList();
        Map<Long, String> nicknameMap = userIds.isEmpty() ? Collections.emptyMap()
                : userMapper.selectBatchIds(userIds).stream()
                        .collect(Collectors.toMap(User::getId, User::getNickname, (a, b) -> a));
        List<Long> orderIds = reviewPage.getRecords().stream()
                .map(Review::getOrderId).filter(Objects::nonNull).distinct().toList();
        Map<Long, String> orderNoMap = orderIds.isEmpty() ? Collections.emptyMap()
                : orderMapper.selectBatchIds(orderIds).stream()
                        .collect(Collectors.toMap(Order::getId, Order::getOrderNo, (a, b) -> a));

        Page<ReviewAdminVO> voPage = new Page<>(reviewPage.getCurrent(), reviewPage.getSize(), reviewPage.getTotal());
        voPage.setRecords(reviewPage.getRecords().stream().map(r -> {
            ReviewAdminVO vo = new ReviewAdminVO();
            vo.setId(r.getId());
            vo.setProductId(r.getProductId());
            Product p = productMap.get(r.getProductId());
            vo.setProductName(p != null ? p.getName() : null);
            vo.setProductImage(p != null ? p.getMainImage() : null);
            vo.setOrderNo(r.getOrderId() == null ? null : orderNoMap.get(r.getOrderId()));
            boolean anon = Integer.valueOf(1).equals(r.getAnonymous());
            vo.setUserNickname(anon ? "匿名用户" : maskNickname(nicknameMap.get(r.getUserId())));
            vo.setRating(r.getRating());
            vo.setContent(r.getContent());
            vo.setImages(StringUtils.hasText(r.getImages())
                    ? List.of(r.getImages().split(",")) : Collections.emptyList());
            vo.setReply(r.getReply());
            vo.setCreatedAt(r.getCreatedAt());
            return vo;
        }).toList());
        return voPage;
    }

    /** 由 userId 定位商家并校验审核状态 */
    private Long resolveMerchantId(Long userId) {
        Merchant merchant = merchantMapper.selectOne(
                new LambdaQueryWrapper<Merchant>().eq(Merchant::getUserId, userId).last("limit 1"));
        if (merchant == null) {
            throw new BizException("当前账号未关联商家店铺");
        }
        if (!"APPROVED".equals(merchant.getAuditStatus())) {
            throw new BizException("商家店铺尚未通过平台审核，暂无法使用商家中心");
        }
        return merchant.getId();
    }

    /** 昵称脱敏：保留首尾各 1 字符 */
    private String maskNickname(String nickname) {
        if (!StringUtils.hasText(nickname)) {
            return "用户";
        }
        String n = nickname.trim();
        if (n.length() <= 2) {
            return n.charAt(0) + "*";
        }
        return n.charAt(0) + "***" + n.charAt(n.length() - 1);
    }
}
