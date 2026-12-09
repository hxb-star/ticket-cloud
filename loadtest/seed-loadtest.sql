-- ============================================================================
-- 压测数据扩容（可重复执行）
-- ============================================================================
--
-- 做什么：
--   1. 追加 20 个场次（id 101~120），每个 6 排 × 8 座 = 48 个座位，
--      总计新增 960 个座位。原项目只有 8 个场次 × 48 = 384 个座位，
--      压「下单 → 取消」时并发稍高就会撞到座位数量上限。
--   2. 把 lt% 前缀的压测用户余额补到 10000 元。
--      （脚本会自动发现新增的场次和座位，不需要改 JS 里的 ID）
--
-- 怎么执行：
--   source docker/.env
--   docker exec -i tc-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < loadtest/seed-loadtest.sql
--
-- 安全性：
--   - 只新增数据（INSERT IGNORE）和补余额，不删除任何东西
--   - 用显式 id 101~120，重复执行不会重复插入
--   - 如果这 20 个场次已经存在，语句会被忽略
-- ============================================================================

SET NAMES utf8mb4;

-- ============================================================================
-- 1. 追加场次
-- ============================================================================
USE ticket_movie;

-- 用递归 CTE 生成 20 条，避免手写 20 行。
-- movie_id 在 1~4 之间循环，cinema_id 在 1~2 之间循环（种子数据里存在）。
-- 价格 40~80，和原始场次的价格区间一致。
INSERT IGNORE INTO schedule
  (id, movie_id, cinema_id, hall_name, start_time, end_time, price, status)
WITH RECURSIVE n AS (
  SELECT 1 AS i
  UNION ALL
  SELECT i + 1 FROM n WHERE i < 20
)
SELECT
  100 + i,
  ((i - 1) % 4) + 1,
  ((i - 1) % 2) + 1,
  CONCAT('压测 ', i, ' 号厅'),
  TIMESTAMP('2026-12-01 10:00:00') + INTERVAL i HOUR,
  TIMESTAMP('2026-12-01 10:00:00') + INTERVAL (i + 2) HOUR,
  40 + (i % 5) * 10,
  1
FROM n;

-- ============================================================================
-- 2. 给新增场次生成座位（6 排 × 8 列）
-- ============================================================================
USE ticket_seat;

-- uk_schedule_seat (schedule_id, row_no, col_no) 保证重复执行不会插重。
INSERT IGNORE INTO seat (schedule_id, row_no, col_no, seat_type, status)
WITH RECURSIVE rows_n AS (
  SELECT 1 AS n
  UNION ALL
  SELECT n + 1 FROM rows_n WHERE n < 6
),
cols_n AS (
  SELECT 1 AS n
  UNION ALL
  SELECT n + 1 FROM cols_n WHERE n < 8
)
SELECT s.id, r.n, c.n, 0, 0
FROM ticket_movie.schedule s
CROSS JOIN rows_n r
CROSS JOIN cols_n c
WHERE s.id BETWEEN 101 AND 120;

-- ============================================================================
-- 3. 给压测用户补余额
-- ============================================================================
USE ticket_user;

-- 用户由 k6 的 setup() 注册，用户名形如 ltdefault_0 / ltdefault_1 ...
-- 新用户注册时只有 1000 元；账户余额仅作为钱包能力保留，不参与订单支付。
-- 没有匹配用户时这条语句是空操作，不会报错。
UPDATE account a
JOIN `user` u ON u.id = a.user_id
SET a.balance = GREATEST(a.balance, 10000.00)
WHERE u.username LIKE 'lt%';

-- ============================================================================
-- 4. 执行结果自检
-- ============================================================================
SELECT '场次总数' AS item, COUNT(*) AS value FROM ticket_movie.schedule
UNION ALL
SELECT '座位总数', COUNT(*) FROM ticket_seat.seat
UNION ALL
SELECT '可售座位', COUNT(*) FROM ticket_seat.seat WHERE status = 0
UNION ALL
SELECT '压测用户', COUNT(*) FROM ticket_user.`user` WHERE username LIKE 'lt%';
