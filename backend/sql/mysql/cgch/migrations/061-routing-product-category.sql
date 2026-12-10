-- 消息分流规则新增「产品分类」条件字段（product_op / product_categories）
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `channel_routing_rule` ADD COLUMN `product_op` varchar(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL DEFAULT NULL COMMENT ''产品分类条件：in 包含、not_in 不包含'' AFTER `countries`',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_routing_rule' AND COLUMN_NAME = 'product_op');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `channel_routing_rule` ADD COLUMN `product_categories` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL DEFAULT NULL COMMENT ''产品分类关键词，逗号分隔'' AFTER `product_op`',
  'SELECT 1')
  FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_routing_rule' AND COLUMN_NAME = 'product_categories');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
