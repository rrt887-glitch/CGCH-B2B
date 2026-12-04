-- 055：清理已下线渠道的遗留账号
-- 背景：历史第三方托管接入已移除，LinkedIn / Telegram 不再支持；数据库里残留的账号会让
--       会话页出现重复或无效的渠道胶囊（例如同一租户两个 Instagram）。
-- 处理：软删除这些账号（deleted=1），数据保留可恢复。
-- 可重复执行。

SET NAMES utf8mb4;

UPDATE `channel_wa_account`
SET `deleted` = b'1'
WHERE `deleted` = b'0'
  AND (
    `auth_type` = 'unipile' /* 历史第三方托管接入方式 */
    OR `platform` IN ('linkedin', 'telegram')
  );
