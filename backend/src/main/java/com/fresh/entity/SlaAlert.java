package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * SLA 超时告警（在途超时订单自动生成）。
 */
@Data
@TableName("sla_alert")
public class SlaAlert {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;

    private String orderNo;

    private Long merchantId;

    /** 预计送达时间 */
    private LocalDateTime expectedArrivalTime;

    /** 超时时长（分钟） */
    private Long overdueMinutes;

    /** PENDING-待处理 HANDLED-已处理 */
    private String status;

    private LocalDateTime createdAt;

    private LocalDateTime handledAt;
}
