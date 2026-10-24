package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退款单（P3-1 部分退款）。
 *
 * <p>全额与部分退款共用本表留痕：{@code kind=FULL} 时 amount 恒等于订单实付，
 * 走原有的「退款即取消订单」链路；{@code kind=PARTIAL} 时只退选中明细行，
 * 订单状态保持不变（商品照常发货/已完成），仅累加退款额并回补对应库存。</p>
 *
 * <p>同一订单可有多条 PARTIAL 记录（先退坏品、后又发现问题再退），
 * 但累计退款额不得超过实付额，由服务层校验。</p>
 */
@Data
@TableName("order_refund")
public class OrderRefund {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 退款单号（R + 时间戳 + 随机） */
    private String refundNo;

    private Long orderId;

    private String orderNo;

    private Long userId;

    private Long merchantId;

    /** FULL-全额 PARTIAL-部分 */
    private String kind;

    /** 本次退款金额（部分退款按实付比例分摊） */
    private BigDecimal amount;

    private String reason;

    /** APPLIED-待审核 APPROVED-已同意 REJECTED-已驳回 REFUNDED-已退款 */
    private String status;

    private String auditRemark;

    private LocalDateTime applyTime;

    private LocalDateTime auditTime;

    private LocalDateTime refundTime;

    private LocalDateTime createdAt;
}
