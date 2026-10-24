-- 供应商主体一致性核验四要素补齐：法定代表人、开户行
-- 幂等：MySQL 8 无 ADD COLUMN IF NOT EXISTS，逐列查 information_schema 后再 ALTER
USE fresh_ecommerce;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'legal_representative') = 0,
    'ALTER TABLE supplier ADD COLUMN legal_representative VARCHAR(50) NULL COMMENT ''法定代表人'' AFTER credit_code', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'bank_name') = 0,
    'ALTER TABLE supplier ADD COLUMN bank_name VARCHAR(100) NULL COMMENT ''开户行（供应商主体一致性核验四要素之二）'' AFTER legal_representative', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
