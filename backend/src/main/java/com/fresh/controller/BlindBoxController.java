package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.BlindBoxForm;
import com.fresh.service.BlindBoxService;
import jakarta.validation.Valid;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 惜食盲盒：用户侧公开浏览（内容隐藏）+ 登录购买；商家侧创建与上下架。
 */
@RestController
public class BlindBoxController {

    @Autowired
    private BlindBoxService blindBoxService;

    /** 公开：在售盲盒列表（不含内含商品明细） */
    @GetMapping("/api/blind-boxes")
    public Result<List<Map<String, Object>>> list() {
        return Result.success(blindBoxService.publicList());
    }

    /** 公开：盲盒详情（不含内含商品明细） */
    @GetMapping("/api/blind-boxes/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.success(blindBoxService.publicDetail(id));
    }

    /** 购买盲盒（需登录）：扣盲盒库存并按商品原价占比分摊生成订单 */
    @PostMapping("/api/blind-boxes/{id}/order")
    public Result<Map<String, Object>> buy(@PathVariable Long id, @RequestBody(required = false) BuyForm form) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        Long addressId = form == null ? null : form.getAddressId();
        return Result.success(blindBoxService.buy(userId, id, addressId));
    }

    /** 商家：我的盲盒列表（含内容明细） */
    @RequireRole("MERCHANT")
    @GetMapping("/api/merchant/blind-boxes")
    public Result<List<Map<String, Object>>> merchantList() {
        return Result.success(blindBoxService.merchantList(UserContext.getUserId()));
    }

    /** 商家：创建盲盒 */
    @RequireRole("MERCHANT")
    @PostMapping("/api/merchant/blind-boxes")
    public Result<Map<String, Object>> create(@RequestBody @Valid BlindBoxForm form) {
        return Result.success(blindBoxService.create(UserContext.getUserId(), form));
    }

    /** 商家：上下架（status=1 上架 / 0 下架） */
    @RequireRole("MERCHANT")
    @PutMapping("/api/merchant/blind-boxes/{id}/status")
    public Result<Map<String, Object>> status(@PathVariable Long id, @RequestParam Integer status) {
        return Result.success(blindBoxService.updateStatus(UserContext.getUserId(), id, status));
    }

    @Data
    public static class BuyForm {
        private Long addressId;
    }
}
