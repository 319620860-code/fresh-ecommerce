package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 商品销量日汇总（销量预测 / 数据分析的数据源）。
 * 由演示数据初始化填充历史，支付成功时实时累加当日销量。
 */
@Data
@TableName("sales_daily")
public class SalesDaily {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 统计日期 */
    private LocalDate statDate;

    /** 商品 product.id */
    private Long productId;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 当日销量（件） */
    private Integer quantity;

    /** 当日销售额（元） */
    private BigDecimal amount;

    private LocalDateTime createdAt;
}
