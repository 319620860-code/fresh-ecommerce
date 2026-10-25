package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * SLA 超时告警视图。
 */
@Data
public class SlaAlertVO {
    private Long id;
    private Long orderId;
    private String orderNo;
    private Long merchantId;
    /** 收货人联系方式：商家处理超时告警时用于联系用户 */
    private String receiverName;
    private String receiverPhone;
    private LocalDateTime expectedArrivalTime;
    private Long overdueMinutes;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime handledAt;
}
