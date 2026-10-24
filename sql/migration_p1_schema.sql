-- ============================================================
-- P1 采购模块增强迁移脚本
-- 涉及：商品成本价、采购单批次/保质期、供应商重名唯一
-- 执行顺序：先校验（下方 SELECT）再执行 ALTER
-- ============================================================

-- 0) 预检：供应商是否存在同商家重名（若有需先手工去重，否则唯一索引建不上）
-- SELECT merchant_id, name, COUNT(*) c FROM supplier GROUP BY merchant_id, name HAVING c > 1;

-- 1) 商品增加移动加权平均成本价（采购入库时更新，毛利/库存金额计算基础）
ALTER TABLE `product`
  ADD COLUMN `cost_price` decimal(10,2) DEFAULT NULL COMMENT '移动加权平均成本价（采购入库时更新）' AFTER `price`;

-- 2) 采购单增加批次/保质期字段（生鲜批次级 FIFO 与临期精度）
ALTER TABLE `purchase_order`
  ADD COLUMN `batch_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '批次号' AFTER `unit_price`,
  ADD COLUMN `produced_at` datetime DEFAULT NULL COMMENT '生产/采摘日期（批次级）' AFTER `batch_no`,
  ADD COLUMN `expires_at` datetime DEFAULT NULL COMMENT '到期日期（批次级保质期，驱动临期预警）' AFTER `produced_at`;

-- 3) 供应商增加「商家内名称唯一」约束（防止重名档案、删除前需校验采购引用）
ALTER TABLE `supplier`
  ADD UNIQUE KEY `uk_merchant_name` (`merchant_id`, `name`);
