-- ============================================================
-- 商品搜索 FULLTEXT 全文索引（维度5 进阶）
-- ngram 分词器支持中文；幂等：索引不存在时才创建。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_fulltext.sql
-- ============================================================

USE fresh_ecommerce;

DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS add_ft_index_if_not_exists()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = 'fresh_ecommerce'
          AND TABLE_NAME = 'product'
          AND INDEX_NAME = 'ft_product_name_sub'
    ) THEN
        ALTER TABLE product ADD FULLTEXT INDEX ft_product_name_sub (name, subtitle) WITH PARSER ngram;
    END IF;
END$$
DELIMITER ;

CALL add_ft_index_if_not_exists();
DROP PROCEDURE IF EXISTS add_ft_index_if_not_exists;
