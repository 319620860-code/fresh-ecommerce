package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.service.RecipeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 菜谱推荐（需登录）：按订单食材（订单本人）或指定商品匹配菜谱，附「缺料可加购」清单。
 */
@RestController
@RequestMapping("/api/recipes")
public class RecipeController {

    @Autowired
    private RecipeService recipeService;

    @GetMapping("/recommend")
    public Result<Map<String, Object>> recommend(
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) Long productId,
            @RequestParam(defaultValue = "3") int limit) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return Result.success(recipeService.recommend(userId, orderNo, productId, limit));
    }
}
