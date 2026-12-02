-- 051：给操作日志的 user_id 加默认值
-- 背景：system_operate_log.user_id 是 NOT NULL 且无默认值；无登录上下文时（定时任务、Webhook、异步线程）
--       写操作日志会报 "Field 'user_id' doesn't have a default value"，并连累同一事务的接口返回 500。
-- 处理：把 user_id 改为 NOT NULL DEFAULT 0（0 表示系统/匿名操作）。
-- 可重复执行。

SET NAMES utf8mb4;

SET @tbl_exists := (
  SELECT COUNT(*) FROM information_schema.tables
  WHERE table_schema = DATABASE() AND table_name = 'system_operate_log'
);

SET @ddl := IF(
  @tbl_exists > 0,
  'ALTER TABLE `system_operate_log` MODIFY COLUMN `user_id` bigint NOT NULL DEFAULT 0 COMMENT ''用户编号''',
  'SELECT 1'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
