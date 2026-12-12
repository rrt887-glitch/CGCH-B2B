-- 065：客户联系方式「纯数字」生成列 + 索引
-- 目的：WhatsApp 入站消息按号码匹配客户时，不再用 LIKE '%尾号' 全表扫描
-- 幂等：列/索引都有存在性判断，可重复执行
SET NAMES utf8mb4;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND COLUMN_NAME = 'wa_digits');
SET @sql := IF(@has = 0,
  'ALTER TABLE crm_customer ADD COLUMN wa_digits varchar(40) GENERATED ALWAYS AS (REGEXP_REPLACE(IFNULL(whatsapp, \'\'), \'[^0-9]\', \'\')) STORED',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND COLUMN_NAME = 'mobile_digits');
SET @sql := IF(@has = 0,
  'ALTER TABLE crm_customer ADD COLUMN mobile_digits varchar(40) GENERATED ALWAYS AS (REGEXP_REPLACE(IFNULL(mobile, \'\'), \'[^0-9]\', \'\')) STORED',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.STATISTICS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND INDEX_NAME = 'idx_customer_wa_digits');
SET @sql := IF(@has = 0, 'ALTER TABLE crm_customer ADD INDEX idx_customer_wa_digits (wa_digits)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has := (SELECT COUNT(*) FROM information_schema.STATISTICS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND INDEX_NAME = 'idx_customer_mobile_digits');
SET @sql := IF(@has = 0, 'ALTER TABLE crm_customer ADD INDEX idx_customer_mobile_digits (mobile_digits)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
