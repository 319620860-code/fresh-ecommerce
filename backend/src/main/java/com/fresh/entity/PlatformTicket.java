package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 平台介入工单：用户侧「联系平台」的兜底通道。
 *
 * <p>触发场景：配送严重超时（≥60 分钟）、商家拒绝退款、售后被商家拒绝，或用户主动申诉。
 * 平台可先行退款、责令商家限时处理或驳回；退款金额与类型由服务端按订单事实核算。</p>
 */
@Data
@TableName("platform_ticket")
public class PlatformTicket {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 介入工单号 PT... */
    private String ticketNo;

    private Long orderId;

    private String orderNo;

    private Long userId;

    private Long merchantId;

    /** DELAY / REFUND_REJECTED / AFTERSALE_REJECTED / OTHER */
    private String type;

    /** USER_APPLY-用户申请 SYSTEM_DETECTED-系统识别 */
    private String source;

    private String reason;

    /** 联系电话（默认取收货手机号） */
    private String contactPhone;

    /** PENDING / PROCESSING / RESOLVED_REFUND / REJECTED / CLOSED */
    private String status;

    /** 平台核算的可退/可赔金额 */
    private BigDecimal refundAmount;

    /** 实际执行的退款/赔付单号 */
    private String refundNo;

    /** 提交时已超时分钟数 */
    private Integer delayMinutes;

    /** 平台处理时限（24h） */
    private LocalDateTime slaDeadline;

    private String handleRemark;

    private String handledBy;

    /** 责令商家处理时间 */
    private LocalDateTime urgedAt;

    private LocalDateTime createdAt;

    private LocalDateTime handledAt;
}
