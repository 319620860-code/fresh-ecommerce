package com.fresh.controller;

import com.fresh.common.RequireRole;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.ActivityForm;
import com.fresh.dto.ActivityRecommendationVO;
import com.fresh.dto.MerchantActivityVO;
import com.fresh.service.ActivityRecommendationService;
import com.fresh.service.MerchantActivityService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 商家活动管理接口（智能推荐 + 增删改）。
 *
 * <p>与只读的 {@code SeckillController}/{@code PresaleController}（前台展示用）互补：
 * 前者驱动"系统算、商家采纳"，后者驱动"用户抢购/预约"，互不耦合、展示逻辑可复用。</p>
 */
@RestController
@RequestMapping("/api/merchant")
@RequireRole(value = "MERCHANT", message = "仅商家可访问该模块")
public class ActivityManageController {

    @Autowired
    private ActivityRecommendationService recommendationService;

    @Autowired
    private MerchantActivityService merchantActivityService;

    /** 智能推荐：系统基于库存/销量/临期/预测自动生成秒杀+预售候选 */
    @GetMapping("/activity-recommendations")
    public Result<ActivityRecommendationVO> recommendations() {
        return Result.success(recommendationService.recommend(UserContext.getUserId()));
    }

    /** 本店活动列表（秒杀 + 预售） */
    @GetMapping("/activities")
    public Result<List<MerchantActivityVO>> activities() {
        return Result.success(merchantActivityService.list(UserContext.getUserId()));
    }

    /** 新建 / 采纳推荐 */
    @PostMapping("/activities")
    public Result<MerchantActivityVO> create(@RequestBody @Valid ActivityForm form) {
        return Result.success(merchantActivityService.create(UserContext.getUserId(), form));
    }

    /** 编辑活动（改价 / 库存 / 排期） */
    @PutMapping("/activities/{id}")
    public Result<MerchantActivityVO> update(@PathVariable Long id, @RequestBody @Valid ActivityForm form) {
        return Result.success(merchantActivityService.update(UserContext.getUserId(), id, form));
    }

    /** 停用活动（软删除） */
    @DeleteMapping("/activities/{id}")
    public Result<Void> remove(@PathVariable Long id, @RequestParam String type) {
        merchantActivityService.remove(UserContext.getUserId(), id, type);
        return Result.success();
    }
}
