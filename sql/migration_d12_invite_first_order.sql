-- D12 邀请奖励改为「好友首单支付后到账」：新增 rewarded 标记（历史关系默认已发，避免追溯补发）
ALTER TABLE `invite_record`
  ADD COLUMN `rewarded` TINYINT NOT NULL DEFAULT 1 COMMENT '奖励是否已发放：0 待首单 1 已发/历史' AFTER `code`;
