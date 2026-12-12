# 数据库升级脚本（migrations）约定

1. **按文件名排序执行**，执行过的文件名记录在 `cgch_migration` 表里，每个文件只执行一次。
2. **已经上线执行过的文件不要改名/改编号**：记录是按文件名匹配的，改名会让它在新环境重跑、在老环境再跑一次。
3. 允许出现重复前缀（例如 `062-close-register-and-debug-sms.sql` 与 `062-demand-product-options.sql`、`063-fix-ops-wa-account-query.sql` 与 `063-oauth2-client-hardening.sql`），
   因为它们在同一天上线、排序只取决于前缀后的文件名；新脚本请继续用递增编号（如 `066-...`）。
4. **所有脚本必须可重复执行（幂等）**：新装库会真实执行部分"数据修复类"脚本（见 CI 的新装基线逻辑），
   因此 `CREATE TABLE` 用 `IF NOT EXISTS`、加列/加索引用 `information_schema` 判断后再执行。
5. 数据修复脚本会在**全新安装**时也被执行（CI 新装基线只预标记纯 DDL 脚本），所以不要在里面写死环境相关的数据。
6. 涉及删除数据（如 `064-message-dedupe-unique.sql` 删除重复消息）的脚本，必须在文件头注释说明影响范围与回滚方式。

## 当前关键数据修复脚本

| 文件 | 作用 | 影响 |
|---|---|---|
| `050-socialapi-brand.sql` | socialapi 品牌表 | 只建表 |
| `058-...` / `059-...` | 套餐菜单/预置角色补齐 | 只补数据 |
| `062-...` | 关闭注册、调试短信、需求产品选项 | 配置 + 建表 |
| `063-oauth2-client-hardening.sql` | OAuth2 客户端加固 | 删除演示客户端、轮换密钥 |
| `064-message-dedupe-unique.sql` | 消息去重 + 唯一索引 | **删除重复消息**（保留优先未删除、其次最早） |
| `065-crm-contact-digits.sql` | 客户号码纯数字生成列 + 索引 | 只加列加索引 |
