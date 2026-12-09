-- 租户管理员「角色与权限管理」权限补齐：
-- 为客户标准版套餐（id=200）以及已有租户的 tenant_admin 角色补齐角色增删改查与权限分配菜单（30,31,32,33,78,79）。
-- 可重复执行（幂等）。
SET NAMES utf8mb4;

-- 1. 补齐客户标准版套餐（id=200）的 menu_ids（保留原有配置，仅追加缺失的 6 个菜单 ID）
UPDATE `system_tenant_package`
   SET `menu_ids` = (
     SELECT CAST(JSON_ARRAYAGG(v) AS CHAR)
       FROM (
         SELECT DISTINCT jt.v
           FROM JSON_TABLE(`system_tenant_package`.`menu_ids`, '$[*]' COLUMNS (v BIGINT PATH '$')) jt
         UNION
         SELECT 30 UNION SELECT 31 UNION SELECT 32 UNION SELECT 33 UNION SELECT 78 UNION SELECT 79
       ) merged
   )
 WHERE `id` = 200 AND `deleted` = b'0' AND JSON_VALID(`menu_ids`);

-- 2. 为所有已有租户的 tenant_admin 角色补齐这 6 个菜单权限
INSERT INTO `system_role_menu` (`role_id`, `menu_id`, `creator`, `updater`, `deleted`, `tenant_id`)
SELECT r.`id`, m.`id`, '1', '1', b'0', r.`tenant_id`
  FROM `system_role` r
  JOIN `system_menu` m ON m.`id` IN (30, 31, 32, 33, 78, 79) AND m.`deleted` = b'0' AND m.`status` = 0
 WHERE r.`code` = 'tenant_admin' AND r.`deleted` = b'0'
   AND NOT EXISTS (
     SELECT 1 FROM `system_role_menu` x
      WHERE x.`role_id` = r.`id` AND x.`menu_id` = m.`id` AND x.`deleted` = b'0'
   );
