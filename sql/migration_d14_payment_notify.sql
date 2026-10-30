-- d14 支付宝异步通知幂等事件（2026-10-31）
CREATE TABLE IF NOT EXISTS payment_notify_event (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  notify_id VARCHAR(128) NOT NULL COMMENT '支付宝通知唯一 id',
  trade_no VARCHAR(64) DEFAULT NULL COMMENT '支付宝交易号',
  out_trade_no VARCHAR(64) NOT NULL COMMENT '商户订单号（payment.pay_no）',
  trade_status VARCHAR(32) DEFAULT NULL,
  app_id VARCHAR(64) DEFAULT NULL,
  raw_params TEXT COMMENT '脱敏参数 JSON（不含 sign）',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_notify_id (notify_id),
  KEY idx_out_trade_no (out_trade_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付宝异步通知幂等事件';
