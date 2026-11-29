SET NAMES utf8mb4;
USE ticket_payment;

DROP PROCEDURE IF EXISTS add_wechat_payment_columns;
DELIMITER $$
CREATE PROCEDURE add_wechat_payment_columns()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'prepay_id'
  ) THEN
    ALTER TABLE payment
      ADD COLUMN prepay_id VARCHAR(64) NULL AFTER paid_at,
      ADD COLUMN code_url VARCHAR(512) NULL AFTER prepay_id,
      ADD COLUMN trade_state VARCHAR(32) NULL AFTER code_url,
      ADD COLUMN transaction_id VARCHAR(64) NULL AFTER trade_state,
      ADD COLUMN event_published TINYINT(1) NOT NULL DEFAULT 0 AFTER transaction_id,
      ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER event_published,
      ADD COLUMN active_order_no VARCHAR(32) GENERATED ALWAYS AS (IF(status = 'INIT', order_no, NULL)) STORED AFTER updated_at;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND INDEX_NAME = 'uk_active_order'
  ) THEN
    ALTER TABLE payment
      ADD UNIQUE KEY uk_active_order (active_order_no),
      ADD KEY idx_order_status (order_no, status),
      ADD KEY idx_status_created (status, created_at);
  END IF;
END$$
DELIMITER ;

CALL add_wechat_payment_columns();
DROP PROCEDURE add_wechat_payment_columns;
