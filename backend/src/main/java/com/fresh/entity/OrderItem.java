package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单明细（商品信息快照）。
 */
@Data
@TableName("order_item")
public class OrderItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单 order.id */
    private Long orderId;

    /** 商品 product.id */
    private Long productId;

    /** 商品名称（快照） */
    private String productName;

    /** 商品主图（快照） */
    private String productImage;

    /** 成交单价（快照，含临期折扣价） */
    private BigDecimal price;

    /** 数量 */
    private Integer quantity;

    /** 新鲜度分级（快照） */
    private String freshnessLevel;

    /** 拣货实重（克）：商家在拣货/称重环节录入，用于缺重公示与对账（D2） */
    private Integer actualWeight;

    private LocalDateTime createdAt;
}
