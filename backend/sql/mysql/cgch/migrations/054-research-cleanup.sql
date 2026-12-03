-- 054：清理背调垃圾记录与卡住的「进行中」
-- 背景：
--   1) 社交平台的通知邮箱域名（如 mail.instagram.com）被当成企业官网，自动背调刷出一堆
--      company_name='Mail' 的垃圾记录；
--   2) 执行线程异常时 status 会永远停在 running，界面一直显示「进行中」。
-- 处理：删掉已确认的垃圾记录；把超过 10 分钟仍是 running 的标记为 failed。
-- 可重复执行。

SET NAMES utf8mb4;

-- 1) 卡住超过 10 分钟的背调标记失败（新代码也会在打开列表时自动处理，这里清理历史数据）
UPDATE `channel_research`
SET `status` = 'failed',
    `reason_detail` = '背调超时（历史数据），请重新发起'
WHERE `status` = 'running'
  AND `create_time` < DATE_SUB(NOW(), INTERVAL 10 MINUTE);

-- 2) 社交平台通知邮箱伪装成官网的垃圾记录
DELETE FROM `channel_research`
WHERE `website` LIKE 'https://mail.instagram.com%'
   OR (`company_name` = 'Mail' AND `website` LIKE '%instagram.com%');
