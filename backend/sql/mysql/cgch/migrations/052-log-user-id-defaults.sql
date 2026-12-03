-- 052：日志表的 user_id 加默认值
-- 背景：未登录 / 未知账号写日志时 user_id 为空，而列是 NOT NULL 且无默认值，
--       会导致「登录不存在的账号」这类请求返回 500（登录日志插入失败）。
-- 处理：把日志表的 user_id 改为 NOT NULL DEFAULT 0（0 = 系统/匿名）。
-- 可重复执行。

SET NAMES utf8mb4;

SET @has_system_operate_log := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'system_operate_log');
SET @ddl_system_operate_log := IF(@has_system_operate_log > 0, 'ALTER TABLE `system_operate_log` MODIFY COLUMN `user_id` bigint NOT NULL DEFAULT 0 COMMENT ''用户编号''', 'SELECT 1');
PREPARE stmt_system_operate_log FROM @ddl_system_operate_log;
EXECUTE stmt_system_operate_log;
DEALLOCATE PREPARE stmt_system_operate_log;

SET @has_system_login_log := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'system_login_log');
SET @ddl_system_login_log := IF(@has_system_login_log > 0, 'ALTER TABLE `system_login_log` MODIFY COLUMN `user_id` bigint NOT NULL DEFAULT 0 COMMENT ''用户编号''', 'SELECT 1');
PREPARE stmt_system_login_log FROM @ddl_system_login_log;
EXECUTE stmt_system_login_log;
DEALLOCATE PREPARE stmt_system_login_log;

SET @has_infra_api_access_log := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'infra_api_access_log');
SET @ddl_infra_api_access_log := IF(@has_infra_api_access_log > 0, 'ALTER TABLE `infra_api_access_log` MODIFY COLUMN `user_id` bigint NOT NULL DEFAULT 0 COMMENT ''用户编号''', 'SELECT 1');
PREPARE stmt_infra_api_access_log FROM @ddl_infra_api_access_log;
EXECUTE stmt_infra_api_access_log;
DEALLOCATE PREPARE stmt_infra_api_access_log;

SET @has_infra_api_error_log := (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'infra_api_error_log');
SET @ddl_infra_api_error_log := IF(@has_infra_api_error_log > 0, 'ALTER TABLE `infra_api_error_log` MODIFY COLUMN `user_id` bigint NOT NULL DEFAULT 0 COMMENT ''用户编号''', 'SELECT 1');
PREPARE stmt_infra_api_error_log FROM @ddl_infra_api_error_log;
EXECUTE stmt_infra_api_error_log;
DEALLOCATE PREPARE stmt_infra_api_error_log;

