-- rta fixture cleanup (scoped to rta% users / their orders / their merchant rows).
-- FK-free schema: delete dependents first. Stock is restored by reversing the net
-- stock_log delta of the fixture order numbers, then the logs are removed.
-- Safe to rerun: the stock UPDATE sums only rows still present.

-- 0) snapshot of what will be removed
SELECT 'BEFORE users' k, COUNT(*) v FROM user WHERE username LIKE 'rta%'
UNION ALL SELECT 'BEFORE merchants', COUNT(*) FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'BEFORE orders', COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'BEFORE stock_log', COUNT(*) FROM stock_log WHERE operator_id IN (SELECT id FROM user WHERE username LIKE 'rta%') OR biz_no IN (SELECT order_no FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

-- 1) restore product stock from remaining fixture stock logs
UPDATE product p
JOIN (
  SELECT product_id, -SUM(change_qty) AS add_qty
  FROM stock_log
  WHERE operator_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
     OR biz_no IN (SELECT order_no FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'))
  GROUP BY product_id
) x ON x.product_id = p.id
SET p.stock = p.stock + x.add_qty;

-- 2) dependent rows keyed by user / order / merchant
DELETE FROM notification
WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR biz_no LIKE 'PAID:F2026102904%'
   OR biz_no LIKE 'SHIPPED:F2026102904%'
   OR biz_no LIKE '%AS321816667144B1%'
   OR biz_no LIKE '%AS3218238226E6D7%'
   OR biz_no LIKE '%AS3218255135AF52%'
   OR biz_no LIKE 'INV_APPLY:9' OR biz_no LIKE 'INV_APPLY:10'
   OR biz_no LIKE 'INV_APPLY:11' OR biz_no LIKE 'INV_APPLY:12'
   OR biz_no LIKE 'INV_CANCEL:11';

DELETE FROM points_ledger WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');
DELETE FROM user_behavior WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');
DELETE FROM user_coupon WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');
DELETE FROM cart_item WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');
DELETE FROM address WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');

DELETE FROM logistics_trace WHERE order_id IN (
  SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM order_item_batch WHERE order_id IN (
  SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM order_item WHERE order_id IN (
  SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM order_refund_item WHERE refund_id IN (
  SELECT id FROM order_refund WHERE order_id IN (
    SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')));
DELETE FROM order_refund WHERE order_id IN (
  SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM payment WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM invoice WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM review WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM aftersale_ticket WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM merchant_settlement
WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'))
   OR order_no IN (SELECT order_no FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM temperature_record
WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'))
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM sla_alert
WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'))
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM platform_ticket WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM presale_order WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM seckill_order WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR order_id IN (SELECT id FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM stock_log
WHERE operator_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR biz_no IN (SELECT order_no FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
   OR merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM supplier WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM purchase_order WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM product_batch WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM merchant_promo WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM merchant_withdrawal WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM sales_daily WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM rider WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));
DELETE FROM product WHERE merchant_id IN (SELECT id FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%'));

DELETE FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');
DELETE FROM user WHERE username LIKE 'rta%';

-- 3) assertions
SELECT 'AFTER users' k, COUNT(*) v FROM user WHERE username LIKE 'rta%'
UNION ALL SELECT 'AFTER merchants', COUNT(*) FROM merchant WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER orders', COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER stock_log', COUNT(*) FROM stock_log WHERE operator_id IN (SELECT id FROM user WHERE username LIKE 'rta%') OR biz_no LIKE 'F2026102904%'
UNION ALL SELECT 'AFTER address', COUNT(*) FROM address WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER cart', COUNT(*) FROM cart_item WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER notification', COUNT(*) FROM notification WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER invoice', COUNT(*) FROM invoice WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER review', COUNT(*) FROM review WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER aftersale', COUNT(*) FROM aftersale_ticket WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%')
UNION ALL SELECT 'AFTER payment', COUNT(*) FROM payment WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'rta%');

SELECT id, stock FROM product WHERE id IN (1,4);
