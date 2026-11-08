-- 库存账实补录：商品 12（有机菠菜 300g）入库来源补齐
-- 执行日期：2026-11-08
-- 范围：仅 fresh_ecommerce 主库；不触碰 fresh_ecommerce_iso* 等临时库。
-- 备份：backups/inventory_calibration_20261108/tables_before_p12_backfill_20261108-151145.sql
--
-- 现状：
--   product 12 stock = 300，cost_price = 7.43，expiry_date = 2026-11-11
--   product_batch 31（PREPUB-20261108-12）quantity/available_qty = 300，unit_cost = 7.43，purchase_id = NULL
--   stock_log 末笔 id=194 为 EXPIRE -80（after_stock=0），其后无任何入库流水
-- 问题：300 件可售与批次均由播种闸门回填，账上「库存=流水累计」断裂，且到期报废的成本没有来源。
-- 处理：补 1 张 STOCKED 采购入库单 + 1 条 PURCHASE_IN 流水（0→300），并把批次 purchase_id 关联到该单；
--       商品库存保持 300 不动作（保留可售），成本口径沿用现有 7.43/件。
-- 幂等：所有写入均带 NOT EXISTS / 状态守卫，重复执行不产生重复单据或重复流水。
-- 若现场已发生真实库存业务（stock != 300 或末笔流水 != 0），本脚本的写入守卫会自动跳过，
-- 此时应先人工核对，不要强行补录。

-- 表字符集为 utf8mb4_unicode_ci；变量比较需显式对齐 collation，避免 utf8mb4_0900_ai_ci 冲突
SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;
SET @purchase_no = 'CG-CAL-20261108-P12';

START TRANSACTION;

-- 1) 采购入库单：与批次数量、单价、到期日一致，状态 STOCKED
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT @purchase_no, 1, 12, 300, 0, NULL, NULL,
       7.43, 'PREPUB-20261108-12', '2026-11-08 00:00:00', '2026-11-11 23:59:59',
       'STOCKED',
       '发布前账实补录（非业务新采购）：PREPUB-20261108-12 批次 300 件由播种闸门回填、无入库流水；按商品成本口径 7.43/件补记采购入库单，仅用于库存与损耗成本可追溯，不产生真实采购付款义务',
       NOW(), NOW()
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = @purchase_no)
  AND EXISTS (SELECT 1 FROM product WHERE id = 12 AND stock = 300)
  AND EXISTS (SELECT 1 FROM product_batch
               WHERE id = 31 AND product_id = 12 AND batch_no = 'PREPUB-20261108-12'
                 AND quantity = 300 AND available_qty = 300 AND status = 1)
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 12 ORDER BY id DESC LIMIT 1), 0) = 0;

-- 2) 批次关联采购单（仅当批次仍无来源单、且单据已存在时写入）
UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = @purchase_no ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, '2026-11-08'),
       unit_cost = COALESCE(unit_cost, 7.43)
 WHERE id = 31
   AND product_id = 12
   AND batch_no = 'PREPUB-20261108-12'
   AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = @purchase_no);

-- 3) 入库流水：before=0（上一笔 EXPIRE 后余额）→ after=300（当前商品库存），差额 = 入库数量
INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT 1, 12, 31, 300, 0, 300,
       'PURCHASE_IN', @purchase_no,
       '发布前账实补录（非业务新采购）：商品12 原有300件可售、批次PREPUB-20261108-12 300件但无入库流水；按成本价7.43/件补记采购入库，使库存=流水累计（0→300），不产生真实采购付款',
       NULL, NULL, NOW()
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM stock_log
                   WHERE product_id = 12 AND biz_type = 'PURCHASE_IN' AND biz_no = @purchase_no)
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = @purchase_no)
  AND (SELECT stock FROM product WHERE id = 12) = 300
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 12 ORDER BY id DESC LIMIT 1), 0) = 0;

-- 4) 同步收口：与 PurchaseServiceImpl#receive 同口径，补货到位后关闭待处理的低库存预警
--    （id=14 为 2026-11-08 00:00:32 库存归零时生成，库存已回 300，不应继续挂 PENDING）
UPDATE stock_alert
   SET status = 'HANDLED', handled_at = NOW()
 WHERE product_id = 12
   AND alert_type = 'LOW_STOCK'
   AND status = 'PENDING'
   AND EXISTS (SELECT 1 FROM stock_log
                WHERE product_id = 12 AND biz_type = 'PURCHASE_IN' AND biz_no = @purchase_no);

COMMIT;

-- ============ 补录后核验 ============
-- 三方一致（stock / 批次可售 / 流水末余额 应为 300/300/300，差额 0）
SELECT p.id, p.name, p.stock,
       (SELECT COALESCE(SUM(available_qty), 0) FROM product_batch b
         WHERE b.product_id = p.id AND b.status = 1) AS batch_active,
       (SELECT after_stock FROM stock_log l
         WHERE l.product_id = p.id ORDER BY l.id DESC LIMIT 1) AS log_last,
       p.stock
         - (SELECT COALESCE(SUM(available_qty), 0) FROM product_batch b
             WHERE b.product_id = p.id AND b.status = 1) AS diff_stock_batch,
       p.stock
         - COALESCE((SELECT after_stock FROM stock_log l
                      WHERE l.product_id = p.id ORDER BY l.id DESC LIMIT 1), 0) AS diff_stock_log,
       p.cost_price
  FROM product p
 WHERE p.id = 12;

-- 批次→采购单→流水追溯链
SELECT b.id AS batch_id, b.batch_no, b.quantity, b.available_qty, b.unit_cost,
       b.expires_at, b.status, b.purchase_id,
       po.purchase_no, po.status AS po_status, po.quantity AS po_qty,
       po.unit_price AS po_price, po.returned_qty,
       (SELECT COUNT(*) FROM stock_log l
         WHERE l.batch_id = b.id AND l.biz_type = 'PURCHASE_IN') AS purchase_in_logs
  FROM product_batch b
  LEFT JOIN purchase_order po ON po.id = b.purchase_id
 WHERE b.id = 31;

-- 商品 12 流水链路连续性（应为 0 条断点）
SELECT COUNT(*) AS chain_breaks
  FROM (
        SELECT l.id, l.before_stock,
               LAG(l.after_stock) OVER (ORDER BY l.id) AS prev_after
          FROM stock_log l
         WHERE l.product_id = 12
       ) t
 WHERE t.prev_after IS NOT NULL AND t.before_stock <> t.prev_after;

-- 全库发布闸门硬指标（negative_stock 应为 0，stock_batch_diff 应为 0）
SELECT COUNT(*) AS negative_stock FROM product WHERE stock < 0;
SELECT COUNT(*) AS stock_batch_diff
  FROM product p
 WHERE p.stock <> (SELECT COALESCE(SUM(available_qty), 0) FROM product_batch b
                    WHERE b.product_id = p.id AND b.status = 1);

-- 报废成本口径（到期报废时应为 300 × 7.43 = 2229.00，而非凭空数字）
SELECT 300 * 7.43 AS expected_writeoff_amount;

-- ============ 回滚（仅在补录后商品 12 未发生其他库存业务时使用） ============
-- START TRANSACTION;
-- DELETE FROM stock_log
--  WHERE product_id = 12 AND biz_type = 'PURCHASE_IN' AND biz_no = 'CG-CAL-20261108-P12';
-- UPDATE product_batch
--    SET purchase_id = NULL
--  WHERE id = 31 AND product_id = 12 AND batch_no = 'PREPUB-20261108-12';
-- UPDATE stock_alert
--    SET status = 'PENDING', handled_at = NULL
--  WHERE product_id = 12 AND alert_type = 'LOW_STOCK' AND id = 14;
-- DELETE FROM purchase_order
--  WHERE purchase_no = 'CG-CAL-20261108-P12' AND status = 'STOCKED';
-- COMMIT;
-- 或整表恢复：mysql -uroot -p fresh_ecommerce < backups/inventory_calibration_20261108/tables_before_p12_backfill_20261108-151145.sql
