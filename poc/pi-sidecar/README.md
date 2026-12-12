# FitnessAnalyzer 3.0 M0 - Pi Agent Sidecar PoC

本目录是 3.0 规范第 6 章（ADR-003）要求的 Pi Agent 侧车独立 PoC。它**不接入生产 UI**、**不连接真实数据库**、**不读取真实用户数据**、**不需要真实模型 Key**：默认使用确定性的 mock/scripted provider，只暴露两个白名单工具（echo、query_training_history），返回 poc 内合成 fixtures。

结论与证据见仓库报告：[docs/3.0_M0_PiAgent_PoC报告.md](../../docs/3.0_M0_PiAgent_PoC报告.md)。

## 一条命令复跑（Windows）

前置：Node.js >= 22.19（本机 C:\Program Files\nodejs\node.exe v24.4.1）与 JDK 22（本机 D:\Java\jdk-22）。无需 Maven、无需全局 TypeScript。

~~~bat
cd poc\pi-sidecar
.\run-probe.cmd
~~~

该命令依次完成：
1. 用本地 node_modules 里的 TypeScript 执行 tsc 构建 dist/（不联网、不装全局包）。
2. 用 javac 把纯 JDK 探针编译到 build/（不写 target/、不使用 Maven）。
3. 启动 Java 探针，ProcessBuilder 拉起 Node 侧车，跑完整 JSONL v1 测试矩阵，输出 PASS/FAIL 与耗时。

退出码 0 表示全部 PASS；复跑证据写入 build/probe-results.json 与 build/probe-report.md（仓库内 evidence/ 是提交时的快照）。

只跑侧车冒烟（local 工具模式，不经过 Java）：

~~~bat
cd poc\pi-sidecar
node test\sidecar-smoke.mjs
~~~

## 目录结构

~~~text
poc/pi-sidecar/
  package.json / package-lock.json   # 固定版本与 lockfile（@earendil-works/* 0.83.0, typebox 1.3.7）
  tsconfig.json
  src/
    main.ts        # JSONL v1 transport、握手、生命周期、心跳、限制
    protocol.ts    # 协议常量、错误类型、校验辅助
    runtime.ts     # Pi AgentSession 适配、事件映射、工具代理、取消/deadline
    provider.ts    # mock/scripted provider（faux）+ 真实 OpenAI 兼容路径（默认关闭）
    tools.ts       # defineTool：echo、query_training_history（严格 schema）
    fixtures.ts    # 合成训练历史 fixtures（无 I/O、无 SQL）
  test/sidecar-smoke.mjs             # 协议级冒烟（local 模式）
  java/PiSidecarProbe.java           # 纯 JDK 跨进程探针 + PASS/FAIL 矩阵（含最小 JSON 解析器）
  java/LegacyJvmBaseline.java        # Legacy Java AI 运行时（JVM + HttpClient）冷启动基线
  scripts/collect-facts.mjs          # 生成 SBOM/许可证/体积事实
  run-probe.cmd / run-probe.ps1      # 一条命令复跑
  dist/                              # tsc 构建产物（已生成，可重建）
  build/                             # javac 输出 + 复跑生成的探针证据（gitignore）
  evidence/                          # 提交时的探针证据快照（probe-report/results/log）
  sbom/                              # install-facts.json / licenses*.json / npm-ls-all.json
  work/                              # 探针专用工作目录 + 隔离 HOME 沙箱（运行期生成）
~~~

## 侧车启动方式（手工）

侧车是标准 JSONL 进程：stdin 一行一个 JSON 请求，stdout 一行一个 JSON 事件，stderr 仅脱敏日志/指标。

~~~bat
node dist\main.js
~~~

最小环境（Windows，由 Java 探针实际使用）：

~~~text
SystemRoot, SystemDrive, windir, TEMP, TMP, HOME, USERPROFILE,
PI_SIDECAR_WORKDIR, PI_SIDECAR_AGENT_DIR, PI_SIDECAR_HEARTBEAT_MS
~~~

不继承 PATH、不继承 API Key 等用户环境变量。工作目录与 agentDir 均在 poc 内；HOME/USERPROFILE 指向 work/home-sandbox，确保不会发现或写入用户 ~/.pi。

握手示例：

~~~json
{"v":1,"type":"hello","id":"h-1","protocolVersion":1}
{"v":1,"type":"ready","id":"h-1","protocolVersion":1,"capabilities":{"streaming":true,"tools":["echo","query_training_history"],"cancel":true,"vision":false},"...":"..."}
~~~

## 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| PI_SIDECAR_WORKDIR | process.cwd() | 专用工作目录（绝对路径） |
| PI_SIDECAR_AGENT_DIR | workdir/agent-home | 传给 createAgentSession 的 agentDir；自定义 ResourceLoader 下不用于发现用户资源 |
| PI_SIDECAR_HEARTBEAT_MS | 5000 | 心跳间隔 |
| PI_SIDECAR_TOOL_EXEC | proxy | proxy=工具调用转发 Java（默认，生产形态）；local=侧车本地合成 fixtures（仅冒烟） |
| PI_SIDECAR_MODEL_MODE | mock | mock=确定性 faux provider；real=启用真实 OpenAI 兼容端点（默认关闭） |
| PI_SIDECAR_OPENAI_BASE_URL / _MODEL / _API_KEY | 无 | 仅 real 模式使用；Key 只从环境读取，不硬编码、不写日志、不进系统提示 |
| PI_SIDECAR_FAULT_LATE_TOOL_CALL | 关闭 | 测试用故障注入：run 结束后注入一个迟到 tool.call，验证 Java 拒绝 |
| PI_SIDECAR_FAULT_UNSAFE_ARGS | 关闭 | 测试用故障注入：把越权参数转发给 Java 校验器，验证 Java 独立拒绝 |

## 协议与限制（v1 摘要）

- 每条消息单行 UTF-8 JSON，必带 v=1；除 hello/ready 外，运行期消息带 runId；侧车发出的 run 级事件带按 run 单调递增的 seq。
- 事件：hello/ready、run.start/run.started、text.delta、tool.call/tool.result、tool.progress、tool.rejected（PoC 扩展）、run.completed/run.error/run.cancelled、heartbeat、error（协议错误）。
- 未知 type / 版本显式拒绝；hello 版本不匹配时 fatal 并以退出码 1 结束。
- 单运行：运行中再次 run.start 返回 RUN_ALREADY_ACTIVE（规范中的排队未实现，PoC 选择拒绝）。
- 限制：单条消息 256 KiB、userText 16 KiB、tool.result 128 KiB、工具调用上限 32（默认 8）、turn 上限 24（默认 6）、deadline 上限 600000 ms（默认 120000）、tool.result 等待默认 5000 ms。

## 工具（仅两个，无 shell/文件/SQL/HTTP）

| 工具 | 输入 | 输出 |
|---|---|---|
| echo | text（1..2000 字符） | 合成回显 JSON |
| query_training_history | exerciseId?、from、to、cursor?、limit?（1..200，默认 50） | 固定合成训练历史 fixtures；含 dataQuality/sourceRefs/asOf/algorithmVersion/truncation/synthetic=true |

两个工具的 TypeBox schema 都设置 additionalProperties=false；Pi 在 execute 之前校验参数。Java 探针对每个 tool.call 再做独立校验（名称、额外字段、格式、范围、日期顺序），模型看不到 Java 堆栈。

## 证据

- evidence/probe-results.json、evidence/probe-report.md：30 项 PASS/FAIL 矩阵、耗时、环境（复跑写入 build/，以 evidence/ 快照入库）。
- sbom/install-facts.json：node/npm、包版本、体积、dist 哈希。
- sbom/licenses.json、sbom/licenses-lock.json、sbom/licenses-summary.md：许可证清单（全部为宽松许可证）。
- sbom/npm-ls-all.json：完整依赖树。

## 未验证（详见报告）

真实模型端点、视觉能力、Windows OS 级隔离（AppContainer/Job Object 等）、Legacy JavaFX 整包冷启动与内存、真实首 token 延迟、生产打包（自带 Node runtime）与签名校验。

## 边界声明

本 PoC 只在 poc/pi-sidecar/ 与 docs/3.0_M0_PiAgent_PoC报告.md 内落盘；未修改 src/、pom.xml、target/、AGENT.md、README、提升清单、规范文档；未执行 git add/commit；未读取真实用户数据库或 %APPDATA%\FitnessAnalyzer；未使用真实模型 Key。
