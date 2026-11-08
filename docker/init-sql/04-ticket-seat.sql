SET NAMES utf8mb4;
USE ticket_seat;

CREATE TABLE IF NOT EXISTS seat (
  id             BIGINT PRIMARY KEY AUTO_INCREMENT,
  schedule_id    BIGINT NOT NULL,
  row_no         INT NOT NULL,
  col_no         INT NOT NULL,
  seat_type      TINYINT NOT NULL DEFAULT 0,
  status         TINYINT NOT NULL DEFAULT 0 COMMENT '0可售 1已锁 2已售',
  order_no       VARCHAR(32),
  lock_expire_at DATETIME COMMENT '占位到期时间；座位回收任务扫描过期占位时使用',
  version        INT NOT NULL DEFAULT 0 COMMENT '乐观锁',
  UNIQUE KEY uk_schedule_seat (schedule_id, row_no, col_no),
  KEY idx_order_no (order_no),
  KEY idx_reclaim (status, lock_expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='座位';

-- 已有库升级：CREATE TABLE IF NOT EXISTS 不会给旧表补索引，需手动执行
-- ALTER TABLE seat ADD INDEX idx_reclaim (status, lock_expire_at);

-- ===== Seata undo_log（与 02 文件内容一致，各业务库各建一份） =====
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
