package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商品价格变更审计日志（P0-3）：一条记录 = 一次售价/划线价变更。
 * 只追加不修改，用于回答「这个商品上周卖多少、谁改的、从哪改的」。
 */
@Data
@TableName("product_price_log")
public class ProductPriceLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商品 product.id */
    private Long productId;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 变更前售价（DYNAMIC_PRICING 场景为变更前生效价） */
    private BigDecimal oldPrice;

    /** 变更后售价（DYNAMIC_PRICING 场景为折后生效价） */
    private BigDecimal newPrice;

    /** 变更前划线价 */
    private BigDecimal oldOriginalPrice;

    /** 变更后划线价 */
    private BigDecimal newOriginalPrice;

    /** 来源：MANUAL-手动改价 DYNAMIC_PRICING-智能定价 SECKILL-秒杀 BATCH_IMPORT-批量导入 */
    private String source;

    /** 来源业务单 id（如 discount_reminder.id） */
    private Long refId;

    /** 操作人 user.id */
    private Long operatorId;

    private LocalDateTime createdAt;
}
