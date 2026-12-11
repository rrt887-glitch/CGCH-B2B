-- 062：收费上线安全收口
-- 1) 关闭公网自助注册：收费 SaaS 不应允许任何人自助注册进任意租户（种子默认是 true）
-- 2) 禁用 DEBUG_DING_TALK 调试短信通道：生产不应保留"验证码只打日志"的调试通道
-- 可重复执行。

SET NAMES utf8mb4;

UPDATE `infra_config`
SET `value` = 'false', `updater` = '1', `update_time` = NOW()
WHERE `config_key` = 'system.user.register-enabled'
  AND `deleted` = b'0';

UPDATE `system_sms_channel`
SET `status` = 1, `updater` = '1', `update_time` = NOW()
WHERE `code` = 'DEBUG_DING_TALK'
  AND `deleted` = b'0'
  AND `status` = 0;
