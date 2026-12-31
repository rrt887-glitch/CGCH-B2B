-- 一次性人工恢复脚本（不会自动执行；不在 migrations 目录）
-- 背景：2026-12-31 核对客户标签/性质导入数据时，验证脚本清理测试数据误用了删除接口，
--       把租户 1（草根出海，平台演示租户）的 8 条演示客户软删除了（客户与数据权限被置 deleted=1；
--       跟进记录、线索等未被删除，线索仍保留 customerId）。
-- 影响：仅恢复 tenant_id=1 中这 8 个名称的客户行及其数据权限行；不删除、不改动其他任何数据。
-- 用法（部署后，先备份再执行）：
--   docker compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" ruoyi-vue-pro' < 本文件
-- 回滚：再次执行 UPDATE ... SET deleted=1 WHERE tenant_id=1 AND name IN (...) 即可（不推荐，除非确认不需要）。

UPDATE `crm_customer`
SET `deleted` = b'0'
WHERE `tenant_id` = 1
  AND `deleted` = b'1'
  AND (
    TRIM(`name`) IN ('BIT', 'Furo One Road Export', 'Mak.J', 'NEO Mash', 'SpaceXSI', 'Vicki Luo', 'Vlad')
    OR `name` LIKE '隐藏号码联系人%0675'
  );

UPDATE `crm_permission` p
JOIN `crm_customer` c ON c.`id` = p.`biz_id` AND c.`tenant_id` = p.`tenant_id`
SET p.`deleted` = b'0'
WHERE c.`tenant_id` = 1
  AND p.`biz_type` = 2
  AND p.`deleted` = b'1'
  AND (
    TRIM(c.`name`) IN ('BIT', 'Furo One Road Export', 'Mak.J', 'NEO Mash', 'SpaceXSI', 'Vicki Luo', 'Vlad')
    OR c.`name` LIKE '隐藏号码联系人%0675'
  );

-- 核对：应恢复 8 条客户
-- SELECT COUNT(*) AS restored FROM `crm_customer`
--  WHERE tenant_id=1 AND deleted=b'0' AND (TRIM(name) IN ('BIT','Furo One Road Export','Mak.J','NEO Mash','SpaceXSI','Vicki Luo','Vlad') OR name LIKE '隐藏号码联系人%0675');
