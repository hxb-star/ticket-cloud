SET NAMES utf8mb4;
USE ticket_payment;

CREATE TABLE IF NOT EXISTS payment (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  payment_no VARCHAR(32) NOT NULL,
  order_no   VARCHAR(32) NOT NULL,
  user_id    BIGINT NOT NULL,
  amount     DECIMAL(10,2) NOT NULL,
  channel    VARCHAR(24) COMMENT 'ALIPAY/WECHAT/MOCK',
  status     VARCHAR(16) NOT NULL COMMENT 'INIT/SUCCESS/FAILED',
  paid_at    DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_payment_no (payment_no),
  KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付流水';

-- payment 不参与 Seata 全局事务（支付是外部渠道回调驱动的异步环节），因此【没有】undo_log 表。
