SET NAMES utf8mb4;

-- 每个服务一个独立 schema。只有库真的分开了，Seata 的跨库事务才不是演戏。
CREATE DATABASE IF NOT EXISTS ticket_user    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_movie   DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_seat    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_order   DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_payment DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

-- 应用账号：只授予这 5 个库的权限，不用 root 跑业务
CREATE USER IF NOT EXISTS 'ticket'@'%' IDENTIFIED BY 'ticket123';
GRANT ALL PRIVILEGES ON ticket_user.*    TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_movie.*   TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_seat.*    TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_order.*   TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_payment.* TO 'ticket'@'%';
FLUSH PRIVILEGES;
