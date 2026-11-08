package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 风控事件：秒杀 / 领券等场景的放行与拦截留痕。
 *
 * <p>一条事件回答四个问题：什么场景（scene）、谁（subjectType + subjectId）、
 * 命中哪条规则（ruleCode）、结果如何（decision）。</p>
 */
@Data
@TableName("risk_event")
public class RiskEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** SECKILL / COUPON_CLAIM / LOGIN / REGISTER */
    private String scene;

    /** USER / DEVICE / IP */
    private String subjectType;

    /** user_id / device_id / IP 文本 */
    private String subjectId;

    /** 命中的规则编码 */
    private String ruleCode;

    /** 命中证据：计数、阈值、关联业务 id 等 */
    private String evidence;

    /** PASS-放行 REJECT-拒绝 REVIEW-待复核 */
    private String decision;

    /** 是否已人工复核（仅 REVIEW 决策有意义；历史数据为 0/NULL） */
    private Boolean reviewed;

    /** 复核人 user.id */
    private Long reviewedBy;

    /** 复核时间 */
    private LocalDateTime reviewedAt;

    /** 人工复核结论（最多 200 字） */
    private String reviewConclusion;

    /** 复核人展示名（非表字段，列表返回时按 reviewed_by 补全） */
    @TableField(exist = false)
    private String reviewedByName;

    private LocalDateTime createdAt;
}
