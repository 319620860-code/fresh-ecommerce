package com.fresh.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fresh.dto.ProductReviewPageVO;
import com.fresh.dto.ReviewAdminVO;
import com.fresh.dto.ReviewVO;

/**
 * 评价服务：限已购用户发表，每订单明细一次；支持商品评价分页与汇总、商家评价管理与回复。
 */
public interface ReviewService {

    /** 发表评价（校验：订单属于本人、已收货/已完成、未重复评价） */
    void create(Long userId, Long orderItemId, Integer rating, String content, String images, Integer anonymous);

    /** 商品评价分页 + 汇总 */
    ProductReviewPageVO pageByProduct(Long productId, long page, long size);

    /** 查询某订单明细是否已评价（仅限该订单买家；非本人明细或未评均返回 null） */
    ReviewVO getByOrderItem(Long userId, Long orderItemId);

    /** 商家回复评价（校验评价对应商品归属本店；已回复则覆盖更新） */
    void reply(Long merchantUserId, Long reviewId, String content);

    /**
     * 商家端：本店商品的评价分页。
     *
     * @param rating   按评分筛选（可选）
     * @param hasReply 1-仅已回复 / 0-仅未回复（可选）
     */
    Page<ReviewAdminVO> pageByMerchant(Long merchantUserId, Integer rating, Integer hasReply, long page, long size);
}
