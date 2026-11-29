SET NAMES utf8mb4;
USE ticket_payment;

DROP PROCEDURE IF EXISTS add_wechat_payment_columns;
DELIMITER $$
CREATE PROCEDURE add_wechat_payment_columns()
BEGIN
  -- 逐列判断，缺哪个补哪个
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'prepay_id'
  ) THEN
    ALTER TABLE payment ADD COLUMN prepay_id VARCHAR(64) NULL AFTER paid_at;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'code_url'
  ) THEN
    ALTER TABLE payment ADD COLUMN code_url VARCHAR(512) NULL AFTER prepay_id;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'trade_state'
  ) THEN
    ALTER TABLE payment ADD COLUMN trade_state VARCHAR(32) NULL COMMENT 'NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR' AFTER code_url;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'transaction_id'
  ) THEN
    ALTER TABLE payment ADD COLUMN transaction_id VARCHAR(64) NULL AFTER trade_state;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'event_published'
  ) THEN
    ALTER TABLE payment ADD COLUMN event_published TINYINT(1) NOT NULL DEFAULT 0 AFTER transaction_id;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'updated_at'
  ) THEN
    ALTER TABLE payment ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP AFTER event_published;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'active_order_no'
  ) THEN
    ALTER TABLE payment ADD COLUMN active_order_no VARCHAR(32) GENERATED ALWAYS AS (IF(status = 'INIT', order_no, NULL)) STORED AFTER updated_at;
  END IF;

  -- 逐索引判断，缺哪个补哪个；添加唯一键前先预检重复 INIT 数据
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND INDEX_NAME = 'uk_active_order'
  ) THEN
    IF EXISTS (
      SELECT 1 FROM payment WHERE status = 'INIT' GROUP BY order_no HAVING COUNT(*) > 1
    ) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '存在同一订单多条 INIT 流水，请先清理后再执行迁移';
    END IF;
    ALTER TABLE payment ADD UNIQUE KEY uk_active_order (active_order_no);
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND INDEX_NAME = 'idx_order_status'
  ) THEN
    ALTER TABLE payment ADD KEY idx_order_status (order_no, status);
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND INDEX_NAME = 'idx_status_created'
  ) THEN
    ALTER TABLE payment ADD KEY idx_status_created (status, created_at);
  END IF;

  -- 列注释与 06 建表脚本保持一致（仅注释不一致时才修改）
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment'
      AND COLUMN_NAME = 'status' AND COLUMN_COMMENT = 'INIT/SUCCESS/FAILED/CLOSED'
  ) THEN
    ALTER TABLE payment MODIFY COLUMN status VARCHAR(16) NOT NULL COMMENT 'INIT/SUCCESS/FAILED/CLOSED';
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment'
      AND COLUMN_NAME = 'trade_state' AND COLUMN_COMMENT = 'NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR'
  ) THEN
    ALTER TABLE payment MODIFY COLUMN trade_state VARCHAR(32) NULL COMMENT 'NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR';
  END IF;
END$$
DELIMITER ;

CALL add_wechat_payment_columns();
DROP PROCEDURE add_wechat_payment_columns;
