-- D9 绿色账本：惜食（临期折扣成交）减碳记录与绿积分发放（主创新损耗治理的量化账本）
CREATE TABLE IF NOT EXISTS `green_ledger` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NOT NULL,
  `order_id` BIGINT NOT NULL,
  `order_no` VARCHAR(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `merchant_id` BIGINT DEFAULT NULL,
  `items_count` INT NOT NULL DEFAULT 0,
  `weight_kg` DECIMAL(10,3) NOT NULL DEFAULT 0,
  `co2_kg` DECIMAL(10,3) NOT NULL DEFAULT 0,
  `points` INT NOT NULL DEFAULT 0,
  `created_at` DATETIME DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_green_order` (`order_no`),
  KEY `idx_green_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='绿色账本：临期成交减碳记录';
