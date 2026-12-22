-- 069：批量清洗历史客户 / 线索 / 联系人中 Facebook Lead Ads 等导出的号码前缀（如 p:+526561865788 / tel:+1...）
--
-- 背景：
-- Facebook Lead Ads 导出的手机号自带 `p:` 前缀（如 `p:+526561865788`），历史通过 Excel 导入或社媒进线入库后，
-- 会导致前端局部编辑客户（修改下次跟进提醒、需求产品、备注等）触发 `@Pattern` 报「手机号格式不正确」。
-- 本脚本仅匹配以 `p:/tel:/phone:/mobile:/wa:/whatsapp:` 开头且后接国际/国内号码的记录，安全去除前缀，可重复执行（幂等）。
SET NAMES utf8mb4;

-- 1. 清洗 crm_customer（mobile / telephone / whatsapp）
UPDATE `crm_customer`
   SET `mobile` = TRIM(REGEXP_REPLACE(`mobile`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `mobile` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

UPDATE `crm_customer`
   SET `telephone` = TRIM(REGEXP_REPLACE(`telephone`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `telephone` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

UPDATE `crm_customer`
   SET `whatsapp` = TRIM(REGEXP_REPLACE(`whatsapp`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `whatsapp` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

-- 2. 清洗 crm_clue（mobile / telephone / whatsapp）
UPDATE `crm_clue`
   SET `mobile` = TRIM(REGEXP_REPLACE(`mobile`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `mobile` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

UPDATE `crm_clue`
   SET `telephone` = TRIM(REGEXP_REPLACE(`telephone`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `telephone` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

UPDATE `crm_clue`
   SET `whatsapp` = TRIM(REGEXP_REPLACE(`whatsapp`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `whatsapp` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

-- 3. 清洗 crm_contact（mobile / telephone）
UPDATE `crm_contact`
   SET `mobile` = TRIM(REGEXP_REPLACE(`mobile`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `mobile` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';

UPDATE `crm_contact`
   SET `telephone` = TRIM(REGEXP_REPLACE(`telephone`, '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*', '', 1, 0, 'i'))
 WHERE `deleted` = b'0'
   AND `telephone` REGEXP '^(p|tel|phone|mobile|wa|whatsapp)[[:space:]]*[:：][[:space:]]*[+]?[0-9]';
