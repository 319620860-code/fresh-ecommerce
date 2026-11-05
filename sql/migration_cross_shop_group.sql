-- =====================================================================
-- 跨店合单支付：订单组（一笔支付宝交易覆盖一组店铺订单）
-- 内容：
--   1) order 增 group_no（订单所属组号；单店铺订单回填为自身订单号）
--   2) payment 增 group_no（组支付单标记，out_trade_no 与组号一致）
--   3) 新建 order_group（组账单：金额汇总 + 组级状态，组级 CAS 的唯一载体）
-- 脚本可重复执行（加列/加索引均先判定存在性）。
-- MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS，故沿用仓库既有存储过程写法。
-- =====================================================================

DROP PROCEDURE IF EXISTS add_col_if_not_exists_gs;
DELIMITER $$
CREATE PROCEDURE add_col_if_not_exists_gs(IN p_table VARCHAR(64), IN p_col VARCHAR(64), IN p_def VARCHAR(500))
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = p_table AND column_name = p_col) THEN
    SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_col, '` ', p_def);
    PREPARE s FROM @ddl;
    EXECUTE s;
    DEALLOCATE PREPARE s;
  END IF;
END$$
DELIMITER ;

DROP PROCEDURE IF EXISTS add_idx_if_not_exists_gs;
DELIMITER $$
CREATE PROCEDURE add_idx_if_not_exists_gs(IN p_table VARCHAR(64), IN p_idx VARCHAR(64), IN p_cols VARCHAR(200))
BEGIN
  IF NOT EXISTS (SELECT 1 FROM information_schema.statistics
                 WHERE table_schema = DATABASE() AND table_name = p_table AND index_name = p_idx) THEN
    SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD INDEX `', p_idx, '` (', p_cols, ')');
    PREPARE s FROM @ddl;
    EXECUTE s;
    DEALLOCATE PREPARE s;
  END IF;
END$$
DELIMITER ;

-- 1) 订单归属组号
CALL add_col_if_not_exists_gs('order', 'group_no',
  'varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT ''订单组号（跨店合单；单店铺订单=自身订单号）''');
CALL add_idx_if_not_exists_gs('order', 'idx_group_no', '`group_no`');

-- 2) 支付单的组号（组支付时 pay_no 与 group_no 相同，即 out_trade_no 用组号）
CALL add_col_if_not_exists_gs('payment', 'group_no',
  'varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT ''订单组号（组支付单非空）''');
CALL add_idx_if_not_exists_gs('payment', 'idx_group_no', '`group_no`');

-- 3) 组账单表
CREATE TABLE IF NOT EXISTS `order_group` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `group_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '组号（唯一业务单号，同时作为支付宝 out_trade_no）',
  `user_id` bigint NOT NULL COMMENT '下单用户 user.id',
  `merchant_count` int NOT NULL DEFAULT '1' COMMENT '组内店铺数',
  `total_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '组内商品总金额（会员价合计）',
  `freight_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '运费合计（按店铺分别计算后求和）',
  `coupon_discount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '优惠券抵扣合计',
  `member_discount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '会员折扣合计（统计口径）',
  `points_used` int NOT NULL DEFAULT '0' COMMENT '使用积分合计',
  `points_discount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '积分抵扣合计',
  `discount_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '总优惠 = 券 + 会员 + 积分',
  `pay_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '组实付 = 商品总额 + 运费 - 优惠',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED-待支付 PAID-已支付 CLOSED-已关闭（整组回滚）',
  `pay_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '组支付单号（= group_no）',
  `close_reason` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '关闭原因（整组回滚/超时）',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '订单备注',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_group_no` (`group_no`),
  KEY `idx_user_time` (`user_id`,`create_time`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单组（跨店合单支付账单）';

-- 4) 存量回填：历史订单均为单店铺单，group_no 回填为自身订单号（组级链路对单店铺同样成立）
UPDATE `order` SET `group_no` = `order_no` WHERE `group_no` IS NULL;

DROP PROCEDURE IF EXISTS add_col_if_not_exists_gs;
DROP PROCEDURE IF EXISTS add_idx_if_not_exists_gs;

-- =====================================================================
-- 回滚（可执行）：
--   0) 先备份：CREATE TABLE order_group_bak LIKE order_group; INSERT INTO order_group_bak SELECT * FROM order_group;
--             ALTER TABLE `order` ADD COLUMN group_no_bak VARCHAR(32) NULL; UPDATE `order` SET group_no_bak = group_no;
--;
--   1) DROP TABLE IF EXISTS `order_group`;
--   2) ALTER TABLE `payment` DROP INDEX `idx_group_no`, DROP COLUMN `group_no`;
--;
--   3) ALTER TABLE `order` DROP INDEX `idx_group_no`, DROP COLUMN `group_no`;
--;
-- 说明：回滚只丢弃「新增的组号/组账单」数据，不动订单、支付单、商品、资金任何既有字段与记录。
-- =====================================================================
