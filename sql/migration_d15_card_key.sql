-- ============================================================
-- 卡密（会员激活码）模块：
--   card_key_batch  批次：权益定义 + 有效期 + 数量 + 前缀
--   card_key        单码：一码一用，核销态入库，过期为派生态（expire_at 判定，不写库）
--   user 加列 paid_level_id / member_expire_at：卡密激活的「付费会员」与成长值等级并行，
--         读取侧由 MemberLevelResolver 统一判生效，等级重算任务不参与，避免互相覆盖。
-- 幂等：建表 IF NOT EXISTS；加列先探测 information_schema，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d15_card_key.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS card_key_batch (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `batch_no` VARCHAR(32) NOT NULL COMMENT '批次号，业务唯一键',
  `name` VARCHAR(64) NOT NULL COMMENT '批次名称，如 年卡激活码',
  `benefit_type` VARCHAR(16) NOT NULL COMMENT '权益类型：MEMBER-付费会员 POINTS-积分 COUPON-优惠券',
  `member_level_id` BIGINT DEFAULT NULL COMMENT 'MEMBER：激活的会员等级 member_level.id',
  `duration_days` INT DEFAULT NULL COMMENT 'MEMBER：有效天数',
  `points` INT DEFAULT NULL COMMENT 'POINTS：发放积分数',
  `coupon_template_id` BIGINT DEFAULT NULL COMMENT 'COUPON：券模板 coupon_template.id',
  `code_prefix` VARCHAR(8) NOT NULL COMMENT '码前缀，如 VIP/PTS/CPN',
  `quantity` INT NOT NULL COMMENT '本批次生成的码数量',
  `start_at` DATETIME DEFAULT NULL COMMENT '兑换开始时间（NULL=立即生效）',
  `end_at` DATETIME DEFAULT NULL COMMENT '兑换截止时间（NULL=不限）',
  `remark` VARCHAR(255) DEFAULT NULL COMMENT '渠道/用途备注',
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1-启用 0-停用（停用后整批不可兑换）',
  `created_by` BIGINT DEFAULT NULL COMMENT '创建人 user.id',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_card_batch_no` (`batch_no`),
  KEY `idx_card_batch_status` (`status`, `end_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='卡密批次';

CREATE TABLE IF NOT EXISTS card_key (
  `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code` VARCHAR(40) NOT NULL COMMENT '卡密码（大写、短横线分组），唯一',
  `batch_id` BIGINT NOT NULL COMMENT '所属批次 card_key_batch.id',
  `status` VARCHAR(12) NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED-未兑换 USED-已兑换 REVOKED-已作废（过期不落库，按 expire_at 派生）',
  `user_id` BIGINT DEFAULT NULL COMMENT '兑换人 user.id',
  `redeemed_at` DATETIME DEFAULT NULL COMMENT '兑换时间',
  `redeem_ip` VARCHAR(64) DEFAULT NULL COMMENT '兑换来源 IP（审计用）',
  `expire_at` DATETIME DEFAULT NULL COMMENT '单码到期时间（建码时继承批次 end_at）',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_card_key_code` (`code`),
  KEY `idx_card_key_batch_status` (`batch_id`, `status`),
  KEY `idx_card_key_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='卡密单码（一码一用）';

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS add_col_if_not_exists15(
  IN db  VARCHAR(64), IN tbl VARCHAR(64), IN col VARCHAR(64), IN def VARCHAR(255))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = db AND TABLE_NAME = tbl AND COLUMN_NAME = col
  ) THEN
    SET @sql = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN `', col, '` ', def);
    PREPARE stmt FROM @sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

CALL add_col_if_not_exists15('fresh_ecommerce', 'user', 'paid_level_id',
  "BIGINT DEFAULT NULL COMMENT '卡密激活的付费会员等级 member_level.id（NULL=非付费会员）'");
CALL add_col_if_not_exists15('fresh_ecommerce', 'user', 'member_expire_at',
  "DATETIME DEFAULT NULL COMMENT '付费会员到期时间；生效判断= paid_level_id 非空 AND member_expire_at > NOW()'");

DROP PROCEDURE IF EXISTS add_col_if_not_exists15;
