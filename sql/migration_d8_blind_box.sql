-- D8 惜食盲盒：临期商品打包低价出售（损耗治理用户侧新形态）
CREATE TABLE IF NOT EXISTS `blind_box` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `merchant_id` BIGINT NOT NULL,
  `title` VARCHAR(60) NOT NULL,
  `description` VARCHAR(200) DEFAULT NULL,
  `price` DECIMAL(10,2) NOT NULL,
  `original_total` DECIMAL(10,2) NOT NULL,
  `stock` INT NOT NULL DEFAULT 0,
  `cover_image` VARCHAR(255) DEFAULT NULL,
  `status` TINYINT NOT NULL DEFAULT 1 COMMENT '1 在售 0 下架',
  `created_at` DATETIME DEFAULT NULL,
  `updated_at` DATETIME DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_bb_merchant` (`merchant_id`),
  KEY `idx_bb_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='惜食盲盒';

CREATE TABLE IF NOT EXISTS `blind_box_item` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `box_id` BIGINT NOT NULL,
  `product_id` BIGINT NOT NULL,
  `product_name` VARCHAR(100) NOT NULL,
  `price` DECIMAL(10,2) NOT NULL,
  `quantity` INT NOT NULL DEFAULT 1,
  PRIMARY KEY (`id`),
  KEY `idx_bbi_box` (`box_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='惜食盲盒内含商品';
