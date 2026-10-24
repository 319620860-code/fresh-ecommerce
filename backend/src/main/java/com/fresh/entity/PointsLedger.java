package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 积分流水（每次积分变动均记账，来源可追溯 + 发放幂等）。
 */
@Data
@TableName("points_ledger")
public class PointsLedger {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户 user.id */
    private Long userId;

    /** 变动类型：EARN-获取 SPEND-消费 */
    private String changeType;

    /** 变动积分（正数） */
    private Integer points;

    /** 变动后余额 */
    private Integer balance;

    /** 业务单号（订单号等，幂等 / 溯源） */
    private String bizNo;

    /** 备注 */
    private String remark;

    /** 积分到期时间（仅 EARN 流水有值；NULL 表示永久有效） */
    private LocalDateTime expireAt;

    /** 是否已过期核销：1-是 0-否（过期任务的 CAS 幂等闸门） */
    private Integer expired;

    private LocalDateTime createdAt;
}
