-- SLA 告警处理闭环（对齐平台介入工单）：处理方式 + 处理说明 + 处理人留痕，
-- 并引入 URGED（已责令商家）中间态——商家在己端处理后标记完成。
ALTER TABLE sla_alert
    ADD COLUMN handle_action VARCHAR(20) NULL COMMENT '处理方式 URGE/COMPENSATE/CLOSE' AFTER status,
    ADD COLUMN handle_remark VARCHAR(500) NULL COMMENT '处理说明' AFTER handle_action,
    ADD COLUMN handled_by VARCHAR(64) NULL COMMENT '处理人' AFTER handle_remark;
