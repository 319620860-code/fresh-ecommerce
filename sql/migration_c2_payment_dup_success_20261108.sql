-- ============================================================
-- P1-2：存量「同一订单/合单重复 SUCCESS 支付单」处置（幂等）
--
-- 背景：唯一约束只能拦住未来的重复 PENDING，历史上已经「两张都支付成功」的数据必须给出可执行处置。
-- 口径：同一订单（group_no 为空时按 order_id）或同一合单（group_no）下，保留 id 最小的一张作为有效支付，
--       其余 SUCCESS 视为重复扣款。
--   · 演示/MOCK 渠道：本地无真实出金，脚本直接置 REFUNDED 并写入退款单号 DUP+pay_no，金额=该笔支付额；
--   · ALIPAY 真实渠道：脚本只输出待人工退款清单，不改账（真实退款必须在商户平台按交易号发起）。
-- 幂等：所有更正语句都限定 status='SUCCESS'，重复执行不会二次冲正、不会重复打印已处理行。
-- ============================================================
SET NAMES utf8mb4;
USE fresh_ecommerce;

-- 1) 全量清单（含 mock / 真实渠道），供人工核对
SELECT p.id, p.pay_no, p.order_id, p.group_no, p.user_id, p.channel, p.mock,
       p.amount, p.status, p.paid_at, p.transaction_id,
       k.pay_no AS keep_pay_no, k.id AS keep_id, d.success_count
FROM payment p
JOIN (
  SELECT pending_key, MIN(id) AS keep_id, COUNT(*) AS success_count
  FROM (
    SELECT id,
           CASE WHEN group_no IS NULL OR group_no = '' THEN CONCAT('O', order_id)
                ELSE CONCAT('G', group_no) END AS pending_key
    FROM payment
    WHERE status = 'SUCCESS'
  ) t
  GROUP BY pending_key
  HAVING COUNT(*) > 1
) d ON (CASE WHEN p.group_no IS NULL OR p.group_no = '' THEN CONCAT('O', p.order_id)
             ELSE CONCAT('G', p.group_no) END) = d.pending_key
JOIN payment k ON k.id = d.keep_id
WHERE p.status = 'SUCCESS'
ORDER BY d.pending_key, p.id;

-- 2) MOCK/演示渠道自动冲正：保留最早一张，其余置 REFUNDED（本地台账层面已退款）
UPDATE payment p
JOIN payment q
  ON q.status = 'SUCCESS'
 AND p.status = 'SUCCESS'
 AND p.mock = 1
 AND (CASE WHEN q.group_no IS NULL OR q.group_no = '' THEN CONCAT('O', q.order_id)
           ELSE CONCAT('G', q.group_no) END)
   = (CASE WHEN p.group_no IS NULL OR p.group_no = '' THEN CONCAT('O', p.order_id)
           ELSE CONCAT('G', p.group_no) END)
 AND q.id < p.id
SET p.status = 'REFUNDED',
    p.refund_no = CONCAT('DUP', p.pay_no),
    p.refund_amount = p.amount,
    p.refund_time = NOW();

-- 3) ALIPAY 真实渠道待人工退款清单（脚本不改账）
--    处置步骤：
--      ① 以 pay_no / transaction_id 登录支付宝商户平台查询交易；
--      ② 对非保留的那笔按「全额退款」发起退款，退款单号建议 DUP+pay_no（与本地台账一致）；
--      ③ 退款到账后手工执行下方 UPDATE（把 <ID> 替换为清单里的 id）。
SELECT p.id, p.pay_no, p.order_id, p.group_no, p.user_id, p.amount, p.transaction_id, p.paid_at
FROM payment p
JOIN payment q
  ON q.status = 'SUCCESS'
 AND p.status = 'SUCCESS'
 AND p.channel = 'ALIPAY'
 AND (CASE WHEN q.group_no IS NULL OR q.group_no = '' THEN CONCAT('O', q.order_id)
           ELSE CONCAT('G', q.group_no) END)
   = (CASE WHEN p.group_no IS NULL OR p.group_no = '' THEN CONCAT('O', p.order_id)
           ELSE CONCAT('G', p.group_no) END)
 AND q.id < p.id;

-- ④ 人工退款完成后逐条执行（示例，需替换 ID）：
-- UPDATE payment SET status='REFUNDED', refund_no=CONCAT('DUP', pay_no),
--        refund_amount=amount, refund_time=NOW()
-- WHERE id = <ID> AND status='SUCCESS' AND channel='ALIPAY';

-- 4) 核对：应为 0 行
SELECT COUNT(*) AS success_dup_left FROM (
  SELECT CASE WHEN group_no IS NULL OR group_no = '' THEN CONCAT('O', order_id)
              ELSE CONCAT('G', group_no) END AS k
  FROM payment WHERE status = 'SUCCESS'
  GROUP BY k HAVING COUNT(*) > 1
) t;
