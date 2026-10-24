package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内信通知。
 */
@Data
@TableName("notification")
public class Notification {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    /** 类型：SLA_ALERT 等 */
    private String type;

    private String title;

    private String content;

    /** 是否已读：1-是 0-否 */
    private Integer readFlag;

    /** 业务幂等键 */
    private String bizNo;

    /** 点击跳转的站内路由（如 /merchant/orders），为空则不跳转 */
    private String link;

    private LocalDateTime createdAt;
}
