-- SLA 告警处理闭环（对齐平台介入工单）：处理方式 + 处理说明 + 处理人留痕，
-- 并引入 URGED（已责令商家）中间态——商家在己端处理后标记完成。
-- 幂等：按列判存后追加，重复执行不再产生 1060 重复列告警。
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS add_col_if_not_exists_sla;
DELIMITER $$
CREATE PROCEDURE add_col_if_not_exists_sla(
    IN db_name VARCHAR(64), IN tbl_name VARCHAR(64), IN col_name VARCHAR(64), IN col_def VARCHAR(500))
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = db_name AND TABLE_NAME = tbl_name AND COLUMN_NAME = col_name
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', tbl_name, '` ADD COLUMN `', col_name, '` ', col_def);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

CALL add_col_if_not_exists_sla(DATABASE(), 'sla_alert', 'handle_action',
    'VARCHAR(20) DEFAULT NULL COMMENT ''处理方式 URGE/COMPENSATE/CLOSE'' AFTER status');
CALL add_col_if_not_exists_sla(DATABASE(), 'sla_alert', 'handle_remark',
    'VARCHAR(500) DEFAULT NULL COMMENT ''处理说明'' AFTER handle_action');
CALL add_col_if_not_exists_sla(DATABASE(), 'sla_alert', 'handled_by',
    'VARCHAR(64) DEFAULT NULL COMMENT ''处理人'' AFTER handle_remark');

DROP PROCEDURE IF EXISTS add_col_if_not_exists_sla;
