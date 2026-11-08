SET NAMES utf8mb4;

-- 资金流水迁移：deduction（历史实扣）→ fund_record（冻结/实扣/解冻统一流水）。
-- 本脚本同时承担两件事：
--   1. 新库初始化：表已在 02/05 建好，两条 INSERT 从空表里选不到数据；
--   2. 已有库手工迁移：脚本自带 CREATE TABLE IF NOT EXISTS，可以单独执行。
--
-- 执行顺序很重要：
--   先导 DEDUCTED，再导升级时仍未结算的订单（PENDING_PAYMENT / PAID_UNSETTLED）。
--   INSERT IGNORE 保证已经实扣的订单不会被后面的 FROZEN 覆盖。

USE ticket_user;

CREATE TABLE IF NOT EXISTS fund_record (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no   VARCHAR(32) NOT NULL,
  user_id    BIGINT NOT NULL,
  amount     DECIMAL(12,2) NOT NULL,
  status     VARCHAR(16) NOT NULL COMMENT 'FROZEN/DEDUCTED/RELEASED',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_fund_order_no (order_no),
  KEY idx_fund_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='资金流水（冻结/实扣/解冻）';

CREATE TABLE IF NOT EXISTS ticket_order.order_compensation (
  id            BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no      VARCHAR(32) NOT NULL,
  type          VARCHAR(24) NOT NULL COMMENT 'UNFREEZE',
  user_id       BIGINT NOT NULL COMMENT '取消时快照',
  amount        DECIMAL(12,2) NOT NULL COMMENT '取消时快照',
  status        VARCHAR(16) NOT NULL COMMENT 'PENDING/DONE',
  attempts      INT NOT NULL DEFAULT 0,
  next_retry_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_error    VARCHAR(512),
  created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_comp_order_type (order_no, type),
  KEY idx_comp_status_next (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='取消订单的补偿任务（事务性 outbox）';

INSERT IGNORE INTO fund_record (order_no, user_id, amount, status, created_at)
SELECT order_no, user_id, amount, 'DEDUCTED', created_at
FROM deduction;

INSERT IGNORE INTO fund_record (order_no, user_id, amount, status, created_at)
SELECT order_no, user_id, total_amount, 'FROZEN', created_at
FROM ticket_order.`order`
WHERE status IN ('PENDING_PAYMENT', 'PAID_UNSETTLED');
