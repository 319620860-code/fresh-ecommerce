-- ============================================================
-- 促销与会员体系迁移（维度4）：优惠券 + 会员等级 + 积分
-- 幂等设计：建表 IF NOT EXISTS；加列用存储过程条件判断；
--          member_level 以 level 唯一、coupon_template 以 template_code 唯一，
--          演示数据用 ON DUPLICATE KEY UPDATE / WHERE NOT EXISTS 保证可重复执行。
-- 说明：本文件对所有用户默认发放积分与会员等级，便于答辩演示直接看到优惠效果。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_promotion.sql
-- ============================================================

-- 自带字符集声明：本文件用中文字面量做 LIKE 匹配 / 写入名称，连接字符集不对时
-- MySQL 不报错、只是匹配不到（静默 0 行）或写进乱码。
SET NAMES utf8mb4;

USE fresh_ecommerce;

-- ---------- 条件加列存储过程（MySQL 不支持 ADD COLUMN IF NOT EXISTS，故用动态 SQL） ----------
DELIMITER $$
CREATE PROCEDURE IF NOT EXISTS add_col_if_not_exists(
  IN db  VARCHAR(64), IN tbl VARCHAR(64), IN col VARCHAR(64), IN def VARCHAR(255))
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = db AND TABLE_NAME = tbl AND COLUMN_NAME = col
  ) THEN
    SET @sql = CONCAT('ALTER TABLE `', tbl, '` ADD COLUMN `', col, '` ', def);
    PREPARE stmt FROM @sql;
    EXECUTE stmt;
    DEALLOCATE PREPARE stmt;
  END IF;
END$$
DELIMITER ;

-- ---------- user 表加字段：积分 / 成长值 / 会员等级 ----------
CALL add_col_if_not_exists('fresh_ecommerce', 'user', 'points', "BIGINT NOT NULL DEFAULT 0 COMMENT '积分余额'");
CALL add_col_if_not_exists('fresh_ecommerce', 'user', 'growth', "INT NOT NULL DEFAULT 0 COMMENT '会员成长值'");
CALL add_col_if_not_exists('fresh_ecommerce', 'user', 'member_level_id', "BIGINT NOT NULL DEFAULT 1 COMMENT '会员等级 member_level.id'");

-- ---------- order 表加字段：优惠拆解 ----------
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'coupon_id', "BIGINT DEFAULT NULL COMMENT '使用的优惠券 user_coupon.id'");
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'coupon_discount', "DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '优惠券抵扣金额'");
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'member_discount', "DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '会员折扣抵扣金额'");
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'points_used', "INT NOT NULL DEFAULT 0 COMMENT '使用的积分数量'");
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'points_discount', "DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '积分抵扣金额'");
CALL add_col_if_not_exists('fresh_ecommerce', 'order', 'discount_amount', "DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '总优惠金额 = 会员+优惠券+积分'");

DROP PROCEDURE IF EXISTS add_col_if_not_exists;

-- ---------- 1. 会员等级表 ----------
CREATE TABLE IF NOT EXISTS member_level (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    level         INT           NOT NULL COMMENT '等级序号：1-普通 2-银卡 3-金卡',
    name          VARCHAR(50)   NOT NULL COMMENT '等级名称',
    growth_min    INT           NOT NULL DEFAULT 0 COMMENT '升级所需成长值下限',
    discount_rate DECIMAL(3, 2) NOT NULL DEFAULT 1.00 COMMENT '会员折扣率：1.00=无折扣 0.95=95折',
    points_rate   DECIMAL(4, 2) NOT NULL DEFAULT 1.00 COMMENT '积分倍率：1元消费所得积分（金卡可>1）',
    created_at    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_level (level)
) ENGINE = InnoDB COMMENT = '会员等级表（折扣率 + 积分倍率）';

-- ---------- 2. 优惠券模板表 ----------
CREATE TABLE IF NOT EXISTS coupon_template (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    template_code  VARCHAR(32)   NOT NULL COMMENT '业务唯一码（幂等发券/演示）',
    name           VARCHAR(100)  NOT NULL COMMENT '券名称',
    type           VARCHAR(20)   NOT NULL DEFAULT 'FULL_REDUCTION' COMMENT 'FULL_REDUCTION-满减 DISCOUNT-折扣',
    threshold      DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '使用门槛（满X元可用）',
    amount         DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '满减面额（type=FULL_REDUCTION 使用）',
    discount_rate  DECIMAL(3, 2) NOT NULL DEFAULT 1.00 COMMENT '折扣率（type=DISCOUNT 使用，如 0.90）',
    discount_cap   DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '折扣封顶金额（0=不封顶）',
    total_count    INT           NOT NULL DEFAULT 0 COMMENT '发行总量（0=不限量）',
    claimed_count  INT           NOT NULL DEFAULT 0 COMMENT '已领取数量',
    per_limit     INT            NOT NULL DEFAULT 1 COMMENT '每人限领张数',
    scope          VARCHAR(20)   NOT NULL DEFAULT 'ALL' COMMENT '适用范围：ALL-全场 CATEGORY-指定分类 PRODUCT-指定商品',
    scope_ids      VARCHAR(255)  DEFAULT NULL COMMENT '适用分类/商品 id，逗号分隔（scope=ALL 为空）',
    start_time     DATETIME      NOT NULL COMMENT '领券开始时间',
    end_time       DATETIME      NOT NULL COMMENT '领券结束时间',
    valid_days     INT           NOT NULL DEFAULT 30 COMMENT '领取后有效天数',
    status         TINYINT       NOT NULL DEFAULT 1 COMMENT '状态：1-启用 0-停用',
    created_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_code (template_code),
    KEY idx_status_time (status, end_time)
) ENGINE = InnoDB COMMENT = '优惠券模板表';

-- ---------- 3. 用户券包表 ----------
CREATE TABLE IF NOT EXISTS user_coupon (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    user_id      BIGINT        NOT NULL COMMENT '用户 user.id',
    template_id  BIGINT        NOT NULL COMMENT '优惠券模板 coupon_template.id',
    coupon_code  VARCHAR(32)   NOT NULL COMMENT '券码',
    status       VARCHAR(20)   NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED-未使用 USED-已使用 EXPIRED-已过期',
    claimed_at   DATETIME      NOT NULL COMMENT '领取时间',
    expire_at    DATETIME      NOT NULL COMMENT '过期时间',
    used_at      DATETIME      DEFAULT NULL COMMENT '使用时间',
    order_no     VARCHAR(32)   DEFAULT NULL COMMENT '核销订单号',
    created_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_code (coupon_code),
    KEY idx_user_status (user_id, status),
    KEY idx_template (template_id)
) ENGINE = InnoDB COMMENT = '用户券包表';

-- ---------- 4. 积分流水表 ----------
CREATE TABLE IF NOT EXISTS points_ledger (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    user_id      BIGINT        NOT NULL COMMENT '用户 user.id',
    change_type  VARCHAR(20)   NOT NULL COMMENT 'EARN-获取 SPEND-消费',
    points       INT           NOT NULL COMMENT '变动积分（正数）',
    balance      INT           NOT NULL COMMENT '变动后余额',
    biz_no       VARCHAR(64)   DEFAULT NULL COMMENT '业务单号（订单号等，幂等/溯源）',
    remark       VARCHAR(255)  DEFAULT NULL COMMENT '备注',
    created_at   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_user (user_id),
    KEY idx_biz (biz_no),
    KEY idx_created (created_at)
) ENGINE = InnoDB COMMENT = '积分流水表（每次积分变动均记账）';

-- ============================================================
-- 演示数据（幂等：重复执行结果一致）
-- ============================================================

-- 会员等级：普通 / 银卡 / 金卡
INSERT INTO member_level (level, name, growth_min, discount_rate, points_rate) VALUES
    (1, '普通会员', 0,    1.00, 1.00),
    (2, '银卡会员', 500,  0.95, 1.20),
    (3, '金卡会员', 2000, 0.90, 1.50)
ON DUPLICATE KEY UPDATE name=VALUES(name), growth_min=VALUES(growth_min),
    discount_rate=VALUES(discount_rate), points_rate=VALUES(points_rate);

-- 优惠券模板（演示用，有效期围绕当前时间，保证可领取/可用）
INSERT INTO coupon_template (template_code, name, type, threshold, amount, discount_rate, discount_cap,
    total_count, per_limit, scope, start_time, end_time, valid_days, status) VALUES
    ('NEW30_10',  '新人专享 满30减10', 'FULL_REDUCTION', 30,  10, 1.00, 0, 9999, 1, 'ALL', DATE_SUB(NOW(),INTERVAL 1 DAY), DATE_ADD(NOW(),INTERVAL 30 DAY), 30, 1),
    ('FULL99_15', '满99减15 全场券',  'FULL_REDUCTION', 99,  15, 1.00, 0, 9999, 2, 'ALL', DATE_SUB(NOW(),INTERVAL 1 DAY), DATE_ADD(NOW(),INTERVAL 30 DAY), 30, 1),
    ('FULL199_40','满199减40 全场券', 'FULL_REDUCTION', 199, 40, 1.00, 0, 9999, 1, 'ALL', DATE_SUB(NOW(),INTERVAL 1 DAY), DATE_ADD(NOW(),INTERVAL 30 DAY), 30, 1),
    ('DISCOUNT90','全场9折券（无门槛）', 'DISCOUNT',      0,   0,  0.90, 30, 9999, 1, 'ALL', DATE_SUB(NOW(),INTERVAL 1 DAY), DATE_ADD(NOW(),INTERVAL 30 DAY), 30, 1)
ON DUPLICATE KEY UPDATE name=VALUES(name), threshold=VALUES(threshold), amount=VALUES(amount),
    discount_rate=VALUES(discount_rate), discount_cap=VALUES(discount_cap), status=VALUES(status),
    start_time=VALUES(start_time), end_time=VALUES(end_time);

-- 给消费者初始化演示积分 + 银卡等级（仅供答辩演示）。
-- 只初始化「积分为 0 且没有任何积分流水」的账号：无条件重置会把邀请奖励/消费所得直接抹掉，
-- 且不写流水，导致 points_ledger 净额与 user.points 永久不平。
UPDATE user u SET points = 200, growth = 600, member_level_id = 2
WHERE u.role = 'USER'
  AND COALESCE(u.points, 0) = 0
  AND NOT EXISTS (SELECT 1 FROM points_ledger pl WHERE pl.user_id = u.id);

-- 给所有消费者预发「满99减15」与「全场9折券」各一张（幂等：已发过则跳过）
INSERT INTO user_coupon (user_id, template_id, coupon_code, status, claimed_at, expire_at)
SELECT u.id, t.id, CONCAT('DEMO', t.id, '-', u.id), 'UNUSED', NOW(), DATE_ADD(NOW(), INTERVAL 30 DAY)
FROM user u, coupon_template t
WHERE u.role = 'USER' AND t.template_code IN ('FULL99_15', 'DISCOUNT90')
  AND NOT EXISTS (
    SELECT 1 FROM user_coupon uc WHERE uc.user_id = u.id AND uc.template_id = t.id
  );
