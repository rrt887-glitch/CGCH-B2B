-- 075：CRM 客户工作台列表查询支持
--   1) crm_customer 增加商务黑板派生列：archived / archived_reason / remind_cleared_date / deal_amount / deal_currency
--   2) 增加工作台列表/统计/排序用的复合索引
-- 可重复执行（幂等）：列与索引都有存在性判断，新装与升级均可执行。
SET NAMES utf8mb4;

-- 1. crm_customer 增加派生列（由 remark 的 [商务黑板] 解析回填，供 SQL 过滤/统计/排序）
DROP PROCEDURE IF EXISTS `cgch_075_alter_crm_customer`;
DELIMITER //
CREATE PROCEDURE `cgch_075_alter_crm_customer`()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crm_customer'
       AND COLUMN_NAME = 'archived'
  ) THEN
    ALTER TABLE `crm_customer`
      ADD COLUMN `archived` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否已暂缓归档（由 remark 商务黑板派生）' AFTER `stage`,
      ADD COLUMN `archived_reason` varchar(255) NULL COMMENT '暂缓原因（由 remark 商务黑板派生）' AFTER `archived`,
      ADD COLUMN `remind_cleared_date` date NULL COMMENT '同日已免提醒日期（由 remark 商务黑板派生）' AFTER `archived_reason`,
      ADD COLUMN `deal_amount` decimal(18,2) NULL COMMENT '预估成交金额（由 remark 商务黑板派生）' AFTER `remind_cleared_date`,
      ADD COLUMN `deal_currency` varchar(8) NULL COMMENT '预估成交币种 USD/EUR/GBP/CNY（由 remark 商务黑板派生）' AFTER `deal_amount`;
  END IF;
END //
DELIMITER ;
CALL `cgch_075_alter_crm_customer`();
DROP PROCEDURE IF EXISTS `cgch_075_alter_crm_customer`;

-- 2. 复合索引：按租户 + 未删除 + 归档态，覆盖阶段统计、更新时间排序、下次联系时间到期筛选
SET @has := (SELECT COUNT(*) FROM information_schema.STATISTICS
              WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND INDEX_NAME = 'idx_customer_archived_stage');
SET @sql := IF(@has = 0,
  'ALTER TABLE `crm_customer` ADD INDEX `idx_customer_archived_stage` (`tenant_id`, `deleted`, `archived`, `stage`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.STATISTICS
              WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND INDEX_NAME = 'idx_customer_archived_update');
SET @sql := IF(@has = 0,
  'ALTER TABLE `crm_customer` ADD INDEX `idx_customer_archived_update` (`tenant_id`, `deleted`, `archived`, `update_time`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.STATISTICS
              WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND INDEX_NAME = 'idx_customer_archived_next');
SET @sql := IF(@has = 0,
  'ALTER TABLE `crm_customer` ADD INDEX `idx_customer_archived_next` (`tenant_id`, `deleted`, `archived`, `contact_next_time`)',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 历史数据兜底：stage 可空（建表默认 1），旧前端把 NULL 当「1 新询盘」展示。
--    回填为 1 后，统计与列表/导出按 stage 过滤的口径完全一致（幂等；只更新 stage IS NULL 的行，
--    并显式 update_time = update_time 避免 ON UPDATE CURRENT_TIMESTAMP 改写更新时间）。
UPDATE `crm_customer` SET `stage` = 1, `update_time` = `update_time` WHERE `stage` IS NULL;
