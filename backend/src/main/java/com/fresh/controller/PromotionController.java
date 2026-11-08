package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.PromotionLine;
import com.fresh.dto.PromotionResult;
import com.fresh.service.PromotionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 优惠计算接口（需登录）：会员价 / 优惠券 / 积分抵扣 试算，供结算页实时预览。
 */
@RestController
@RequestMapping("/api/promotions")
public class PromotionController {

    @Autowired
    private PromotionService promotionService;

    /**
     * 计算订单优惠（与下单使用同一引擎，保证预览 == 实付）。
     * 返回各项优惠金额 + 可用券列表，前端据此渲染优惠明细与券选择器。
     */
    @PostMapping("/calculate")
    public Result<PromotionResult> calculate(@RequestBody @Valid CalculateForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        List<Long> couponIds = form.getCouponIds() != null && !form.getCouponIds().isEmpty()
                ? form.getCouponIds()
                : (form.getCouponId() != null ? List.of(form.getCouponId()) : List.of());
        // 试算不接受客户端成交价：price 只应由服务端在秒杀/预售等内部链路注入，
        // 否则可传 0.01 把整单试算成 0.02（页面显示与实付被一起伪造）。
        if (form.getLines() != null) {
            form.getLines().forEach(line -> line.setPrice(null));
        }
        return Result.success(promotionService.calculate(
                userId, form.getLines(), couponIds, form.isUsePoints()));
    }

    @Data
    public static class CalculateForm {
        @NotEmpty(message = "商品不能为空")
        private List<PromotionLine> lines;
        /** 选中的用户券 id（单券，兼容） */
        private Long couponId;
        /** 多券叠加（优先于 couponId） */
        private List<Long> couponIds;
        /** 是否使用积分抵扣 */
        private boolean usePoints;
    }
}
