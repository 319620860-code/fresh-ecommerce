package com.fresh.controller;

import com.fresh.common.BizException;
import com.fresh.common.Result;
import com.fresh.common.UserContext;
import com.fresh.dto.CartCrossSellVO;
import com.fresh.dto.CartItemVO;
import com.fresh.service.CartService;
import com.fresh.service.ProductService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 购物车接口（需登录）。
 */
@RestController
@RequestMapping("/api/cart")
public class CartController {

    @Autowired
    private CartService cartService;

    @Autowired
    private ProductService productService;

    /** 我的购物车 */
    @GetMapping
    public Result<List<CartItemVO>> list() {
        return Result.success(cartService.listByUser(currentUserId()));
    }

    /** 购物车搭配购（P1-5）：常与购物车商品一起买的 Top-N */
    @GetMapping("/recommend")
    public Result<CartCrossSellVO> recommend(@RequestParam(defaultValue = "4") int limit) {
        return Result.success(productService.cartCrossSell(currentUserId(), limit));
    }

    /** 加入购物车 */
    @PostMapping
    public Result<Void> add(@RequestBody @Valid CartForm form) {
        cartService.add(currentUserId(), form.getProductId(), form.getQuantity());
        return Result.success();
    }

    /** 修改数量 / 勾选 */
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody @Valid UpdateForm form) {
        cartService.update(currentUserId(), id, form.getQuantity(), form.getChecked());
        return Result.success();
    }

    /** 删除条目 */
    @DeleteMapping("/{id}")
    public Result<Void> remove(@PathVariable Long id) {
        cartService.remove(currentUserId(), id);
        return Result.success();
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BizException("请先登录");
        }
        return userId;
    }

    @Data
    public static class CartForm {
        @NotNull(message = "商品不能为空")
        private Long productId;

        @Min(value = 1, message = "数量不能小于 1")
        private Integer quantity;
    }

    @Data
    public static class UpdateForm {
        @Min(value = 1, message = "数量不能小于 1")
        private Integer quantity;

        /** 1-选中 0-未选中 */
        private Integer checked;
    }
}
