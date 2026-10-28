package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.ProductReviewPageVO;
import com.fresh.dto.ReviewVO;
import com.fresh.service.ReviewService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * 评价接口：商品评价公开，发表需登录。
 */
@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

    @Autowired
    private ReviewService reviewService;

    /** 发表评价 */
    @PostMapping
    public Result<Void> create(@RequestBody @Valid ReviewForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        reviewService.create(userId, form.getOrderItemId(), form.getRating(),
                form.getContent(), form.getImages(), form.getAnonymous());
        return Result.success();
    }

    /** 商品评价分页 + 汇总 */
    @GetMapping("/product/{productId}")
    public Result<ProductReviewPageVO> pageByProduct(
            @PathVariable("productId") Long productId,
            @RequestParam(name = "page", defaultValue = "1") long page,
            @RequestParam(name = "size", defaultValue = "10") long size) {
        return Result.success(reviewService.pageByProduct(productId, page, size));
    }

    /** 查询订单明细是否已评价（未评价返回 data=null；仅限该明细所属买家） */
    @GetMapping("/order-item/{orderItemId}")
    public Result<ReviewVO> getByOrderItem(@PathVariable("orderItemId") Long orderItemId) {
        return Result.success(reviewService.getByOrderItem(UserContext.getUserId(), orderItemId));
    }

    @Data
    public static class ReviewForm {
        @NotNull(message = "订单明细不能为空")
        private Long orderItemId;

        @NotNull(message = "请选择评分")
        @Min(value = 1, message = "评分最低 1 星")
        @Max(value = 5, message = "评分最高 5 星")
        private Integer rating;

        @NotBlank(message = "请填写评价内容")
        private String content;

        /** 图片，逗号分隔 */
        private String images;

        /** 是否匿名：1-是 0-否 */
        private Integer anonymous;
    }
}
