-- 050：SocialAPI（官方 Meta 托管连接器）品牌映射
-- 每个租户一个 brand，用于把 webhook 事件路由到正确的客户。
-- 可重复执行。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `channel_socialapi_brand` (
  `tenant_id` bigint NOT NULL COMMENT '租户编号',
  `brand_id` varchar(64) NOT NULL COMMENT 'SocialAPI 品牌编号',
  `creator` varchar(64) NULL DEFAULT '' COMMENT '创建者',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updater` varchar(64) NULL DEFAULT '' COMMENT '更新者',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` bit(1) NOT NULL DEFAULT b'0' COMMENT '是否删除',
  PRIMARY KEY (`tenant_id`),
  KEY `idx_brand` (`brand_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'SocialAPI 品牌映射';
