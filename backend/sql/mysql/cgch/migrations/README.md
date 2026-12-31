# 数据库升级脚本（migrations）约定

1. **按文件名排序执行**，执行过的文件名记录在 `cgch_migration` 表里，每个文件只执行一次。
2. **已经上线执行过的文件不要改名/改编号**：记录是按文件名匹配的，改名会让它在新环境重跑、在老环境再跑一次。
3. 允许出现重复前缀（例如 062、063、067 各有两条），它们在同一天上线、按前缀后的文件名排序执行；
   新脚本请继续用递增编号（如 `068-...`）。
   **新增数据修复类迁移时，记得同步更新 `.github/workflows/build.yml` 的新装基线排除列表**（否则全新安装会跳过它，如 067 的列设置表就曾因此在新装缺失）。
4. **所有脚本必须可重复执行（幂等）**：新装库会真实执行部分"数据修复类"脚本（见 CI 的新装基线逻辑），
   因此 `CREATE TABLE` 用 `IF NOT EXISTS`、加列/加索引用 `information_schema` 判断后再执行。
5. 数据修复脚本会在**全新安装**时也被执行（CI 新装基线只预标记纯 DDL 脚本），所以不要在里面写死环境相关的数据。
6. 涉及删除数据（如 `064-message-dedupe-unique.sql` 删除重复消息）的脚本，必须在文件头注释说明影响范围与回滚方式。
7. **客户标签 / 客户性质历史脏数据**（旧入口粘贴产生的组合标签、重名标签/性质、客户/线索悬挂 tag_ids）不占迁移编号，
   由应用启动修复器 `CrmTagLegacyRepairRunner` 在每次启动时幂等检查并修复（同步执行；无异常时不写库）。
   它只做可从数据本身证明正确的变换：拆分组合标签、合并同租户重名性质/同父级重名标签、清理悬挂引用；
   **不会**删除客户、不会改动「标签与性质同名」的数据（两表独立，允许同名），性质名称含分隔符时只记 warn 不自动改。
   部署后在日志中搜索 `[CrmTagLegacyRepair]` 可核对每个租户的 splitTags/createdTags/removedTags/cleanedCustomers 等统计。

## 当前关键数据修复脚本

| 文件 | 作用 | 影响 |
|---|---|---|
| `050-socialapi-brand.sql` | socialapi 品牌表 | 只建表 |
| `058-...` / `059-...` | 套餐菜单/预置角色补齐 | 只补数据 |
| `062-...` | 关闭注册、调试短信、需求产品选项 | 配置 + 建表 |
| `063-oauth2-client-hardening.sql` | OAuth2 客户端加固 | 删除演示客户端、轮换密钥 |
| `064-message-dedupe-unique.sql` | 消息去重 + 唯一索引 | **删除重复消息**（保留优先未删除、其次最早） |
| `065-crm-contact-digits.sql` | 客户号码纯数字生成列 + 索引 | 只加列加索引 |
| `066-perf-hot-indexes.sql` | 看板/群发/会话列表等热点索引（存储过程存在性判断） | 只加索引 |
| `067-customer-list-pref.sql` | 客户列表个人列设置表 + 跟进小记索引 | 只建表/加索引 |
| `067-extend-oauth2-access-token-validity.sql` | 默认 OAuth2 客户端 accessToken 有效期 30 分钟 → 24 小时 | 只改配置（<86400 才更新）；注意 Redis `oauth_client` 缓存 1 小时，install.sh 迁移后会主动清缓存 |
| `068-crm-customer-dedup-permission.sql` | 新增 `crm:customer:dedup`（客户去重清理）菜单权限，默认授予套餐、管理员与 3 套预设角色 | 只补菜单与角色权限；install.sh 迁移后会主动清权限 Redis 缓存 |
| `069-clean-phone-prefix.sql` | 批量清洗历史客户/线索/联系人号码中 `p:` / `tel:` 等导出前缀（如 `p:+526561865788` → `+526561865788`） | 只清洗匹配前缀的号码字段（幂等） |
| `070-crm-customer-stage-update.sql` | 客户阶段字典新增「明确需求」（`value=7`）并调整排序，「谈判/商务谈判」（`value=4`）改名「升单跟进」 | 只更新字典表，不动老客户历史 stage 值（幂等） |
| `071-crm-smart-outreach.sql` | 智能跟进与 7 轮客户触达表（`channel_outreach_node` / `channel_outreach_plan` / `channel_outreach_task`） | 只建表（幂等） |
