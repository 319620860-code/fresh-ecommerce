package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 退款明细：部分退款「退了哪些商品、各退几件、各退多少钱」。
 *
 * <p>库存回补与销量回退都以本表为准（只回退真正退掉的行），
 * 因此部分退款不会误伤未退商品的经营数据。</p>
 */
@Data
@TableName("order_refund_item")
public class OrderRefundItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** order_refund.id */
    private Long refundId;

    private Long orderItemId;

    private Long productId;

    private String productName;

    /** 下单时单价快照 */
    private BigDecimal price;

    /** 本次退款件数 */
    private Integer quantity;

    /** 该行退款额（已按实付比例分摊） */
    private BigDecimal amount;
}
