-- 补齐预设「运营」角色（cgch_ops）缺失的 channel:wa-account:query 菜单权限（幂等，可重复执行）
SET NAMES utf8mb4;

INSERT IGNORE INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `updater`, `deleted`, `tenant_id`)
WITH RECURSIVE target_menus AS (
  SELECT m.`id`, m.`parent_id`
    FROM `system_menu` m
   WHERE m.`deleted` = b'0' AND m.`status` = 0
     AND m.`permission` = 'channel:wa-account:query'
  UNION
  SELECT p.`id`, p.`parent_id`
    FROM `system_menu` p
    JOIN target_menus tm ON tm.`parent_id` = p.`id`
   WHERE p.`deleted` = b'0' AND p.`status` = 0
)
SELECT r.`id`, tm.`id`, '1', '1', b'0', r.`tenant_id`
  FROM `system_role` r
  JOIN `system_tenant` t ON t.`id` = r.`tenant_id` AND t.`deleted` = b'0'
  CROSS JOIN target_menus tm
 WHERE r.`deleted` = b'0'
   AND r.`code` = 'cgch_ops'
   AND NOT EXISTS (
     SELECT 1 FROM `system_role_menu` rm
      WHERE rm.`role_id` = r.`id`
        AND rm.`menu_id` = tm.`id`
        AND rm.`deleted` = b'0'
   );
