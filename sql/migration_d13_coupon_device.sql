-- D13 新人券设备维度限领：记录领取设备指纹
ALTER TABLE `user_coupon`
  ADD COLUMN `device_id` VARCHAR(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '领取设备指纹（新人券同设备限领）' AFTER `order_no`,
  ADD KEY `idx_uc_device` (`device_id`);
