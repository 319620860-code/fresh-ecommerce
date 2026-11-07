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

    /** 规格 product_spec.id（快照；null=未选规格，按商品默认价成交） */
    private Long specId;

    /** 规格名（快照，规格后续改名/删除不影响历史订单） */
    private String specName;

    /** 规格标重（克，快照） */
    private Integer specWeight;

    /** 商品名称（快照） */
    private String productName;

    /** 商品主图（快照） */
    private String productImage;

    /** 成交单价（快照，含临期折扣价） */
    private BigDecimal price;

    /** 本行优惠抵扣合计（快照，P3-C3）：会员价 + 临期折扣 + 券分摊 + 秒杀差价，不含积分 */
    private BigDecimal discountAmount;

    /** 主驱动优惠类型（快照，P3-C3）：NONE/MEMBER/COUPON/SECKILL/NEAR_EXPIRY */
    private String promoType;

    /** 来源单据 id（快照，P3-C3）：NEAR_EXPIRY→discount_reminder.id；COUPON→user_coupon.id；
     *  MEMBER/SECKILL 在现有入参中无来源单据可指（会员等级 id / 活动 id 未进入 PromotionResult、OrderLine），恒为 NULL */
    private Long promoRefId;

    /** 数量 */
    private Integer quantity;

    /** 新鲜度分级（快照） */
    private String freshnessLevel;

    /** 拣货实重（克）：商家在拣货/称重环节录入，用于缺重公示与对账（D2） */
    private Integer actualWeight;

    private LocalDateTime createdAt;
}
