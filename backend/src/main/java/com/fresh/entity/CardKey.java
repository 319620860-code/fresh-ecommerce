package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 卡密单码：核销态入库，过期为派生态（按 expireAt 判定，不写库） */
@Data
@TableName("card_key")
public class CardKey {

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 卡密码，大写短横线分组，唯一 */
    private String code;
    private Long batchId;
    /** UNUSED / USED / REVOKED */
    private String status;
    private Long userId;
    private LocalDateTime redeemedAt;
    private String redeemIp;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
}
