# FitnessAnalyzer 3.0 · Pi Agent Sidecar（M4.5 生产模块）

> 状态：**默认关闭**，全部生产闸门通过前不得启用。真实模型、Windows OS 级隔离、生产打包/签名未验证。

本模块由 M0 PoC 的 `poc/pi-sidecar` 收敛而来，复用固定版本 `@earendil-works/pi-agent-core` / `pi-ai` / `pi-coding-agent` 0.83.0 与 typebox 1.3.7（见 `package-lock.json`）。
Java 侧运行时：`src/agent/pi/PiSidecarRuntime.java`、`PiProcessManager.java`、`PiProtocol.java`、`ProviderCapabilities.java`。

## 职责边界

- 侧车只负责 Pi Agent 循环、模型调用与流式事件；工具执行全部代理回 Java。
- 暴露给模型的工具（与 Java `AgentPolicy` 白名单一致）：
  `today_summary`、`analysis_query`、`weekly_review`、`nutrition_targets`、`training_history`、`muscle_volume`、`diet_summary`、`body_metrics`、`schedule_query`、`memory_search`、`run_skill`、`profile_summary`、`propose_schedule_weight_adjustment`。
- 不内置 shell/文件/SQL/HTTP 工具；未知工具由 Pi/Java 双侧拒绝。
- 提案工具只能创建待确认提案，不能直接写计划/日程。
- 默认 mock provider，无网络、无 Key；real 模式仅在显式环境变量下启用，且需独立授权。

## 构建（本地已提交 dist）

~~~bat
cd agent-sidecar
npm ci
npm run build
~~~

离线/受限环境可复用 PoC 的已锁定 node_modules 构建（本次产物即如此，构建后未提交 node_modules）：

~~~bat
mklink /J agent-sidecar\node_modules poc\pi-sidecar\node_modules
pushd agent-sidecar && node ..\poc\pi-sidecar\node_modules\typescript\bin\tsc -p tsconfig.json && popd
~~~

`dist/` 已入库（构建产物），`node_modules/` 不入库。

## 运行

标准 JSONL 进程：stdin 一行一个 JSON 请求，stdout 一行一个 JSON 事件，stderr 为脱敏日志。

~~~bat
node agent-sidecar\dist\main.js
~~~

Java 侧默认关闭；启用闸门：

| 环境变量 | 含义 |
|---|---|
| `PI_SIDECAR_ENABLED=1` | 唯一总开关；缺省/其他值一律回退原有在线/离线运行时 |
| `PI_SIDECAR_NODE` | Node 可执行文件绝对路径（生产必须） |
| `PI_SIDECAR_SCRIPT` | `main.js` 绝对/相对路径（默认 agent-sidecar/dist/main.js） |
| `PI_SIDECAR_WORKDIR` / `PI_SIDECAR_AGENT_DIR` | 侧车专用工作目录/agentDir（默认在应用数据目录下） |
| `PI_SIDECAR_MODEL_MODE` | `mock`（默认）或 `real`（真实模型，需额外授权） |

Java 入口：`AgentGateway.createProduction(dataDir)`；`createDefault()` 仍为原在线/离线路径。

安全设置：进程环境清空后仅注入 SystemRoot/TEMP 等白名单；HOME/USERPROFILE/TEMP 指向侧车工作目录沙箱；工作目录下不发现用户 `~/.pi`；无 shell。

## 验证（合成数据/mock provider）

- `agent.pi.PiProtocolTest`：协议编解码/限制/UTF-8 截断。
- `agent.pi.PiSidecarRuntimeTest`：握手能力、增量文本、工具循环（Java 代理+shell 拒绝）、取消、超时、run.error、进程退出后重启、非法协议、默认关闭。
- `agent.pi.PiSidecarProductionModuleTest`：**真实本模块 dist + Pi mock provider** 跨进程握手、文本增量、DONE；无网络/真实模型。

## 未验证 / 生产闸门

- 真实模型调用、真实首 token 延迟、视觉；
- Windows AppContainer/Job Object/网络隔离与资源限制；
- 生产打包（自带 Node runtime）、签名校验、升级策略；
- 完整依赖/供应链审计与体积优化（node_modules 目测约 225 MB，未打包）；
- 真实用户数据绝不进入测试；启动参数/路径/Key 不落日志。
