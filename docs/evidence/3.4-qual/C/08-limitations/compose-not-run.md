# docker compose 未运行（主机无容器运行时）

本机没有 Docker / Podman / nerdctl，也没有 WSL Linux 发行版；按任务约束不得安装。
因此未执行 docker compose config / docker compose up / compose ps，也不存在容器网络中的 postgres/keycloak/cloud/website/edge/backup/monitor 服务。
deploy/production/compose.yml 只做了静态校验（deploy/production/test/config.test.mjs 2/2 通过）。
组件级真实运行使用本机隔离进程（PG 55433 / Keycloak 8543 / Cloud 9443 / BFF 9444），不能等同于 compose 编排验收。
