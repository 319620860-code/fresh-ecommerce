package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内信通知视图。
 */
@Data
public class NotificationVO {
    private Long id;
    private String type;
    private String title;
    private String content;
    private Integer readFlag;
    /** 点击跳转的站内路由（可能为空） */
    private String link;
    /** 业务幂等键，便于前端做二次判断 */
    private String bizNo;
    private LocalDateTime createdAt;
}
