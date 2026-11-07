package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商品轻量规格（P2-C2）。
 * 规格只承载「规格名 / 规格属性 / 规格级价格」，库存仍落在 product.stock，
 * 多规格共享商品层库存，销量按商品汇总。
 */
@Data
@TableName("product_spec")
public class ProductSpec {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商品 product.id */
    private Long productId;

    /** 规格名，如「5斤装」 */
    private String specName;

    /** 规格属性，如「净重2500g；果径75-80mm」 */
    private String specAttrs;

    /** 规格标重（克），可选，用于缺重公示 */
    private Integer specWeight;

    /** 规格级售价 */
    private BigDecimal price;

    /** 规格级划线价 */
    private BigDecimal originalPrice;

    /** 1-启用 0-停用 */
    private Integer status;

    /** 展示排序（升序） */
    private Integer sort;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
