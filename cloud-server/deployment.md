# FitnessAnalyzer cloud-server 部署设计（设计交付物，未部署）

> 版本：v1.0 · 日期：2026-12-05 · 基线：`7fbbbb6`
> 状态：**仅为长期部署设计**。没有服务器、域名、TLS 证书、数据库、对象存储、OIDC 提供方或云账号；
> 本文档不构成部署执行记录，也不代表任何服务已上线。
> 说明（2026-12-05）：本目录的 **本地开发 MVP 已实现**（账号/工作区/设备/权益/审计 + Flyway）。
> MVP 的构建、运行、配置、API 与实测步骤见 `README.md` 与 `../docs/3.4-B_CloudServer部署与API.md`；
> 本文档继续作为生产部署的长期设计输入，生产架构/容量/密钥/TLS 等仍需按本文档评审与采购。
> 关联：`docs/3.4_用户账号与云服务产品技术设计规范.md`、`cloud-server/openapi.yaml`、`cloud-server/schema.sql`、`cloud-server/README.md`

---

## 1. 目标与边界

### 1.1 目标

为 3.4-B/3.4-C 的云服务提供一套可评审、可估算、可回滚的部署设计，覆盖：

- 容器与进程拓扑、环境分层；
- 环境变量与密钥管理；
- 数据库迁移、备份与恢复；
- TLS/反向代理/网络安全；
- 可观测性、限流、配额与成本护栏；
- 发布/回滚与运行手册；
- 容量与成本量级估算。

### 1.2 明确不做

- 不购买/开通任何云资源；不注册域名；不申请证书；不创建真实 IdP。
- 不提供可直接执行的生产 Terraform/Helm（只给结构、关键配置与验收点）。
- 不承诺 SLA、RPO/RTO 或价格；文中数值是设计目标/量级估算。
- 不把任何密钥、令牌、密码写入本文档或仓库。

### 1.3 技术栈假设（ADR 候选，未最终定稿）

| 组件 | 建议 | 说明 |
|---|---|---|
| 运行时 | Java 21 LTS | 与桌面端 Java 技能一致；JDK 22 用于桌面，服务端用 LTS |
| 框架 | Spring Boot 3.x（Web/Security/Actuator） | OIDC resource server、校验、监控生态成熟 |
| 迁移 | Flyway | 版本化、前向迁移；CI 可 dry-run |
| 数据库 | PostgreSQL 16（托管优先） | 事务/约束/JSONB；MVP 不需要额外消息队列 |
| 对象存储 | S3 兼容 | 预签名上传/下载；版本化+生命周期 |
| 反向代理 | 托管 LB/Ingress 或 Nginx/Traefik | TLS 终止、HSTS、请求体上限、基础限流 |
| 部署 | 容器 + 托管容器服务/K8s | 无状态 API 可横向扩展；MVP 单区域 |

***以上为设计假设；实现评审需以 ADR 确认，不在本阶段引入依赖。***

---

## 2. 环境与拓扑

### 2.1 环境分层

| 环境 | 用途 | 数据 | 域名/TLS | 生命周期 |
|---|---|---|---|---|
| dev | 本机/容器开发、契约联调 | 合成数据 | 无/自签 | 随开随关 |
| staging | 发布前验证、迁移演练、契约测试 | 合成/脱敏数据 | 内部域名 + 托管证书 | 可停机 |
| prod | 真实用户 | 真实数据（E2E 后） | 正式域名 + 托管证书 | 7×24（目标） |

**硬性要求**：

- 三套环境独立数据库、对象存储桶、密钥、IdP client、备份桶。
- 禁止 staging/dev 使用 prod 凭证或连接 prod 数据库/桶。
- 环境配置通过环境变量/密钥管理注入，不通过代码分支写死。
- 生产数据不得复制到 dev；staging 如需生产快照必须脱敏并审批。

### 2.2 逻辑拓扑

~~~text
                    DNS（api.example）
                          │
                    ┌─────▼─────┐
                    │ CDN / WAF │  可选；DDoS/规则/机器人防护
                    └─────┬─────┘
                          │
                    ┌─────▼────────────┐
                    │ 反向代理 / LB     │  TLS 终止、HSTS、请求体上限、基础限流
                    └─────┬────────────┘
                          │ 私有子网
          ┌───────────────┼────────────────┐
          │               │                │
   ┌──────▼──────┐ ┌──────▼──────┐ ┌───────▼───────┐
   │ API 实例 A   │ │ API 实例 B   │ │ worker 实例    │
   │ 无状态       │ │ 无状态       │ │ 定时/清理/重算  │
   └──────┬──────┘ └──────┬──────┘ └───────┬───────┘
          └───────────────┼────────────────┘
                          │
        ┌─────────────────┼──────────────────┐
        │                 │                  │
 ┌──────▼──────┐   ┌──────▼──────┐    ┌──────▼────────┐
 │ PostgreSQL  │   │ 对象存储     │    │ 密钥管理服务    │
 │ 主库(+副本) │   │ 私有桶/版本化│    │ KMS/Secrets    │
 └──────┬──────┘   └──────┬──────┘    └────────────────┘
        │                 │
 ┌──────▼──────┐   ┌──────▼──────┐
 │ 备份桶/PITR │   │ 备份/跨区副本│
 └─────────────┘   └─────────────┘
        │
 ┌──────▼──────────────────────────────────────────────┐
 │ 可观测性：日志 / 指标 / Trace / 告警 / 审计归档       │
 └──────────────────────────────────────────────────────┘
~~~

### 2.3 网络分区

| 区域 | 内容 | 访问 |
|---|---|---|
| 公网 | DNS/CDN/WAF/LB 443 | 互联网 |
| 应用私有子网 | API/worker | 仅 LB 与内部 |
| 数据私有子网 | PostgreSQL/对象存储端点 | 仅应用子网 |
| 管理通道 | 跳板/运维 VPN/CI OIDC | 最小权限、审计、MFA |

- 数据库不暴露公网；对象存储桶私有，仅预签名 URL 临时访问。
- 出站默认拒绝，仅允许 OIDC、对象存储、镜像仓库、可观测性端点。
- 生产与 staging 使用不同 VPC/项目/账号（至少不同网络与密钥）。

---

## 3. 镜像与容器

### 3.1 镜像构建（示意，未实现）

~~~dockerfile
# 仅示意；当前 cloud-server/ 不含 pom.xml/Dockerfile，实现时创建独立构建工程
# 真实实现需评审依赖、许可证与 SBOM
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ./mvnw -q -DskipTests package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 app
WORKDIR /app
COPY --from=build /src/target/cloud-server.jar /app/cloud-server.jar
USER app
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app/cloud-server.jar"]
~~~

要求：

- 多阶段构建；运行镜像最小化（JRE、非 root、只读根文件系统、无 shell/包管理器更佳）。
- 固定基础镜像 digest；构建产出 SBOM 与镜像签名（3.4-B 供应链 Gap）。
- 不在镜像内放配置文件/密钥；配置全部运行时注入。
- 镜像扫描（高危漏洞阻断）、依赖锁定、许可证审计。

### 3.2 进程与探针

| 进程 | 副本 | 探针 | 说明 |
|---|---|---|---|
| API | ≥2（生产） | `/health` 存活（公开契约）；`/readyz` 就绪（实现层内部端点，DB/对象存储/JWKS 缓存） | 无状态；滚动发布 |
| worker | 1 起步 | 进程级健康 + 任务心跳 | 用数据库 advisory lock 防重复任务 |
| migration job | 每次发布 1 次 | 退出码 | 发布前运行，失败阻止发布 |

K8s 关键配置（示意）：

~~~yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: cloud-api
spec:
  replicas: 2
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxUnavailable: 0
      maxSurge: 1
  template:
    spec:
      securityContext:
        runAsNonRoot: true
        seccompProfile:
          type: RuntimeDefault
      containers:
        - name: api
          image: registry.example/cloud-api@sha256:...
          ports:
            - containerPort: 8080
          readinessProbe:
            httpGet: { path: /readyz, port: 8080 } # 实现层内部端点
            periodSeconds: 5
            failureThreshold: 3
          livenessProbe:
            httpGet: { path: /health, port: 8080 }
            periodSeconds: 10
            failureThreshold: 6
          resources:
            requests: { cpu: 250m, memory: 512Mi }
            limits:   { cpu: "1",  memory: 1Gi }
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities: { drop: ["ALL"] }
~~~

### 3.3 本地开发 compose（示意，未运行）

~~~yaml
services:
  postgres:
    image: postgres:16
    environment:
      POSTGRES_DB: fa_cloud
      POSTGRES_USER: fa
      POSTGRES_PASSWORD: local-only-not-a-secret
    ports: ["5432:5432"]
    volumes: ["pgdata:/var/lib/postgresql/data"]
  minio:
    image: minio/minio
    command: server /data --console-address ":9001"
    environment:
      MINIO_ROOT_USER: local-only
      MINIO_ROOT_PASSWORD: local-only-not-a-secret
    ports: ["9000:9000", "9001:9001"]
    volumes: ["miniodata:/data"]
  keycloak:
    image: quay.io/keycloak/keycloak:26.0
    command: start-dev
    environment:
      KC_BOOTSTRAP_ADMIN_USERNAME: admin
      KC_BOOTSTRAP_ADMIN_PASSWORD: local-only-not-a-secret
    ports: ["8081:8080"]
  api:
    build: .
    depends_on: [postgres, minio, keycloak]
    environment:
      APP_ENV: dev
      DATABASE_URL: jdbc:postgresql://postgres:5432/fa_cloud?sslmode=disable
      S3_ENDPOINT: http://minio:9000
      OIDC_ISSUER: http://keycloak:8080/realms/fa
    ports: ["8080:8080"]
volumes:
  pgdata: {}
  miniodata: {}
~~~

说明：dev 允许明文/弱口令仅限本机；**禁止**把该 compose 用于 staging/prod；真实口令不得提交。

---

## 4. 环境变量

### 4.1 通用

| 变量 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `APP_ENV` | 是 | — | `dev/staging/prod`；影响日志/安全默认值 |
| `PUBLIC_BASE_URL` | 是 | — | 对外 URL（生成链接/预签名回调校验） |
| `HTTP_PORT` | 是 | `8080` | API 监听端口（仅内网） |
| `MANAGEMENT_PORT` | 否 | `8081` | 探针/指标（不对公网） |
| `LOG_LEVEL` | 否 | `INFO` | `DEBUG` 禁止用于 prod（防敏感信息） |
| `TRUSTED_PROXY_CIDRS` | 是 | — | 可信反代 CIDR；用于取真实 IP |
| `CORS_ALLOWED_ORIGINS` | 否 | 空 | 浏览器 PWA 来源白名单；桌面端不需要 |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | 否 | 空 | Trace/指标导出 |
| `JWT_LEEWAY_SECONDS` | 否 | `60` | 时钟偏差容忍 |
| `SERVER_TIMEZONE` | 否 | `UTC` | 服务端统一 UTC |

### 4.2 数据库

| 变量 | 必填 | 说明 |
|---|---|---|
| `DATABASE_URL` | 是 | JDBC URL；生产必须 `sslmode=require`（或更强） |
| `DATABASE_USER` / `DATABASE_PASSWORD` | 是 | 来自密钥管理；不要写进镜像 |
| `DATABASE_POOL_MAX` | 是 | 每实例连接池上限（按 DB max_connections 计算） |
| `DATABASE_POOL_MIN_IDLE` | 否 | 空闲连接下限 |
| `DATABASE_STATEMENT_TIMEOUT_MS` | 否 | 防慢查询拖垮 |
| `FLYWAY_ENABLED` | 否 | 生产建议关闭自动迁移，由独立 job 执行 |

### 4.3 OIDC

| 变量 | 必填 | 说明 |
|---|---|---|
| `OIDC_ISSUER` | 是 | 必须 HTTPS；与发现文档 `issuer` 完全一致 |
| `OIDC_AUDIENCE` | 是 | API 资源 audience；access token 必须包含 |
| `OIDC_CLIENT_ID` | 是 | 桌面 public client id（配置下发/文档用途） |
| `OIDC_ALLOWED_ISSUERS` | 是 | 逗号分隔 issuer 白名单（防运行时任意 issuer） |
| `OIDC_JWKS_CACHE_SECONDS` | 否 | 默认 300；支持 `kid` 轮换 |
| `OIDC_HTTP_TIMEOUT_MS` | 否 | 发现/JWKS 拉取超时 |
| `OIDC_REQUIRED_TYP` | 否 | 默认 `at+jwt`（RFC 9068） |

### 4.4 对象存储

| 变量 | 必填 | 说明 |
|---|---|---|
| `S3_ENDPOINT` | 是 | 兼容 S3 的端点 |
| `S3_BUCKET` | 是 | 私有桶；生产与备份桶分离 |
| `S3_REGION` | 是 | 区域；与数据驻留一致 |
| `S3_ACCESS_KEY_ID` / `S3_SECRET_ACCESS_KEY` | 否 | 优先 IAM 角色/实例角色；静态密钥必须由密钥管理注入 |
| `S3_PATH_STYLE` | 否 | MinIO 等需要 true |
| `S3_PRESIGN_TTL_SECONDS` | 否 | 默认 600；短时效 |
| `S3_MAX_UPLOAD_BYTES` | 否 | 与套餐/配额一致 |

### 4.5 同步/配额/限流

| 变量 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `SYNC_MAX_BATCH_OBJECTS` | 否 | `100` | 单批对象上限 |
| `SYNC_MAX_BATCH_BYTES` | 否 | `5242880` | 单批元数据上限（5 MiB） |
| `SYNC_INLINE_PAYLOAD_MAX_BYTES` | 否 | `262144` | 内联密文上限（256 KiB） |
| `TOMBSTONE_RETENTION_DAYS` | 否 | `90` | 墓碑保留期 |
| `IDEMPOTENCY_TTL_HOURS` | 否 | `24` | 幂等记录保留 |
| `WORKSPACE_DEFAULT_QUOTA_BYTES` | 否 | `1073741824` | 免费/默认 1 GiB |
| `MAX_WORKSPACES_PER_ACCOUNT` | 否 | `1` | 免费层；付费可配 |
| `MAX_DEVICES_PER_ACCOUNT` | 否 | `2` | 免费层 |
| `RATE_LIMIT_ANON_PER_MIN` | 否 | `30` | 匿名端点/IP |
| `RATE_LIMIT_AUTH_PER_MIN` | 否 | `10` | 认证端点/账号 |
| `RATE_LIMIT_API_PER_MIN` | 否 | `300` | 普通 API/账号 |
| `RATE_LIMIT_SYNC_PER_MIN` | 否 | `20` | 同步批/设备 |

### 4.6 密钥与运维

| 变量 | 必填 | 说明 |
|---|---|---|
| `KMS_KEY_ID` | 是 | 服务端静态加密/签名密钥 ID |
| `KMS_REGION` | 是 | 与数据驻留一致 |
| `BACKUP_BUCKET` | 是 | 备份桶（与主桶分离、独立权限） |
| `AUDIT_EXPORT_BUCKET` | 否 | 审计归档桶（只写） |
| `SENTRY_DSN` 等错误上报 | 否 | 若使用必须脱敏、单独同意/合规评估 |
| `FEATURE_CLOUD_SYNC` / `FEATURE_CLOUD_BACKUP` | 否 | 功能开关；默认 false，灰度用 |

**规则**：所有密钥只从密钥管理/环境注入；不在日志、异常消息、镜像层、构建缓存中出现；启动时校验必需变量缺失即失败（fail fast），不静默使用默认弱配置。

---

## 5. 密钥管理

1. **分级**：数据库凭证、对象存储凭证、OIDC client 配置、KMS 密钥、备份加密密钥、审计导出凭证分别管理，禁止一把钥匙通吃。
2. **托管**：优先使用云 KMS/Secrets Manager + 实例角色（短期凭证）；静态 AK/SK 仅作兼容，必须可轮换。
3. **最小权限**：API 只读写自己的桶前缀；worker 只清理/重算所需；备份角色只写备份桶。
4. **轮换**：数据库凭证 90 天或事件驱动；对象存储 90 天；OIDC client 按 IdP 能力；KMS 主密钥按合规周期；轮换需有双人复核与回滚。
5. **备份**：KMS 密钥不可丢失；启用密钥删除保护（如云厂商 deletion protection）；离线保存恢复材料（分片、加密、双人保管）。
6. **本地开发**：只用一次性本地凭证；禁止把 dev 密钥复制到 staging/prod。
7. **事件**：疑似泄漏立即轮换、吊销、审计回溯；保留证据并按合规通知。

---

## 6. 数据库迁移

### 6.1 迁移原则

- 版本化、前向、可重复校验（Flyway checksum）；禁止修改已发布迁移。
- 发布前在 **空库** 与 **生产快照副本** 各演练一次；记录耗时/锁等待。
- 大表变更采用 expand/contract：先加可空列/新表 → 双写/回填 → 切换读 → 删除旧结构（分多个发布）。
- 迁移期间设置 `lock_timeout`/`statement_timeout`，避免长锁；DDL 与数据回填分离。
- 迁移失败：停止发布、保留数据库、按预案恢复/前向修复；不做破坏性 down migration。

### 6.2 流程

~~~text
1. CI：空库执行 schema.sql / Flyway migrate；静态检查（禁止业务表、禁止无索引 FK、审计表权限）
2. staging：恢复生产快照（脱敏）→ 执行迁移 → 冒烟/契约测试 → 记录耗时
3. 发布窗口：备份/确认 PITR 可用 → 运行 migration job → 校验 flyway_schema_history
4. 应用滚动发布（先 1 个实例 canary，观察错误率/延迟）
5. 失败：停止发布；若迁移已提交且不兼容，回滚应用镜像并前向修复；必要时 PITR（需审批，接受数据窗口丢失）
~~~

### 6.3 验证 SQL（示例）

~~~sql
-- 迁移后检查（示例，不是完整清单）
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;
SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public';
SELECT count(*) FROM workspace WHERE state = 'ACTIVE';
SELECT count(*) FROM workspace_membership WHERE role = 'OWNER' AND state = 'ACTIVE'
  GROUP BY workspace_id HAVING count(*) <> 1; -- 期望 0 行
~~~

---

## 7. 备份与恢复

### 7.1 目标

| 指标 | 目标（MVP） | 说明 |
|---|---|---|
| RPO | ≤ 5 分钟 | WAL 归档/PITR |
| RTO | ≤ 2 小时 | 单区域恢复；跨区另评估 |
| 备份保留 | 35 天 | 每日全量 + WAL |
| 对象存储 | 版本化 30 天 | 防误删/勒索 |
| 恢复演练 | 每季度 | 记录耗时与校验结果 |

### 7.2 备份内容

- PostgreSQL：每日全量（托管快照或 `pg_basebackup`）+ WAL 连续归档（PITR）。
- 对象存储：版本化 + 生命周期；备份桶独立账号/权限；可选跨区复制。
- 配置/密钥：密钥管理服务自身备份；IaC 代码在 Git；环境变量清单（不含值）在受控文档。
- 审计：导出到独立只写桶/日志平台，保留 1 年。

### 7.3 恢复演练（步骤）

1. 从备份创建**隔离**新实例（不覆盖生产）。
2. 恢复 PostgreSQL 到指定时间点；校验 `flyway_schema_history`、关键表计数、约束有效。
3. 恢复对象存储到临时前缀；校验抽样对象 SHA-256 与 `blob`/`sync_object` 元数据一致。
4. 启动 API（只读/维护模式）跑健康检查与契约冒烟。
5. 记录 RTO、数据丢失窗口、失败点；更新 runbook。
6. 演练完成后销毁临时资源，避免成本泄漏。

### 7.4 恢复 runbook（故障时）

~~~text
1. 宣布事故等级；冻结发布；保留日志/指标/审计证据
2. 判断范围：单实例 / 数据库 / 对象存储 / 区域
3. 单实例：摘除异常实例，滚动替换；不影响数据
4. 数据库故障：切只读/维护页；按托管能力 failover 或 PITR 恢复
5. 对象存储故障：暂停同步写入；恢复后校验 blob 哈希与引用
6. 恢复后：验证登录、工作区列表、同步拉取、备份任务；观察 30 分钟
7. 事故复盘：时间线、根因、影响、改进项、客户沟通
~~~

---

## 8. TLS、反向代理与网络安全

### 8.1 证书与 TLS

- 生产使用托管证书/ACME 自动续期；证书到期前 30/14/7 天告警。
- TLS 1.2+（优先 1.3）；禁用弱套件；HSTS `max-age=31536000; includeSubDomains`（确认无 HTTP 依赖后）。
- 仅 443 对外；80 仅做 301 跳转（如需要）。
- 后端到数据库/对象存储使用 TLS；内部服务如无 mTLS，至少网络隔离 + 凭证。

### 8.2 反向代理（Nginx 示意）

~~~nginx
server {
    listen 443 ssl http2;
    server_name api.fitnessanalyzer.example;

    ssl_certificate     /etc/tls/fullchain.pem;
    ssl_certificate_key /etc/tls/privkey.pem;
    ssl_protocols       TLSv1.2 TLSv1.3;
    add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy no-referrer always;

    client_max_body_size 6m;          # 与同步批量上限一致（大对象走预签名）
    proxy_read_timeout 30s;
    proxy_connect_timeout 5s;

    location / {
        proxy_pass http://cloud-api:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto https;
        proxy_set_header X-Request-Id $request_id;
    }

    location = /health { proxy_pass http://cloud-api:8080/health; access_log off; }
    # /readyz 是编排/负载均衡内部探针；不要暴露到公网
    location = /readyz { allow 10.0.0.0/8; deny all; proxy_pass http://cloud-api:8080/readyz; access_log off; }
}
~~~

### 8.3 安全响应头/请求限制

- `X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`、CSP（管理端/文档页）。
- 请求体上限、超时、最大 header、JSON 深度/字段数限制；拒绝未知/超大字段。
- 限流在反代与 API 双层；对匿名/认证/同步分别配置。
- WAF 规则（SQL 注入/XSS/路径穿越/恶意 UA）作为纵深防御，不替代应用校验。

### 8.4 网络访问控制

- 数据子网只允许应用子网访问；管理入口只允许运维网段/VPN。
- 出站白名单：IdP、对象存储、镜像仓库、可观测性；默认拒绝。
- 生产与 staging 网络隔离；CI 使用短期 OIDC 凭证，不存长期云密钥。

---

## 9. 可观测性

### 9.1 指标

| 类别 | 指标 | 告警建议 |
|---|---|---|
| API | QPS、5xx 比例、P50/P95/P99、请求体大小 | 5xx >2%（5 分钟） |
| 认证 | 登录/刷新失败率、JWKS 拉取失败、401/403 比例 | 失败率突增 2 倍 |
| 同步 | 推送/拉取量、冲突率、游标过期、批大小 | 冲突率突增/5xx |
| 数据库 | 连接数、慢查询、锁等待、磁盘、复制延迟 | 连接 >80%、磁盘 >80% |
| 对象存储 | 用量、上传/下载字节、预签名失败 | 用量 >80% 配额、异常流量 |
| 备份 | 每日备份成功、PITR 延迟、恢复演练 | 失败立即告警 |
| 成本 | 日/月预估、预算使用率 | 50%/80%/100% |

### 9.2 日志

- JSON 结构化：`ts, level, service, env, request_id, route, method, status, duration_ms, account_hash, workspace_id`。
- 禁止：Authorization、token、密码、验证码、请求体明文、邮箱明文（可哈希/掩码）、健康数据。
- 采样：正常请求可采样；错误请求全量；保留 30 天。
- 访问日志与审计分离；审计不可由应用修改。

### 9.3 Trace 与 SLO

- OpenTelemetry：trace_id 与 request_id 关联；跨 API→DB→对象存储。
- SLO：可用性 99.5%/月、P95 <400 ms（不含大对象）、同步成功率 >99%。
- 错误预算消耗告警；每月复盘。

---

## 10. 限流、配额与成本护栏

### 10.1 限流实现

- 反代层：按 IP 的连接/请求速率；
- 应用层：按账号/工作区/设备的 token bucket；匿名端点单独限制；
- 分布式部署时用 Redis 或网关全局限流；单实例可进程内（MVP）；
- 超限返回 429 + `Retry-After` + `RateLimit-*`；不泄漏内部阈值细节。

### 10.2 配额

| 配额 | 免费默认 | 行为 |
|---|---|---|
| 工作区数/账号 | 1 | 创建返回 409 `QUOTA_EXCEEDED` |
| 设备数/账号 | 2 | 注册返回 409 |
| 存储/工作区 | 1 GiB | 同步/上传返回 409/413 |
| 单对象 | 2 GiB | 上传拒绝 |
| 单批同步 | 100 对象/5 MiB | 413 |
| 墓碑/软删保留 | 90/30 天 | 清理任务 |

### 10.3 成本护栏

1. 云账号预算 + 50/80/100% 告警；非生产环境非工作时间自动停机。
2. 自动扩缩设置 max（API 实例、DB 规格、对象存储无上限但配额硬限制）。
3. 出口流量监控与预签名短时效；异常下载告警。
4. 每账号/工作区配额 + 总量告警；异常上传模式（大量小对象/重复上传）限流。
5. 日志/审计/Trace 采样与保留期控制；避免日志成本失控。
6. 不预先购买付费套餐/预留实例；上线前做成本评审。

---

## 11. 发布与回滚

### 11.1 发布流程

~~~text
1. 代码评审 + 契约兼容性检查（OpenAPI diff）
2. CI：单元/集成/契约/权限矩阵/迁移空库演练/镜像扫描/SBOM
3. staging：部署 + 迁移演练 + 冒烟 + 性能抽测
4. 生产：migration job → canary 1 实例（5–10 分钟）→ 全量滚动
5. 观察：错误率/延迟/同步成功率/日志异常；异常则回滚
~~~

### 11.2 回滚

| 场景 | 动作 |
|---|---|
| 应用缺陷（DB 兼容） | 回滚到上一镜像；保留数据 |
| DB 迁移向前兼容问题 | 停止写入/维护模式；回滚应用；前向修复迁移 |
| DB 结构不兼容/数据损坏 | 审批后 PITR 到故障前（接受窗口丢失）；演练验证 |
| 对象存储误删 | 版本化恢复；校验 blob 引用 |
| IdP 配置错误 | 回滚配置；客户端会拒绝未知 issuer；不绕过校验 |

**规则**：禁止破坏性 down migration；发布必须可回滚；每次发布记录版本、镜像 digest、迁移版本、feature flags。

### 11.3 Feature flags

- `FEATURE_CLOUD_SYNC`、`FEATURE_CLOUD_BACKUP` 默认 false；
- 按账号/环境灰度；关闭后服务端拒绝写入，客户端回到本地模式；
- 关闭不等于删除数据；UI 明确“已暂停”。

---

## 12. 容量与成本估算

### 12.1 容量模型

假设：

- 每个工作区同步元数据平均 5 MB（对象数约 2–5 万，含墓碑窗口）；
- 可选密文照片：每工作区 0–2 GB（免费层受 1 GiB 限制）；
- 每活跃设备每天 100–500 次同步请求；峰值 QPS ≈ 日活设备数 × 0.3；
- API 单实例（1 vCPU/2 GB）可承载约 50–100 QPS（简单读写 + DB 往返，需实测）；
- PostgreSQL 连接池每实例 20–30；DB 最大连接按实例数 × 池上限 + 运维余量。

| 规模 | 账号 | 工作区 | API | DB | 对象存储 | 月成本量级（不含 IdP/人力） |
|---|---|---|---|---|---|---|
| POC | 100 | 150 | 1 × 0.5 vCPU/1 GB | 2 vCPU/4 GB | 50 GB | $40–80 |
| 早期 | 1,000 | 1,500 | 2 × 1 vCPU/2 GB | 2 vCPU/8 GB | 500 GB | $120–250 |
| 成长 | 10,000 | 15,000 | 3–4 × 2 vCPU/4 GB | 4 vCPU/16 GB + 只读副本 | 5 TB | $600–1,200 |

说明：

- 价格为量级估算，**未询价、未采购**；实际取决于云厂商、区域、托管服务与流量。
- 不含：OIDC MAU（Auth0 类）、邮件/短信、跨区流量、税费、人力、合规审计。
- 成本增长主因通常是对象存储与出口流量，不是数据库；优先做配额与生命周期。

### 12.2 扩容触发

| 指标 | 扩容动作 |
|---|---|
| API P95 >400 ms 持续 10 分钟 | 增加实例（受 max 限制） |
| DB CPU >70% 持续 15 分钟 | 升规格/加只读副本/优化查询 |
| DB 连接 >80% | 降池上限/加 PgBouncer/升规格 |
| 对象存储 >80% 配额 | 清理生命周期/扩容/提醒用户 |
| 同步延迟/冲突率异常 | 检查锁、批大小、网络；必要时限流 |

---

## 13. 运行手册（Runbook）

### 13.1 日常检查

- 每日：备份成功、错误率、慢查询、证书到期、成本。
- 每周：同步冲突/游标过期统计、异常登录、配额接近上限用户。
- 每月：依赖漏洞扫描、密钥轮换计划、容量趋势。
- 每季度：恢复演练、权限复核、审计抽查。

### 13.2 常见故障

| 现象 | 排查 | 处置 |
|---|---|---|
| 大量 401 | IdP 配置/时钟/JWKS | 校验 issuer/aud/时钟；刷新 JWKS；回滚配置 |
| 同步 409 激增 | 客户端冲突/游标过期/时钟 | 查看 code；引导快照/合并；不强制覆盖 |
| DB 连接耗尽 | 池配置/慢查询/泄漏 | 降池/杀慢查询/重启实例；修复根因 |
| 对象上传失败 | 预签名过期/权限/配额 | 重新申请；检查桶策略；配额提示 |
| 备份失败 | 权限/磁盘/网络 | 立即告警；补备份；检查 PITR |
| 成本突增 | 流量/上传/日志 | 限流/配额/生命周期；预算告警 |

### 13.3 IdP 故障降级

- 已登录且 access token 有效的用户：仅允许本地/已缓存操作；**不做离线云写入**。
- 刷新失败：客户端回未登录；本地功能不受影响。
- 服务端：拒绝新登录；返回 503 `SERVICE_UNAVAILABLE`；不降级为弱认证。

### 13.4 数据删除请求

1. 验证请求者身份与权限（账号/OWNER）。
2. 导出（如请求）→ 二次确认 → 软删 30 天。
3. 到期任务硬删：数据库级联 + 对象前缀删除 + 备份按保留期自然过期。
4. 审计保留脱敏记录；向用户确认完成。

---

## 14. 上线前检查清单（3.4-B/C 门槛）

- [ ] 安全评审：认证/授权/租户隔离/密钥/日志脱敏/依赖漏洞。
- [ ] 隐私与合规：隐私政策、服务条款、DPA、子处理者、数据驻留、DSAR。
- [ ] E2E 加密与密钥信封实现并通过威胁建模；否则禁止真实健康数据。
- [ ] 迁移在空库与生产快照副本演练通过；回滚预案。
- [ ] 备份/PITR/恢复演练通过；RPO/RTO 达标。
- [ ] 契约测试、权限矩阵负向测试、限流/配额测试通过。
- [ ] 可观测性/告警/值班/事故响应就绪。
- [ ] 成本模型与预算审批；预算告警/硬上限配置。
- [ ] 客户端云入口默认关闭；灰度与回滚方案；本地模式回归通过。
- [ ] 安装包签名/SBOM/更新校验（与云服务配套的供应链要求）。

---

## 15. 明确未部署声明

- 本文档中的所有主机名、域名、URL、镜像、集群、数据库、桶、角色、告警均为**示例/设计值**。
- 没有执行 `terraform apply`、`kubectl apply`、`docker compose up`、数据库迁移或任何云 API 调用。
- 没有购买服务器、数据库、对象存储、OIDC 服务、证书或监控服务。
- 任何“已部署/已上线/可用”的表述都不适用于当前 3.4-A 交付。

---

## 16. 参考

- `docs/3.4_用户账号与云服务产品技术设计规范.md` §6（架构）、§7（契约）、§8（数据库）、§9（部署摘要）
- `cloud-server/openapi.yaml`（REST 契约）
- `cloud-server/schema.sql`（PostgreSQL 基线）
- `cloud-server/README.md`（交付物说明与校验方法）
