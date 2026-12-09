-- ============================================================================
-- ⚠⚠⚠ 破坏性脚本：只在本地压测环境手工执行 ⚠⚠⚠
-- ============================================================================
--
-- 用途：
--   pay-flow.js（下单 → 模拟微信支付 → 出票）会把座位永久买掉、生成电子票。
--   重复压测前用本脚本把状态复位。
--
-- 会删除/修改什么：
--   1. 删除 lt% 前缀压测用户的订单、订单明细、补偿任务、电子票、支付流水、资金流水
--   2. 把这些压测用户的余额重置为 10000，冻结余额清零（余额不参与订单支付，仅保持钱包数据一致）
--   3. 把【所有】座位重置为「可售」——包括 alice/bob 的正常订单占用的座位
--      （这一步没有按用户隔离，因为座位表不记录下单用户）
--
-- 不会自动执行的：
--   - Redis 里的 seat:occupy:* 占位键。SQL 清不掉，必须另外执行：
--       docker exec tc-redis sh -c \
--         "redis-cli --scan --pattern 'seat:occupy:*' | xargs -r redis-cli DEL"
--   - alice/bob 的订单、支付、资金流水（只按 lt% 用户过滤）
--
-- 执行方式：
--   source docker/.env
--   docker exec -i tc-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < loadtest/reset-loadtest-data.sql
--
-- 如果只是想把环境彻底清空重来，用项目自带的脚本更简单（需输入 YES）：
--   bash scripts/reset-data.sh
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. 删除压测用户的订单数据
-- ----------------------------------------------------------------------------

-- 订单明细：先删，避免留下孤儿数据
DELETE oi
FROM ticket_order.order_item oi
JOIN ticket_order.`order` o ON oi.order_no = o.order_no
JOIN ticket_user.`user` u ON u.id = o.user_id
WHERE u.username LIKE 'lt%';

-- 取消订单的补偿任务
DELETE oc
FROM ticket_order.order_compensation oc
JOIN ticket_order.`order` o ON oc.order_no = o.order_no
JOIN ticket_user.`user` u ON u.id = o.user_id
WHERE u.username LIKE 'lt%';

-- 电子票：支付成功后由 order-service 写入，必须在订单主表之前清掉
DELETE t
FROM ticket_order.ticket t
JOIN ticket_user.`user` u ON u.id = t.user_id
WHERE u.username LIKE 'lt%';

-- 订单主表
DELETE o
FROM ticket_order.`order` o
JOIN ticket_user.`user` u ON u.id = o.user_id
WHERE u.username LIKE 'lt%';

-- 支付流水
DELETE p
FROM ticket_payment.payment p
JOIN ticket_user.`user` u ON u.id = p.user_id
WHERE u.username LIKE 'lt%';

-- 资金流水（冻结/实扣/解冻）
DELETE f
FROM ticket_user.fund_record f
JOIN ticket_user.`user` u ON u.id = f.user_id
WHERE u.username LIKE 'lt%';

-- ----------------------------------------------------------------------------
-- 2. 重置压测用户余额
-- ----------------------------------------------------------------------------
UPDATE account a
JOIN `user` u ON u.id = a.user_id
SET a.balance = 10000.00,
    a.frozen_balance = 0.00
WHERE u.username LIKE 'lt%';

-- ----------------------------------------------------------------------------
-- 3. 重置全部座位
-- ----------------------------------------------------------------------------
-- ⚠ 这一步影响所有订单，不只是压测用户。
UPDATE ticket_seat.seat
SET status = 0,
    order_no = NULL,
    lock_expire_at = NULL
WHERE status <> 0 OR order_no IS NOT NULL;

-- ----------------------------------------------------------------------------
-- 4. 自检
-- ----------------------------------------------------------------------------
SELECT '可售座位' AS item, COUNT(*) AS value FROM ticket_seat.seat WHERE status = 0
UNION ALL
SELECT '压测用户剩余订单', COUNT(*)
FROM ticket_order.`order` o
JOIN ticket_user.`user` u ON u.id = o.user_id
WHERE u.username LIKE 'lt%'
UNION ALL
SELECT '压测用户剩余电子票', COUNT(*)
FROM ticket_order.ticket t
JOIN ticket_user.`user` u ON u.id = t.user_id
WHERE u.username LIKE 'lt%'
UNION ALL
SELECT '压测用户剩余支付', COUNT(*)
FROM ticket_payment.payment p
JOIN ticket_user.`user` u ON u.id = p.user_id
WHERE u.username LIKE 'lt%';

-- 别忘了清理 Redis 占位键：
--   docker exec tc-redis sh -c \
--     "redis-cli --scan --pattern 'seat:occupy:*' | xargs -r redis-cli DEL"
