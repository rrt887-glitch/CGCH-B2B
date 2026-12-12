-- 064：消息去重 + 唯一索引
-- 目的：webhook 重试或并发写入时不会再产生重复消息；同时把历史重复数据合并掉
-- 可重复执行：删除重复按"保留优先未删除、其次最早"，索引有存在性判断
SET NAMES utf8mb4;

-- 1) 空字符串消息 ID 统一置 NULL（唯一索引允许多个 NULL，但不允许多个空串）
UPDATE channel_wa_message SET wa_message_id = NULL WHERE wa_message_id = '';

-- 2) 删除重复消息：同一账号 + 同一 WhatsApp 消息 ID 只保留一条
DELETE m1 FROM channel_wa_message m1
JOIN channel_wa_message m2
  ON m1.account_id = m2.account_id
 AND m1.wa_message_id = m2.wa_message_id
WHERE m1.wa_message_id IS NOT NULL
  AND (m2.deleted < m1.deleted OR (m2.deleted = m1.deleted AND m2.id < m1.id));

-- 3) 删除旧的非唯一索引，改为同名唯一索引（保留查询走索引，线上 EXPLAIN 依赖该索引名）
SET @has_old = (SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_wa_message'
                  AND INDEX_NAME = 'idx_account_wamid');
SET @sql = IF(@has_old > 0, 'ALTER TABLE channel_wa_message DROP INDEX idx_account_wamid', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_new = (SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_wa_message'
                  AND INDEX_NAME = 'idx_account_wamid');
SET @sql = IF(@has_new = 0,
              'ALTER TABLE channel_wa_message ADD UNIQUE INDEX idx_account_wamid (account_id, wa_message_id)',
              'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
