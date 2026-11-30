SET NAMES utf8mb4;

-- ==================== 用户与账户 ====================
-- 密码明文都是 123456。下面的哈希用 bcrypt(rounds=10, prefix=2a) 生成，
-- 并已用 bcrypt.checkpw 验证通过。Spring Security 的 BCryptPasswordEncoder 可直接校验。
-- BCrypt 每次生成的盐不同，所以你自己算出来的哈希和这个不一样，但都能验证通过。
USE ticket_user;

INSERT INTO `user` (username, password, nickname, phone, status) VALUES
('alice', '$2a$10$/WxA33ghI9vvKtvxyjIUiOFZRk.jDDMcI2WJd.Mc1p3CUOADKrq86', '爱丽丝', '13800000001', 1),
('bob',   '$2a$10$/WxA33ghI9vvKtvxyjIUiOFZRk.jDDMcI2WJd.Mc1p3CUOADKrq86', '鲍勃',   '13800000002', 1);

INSERT INTO account (user_id, balance, frozen_balance, version)
SELECT id, 1000.00, 0.00, 0 FROM `user`;

-- ==================== 角色与用户角色 ====================
INSERT INTO role (code, name, description) VALUES
('SUPER_ADMIN',    '超级管理员', '拥有全部后台权限'),
('MOVIE_ADMIN',    '影片管理员', '影片查询、新增、编辑、上下架'),
('SCHEDULE_ADMIN', '排片管理员', '场次查询、新增、编辑、停售'),
('USER',           '普通用户',   '无后台权限');

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'SUPER_ADMIN'
WHERE u.username = 'alice';

INSERT INTO user_role (user_id, role_id)
SELECT u.id, r.id
FROM `user` u JOIN role r ON r.code = 'USER'
WHERE u.username = 'bob';

-- ==================== 影片 / 影院 / 场次 ====================
USE ticket_movie;

INSERT INTO movie (id, title, director, actors, duration_min, rating, release_date, status) VALUES
(1, '星际穿越',   '克里斯托弗·诺兰', '马修·麦康纳,安妮·海瑟薇', 169, 9.4, '2014-11-12', 1),
(2, '让子弹飞',   '姜文',             '姜文,葛优,周润发',         132, 9.2, '2010-12-16', 1),
(3, '流浪地球2',  '郭帆',             '吴京,刘德华,李雪健',       173, 8.9, '2023-01-22', 1),
(4, '奥本海默',   '克里斯托弗·诺兰', '基里安·墨菲,艾米莉·布朗特',180, 8.8, '2023-08-30', 1);

INSERT INTO cinema (id, name, city, address) VALUES
(1, '万达影城（中关村店）', '北京', '海淀区中关村大街 1 号'),
(2, '横店影视城（西湖店）', '杭州', '西湖区文三路 100 号');

INSERT INTO schedule (id, movie_id, cinema_id, hall_name, start_time, end_time, price, status) VALUES
(1, 1, 1, '1 号厅', '2026-11-01 10:00:00', '2026-11-01 12:49:00', 45.00, 1),
(2, 1, 1, '2 号厅', '2026-11-01 14:00:00', '2026-11-01 16:49:00', 55.00, 1),
(3, 2, 1, '3 号厅', '2026-11-01 19:30:00', '2026-11-01 21:42:00', 40.00, 1),
(4, 3, 2, 'IMAX 厅', '2026-11-01 13:00:00', '2026-11-01 15:53:00', 88.00, 1),
(5, 3, 2, 'IMAX 厅', '2026-11-01 20:00:00', '2026-11-01 22:53:00', 98.00, 1),
(6, 4, 2, '4 号厅', '2026-11-02 10:30:00', '2026-11-02 13:30:00', 60.00, 1),
(7, 4, 2, '5 号厅', '2026-11-02 16:00:00', '2026-11-02 19:00:00', 65.00, 1),
(8, 2, 1, '1 号厅', '2026-11-02 21:00:00', '2026-11-02 23:12:00', 38.00, 1);

-- ==================== 座位 ====================
-- 每个场次 6 排 × 8 座 = 48 个，共 384 个。
-- 用递归 CTE 生成，避免手写 384 行。
USE ticket_seat;

INSERT INTO seat (schedule_id, row_no, col_no, seat_type, status)
WITH RECURSIVE rows_n AS (
  SELECT 1 AS n UNION ALL SELECT n + 1 FROM rows_n WHERE n < 6
),
cols_n AS (
  SELECT 1 AS n UNION ALL SELECT n + 1 FROM cols_n WHERE n < 8
)
SELECT s.id, r.n, c.n, 0, 0
FROM ticket_movie.schedule s   -- 必须写库名全限定：当前 USE 的是 ticket_seat
CROSS JOIN rows_n r
CROSS JOIN cols_n c;
