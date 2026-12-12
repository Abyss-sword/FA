# 3.4-C 生产环境预演证据包

基线 17cedf7；生成时间 2026-12-06T04:48:39.802Z。

目录：
- 01-config：render-config 产物（原样 + 脱敏）、配置测试、nginx 静态校验、镜像 digest 锁。
- 02-certs：内部 CA 公钥、证书 X.509 文本、CA 链/用途校验、JVM truststore。
- 03-postgres：隔离 PG 16.8 的初始化/角色/库/TLS/SCRAM/pg_hba/Flyway 证据。
- 04-keycloak：Keycloak 26.8.2 生产模式启动日志、discovery、password grant 拒绝、realm/client 管理端快照（脱敏）。
- 05-cloud：Cloud Server prod 启动日志、Flyway V1-V4、/ready & /internal/health、TLS、失败守卫、隔离 jar 哈希。
- 06-bff：Website BFF production 模式日志、/healthz、/login 302 与安全 Cookie、未认证 401、TLS。
- 07-backup-restore：AES-256 加密 dump、SHA-256 清单、恢复库行数/表数比对、备份脚本语义说明。
- 08-limitations：无容器运行时/无 nginx/无 gpg、Windows 受控差异、compose 未运行说明。

脱敏：realm.json / compose.env / Keycloak admin realm 与 client JSON 中的 secret/password 字段替换为 <redacted:sha256:...>；原件哈希见 01-config/artifacts-sha256.txt，原件只保留在 .runtime-tmp/qual-3.4/prod（gitignore）。

编码：机器采集输出为 UTF-8；受 PowerShell Tee-Object 影响的旧日志在打包时转成 UTF-8。所有密钥/证书均为一次性本地测试材料，未使用真实凭据。

说明：本证据包证明组件级真实运行与配置校验；不证明 docker compose 编排、nginx 承接流量、真实 DNS/CA/SMTP。结论以 docs/3.4-Q_C生产预演.md 的三张表为准。
