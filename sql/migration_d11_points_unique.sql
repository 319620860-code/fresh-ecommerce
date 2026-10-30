-- D11 积分账本幂等唯一键：先清理历史重复 biz_no（保留最早一条），再建唯一索引。
-- 背景：签到/邀请等「先查后插」在并发下可双领，必须由 DB 唯一键兜底。
DELETE p1 FROM points_ledger p1
JOIN points_ledger p2 ON p1.biz_no = p2.biz_no AND p1.biz_no IS NOT NULL AND p1.id > p2.id;
CREATE UNIQUE INDEX uk_points_bizno ON points_ledger (biz_no);
