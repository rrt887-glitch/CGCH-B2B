-- 057：补两个高频查询缺的二级索引
-- 背景（性能审查结论：缺二级索引会让数据量上来后变慢）：
--   1) 背调「卡死清理」按 status + create_time 扫描 running 记录（异常中断/超时的背调）；
--   2) 客户自动回收（公海 Job）按 lock_status + deal_status + owner_time 扫描超期客户。
-- 可重复执行（已有索引会跳过）。

SET NAMES utf8mb4;

-- 1) channel_research(status, create_time)
SET @has_research := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = 'channel_research');
SET @idx_research := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'channel_research' AND index_name = 'idx_status_create');
SET @ddl_research := IF(@has_research > 0 AND @idx_research = 0,
    'ALTER TABLE `channel_research` ADD INDEX `idx_status_create` (`status`, `create_time`)',
    'SELECT 1');
PREPARE stmt_research FROM @ddl_research;
EXECUTE stmt_research;
DEALLOCATE PREPARE stmt_research;

-- 2) crm_customer(lock_status, deal_status, owner_time)
SET @has_customer := (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = 'crm_customer');
SET @idx_customer := (SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'crm_customer' AND index_name = 'idx_pool_scan');
SET @ddl_customer := IF(@has_customer > 0 AND @idx_customer = 0,
    'ALTER TABLE `crm_customer` ADD INDEX `idx_pool_scan` (`lock_status`, `deal_status`, `owner_time`)',
    'SELECT 1');
PREPARE stmt_customer FROM @ddl_customer;
EXECUTE stmt_customer;
DEALLOCATE PREPARE stmt_customer;
