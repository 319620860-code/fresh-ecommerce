package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 购物车条目。
 */
@Data
@TableName("cart_item")
public class CartItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户 user.id */
    private Long userId;

    /** 商品 product.id */
    private Long productId;

    /** 数量 */
    private Integer quantity;

    /** 是否选中结算：1-选中 0-未选中 */
    private Integer checked;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
