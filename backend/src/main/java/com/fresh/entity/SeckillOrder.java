package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 秒杀订单（唯一约束 uk_activity_user 防止同一用户重复抢购）。
 */
@Data
@TableName("seckill_order")
public class SeckillOrder {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 秒杀活动 seckill_activity.id */
    private Long activityId;

    /** 用户 user.id */
    private Long userId;

    /** 关联订单 order.id（下单成功后回填） */
    private Long orderId;

    private LocalDateTime createdAt;
}
