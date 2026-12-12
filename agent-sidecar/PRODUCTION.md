# Pi Agent Sidecar 生产打包（Windows x64）

> 生成时间：2026-11-30 · 状态：**可复现构建，Pi 仍默认关闭**。AppContainer/网络隔离未实现，不宣称完整沙箱。

## 构建

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File agent-sidecar/scripts/build-production.ps1
```

- 前置：Node.js 24.x、npm、MinGW-w64 gcc（自动查找 PATH 或 `C:\mingw\w64devkit\bin`）。
- 产物：`agent-sidecar/production/`（node.exe + app/dist + app/node_modules + supervisor），以及 `target/FitnessAnalyzer-2.0-pi-sidecar-win-x64.zip`。
- 当前体积：解压约 276.5 MB，ZIP 约 87.1 MB。
- 清单：`agent-sidecar/production/manifest.json`（Node 版本、侧车版本、每个文件 SHA-256、监督器哈希）。

## 启动（由 Java PiConfig 生成，禁止 shell 拼接）

```text
production/fa-pi-supervisor.exe -- production/node.exe production/app/dist/main.js
```

环境变量（PiConfig 白名单）：`PI_SIDECAR_ENABLED=1` 才启用；`PI_SIDECAR_NODE`、`PI_SIDECAR_SCRIPT`、`PI_SIDECAR_SUPERVISOR` 可覆盖。
侧车白名单透传（2026-12-02 修复，原仅透传 MODEL_MODE）：`PI_SIDECAR_MODEL_MODE`、`PI_SIDECAR_OPENAI_BASE_URL`、`PI_SIDECAR_OPENAI_MODEL`、`PI_SIDECAR_OPENAI_API_KEY`、`PI_SIDECAR_APPCONTAINER_PROFILE`；其余环境变量不继承。真实模型 Key 由部署方显式注入，本仓库不保存。
`PI_SIDECAR_PRODUCTION_ACK=1` 是 `AgentRuntimeSelector` 的显式生产确认闸门，不传给侧车。若 profile 非空，`PiConfig.launchCommand()` 会自动追加 `--appcontainer <profile>`；profile 需先用 `setup-appcontainer.ps1` 在本机注册，否则监督器 fail-closed。

## Windows 隔离（已实现）

- **Job Object**：监督器创建 Job，设置 `KILL_ON_JOB_CLOSE`、`ACTIVE_PROCESS=8`、`PROCESS_MEMORY=768MB`、`JOB_MEMORY=1GB`；侧车（及后代）加入 Job。Java 关闭/崩溃/杀死监督器时，整个侧车进程树被内核终止。
- **无 shell**：CreateProcessW 直接启动 node；不经过 cmd.exe。
- **环境白名单**：不继承用户 PATH/Key/代理；HOME/USERPROFILE/TEMP 指向应用数据目录沙箱；独立工作目录。
- **工具边界**：所有 tool.call 经 Java Gateway→Policy→Registry 执行；侧车不开放 shell/文件/SQL/HTTP。

## 未实现/未验证（不得标为通过）

- AppContainer / 受限令牌 / 文件系统与网络防火墙级隔离；Job Object 不是文件/网络沙箱。
- 真实模型 smoke、真实模型工具循环、证书签名/安装器、自动更新、完整供应链审计。
- 生产包未提交到 git（体积大）；干净克隆需先执行构建脚本，否则真实 sidecar 测试跳过。
- 当前 Bundle 使用开发机 Node 24.4.1，未做独立 Node 二进制来源校验（manifest 仅记录哈希）。
