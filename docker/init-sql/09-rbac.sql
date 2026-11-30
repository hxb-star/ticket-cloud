SET NAMES utf8mb4;
USE ticket_user;

-- 已有数据卷升级脚本：init-sql 只在数据卷首次初始化时执行，
-- 老环境必须手工执行本文件。全部语句可重复执行。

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

INSERT IGNORE INTO role (code, name, description) VALUES
('SUPER_ADMIN',    '超级管理员', '拥有全部后台权限'),
('MOVIE_ADMIN',    '影片管理员', '影片查询、新增、编辑、上下架'),
('SCHEDULE_ADMIN', '排片管理员', '场次查询、新增、编辑、停售'),
('USER',           '普通用户',   '无后台权限');

INSERT IGNORE INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'SUPER_ADMIN'
WHERE u.username = 'alice';

INSERT IGNORE INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'USER'
WHERE u.username = 'bob';
