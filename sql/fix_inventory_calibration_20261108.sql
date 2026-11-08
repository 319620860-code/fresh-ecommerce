-- 库存账实校准 2026-11-08
-- 口径：以 stock_log 最后一笔 after_stock 为账；product.stock 与 product_batch 可售量向该值对齐。
-- 范围：仅 fresh_ecommerce 主库；不触碰 fresh_ecommerce_iso* 等临时库。
-- 备份：backups/inventory_calibration_20261108/tables_before_20261108-150638.sql
--
-- 商品 4（云南蓝莓）：stock_log 末余额 38；product.stock=39；product_batch#4 可售=39。
-- 成因：流水快照在 id=159 处断点（before 39 而上一笔 after 40），批次台账多出 1 件；
--       2026-11-08 01:09 播种闸门按「批次合计 > 商品库存」把商品库存抬回 39，掩盖了差额。
-- 处理：商品库存 -1、批次可售 -1，写 MANUAL 调整流水一条，三方统一为 38。
--
-- 商品 12（有机菠菜）：stock_log 末余额 0；product.stock=300；PREPUB-20261108-12 批次 300 无入库流水。
-- 处理：归属不明，本次不校准，仅留档。

START TRANSACTION;

-- 前置校验：仅当现场值仍为 39 时才执行，避免覆盖其他并发变更
UPDATE product
   SET stock = 38
 WHERE id = 4
   AND stock = 39;

UPDATE product_batch
   SET available_qty = 38
 WHERE id = 4
   AND product_id = 4
   AND available_qty = 39;

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
VALUES
  (1, 4, 4, -1, 39, 38,
   'MANUAL', 'CAL-20261108-P4',
   '账实校准补偿：按库存流水末余额38下调商品库存39→38、批次INIT可售39→38；差额为历史快照断点与批次对齐造成，非业务出库',
   NULL, NULL, NOW());

COMMIT;

-- 校准后核验（三方应为 38/38/38）
SELECT p.id, p.stock,
       (SELECT SUM(available_qty) FROM product_batch b WHERE b.product_id = p.id AND b.status = 1) AS batch_active,
       (SELECT after_stock FROM stock_log l WHERE l.product_id = p.id ORDER BY l.id DESC LIMIT 1) AS log_last
  FROM product p WHERE p.id = 4;

-- 回滚（仅在本次校准之后该商品未发生其他库存业务时使用）
-- START TRANSACTION;
-- DELETE FROM stock_log WHERE product_id = 4 AND biz_no = 'CAL-20261108-P4';
-- UPDATE product_batch SET available_qty = 39 WHERE id = 4 AND product_id = 4;
-- UPDATE product SET stock = 39 WHERE id = 4;
-- COMMIT;
