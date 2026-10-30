package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.CouponTemplateVO;
import com.fresh.dto.UserCouponVO;
import com.fresh.service.CouponService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 优惠券接口（需登录）。
 */
@RestController
@RequestMapping("/api/coupons")
public class CouponController {

    @Autowired
    private CouponService couponService;

    /** 可领取的优惠券列表（含当前用户已领/可领情况） */
    @GetMapping("/claimable")
    public Result<List<CouponTemplateVO>> claimable() {
        return Result.success(couponService.listClaimable(currentUserId()));
    }

    /** 领取优惠券（含防刷频控） */
    @PostMapping("/claim")
    public Result<Void> claim(@RequestBody @Valid ClaimForm form) {
        couponService.claim(currentUserId(), form.getTemplateId(), form.getDeviceId());
        return Result.success();
    }

    /** 我的券包（status 为空返回全部；UNUSED-未使用 USED-已使用 EXPIRED-已过期） */
    @GetMapping("/my")
    public Result<List<UserCouponVO>> my(@RequestParam(required = false) String status) {
        return Result.success(couponService.myCoupons(currentUserId(), status));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    @Data
    public static class ClaimForm {
        @NotNull(message = "优惠券不能为空")
        private Long templateId;

        /** 领取设备指纹（前端生成，选填；新人券按设备维度限领） */
        @jakarta.validation.constraints.Size(max = 64, message = "设备标识过长")
        private String deviceId;
    }
}
