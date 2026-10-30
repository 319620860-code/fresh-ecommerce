-- D10 邀请有礼：邀请关系与双向积分奖励（市场拉新）
CREATE TABLE IF NOT EXISTS `invite_record` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `inviter_id` BIGINT NOT NULL,
  `invitee_id` BIGINT NOT NULL,
  `code` VARCHAR(16) COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` DATETIME DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_invite_invitee` (`invitee_id`),
  KEY `idx_invite_inviter` (`inviter_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='邀请关系（一个被邀请人仅绑定一次）';
