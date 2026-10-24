package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 告警派发流水：一条告警 × 一个通道 一行。
 *
 * <p>{@code event_key + channel} 唯一：既是幂等去重键（避免定时扫描每轮重复骚扰），
 * 也是失败重试的定位依据。</p>
 */
@Data
@TableName("alert_dispatch_log")
public class AlertDispatchLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 业务幂等键 */
    private String eventKey;

    /** 事件类型 */
    private String eventType;

    /** 通道名：inbox / sms / webhook / email */
    private String channel;

    /** 接收人用户 id */
    private Long targetUserId;

    /** 通道目标地址（手机号 / 邮箱 / webhook 地址） */
    private String targetAddr;

    private String title;

    /** SUCCESS / FAILED */
    private String status;

    /** 已重试次数 */
    private Integer retryCount;

    private String errorMsg;

    /** 耗时（毫秒） */
    private Integer latencyMs;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
