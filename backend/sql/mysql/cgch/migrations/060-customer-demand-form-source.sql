-- CRM 客户表新增「需求产品」「表单来源」字段，对齐标准 20 列 Excel 导入导出模板。
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `crm_customer` ADD COLUMN `demand_product` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL DEFAULT NULL COMMENT ''需求产品'' AFTER `source`',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND COLUMN_NAME = 'demand_product');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `crm_customer` ADD COLUMN `form_source` varchar(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL DEFAULT NULL COMMENT ''表单来源'' AFTER `demand_product`',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crm_customer' AND COLUMN_NAME = 'form_source');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
