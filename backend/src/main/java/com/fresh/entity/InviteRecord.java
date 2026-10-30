package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 邀请关系：被邀请人唯一（防止重复绑定） */
@Data
@TableName("invite_record")
public class InviteRecord {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long inviterId;
    private Long inviteeId;
    private String code;
    private Integer rewarded;
    private LocalDateTime createdAt;
}
