-- 店铺宣传页配置（进店链接 / 页尾二维码 / 分槽宣传图）
-- 幂等迁移：可重复执行
CREATE TABLE IF NOT EXISTS `merchant_promo` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `link` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '进店链接（http/https/weixin）',
  `qr_file` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '页尾二维码文件名（upload.dir/promo 下）',
  `imgs_json` text COLLATE utf8mb4_unicode_ci COMMENT '分槽宣传图 JSON：slot -> {file, updatedAt}',
  `updated_at` datetime DEFAULT NULL COMMENT '最近更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_promo_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='店铺宣传页配置';
