-- ============================================================
-- 站外投放渠道可追溯（可投放性）
--   order.traffic_source  下单时的站外渠道短码：落地页 URL 上的 ?src=moments-post
--                         由前端存进会话，随请求头 X-Traffic-Source 带回，建单时落库。
--                         NULL = 自然流量、历史单、演示种子单（读数里统一归 (direct) 桶）。
--
-- 背景：站内位归因早就有（behavior.source 记 home/list/detail/search/cart + RecommendAttribution
-- 7 天成交归因），但「这条链接带来几单」一直没有落点——订单表里 channel 是支付渠道、
-- source 是活动来源（solar-term），都不是流量渠道。对标实测的三项里，可投放性是唯一
-- 一处「能生成链接但追不回效果」的空档，补一列 + 一个分组读数即可闭合。
--
-- 幂等：先探测 information_schema，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行，写 USE 会在导入临时/克隆库时把目标改回主库。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d19_traffic_source.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `order` ADD COLUMN `traffic_source` VARCHAR(64) DEFAULT NULL COMMENT ''站外投放渠道短码（?src= 经 X-Traffic-Source 落库；NULL=自然流量或历史单）'' AFTER `platform_rider`',
  'SELECT ''skip order.traffic_source exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order' AND COLUMN_NAME = 'traffic_source');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- 渠道分组读数按 (merchant_id, status, created_at) 过滤后 GROUP BY traffic_source，
-- 已有 idx_merchant / idx_status_created，列基数极低（渠道码是几十个），不再单独建索引。

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'order' AND COLUMN_NAME = 'traffic_source';
