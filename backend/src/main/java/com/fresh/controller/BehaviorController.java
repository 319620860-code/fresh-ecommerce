package com.fresh.controller;

import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.service.BehaviorService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户行为埋点接口（需登录；前端仅在已登录时上报）。
 */
@RestController
@RequestMapping("/api/behaviors")
public class BehaviorController {

    @Autowired
    private BehaviorService behaviorService;

    /** 上报一条行为（VIEW/CLICK/CART/ORDER/EXPOSE） */
    @PostMapping
    public Result<Void> record(@RequestBody @Valid RecordForm form) {
        Long userId = UserContext.getUserId();
        // 未登录静默忽略（不报错，避免埋点影响用户主流程）
        if (userId != null) {
            behaviorService.record(userId, form.getProductId(), form.getType(), form.getSource());
        }
        return Result.success();
    }

    /**
     * 批量上报同一类型/来源的行为（主要用于一屏商品卡片的 EXPOSE 曝光）。
     *
     * <p>一屏 8 个商品原先要发 8 次请求；在跨境链路上每次请求都有一次完整往返，
     * 这些曝光请求会与首屏的真实数据请求抢带宽。合并为 1 次后往返数从 N 降到 1，
     * 服务端仍逐条落库并保留 5 分钟去重，语义不变。</p>
     */
    @PostMapping("/batch")
    public Result<Void> recordBatch(@RequestBody @Valid BatchForm form) {
        Long userId = UserContext.getUserId();
        if (userId != null) {
            behaviorService.recordBatch(userId, form.getProductIds(), form.getType(), form.getSource());
        }
        return Result.success();
    }

    @Data
    public static class RecordForm {
        @NotNull(message = "商品不能为空")
        private Long productId;
        @NotBlank(message = "行为类型不能为空")
        private String type;
        private String source;
    }

    @Data
    public static class BatchForm {
        /** 上限 50：一屏最多也就几十个卡片，超过说明调用方在刷，直接拒绝而不是默默截断 */
        @NotEmpty(message = "商品列表不能为空")
        @Size(max = 50, message = "单次批量上报不超过 50 个商品")
        private List<Long> productIds;
        @NotBlank(message = "行为类型不能为空")
        private String type;
        private String source;
    }
}
