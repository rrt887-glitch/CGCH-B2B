-- 055：邮件「未回复」计数索引
-- 背景：邮件页首屏要算每个邮箱的未回复数（账号列表）。原来按账号逐个 COUNT，
--       且 channel_mail_message 上没有 (account_id, folder, replied) 索引，
--       邮箱多 / 邮件量大时首屏会慢到十几秒。
-- 处理：补组合索引，配合后端改成分组查询（一次查完所有账号）。
-- 可重复执行。

SET NAMES utf8mb4;

SET @idx_exists := (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE table_schema = DATABASE()
    AND table_name = 'channel_mail_message'
    AND index_name = 'idx_account_folder_replied'
);

SET @ddl := IF(@idx_exists = 0,
  'ALTER TABLE `channel_mail_message` ADD INDEX `idx_account_folder_replied` (`account_id`, `folder`, `replied`)',
  'SELECT 1');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
