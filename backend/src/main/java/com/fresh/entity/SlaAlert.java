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

    /** PENDING-待处理 URGED-已责令商家 HANDLED-已处理 */
    private String status;

    /** 处理方式：URGE-责令商家限时处理 COMPENSATE-平台主动赔付 CLOSE-关闭告警 */
    private String handleAction;

    /** 处理说明（必填，平台处理留痕） */
    private String handleRemark;

    /** 处理人（管理员昵称/用户名） */
    private String handledBy;

    private LocalDateTime createdAt;

    private LocalDateTime handledAt;
}
