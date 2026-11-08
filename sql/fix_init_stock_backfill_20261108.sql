-- 期初建账补录 2026-11-08
-- 范围：fresh_ecommerce 主库；不触碰 fresh_ecommerce_iso* 等临时库。
-- 备份：backups/init_stock_backfill_20261108/tables_before_20261108-192800.sql
--       （product / product_batch / stock_log / purchase_order 四表结构+数据）
--
-- 问题：6 个商品的库存与 INIT 批次由种子/初始化直接写入，没有 stock_log，也没有采购单来源，
--       导致「product.stock / 可售批次合计 / 流水末笔余额」三方核对里第三腿无数据可比，
--       「批次 → 采购单 → 流水」链条断开。
-- 处理：按商品 12（有机菠菜）补录口径，逐批次补 1 张 STOCKED 采购单 + 1 条 PURCHASE_IN 流水，
--       并把批次 purchase_id 关联到该单。库存数字与已有流水的前后值一律不改，只新增记录。
--
-- 批次数量说明：商品 10（大闸蟹）有两个可用 INIT 批次（#10 INIT 20 件、#30 INIT-P10-02 40 件），
-- 为保证「每个批次 → 自己的采购单 → 自己的流水」都能追溯，按批次各补一条（0→20、20→60），
-- 而不是按商品合并成一条 0→60（合并会让批次 #30 的 40 件失去批次级来源）。
-- 因此本次共补 7 张采购单、7 条入库流水，覆盖 6 个商品。
--
-- 幂等：每步写入都带 NOT EXISTS / 状态守卫；重复执行只会命中 0 行。
-- 若现场库存或批次数量已被真实业务改动，守卫条件不成立，脚本自动跳过该批次，不会写错账。

SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;

START TRANSACTION;

-- ================= 商品 6 内蒙古草原羔羊腿 2kg：批次 #6 INIT 30 件 =================
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P6', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 6 AND b.product_id = 6 AND p.stock = 30
  AND b.available_qty = 30 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P6');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P6' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 6))
 WHERE id = 6 AND product_id = 6 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P6');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 6, 6, 30, 0, 30,
       'PURCHASE_IN', 'INIT-CAL-20261108-P6',
       '期初建账补录，非业务新采购：商品6 库存 30 件与 INIT 批次均为种子初始化直接写入，补记 0→30 入库流水，使库存=流水累计',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 6 AND b.product_id = 6 AND b.available_qty = 30
  AND (SELECT stock FROM product WHERE id = 6) = 30
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P6')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 6 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P6')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 6 ORDER BY id DESC LIMIT 1), 0) = 0;

-- ================= 商品 8 清远鸡 1只：批次 #8 INIT 60 件 =================
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P8', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 8 AND b.product_id = 8 AND p.stock = 60
  AND b.available_qty = 60 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P8');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P8' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 8))
 WHERE id = 8 AND product_id = 8 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P8');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 8, 8, 60, 0, 60,
       'PURCHASE_IN', 'INIT-CAL-20261108-P8',
       '期初建账补录，非业务新采购：商品8 库存 60 件与 INIT 批次均为种子初始化直接写入，补记 0→60 入库流水，使库存=流水累计',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 8 AND b.product_id = 8 AND b.available_qty = 60
  AND (SELECT stock FROM product WHERE id = 8) = 60
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P8')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 8 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P8')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 8 ORDER BY id DESC LIMIT 1), 0) = 0;

-- ================= 商品 10 阳澄湖大闸蟹：批次 #10 INIT 20 件 + #30 INIT-P10-02 40 件 =================
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P10-B10', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 10 AND b.product_id = 10 AND p.stock = 60
  AND b.available_qty = 20 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B10');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B10' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 10))
 WHERE id = 10 AND product_id = 10 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B10');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 10, 10, 20, 0, 20,
       'PURCHASE_IN', 'INIT-CAL-20261108-P10-B10',
       '期初建账补录，非业务新采购：商品10 第一个 INIT 批次 20 件由种子初始化直接写入，补记 0→20 入库流水',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 10 AND b.product_id = 10 AND b.available_qty = 20
  AND (SELECT stock FROM product WHERE id = 10) = 60
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B10')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 10 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P10-B10')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 10 ORDER BY id DESC LIMIT 1), 0) = 0;

INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P10-B30', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 30 AND b.product_id = 10 AND p.stock = 60
  AND b.available_qty = 40 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B30');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B30' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 10))
 WHERE id = 30 AND product_id = 10 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B30');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 10, 30, 40, 20, 60,
       'PURCHASE_IN', 'INIT-CAL-20261108-P10-B30',
       '期初建账补录，非业务新采购：商品10 第二个 INIT 批次 40 件由种子初始化直接写入，接上一笔余额补记 20→60 入库流水',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 30 AND b.product_id = 10 AND b.available_qty = 40
  AND (SELECT stock FROM product WHERE id = 10) = 60
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P10-B30')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 10 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P10-B30')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 10 ORDER BY id DESC LIMIT 1), 0) = 20;

-- ================= 商品 11 手工虾饺皇：批次 #11 INIT 120 件 =================
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P11', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 11 AND b.product_id = 11 AND p.stock = 120
  AND b.available_qty = 120 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P11');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P11' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 11))
 WHERE id = 11 AND product_id = 11 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P11');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 11, 11, 120, 0, 120,
       'PURCHASE_IN', 'INIT-CAL-20261108-P11',
       '期初建账补录，非业务新采购：商品11 库存 120 件与 INIT 批次均为种子初始化直接写入，补记 0→120 入库流水，使库存=流水累计',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 11 AND b.product_id = 11 AND b.available_qty = 120
  AND (SELECT stock FROM product WHERE id = 11) = 120
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P11')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 11 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P11')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 11 ORDER BY id DESC LIMIT 1), 0) = 0;

-- ================= 商品 13 有机西红柿 2kg：批次 #13 INIT 100 件 =================
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P13', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 13 AND b.product_id = 13 AND p.stock = 100
  AND b.available_qty = 100 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P13');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P13' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 13))
 WHERE id = 13 AND product_id = 13 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P13');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 13, 13, 100, 0, 100,
       'PURCHASE_IN', 'INIT-CAL-20261108-P13',
       '期初建账补录，非业务新采购：商品13 库存 100 件与 INIT 批次均为种子初始化直接写入，补记 0→100 入库流水，使库存=流水累计',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 13 AND b.product_id = 13 AND b.available_qty = 100
  AND (SELECT stock FROM product WHERE id = 13) = 100
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P13')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 13 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P13')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 13 ORDER BY id DESC LIMIT 1), 0) = 0;

-- ================= 商品 15 智利车厘子：批次 #15 INIT 50 件（商家 2） =================
INSERT INTO purchase_order
  (purchase_no, merchant_id, product_id, quantity, returned_qty, supplier_id, supplier,
   unit_price, batch_no, produced_at, expires_at, status, remark, created_at, stocked_at)
SELECT 'CG-INIT-CAL-20261108-P15', b.merchant_id, b.product_id, b.available_qty, 0, NULL, NULL,
       p.cost_price, b.batch_no,
       COALESCE(b.produced_at, DATE(b.created_at)),
       CONCAT(b.expires_at, ' 23:59:59'),
       'STOCKED',
       '期初建账补录，非业务新采购：INIT 批次由种子初始化直接写入库存，无采购单与入库流水；按商品成本价补记来源，仅用于库存/损耗成本可追溯，不产生真实付款义务',
       NOW(), NOW()
FROM product_batch b JOIN product p ON p.id = b.product_id
WHERE b.id = 15 AND b.product_id = 15 AND p.stock = 50
  AND b.available_qty = 50 AND b.status = 1 AND b.purchase_id IS NULL
  AND NOT EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P15');

UPDATE product_batch
   SET purchase_id = (SELECT id FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P15' ORDER BY id LIMIT 1),
       produced_at = COALESCE(produced_at, DATE(created_at)),
       unit_cost = COALESCE(unit_cost, (SELECT cost_price FROM product WHERE id = 15))
 WHERE id = 15 AND product_id = 15 AND purchase_id IS NULL
   AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P15');

INSERT INTO stock_log
  (merchant_id, product_id, batch_id, change_qty, before_stock, after_stock,
   biz_type, biz_no, remark, reason_code, operator_id, created_at)
SELECT b.merchant_id, 15, 15, 50, 0, 50,
       'PURCHASE_IN', 'INIT-CAL-20261108-P15',
       '期初建账补录，非业务新采购：商品15 库存 50 件与 INIT 批次均为种子初始化直接写入，补记 0→50 入库流水，使库存=流水累计',
       NULL, NULL, NOW()
FROM product_batch b
WHERE b.id = 15 AND b.product_id = 15 AND b.available_qty = 50
  AND (SELECT stock FROM product WHERE id = 15) = 50
  AND EXISTS (SELECT 1 FROM purchase_order WHERE purchase_no = 'CG-INIT-CAL-20261108-P15')
  AND NOT EXISTS (SELECT 1 FROM stock_log WHERE product_id = 15 AND biz_type = 'PURCHASE_IN' AND biz_no = 'INIT-CAL-20261108-P15')
  AND COALESCE((SELECT after_stock FROM stock_log WHERE product_id = 15 ORDER BY id DESC LIMIT 1), 0) = 0;

COMMIT;

-- ============ 补录后核验 ============
-- 1) 本次补录写入条数（重复执行时新增应为 0）
SELECT (SELECT COUNT(*) FROM stock_log WHERE biz_no LIKE 'INIT-CAL-20261108-%') AS init_logs,
       (SELECT COUNT(*) FROM purchase_order WHERE purchase_no LIKE 'CG-INIT-CAL-20261108-%') AS init_pos,
       (SELECT COUNT(*) FROM purchase_order WHERE purchase_no LIKE 'CG-INIT-CAL-20261108-%' AND status = 'STOCKED') AS init_pos_stocked;

-- 2) 全库三方核对（三条腿：stock / 可售批次合计 / 流水末笔余额）
SELECT p.id, p.name, p.stock,
       (SELECT COALESCE(SUM(available_qty), 0) FROM product_batch b
         WHERE b.product_id = p.id AND b.status = 1) AS batch_active,
       (SELECT after_stock FROM stock_log l
         WHERE l.product_id = p.id ORDER BY l.id DESC LIMIT 1) AS log_last,
       p.stock - (SELECT COALESCE(SUM(available_qty), 0) FROM product_batch b
                   WHERE b.product_id = p.id AND b.status = 1) AS diff_stock_batch,
       p.stock - COALESCE((SELECT after_stock FROM stock_log l
                            WHERE l.product_id = p.id ORDER BY l.id DESC LIMIT 1), 0) AS diff_stock_log
  FROM product p
 ORDER BY p.id;

-- 3) 无流水商品数（应为 0）
SELECT COUNT(*) AS products_without_log
  FROM product p
 WHERE NOT EXISTS (SELECT 1 FROM stock_log s WHERE s.product_id = p.id);

-- 4) 批次 → 采购单 → 流水 链路（6 个商品 7 个批次，purchase_in_logs 应各为 1）
SELECT b.id AS batch_id, b.product_id, b.batch_no, b.available_qty, b.purchase_id,
       po.purchase_no, po.quantity AS po_qty, po.unit_price, po.status AS po_status,
       (SELECT COUNT(*) FROM stock_log l WHERE l.batch_id = b.id AND l.biz_type = 'PURCHASE_IN') AS purchase_in_logs
  FROM product_batch b
  LEFT JOIN purchase_order po ON po.id = b.purchase_id
 WHERE b.product_id IN (6, 8, 10, 11, 13, 15) AND b.status = 1
 ORDER BY b.id;

-- 5) 补录商品流水链路连续性（before_stock 必须等于上一笔 after_stock，断点应为 0）
SELECT COUNT(*) AS chain_breaks
  FROM (
        SELECT l.id, l.before_stock,
               LAG(l.after_stock) OVER (PARTITION BY l.product_id ORDER BY l.id) AS prev_after
          FROM stock_log l
         WHERE l.product_id IN (6, 8, 10, 11, 13, 15)
       ) t
 WHERE t.prev_after IS NOT NULL AND t.before_stock <> t.prev_after;

-- 6) 发布闸门硬指标（negative_stock=0，stock_batch_diff=0）
SELECT COUNT(*) AS negative_stock FROM product WHERE stock < 0;
SELECT COUNT(*) AS stock_batch_diff
  FROM product p
 WHERE p.stock <> (SELECT COALESCE(SUM(available_qty), 0) FROM product_batch b
                    WHERE b.product_id = p.id AND b.status = 1);

-- ============ 回滚（仅在补录后这些商品未发生其他库存业务时使用） ============
-- START TRANSACTION;
-- DELETE FROM stock_log WHERE biz_no LIKE 'INIT-CAL-20261108-%' AND biz_type = 'PURCHASE_IN';
-- UPDATE product_batch SET purchase_id = NULL
--  WHERE id IN (6, 8, 10, 30, 11, 13, 15) AND product_id IN (6, 8, 10, 11, 13, 15);
-- DELETE FROM purchase_order WHERE purchase_no LIKE 'CG-INIT-CAL-20261108-%';
-- COMMIT;
-- 或整表恢复：mysql -uroot -p fresh_ecommerce < backups/init_stock_backfill_20261108/tables_before_20261108-192800.sql
