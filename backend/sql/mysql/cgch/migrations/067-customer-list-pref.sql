-- 067：客户列表「列设置」个人配置 + 跟进小记查询索引
-- 需求：客户列表支持自定义表头顺序 / 显示隐藏 / 列宽，按登录用户保存到服务端。
-- 可重复执行（幂等）。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `crm_customer_list_pref` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '编号',
  `user_id` bigint NOT NULL COMMENT '用户编号（配置归属人）',
  `config` text NULL COMMENT '列设置 JSON：{"order":[...],"hidden":[...],"widths":{...}}',
  `creator` varchar(64) NULL DEFAULT '' COMMENT '创建者',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updater` varchar(64) NULL DEFAULT '' COMMENT '更新者',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` bit(1) NOT NULL DEFAULT b'0' COMMENT '是否删除',
  `tenant_id` bigint NOT NULL DEFAULT 0 COMMENT '租户编号',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_user` (`tenant_id`, `user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = '客户列表个人列设置';

-- 客户列表「跟进小记」列按 biz_type + biz_id 取最新一条，补上含 id 的联合索引
SET @has_tbl := (SELECT COUNT(*) FROM information_schema.TABLES
    WHERE table_schema = DATABASE() AND table_name = 'crm_follow_up_record');
SET @has_idx := (SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'crm_follow_up_record' AND index_name = 'idx_biz_latest');
SET @ddl := IF(@has_tbl > 0 AND @has_idx = 0,
    'ALTER TABLE `crm_follow_up_record` ADD INDEX `idx_biz_latest` (`biz_type`, `biz_id`, `id`)',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
