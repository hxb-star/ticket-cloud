SET NAMES utf8mb4;
USE ticket_payment;

-- 已有库的微信退款字段迁移。逐列判断，缺哪个补哪个。
DROP PROCEDURE IF EXISTS add_wechat_refund_columns;
DELIMITER $$
CREATE PROCEDURE add_wechat_refund_columns()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'refund_status'
  ) THEN
    ALTER TABLE payment ADD COLUMN refund_status VARCHAR(16) NOT NULL DEFAULT 'NONE'
      COMMENT 'NONE/REFUNDING/SUCCESS/FAILED' AFTER event_published;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'refund_id'
  ) THEN
    ALTER TABLE payment ADD COLUMN refund_id VARCHAR(64) NULL AFTER refund_status;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'refund_amount'
  ) THEN
    ALTER TABLE payment ADD COLUMN refund_amount DECIMAL(10,2) NULL AFTER refund_id;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'refunded_at'
  ) THEN
    ALTER TABLE payment ADD COLUMN refunded_at DATETIME NULL AFTER refund_amount;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'refund_reason'
  ) THEN
    ALTER TABLE payment ADD COLUMN refund_reason VARCHAR(255) NULL AFTER refunded_at;
  END IF;

  IF NOT EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = 'ticket_payment' AND TABLE_NAME = 'payment' AND INDEX_NAME = 'idx_refund_status'
  ) THEN
    ALTER TABLE payment ADD KEY idx_refund_status (refund_status, updated_at);
  END IF;

  -- 存量行（包括迁移后新增但未赋默认值的情况）统一回填 NONE
  UPDATE payment SET refund_status = 'NONE' WHERE refund_status IS NULL;
END$$
DELIMITER ;

CALL add_wechat_refund_columns();
DROP PROCEDURE add_wechat_refund_columns;
