-- 063：清理 OAuth2 演示客户端并把 default 客户端降权
-- 背景：
--   1) 种子数据里带着 test / test2、yudao-sso-demo-* 等演示客户端，密钥是公开的；
--   2) default 客户端密钥 admin123 且开放 password / client_credentials / implicit 授权，
--      可绕过登录页滑块验证码直接换 token（上线前必须关闭）。
-- 处理：删除演示客户端；default 客户端只保留授权码模式，并轮换密钥、关闭自动批准。
-- 可重复执行。

SET NAMES utf8mb4;

DELETE FROM `system_oauth2_client`
WHERE `client_id` IN ('test', 'yudao-sso-demo-by-password', 'yudao-sso-demo-by-code');

UPDATE `system_oauth2_client`
SET `secret` = REPLACE(UUID(), '-', ''),
    `authorized_grant_types` = '["authorization_code","refresh_token"]',
    `auto_approve_scopes` = NULL,
    `updater` = '1',
    `update_time` = NOW()
WHERE `client_id` = 'default'
  AND `deleted` = b'0';
