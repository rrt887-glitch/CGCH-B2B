-- 072：智能触达配套清理
-- 1) 新增「智能触达到期」站内信模板（cgch_outreach_due）
-- 2) 节点执行方式清理：前端已去掉「全自动发送」选项（当前没有自动发送调度），
--    历史若有人选过 auto，统一降级为「AI 起草 + 人工确认」(ai_assist)
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

INSERT INTO `system_notify_template` (`name`, `code`, `nickname`, `content`, `type`, `params`, `status`, `remark`, `creator`, `updater`)
SELECT '智能触达到期', 'cgch_outreach_due', 'CGCH 数字员工',
       '你有 {dueCount} 条智能触达待办已到期（其中 {overdueCount} 条已逾期），请到今日工作台处理',
       1, '["dueCount","overdueCount"]', 0, '7 轮智能触达到期/逾期提醒', '1', '1'
  FROM DUAL
 WHERE NOT EXISTS (
   SELECT 1 FROM `system_notify_template` WHERE `code` = 'cgch_outreach_due' AND `deleted` = b'0'
 );

UPDATE `channel_outreach_node` SET `exec_mode` = 'ai_assist' WHERE `exec_mode` = 'auto';
