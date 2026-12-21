-- 068：新增「客户去重清理」独立权限（crm:customer:dedup）
--
-- 背景：
-- 1. 历史重复客户扫描与合并原仅限企业管理员，且成员权限矩阵里无法单独勾选；
-- 2. 改为按负责人数据范围隔离：普通成员仅可扫描并合并自己名下的重复客户，管理员/全公司数据范围角色默认扫自己名下、也可主动切换全公司；
-- 3. 3 套系统预设角色（业务员 cgch_sales / 运营 cgch_ops / 业务员+运营 cgch_sales_ops）及管理员角色默认全部开通该权限，管理员仍可在角色权限里自由开关。
--
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

-- 1. 在「客户（id=474）」下新增按钮权限：客户去重清理（id=21012，permission=crm:customer:dedup）
INSERT INTO `system_menu` (
  `id`, `name`, `permission`, `type`, `sort`, `parent_id`,
  `path`, `icon`, `component`, `component_name`,
  `status`, `visible`, `keep_alive`, `always_show`,
  `creator`, `updater`, `deleted`
)
SELECT 21012, '客户去重清理', 'crm:customer:dedup', 3, 7, 474,
       '', '', '', NULL,
       0, b'1', b'1', b'1',
       'admin', 'admin', b'0'
  FROM DUAL
 WHERE NOT EXISTS (
   SELECT 1 FROM `system_menu` WHERE `id` = 21012 OR (`permission` = 'crm:customer:dedup' AND `deleted` = b'0')
 );

-- 2. 追加到所有未删除租户套餐的 menu_ids（凡已包含客户菜单 474 的套餐自动拥有，新建租户自动继承）
UPDATE `system_tenant_package` p
  JOIN `system_menu` m ON m.`permission` = 'crm:customer:dedup' AND m.`deleted` = b'0'
   SET p.`menu_ids` = JSON_ARRAY_APPEND(p.`menu_ids`, '$', m.`id`)
 WHERE p.`deleted` = b'0'
   AND JSON_VALID(p.`menu_ids`)
   AND JSON_CONTAINS(p.`menu_ids`, '474')
   AND NOT JSON_CONTAINS(p.`menu_ids`, CAST(m.`id` AS JSON));

-- 3. 为所有租户（含平台租户模板）的管理员与 3 套预设角色默认授予「客户去重清理」权限
INSERT INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `updater`, `deleted`, `tenant_id`)
SELECT r.`id`, m.`id`, '1', '1', b'0', r.`tenant_id`
  FROM `system_role` r
  JOIN `system_tenant` t ON t.`id` = r.`tenant_id` AND t.`deleted` = b'0'
  LEFT JOIN `system_tenant_package` pkg ON pkg.`id` = t.`package_id` AND pkg.`deleted` = b'0'
  JOIN `system_menu` m ON m.`permission` = 'crm:customer:dedup' AND m.`deleted` = b'0' AND m.`status` = 0
 WHERE r.`deleted` = b'0'
   AND r.`code` IN ('tenant_admin', 'crm_admin', 'cgch_sales', 'cgch_ops', 'cgch_sales_ops')
   AND (t.`package_id` = 0 OR pkg.`id` IS NULL OR (JSON_VALID(pkg.`menu_ids`) AND JSON_CONTAINS(pkg.`menu_ids`, CAST(m.`id` AS JSON))))
   AND NOT EXISTS (
     SELECT 1 FROM `system_role_menu` x
      WHERE x.`role_id` = r.`id` AND x.`menu_id` = m.`id` AND x.`deleted` = b'0'
   );
