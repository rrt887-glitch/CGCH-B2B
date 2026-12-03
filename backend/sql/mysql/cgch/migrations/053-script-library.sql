-- 053：将「快捷回复」升级为「话术库」（原 052-script-library，因与 052 日志迁移编号重复而顺延）（分类表 + 模板分类归属与多附件 JSON 字段）
-- 已有快捷回复默认 category_id = NULL（归入「未分类」），完整保留原内容及个人/全员可见范围。
-- 可重复执行。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `channel_quick_reply_category` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '编号',
  `name` varchar(100) NOT NULL COMMENT '分类名称',
  `description` varchar(255) NULL DEFAULT '' COMMENT '分类描述',
  `sort` int NOT NULL DEFAULT 0 COMMENT '排序，越小越靠前',
  `creator` varchar(64) NULL DEFAULT '' COMMENT '创建者',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updater` varchar(64) NULL DEFAULT '' COMMENT '更新者',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` bit(1) NOT NULL DEFAULT b'0' COMMENT '是否删除',
  `tenant_id` bigint NOT NULL DEFAULT 0 COMMENT '租户编号',
  PRIMARY KEY (`id`),
  KEY `idx_tenant_sort` (`tenant_id`, `sort`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '话术库分类';

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `channel_quick_reply` ADD COLUMN `category_id` bigint NULL DEFAULT NULL COMMENT ''所属话术分类编号，为空表示未分类'' AFTER `id`',
  'SELECT 1')
  FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_quick_reply' AND COLUMN_NAME = 'category_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `channel_quick_reply` ADD COLUMN `attachments` mediumtext NULL COMMENT ''配套附件列表 JSON：[{name,url,size,mimeType}]'' AFTER `content`',
  'SELECT 1')
  FROM INFORMATION_SCHEMA.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_quick_reply' AND COLUMN_NAME = 'attachments');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `channel_quick_reply` ADD INDEX `idx_category` (`category_id`)',
  'SELECT 1')
  FROM INFORMATION_SCHEMA.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'channel_quick_reply' AND INDEX_NAME = 'idx_category');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

UPDATE `system_menu` SET `name` = '全员话术库维护' WHERE `id` = 23203;
