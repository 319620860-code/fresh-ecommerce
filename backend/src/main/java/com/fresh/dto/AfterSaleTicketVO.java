package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 售后工单视图（D1）。
 */
@Data
public class AfterSaleTicketVO {

    private Long id;
    private String ticketNo;
    private String orderNo;
    private Long orderItemId;
    private Long productId;
    private String productName;
    private String type;
    private String typeText;
    private String reason;
    private List<String> evidenceUrls;
    private Integer quantity;
    private BigDecimal applyAmount;
    /** 缺重工单：标重（克） */
    private Integer specWeight;
    /** 缺重工单：实重（克） */
    private Integer actualWeight;
    /** 缺重补差金额（元） */
    private BigDecimal refundDiff;
    private String status;
    private String statusText;
    /** 是否走了极速赔自动通道 */
    private Boolean autoApproved;
    /** 风控标记（转人工） */
    private Boolean riskFlag;
    private String refundNo;
    private LocalDateTime slaDeadline;
    private String handleRemark;
    private LocalDateTime createdAt;
    private LocalDateTime handledAt;
}
