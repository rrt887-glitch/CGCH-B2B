-- 056：彻底清除历史第三方托管接入（Unipile）的数据
-- 背景：
--   1) 该接入方式已整体下线，代码与迁移脚本都已删除；
--   2) 数据库里还留着凭证表、授权状态表、以及挂在它下面的渠道账号/会话/消息。
-- 处理：删除这些表与数据（账号、会话、消息一并硬删除，不可恢复）。
-- 可重复执行。

SET NAMES utf8mb4;

-- 1) 历史账号的会话与消息
DELETE FROM `channel_wa_message`
WHERE `account_id` IN (SELECT `id` FROM `channel_wa_account` WHERE `auth_type` = 'unipile');

DELETE FROM `channel_wa_conversation`
WHERE `account_id` IN (SELECT `id` FROM `channel_wa_account` WHERE `auth_type` = 'unipile');

-- 2) 历史账号本身（软删除过的也一并清掉）
DELETE FROM `channel_wa_account` WHERE `auth_type` = 'unipile';

-- 3) 凭证表与授权状态表
DROP TABLE IF EXISTS `channel_unipile_credential`;
DROP TABLE IF EXISTS `channel_unipile_auth_state`;

-- 4) 菜单 / 权限里可能残留的历史项
DELETE FROM `system_role_menu`
WHERE `menu_id` IN (SELECT `id` FROM `system_menu` WHERE `permission` LIKE 'channel:unipile%');

DELETE FROM `system_menu` WHERE `permission` LIKE 'channel:unipile%';
