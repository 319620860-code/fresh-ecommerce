-- 会员定向发券：优惠券模板支持会员等级门槛（0=全部用户 2=银卡及以上 3=金卡及以上）
ALTER TABLE coupon_template
    ADD COLUMN member_level_id INT NOT NULL DEFAULT 0 COMMENT '会员等级定向：0-全部 2-银卡及以上 3-金卡及以上' AFTER scope;
