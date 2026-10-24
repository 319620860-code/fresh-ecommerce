-- ============================================================
-- 用户行为埋点表迁移（维度1：个性化推荐数据底座）
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_behavior.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS user_behavior (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    user_id       BIGINT      NOT NULL COMMENT '用户 user.id',
    product_id    BIGINT      NOT NULL COMMENT '商品 product.id',
    behavior_type VARCHAR(20) NOT NULL COMMENT 'VIEW-浏览 CLICK-点击 CART-加购 ORDER-下单 EXPOSE-曝光',
    source        VARCHAR(30) DEFAULT NULL COMMENT '来源：home/list/detail/search/cart 等',
    created_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '行为时间',
    PRIMARY KEY (id),
    KEY idx_user_time (user_id, created_at),
    KEY idx_product_type (product_id, behavior_type)
) ENGINE = InnoDB COMMENT = '用户行为埋点表（个性化推荐数据底座）';
