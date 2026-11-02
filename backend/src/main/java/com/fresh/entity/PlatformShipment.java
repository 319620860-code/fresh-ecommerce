package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台运力发单流水（市场化运力对接，mock 达达）。
 *
 * <p>状态流转：DISPATCHED（已发单，平台骑手秒接）→ PICKED_UP（平台骑手取货，
 * 订单同步 PAID→SHIPPED）→ DELIVERED（送达，由物流模拟任务推进订单到 DELIVERED 后回写）。
 * 发单失败（平台运力不可用）记录 FAILED 并降级自有运力渠道。</p>
 */
@Data
@TableName("platform_shipment")
public class PlatformShipment {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单 order.id */
    private Long orderId;

    /** 订单编号 */
    private String orderNo;

    /** 商家 merchant.id */
    private Long merchantId;

    /** 平台运单号（mock：DD+订单号） */
    private String platformNo;

    /** 平台骑手姓名 */
    private String riderName;

    /** 平台骑手电话 */
    private String riderPhone;

    /** DISPATCHED-已发单 PICKED_UP-已取货 DELIVERED-已送达 FAILED-发单失败 */
    private String status;

    /** 发单时间（状态流转计时基准） */
    private LocalDateTime dispatchedAt;

    /** 平台骑手取货时间 */
    private LocalDateTime pickedAt;

    /** 送达时间 */
    private LocalDateTime deliveredAt;

    /** 发单失败原因（降级自有运力时） */
    private String failReason;

    private LocalDateTime createdAt;
}
