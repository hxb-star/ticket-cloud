SET NAMES utf8mb4;
USE ticket_payment;

CREATE TABLE IF NOT EXISTS payment (
  id              BIGINT PRIMARY KEY AUTO_INCREMENT,
  payment_no      VARCHAR(32) NOT NULL,
  order_no        VARCHAR(32) NOT NULL,
  user_id         BIGINT NOT NULL,
  amount          DECIMAL(10,2) NOT NULL,
  channel         VARCHAR(24) COMMENT 'ALIPAY/WECHAT/MOCK',
  status          VARCHAR(16) NOT NULL COMMENT 'INIT/SUCCESS/FAILED/CLOSED',
  paid_at         DATETIME,
  prepay_id       VARCHAR(64),
  code_url        VARCHAR(512),
  trade_state     VARCHAR(32) COMMENT 'NOTPAY/SUCCESS/CLOSED/REVOKED/PAYERROR',
  transaction_id  VARCHAR(64),
  event_published TINYINT(1) NOT NULL DEFAULT 0,
  refund_status   VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT 'NONE/REFUNDING/SUCCESS/FAILED',
  refund_id       VARCHAR(64),
  refund_amount   DECIMAL(10,2),
  refunded_at     DATETIME,
  refund_reason   VARCHAR(255),
  updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  active_order_no VARCHAR(32) GENERATED ALWAYS AS (IF(status = 'INIT', order_no, NULL)) STORED,
  created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_payment_no (payment_no),
  UNIQUE KEY uk_active_order (active_order_no),
  KEY idx_order_no (order_no),
  KEY idx_order_status (order_no, status),
  KEY idx_status_created (status, created_at),
  KEY idx_refund_status (refund_status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付流水';

-- payment 不参与 Seata 全局事务（支付是外部渠道回调驱动的异步环节），因此【没有】undo_log 表。
