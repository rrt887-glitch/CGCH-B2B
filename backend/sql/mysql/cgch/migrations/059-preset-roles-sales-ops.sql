-- 成员与角色预设默认角色升级：
-- 将预设默认角色统一为 3 套：业务员（cgch_sales）、运营（cgch_ops）、业务员+运营（cgch_sales_ops），
-- 数据可见范围均为「仅看自己负责的客资与会话」（data_scope = 5），权限按产品确认矩阵配置。
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

-- 1. 清理/归并已有同名自定义空角色，避免与预设角色重名冲突
-- 1.1 若租户里已有叫「运营」的自定义角色且尚无 cgch_ops，则直接升级为预设角色 cgch_ops（保留已分配成员）
UPDATE `system_role` r
   SET r.`code` = 'cgch_ops', r.`type` = 1, r.`sort` = 2, r.`data_scope` = 5,
       r.`remark` = '系统预设：客资导入导出、公海分配与渠道号码维护；仅看自己负责的客资与会话'
 WHERE r.`name` = '运营' AND r.`code` <> 'cgch_ops' AND r.`deleted` = b'0'
   AND NOT EXISTS (
     SELECT 1 FROM (SELECT `tenant_id` FROM `system_role` WHERE `code` = 'cgch_ops' AND `deleted` = b'0') x
      WHERE x.`tenant_id` = r.`tenant_id`
   );

-- 1.2 若租户里已有叫「业务员+运营」的自定义角色且尚无 cgch_sales_ops，则直接升级为预设角色 cgch_sales_ops
UPDATE `system_role` r
   SET r.`code` = 'cgch_sales_ops', r.`type` = 1, r.`sort` = 3, r.`data_scope` = 5,
       r.`remark` = '系统预设：兼具业务员与运营全部权限；仅看自己负责的客资与会话'
 WHERE r.`name` = '业务员+运营' AND r.`code` <> 'cgch_sales_ops' AND r.`deleted` = b'0'
   AND NOT EXISTS (
     SELECT 1 FROM (SELECT `tenant_id` FROM `system_role` WHERE `code` = 'cgch_sales_ops' AND `deleted` = b'0') x
      WHERE x.`tenant_id` = r.`tenant_id`
   );

-- 1.3 若租户里已有叫「业务员」的自定义空角色（无成员关联）且已有 cgch_sales，软删除该空角色，让 cgch_sales 统一更名为「业务员」
UPDATE `system_role` r
   SET r.`deleted` = b'1'
 WHERE r.`name` = '业务员' AND r.`code` <> 'cgch_sales' AND r.`type` = 2 AND r.`deleted` = b'0'
   AND EXISTS (
     SELECT 1 FROM (SELECT `tenant_id` FROM `system_role` WHERE `code` = 'cgch_sales' AND `deleted` = b'0') x
      WHERE x.`tenant_id` = r.`tenant_id`
   )
   AND NOT EXISTS (
     SELECT 1 FROM `system_user_role` ur WHERE ur.`role_id` = r.`id` AND ur.`deleted` = b'0'
   );

-- 1.4 将所有租户的 cgch_sales 名称统一为「业务员」、sort=1、data_scope=5（若该租户无其他同名角色）
UPDATE `system_role` r
   SET r.`name` = '业务员', r.`sort` = 1, r.`type` = 1, r.`data_scope` = 5,
       r.`remark` = '系统预设：日常接待、跟进客户与商机订单；仅看自己负责的客资与会话'
 WHERE r.`code` = 'cgch_sales' AND r.`deleted` = b'0'
   AND NOT EXISTS (
     SELECT 1 FROM (SELECT `id`, `tenant_id` FROM `system_role` WHERE `name` = '业务员' AND `deleted` = b'0') x
      WHERE x.`tenant_id` = r.`tenant_id` AND x.`id` <> r.`id`
   );

-- 2. 为所有未删除的租户补齐缺失的 3 套预设角色（业务员、运营、业务员+运营）
INSERT INTO `system_role` (`name`, `code`, `sort`, `data_scope`, `data_scope_dept_ids`, `status`, `type`, `remark`, `creator`, `updater`, `deleted`, `tenant_id`)
SELECT '业务员', 'cgch_sales', 1, 5, '', 0, 1, '系统预设：日常接待、跟进客户与商机订单；仅看自己负责的客资与会话', '1', '1', b'0', t.`id`
  FROM `system_tenant` t
 WHERE t.`deleted` = b'0'
   AND NOT EXISTS (SELECT 1 FROM `system_role` r WHERE r.`tenant_id` = t.`id` AND r.`code` = 'cgch_sales' AND r.`deleted` = b'0');

INSERT INTO `system_role` (`name`, `code`, `sort`, `data_scope`, `data_scope_dept_ids`, `status`, `type`, `remark`, `creator`, `updater`, `deleted`, `tenant_id`)
SELECT '运营', 'cgch_ops', 2, 5, '', 0, 1, '系统预设：客资导入导出、公海分配与渠道号码维护；仅看自己负责的客资与会话', '1', '1', b'0', t.`id`
  FROM `system_tenant` t
 WHERE t.`deleted` = b'0'
   AND NOT EXISTS (SELECT 1 FROM `system_role` r WHERE r.`tenant_id` = t.`id` AND r.`code` = 'cgch_ops' AND r.`deleted` = b'0');

INSERT INTO `system_role` (`name`, `code`, `sort`, `data_scope`, `data_scope_dept_ids`, `status`, `type`, `remark`, `creator`, `updater`, `deleted`, `tenant_id`)
SELECT '业务员+运营', 'cgch_sales_ops', 3, 5, '', 0, 1, '系统预设：兼具业务员与运营全部权限；仅看自己负责的客资与会话', '1', '1', b'0', t.`id`
  FROM `system_tenant` t
 WHERE t.`deleted` = b'0'
   AND NOT EXISTS (SELECT 1 FROM `system_role` r WHERE r.`tenant_id` = t.`id` AND r.`code` = 'cgch_sales_ops' AND r.`deleted` = b'0');

-- 3. 重置 3 套预设角色的菜单权限（先软删旧映射，再按确认矩阵 + 祖先目录写入，与租户套餐取交集）
UPDATE `system_role_menu` rm
  JOIN `system_role` r ON r.`id` = rm.`role_id`
   SET rm.`deleted` = b'1'
 WHERE r.`code` IN ('cgch_sales', 'cgch_ops', 'cgch_sales_ops') AND r.`deleted` = b'0' AND rm.`deleted` = b'0';

-- 3.1 业务员（cgch_sales）权限矩阵 + 全部祖先目录/页面
INSERT INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `updater`, `deleted`, `tenant_id`)
WITH RECURSIVE target_menus AS (
  SELECT m.`id`, m.`parent_id`
    FROM `system_menu` m
   WHERE m.`deleted` = b'0' AND m.`status` = 0
     AND m.`permission` IN (
       'crm:clue:query', 'crm:clue:create', 'crm:clue:update', 'crm:clue:delete',
       'crm:customer:receive', 'crm:customer-pool-config:query', 'crm:customer-pool-config:update',
       'crm:customer:query', 'crm:customer:create', 'crm:customer:update', 'crm:customer:delete',
       'crm:contact:query', 'crm:contact:create', 'crm:contact:update', 'crm:contact:delete',
       'crm:business:query', 'crm:business:create', 'crm:business:update', 'crm:business:delete', 'crm:business:export',
       'crm:contract:query', 'crm:contract:create', 'crm:contract:update', 'crm:contract:delete', 'crm:contract:export',
       'crm:product:query', 'crm:product-category:query',
       'crm:receivable:query', 'crm:receivable-plan:query',
       'crm:receivable:create', 'crm:receivable:update', 'crm:receivable:delete',
       'crm:receivable-plan:create', 'crm:receivable-plan:update', 'crm:receivable-plan:delete',
       'channel:wa-message:query', 'channel:wa-message:send', 'channel:wa-account:query',
       'channel:wa-account:create', 'channel:wa-account:update', 'channel:wa-account:delete',
       'channel:mail-message:query', 'channel:mail-message:send', 'channel:mail-message:delete',
       'channel:mail-account:query', 'channel:mail-account:create', 'channel:mail-account:update', 'channel:mail-account:delete',
       'channel:send-policy',
       'channel:ai:draft',
       'channel:research', 'channel:reactivate', 'channel:assistant', 'channel:ai:report', 'channel:dashboard:query',
       'channel:quick-reply:manage'
     )
  UNION
  SELECT p.`id`, p.`parent_id`
    FROM `system_menu` p
    JOIN target_menus tm ON tm.`parent_id` = p.`id`
   WHERE p.`deleted` = b'0' AND p.`status` = 0
)
SELECT r.`id`, tm.`id`, '1', '1', b'0', r.`tenant_id`
  FROM `system_role` r
  JOIN `system_tenant` t ON t.`id` = r.`tenant_id` AND t.`deleted` = b'0'
  LEFT JOIN `system_tenant_package` pkg ON pkg.`id` = t.`package_id` AND pkg.`deleted` = b'0'
  JOIN (SELECT DISTINCT `id` FROM target_menus) tm
 WHERE r.`code` = 'cgch_sales' AND r.`deleted` = b'0'
   AND (t.`package_id` = 0 OR pkg.`id` IS NULL OR (JSON_VALID(pkg.`menu_ids`) AND JSON_CONTAINS(pkg.`menu_ids`, CAST(tm.`id` AS JSON))));

-- 3.2 运营（cgch_ops）权限矩阵 + 全部祖先目录/页面
INSERT INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `updater`, `deleted`, `tenant_id`)
WITH RECURSIVE target_menus AS (
  SELECT m.`id`, m.`parent_id`
    FROM `system_menu` m
   WHERE m.`deleted` = b'0' AND m.`status` = 0
     AND m.`permission` IN (
       'crm:clue:query', 'crm:clue:create', 'crm:clue:update',
       'crm:customer:receive', 'crm:customer:distribute',
       'crm:customer:query', 'crm:customer:create', 'crm:customer:update', 'crm:customer:import', 'crm:customer:export', 'crm:customer:delete',
       'crm:contact:query', 'crm:contact:create', 'crm:contact:update',
       'crm:product:query', 'crm:product-category:query',
       'channel:wa-message:query',
       'channel:wa-account:query', 'channel:wa-account:create', 'channel:wa-account:update', 'channel:wa-account:delete',
       'channel:mail-message:query',
       'channel:quick-reply:manage'
     )
  UNION
  SELECT p.`id`, p.`parent_id`
    FROM `system_menu` p
    JOIN target_menus tm ON tm.`parent_id` = p.`id`
   WHERE p.`deleted` = b'0' AND p.`status` = 0
)
SELECT r.`id`, tm.`id`, '1', '1', b'0', r.`tenant_id`
  FROM `system_role` r
  JOIN `system_tenant` t ON t.`id` = r.`tenant_id` AND t.`deleted` = b'0'
  LEFT JOIN `system_tenant_package` pkg ON pkg.`id` = t.`package_id` AND pkg.`deleted` = b'0'
  JOIN (SELECT DISTINCT `id` FROM target_menus) tm
 WHERE r.`code` = 'cgch_ops' AND r.`deleted` = b'0'
   AND (t.`package_id` = 0 OR pkg.`id` IS NULL OR (JSON_VALID(pkg.`menu_ids`) AND JSON_CONTAINS(pkg.`menu_ids`, CAST(tm.`id` AS JSON))));

-- 3.3 业务员+运营（cgch_sales_ops）权限矩阵（业务员 ∪ 运营）+ 全部祖先目录/页面
INSERT INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `updater`, `deleted`, `tenant_id`)
WITH RECURSIVE target_menus AS (
  SELECT m.`id`, m.`parent_id`
    FROM `system_menu` m
   WHERE m.`deleted` = b'0' AND m.`status` = 0
     AND m.`permission` IN (
       'crm:clue:query', 'crm:clue:create', 'crm:clue:update', 'crm:clue:delete',
       'crm:customer:receive', 'crm:customer:distribute', 'crm:customer-pool-config:query', 'crm:customer-pool-config:update',
       'crm:customer:query', 'crm:customer:create', 'crm:customer:update', 'crm:customer:import', 'crm:customer:export', 'crm:customer:delete',
       'crm:contact:query', 'crm:contact:create', 'crm:contact:update', 'crm:contact:delete',
       'crm:business:query', 'crm:business:create', 'crm:business:update', 'crm:business:delete', 'crm:business:export',
       'crm:contract:query', 'crm:contract:create', 'crm:contract:update', 'crm:contract:delete', 'crm:contract:export',
       'crm:product:query', 'crm:product-category:query',
       'crm:receivable:query', 'crm:receivable-plan:query',
       'crm:receivable:create', 'crm:receivable:update', 'crm:receivable:delete',
       'crm:receivable-plan:create', 'crm:receivable-plan:update', 'crm:receivable-plan:delete',
       'channel:wa-message:query', 'channel:wa-message:send', 'channel:wa-account:query',
       'channel:wa-account:create', 'channel:wa-account:update', 'channel:wa-account:delete',
       'channel:mail-message:query', 'channel:mail-message:send', 'channel:mail-message:delete',
       'channel:mail-account:query', 'channel:mail-account:create', 'channel:mail-account:update', 'channel:mail-account:delete',
       'channel:send-policy',
       'channel:ai:draft',
       'channel:research', 'channel:reactivate', 'channel:assistant', 'channel:ai:report', 'channel:dashboard:query',
       'channel:quick-reply:manage'
     )
  UNION
  SELECT p.`id`, p.`parent_id`
    FROM `system_menu` p
    JOIN target_menus tm ON tm.`parent_id` = p.`id`
   WHERE p.`deleted` = b'0' AND p.`status` = 0
)
SELECT r.`id`, tm.`id`, '1', '1', b'0', r.`tenant_id`
  FROM `system_role` r
  JOIN `system_tenant` t ON t.`id` = r.`tenant_id` AND t.`deleted` = b'0'
  LEFT JOIN `system_tenant_package` pkg ON pkg.`id` = t.`package_id` AND pkg.`deleted` = b'0'
  JOIN (SELECT DISTINCT `id` FROM target_menus) tm
 WHERE r.`code` = 'cgch_sales_ops' AND r.`deleted` = b'0'
   AND (t.`package_id` = 0 OR pkg.`id` IS NULL OR (JSON_VALID(pkg.`menu_ids`) AND JSON_CONTAINS(pkg.`menu_ids`, CAST(tm.`id` AS JSON))));
