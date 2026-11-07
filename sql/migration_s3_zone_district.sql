-- ============================================================
-- P1-S3 区县覆盖结构化
--   1) delivery_zone 增列：province（省）、district（区县，多个用英文逗号分隔）
--   2) uk(city,district)：同一城市同一区县配置只允许一行（NULL 不受限，兼容存量文本区域）
--   3) 存量省份按城市回填；存量 district 保持 NULL，由 zone_name 文本解析兼容回退（legacy）
-- 幂等：ALTER 前判断列/索引是否存在，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_s3_zone_district.sql
-- ============================================================

SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- delivery_zone.province ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'delivery_zone'
            AND COLUMN_NAME = 'province');
SET @sql = IF(@s = 0,
    'ALTER TABLE delivery_zone ADD COLUMN province VARCHAR(50) DEFAULT NULL COMMENT ''覆盖省份（如：四川省）'' AFTER city',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- delivery_zone.district ----------
SET @s = (SELECT COUNT(*) FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'delivery_zone'
            AND COLUMN_NAME = 'district');
SET @sql = IF(@s = 0,
    'ALTER TABLE delivery_zone ADD COLUMN district VARCHAR(200) DEFAULT NULL COMMENT ''覆盖区县（多个用英文逗号分隔；NULL 表示沿用 zone_name 文本解析）'' AFTER province',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- uk_city_district ----------
SET @s = (SELECT COUNT(*) FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = 'fresh_ecommerce' AND TABLE_NAME = 'delivery_zone'
            AND INDEX_NAME = 'uk_city_district');
SET @sql = IF(@s = 0,
    'ALTER TABLE delivery_zone ADD UNIQUE KEY uk_city_district (city, district)',
    'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------- 存量省份回填（只补空值，不覆盖人工维护） ----------
UPDATE delivery_zone
SET province = CASE
    WHEN city IN ('成都', '成都市') THEN '四川省'
    WHEN city IN ('北京', '北京市') THEN '北京市'
    WHEN city IN ('上海', '上海市') THEN '上海市'
    WHEN city IN ('重庆', '重庆市') THEN '重庆市'
    WHEN city IN ('天津', '天津市') THEN '天津市'
    WHEN city IN ('广州', '广州市', '深圳', '深圳市', '东莞', '东莞市', '佛山', '佛山市') THEN '广东省'
    WHEN city IN ('杭州', '杭州市', '宁波', '宁波市', '温州', '温州市') THEN '浙江省'
    WHEN city IN ('南京', '南京市', '苏州', '苏州市', '无锡', '无锡市') THEN '江苏省'
    WHEN city IN ('武汉', '武汉市') THEN '湖北省'
    WHEN city IN ('长沙', '长沙市') THEN '湖南省'
    WHEN city IN ('西安', '西安市') THEN '陕西省'
    WHEN city IN ('郑州', '郑州市') THEN '河南省'
    WHEN city IN ('青岛', '青岛市', '济南', '济南市') THEN '山东省'
    WHEN city IN ('沈阳', '沈阳市', '大连', '大连市') THEN '辽宁省'
    WHEN city IN ('厦门', '厦门市', '福州', '福州市') THEN '福建省'
    WHEN city IN ('合肥', '合肥市') THEN '安徽省'
    WHEN city IN ('昆明', '昆明市') THEN '云南省'
    WHEN city IN ('南宁', '南宁市') THEN '广西壮族自治区'
    ELSE province
END
WHERE province IS NULL OR province = '';
