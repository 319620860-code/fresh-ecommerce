-- ============================================================
-- 活动来源可追溯（节气秒杀在真后端上不再丢身份）
--   seckill_activity.source   秒杀活动来源：'solar-term' = 商家在「智能推荐 → 节气推荐」
--                             里采纳生成的；NULL = 商家自建或演示种子
--   presale_activity.source   预售活动来源，取值同上（预售也有节气采纳入口）
--
-- 背景：镜像把采纳来源记在活动对象上并在 GET /api/merchant/activities 里透出，
-- 前端「我的活动」据此显示「节气」角标并提供 SOLAR（节气）筛选；而 Java 侧两张活动表
-- 都没有这一列，MerchantActivityVO 也没有该字段 —— 换真后端后角标恒不显示、
-- SOLAR 页签恒为空列表，「按节气一键开专场」这条创新链路在演示主后端上不可验证。
--
-- 幂等：先探测 information_schema，可重复执行。
-- 刻意不写 USE 语句：本脚本按库名参数执行，写 USE 会在导入临时/克隆库时把目标改回主库。
-- 执行：mysql -uroot -p123456 --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_d18_activity_source.sql
-- ============================================================

SET NAMES utf8mb4;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `seckill_activity` ADD COLUMN `source` VARCHAR(20) DEFAULT NULL COMMENT ''活动来源：solar-term-节气推荐采纳；NULL-商家自建或种子'' AFTER `status`',
  'SELECT ''skip seckill_activity.source exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'seckill_activity' AND COLUMN_NAME = 'source');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `presale_activity` ADD COLUMN `source` VARCHAR(20) DEFAULT NULL COMMENT ''活动来源：solar-term-节气推荐采纳；NULL-商家自建或种子'' AFTER `status`',
  'SELECT ''skip presale_activity.source exists''')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'presale_activity' AND COLUMN_NAME = 'source');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SELECT COUNT(*) AS migrated_columns
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND ((TABLE_NAME = 'seckill_activity' AND COLUMN_NAME = 'source')
      OR (TABLE_NAME = 'presale_activity' AND COLUMN_NAME = 'source'));
