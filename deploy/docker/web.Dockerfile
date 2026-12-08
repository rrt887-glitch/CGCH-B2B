# 前端 + HTTPS 入口：Caddy 托管前端静态文件，把 /admin-api 转给后端，并自动申请与续期 HTTPS 证书
FROM caddy:2.8-alpine
COPY dist/ /srv/
COPY Caddyfile /etc/caddy/Caddyfile
# 可选的自定义 Caddy 片段（接入 Cloudflare 源站证书时通过挂载覆盖），默认空文件保证 import 不报错
RUN touch /etc/caddy/site-extra.caddy
