SET NAMES utf8mb4;
USE ticket_user;

CREATE TABLE IF NOT EXISTS `user` (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  username   VARCHAR(64)  NOT NULL,
  password   VARCHAR(100) NOT NULL COMMENT 'BCrypt 哈希',
  nickname   VARCHAR(64),
  phone      VARCHAR(20),
  status     TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户';

CREATE TABLE IF NOT EXISTS account (
  id             BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id        BIGINT NOT NULL,
  balance        DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '可用余额',
  frozen_balance DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '冻结余额',
  version        INT NOT NULL DEFAULT 0 COMMENT '乐观锁',
  updated_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_user_id (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户余额';

CREATE TABLE IF NOT EXISTS role (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  code        VARCHAR(32) NOT NULL,
  name        VARCHAR(64) NOT NULL,
  description VARCHAR(255),
  created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_role_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE IF NOT EXISTS user_role (
  id      BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  role_id BIGINT NOT NULL,
  UNIQUE KEY uk_user_role (user_id, role_id),
  KEY idx_role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户-角色关联';

-- 历史扣款流水。新的资金流水统一写 fund_record，本表保留为归档，不再写入。
-- 已存在的库需要手工执行本段 DDL（init-sql 只在数据卷首次初始化时运行）。
CREATE TABLE IF NOT EXISTS deduction (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no   VARCHAR(32) NOT NULL,
  user_id    BIGINT NOT NULL,
  amount     DECIMAL(12,2) NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_order_no (order_no),
  KEY idx_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='历史扣款流水（归档）';

-- 资金流水：一笔订单一行，FROZEN → DEDUCTED / RELEASED。
-- order_no 唯一索引是 freeze / deduct / unfreeze 的幂等键。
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

-- ===== Seata AT 模式 undo_log（官方 2.5.0 DDL 原文） =====
-- 注意：undo_log 建在【业务库】上，Seata Server 自己的库不需要它。
-- 与 Seata 1.x 的结构完全相同，差异只有两处：字符集 utf8mb4（1.x 是 utf8），
-- 以及多一行 ix_log_created 索引。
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
