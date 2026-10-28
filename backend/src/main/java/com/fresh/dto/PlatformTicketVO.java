package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 平台介入工单视图（用户侧只看自己的；平台侧附带订单与联系人快照）。 */
@Data
public class PlatformTicketVO {

    private Long id;
    private String ticketNo;
    private String orderNo;
    private String type;
    private String typeText;
    private String status;
    private String statusText;
    private String source;
    private String sourceText;
    private String reason;
    private BigDecimal refundAmount;
    private String refundNo;
    private String handleRemark;
    private Integer delayMinutes;
    private LocalDateTime slaDeadline;
    private LocalDateTime createdAt;
    private LocalDateTime handledAt;
    /** 是否仍在处理中（前端据此禁用重复提交） */
    private Boolean active;

    // ---------- 平台侧附加字段 ----------
    private Long userId;
    private String userName;
    private String userPhone;
    private Long merchantId;
    private String merchantName;
    private String orderStatus;
    private String orderStatusText;
    private BigDecimal orderPayAmount;
    private String receiverName;
    private String receiverPhone;
    private Boolean overdue;
    private Long ageMinutes;
    private String handledBy;
}
