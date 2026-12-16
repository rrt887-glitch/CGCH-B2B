-- 067：延长默认 OAuth2 客户端的 accessToken 有效期至 24 小时（86400 秒）
-- 背景：
--   原 default 客户端 access_token_validity_seconds 仅为 1800 秒（30 分钟），
--   外贸业务员全天挂机使用工作台时频繁触发令牌过期与刷新；
--   调整为 24 小时，配合 30 天 refreshToken 与前端无感刷新，减少不必要的过期窗口。
-- 可重复执行（仅在当前值小于 86400 时更新，不会覆盖手工调大的配置）。

SET NAMES utf8mb4;

UPDATE `system_oauth2_client`
SET `access_token_validity_seconds` = 86400,
    `updater` = '1',
    `update_time` = NOW()
WHERE `client_id` = 'default'
  AND `deleted` = b'0'
  AND `access_token_validity_seconds` < 86400;
