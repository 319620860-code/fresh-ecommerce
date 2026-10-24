package com.fresh.controller;

import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.service.BehaviorService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    @Data
    public static class RecordForm {
        @NotNull(message = "商品不能为空")
        private Long productId;
        @NotBlank(message = "行为类型不能为空")
        private String type;
        private String source;
    }
}
