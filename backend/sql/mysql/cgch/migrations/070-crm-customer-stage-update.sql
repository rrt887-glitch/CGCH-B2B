-- 070：客户阶段字典升级——「新询盘」后新增「明确需求」（value=7），「谈判/商务谈判」（value=4）改名「升单跟进」
--
-- 说明：
-- 使用独立字典值 value=7 表示「明确需求」，不修改任何历史客户的 stage 字段值，零数据迁移风险。
-- 前端管道与下拉框均按 sort 顺序展示：1 新询盘 → 7 明确需求 → 2 已报价 → 3 寄样测款 → 4 升单跟进 → 5 已成交 → 6 复购维护。
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

-- 1. 新增「明确需求」（value='7'，sort=2）
INSERT INTO `system_dict_data` (`sort`, `label`, `value`, `dict_type`, `status`, `color_type`, `css_class`, `remark`, `creator`, `updater`, `deleted`)
SELECT 2, '明确需求', '7', 'crm_customer_stage', 0, 'processing', '', '新询盘后明确产品/数量需求', '1', '1', b'0'
  FROM DUAL
 WHERE NOT EXISTS (
   SELECT 1 FROM `system_dict_data`
    WHERE `dict_type` = 'crm_customer_stage' AND `value` = '7' AND `deleted` = b'0'
 );

-- 2. 调整后续阶段排序（2..6 -> sort 3..7），使字典下拉与看板顺序一致
UPDATE `system_dict_data` SET `sort` = 3 WHERE `dict_type` = 'crm_customer_stage' AND `value` = '2' AND `deleted` = b'0';
UPDATE `system_dict_data` SET `sort` = 4 WHERE `dict_type` = 'crm_customer_stage' AND `value` = '3' AND `deleted` = b'0';
UPDATE `system_dict_data` SET `sort` = 5 WHERE `dict_type` = 'crm_customer_stage' AND `value` = '4' AND `deleted` = b'0';
UPDATE `system_dict_data` SET `sort` = 6 WHERE `dict_type` = 'crm_customer_stage' AND `value` = '5' AND `deleted` = b'0';
UPDATE `system_dict_data` SET `sort` = 7 WHERE `dict_type` = 'crm_customer_stage' AND `value` = '6' AND `deleted` = b'0';

-- 3. 「谈判 / 商务谈判」（value='4'）改名为「升单跟进」
UPDATE `system_dict_data`
   SET `label` = '升单跟进'
 WHERE `dict_type` = 'crm_customer_stage'
   AND `value` = '4'
   AND `label` IN ('谈判', '商务谈判')
   AND `deleted` = b'0';
