-- ============================================================
-- 风控事件人工复核字段（P1-D3 补口）
--   risk_event.reviewed          TINYINT(1) NOT NULL DEFAULT 0  -- 是否已人工复核
--   risk_event.reviewed_by       BIGINT NULL                    -- 复核人 user.id
--   risk_event.reviewed_at       DATETIME NULL                  -- 复核时间
--   risk_event.review_conclusion VARCHAR(200) NULL              -- 复核结论
--
-- 背景：REVIEW 决策只代表“待人工复核”，此前没有落库字段，统计里的“待复核数”
-- 只能按 decision=REVIEW 计算，复核后无法减少。补齐字段后：
--   pendingReviewCount = decision=REVIEW AND reviewed=0
--   reviewedCount      = reviewed=1
--
-- 幂等：先探测 information_schema，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_risk_event_review.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `risk_event` ADD COLUMN `reviewed` TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''是否已人工复核：1=已复核；0=待复核（历史数据默认 0）'' AFTER `decision`',
  'SELECT ''skip risk_event.reviewed exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'risk_event' AND COLUMN_NAME = 'reviewed');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `risk_event` ADD COLUMN `reviewed_by` BIGINT DEFAULT NULL COMMENT ''复核人 user.id'' AFTER `reviewed`',
  'SELECT ''skip risk_event.reviewed_by exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'risk_event' AND COLUMN_NAME = 'reviewed_by');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `risk_event` ADD COLUMN `reviewed_at` DATETIME DEFAULT NULL COMMENT ''人工复核时间'' AFTER `reviewed_by`',
  'SELECT ''skip risk_event.reviewed_at exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'risk_event' AND COLUMN_NAME = 'reviewed_at');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `risk_event` ADD COLUMN `review_conclusion` VARCHAR(200) DEFAULT NULL COMMENT ''人工复核结论（最多 200 字）'' AFTER `reviewed_at`',
  'SELECT ''skip risk_event.review_conclusion exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'risk_event' AND COLUMN_NAME = 'review_conclusion');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 统计“待复核数”会按 decision + reviewed 过滤，补组合索引
SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `risk_event` ADD INDEX `idx_decision_reviewed_time` (`decision`, `reviewed`, `created_at`)',
  'SELECT ''skip idx_decision_reviewed_time exists''')
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'risk_event' AND INDEX_NAME = 'idx_decision_reviewed_time');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
