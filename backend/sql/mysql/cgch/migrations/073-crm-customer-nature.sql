-- 073：CRM 客户性质自定义字典表 + crm_customer.nature_id 字段（与客户标签统一管理，不预置任何默认选项）
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

-- 1. 客户性质表（企业自定义，全员共享，单选，不预设默认选项）
CREATE TABLE IF NOT EXISTS `crm_customer_nature` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '编号',
  `name` varchar(100) NOT NULL COMMENT '客户性质名称',
  `color` varchar(32) NULL DEFAULT '#0071E3' COMMENT '显示颜色',
  `sort` int NOT NULL DEFAULT 0 COMMENT '排序，越小越靠前',
  `creator` varchar(64) NULL DEFAULT '' COMMENT '创建者',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updater` varchar(64) NULL DEFAULT '' COMMENT '更新者',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` bit(1) NOT NULL DEFAULT b'0' COMMENT '是否删除',
  `tenant_id` bigint NOT NULL DEFAULT 0 COMMENT '租户编号',
  PRIMARY KEY (`id`),
  KEY `idx_crm_customer_nature_tenant` (`tenant_id`, `deleted`, `sort`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='CRM 客户性质（企业自定义）';

-- 2. crm_customer 增加 nature_id 字段（单选客户性质编号，不影响现有 level A/B/C/D 客户分类）
DROP PROCEDURE IF EXISTS `cgch_073_add_nature_col`;
DELIMITER //
CREATE PROCEDURE `cgch_073_add_nature_col`()
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crm_customer'
       AND COLUMN_NAME = 'nature_id'
  ) THEN
    ALTER TABLE `crm_customer` ADD COLUMN `nature_id` bigint NULL COMMENT '客户性质编号（关联 crm_customer_nature）' AFTER `tag_ids`;
  END IF;
END //
DELIMITER ;
CALL `cgch_073_add_nature_col`();
DROP PROCEDURE IF EXISTS `cgch_073_add_nature_col`;
