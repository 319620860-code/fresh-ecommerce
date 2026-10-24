-- ============================================================
-- 迁移脚本：新增 sales_daily（商品销量日汇总表）
-- 用途：销量预测（移动平均 / 指数平滑 / 线性回归）的数据源
-- 可重复执行
-- ============================================================
USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS sales_daily (
    id          BIGINT         NOT NULL AUTO_INCREMENT,
    stat_date   DATE           NOT NULL COMMENT '统计日期',
    product_id  BIGINT         NOT NULL COMMENT '商品 product.id',
    merchant_id BIGINT         NOT NULL COMMENT '商家 merchant.id',
    quantity    INT            NOT NULL DEFAULT 0 COMMENT '当日销量（件）',
    amount      DECIMAL(10, 2) NOT NULL DEFAULT 0.00 COMMENT '当日销售额（元）',
    created_at  DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_date_product (stat_date, product_id),
    KEY idx_product (product_id),
    KEY idx_date (stat_date)
) ENGINE = InnoDB COMMENT = '商品销量日汇总表（销量预测数据源）';
