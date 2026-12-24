-- ============================================================
-- B2C 生鲜电商平台 - 数据库设计（fresh_ecommerce）
-- 覆盖：用户端 / 商家管理端 / 平台管理端 三大模块
-- 特点：新鲜度分级、临期折扣、冷链温区、库存预警、销量预测、会员积分、优惠券、行为推荐、SLA 告警
--
-- 说明：本文件为「完整版建表脚本」，已合并全部 sql/migration_*.sql 的增量变更
--       （新表、新列、新索引），全新机器执行本文件即可得到与演示库一致的结构。
--       由 packaging/make_schema.py 从运行库导出，请勿手工增删列后忘记同步。
-- 引擎统一 InnoDB，字符集 utf8mb4
-- ============================================================
--
-- ⚠ 危险：本文件含 USE fresh_ecommerce，导入时会忽略命令行指定的库名！
--    `mysql ... < sql/schema.sql` 会直接对 fresh_ecommerce 执行全部表的
--    DROP TABLE + CREATE TABLE（清空业务数据），即使命令行写的是别的库。
--    要在其它库（隔离库/测试库）建结构，必须先把库名改写成目标库再导入：
--      sed 's/fresh_ecommerce/<目标库>/g' sql/schema.sql > /tmp/schema_target.sql
--      grep -nE '^(CREATE DATABASE|USE )' /tmp/schema_target.sql   # 确认已替换
--    2026-10-28 曾因直接导入本文件把演示主库清空，只能靠备份恢复。

CREATE DATABASE IF NOT EXISTS fresh_ecommerce
    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE fresh_ecommerce;

-- ---------- 1. 用户表（消费者/商家/管理员统一账号体系） ----------
DROP TABLE IF EXISTS `user`;
CREATE TABLE `user` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `username` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '登录用户名，唯一',
  `password` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'BCrypt 加密密码',
  `nickname` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '昵称/显示名',
  `phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '手机号',
  `email` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '邮箱',
  `avatar` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '头像 URL',
  `role` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'USER' COMMENT '角色：USER-消费者 MERCHANT-商家 ADMIN-平台管理员',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1-正常 0-禁用',
  `deactivated_at` datetime DEFAULT NULL COMMENT '注销时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '注册时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `points` bigint NOT NULL DEFAULT '0' COMMENT '积分余额',
  `growth` int NOT NULL DEFAULT '0' COMMENT '会员成长值',
  `member_level_id` bigint NOT NULL DEFAULT '1' COMMENT '会员等级 member_level.id',
  `paid_level_id` bigint DEFAULT NULL COMMENT '卡密激活的付费会员等级 member_level.id（NULL=非付费会员）',
  `member_expire_at` datetime DEFAULT NULL COMMENT '付费会员到期时间；生效判断= paid_level_id 非空 AND member_expire_at > NOW()',
  `payment_channel` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '默认支付渠道：ALIPAY/WECHAT/UNIONPAY（NULL=跟随系统默认）',
  `payment_auto_pay` tinyint NOT NULL DEFAULT '0' COMMENT '是否免密自动发起支付：1-是 0-否',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户表';

-- ---------- 2. 商家/店铺表 ----------
DROP TABLE IF EXISTS `merchant`;
CREATE TABLE `merchant` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '关联 user.id（商家账号）',
  `shop_name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '店铺名称',
  `logo` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '店铺 Logo',
  `description` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '店铺简介',
  `contact_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '联系人',
  `contact_phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '联系电话',
  `address` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '店铺地址',
  `cold_chain_certified` tinyint NOT NULL DEFAULT '0' COMMENT '是否具备冷链资质：1-是 0-否',
  `half_hour_enabled` tinyint NOT NULL DEFAULT '0' COMMENT '是否开通半小时达',
  `business_start` time DEFAULT '08:00:00' COMMENT '半小时达营业开始',
  `business_end` time DEFAULT '22:00:00' COMMENT '半小时达营业结束',
  `latitude` decimal(9,6) DEFAULT NULL COMMENT '闂ㄥ簵绾?害锛堝湴鐞嗗洿鏍?楠戞墜璋冨害锛岃?鏂?.4锛',
  `longitude` decimal(9,6) DEFAULT NULL COMMENT '闂ㄥ簵缁忓害',
  `delivery_radius_km` decimal(6,2) DEFAULT NULL COMMENT '閰嶉?鍗婂緞(km)锛氭敹璐у湴鍧?秴鍑哄垯琚?湴鐞嗗洿鏍忔嫤鎴',
  `audit_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT '审核状态：PENDING-待审核 APPROVED-通过 REJECTED-驳回',
  `audit_remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '审核备注',
  `balance` decimal(14,2) NOT NULL DEFAULT '0.00' COMMENT '可提现余额',
  `frozen_balance` decimal(14,2) NOT NULL DEFAULT '0.00' COMMENT '提现冻结额',
  `withdraw_account` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '提现收款支付宝账号（登录账号或2088用户ID）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `delivery_channel` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'SELF' COMMENT '配送运力渠道：SELF-自有运力 PLATFORM-平台运力(达达模拟)',
  `withdraw_account_changed_at` datetime DEFAULT NULL COMMENT '提现收款账号最近变更时间（变更冷却期依据）',
  `store_format` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '门店业态：SUPERMARKET-超市 LIFE-生活',
  `offline_start` time DEFAULT NULL COMMENT '线下营业开始（到店时段，与线上时段独立）',
  `offline_end` time DEFAULT NULL COMMENT '线下营业结束（到店时段，与线上时段独立）',
  `coord_status` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'UNKNOWN' COMMENT '坐标状态：OK/SWAPPED/MISSING/OUT_OF_RANGE',
  `data_checked_at` datetime DEFAULT NULL COMMENT '最近一次主数据质量校验时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_id` (`user_id`),
  KEY `idx_audit_status` (`audit_status`),
  CONSTRAINT `chk_offline_hours_pair` CHECK ((((`offline_start` is null) and (`offline_end` is null)) or ((`offline_start` is not null) and (`offline_end` is not null) and (`offline_start` < `offline_end`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商家/店铺表';

-- ---------- 3. 商品分类表 ----------
DROP TABLE IF EXISTS `category`;
CREATE TABLE `category` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '分类名称（如：时令水果/肉禽蛋品/海鲜水产/冷冻面点）',
  `parent_id` bigint NOT NULL DEFAULT '0' COMMENT '父分类 ID，0 表示一级分类',
  `icon` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '分类图标',
  `sort` int NOT NULL DEFAULT '0' COMMENT '排序，越小越靠前',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_parent` (`parent_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品分类表';

-- ---------- 4. 商品表（含生鲜特色字段） ----------
DROP TABLE IF EXISTS `product`;
CREATE TABLE `product` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '所属商家 merchant.id',
  `category_id` bigint NOT NULL COMMENT '所属分类 category.id',
  `name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '商品名称',
  `subtitle` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '副标题/卖点',
  `main_image` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '主图',
  `images` varchar(1000) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '图集，逗号分隔',
  `price` decimal(10,2) NOT NULL COMMENT '售价',
  `cost_price` decimal(10,2) DEFAULT NULL COMMENT '绉诲姩鍔犳潈骞冲潎鎴愭湰浠凤紙閲囪喘鍏ュ簱鏃舵洿鏂帮級',
  `original_price` decimal(10,2) DEFAULT NULL COMMENT '原价（划线价）',
  `stock` int NOT NULL DEFAULT '0' COMMENT '库存',
  `unit` varchar(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT '份' COMMENT '计量单位：份/斤/盒/袋',
  `origin_place` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '产地',
  `shelf_life_days` int DEFAULT NULL COMMENT '保质期天数（生鲜关键字段）',
  `production_date` date DEFAULT NULL COMMENT '生产/采摘日期',
  `expiry_date` date DEFAULT NULL COMMENT '到期日期（临期折扣计算依据）',
  `freshness_level` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'FRESH' COMMENT '新鲜度分级：FRESH-生鲜 COLD-冰鲜 FROZEN-冷冻',
  `cold_chain_required` tinyint NOT NULL DEFAULT '0' COMMENT '是否必须冷链运输：1-是 0-否',
  `temp_zone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '瀛樺偍娓╁尯锛堣?鏂?.3澶氭俯鍖猴級锛欳OLD-鍐疯棌0~4鈩?FROZEN-鍐峰喕鈮?18鈩?NORMAL-甯告俯 AMBIENT',
  `sales` int NOT NULL DEFAULT '0' COMMENT '销量',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '上架状态：1-上架 0-下架',
  `description` text CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci COMMENT '商品详情',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `alert_threshold` int NOT NULL DEFAULT '10' COMMENT '库存预警阈值：库存低于该值触发预警',
  `spec_weight` int DEFAULT NULL COMMENT '规格重量（克）',
  `weight_tolerance` decimal(5,4) DEFAULT NULL COMMENT '允许偏差率（如0.05=5%），缺重在该范围内视为正常损耗，无需补差',
  `quality_report_url` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '质检报告图片 URL（D3 品质可视化）',
  `quality_report_name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '质检报告名称',
  `serving_tag` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '份量标签（D6）：SMALL-一人份 FAMILY-家庭装',
  `fulfillment_mode` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'HOLD' COMMENT '履约模式：HOLD-平台持库 DROPSHIP-产地直发（零库存现采现发，下单即向供应商下发采购单）',
  PRIMARY KEY (`id`),
  KEY `idx_category` (`category_id`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_status` (`status`),
  KEY `idx_sales` (`sales`),
  KEY `idx_serving_tag` (`serving_tag`),
  FULLTEXT KEY `ft_product_name_sub` (`name`,`subtitle`) /*!50100 WITH PARSER `ngram` */ 
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品表';

-- ---------- 5. 收货地址表（含冷链区域标记） ----------
DROP TABLE IF EXISTS `address`;
CREATE TABLE `address` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `receiver` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '收货人',
  `phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '收货电话',
  `province` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '省',
  `city` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '市',
  `district` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '区/县',
  `detail` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '详细地址',
  `is_default` tinyint NOT NULL DEFAULT '0' COMMENT '是否默认地址：1-是 0-否',
  `in_cold_zone` tinyint NOT NULL DEFAULT '0' COMMENT '是否位于冷链配送覆盖区域：1-是 0-否',
  `latitude` decimal(9,6) DEFAULT NULL COMMENT '鏀惰揣鍦板潃绾?害锛堝湴鐞嗗洿鏍?楠戞墜璋冨害锛岃?鏂?.4锛',
  `longitude` decimal(9,6) DEFAULT NULL COMMENT '鏀惰揣鍦板潃缁忓害',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `unlocatable` tinyint NOT NULL DEFAULT '0' COMMENT '是否无法定位·申请人工可配送豁免：1-是 0-否',
  PRIMARY KEY (`id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='收货地址表';

-- ---------- 6. 配送区域表（冷链能力配置） ----------
DROP TABLE IF EXISTS `delivery_zone`;
CREATE TABLE `delivery_zone` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `zone_name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '区域名称（如：成都市主城区）',
  `city` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '覆盖城市',
  `province` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '覆盖省份（如：四川省）',
  `district` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '覆盖区县（多个用英文逗号分隔；NULL 表示沿用 zone_name 文本解析）',
  `cold_chain_supported` tinyint NOT NULL DEFAULT '0' COMMENT '是否支持冷链配送：1-是 0-否',
  `half_hour_supported` tinyint NOT NULL DEFAULT '0' COMMENT '是否支持半小时达',
  `delivery_fee` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '配送费',
  `min_order_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '起送金额',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_city_district` (`city`,`district`),
  KEY `idx_city` (`city`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='配送区域表';

-- ---------- 7. 购物车表 ----------
DROP TABLE IF EXISTS `cart_item`;
CREATE TABLE `cart_item` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '数量',
  `checked` tinyint NOT NULL DEFAULT '1' COMMENT '是否选中结算：1-选中 0-未选中',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_product` (`user_id`,`product_id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='购物车表';

-- ---------- 8. 订单主表 ----------
DROP TABLE IF EXISTS `order`;
CREATE TABLE `order` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '订单编号（唯一，业务单号）',
  `group_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '订单组号（跨店合单；单店铺订单=自身订单号）',
  `user_id` bigint NOT NULL COMMENT '下单用户 user.id',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `address_id` bigint DEFAULT NULL COMMENT '鏀惰揣鍦板潃 id锛堥厤閫佸湴鍥剧敤锛',
  `total_amount` decimal(10,2) NOT NULL COMMENT '商品总金额',
  `freight_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '运费',
  `pay_amount` decimal(10,2) NOT NULL COMMENT '实付金额 = 商品总金额 + 运费 - 优惠',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED-待支付 PAID-已支付 SHIPPED-已发货 DELIVERED-已收货 COMPLETED-已完成 CANCELLED-已取消 REFUNDING-退款中',
  `delivery_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'NORMAL' COMMENT '配送方式：NORMAL-普通 COLD_CHAIN-冷链',
  `delivery_mode` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'STANDARD' COMMENT 'STANDARD-标准 HALF_HOUR-半小时达',
  `delivery_reason_code` varchar(24) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '半小时达不可达原因码：NO_COORD-缺坐标 OUT_OF_RADIUS-超半径 CITY_UNSUPPORTED-城市不支持 DISTRICT_UNSUPPORTED-区县冷链未覆盖 OFF_HOURS-非营业时段 NO_RIDER-无可用运力；NULL=未降级或历史订单',
  `capacity_risk` tinyint NOT NULL DEFAULT '0' COMMENT '运力风险标记：1=已承诺半小时达但当前无可派运力；0=正常/已恢复',
  `capacity_risk_reason` varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '运力风险原因码（NO_RIDER=无可派运力）；恢复时置 NULL',
  `capacity_risk_at` datetime DEFAULT NULL COMMENT '最近一次进入运力风险的时间；恢复后保留',
  `capacity_risk_handled_at` datetime DEFAULT NULL COMMENT '运力风险处置时间；非空即移出风险清单',
  `capacity_risk_handled_action` varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '处置动作：ASSIGN_RIDER/CONTACT_MERCHANT/MARK_HANDLED',
  `capacity_risk_handled_remark` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '运力风险处置备注',
  `capacity_risk_contacted_at` datetime DEFAULT NULL COMMENT '最近一次联系商家的时间',
  `expected_arrival_time` datetime DEFAULT NULL COMMENT '预计送达时间',
  `delivery_distance_km` decimal(8,2) DEFAULT NULL COMMENT '閰嶉?鐩寸嚎璺濈?(km)锛氶棬搴椻啋鏀惰揣鍦板潃',
  `eta_minutes` int DEFAULT NULL COMMENT '棰勮?閫佽揪鏃堕暱(鍒嗛挓)锛氱畝鍖朎TA',
  `rider_id` bigint DEFAULT NULL COMMENT '璋冨害楠戞墜 id锛堝氨杩戝尮閰嶏級',
  `rider_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '璋冨害楠戞墜鍚嶇О',
  `receiver_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '收货人（地址快照）',
  `receiver_phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '收货电话（快照）',
  `receiver_address` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '完整收货地址（快照，防地址修改影响历史订单）',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '订单备注',
  `pay_time` datetime DEFAULT NULL COMMENT '支付时间',
  `ship_time` datetime DEFAULT NULL COMMENT '发货时间',
  `receive_time` datetime DEFAULT NULL COMMENT '收货时间',
  `cancel_reason` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '取消原因（超时未支付/用户取消）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `order_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'NORMAL' COMMENT '订单类型：NORMAL-普通 SECKILL-秒杀 PRESALE-预售',
  `expected_delivery_time` datetime DEFAULT NULL COMMENT '预计发货时间（预售单）',
  `delivery_date` date DEFAULT NULL COMMENT '鏈熸湜閰嶉?鏃ユ湡锛坣ull=灏藉揩閫佽揪锛',
  `delivery_slot` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '鏈熸湜閰嶉?鏃舵?锛屽? 09:00-11:00锛坣ull=涓嶉檺锛',
  `coupon_id` bigint DEFAULT NULL COMMENT '使用的优惠券 user_coupon.id',
  `coupon_discount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '优惠券抵扣金额',
  `member_discount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '会员折扣抵扣金额',
  `points_used` int NOT NULL DEFAULT '0' COMMENT '使用的积分数量',
  `points_discount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '积分抵扣金额',
  `discount_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '总优惠金额 = 会员+优惠券+积分',
  `coupon_ids` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '使用的多张优惠券 user_coupon.id，逗号分隔',
  `refund_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'NONE' COMMENT '退款状态：NONE-无退款 APPLIED-已申请 APPROVED-已同意(执行中) REJECTED-已驳回 REFUNDED-已退款',
  `refund_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '退款单号',
  `refund_reason` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '退款原因（用户填写）',
  `refund_amount` decimal(10,2) DEFAULT NULL COMMENT '退款金额（实付金额快照）',
  `refund_time` datetime DEFAULT NULL COMMENT '退款完成时间',
  `refund_audit_remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '商家审核备注',
  `partial_refund_amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '已部分退款累计额',
  `refund_apply_time` datetime DEFAULT NULL COMMENT '退款申请时间',
  `waybill_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '冷链运单号（仅冷链订单）',
  `fulfillment_mode` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'HOLD' COMMENT '履约模式：HOLD-持库（本地现货/半小时达） DROPSHIP-产地直发（跳过平台库存扣减）',
  `delivery_channel` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '配送渠道快照：SELF-自有运力 PLATFORM-平台运力（NULL=历史单按 SELF）',
  `platform_ship_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '平台运单号（平台运力渠道）',
  `platform_rider` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '平台骑手（姓名+电话快照）',
  `traffic_source` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '站外投放渠道短码（?src= 经 X-Traffic-Source 落库；NULL=自然流量或历史单）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_no` (`order_no`),
  KEY `idx_user` (`user_id`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_status` (`status`),
  KEY `idx_created` (`created_at`),
  KEY `idx_status_created` (`status`,`created_at`),
  KEY `idx_user_created` (`user_id`,`created_at`),
  KEY `idx_group_no` (`group_no`),
  KEY `idx_delivery_eligibility` (`delivery_mode`,`delivery_reason_code`,`created_at`),
  KEY `idx_order_capacity_risk` (`capacity_risk`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单主表';

-- ---------- 9. 订单明细表 ----------
DROP TABLE IF EXISTS `order_item`;
CREATE TABLE `order_item` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `spec_id` bigint DEFAULT NULL COMMENT '规格 product_spec.id（快照；空=未选规格）',
  `spec_name` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '规格名（快照）',
  `spec_weight` int DEFAULT NULL COMMENT '规格标重（克，快照）',
  `product_name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '商品名称（快照）',
  `product_image` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '商品主图（快照）',
  `price` decimal(10,2) NOT NULL COMMENT '成交单价（快照）',
  `discount_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '本行优惠抵扣合计（会员价+临期+券+秒杀，不含积分）',
  `promo_type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'NONE' COMMENT '主驱动优惠类型：NONE/MEMBER/COUPON/SECKILL/NEAR_EXPIRY',
  `promo_ref_id` bigint DEFAULT NULL COMMENT '来源单据 id：NEAR_EXPIRY→discount_reminder.id，COUPON→user_coupon.id',
  `quantity` int NOT NULL COMMENT '数量',
  `freshness_level` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '新鲜度分级（快照）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `actual_weight` int DEFAULT NULL COMMENT '拣货实重（克），由商家在拣货/称重环节录入',
  PRIMARY KEY (`id`),
  KEY `idx_order` (`order_id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_promo_type` (`promo_type`),
  KEY `idx_spec` (`spec_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单明细表';

-- ---------- 10. 支付单表 ----------
DROP TABLE IF EXISTS `payment`;
CREATE TABLE `payment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `pay_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '支付单号（唯一）',
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `user_id` bigint DEFAULT NULL COMMENT '支付/赔付归属用户 user.id',
  `channel` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'MOCK' COMMENT '支付渠道：MOCK-模拟 WECHAT-微信 ALIPAY-支付宝',
  `amount` decimal(10,2) NOT NULL COMMENT '支付金额',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待支付 SUCCESS-成功 FAILED-失败 REFUNDED-已退款',
  `mock` tinyint NOT NULL DEFAULT '1' COMMENT '是否模拟支付：1-是（演示用）0-真实渠道',
  `transaction_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '第三方交易号',
  `code_url` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '扫码支付二维码链接',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `paid_at` datetime DEFAULT NULL COMMENT '支付完成时间',
  `refund_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '退款单号（与 order.refund_no 一致）',
  `refund_amount` decimal(10,2) DEFAULT NULL COMMENT '退款金额',
  `refund_time` datetime DEFAULT NULL COMMENT '退款完成时间',
  `group_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '订单组号（组支付单非空）',
  `pending_key` varchar(40) COLLATE utf8mb4_unicode_ci GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'PENDING') then if(((`group_no` is null) or (`group_no` = _utf8mb4'')),concat(_utf8mb4'O',`order_id`),concat(_utf8mb4'G',`group_no`)) else NULL end)) VIRTUAL COMMENT 'PENDING 唯一键：单店 O+order_id / 合单 G+group_no；非 PENDING 为 NULL',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_pay_no` (`pay_no`),
  UNIQUE KEY `uk_payment_pending` (`pending_key`),
  KEY `idx_order` (`order_id`),
  KEY `idx_status` (`status`),
  KEY `idx_group_no` (`group_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='支付单表';

-- ---------- 11. 秒杀活动表 ----------
DROP TABLE IF EXISTS `seckill_activity`;
CREATE TABLE `seckill_activity` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `title` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '活动标题',
  `product_id` bigint NOT NULL COMMENT '秒杀商品 product.id',
  `seckill_price` decimal(10,2) NOT NULL COMMENT '秒杀价',
  `seckill_stock` int NOT NULL COMMENT '秒杀库存',
  `initial_stock` int DEFAULT NULL COMMENT '投放初始库存（对账基线；首次对账自动回填）',
  `limit_per_user` int NOT NULL DEFAULT '1' COMMENT '每人限购数量',
  `start_time` datetime NOT NULL COMMENT '开始时间',
  `end_time` datetime NOT NULL COMMENT '结束时间',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1-启用 0-停用',
  `source` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '活动来源：solar-term-节气推荐采纳；NULL-商家自建或种子',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_time` (`start_time`,`end_time`),
  KEY `idx_product` (`product_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='秒杀活动表';

-- ---------- 12. 秒杀订单表（防超卖/防重复购买） ----------
DROP TABLE IF EXISTS `seckill_order`;
CREATE TABLE `seckill_order` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `activity_id` bigint NOT NULL COMMENT '秒杀活动 seckill_activity.id',
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `order_id` bigint DEFAULT NULL COMMENT '关联订单 order.id（下单成功后回填）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_activity_user_order` (`activity_id`,`user_id`,`order_id`),
  KEY `idx_user` (`user_id`),
  KEY `idx_activity_user` (`activity_id`,`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='秒杀订单表（唯一约束防同一用户重复抢购）';

-- ---------- 12.5 预售活动表 ----------
DROP TABLE IF EXISTS `presale_activity`;
CREATE TABLE `presale_activity` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `title` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '活动标题',
  `product_id` bigint NOT NULL COMMENT '预售商品 product.id',
  `presale_price` decimal(10,2) NOT NULL COMMENT '预售价',
  `presale_stock` int NOT NULL COMMENT '预售库存（剩余）',
  `limit_per_user` int NOT NULL DEFAULT '1' COMMENT '每人限购数量',
  `start_time` datetime NOT NULL COMMENT '开始时间',
  `end_time` datetime NOT NULL COMMENT '结束时间',
  `delivery_time` datetime NOT NULL COMMENT '预计发货时间',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1-启用 0-停用',
  `source` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '活动来源：solar-term-节气推荐采纳；NULL-商家自建或种子',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_time` (`start_time`,`end_time`),
  KEY `idx_product` (`product_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='预售活动表';

-- ---------- 12.6 预售订单表 ----------
DROP TABLE IF EXISTS `presale_order`;
CREATE TABLE `presale_order` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `activity_id` bigint NOT NULL COMMENT '预售活动 presale_activity.id',
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `order_id` bigint DEFAULT NULL COMMENT '关联订单 order.id（下单成功后回填）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_activity_user_order` (`activity_id`,`user_id`,`order_id`),
  KEY `idx_user` (`user_id`),
  KEY `idx_activity_user` (`activity_id`,`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='预售订单表';

-- ---------- 12.7 供应商档案（进销存「进」环节） ----------
DROP TABLE IF EXISTS `supplier`;
CREATE TABLE `supplier` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `contact` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `credit_code` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '缁熶竴绀句細淇＄敤浠ｇ爜',
  `legal_representative` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '娉曞畾浠ｈ〃浜',
  `bank_name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '寮?埛琛岋紙渚涘簲鍟嗕富浣撲竴鑷存?鏍搁獙鍥涜?绱犱箣浜岋級',
  `license_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '钀ヤ笟鎵х収缂栧彿',
  `license_expiry` date DEFAULT NULL COMMENT '钀ヤ笟鎵х収鏈夋晥鏈',
  `food_license_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '椋熷搧缁忚惀璁稿彲璇佺紪鍙',
  `food_license_expiry` date DEFAULT NULL COMMENT '椋熷搧缁忚惀璁稿彲璇佹湁鏁堟湡',
  `qualification_status` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'UNVERIFIED' COMMENT '璧勮川鐘舵?锛歎NVERIFIED-寰呭畬鍠?VERIFIED-宸叉牳楠?EXPIRED-宸茶繃鏈',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_name` (`merchant_id`,`name`),
  KEY `idx_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='供应商档案（含资质与准入校验）';

-- ---------- 12.8 采购入库单（进销存「进」环节） ----------
DROP TABLE IF EXISTS `purchase_order`;
CREATE TABLE `purchase_order` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `purchase_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '采购单号',
  `merchant_id` bigint NOT NULL,
  `product_id` bigint NOT NULL,
  `quantity` int NOT NULL,
  `returned_qty` int NOT NULL DEFAULT '0' COMMENT '绱??宸查?璐ф暟閲忥紙鈮?quantity锛',
  `supplier_id` bigint DEFAULT NULL COMMENT '供应商 supplier.id',
  `supplier` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `unit_price` decimal(10,2) DEFAULT NULL,
  `batch_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '鎵规?鍙',
  `produced_at` datetime DEFAULT NULL COMMENT '鐢熶骇/閲囨憳鏃ユ湡锛堟壒娆＄骇锛',
  `expires_at` datetime DEFAULT NULL COMMENT '鍒版湡鏃ユ湡锛堟壒娆＄骇淇濊川鏈燂紝椹卞姩涓存湡棰勮?锛',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `stocked_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_purchase_no` (`purchase_no`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_merchant_status_created` (`merchant_id`,`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='采购入库单';

-- ---------- 13. 商品评价表 ----------
DROP TABLE IF EXISTS `review`;
CREATE TABLE `review` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id（限已购用户评价）',
  `order_item_id` bigint NOT NULL COMMENT '订单明细 order_item.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `user_id` bigint NOT NULL COMMENT '评价用户 user.id',
  `rating` tinyint NOT NULL DEFAULT '5' COMMENT '评分：1-5 星',
  `content` varchar(1000) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '评价内容',
  `images` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '评价图片，逗号分隔',
  `anonymous` tinyint NOT NULL DEFAULT '0' COMMENT '是否匿名：1-是 0-否',
  `reply` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '商家回复',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_item` (`order_item_id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品评价表';

-- ---------- 14. 物流轨迹表（冷链温度记录） ----------
DROP TABLE IF EXISTS `logistics_trace`;
CREATE TABLE `logistics_trace` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `node` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '节点：已揽收/运输中/到达配送站/派送中/已签收',
  `description` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '节点描述',
  `location` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '当前位置',
  `cold_temp` decimal(4,1) DEFAULT NULL COMMENT '冷链温度记录（℃，仅冷链订单）',
  `trace_time` datetime NOT NULL COMMENT '轨迹时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='物流轨迹表';

-- ---------- 15. 库存预警表（智能预警） ----------
DROP TABLE IF EXISTS `stock_alert`;
CREATE TABLE `stock_alert` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `alert_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'LOW_STOCK' COMMENT 'LOW_STOCK-低库存 EXPIRING-临期',
  `alert_threshold` int NOT NULL COMMENT '预警阈值',
  `current_stock` int NOT NULL COMMENT '触发时的库存',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '备注（如临期天数）',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 HANDLED-已处理 IGNORED-已忽略',
  `handled_by` bigint DEFAULT NULL COMMENT '处理人（商家/管理员 user.id）',
  `handled_at` datetime DEFAULT NULL COMMENT '处理时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='库存预警表';

-- ---------- 15.5 库存流水表（进销存「账」） ----------
DROP TABLE IF EXISTS `stock_log`;
CREATE TABLE `stock_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `batch_id` bigint DEFAULT NULL COMMENT '批次 product_batch.id（批次级追溯）',
  `change_qty` int NOT NULL COMMENT '变动数量（正=入库，负=出库）',
  `before_stock` int NOT NULL,
  `after_stock` int NOT NULL,
  `biz_type` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'ORDER_RESERVE-下单预占 ORDER_CANCEL-取消回补 PURCHASE_IN-采购入库 MANUAL-后台调整',
  `biz_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '业务单号',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `reason_code` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '报损原因码：INCOMING_QUALITY-来货质量 STORAGE-仓储问题 SLOW_SHELF-陈列滞销 OVER_ORDER-订货过量 CUSTOMER-顾客损耗；NULL=历史流水未标注',
  `operator_id` bigint DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_biz` (`biz_type`),
  KEY `idx_loss_scan` (`merchant_id`,`biz_type`,`created_at`),
  KEY `idx_merchant_time` (`merchant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='库存流水表';

-- ---------- 16. 临期折扣提醒表（生鲜特色） ----------
DROP TABLE IF EXISTS `discount_reminder`;
CREATE TABLE `discount_reminder` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `original_price` decimal(10,2) NOT NULL COMMENT '原价',
  `discount_rate` decimal(3,2) NOT NULL COMMENT '折扣率（如 0.70 表示七折）',
  `discount_price` decimal(10,2) NOT NULL COMMENT '折后价',
  `reason` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'NEAR_EXPIRY' COMMENT '原因：NEAR_EXPIRY-临期',
  `start_time` datetime NOT NULL COMMENT '生效时间',
  `end_time` datetime NOT NULL COMMENT '失效时间',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1-生效 0-失效',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_time` (`start_time`,`end_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='临期折扣提醒表';

-- ---------- 17. 首页轮播图表 ----------
DROP TABLE IF EXISTS `banner`;
CREATE TABLE `banner` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `title` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '轮播标题',
  `image_url` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '图片地址',
  `link_url` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '跳转链接',
  `sort` int NOT NULL DEFAULT '0' COMMENT '排序',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1-启用 0-停用',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='首页轮播图表';

-- ---------- 18. 商品销量日汇总表（销量预测 / 数据分析数据源） ----------
DROP TABLE IF EXISTS `sales_daily`;
CREATE TABLE `sales_daily` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `stat_date` date NOT NULL COMMENT '统计日期',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `quantity` int NOT NULL DEFAULT '0' COMMENT '当日销量（件）',
  `amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '当日销售额（元）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_date_product` (`stat_date`,`product_id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_date` (`stat_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品销量日汇总表（销量预测数据源）';

-- ---------- 19. 温度记录表（论文 4.3：IoT 全程温控追溯 + 超温拦截） ----------
DROP TABLE IF EXISTS `temperature_record`;
CREATE TABLE `temperature_record` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '鍟嗗搧 product.id',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `zone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '閲囨牱鏃舵俯鍖猴細COLD/FROZEN/NORMAL/AMBIENT',
  `temp` decimal(5,1) NOT NULL COMMENT '实测温度（℃）',
  `source` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'IOT_MOCK' COMMENT '鏁版嵁鏉ユ簮锛欼OT_MOCK-妯℃嫙鎺㈤拡 MANUAL-浜哄伐褰曞叆',
  `status` varchar(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OK' COMMENT 'OK-姝ｅ父 WARN-瓒呮俯',
  `recorded_at` datetime NOT NULL COMMENT '閲囨牱鏃堕棿',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `order_id` bigint DEFAULT NULL COMMENT '绑定订单 order.id（在途采样/追溯用，仓储级采样为空）',
  `waybill_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '冷链运单号（与 order.waybill_no 对齐）',
  PRIMARY KEY (`id`),
  KEY `idx_product` (`product_id`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_recorded` (`recorded_at`),
  KEY `idx_order` (`order_id`),
  KEY `idx_waybill` (`waybill_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='温度记录（模拟 IoT 探针采样，出库前超温拦截依据）';

-- ---------- 20. 骑手表（论文 4.4：履约地理围栏 + 骑手调度引擎） ----------
DROP TABLE IF EXISTS `rider`;
CREATE TABLE `rider` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '鎵?睘鍟嗗? merchant.id锛堣繍鍔涘綊灞烇級',
  `name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '楠戞墜濮撳悕',
  `phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '鑱旂郴鐢佃瘽',
  `latitude` decimal(9,6) DEFAULT NULL COMMENT '褰撳墠绾?害',
  `longitude` decimal(9,6) DEFAULT NULL COMMENT '褰撳墠缁忓害',
  `status` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'IDLE' COMMENT '状态：IDLE-在线可派 DISPATCHED-占用中 OFFLINE-未上线（骑手端自报）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `max_load` int NOT NULL DEFAULT '3' COMMENT '同时在途单上限（并单容量），1 表示一人一单',
  `service_radius_km` decimal(5,2) NOT NULL DEFAULT '3.00' COMMENT '骑手服务半径(km)：收货地址超出该半径不参与派单',
  `user_id` bigint DEFAULT NULL COMMENT '骑手登录账号 user.id（role=RIDER）',
  PRIMARY KEY (`id`),
  KEY `idx_merchant` (`merchant_id`),
  KEY `idx_status` (`status`),
  KEY `idx_merchant_status` (`merchant_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='楠戞墜琛?紙妯℃嫙杩愬姏姹狅紝涓嬪崟鏃跺氨杩戣皟搴︼級';

-- ---------- 21. 会员等级表（折扣率 + 积分倍率） ----------
DROP TABLE IF EXISTS `member_level`;
CREATE TABLE `member_level` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `level` int NOT NULL COMMENT '等级序号：1-普通 2-银卡 3-金卡',
  `name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '等级名称',
  `growth_min` int NOT NULL DEFAULT '0' COMMENT '升级所需成长值下限',
  `discount_rate` decimal(3,2) NOT NULL DEFAULT '1.00' COMMENT '会员折扣率：1.00=无折扣 0.95=95折',
  `points_rate` decimal(4,2) NOT NULL DEFAULT '1.00' COMMENT '积分倍率：1元消费所得积分（金卡可>1）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_level` (`level`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='会员等级表（折扣率 + 积分倍率）';

-- ---------- 22. 优惠券模板表（满减 / 折扣） ----------
DROP TABLE IF EXISTS `coupon_template`;
CREATE TABLE `coupon_template` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `template_code` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '业务唯一码（幂等发券/演示）',
  `name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '券名称',
  `type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'FULL_REDUCTION' COMMENT 'FULL_REDUCTION-满减 DISCOUNT-折扣',
  `threshold` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '使用门槛（满X元可用）',
  `amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '满减面额（type=FULL_REDUCTION 使用）',
  `discount_rate` decimal(3,2) NOT NULL DEFAULT '1.00' COMMENT '折扣率（type=DISCOUNT 使用，如 0.90）',
  `discount_cap` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '折扣封顶金额（0=不封顶）',
  `total_count` int NOT NULL DEFAULT '0' COMMENT '发行总量（0=不限量）',
  `claimed_count` int NOT NULL DEFAULT '0' COMMENT '已领取数量',
  `per_limit` int NOT NULL DEFAULT '1' COMMENT '每人限领张数',
  `scope` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'ALL' COMMENT '适用范围：ALL-全场 CATEGORY-指定分类 PRODUCT-指定商品',
  `member_level_id` bigint DEFAULT NULL COMMENT '会员等级定向：0-全部用户 2-银卡及以上 3-金卡及以上',
  `scope_ids` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '适用分类/商品 id，逗号分隔（scope=ALL 为空）',
  `start_time` datetime NOT NULL COMMENT '领券开始时间',
  `end_time` datetime NOT NULL COMMENT '领券结束时间',
  `valid_days` int NOT NULL DEFAULT '30' COMMENT '领取后有效天数',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1-启用 0-停用',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_code` (`template_code`),
  KEY `idx_status_time` (`status`,`end_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='优惠券模板表';

-- ---------- 23. 用户券包表（领取 / 核销 / 过期） ----------
DROP TABLE IF EXISTS `user_coupon`;
CREATE TABLE `user_coupon` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `template_id` bigint NOT NULL COMMENT '优惠券模板 coupon_template.id',
  `coupon_code` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '券码',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED-未使用 USED-已使用 EXPIRED-已过期',
  `claimed_at` datetime NOT NULL COMMENT '领取时间',
  `expire_at` datetime NOT NULL COMMENT '过期时间',
  `used_at` datetime DEFAULT NULL COMMENT '使用时间',
  `order_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '核销订单号',
  `device_id` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '领取设备指纹（新人券同设备限领）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_code` (`coupon_code`),
  KEY `idx_user_status` (`user_id`,`status`),
  KEY `idx_template` (`template_id`),
  KEY `idx_uc_device` (`device_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户券包表';

-- ---------- 24. 积分流水表（每次积分变动均记账） ----------
DROP TABLE IF EXISTS `points_ledger`;
CREATE TABLE `points_ledger` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `change_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'EARN-获取 SPEND-消费',
  `points` int NOT NULL COMMENT '变动积分（正数）',
  `balance` int NOT NULL COMMENT '变动后余额',
  `biz_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '业务单号（订单号等，幂等/溯源）',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '备注',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `expire_at` datetime DEFAULT NULL COMMENT '积分到期时间（仅 EARN 流水，NULL=永久有效）',
  `expired` tinyint NOT NULL DEFAULT '0' COMMENT '是否已过期核销：1-是 0-否（幂等闸门）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_points_bizno` (`biz_no`),
  KEY `idx_user` (`user_id`),
  KEY `idx_biz` (`biz_no`),
  KEY `idx_created` (`created_at`),
  KEY `idx_expire` (`expired`,`expire_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='积分流水表（每次积分变动均记账）';

-- ---------- 25. 用户行为埋点表（个性化推荐数据底座） ----------
DROP TABLE IF EXISTS `user_behavior`;
CREATE TABLE `user_behavior` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '用户 user.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `behavior_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'VIEW-浏览 CLICK-点击 CART-加购 ORDER-下单 EXPOSE-曝光',
  `source` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '来源：home/list/detail/search/cart 等',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '行为时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`created_at`),
  KEY `idx_product_type` (`product_id`,`behavior_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户行为埋点表（个性化推荐数据底座）';

-- ---------- 26. 站内信通知表（SLA 告警 / 系统消息） ----------
DROP TABLE IF EXISTS `notification`;
CREATE TABLE `notification` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL COMMENT '接收人 user.id',
  `type` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '类型：SLA_ALERT 等',
  `title` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '标题',
  `content` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '内容',
  `read_flag` tinyint NOT NULL DEFAULT '0' COMMENT '是否已读：1-是 0-否',
  `biz_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '业务幂等键',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `link` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '点击跳转的站内路由',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz_no` (`biz_no`),
  KEY `idx_user_read` (`user_id`,`read_flag`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='站内信通知表';

-- ---------- 27. SLA 超时告警表（在途超时订单自动生成） ----------
DROP TABLE IF EXISTS `sla_alert`;
CREATE TABLE `sla_alert` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '订单编号',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `expected_arrival_time` datetime NOT NULL COMMENT '预计送达时间',
  `overdue_minutes` bigint NOT NULL COMMENT '超时时长（分钟）',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 HANDLED-已处理',
  `handle_action` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '处理方式 URGE/COMPENSATE/CLOSE',
  `handle_remark` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '处理说明',
  `handled_by` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '处理人',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `handled_at` datetime DEFAULT NULL COMMENT '处理时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_merchant_status` (`merchant_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='SLA 超时告警表（在途超时订单自动生成）';

-- ---------- 28. 告警派发流水（幂等去重 + 失败重试依据） ----------
DROP TABLE IF EXISTS `alert_dispatch_log`;
CREATE TABLE `alert_dispatch_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `event_key` varchar(128) NOT NULL COMMENT '业务幂等键，如 SLA_ALERT:123',
  `event_type` varchar(32) NOT NULL COMMENT '事件类型，如 SLA_ALERT / STOCK_LOW',
  `channel` varchar(32) NOT NULL COMMENT '通道名：inbox / sms / webhook / email',
  `target_user_id` bigint DEFAULT NULL COMMENT '接收人用户 id',
  `target_addr` varchar(255) DEFAULT NULL COMMENT '通道目标地址（手机号/邮箱/webhook）',
  `title` varchar(200) DEFAULT NULL COMMENT '告警标题',
  `status` varchar(16) NOT NULL DEFAULT 'SUCCESS' COMMENT 'SUCCESS / FAILED',
  `retry_count` int NOT NULL DEFAULT '0' COMMENT '已重试次数',
  `error_msg` varchar(500) DEFAULT NULL COMMENT '失败原因',
  `latency_ms` int DEFAULT NULL COMMENT '耗时（毫秒）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event_channel` (`event_key`,`channel`),
  KEY `idx_status_retry` (`status`,`retry_count`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='告警派发流水（幂等去重 + 失败重试依据）';

-- ---------- 29. 商品批次库存表（FEFO / 批次追溯） ----------
DROP TABLE IF EXISTS `product_batch`;
CREATE TABLE `product_batch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `purchase_id` bigint DEFAULT NULL COMMENT '来源采购单 purchase_order.id（期初/手工批次为空）',
  `supplier_id` bigint DEFAULT NULL COMMENT '批次供应商 supplier.id（批次→供应商追溯）',
  `batch_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '批次号',
  `quantity` int NOT NULL COMMENT '该批次累计入库数量',
  `available_qty` int NOT NULL COMMENT '当前可用数量',
  `produced_at` date DEFAULT NULL COMMENT '生产/采摘日期',
  `expires_at` date DEFAULT NULL COMMENT '到期日期（FEFO 排序依据）',
  `unit_cost` decimal(10,2) DEFAULT NULL COMMENT '批次入库单价',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1-可用 0-已耗尽/已报废',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_product_batch` (`product_id`,`batch_no`),
  KEY `idx_product_expiry` (`product_id`,`expires_at`),
  KEY `idx_purchase` (`purchase_id`),
  KEY `idx_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品批次库存表（FEFO / 批次追溯）';

-- ---------- 30. 订单行批次分配台账 ----------
DROP TABLE IF EXISTS `order_item_batch`;
CREATE TABLE `order_item_batch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_item_id` bigint NOT NULL COMMENT '订单行 order_item.id',
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `batch_id` bigint NOT NULL COMMENT '批次 product_batch.id',
  `quantity` int NOT NULL COMMENT '本行从该批次扣减的数量',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_item_batch` (`order_item_id`,`batch_id`),
  KEY `idx_order` (`order_id`),
  KEY `idx_batch` (`batch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单行批次分配台账';

-- ---------- aftersale_ticket ----------
DROP TABLE IF EXISTS `aftersale_ticket`;
CREATE TABLE `aftersale_ticket` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `ticket_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '工单编号',
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '订单编号',
  `order_item_id` bigint DEFAULT NULL COMMENT '订单明细 order_item.id（空=整单）',
  `product_id` bigint DEFAULT NULL COMMENT '商品 id（冗余，便于统计）',
  `product_name` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '商品名（冗余快照）',
  `user_id` bigint NOT NULL COMMENT '申请人 user.id',
  `merchant_id` bigint DEFAULT NULL COMMENT '商家 merchant.id',
  `type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'QUALITY-变质 WEIGHT-缺重少称 DAMAGE-破损 WRONG-错发 OTHER-其他',
  `reason` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '问题描述',
  `evidence_urls` varchar(1000) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '凭证图片 URL，逗号分隔',
  `quantity` int NOT NULL DEFAULT '1' COMMENT '涉及件数',
  `apply_amount` decimal(10,2) NOT NULL COMMENT '预估退款金额（按实付比例估算）',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 REFUNDED-已退款 CLOSED-已关闭',
  `auto_approved` tinyint NOT NULL DEFAULT '0' COMMENT '是否走了极速赔自动通道（1=是）',
  `risk_flag` tinyint NOT NULL DEFAULT '0' COMMENT '风控标记（1=触发频次/金额上限，转人工）',
  `refund_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '命中后的退款单号',
  `sla_deadline` datetime DEFAULT NULL COMMENT '处理时限（创建 + 24h，供前端展示）',
  `handle_remark` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '处理备注（含自动通道回退原因）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `handled_at` datetime DEFAULT NULL COMMENT '处理完成时间',
  `spec_weight` int DEFAULT NULL COMMENT '缺重工单的标重（克）快照',
  `actual_weight` int DEFAULT NULL COMMENT '缺重工单的实重（克）快照',
  `refund_diff` decimal(10,2) DEFAULT NULL COMMENT '缺重补差金额（元）',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  KEY `idx_user_created` (`user_id`,`created_at`),
  KEY `idx_order` (`order_id`),
  KEY `idx_merchant_status` (`merchant_id`,`status`),
  KEY `idx_user_created_auto` (`user_id`,`created_at`,`auto_approved`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='售后工单表（D1：结构化举证 + 小额凭证齐全自动退）';

-- ---------- blind_box ----------
DROP TABLE IF EXISTS `blind_box`;
CREATE TABLE `blind_box` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `title` varchar(60) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `description` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `price` decimal(10,2) NOT NULL,
  `original_total` decimal(10,2) NOT NULL,
  `stock` int NOT NULL DEFAULT '0',
  `cover_image` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 在售 0 下架',
  `created_at` datetime DEFAULT NULL,
  `updated_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_bb_merchant` (`merchant_id`),
  KEY `idx_bb_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='惜食盲盒';

-- ---------- blind_box_item ----------
DROP TABLE IF EXISTS `blind_box_item`;
CREATE TABLE `blind_box_item` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `box_id` bigint NOT NULL,
  `product_id` bigint NOT NULL,
  `product_name` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `price` decimal(10,2) NOT NULL,
  `quantity` int NOT NULL DEFAULT '1',
  PRIMARY KEY (`id`),
  KEY `idx_bbi_box` (`box_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='惜食盲盒内含商品';

-- ---------- 31. 卡密（会员激活码）：批次定义权益，单码一码一用 ----------
DROP TABLE IF EXISTS `card_key`;
CREATE TABLE `card_key` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `code` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '卡密码（大写、短横线分组），唯一',
  `batch_id` bigint NOT NULL COMMENT '所属批次 card_key_batch.id',
  `status` varchar(12) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED-未兑换 USED-已兑换 REVOKED-已作废（过期不落库，按 expire_at 派生）',
  `user_id` bigint DEFAULT NULL COMMENT '兑换人 user.id',
  `redeemed_at` datetime DEFAULT NULL COMMENT '兑换时间',
  `redeem_ip` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '兑换来源 IP（审计用）',
  `expire_at` datetime DEFAULT NULL COMMENT '单码到期时间（建码时继承批次 end_at）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_card_key_code` (`code`),
  KEY `idx_card_key_batch_status` (`batch_id`,`status`),
  KEY `idx_card_key_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='卡密单码（一码一用）';

-- ---------- card_key_batch ----------
DROP TABLE IF EXISTS `card_key_batch`;
CREATE TABLE `card_key_batch` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `batch_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '批次号，业务唯一键',
  `name` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '批次名称，如 年卡激活码',
  `benefit_type` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '权益类型：MEMBER-付费会员 POINTS-积分 COUPON-优惠券',
  `member_level_id` bigint DEFAULT NULL COMMENT 'MEMBER：激活的会员等级 member_level.id',
  `duration_days` int DEFAULT NULL COMMENT 'MEMBER：有效天数',
  `points` int DEFAULT NULL COMMENT 'POINTS：发放积分数',
  `coupon_template_id` bigint DEFAULT NULL COMMENT 'COUPON：券模板 coupon_template.id',
  `code_prefix` varchar(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '码前缀，如 VIP/PTS/CPN',
  `quantity` int NOT NULL COMMENT '本批次生成的码数量',
  `start_at` datetime DEFAULT NULL COMMENT '兑换开始时间（NULL=立即生效）',
  `end_at` datetime DEFAULT NULL COMMENT '兑换截止时间（NULL=不限）',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '渠道/用途备注',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1-启用 0-停用（停用后整批不可兑换）',
  `created_by` bigint DEFAULT NULL COMMENT '创建人 user.id',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_card_batch_no` (`batch_no`),
  KEY `idx_card_batch_status` (`status`,`end_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='卡密批次';

-- ---------- comp_city_reconcile ----------
DROP TABLE IF EXISTS `comp_city_reconcile`;
CREATE TABLE `comp_city_reconcile` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `batch_id` bigint NOT NULL COMMENT 'comp_crawl_batch.id',
  `competitor` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `city` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL,
  `store_format` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'ALL' COMMENT 'SUPERMARKET/LIFE/ALL（ALL 为城市合计行）',
  `reported_total` int DEFAULT NULL COMMENT '该城市×业态竞品自报数；无自报口径时为 NULL',
  `actual_count` int NOT NULL DEFAULT '0' COMMENT '该城市×业态实采数',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_batch_city_format` (`batch_id`,`city`,`store_format`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='竞品城市×业态上报数 vs 实采数对账';

-- ---------- comp_crawl_batch ----------
DROP TABLE IF EXISTS `comp_crawl_batch`;
CREATE TABLE `comp_crawl_batch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `batch_key` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '批次幂等键：同键重复导入直接拒绝',
  `competitor` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'QIFRESH/DINGDONG/PUPU/HEMA/SAMS',
  `captured_at` datetime NOT NULL COMMENT '实测时间',
  `source` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '数据来源：API/APP/HTML/PROTOCOL',
  `evidence_level` varchar(8) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'L1/L1+/L2/L3/L4',
  `endpoint_count` int NOT NULL DEFAULT '0' COMMENT '本批次探测的接口/用例数',
  `reported_total` int DEFAULT NULL COMMENT '竞品自报总数；无自报口径时为 NULL',
  `actual_count` int NOT NULL DEFAULT '0' COMMENT '实采条数（门店数或 SKU 数或用例数）',
  `success_count` int NOT NULL DEFAULT '0' COMMENT '成功条数（已剔除空成功）',
  `empty_success_count` int NOT NULL DEFAULT '0' COMMENT '空成功：errcode=0 但 data 为空，不计入成功',
  `status` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OK' COMMENT 'OK-可作对照基线 DEGRADED-差额/空成功异常',
  `status_reason` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '状态原因（差额、空成功条数或城市对账不一致）',
  `note` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '批次备注（样本边界、协议说明等）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_batch_key` (`batch_key`),
  KEY `idx_competitor_time` (`competitor`,`captured_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='竞品采集批次（只读快照，不参与交易）';

-- ---------- comp_sku_snapshot ----------
DROP TABLE IF EXISTS `comp_sku_snapshot`;
CREATE TABLE `comp_sku_snapshot` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `batch_id` bigint NOT NULL COMMENT 'comp_crawl_batch.id',
  `competitor` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `store_name` varchar(100) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '抓取来源门店',
  `category_name` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `sku_name` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL,
  `spec_text` varchar(60) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `price` decimal(10,2) DEFAULT NULL,
  `original_price` decimal(10,2) DEFAULT NULL,
  `captured_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_batch` (`batch_id`),
  KEY `idx_name` (`sku_name`),
  KEY `idx_competitor_store` (`competitor`,`store_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='竞品 SKU 样本快照（只读，样本不等于全量）';

-- ---------- comp_store_snapshot ----------
DROP TABLE IF EXISTS `comp_store_snapshot`;
CREATE TABLE `comp_store_snapshot` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `batch_id` bigint NOT NULL COMMENT 'comp_crawl_batch.id',
  `competitor` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `city` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '城市',
  `store_format` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'SUPERMARKET-超市 LIFE-生活',
  `store_name` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '门店名',
  `address` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `latitude` decimal(9,6) DEFAULT NULL,
  `longitude` decimal(9,6) DEFAULT NULL,
  `online_start` time DEFAULT NULL COMMENT '线上营业开始',
  `online_end` time DEFAULT NULL COMMENT '线上营业结束',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_batch_store` (`batch_id`,`competitor`,`store_name`),
  KEY `idx_batch_city` (`batch_id`,`city`),
  KEY `idx_competitor_city` (`competitor`,`city`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='竞品门店快照（按批次只读）';

-- ---------- data_quality_event ----------
DROP TABLE IF EXISTS `data_quality_event`;
CREATE TABLE `data_quality_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `domain` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '领域：STORE/PRODUCT/ORDER/PRICE/STOCK/DELIVERY/COMPETITOR',
  `rule_code` varchar(40) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '规则码：COORD_SWAPPED/HOURS_EMPTY/RADIUS_MISSING/PRICE_BELOW_COST/SECKILL_STOCK_DIFF',
  `severity` varchar(10) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '严重级别：BLOCK/WARN/INFO',
  `biz_key` varchar(80) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '业务键：如 merchant:12 / product:345 / seckill:7',
  `detail` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '可读的问题详情',
  `status` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OPEN' COMMENT '处理状态：OPEN/HANDLED/IGNORED',
  `handled_by` bigint DEFAULT NULL COMMENT '处理人 user.id',
  `handled_at` datetime DEFAULT NULL COMMENT '处理时间',
  `event_day` date NOT NULL COMMENT '事件归属日：同规则同业务键同日只落一条（幂等键）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '事件首次产生时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rule_biz_day` (`rule_code`,`biz_key`,`event_day`),
  KEY `idx_domain_status` (`domain`,`status`),
  KEY `idx_status_created` (`status`,`created_at`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='数据质量事件中心（P1-D2）';

-- ---------- green_ledger ----------
DROP TABLE IF EXISTS `green_ledger`;
CREATE TABLE `green_ledger` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `order_id` bigint NOT NULL,
  `order_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `merchant_id` bigint DEFAULT NULL,
  `items_count` int NOT NULL DEFAULT '0',
  `weight_kg` decimal(10,3) NOT NULL DEFAULT '0.000',
  `co2_kg` decimal(10,3) NOT NULL DEFAULT '0.000',
  `points` int NOT NULL DEFAULT '0',
  `created_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_green_order` (`order_no`),
  KEY `idx_green_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='绿色账本：临期成交减碳记录';

-- ---------- invite_record ----------
DROP TABLE IF EXISTS `invite_record`;
CREATE TABLE `invite_record` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `inviter_id` bigint NOT NULL,
  `invitee_id` bigint NOT NULL,
  `code` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `rewarded` tinyint NOT NULL DEFAULT '1' COMMENT '奖励是否已发放：0 待首单 1 已发/历史',
  `created_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_invite_invitee` (`invitee_id`),
  KEY `idx_invite_inviter` (`inviter_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='邀请关系（一个被邀请人仅绑定一次）';

-- ---------- invoice ----------
DROP TABLE IF EXISTS `invoice`;
CREATE TABLE `invoice` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `invoice_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '发票号码，开票时生成',
  `order_id` bigint NOT NULL,
  `order_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint DEFAULT NULL,
  `type` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PERSONAL' COMMENT 'PERSONAL-个人 COMPANY-企业',
  `title` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '发票抬头',
  `tax_no` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '纳税人识别号（企业必填）',
  `content` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '开票内容',
  `amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '开票金额（实付 - 已退款）',
  `status` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED/ISSUED/CANCELLED',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `apply_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `issue_time` datetime DEFAULT NULL,
  `cancel_time` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_order` (`order_id`),
  KEY `idx_user` (`user_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='电子发票（申请/开票/红冲）';

-- ---------- merchant_fund_ledger ----------
DROP TABLE IF EXISTS `merchant_fund_ledger`;
CREATE TABLE `merchant_fund_ledger` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `biz_type` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'FREEZE/UNFREEZE/PAYOUT/PAYOUT_FAIL/REVERSE/PLATFORM_ADVANCE',
  `amount` decimal(14,2) NOT NULL DEFAULT '0.00' COMMENT '本笔发生额（正数；方向由 biz_type 表达）',
  `biz_no` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '业务幂等号：提现单号 / 订单号:退款单号',
  `balance_after` decimal(14,2) NOT NULL DEFAULT '0.00' COMMENT '记账后可提现余额快照',
  `frozen_after` decimal(14,2) NOT NULL DEFAULT '0.00' COMMENT '记账后冻结额快照',
  `remark` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz_type_no` (`biz_type`,`biz_no`),
  KEY `idx_merchant_time` (`merchant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商家资金流水（提现/退款冲回/平台垫付，唯一键防重复）';

-- ---------- merchant_promo ----------
DROP TABLE IF EXISTS `merchant_promo`;
CREATE TABLE `merchant_promo` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `link` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '进店链接（http/https/weixin）',
  `qr_file` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '页尾二维码文件名（upload.dir/promo 下）',
  `imgs_json` text CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci COMMENT '分槽宣传图 JSON：slot -> {file, updatedAt}',
  `updated_at` datetime DEFAULT NULL COMMENT '最近更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_promo_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='店铺宣传页配置';

-- ---------- merchant_settlement ----------
DROP TABLE IF EXISTS `merchant_settlement`;
CREATE TABLE `merchant_settlement` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `order_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `type` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'SETTLE-结算入账 REFUND_BACK-退款冲回',
  `refund_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '' COMMENT '退款单号；SETTLE 行固定空串（保证入账幂等且不与冲回冲突）',
  `amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '正数入账 / 负数冲回',
  `commission` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '平台佣金（结算行有值）',
  `balance_after` decimal(14,2) NOT NULL DEFAULT '0.00',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_type_refund` (`order_no`,`type`,`refund_no`),
  KEY `idx_merchant` (`merchant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商家结算流水（订单入账 / 退款冲回，唯一键防重复）';

-- ---------- merchant_withdrawal ----------
DROP TABLE IF EXISTS `merchant_withdrawal`;
CREATE TABLE `merchant_withdrawal` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `withdrawal_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `merchant_id` bigint NOT NULL,
  `amount` decimal(12,2) NOT NULL DEFAULT '0.00',
  `status` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED-待审核 PROCESSING-转账受理中 PAID-已打款 FAILED-转账失败 REJECTED-已驳回',
  `remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '商家备注/收款方式',
  `audit_remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `audit_time` datetime DEFAULT NULL,
  `apply_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `bank_serial_no` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '银行流水号（平台打款凭证，商家侧可见）',
  `receipt_url` varchar(300) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '银行回单图片 URL',
  `paid_at` datetime DEFAULT NULL COMMENT '实际打款时间',
  `channel` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OFFLINE' COMMENT '打款渠道：OFFLINE-线下打款 ALIPAY_TRANSFER-支付宝单笔转账',
  `channel_order_id` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '支付宝转账单号（order_id）',
  `channel_status` varchar(32) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '渠道侧状态快照：SUCCESS/DEALING/FAIL/UNKNOWN',
  `confirm_time` datetime DEFAULT NULL COMMENT '渠道结果确认时间',
  `retry_count` int NOT NULL DEFAULT '0' COMMENT '转账结果确认重试次数',
  `next_retry_at` datetime DEFAULT NULL COMMENT '下次结果确认时间（指数退避）',
  `fail_reason` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '渠道失败原因/异常摘要',
  `version` int NOT NULL DEFAULT '0' COMMENT '乐观锁版本号（每次状态变更 +1）',
  `auditor_id` bigint DEFAULT NULL COMMENT '审核操作人 user.id',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_withdrawal_no` (`withdrawal_no`),
  KEY `idx_merchant_status` (`merchant_id`,`status`),
  KEY `idx_status_next_retry` (`status`,`next_retry_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商家提现申请（申请时冻结余额，审核通过扣除）';

-- ---------- ops_audit_log ----------
DROP TABLE IF EXISTS `ops_audit_log`;
CREATE TABLE `ops_audit_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `scene` varchar(64) NOT NULL COMMENT '操作场景/来源，如 MERCHANT_AUDIT、ACTIVITY_UPDATE',
  `target` varchar(128) DEFAULT NULL COMMENT '操作对象，如 merchant#12、SECKILL#88',
  `before_value` text COMMENT '操作前值（JSON 快照）',
  `after_value` text COMMENT '操作后值（JSON 快照）',
  `detail` varchar(500) DEFAULT NULL COMMENT '人类可读说明',
  `payload` text COMMENT '附加上下文（JSON）',
  `reason` varchar(255) DEFAULT NULL COMMENT '操作原因/备注',
  `operator_id` bigint DEFAULT NULL COMMENT '操作人 user.id',
  `operator_name` varchar(64) DEFAULT NULL COMMENT '操作人展示名快照',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
  PRIMARY KEY (`id`),
  KEY `idx_ops_audit_scene_time` (`scene`,`created_at`),
  KEY `idx_ops_audit_operator` (`operator_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='平台操作审计日志（只追加）';

-- ---------- 10.1 订单组表（跨店合单支付） ----------
DROP TABLE IF EXISTS `order_group`;
CREATE TABLE `order_group` (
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

-- ---------- 9.1 订单行逐项优惠归属明细（P3-C3） ----------
DROP TABLE IF EXISTS `order_item_promo`;
CREATE TABLE `order_item_promo` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_item_id` bigint NOT NULL COMMENT '订单行 order_item.id',
  `promo_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '优惠类型：MEMBER/COUPON/SECKILL/NEAR_EXPIRY',
  `promo_ref_id` bigint DEFAULT NULL COMMENT '来源单据 id（无单据可指时为 NULL）',
  `discount_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '该类型在本行的抵扣金额',
  `sort_no` int NOT NULL DEFAULT '0' COMMENT '同一行内的展示顺序',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_order_item` (`order_item_id`),
  KEY `idx_order` (`order_id`),
  KEY `idx_promo_type` (`promo_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='订单行逐项优惠归属明细（P3-C3）';

-- ---------- order_refund ----------
DROP TABLE IF EXISTS `order_refund`;
CREATE TABLE `order_refund` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `refund_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '退款单号 R+时间戳+随机',
  `order_id` bigint NOT NULL,
  `order_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint DEFAULT NULL,
  `kind` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'FULL' COMMENT 'FULL-全额 PARTIAL-部分',
  `amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '本次退款金额（部分退款按实付比例分摊）',
  `reason` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `status` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED/APPROVED/REJECTED/REFUNDED',
  `audit_remark` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `apply_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `audit_time` datetime DEFAULT NULL,
  `refund_time` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_no` (`refund_no`),
  KEY `idx_order` (`order_id`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='退款单（全额/部分共用，多次部分退款各一条）';

-- ---------- order_refund_item ----------
DROP TABLE IF EXISTS `order_refund_item`;
CREATE TABLE `order_refund_item` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `refund_id` bigint NOT NULL COMMENT 'order_refund.id',
  `order_item_id` bigint NOT NULL,
  `product_id` bigint NOT NULL,
  `product_name` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `price` decimal(10,2) NOT NULL DEFAULT '0.00',
  `quantity` int NOT NULL DEFAULT '0' COMMENT '本次退款件数',
  `amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '该行退款额（已按实付比例分摊）',
  PRIMARY KEY (`id`),
  KEY `idx_refund` (`refund_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='退款明细（部分退款按行回补库存/回退销量）';

-- ---------- payment_notify_event ----------
DROP TABLE IF EXISTS `payment_notify_event`;
CREATE TABLE `payment_notify_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `notify_id` varchar(128) NOT NULL COMMENT '支付宝通知唯一 id',
  `trade_no` varchar(64) DEFAULT NULL COMMENT '支付宝交易号',
  `out_trade_no` varchar(64) NOT NULL COMMENT '商户订单号（payment.pay_no）',
  `trade_status` varchar(32) DEFAULT NULL,
  `app_id` varchar(64) DEFAULT NULL,
  `raw_params` text COMMENT '脱敏参数 JSON（不含 sign）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notify_id` (`notify_id`),
  KEY `idx_out_trade_no` (`out_trade_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='支付宝异步通知幂等事件';

-- ---------- platform_shipment ----------
DROP TABLE IF EXISTS `platform_shipment`;
CREATE TABLE `platform_shipment` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '订单编号',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id',
  `platform_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '平台运单号（mock：DD+订单号）',
  `rider_name` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '平台骑手姓名',
  `rider_phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '平台骑手电话',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'DISPATCHED' COMMENT 'DISPATCHED-已发单(已接单) PICKED_UP-已取货(已发货) DELIVERED-已送达 FAILED-发单失败(降级自有)',
  `dispatched_at` datetime NOT NULL COMMENT '发单时间（状态流转计时基准）',
  `picked_at` datetime DEFAULT NULL COMMENT '平台骑手取货时间',
  `delivered_at` datetime DEFAULT NULL COMMENT '送达时间',
  `fail_reason` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '发单失败原因（降级自有运力时）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台运力发单流水（市场化运力对接，mock 达达）';

-- ---------- platform_ticket ----------
DROP TABLE IF EXISTS `platform_ticket`;
CREATE TABLE `platform_ticket` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `ticket_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '介入工单号 PT...',
  `order_id` bigint NOT NULL COMMENT '订单 order.id',
  `order_no` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '订单编号',
  `user_id` bigint NOT NULL COMMENT '申请人 user.id',
  `merchant_id` bigint NOT NULL COMMENT '订单所属商家 merchant.id',
  `type` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'DELAY-严重超时 REFUND_REJECTED-退款被拒 AFTERSALE_REJECTED-售后被拒 OTHER-其他',
  `source` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'USER_APPLY' COMMENT 'USER_APPLY-用户申请 SYSTEM_DETECTED-系统识别',
  `reason` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '用户描述 / 系统识别说明',
  `contact_phone` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '联系电话（默认取收货手机号）',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING-待处理 PROCESSING-已责令商家处理 RESOLVED_REFUND-平台已退款 REJECTED-平台驳回 CLOSED-已关闭',
  `refund_amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '平台核算的可退/可赔金额',
  `refund_no` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '实际执行的退款/赔付单号',
  `delay_minutes` int NOT NULL DEFAULT '0' COMMENT '提交时已超时分钟数',
  `sla_deadline` datetime NOT NULL COMMENT '平台处理时限（24h）',
  `handle_remark` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '平台处理说明',
  `handled_by` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '处理人',
  `urged_at` datetime DEFAULT NULL COMMENT '责令商家处理时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `handled_at` datetime DEFAULT NULL COMMENT '处理完成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_no` (`ticket_no`),
  KEY `idx_order_status` (`order_id`,`status`),
  KEY `idx_status_created` (`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台介入工单（用户申诉 → 平台判退/责令商家/驳回）';

-- ---------- privacy_audit_log ----------
DROP TABLE IF EXISTS `privacy_audit_log`;
CREATE TABLE `privacy_audit_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `scene` varchar(32) NOT NULL COMMENT '明文场景：RISK_EVENT / ORDER',
  `target` varchar(64) NOT NULL COMMENT '目标标识：riskEvent#<id> / order#<orderNo>',
  `reason` varchar(200) DEFAULT NULL COMMENT '查看原因',
  `operator_id` bigint DEFAULT NULL COMMENT '操作人 user.id',
  `operator_name` varchar(64) DEFAULT NULL COMMENT '操作人展示名快照',
  `created_at` datetime NOT NULL COMMENT '查看时间',
  PRIMARY KEY (`id`),
  KEY `idx_privacy_audit_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='隐私明文查看审计日志';

-- ---------- product_price_log ----------
DROP TABLE IF EXISTS `product_price_log`;
CREATE TABLE `product_price_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '商品 product.id',
  `merchant_id` bigint NOT NULL COMMENT '商家 merchant.id（改价归属，用于商家隔离与审计）',
  `old_price` decimal(10,2) DEFAULT NULL COMMENT '变更前售价（DYNAMIC_PRICING 场景为变更前生效价）',
  `new_price` decimal(10,2) DEFAULT NULL COMMENT '变更后售价（DYNAMIC_PRICING 场景为折后生效价）',
  `old_original_price` decimal(10,2) DEFAULT NULL COMMENT '变更前划线价',
  `new_original_price` decimal(10,2) DEFAULT NULL COMMENT '变更后划线价',
  `source` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'MANUAL/DYNAMIC_PRICING/SECKILL/BATCH_IMPORT',
  `ref_id` bigint DEFAULT NULL COMMENT '来源业务单 id（如 discount_reminder.id）',
  `operator_id` bigint DEFAULT NULL COMMENT '操作人 user.id',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_product_time` (`product_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品价格变更审计日志（P0-3）';

-- ---------- product_spec ----------
DROP TABLE IF EXISTS `product_spec`;
CREATE TABLE `product_spec` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `product_id` bigint NOT NULL COMMENT '商品 product.id（规格必须挂在一个商品下）',
  `spec_name` varchar(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '规格名，如：5斤装 / 大果',
  `spec_attrs` varchar(200) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '规格属性，如：净重2500g；果径75-80mm',
  `spec_weight` int DEFAULT NULL COMMENT '规格标重（克），用于缺重公示（可选）',
  `price` decimal(10,2) NOT NULL COMMENT '规格级售价',
  `original_price` decimal(10,2) DEFAULT NULL COMMENT '规格级划线价（可选）',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '规格状态：1-启用 0-停用',
  `sort` int NOT NULL DEFAULT '0' COMMENT '展示排序（升序）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_product_spec_name` (`product_id`,`spec_name`),
  KEY `idx_product_status` (`product_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='商品轻量规格表（库存与商品共享）';

-- ---------- risk_event ----------
DROP TABLE IF EXISTS `risk_event`;
CREATE TABLE `risk_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `scene` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '场景：SECKILL/COUPON_CLAIM/LOGIN/REGISTER',
  `subject_type` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '主体类型：USER/DEVICE/IP',
  `subject_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '主体标识：user_id/device_id/IP',
  `rule_code` varchar(40) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '命中的规则编码',
  `evidence` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '命中证据（计数、阈值、关联业务 id 等）',
  `decision` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '决策：PASS/REJECT/REVIEW',
  `reviewed` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否已人工复核：1=已复核；0=待复核（历史数据默认 0）',
  `reviewed_by` bigint DEFAULT NULL COMMENT '复核人 user.id',
  `reviewed_at` datetime DEFAULT NULL COMMENT '人工复核时间',
  `review_conclusion` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '人工复核结论（最多 200 字）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_scene_time` (`scene`,`created_at`),
  KEY `idx_subject` (`subject_type`,`subject_id`),
  KEY `idx_rule_time` (`rule_code`,`created_at`),
  KEY `idx_decision_reviewed_time` (`decision`,`reviewed`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='风控事件表：拦截与放行留痕，支撑反刷效果查询与统计';

-- ---------- store_data_check ----------
DROP TABLE IF EXISTS `store_data_check`;
CREATE TABLE `store_data_check` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL COMMENT 'merchant.id',
  `check_code` varchar(40) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'COORD_MISSING/COORD_SWAPPED/COORD_OUT_OF_RANGE/HOURS_EMPTY/RADIUS_MISSING',
  `severity` varchar(10) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'BLOCK-阻断 WARN-警告',
  `detail` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '问题详情（含纠正前后值）',
  `status` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN-待处理 RESOLVED-已恢复',
  `checked_at` datetime NOT NULL COMMENT '最近一次命中该规则的时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_code` (`merchant_id`,`check_code`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店主数据质量检查记录（同一门店同一规则只保留最新状态）';
