# 与生产 compose 的受控差异（Windows 隔离预演）

1. configtree:/run/secrets/：Windows 无 /run 挂载。用 subst 将 X: 映射到 prod/container-root，并把 JVM 工作目录设为 X:\，使打包的 application-prod.yml 原样解析到 X:\run\secrets；未修改产品配置。
2. server.address：application-prod.yml 为 0.0.0.0；预演用 SERVER_ADDRESS=127.0.0.1 覆盖，避免在 LAN/公网监听。
3. Keycloak 对外主机名：compose 为 https://AUTH_HOST，联调链路无法在不改 hosts 的前提下解析测试域名，预演使用 https://localhost:8543，并用 openssl s_client -verify_hostname auth.qual-test.example 验证证书 SAN 覆盖测试域名。
4. Keycloak 监听：额外加 --http-host=127.0.0.1（compose 在容器内默认 0.0.0.0 由边缘网络隔离），本机避免 LAN 暴露；管理端口 9000 同样只绑定回环。
5. curl.exe 使用 Windows Schannel，内部 CA 无吊销信息，需 --ssl-no-revoke；同时用 --cacert 校验内部 CA，不用 -k。
6. PostgreSQL：server 16.8 便携二进制（.local-cloud/bin/pgsql/bin）initdb/postgres/pg_ctl；psql/pg_dump/pg_restore 用本机下载的完整 16.9 Windows 包解压（16.8 精简包不含客户端工具）。
7. 备份加密：本机无 gpg；用 openssl enc -aes-256-cbc -pbkdf2 做等价信封演练，文件名 *.dump.enc，明确不是 gpg 运行。
8. 邮件：render-config 仅校验 SMTP 主机名黑名单；未连接、未发送任何邮件。SMTP 测试主机名 smtp.qual-test.example 不可解析。
9. 未运行 nginx：静态渲染 + 19 项指令断言，未监听 443/8443，未承接任何流量。
10. 并发构建：12:33 有其它进程覆盖了共享 target jar，导致首次 jar 锁事件；预演服务已改为从 artifacts/cloud-server.jar 副本启动（SHA256 26fb3f86...），并保留构建日志与副本哈希。
11. PG 日志：预演为便于核对曾启用 log_statement=ddl，结果捕获到 CREATE ROLE ... PASSWORD 明文；已在隔离集群执行 ALTER SYSTEM SET log_statement=none 并重新加载，证据包内 postgres.log 已用 <redacted> 替换（compose.yml 生产配置未开启该日志选项）。
