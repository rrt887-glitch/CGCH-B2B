-- AI-01：清理历史「营销/通知邮件」生成的 AI 待确认草稿（manual，不随部署自动执行）
--
-- 背景：此前 AI 会给 SHEIN / Render / Walmart 等营销邮件写「这是营销邮件，无需处理」的草稿，
--       既消耗 token，又堆满「待确认 / AI 回复日志」。代码已改为在生成前跳过营销/通知邮件，
--       这个脚本用于把**历史遗留**的 pending 草稿标记为已放弃（discarded），可选执行。
--
-- 使用前：
--   1) 先备份数据库
--   2) 先跑 SELECT 核对命中数量与内容
--   3) 确认无误后取消 UPDATE 的注释，事务内执行并核对影响行数
SET NAMES utf8mb4;

-- 1) 核对：营销/通知邮件生成的待确认草稿
SELECT d.id, d.status, d.reason, m.from_address, m.subject, LEFT(d.question, 80) AS question, d.create_time
  FROM channel_ai_draft d
  JOIN channel_mail_message m ON m.id = d.ref_id AND m.deleted = b'0'
 WHERE d.deleted = b'0' AND d.channel = 'mail' AND d.status = 'pending'
   AND (
     LOWER(m.from_address) REGEXP '(microsoftrewards|temu|office|paypal|aliexpress|workos|linkedin|facebook|instagram|shopify|canva|render|artlist|stripe|godaddy|namecheap|semrush|ahrefs|grammarly|slack|notion|upwork|fiverr|hubspot|mailchimp|sendgrid|mailgun|constantcontact|google|microsoft|tiktok|walmart|amazon|shein|ebay)\\.(com|io|net|org|us|so)'
     OR LOWER(SUBSTRING_INDEX(m.from_address, '@', 1)) REGEXP '^(no-?reply|do-?not-?reply|donotreply|notification|notifications|notify|newsletter|newsletters|marketing|promo|promotions?|updates?|digest|system|mailer-daemon|postmaster|bounce|bounces|billing|invoice|receipts?|alerts?)'
     OR LOWER(COALESCE(m.subject, '')) REGEXP '(newsletter|promotional|promotion|unsubscribe|webinar|digest|special offer|limited time|flash sale|% off|折扣|特惠|促销|优惠券|限时|新品上市|退订|营销)'
   )
 ORDER BY d.id;

-- 2) 执行（确认后取消注释；建议事务内执行）
-- START TRANSACTION;
-- UPDATE channel_ai_draft d
--   JOIN channel_mail_message m ON m.id = d.ref_id AND m.deleted = b'0'
--    SET d.status = 'discarded', d.reason_detail = '营销/通知邮件，系统自动忽略'
--  WHERE d.deleted = b'0' AND d.channel = 'mail' AND d.status = 'pending'
--    AND (
--      LOWER(m.from_address) REGEXP '(microsoftrewards|temu|office|paypal|aliexpress|workos|linkedin|facebook|instagram|shopify|canva|render|artlist|stripe|godaddy|namecheap|semrush|ahrefs|grammarly|slack|notion|upwork|fiverr|hubspot|mailchimp|sendgrid|mailgun|constantcontact|google|microsoft|tiktok|walmart|amazon|shein|ebay)\\.(com|io|net|org|us|so)'
--      OR LOWER(SUBSTRING_INDEX(m.from_address, '@', 1)) REGEXP '^(no-?reply|do-?not-?reply|donotreply|notification|notifications|notify|newsletter|newsletters|marketing|promo|promotions?|updates?|digest|system|mailer-daemon|postmaster|bounce|bounces|billing|invoice|receipts?|alerts?)'
--      OR LOWER(COALESCE(m.subject, '')) REGEXP '(newsletter|promotional|promotion|unsubscribe|webinar|digest|special offer|limited time|flash sale|% off|折扣|特惠|促销|优惠券|限时|新品上市|退订|营销)'
--    );
-- COMMIT;

-- 3) 清理后自检
SELECT COUNT(*) AS remaining_marketing_drafts
  FROM channel_ai_draft d
  JOIN channel_mail_message m ON m.id = d.ref_id AND m.deleted = b'0'
 WHERE d.deleted = b'0' AND d.channel = 'mail' AND d.status = 'pending'
   AND LOWER(COALESCE(m.subject, '')) REGEXP '(newsletter|promotional|unsubscribe|% off|促销|优惠)';
