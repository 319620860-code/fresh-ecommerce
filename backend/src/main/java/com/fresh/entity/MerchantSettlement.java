package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商家结算流水（P3-2）。
 *
 * <p>两类记录：{@code SETTLE} 订单确认收货后入账（实付 - 已退款）× (1 - 佣金率)；
 * {@code REFUND_BACK} 已结算订单发生退款时冲回。{@code (order_no, type)} 唯一键
 * 保证同一订单不会重复入账/重复冲回——这是结算链路的幂等闸门。</p>
 */
@Data
@TableName("merchant_settlement")
public class MerchantSettlement {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    private String orderNo;

    /** SETTLE-结算入账 REFUND_BACK-退款冲回 */
    private String type;

    /** 退款单号（冲回行有值；结算行固定空串，保证 (order_no,type,refund_no) 唯一键可幂等） */
    private String refundNo;

    /** 正数入账 / 负数冲回 */
    private BigDecimal amount;

    /** 平台佣金（结算行有值） */
    private BigDecimal commission;

    /** 记账后商家可提现余额 */
    private BigDecimal balanceAfter;

    private String remark;

    private LocalDateTime createdAt;
}
