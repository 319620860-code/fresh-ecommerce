package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台用户列表项（管理端）。
 */
@Data
public class UserAdminVO {

    private Long id;

    private String username;

    private String nickname;

    private String phone;

    /** USER-消费者 MERCHANT-商家 ADMIN-平台管理员 */
    private String role;

    private String roleText;

    /** 1-正常 0-禁用 */
    private Integer status;

    private String statusText;

    private LocalDateTime createdAt;
}
