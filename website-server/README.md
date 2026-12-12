# FitnessAnalyzer Website BFF

官网 BFF + 静态站点（3.5-R A3）：营销页、下载、安装指南、更新记录、隐私、反馈、账号中心，
以及 3.5-B Lite 同步代理。本地开发默认只监听 127.0.0.1；生产模式由 `deploy/production` 的
compose/nginx 终止公网 TLS。

## 提供什么

- `/`、`/download`、`/guide`、`/changelog`、`/privacy`、`/feedback`、`/feedback/thanks`、`/en`、`/account` 静态页面。
- `/app/*`：与桌面端 `/mobile/` 共享同一份 PWA 静态文件；BFF 在响应时把 PWA 的 `/mobile/` 绝对引用改写为 `/app/`，并设置 `Service-Worker-Allowed: /app/`。
- `/api/releases` + `/download/latest` + `/download/:id`：只暴露发行目录中**真实存在且 SHA-256 复算一致**的制品；文件缺失、大小或哈希不一致时明确降级，不生成假链接。支持 HEAD / Range / ETag / 304。
- `/api/feedback` 与 `/feedback` 表单回退：类型/长度校验、同源校验、按客户端限流；记录写入 JSONL（仅存 IP 哈希），可选 SMTP 通知。
- `/api/sync/workspaces` 与 `/api/sync/workspaces/{id}/changes|push|ack|state`：在服务端会话上下文代理 Cloud Server，`X-Device-Key` 固定取会话内的服务端设备标识。
- 账号能力（3.4-C 延续）：OIDC Authorization Code + PKCE（confidential web client），token 只存在本进程内存，浏览器只拿到 HttpOnly + SameSite=Lax 会话 Cookie。

无 npm 依赖；Node.js 24+ 内置模块（node:http/https/fetch/crypto/fs）。

## 路由

| 路由 | 作用 |
| --- | --- |
| GET / | 官网首页（website/FA-website.html） |
| GET /download · /guide · /changelog · /privacy · /feedback · /feedback/thanks · /en | 官网页面 |
| GET /account | 账号中心 |
| GET /api/releases | 发行目录清单（public, max-age=30） |
| GET/HEAD /download/latest | 最新可用制品（真实文件流） |
| GET/HEAD /download/:id | 指定制品（存在性/大小/SHA-256 校验后） |
| POST /api/feedback | JSON 反馈（201） |
| POST /feedback | 表单回退（303 → /feedback/thanks） |
| GET /app/* | PWA 静态托管（SPA 回退、SW scope=/app/） |
| GET /api/sync/workspaces | 同步工作区列表（需登录） |
| GET /api/sync/workspaces/:id/changes | 拉取变更（afterSeq/limit） |
| POST /api/sync/workspaces/:id/push | 推送密文变更（≤ 1 MiB + 16 KiB） |
| POST /api/sync/workspaces/:id/ack | 确认收据 |
| GET /api/sync/workspaces/:id/state | 同步状态 |
| GET /login · /register · /auth/callback · /logout | OIDC 登录 / 注册 / 回调 / 退出 |
| GET/PATCH /api/me | Cloud Server 账号资料 |
| GET/POST /api/workspaces · DELETE /api/workspaces/:id/binding | 工作区绑定 |
| GET/POST /api/devices · DELETE /api/devices/:workspaceId/:deviceId | 设备管理 |
| GET /healthz · /health · /ready | 健康检查（/healthz 含配置与就绪明细；/ready 503 表示未就绪） |

### Cloud Server 映射

| BFF | Cloud Server |
| --- | --- |
| GET/PATCH /api/me | GET/PATCH /v1/accounts/me |
| GET/POST /api/workspaces | GET/POST /v1/workspaces |
| DELETE /api/workspaces/:id/binding | DELETE /v1/workspaces/:id/binding |
| GET /api/devices?workspaceId= | GET /v1/workspaces/:id/devices |
| POST /api/devices | POST /v1/workspaces/:id/devices |
| DELETE /api/devices/:workspaceId/:deviceId | DELETE /v1/workspaces/:workspaceId/devices/:deviceId |
| /api/sync/workspaces | GET /v1/workspaces |
| /api/sync/workspaces/:id/(changes|push|ack|state) | GET/POST /v1/workspaces/:id/(changes|push|ack|state) |

同步路由只接受冻结的五种子路由，其余路径 404；未登录先 401，再解析路由。

## 配置（环境变量，生产由 compose 注入）

| 变量 | 默认 / 说明 |
| --- | --- |
| FA_WEB_PORT / FA_WEB_BIND | 8090 / 127.0.0.1（生产 0.0.0.0，仅容器网络可达） |
| FA_WEB_OIDC_ISSUER / CLIENT_ID / CLIENT_SECRET(_FILE) | Keycloak realm 与 confidential web client |
| FA_WEB_REDIRECT_URI / POST_LOGOUT_REDIRECT_URI | 生产必须是 https 且同源 |
| FA_WEB_CLOUD_API_BASE | 默认 http://127.0.0.1:8081；生产 https://cloud:8081 |
| FA_WEB_DATA_DIR | 反馈 JSONL 目录；生产挂载持久卷 `/data` |
| FITNESSANALYZER_RELEASES_DIR | 发行目录；默认 `<repo>/dist/release-3.5-beta` |
| FITNESSANALYZER_RELEASES_MANIFEST | 默认 `<发行目录>/releases.json`（权威清单；否则合并 website/releases.json 元数据） |
| FITNESSANALYZER_MOBILE_DIR | 默认 `<repo>/src/resources/mobile`；生产镜像内 `/app/src/resources/mobile` |
| FA_WEB_FEEDBACK_ENABLED / PER_HOUR / MAX_BYTES | 默认 1 / 5 / 16 KiB |
| FA_WEB_SMTP_HOST/PORT/USER/PASSWORD(_FILE)/FROM/TO/STARTTLS | 反馈邮件通知；未配置时只落盘并在响应中标 `disabled` |
| FA_WEB_TRUST_PROXY | 生产为 1，信任边缘单跳 X-Forwarded-For/Proto（否则限流会把所有用户算成同一个代理 IP） |
| FA_WEB_COOKIE_SECURE / TLS_CERT_FILE / TLS_KEY_FILE | 生产必须开启并挂载证书 |

生产模式（`FA_WEB_MODE=production`）强制：https 账号端点、Secure Cookie、client secret ≥32 字符、TLS 证书文件存在。

## 安全要点

- 发行制品以文件系统实际内容为准：大小 + SHA-256 复算 + 下载前 stat/mtime 二次校验；不一致返回 409 并阻断下载。
- 下载响应带 `Content-Disposition: attachment`、`X-Content-Type-Options: nosniff`、ETag、Range；文件名做 ASCII 回退 + UTF-8 编码。
- `/app/` 路径做解码、NUL/反斜杠/`..` 与根目录逃逸检查；SPA 回退只对无扩展名路径生效。
- 反馈：同源校验、隐藏蜜罐字段、长度上限、按 IP 哈希滑动窗口限流、日志不回显正文；IP 只以启动时随机盐的 SHA-256 前缀落盘。
- 同步：登录态与工作区成员校验在代理前完成；`X-Device-Key` 只接受当前会话的服务端设备标识回显，不能切换设备；上游 5xx → 502、429 → 429 + Retry-After。
- 账号：state 绑定 HttpOnly Cookie，nonce/iss/aud/azp/exp 全量校验；日志只出现事件名、状态码与脱敏邮箱。

## 本地运行 / 测试

    # 账号联调（Keycloak/MailHog/Cloud/PG 已由本地环境提供）
    powershell -NoProfile -ExecutionPolicy Bypass -File scripts/dev/Configure-WebClient.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File website-server/run.ps1

    # 单元测试（Node 内置 test runner）
    cd website-server
    node --test

    # 真实账号 E2E（注册→邮件验证→登录→资料→工作区→设备→退出→重登）
    powershell -NoProfile -ExecutionPolicy Bypass -File website-server/e2e/Run-WebsiteAccountE2E.ps1

官网运行时冒烟（隔离端口、真实 3.5-A 制品、降级态、反馈限流、同步 401）见
`docs/evidence/3.5-r/a3/runtime-smoke.log`；部署预演见 `docs/3.5-R_A3_部署预演证据.md`。

## 已知限制

- 会话只存本进程内存：重启即全员下线，不能水平扩容；生产化需要共享会话存储（如 Redis）。
- 反馈落盘为单机 JSONL，多副本需要集中日志/对象存储；SMTP 失败只记录状态，不重试。
- 发行目录每次缓存 15 秒；大文件在缓存过期后会重新计算 SHA-256，生产建议由发布流水线预生成清单并控制目录规模。
- PWA 的云配对/离线同步仍在 3.5-B 受控 Beta；本 BFF 只负责静态托管与既有账号/同步接口，不改变 App 端协议。
- 3.5-B Lite 同步上游契约以 `docs/3.5-B_Lite_同步契约.md` 为准；BFF 不做业务合并，只做鉴权、归属校验与错误映射。
