SET NAMES utf8mb4;
USE ticket_movie;

CREATE TABLE IF NOT EXISTS movie (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  title        VARCHAR(128) NOT NULL,
  director     VARCHAR(64),
  actors       VARCHAR(255),
  duration_min INT,
  rating       DECIMAL(3,1),
  release_date DATE,
  status       TINYINT NOT NULL DEFAULT 1,
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='影片';

CREATE TABLE IF NOT EXISTS cinema (
  id      BIGINT PRIMARY KEY AUTO_INCREMENT,
  name    VARCHAR(128) NOT NULL,
  city    VARCHAR(32),
  address VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='影院';

CREATE TABLE IF NOT EXISTS schedule (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  movie_id   BIGINT NOT NULL,
  cinema_id  BIGINT NOT NULL,
  hall_name  VARCHAR(64),
  start_time DATETIME NOT NULL,
  end_time   DATETIME NOT NULL,
  price      DECIMAL(10,2) NOT NULL,
  status     TINYINT NOT NULL DEFAULT 1,
  KEY idx_movie (movie_id),
  KEY idx_start_time (start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='场次';

-- 本库是纯只读服务，不参与分布式事务，因此【没有】undo_log 表。
