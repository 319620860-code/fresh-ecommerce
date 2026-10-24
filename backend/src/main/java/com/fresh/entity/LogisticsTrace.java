package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 物流轨迹节点（冷链订单记录温度）。
 */
@Data
@TableName("logistics_trace")
public class LogisticsTrace {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单 order.id */
    private Long orderId;

    /** 节点：已发货/运输中/派送中/已签收 */
    private String node;

    /** 节点描述 */
    private String description;

    /** 当前位置 */
    private String location;

    /** 冷链温度记录（℃，仅冷链订单） */
    private BigDecimal coldTemp;

    /** 轨迹时间 */
    private LocalDateTime traceTime;

    private LocalDateTime createdAt;
}
