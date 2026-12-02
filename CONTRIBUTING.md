# 参与贡献

感谢你愿意改进本项目。提交代码前请先读一遍下面的约定。

## 开发环境

需要 JDK 17、Maven 3.9、Node 22、pnpm 11、Docker。本地启动步骤见 [README.md](README.md)。

## 提交前检查

1. 后端能编译：`cd backend && mvn -DskipTests clean install`
2. 前端类型检查与打包：`cd frontend && pnpm install && pnpm build:antd`
3. 改动的数据库结构要写成 `backend/sql/mysql/cgch/migrations/` 下的新文件，**不要改已经发过的迁移脚本**
4. 迁移脚本必须可重复执行（`CREATE TABLE IF NOT EXISTS`、`ALTER` 前先判断是否存在）

## 代码风格

- 后端遵循 yudao 既有分层：`controller` / `service` / `dal`，异常用 `ServiceExceptionUtil`
- 多租户表必须带 `tenant_id`，跨租户查询用 `TenantUtils` 显式包裹
- 前端用 TypeScript，不要提交 `any` 兜底（确实需要时写注释说明）
- 不要提交任何密钥、令牌、`.env` 文件或客户数据

## Pull Request

- 一个 PR 只做一件事，说明「改了什么、为什么、怎么验证」
- 涉及数据库变更的 PR 请附上迁移脚本和回滚方式
- 涉及渠道对接的 PR 请说明用的是官方 API 还是第三方托管

## 许可证

贡献的代码默认以本项目的 AGPL-3.0 许可证发布。
