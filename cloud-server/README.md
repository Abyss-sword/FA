# FitnessAnalyzer cloud-server（3.4-B MVP + 3.5-A 加密云备份）

> 版本：v0.2.0 · 日期：2026-12-07 · 基线：c212ec0（3.4-Q）之上新增 3.5-A
> 状态：**已实现可编译、可运行的本地开发 MVP**，并新增 **3.5-A 端到端加密云备份**（本地文件对象存储）。
> 仅监听本机/本地环境，未部署公网、未接入生产对象存储/支付；云备份仅保存客户端加密后的密文。
> 本目录是**独立 Maven 项目**：根 `pom.xml` 不引用它，桌面端也不依赖它；构建命令始终带 `-f cloud-server/pom.xml`。

---

## 1. 本目录现在包含什么

| 文件/目录 | 内容 |
|---|---|
| `pom.xml` | 独立 Spring Boot 3.4.5 / Java 22 项目 |
| `src/main/java/...` | Web 层、安全配置、JWT 校验、账号/工作区/设备/权益/审计/云备份服务与 JDBC 仓储 |
| `src/main/resources/db/migration/V1__init.sql` | Flyway 迁移：`fa_account`、`fa_identity_link`、`fa_workspace`、`fa_workspace_membership`、`fa_device`、`fa_entitlement`、`fa_audit_event` |
| `src/main/resources/db/migration/V2__device_sessions.sql` … `V4__account_lifecycle.sql` | 设备会话、会话安全、账号注销生命周期 |
| `src/main/resources/db/migration/V5__cloud_backup.sql` | **3.5-A 云备份**：manifest/upload/object/key envelope/quota/retention/deletion task |
| `src/main/java/com/fitnessanalyzer/cloud/backup/` | `BackupObjectStore` 抽象、`LocalFileBackupObjectStore`、清单校验与备份配置 |
| `src/test/java/...` | 无外部依赖的 JWT/备份单测 + MVC 切片测试 + 真实 PostgreSQL 备份流测试；`FA_CLOUD_IT=1` 时才跑的真实 Keycloak/PostgreSQL 集成测试 |
| `run.ps1` / `stop.ps1` | 本地构建、启动、健康检查、停止（读取 `.local-cloud` 环境或默认值） |
| `openapi.yaml` / `schema.sql` / `deployment.md` | 长期契约与部署设计；`openapi.yaml` 已追加 3.5-A Backup/BackupKeys/BackupSettings 路径与 schema；`schema.sql` 末尾追加 V5 表 |
| `docs/3.5-A_备份API契约.md` | 3.5-A 备份 API 摘要（细节以 `openapi.yaml` 为准） |
| `evidence/` | 本机真实构建、测试、集成运行证据（不提交令牌/密钥） |

范围：3.4-B 账号/工作区/设备/权益/审计 + 3.5-A 加密云备份（上传、历史、下载、删除、配额、保留策略、恢复密钥信封、异步清理）。仍然**不做**：健康数据上传、同步协议、支付、公网 IdP、TLS/域名/容器编排、服务端解密或查看备份内容。

---

## 2. 已实现能力

| 能力 | 实现 |
|---|---|
| OIDC JWT 资源服务器 | 严格校验签名（JWKS）、`iss`、`exp/nbf`（60s 时钟偏移）、`aud` 必须包含 `fitnessanalyzer-cloud-api`、`sub` 非空 |
| FA 账号 | 首次认证 JIT 创建、`(issuer, subject)` 唯一映射、服务端生成 UUID、`GET/PATCH /v1/accounts/me` |
| 工作区绑定 | `clientWorkspaceId` 全局唯一；注册时显式绑定到 JWT 账号并写 OWNER membership；同 owner 幂等；他人占用 409；owner 解绑软删除（不动本地数据，同时入队云备份删除任务） |
| 成员/归属校验 | 所有 `/v1/workspaces/{id}/**` 先查工作区，再要求 ACTIVE membership；非成员 403，不存在/已解绑 404 |
| 设备 | 工作区级登记/列表/撤销；撤销只停止云端访问，不删除业务数据 |
| 权益 | 每个工作区默认 `local_core/local_agent=ACTIVE`、`cloud_sync/cloud_backup=NOT_CONNECTED`；云备份要求 `cloud_backup=ACTIVE` |
| 云备份（3.5-A） | 传输分块上传（24h TTL、幂等/断点续传语义）、提交（哈希+总字节校验、配额 CAS、保留策略）、历史/详情、单块与完整容器流式下载、异步删除、过期/孤立对象清理 |
| 恢复密钥信封 | 客户端加密的 RECOVERY 信封（PBKDF2-HMAC-SHA256 + AES-256-GCM 参数与 base64 密文）；服务端无法解密；同 keyVersion 可多信封；撤销有 `envelope_in_use` 保护 |
| 审计 | 写操作成功/被拒都记录；detail 白名单脱敏（不写令牌、密码、邮箱、原始请求体、密文、密钥）；`GET /v1/accounts/me/audit?limit&offset` |
| 错误 | 统一 `{code,message,requestId}`，响应头 `X-Request-Id`；401/403/404/409/400/410/5xx 稳定 code |
| 健康 | 匿名 `GET /health`，只返回 status/time |

---

## 3. API 摘要

Base URL：`http://127.0.0.1:8081`；除 `/health` 外都要求 `Authorization: Bearer <access token>`；工作区级请求还要求 `X-Device-Key` 对应的 ACTIVE 设备会话。

| Method | Path | 说明 |
|---|---|---|
| GET | `/health` | 匿名健康检查 |
| GET | `/v1/accounts/me` | 当前 FA 账号 |
| PATCH | `/v1/accounts/me` | 更新 `displayName/locale/timezone`（服务端校验长度；身份字段忽略） |
| GET | `/v1/workspaces` | 我加入的工作区 |
| POST | `/v1/workspaces` | 注册/幂等注册 `{clientWorkspaceId, displayName, schemaVersion}`（创建 201，重复 200，他人占用 409） |
| GET | `/v1/workspaces/{id}` | 工作区详情（成员） |
| DELETE | `/v1/workspaces/{id}/binding` | owner 解绑/软删除（204）；入队备份删除并撤销密钥信封 |
| GET/POST | `/v1/workspaces/{id}/devices` | 设备列表/登记（成员/201） |
| DELETE | `/v1/workspaces/{id}/devices/{deviceId}` | 撤销设备（204） |
| GET | `/v1/workspaces/{id}/entitlements` | 生效权益 |
| POST | `/v1/workspaces/{id}/backups/uploads` | 创建/幂等返回上传会话（201/200；需要 OWNER + cloud_backup ACTIVE） |
| PUT | `/v1/workspaces/{id}/backups/uploads/{uploadId}/chunks/{index}` | 上传密文传输分块（`application/octet-stream` + `X-Chunk-SHA256`） |
| GET/DELETE | `/v1/workspaces/{id}/backups/uploads/{uploadId}` | 查询进度 / 取消上传（204） |
| POST | `/v1/workspaces/{id}/backups/uploads/{uploadId}/commit` | 校验哈希/总字节并提交 |
| GET | `/v1/workspaces/{id}/backups?limit&cursor` | 已提交备份历史（created_at DESC keyset 分页） |
| GET/DELETE | `/v1/workspaces/{id}/backups/{backupId}` | 详情 / 异步删除（204） |
| GET | `/v1/workspaces/{id}/backups/{backupId}/chunks/{index}` | 下载单个密文分块 |
| GET | `/v1/workspaces/{id}/backups/{backupId}/download` | 流式下载完整 FABK-1 容器 |
| GET | `/v1/workspaces/{id}/backup-quota` | 配额/剩余/备份数/策略摘要 |
| GET/PUT | `/v1/workspaces/{id}/backups/policy` | 读取/更新保留策略（OWNER） |
| GET/POST | `/v1/workspaces/{id}/backup-keys` | 恢复密钥信封列表 / 创建（201） |
| DELETE | `/v1/workspaces/{id}/backup-keys/{envelopeId}?force=` | 撤销信封（204；必要时 409 envelope_in_use） |
| GET | `/v1/accounts/me/audit?limit=20&offset=0` | 当前账号审计（limit 1–100） |

3.5-A 备份端点的字段、错误码、示例与二进制下载头见 `openapi.yaml` 的 Backup/BackupKeys/BackupSettings 部分，以及 `docs/3.5-A_备份API契约.md`。

---

## 4. 配置（全部环境变量）

| 变量 | 默认值（仅本地开发） | 说明 |
|---|---|---|
| `FA_CLOUD_PORT` | `8081` | HTTP 端口 |
| `FA_CLOUD_DB_URL` | `jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer` | PostgreSQL JDBC URL |
| `FA_CLOUD_DB_USER` | `fa` | 数据库用户 |
| `FA_CLOUD_DB_PASSWORD` | `fa_dev_password` | 数据库密码（本地开发值，禁止用于生产） |
| `FA_OIDC_ISSUER_URI` | `http://127.0.0.1:8180/realms/fitnessanalyzer` | 受信 issuer；必须与 token `iss` 完全一致 |
| `FA_OIDC_AUDIENCE` | `fitnessanalyzer-cloud-api` | access token 必须包含的 audience |
| `FA_OIDC_JWK_SET_URI` | 空（= issuer + `/protocol/openid-connect/certs`） | 可选 JWKS 覆盖 |
| `FA_BACKUP_STORAGE_DIR` | `./storage/backups` | 密文分块本地存储根目录（启动时创建；已加入 .gitignore） |
| `FA_BACKUP_UPLOAD_TTL_HOURS` | `24` | 上传会话 TTL（1..720） |
| `FA_BACKUP_DEFAULT_QUOTA_BYTES` | `10737418240`（10 GiB） | 首次访问配额时写入的默认值 |
| `FA_BACKUP_CLEANUP_INTERVAL_MS` | `60000` | 清理任务调度间隔 |
| `FA_BACKUP_CLEANUP_INITIAL_DELAY_MS` | `30000` | 应用启动后首次清理延迟 |
| `FA_BACKUP_ORPHAN_MAX_AGE_HOURS` | `24` | 孤立对象最小年龄 |
| `FA_BACKUP_DELETION_MAX_ATTEMPTS` | `10` | 删除任务最大尝试次数 |
| `FA_BACKUP_CLEANUP_ENABLED` | `true` | 是否启用定时清理（测试中可关闭） |
| `FA_DEVICE_SESSION_TTL_SECONDS` | `604800` | 设备会话空闲 TTL |
| `FA_DEVICE_ADMIN_*` | 见 `local.env.example.ps1` | Keycloak Admin API（设备撤销需要） |

默认值来自本地 `.local-cloud` 环境契约；生产部署必须由密钥管理注入，禁止使用默认密码。

---

## 5. 构建、运行、停止

前提：JDK 22、Maven 3.9+、本地 PostgreSQL（见根目录 `scripts/dev/` 与 `.local-cloud/STATE.md`）。

~~~powershell
# 1) 只构建（不会运行根项目 mvn）
mvn -f cloud-server/pom.xml -DskipTests package

# 2) 启动（读取 .local-cloud/cloud-server.env、.local-cloud/env.json 或默认值；
#    构建 jar 后后台启动，等待 /health 通过）
cd cloud-server
powershell -NoProfile -ExecutionPolicy Bypass -File .\run.ps1
# 若系统执行策略允许，也可直接 .\run.ps1

# 3) 停止
.\stop.ps1
~~~

也可以直接前台运行 JAR：

~~~powershell
java -jar cloud-server/target/fitnessanalyzer-cloud-server.jar
~~~

启动日志：`cloud-server/logs/cloud-server.log` / `cloud-server/logs/cloud-server.err.log`；PID：`cloud-server/logs/cloud-server.pid`。
备份对象默认落在 `cloud-server/storage/backups/<workspaceUuid>/<backupUuid>/chunk-XXXXXX.bin`（已 gitignore；生产请配置独立卷）。

本地基础设施（Keycloak/MailHog/PostgreSQL）由 3.4-B 的 env-infra 任务提供，启动脚本在仓库根 `scripts/dev/Start-LocalCloud.ps1`（见 `.local-cloud/STATE.md`）。本服务只读这些地址，不修改真实 `%APPDATA%`。

---

## 6. 测试

### 6.1 不需要外部服务的测试

~~~powershell
mvn -f cloud-server/pom.xml test
~~~

覆盖：

- `JwtValidationTest`：有效 token、缺失/错误 audience、错误 issuer、过期、nbf 未来、错误签名、缺失 subject；
- `SecuritySliceTest`：真实 SecurityFilterChain + 真实 JWT validator（本地生成 RSA key），无 token/坏 token 401、鉴权后 403 统一体、请求体里的 `accountId/ownerAccountId/role/workspaceId` 被忽略、参数校验 400、`/health` 匿名；
- `BackupObjectStoreTest`：对象 key 格式/路径越界拒绝、原子写入、超大分块拒绝、孤儿扫描与空目录清理；
- `BackupManifestValidatorTest`：FABK-1 传输分块语义（`chunkCount=ceil(ciphertextBytes/chunkSize)`）、scope 白名单、范围、SHA-256 规范化、64KB 清单上限；
- `BackupControllerSliceTest`：17 个 MVC 契约用例（201/200/204、JSON 字段、原始分块 PUT、单块/完整容器下载头、请求体上限、403/404/409 错误码）；
- `BackupFlowDatabaseTest`：真实 PostgreSQL 上的 12 个端到端服务测试（上传/分块/幂等/冲突/提交/下载/删除/配额 CAS/保留策略/权益与 OWNER 门禁/跨工作区 404/envelope_in_use/取消与过期/历史分页/孤立对象/注销联动/提交总字节与拼接哈希校验）；数据库不可用时整类自动跳过。

### 6.2 真实 Keycloak + PostgreSQL 集成测试（可选，环境就绪后）

前置（本地契约）：Keycloak `http://127.0.0.1:8180/realms/fitnessanalyzer` 已启动，`fitnessanalyzer-desktop` 允许 password grant 且 access token 的 `aud` 含 `fitnessanalyzer-cloud-api`，两个已验证用户 A/B，PostgreSQL `55432/fitnessanalyzer` 可连，设备撤销还需 Keycloak Admin 凭据（`local.env.ps1`）。测试默认跳过，避免普通构建依赖外部环境。

~~~powershell
$env:FA_CLOUD_IT = "1"
. .\local.env.ps1   # 或直接设置 FA_DEVICE_ADMIN_CLIENT_SECRET / BASE_URL
$env:FA_TEST_USER_A = "fa.test.a@fitnessanalyzer.example"
$env:FA_TEST_PASSWORD_A = "FaTestA!2345"
$env:FA_TEST_USER_B = "fa.test.b@fitnessanalyzer.example"
$env:FA_TEST_PASSWORD_B = "FaTestB!2345"
mvn -f cloud-server/pom.xml test
~~~

集成用例覆盖：Flyway 迁移幂等；两个真实账号 JIT 创建且 FA account id 不同；A 注册/幂等/设备/权益/审计；B 对 A 的工作区/设备/权益读写 403、抢占 `clientWorkspaceId` 409；请求体注入身份字段无效；解绑后 404、同 owner 重新注册恢复；被拒操作出现在审计。
3.5-A 新增 `CloudBackupApiIntegrationTest`：真实用户 A 登录 + 注册工作区/设备 + 运营授权前 403 entitlement_required + 3 个随机传输分块上传/幂等/错误 SHA 409 + commit + 历史/详情 + 单块与完整容器下载字节一致 + 删除 + 配额回退；A 两个工作区之间 404；B 访问 A 403；撤销设备后旧设备 key 403 device_not_active。

### 6.3 实际运行证据（2026-12-07）

- 单元/切片/真实 PostgreSQL（无 Keycloak）：`mvn -f cloud-server/pom.xml test` →
  **119 tests, 0 failures, 0 errors, 12 skipped**（执行 107、跳过 12）（集成默认跳过；含真实 PostgreSQL 备份流 12 项）。
- 真实集成：`FA_CLOUD_IT=1 mvn -f cloud-server/pom.xml test`（本地 Keycloak 26.8.2 + PostgreSQL 16.8）→
  **119 tests, 0 failures, 0 errors, 0 skipped**（含两账号越权/绑定/设备/权益/审计 + 3.5-A 备份全链路）。
- 证据：`cloud-server/evidence/backup-unit-slice-tests.txt`、`backup-db-tests.txt`、
  `backup-real-keycloak-it.txt`、`backup-flyway-v5.txt`、`backup-full-suite-default.txt`、
  `backup-full-suite.txt`（完整 Maven 日志；令牌/密钥不入库）。完整结论见
  `docs/3.5-A_备份API契约.md`。

---

## 7. 安全模型（实现要点）

1. **身份只来自 JWT**：`(iss, sub)` → `fa_identity_link` → FA account；FA account id 由服务端生成。请求体/查询参数中的 `accountId`、`role`、`workspaceId` 不参与身份判定（有切片测试）。
2. **工作区是资源不是授权**：路径里的 workspaceId 只用于定位资源；服务层必须存在 ACTIVE membership。非成员 403；不存在/已解绑 404。
3. **写操作审计**：成功写与失败越权都写 `fa_audit_event`；detail 只接受白名单键并脱敏，不记录令牌、邮箱、原始请求体、密文、密钥或清单内容。
4. **解绑只影响云绑定**：`DELETE /binding` 软删工作区、撤销 membership/设备，不接触本地数据目录；审计保留。
5. **JWT 严格校验**：issuer 精确匹配 + 签名 + exp/nbf + audience + subject；audience 校验是自定义 validator（Spring 默认不校验 aud）。
6. **本地/生产边界**：服务默认只绑定本地地址与本地数据库；没有 TLS、限流、配额运营后台、E2E 加密客户端实现（桌面端另有实现）、同步协议，**不得**对公网开放。password grant 仅用于本地集成测试，生产应使用 Authorization Code + PKCE。
7. **云备份零知识**：服务端只保存客户端加密的密文分块、服务端重建的公开清单（无客户端任意内容）与客户端加密恢复密钥信封；不保存明文、恢复口令或数据密钥，也不解析容器内部结构。所有备份资源按 workspace + 资源 id 双重限定；配额 CAS 防并发超额；审计不记录密文/哈希/清单。

---

## 8. 与设计文档的关系

- 产品/架构/长期契约：`../docs/3.4_用户账号与云服务产品技术设计规范.md`、`openapi.yaml`、`schema.sql`、`deployment.md`；
- 本 MVP 的精确契约、部署步骤、curl 与实测证据：`../docs/3.4-B_CloudServer部署与API.md`；
- 3.5-A 备份契约摘要：`cloud-server/docs/3.5-A_备份API契约.md`；
- 3.4-B 的 Gap/准入门槛：`../docs/3.4-A_下一阶段Gap分析.md`。

本 MVP 只关闭“服务端最小骨架（账号/工作区/设备/权益/审计）+ 3.5-A 加密云备份基础”的本地开发验证，不代表生产准入门槛（TLS、HA、对象存储、限流、运营后台、计费、审计导出等）已满足。

---

## 9. 3.5-A 加密云备份（本目录新增）

### 9.1 安全边界与传输分块语义

- 桌面端在本地完成 FABK-1 容器封装与加密；服务端**不接触**明文、数据密钥或恢复口令。
- **chunkSize**：传输分块大小（客户端固定 1,048,576；服务端校验 65,536..4,194,304）。
- **chunkCount**：传输分块数量 = `ceil(ciphertextBytes / chunkSize)`（1..4096）。创建上传时服务端校验该等式。
- **plaintextBytes**：容器内归档明文字节数（客户端报告）；服务端只做 0..80 GiB 范围校验，不验证内部结构。
- **ciphertextBytes**：整个 FABK-1 容器字节数（含 magic/version/header 与各加密块）。提交时服务端校验所有分块字节数之和 == ciphertextBytes。
- 每个 PUT chunk：1..chunkSize 字节；允许最后一块更小（服务端以“总字节一致 + chunkCount 一致”为准，不要求除最后一块外恰好等长）。
- **contentSha256**：整个容器 SHA-256；提交时服务端按顺序拼接分块重新计算并校验 == 请求 contentSha256 == manifest.contentSha256。
- 授权链：`WorkspaceService.requireOwner`（唯一工作区授权入口）→ `cloud_backup` 权益 ACTIVE → `DeviceSessionInterceptor` 的 `X-Device-Key` 设备会话。路径 workspaceId 只是资源标识，绝不当授权凭据。
- 跨工作区资源（例如用自己另一个工作区路径访问别的 backup）返回 404；非成员 403。
- 审计事件：`backup.upload.create` / `backup.chunk.upload` / `backup.commit` / `backup.upload.cancel` / `backup.download` / `backup.delete` / `backup.key.create` / `backup.key.revoke` / `backup.policy.update` / `backup.cleanup`；detail 只含 id/大小/数量/原因与幂等标记。

### 9.2 数据表（V5）

| 表 | 用途 | 关键约束 |
|---|---|---|
| `fa_backup_manifest` | 备份元数据 + 服务端重建公开清单 | `(workspace_id, client_backup_id)` 唯一；state PENDING/COMMITTED/DELETING/DELETED/ABORTED；chunk_size 65536..4194304；chunk_count 0..4096；sha256 64hex；uuid FK |
| `fa_backup_upload` | 可恢复上传会话 | `backup_id` 唯一；state OPEN/COMMITTING/COMMITTED/ABORTED/EXPIRED；expected_chunks 1..4096；expires_at + revision |
| `fa_backup_object` | 已落盘密文分块 | `(backup_id, chunk_index)` 唯一；object_key 唯一；sha256 64hex；ciphertext_bytes>0 |
| `fa_workspace_key_envelope` | 客户端加密恢复信封 | RECOVERY / PBKDF2-HMAC-SHA256 / AES-256-GCM；iterations 100000..2000000；base64 长度上限 |
| `fa_storage_quota` | 工作区密文字节配额 | used_bytes>=0；quota_bytes>0；提交时 CAS |
| `fa_backup_retention_policy` | 保留策略 | max_versions 1..200；max_bytes>0（系统上限 100GiB）；keep_days 1..3650 |
| `fa_backup_deletion_task` | 异步删除 outbox | state PENDING/RUNNING/DONE/FAILED；reason 白名单；attempts；部分索引 PENDING |

所有表均以 `workspace_id` 为查询键；manifest 的 `device_id` 仅记录来源设备（设备删除时 SET NULL），不是授权依据。

### 9.3 状态机、配额与保留

- 上传：`OPEN → COMMITTED`（commit 成功）或 `→ ABORTED`（取消/账号或工作区注销）或 `→ EXPIRED`（24h TTL 清理）。
- manifest：`PENDING → COMMITTED → DELETING → DELETED`，或 `PENDING → ABORTED`。DELETING/DELETED 立即从历史/详情/下载不可见。
- 配额：提交时 `UPDATE fa_storage_quota SET used_bytes=used_bytes+:delta ... WHERE used_bytes+:delta<=quota_bytes`；rowcount=0 → 409 `quota_exceeded`。删除任务成功删除对象行后按实际释放字节回退。
- 保留：每次 commit 应用当前策略——新备份始终保留；超过 `max_versions`、`keep_days` 或总字节 `max_bytes` 的旧 COMMITTED 版本 → DELETING + 入队 `RETENTION` 删除任务。
- 清理任务：`@Scheduled` 处理过期上传、删除任务（`FOR UPDATE SKIP LOCKED` 分批；`next_retry_at` 作为 RUNNING 租约；失败退避重试 30s..1h，10 次后 FAILED）、以及 storage 中 >24h 且 DB 无 `fa_backup_object` 引用的孤儿文件/临时文件/空目录（只处理合法 UUID 目录）。
- 账号注销 `AccountLifecycleService.finishDeletion`：为该账号各工作区的非 DELETED 备份入队 `ACCOUNT_DELETE` 删除任务并撤销全部恢复信封；工作区解绑 `WorkspaceService.unbind`：入队 `WORKSPACE_DELETE` 并撤销信封。两者只写数据库，不阻塞主流程，实际删除由定时任务重试完成。

### 9.4 对象存储抽象

- 接口：`com.fitnessanalyzer.cloud.backup.BackupObjectStore`（`put/open/size/exists/delete/deleteByKey/existsByKey/listOlderThan/deleteEmptyDirectories`）。参数只用服务端解析出的 `workspaceId/backupId/chunkIndex`；`objectKey` 仅接受服务端入库的相对 key，任何越界/非 UUID 路径直接拒绝。
- 实现：`LocalFileBackupObjectStore`，布局 `<root>/<workspaceUuid>/<backupUuid>/chunk-XXXXXX.bin`；写临时 `.tmp-<uuid>` 后 ATOMIC_MOVE；启动创建根目录。
- S3 兼容说明：接口注释与本节预留；未来可实现同一 key 前缀的 S3/兼容对象存储，服务层与 REST 契约不变。当前**不引入 AWS SDK、不采购对象存储服务**。
- 配置：`fa.backup.storage-dir` / `FA_BACKUP_STORAGE_DIR`（默认 `./storage/backups`，已 gitignore）。

### 9.5 运维授权与排查 SQL（仅本地/运营后台执行）

服务端不提供运营授权 API；运营授权直接改数据库（模拟运营后台）：

~~~sql
-- 给指定工作区开通云备份权益（source 可按后台策略改为 SUBSCRIPTION/GRANT 等）
UPDATE fa_entitlement
SET status = 'ACTIVE', source = 'ADMIN', revision = revision + 1, updated_at = now()
WHERE workspace_id = '<workspace-uuid>' AND feature = 'cloud_backup';

-- 关闭云备份权益（不清除已有备份；历史仍可见，但新上传/下载均 403 entitlement_required）
UPDATE fa_entitlement
SET status = 'NOT_CONNECTED', revision = revision + 1, updated_at = now()
WHERE workspace_id = '<workspace-uuid>' AND feature = 'cloud_backup';

-- 查看配额 / 策略 / 未完成删除任务
SELECT * FROM fa_storage_quota WHERE workspace_id = '<workspace-uuid>';
SELECT * FROM fa_backup_retention_policy WHERE workspace_id = '<workspace-uuid>';
SELECT id, backup_id, reason, state, attempts, last_error, next_retry_at
FROM fa_backup_deletion_task
WHERE workspace_id = '<workspace-uuid>' AND state IN ('PENDING','RUNNING','FAILED')
ORDER BY created_at DESC;

-- 查看备份状态（不返回任何密文或密钥）
SELECT id, client_backup_id, state, chunk_count, plaintext_bytes, ciphertext_bytes,
       committed_at, deleted_at, retention_expires_at
FROM fa_backup_manifest WHERE workspace_id = '<workspace-uuid>' ORDER BY created_at DESC;
~~~

默认配额 10 GiB 在首次访问 `/backup-quota` 或创建上传时写入；默认保留策略 10 版本 / 1 GiB / 90 天；`maxBytes` 系统上限 100 GiB。无需修改 Keycloak realm。

### 9.6 已知限制

- 本地文件存储是单实例、无副本；生产需要替换为 S3 兼容实现/持久卷，并做备份与容量监控。
- 服务端不解析 FABK-1 内部结构；`plaintextBytes` 只做范围校验，真实性由客户端负责。
- 清理为应用内定时任务；多实例部署依赖 DB 的 `SKIP LOCKED` 与租约可安全并发，但尚无独立 worker/指标。
- 无运营后台/API、无计费、无限流/每账号配额、无备份恢复 UI、无 TLS/公网部署。
- 集成测试的设备撤销依赖本地 Keycloak Admin 配置；缺失时该用例会 503（设计上的 fail-closed）。
- 已应用 V5 的数据库不要修改 V5 文件（Flyway 校验和）；后续变更必须新增 V6+。