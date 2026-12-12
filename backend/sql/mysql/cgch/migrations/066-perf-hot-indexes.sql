-- 066：性能审查补索引（热点查询的 WHERE / ORDER BY 列）
-- 背景（2026-12 商业化上线前性能审查）：
--   1) 看板 / 客户概览按 create_time 过滤 crm_clue、crm_customer，但这两张表没有 create_time 索引；
--   2) 群发详情按 from_address 判断收件人是否回信，channel_mail_message 无 from_address 索引；
--   3) 会话列表按 starred + last_message_time 排序，只有 (account_id, last_message_time)，starred 参与排序用不上；
--   4) 收件箱角标按 account_id + archived + status 统计，缺对应索引；
--   5) 群发任务详情/统计按 batch_id + status 过滤，缺索引。
-- 全部可重复执行（索引已存在或表不存在时跳过），不锁表（InnoDB 在线加索引）。

SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS cgch_add_perf_index;
DELIMITER $$
CREATE PROCEDURE cgch_add_perf_index(IN t VARCHAR(64), IN i VARCHAR(64), IN c1 VARCHAR(64), IN c2 VARCHAR(64), IN c3 VARCHAR(64))
BEGIN
  DECLARE tbl INT DEFAULT 0;
  DECLARE exists_idx INT DEFAULT 0;
  SELECT COUNT(*) INTO tbl FROM information_schema.TABLES
   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t;
  IF tbl > 0 THEN
    SELECT COUNT(*) INTO exists_idx FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = t AND INDEX_NAME = i;
    IF exists_idx = 0 THEN
      SET @ddl = CONCAT('ALTER TABLE `', t, '` ADD INDEX `', i, '` (`', c1, '`',
                        IF(c2 IS NULL, '', CONCAT(', `', c2, '`')), IF(c3 IS NULL, '', CONCAT(', `', c3, '`')), ')');
      PREPARE stmt FROM @ddl;
      EXECUTE stmt;
      DEALLOCATE PREPARE stmt;
    END IF;
  END IF;
END$$
DELIMITER ;

CALL cgch_add_perf_index('crm_clue', 'idx_create_time', 'create_time', NULL, NULL); -- 看板按时间统计线索
CALL cgch_add_perf_index('crm_clue', 'idx_owner_create', 'owner_user_id', 'create_time', NULL); -- 按业务员统计线索
CALL cgch_add_perf_index('crm_customer', 'idx_create_time', 'create_time', NULL, NULL); -- 客户概览按月统计
CALL cgch_add_perf_index('crm_customer', 'idx_owner_create', 'owner_user_id', 'create_time', NULL); -- 按业务员统计客户
CALL cgch_add_perf_index('channel_mail_message', 'idx_from_address', 'from_address', NULL, NULL); -- 群发回信判断
CALL cgch_add_perf_index('channel_wa_conversation', 'idx_account_starred_last', 'account_id', 'starred', 'last_message_time'); -- 会话列表排序
CALL cgch_add_perf_index('channel_wa_conversation', 'idx_account_archived_status', 'account_id', 'archived', 'status'); -- 收件箱角标
CALL cgch_add_perf_index('channel_mail_batch_item', 'idx_batch_status', 'batch_id', 'status', NULL); -- 群发详情/统计

DROP PROCEDURE IF EXISTS cgch_add_perf_index;
