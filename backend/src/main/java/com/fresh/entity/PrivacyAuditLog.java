package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 隐私明文查看审计：任何把脱敏后的收货人 / 风控主体还原为明文的动作都必须留痕。
 *
 * <p>只追加不修改，回答「谁在什么时候、因为什么、看了哪一条明文」。</p>
 */
@Data
@TableName("privacy_audit_log")
public class PrivacyAuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 明文场景：RISK_EVENT / ORDER */
    private String scene;

    /** 目标标识：riskEvent#&lt;id&gt; / order#&lt;orderNo&gt; */
    private String target;

    /** 查看原因 */
    private String reason;

    /** 操作人 user.id */
    private Long operatorId;

    /** 操作人展示名快照 */
    private String operatorName;

    private LocalDateTime createdAt;
}
