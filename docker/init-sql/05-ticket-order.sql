SET NAMES utf8mb4;
USE ticket_order;

CREATE TABLE IF NOT EXISTS `order` (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no     VARCHAR(32) NOT NULL,
  user_id      BIGINT NOT NULL,
  schedule_id  BIGINT NOT NULL,
  seat_ids     VARCHAR(255) NOT NULL COMMENT 'JSON 数组',
  total_amount DECIMAL(10,2) NOT NULL,
  status       VARCHAR(24) NOT NULL COMMENT 'PENDING_PAYMENT/PAID/COMPLETED/CANCELLED/REFUNDED',
  expire_at    DATETIME NOT NULL,
  created_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  paid_at      DATETIME,
  UNIQUE KEY uk_order_no (order_no),
  KEY idx_user (user_id),
  KEY idx_status_expire (status, expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单';

CREATE TABLE IF NOT EXISTS order_item (
  id       BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no VARCHAR(32) NOT NULL,
  seat_id  BIGINT NOT NULL,
  price    DECIMAL(10,2) NOT NULL,
  KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单明细';

CREATE TABLE IF NOT EXISTS ticket (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  ticket_no   VARCHAR(32)  NOT NULL COMMENT '票号，随机生成，全局唯一',
  order_no    VARCHAR(32)  NOT NULL,
  user_id     BIGINT       NOT NULL,
  schedule_id BIGINT       NOT NULL,
  seat_id     BIGINT       NOT NULL,
  price       DECIMAL(10,2) NOT NULL,
  status      VARCHAR(16)  NOT NULL DEFAULT 'VALID' COMMENT 'VALID/USED/REFUNDED',
  issued_at   DATETIME     NOT NULL,
  UNIQUE KEY uk_ticket_no (ticket_no),
  UNIQUE KEY uk_order_seat (order_no, seat_id),
  KEY idx_user (user_id),
  KEY idx_order (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子票';

-- 取消订单的补偿任务（事务性 outbox）。
-- 与订单状态更新在同一个本地事务里写入；失败不进入终态，持续退避重试并告警。
CREATE TABLE IF NOT EXISTS order_compensation (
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

-- ===== Seata undo_log =====
DROP TABLE IF EXISTS `undo_log`;
CREATE TABLE `undo_log`
(
    `branch_id`     BIGINT       NOT NULL COMMENT 'branch transaction id',
    `xid`           VARCHAR(128) NOT NULL COMMENT 'global transaction id',
    `context`       VARCHAR(128) NOT NULL COMMENT 'undo_log context,such as serialization',
    `rollback_info` LONGBLOB     NOT NULL COMMENT 'rollback info',
    `log_status`    INT(11)      NOT NULL COMMENT '0:normal status,1:defense status',
    `log_created`   DATETIME(6)  NOT NULL COMMENT 'create datetime',
    `log_modified`  DATETIME(6)  NOT NULL COMMENT 'modify datetime',
    UNIQUE KEY `ux_undo_log` (`xid`, `branch_id`)
) ENGINE = InnoDB AUTO_INCREMENT = 1 DEFAULT CHARSET = utf8mb4 COMMENT ='AT transaction mode undo table';
ALTER TABLE `undo_log` ADD INDEX `ix_log_created` (`log_created`);
