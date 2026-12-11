-- 生产测试数据清理（CRM-03）：只提供核对清单 + 执行模板，不放进自动迁移！
-- 使用前：
--   1) 必须先完成一遍备份（deploy/backup 脚本或运维手册里的备份流程）
--   2) 逐段执行 SELECT 核对（默认只查不改），确认名单无误
--   3) 需要删除时，手工把对应语句取消注释，整段在事务中执行，并核对影响行数
--   4) 建议优先软删（deleted = b'1'），确认业务无影响后再考虑物理删除
SET NAMES utf8mb4;

-- ============================================================
-- 1. 疑似测试客户（按名称关键字）
-- ============================================================
SELECT id, name, company_name, owner_user_id, mobile, whatsapp, create_time
  FROM crm_customer
 WHERE deleted = b'0'
   AND (name LIKE '%功能测试%' OR name LIKE '%CGCH-QA%' OR name LIKE '%修复回归%'
        OR name LIKE '%huiyia%' OR name LIKE '%heary%' OR name LIKE '%隐藏号码%'
        OR company_name LIKE '%功能测试%' OR company_name LIKE '%修复回归%'
        OR company_name LIKE '%CGCH-QA%')
 ORDER BY id;

-- ============================================================
-- 2. 这些客户关联的订单 / 商机 / 联系人 / 线索（用于一起核对）
-- ============================================================
SELECT c.id, c.name, c.no, c.total_price, c.order_date, c.create_time
  FROM crm_contract c
  JOIN crm_customer cu ON cu.id = c.customer_id
 WHERE c.deleted = b'0' AND cu.deleted = b'0'
   AND (cu.name LIKE '%功能测试%' OR cu.name LIKE '%CGCH-QA%' OR cu.name LIKE '%修复回归%'
        OR cu.name LIKE '%huiyia%' OR cu.name LIKE '%heary%' OR cu.name LIKE '%隐藏号码%')
 ORDER BY c.id;

-- 金额异常/无金额订单（测试单常见：57820 / 24700 / 0）
SELECT id, name, no, customer_id, total_price, order_date, create_time
  FROM crm_contract
 WHERE deleted = b'0' AND total_price IN (0, 24700, 57820)
 ORDER BY id;

SELECT id, name, customer_id, create_time FROM crm_business
 WHERE deleted = b'0' AND customer_id IN (
   SELECT id FROM crm_customer WHERE deleted = b'0'
     AND (name LIKE '%功能测试%' OR name LIKE '%CGCH-QA%' OR name LIKE '%修复回归%'
          OR name LIKE '%huiyia%' OR name LIKE '%heary%' OR name LIKE '%隐藏号码%'))
 ORDER BY id;

SELECT id, name, customer_id, mobile, create_time FROM crm_contact
 WHERE deleted = b'0'
   AND (name LIKE '%功能测试%' OR name LIKE '%CGCH-QA%' OR name LIKE '%修复回归%'
        OR name LIKE '%隐藏号码%'
        OR customer_id IN (SELECT id FROM crm_customer WHERE deleted = b'0'
             AND (name LIKE '%功能测试%' OR name LIKE '%CGCH-QA%' OR name LIKE '%修复回归%')))
 ORDER BY id;

-- ============================================================
-- 3. 内部号码会话（同事之间互发消息；代码已默认隐藏，数据可按需清理）
--    把下面两个号码换成自己的号码（纯数字）后执行
-- ============================================================
SET @own1 := '8618675095407';
SET @own2 := '8613266280149';

SELECT c.id, c.account_id, c.platform, c.wa_id, c.profile_name, c.last_message_time, c.last_message_preview
  FROM channel_wa_conversation c
 WHERE c.deleted = b'0' AND c.platform = 'whatsapp'
   AND c.wa_id IN (@own1, @own2)
 ORDER BY c.id;

SELECT m.id, m.conversation_id, m.direction, m.message_time, LEFT(m.text_body, 80) AS body
  FROM channel_wa_message m
  JOIN channel_wa_conversation c ON c.id = m.conversation_id
 WHERE m.deleted = b'0' AND c.deleted = b'0' AND c.platform = 'whatsapp'
   AND c.wa_id IN (@own1, @own2)
 ORDER BY m.id;

-- ============================================================
-- 4. 执行模板（核对无误后再取消注释；建议逐段、事务内执行）
-- ============================================================
-- START TRANSACTION;
-- 4.1 软删测试客户及其关联（按上面第 1 段的名单，示例：4 个名字关键字）
-- UPDATE crm_customer SET deleted = b'1'
--  WHERE deleted = b'0' AND (name LIKE '%功能测试%' OR name LIKE '%CGCH-QA%' OR name LIKE '%修复回归%'
--        OR name LIKE '%huiyia%' OR name LIKE '%heary%' OR name LIKE '%隐藏号码%');
-- 4.2 软删这些客户的订单/商机/联系人（先跑 SELECT 核对影响行数）
-- UPDATE crm_contract c JOIN crm_customer cu ON cu.id = c.customer_id
--    SET c.deleted = b'1'
--  WHERE c.deleted = b'0' AND cu.deleted = b'0'
--    AND (cu.name LIKE '%功能测试%' OR cu.name LIKE '%CGCH-QA%' OR cu.name LIKE '%修复回归%'
--         OR cu.name LIKE '%huiyia%' OR cu.name LIKE '%heary%' OR cu.name LIKE '%隐藏号码%');
-- 4.3 软删内部号码会话及其消息
-- UPDATE channel_wa_message m JOIN channel_wa_conversation c ON c.id = m.conversation_id
--    SET m.deleted = b'1'
--  WHERE m.deleted = b'0' AND c.deleted = b'0' AND c.platform = 'whatsapp'
--    AND c.wa_id IN (@own1, @own2);
-- UPDATE channel_wa_conversation
--    SET deleted = b'1'
--  WHERE deleted = b'0' AND platform = 'whatsapp' AND wa_id IN (@own1, @own2);
-- COMMIT;
-- 若核对后发现删错：ROLLBACK;（事务提交前）或按备份恢复。

-- ============================================================
-- 5. 清理后自检
-- ============================================================
SELECT COUNT(*) AS remaining_test_customers FROM crm_customer
 WHERE deleted = b'0' AND (name LIKE '%功能测试%' OR name LIKE '%CGCH-QA%' OR name LIKE '%修复回归%'
       OR name LIKE '%huiyia%' OR name LIKE '%heary%' OR name LIKE '%隐藏号码%');
SELECT COUNT(*) AS remaining_internal_conversations FROM channel_wa_conversation
 WHERE deleted = b'0' AND platform = 'whatsapp' AND wa_id IN (@own1, @own2);
