-- 地址定位硬卡（2026-11-09）：新增「无法定位·申请人工可配送豁免」标记列
-- 保存地址时若高德无法解析坐标（latitude/longitude 为空）且未勾选豁免，则后端拒绝落库。
ALTER TABLE `address`
    ADD COLUMN `unlocatable` tinyint NOT NULL DEFAULT 0 COMMENT '是否无法定位·申请人工可配送豁免：1-是 0-否';
