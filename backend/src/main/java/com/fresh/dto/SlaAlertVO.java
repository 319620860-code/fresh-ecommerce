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
    /** 处理方式：URGE/COMPENSATE/CLOSE */
    private String handleAction;
    private String handleRemark;
    private String handledBy;
    /** 关联订单当前状态（弹窗展示用） */
    private String orderStatus;
    private String orderStatusText;
    private LocalDateTime createdAt;
    private LocalDateTime handledAt;
}
