-- ============================================================
-- 已合并：本脚本不再包含建索引逻辑。
--
-- 原职责（清理重复 biz_no + 建 uk_points_bizno）已并入 migration_points_ledger_unique.sql，
-- 由该脚本统一按「最小 id 去重 → 判存加唯一键 → 兼容已有同义唯一索引」执行。
--
-- 保留本文件仅为兼容既有执行清单与历史记录：重复执行不会产生任何变更。
-- 新环境执行顺序：先跑 migration_points_ledger_unique.sql，本文件无需执行。
-- ============================================================
SET NAMES utf8mb4;

SELECT 'migration_d11_points_unique.sql 已合并至 migration_points_ledger_unique.sql，无需单独执行' AS notice;
