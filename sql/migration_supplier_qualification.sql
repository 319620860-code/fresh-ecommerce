-- 供应商资质与准入校验（软著/上架必备的「供应商主体可信」能力）
-- 幂等：MySQL 8 无 ADD COLUMN IF NOT EXISTS，逐列查 information_schema 后再 ALTER
USE fresh_ecommerce;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'credit_code') = 0,
    'ALTER TABLE supplier ADD COLUMN credit_code VARCHAR(32) NULL COMMENT ''统一社会信用代码''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'license_no') = 0,
    'ALTER TABLE supplier ADD COLUMN license_no VARCHAR(64) NULL COMMENT ''营业执照编号''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'license_expiry') = 0,
    'ALTER TABLE supplier ADD COLUMN license_expiry DATE NULL COMMENT ''营业执照有效期''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'food_license_no') = 0,
    'ALTER TABLE supplier ADD COLUMN food_license_no VARCHAR(64) NULL COMMENT ''食品经营许可证编号''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'food_license_expiry') = 0,
    'ALTER TABLE supplier ADD COLUMN food_license_expiry DATE NULL COMMENT ''食品经营许可证有效期''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql = IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'supplier' AND COLUMN_NAME = 'qualification_status') = 0,
    'ALTER TABLE supplier ADD COLUMN qualification_status VARCHAR(16) NOT NULL DEFAULT ''UNVERIFIED'' COMMENT ''资质状态：UNVERIFIED-待完善 VERIFIED-已核验 EXPIRED-已过期''', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

ALTER TABLE supplier COMMENT = '供应商档案（含资质与准入校验）';
