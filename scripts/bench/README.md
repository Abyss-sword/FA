# FitnessAnalyzer 3.0 · M1 性能基准（scripts/bench）

> 对应任务：`docs/3.0_M1_细化计划.md` 的 **M1-11 基准与自动化**（验收：一条命令复跑 NFR-06 三项指标并输出 P50/P95）。
> 对应规范：`docs/FitnessAnalyzer_3.0_产品与技术设计规范.md` §9 NFR-06 与「性能验收方法」。
> 参考基线：`docs/3.0_M0_基线报告.md` §4（现有测量方法）。

本目录只包含基准脚本与探针，**不修改 `src/`、`pom.xml`、`start-fa.bat`**；所有产物写 `target/bench/`（`target/` 已 gitignore，不入库）。

## 1. 一条命令

在仓库根目录执行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1
```

默认采样：冷启动 5 次、热启动 5 次、saveSession 30 次、核心统计 30 次；本机约 50–60 秒完成（不含人工操作）。
输出 `target/bench/benchmark-<时间戳>.json`、`.md` 以及 `benchmark-latest.*` 副本。

正式 NFR-06 验收（规范要求至少 20 次测量）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1 -StartupRuns 20
```

## 1.1 导航切换（单独命令）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-Nav.ps1
```

- 需先构建 `target/classes` + `lib/sqlite-jdbc-*.jar`（脚本不运行 mvn）；在真实 JavaFX 工具包中构造 `MainView` 后切换 5 个一级页面。
- 数据目录隔离到 `target/bench/nav-data`，不触碰真实用户数据；输出 `target/bench/nav-latest.json`。
- 口径：TabPane 选择 + `applyCss` + `layout` 的同步 UI 线程耗时；**不包含**后台报表生成、动画帧等待与真实用户输入延迟，因此不是端到端点击时延。
- 本机实测（M2 构建）：P50 ≈ 5.7 ms、P95 ≈ 34.3 ms（目标 ≤300 ms）。

## 2. 前置条件

- Windows + Windows PowerShell 5.1（脚本是 UTF-8 BOM，保证中文输出；用 `powershell` 而不是 `pwsh` 也可以）。
- JDK 22+：设置 `JAVA_HOME` 或把 JDK `bin` 加入 PATH；脚本会自检主版本 ≥22。
- JavaFX SDK 已在 `lib/javafx-sdk-21/lib`（按 AGENT.md，不入库，需本地自备）。
- 已有构建产物（脚本**不运行 mvn**）：`target/FitnessAnalyzer-3.0.jar`（优先）或 `target/classes` + `lib/sqlite-jdbc-*.jar`。
- 不需要联网、不安装系统级依赖。

## 3. 测什么 / 口径

| 指标 | 实现 | 默认样本 | 目标（P95） |
|---|---|---|---|
| 冷启动到主窗口可见 | 每轮新建隔离数据目录（无 SQLite 库），启动 `app.MainApp`，20ms 轮询检测主窗口标题，检测到即强制结束进程 | 5 次 + 1 次预热不计 | ≤ 3000 ms |
| 热启动到主窗口可见 | 先由探针 seed 固定合成库（500 session / 4500 组），同一数据目录重复启动，窗口检测同冷启动 | 5 次 + 1 次预热不计 | 记录项（规范无单独目标） |
| saveSession（组写入） | 独立 JVM 探针直接调用 `TrainingSessionStorage.saveSession`，每样本 1 动作 × 30 组、单事务；样本日期不同，不覆盖旧数据；写完校验行数与回读字段 | 30 次 + 3 次预热不计 | ≤ 150 ms |
| 核心统计 | 探针在内存构造 500 session × 9 组 = 4500 组，每样本执行 `TrendAnalyzer.e1rmTrends` + `toMarkdown` + `SmartCoachService.generateWeeklySummary`（与 `test/service/PerformanceSmokeTest` 同口径） | 30 次 + 3 次预热不计 | ≤ 500 ms |
| 导航切换 | **单独命令** `Measure-Nav.ps1`：真实 JavaFX 工具包内切换 5 个一级页面并强制 CSS/layout（TabPane.select+applyCss+layout），不含后台报表生成/动画帧等待 | 49（10 轮 × 5 页，跳过同页） | ≤ 300 ms |

百分位为线性插值（R-7 / Excel `PERCENTILE.INC`）；n 较小时 P95 接近最大值。样本数低于最低要求（启动 <5、写入/统计 <20）时判定为「样本不足」，不会伪装成通过。

启动计时口径：从脚本 `Process.Start` 拉起 `javaw` 开始，到 user32 `EnumWindows` 首次检测到标题等于 `app.title.full` 的可见窗口（轮询间隔 20ms），包含 PowerShell 拉起与轮询检测开销，略高于纯 JVM 内部计时。

## 4. 如何解读

- 先看 JSON 的 `summary.measuredPass` 与 `measurements.*.pass`；再看 `samplesMs` 原始样本与 `min/max`。
- `Measure-M1.ps1` 不测导航（其 JSON 中 `measurements.navigation.status = "unmeasured"`）；导航用上面的 `Measure-Nav.ps1` 单独测量，口径见 §1.1。
- 启动类指标对机器负载极敏感：JSON 记录了 `repo.commit` / `repo.dirtyFileCount` / `machine.cpuLoadPercent` / OS/CPU/RAM/JDK/产物 SHA-256。正式验收应确保机器空闲后复跑，并注明构建 commit。
- 被测产物必须与你评估的代码对应：脚本只记录产物的修改时间与 SHA-256，**不会重新构建**；若 `src/` 比 `target/` 新，请先手动 `mvn clean package` 再跑。
- 本脚本的冷启动口径与 M0 基线报告不同：M0 的冷启动包含欢迎页；本脚本在隔离目录预置 `welcome.show=false` / `setup.completed=true`，让冷、热两态都测到**主窗口**，因此不能直接把数值和 M0 的 1.99s 对比。
- `-FailOnThreshold` 时，已测量指标未达标会以退出码 1 结束，可用于后续 CI/每日回归。

## 5. 产物位置（均不入库）

| 路径 | 内容 |
|---|---|
| `target/bench/benchmark-<时间戳>.json` | 机器信息、产物身份、口径、原始样本、P50/P95、判定、未测量项 |
| `target/bench/benchmark-<时间戳>.md` | 同内容的人类可读报告（结论表 + 环境 + 口径 + 限制 + 复跑命令） |
| `target/bench/benchmark-latest.json` / `.md` | 最近一次运行的副本 |
| `target/bench/data/hot/` | 合成库（500 session / 4500 组，SQLite），热启动使用 |
| `target/bench/data/cold-01..N/` | 每轮冷启动的隔离数据目录（库 + `logs/app.log` 证据） |
| `target/bench/data/write/`、`data/stats/` | saveSession / 统计探针的隔离数据目录 |
| `target/bench/classes/` | `BenchProbe.java` 的编译产物 |
| `target/bench/tmp/` | `-Djava.io.tmpdir`（SQLite 原生库解压） |
| `target/bench/cwd/` | 空工作目录，避免仓库根旧数据文件被启动迁移逻辑读取 |
| `target/bench/nav-latest.json` | 导航切换测量结果（Measure-Nav.ps1） |
| `target/bench/nav-data/`、`nav-tmp/` | 导航探针的隔离数据目录与临时目录 |

每次脚本启动会清理 `data/hot`、`data/write`、`data/stats`、`data/cold-*` 后重测；历史 `benchmark-*.json/.md` 会保留（用 `benchmark-latest` 看最近一次）。

## 6. 参数

| 参数 | 默认 | 说明 |
|---|---|---|
| `-StartupRuns` | 5 | 冷/热启动各测多少次（最低 5；正式验收建议 20） |
| `-WarmupRuns` | 1 | 冷/热启动预热次数，不计入样本 |
| `-WriteSamples` | 30 | saveSession 样本数（最低 20） |
| `-WriteWarmup` | 3 | saveSession 预热次数 |
| `-WriteSetsPerSession` | 30 | 每样本组数（任务口径 1 动作 30 组） |
| `-StatSamples` | 30 | 核心统计样本数（最低 20） |
| `-StatWarmup` | 3 | 统计预热次数 |
| `-StatSessions` / `-StatSetsPerSession` | 500 / 9 | 统计数据集规模（默认 4500 组） |
| `-SeedSessions` / `-SeedSetsPerSession` | 500 / 9 | 热启动合成库规模 |
| `-AppArtifact` | auto | `auto`（优先 jar）/ `jar` / `classes` |
| `-StartupTimeoutSec` | 60 | 单次启动等待窗口超时（超时即判失败，不编造数据） |
| `-OutDir` | `target\bench` | 输出目录（必须在仓库内） |
| `-SkipStartup` / `-SkipWrite` / `-SkipStats` / `-SkipSeed` | 关 | 跳过对应测量（用于快速回归） |
| `-FailOnThreshold` | 关 | 任一已测量指标未达标时退出码 1 |

常见用法：

```powershell
# 只复跑写入与统计（不启动 GUI）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1 -SkipStartup -SkipSeed
# 用 target/classes 作为被测产物
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1 -AppArtifact classes
# 达标门禁（未达标退出码 1）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench\Measure-M1.ps1 -FailOnThreshold
```

## 7. 未测量 / 限制（诚实项）

- **导航切换 P50/P95 未测量**：需要 UI 自动化（TestFX 等）或人工计时，本脚本不做界面点击，不编造数据。
- 30 组现场训练「不阻塞」、连续点击不产生重复组：需要 UI 自动化或人工流程记录，未测量。
- 长历史（1000+ session / 10000+ 组）分页与后台聚合性能：未压测。
- AI 首 token / 取消：本机无真实模型 Key，未测量。
- 冷启动是「冷数据目录 + 已预热系统文件缓存」，不是断电/重启级别的冷启动；SQLite 原生库解压与 JVM 类缓存已由编译/seed 步骤预热。
- 启动测量包含 PowerShell 进程创建与 20ms 轮询开销；若机器上有其他代理/浏览器/杀毒扫描在跑，数值会偏高（JSON 的 `machine.cpuLoadPercent` 与 `repo.dirtyFileCount` 可佐证）。
- 单机小样本结果不是发布承诺；NFR 正式验收按规范要求固定数据集、冷热分开、≥20 次、记录环境与 commit。

## 8. 与规范 NFR-06 的对应关系

| 规范 NFR-06 指标 | 目标 | 本脚本测量项 | 判定 |
|---|---|---|---|
| 冷启动 P95（不含 AI） | ≤ 3s | `measurements.coldStart` | `p95Ms <= 3000` 且 n≥5 |
| 缓存导航 P95 | ≤ 300ms | `measurements.navigation` | **未测量**（`unmeasured`） |
| 组写入 P95 | ≤ 150ms | `measurements.saveSession`（1 动作 30 组） | `p95Ms <= 150` 且 n≥20 |
| 本地统计 P95（500 session / 4500 组） | ≤ 500ms | `measurements.statistics` | `p95Ms <= 500` 且 n≥20 |
| 规范 §9：记录 P50/P95、构建 commit、环境 | - | JSON 的 `machine` / `repo` / `artifact` / `measurements` | 每个结果文件都包含 |
| 规范 §9：至少 20 次测量、冷热状态分开 | - | `-StartupRuns 20` 可满足；写/统计默认 30 | 见各 `n` 字段 |

## 9. 隔离与安全保证

- 所有被测进程都显式传 `-Dfitnessanalyzer.dataDir=<target/bench/data/...>` 与 `-Djava.io.tmpdir=<target/bench/tmp>`，并同时设置环境变量 `FITNESSANALYZER_DATA_DIR` 双保险；**不会读写 `%APPDATA%\FitnessAnalyzer` 真实用户数据**。
- 工作目录为空的 `target/bench/cwd`，避免 `StoragePaths` 把仓库根目录的旧数据文件迁移进基准目录。
- 每次启动后读取 `data/<样本>/logs/app.log` 校验：日志必须记录隔离数据目录路径，且不得出现 `AppData/Roaming`；否则脚本立即中止。
- 只强杀脚本自己启动的进程（按 PID），不按进程名批量杀 `java.exe`，不会干扰用户已打开的 FitnessAnalyzer。
- 探针只通过应用现有 `storage`/`service` API 写入 SQLite（先由 `-Dfitnessanalyzer.dataDir` 指定的隔离目录）；不访问网络、不安装依赖。
- 脚本不执行 `git add/commit/push`，只读取 `git rev-parse` / `git status` 记录 commit 与脏文件数。

## 10. 本机实测样例（2026-11-29，默认参数）

环境：HP OMEN 16-wd0xxx / Windows 11 26100 / i7-13620H（10 核 16 线程）/ 31.7 GB / KINGSTON SNV2S1000G SSD / JDK 22.0.2 / 被测产物 `target/FitnessAnalyzer-3.0.jar`（SHA-256 `e4819db0…4a73bd`）/ commit `78e0921`（工作区 35 个文件改动中，测量开始时 CPU 负载 50%）。

| 指标 | n | P50 | P95 | min / max | 目标 | 判定 |
|---|---|---|---|---|---|---|
| 冷启动到主窗口可见 | 5 | 2743.3 ms | 2866.6 ms | 2580.5 / 2877.2 ms | ≤ 3000 ms | 通过 |
| 热启动到主窗口可见 | 5 | 2877.0 ms | 3242.5 ms | 2645.1 / 3332.0 ms | 记录项 | 记录 |
| saveSession（1 动作 30 组） | 30 | 8.9 ms | 9.8 ms | 7.9 / 10.3 ms | ≤ 150 ms | 通过 |
| 核心统计（500 session / 4500 组） | 30 | 2.6 ms | 4.7 ms | 1.7 / 7.7 ms | ≤ 500 ms | 通过 |
| 导航切换 | - | - | - | - | ≤ 300 ms | 未测量 |

统计拆分（P50 / P95）：e1RM 趋势 0.6 / 1.8 ms、趋势 Markdown 1.4 / 2.0 ms、周小结 0.6 / 0.8 ms。冷启动 P95 通过但接近 3s 门槛；同机 M0 记录的热启动 P50 为 1.53s，本次测量开始时 CPU 负载 50%（其他开发/代理进程在跑），启动类数值偏高，正式验收应在空闲机器复跑。

完整结果见脚本生成的 `target/bench/benchmark-latest.json` / `.md`（不入库，需在本机运行得到）。

## 11. 探针与维护说明

`scripts/bench/BenchProbe.java` 有三个模式（只通过 `-Dfitnessanalyzer.dataDir` 指向的隔离目录写 SQLite）：

| 模式 | 作用 | 输出 |
|---|---|---|
| `seed 500 9` | 生成热启动固定合成库：500 session × 3 动作 × 3 组 | 行数校验 JSON |
| `write 30 3 30` | 采样 `saveSession`（30 样本、3 预热、每样本 30 组） | 每样本毫秒数组 + 行数/回读校验 |
| `stats 30 3 500 9` | 采样核心统计（30 样本、3 预热、500 session / 4500 组） | 总耗时与拆分毫秒数组 |

手动运行探针（先 `javac` 到 `target/bench/classes`，classpath 用 `target/FitnessAnalyzer-3.0.jar` 与 `lib/javafx-sdk-21/lib`，只写隔离目录）：

```powershell
javac -encoding UTF-8 -cp target\FitnessAnalyzer-3.0.jar -d target\bench\classes scripts\bench\BenchProbe.java
java --module-path lib\javafx-sdk-21\lib --add-modules javafx.base -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 `
     -Dfitnessanalyzer.dataDir=%CD%\target\bench\data\manual -Djava.io.tmpdir=%CD%\target\bench\tmp `
     -cp "target\bench\classes;target\FitnessAnalyzer-3.0.jar" BenchProbe stats 5 1 500 9
```

维护约定：探针复用应用现有 storage/service API，schema 迁移一般不需要改探针；若 API 签名变化，同步 `BenchProbe.java` 并在本 README 与脚本的 Markdown 模板中更新口径。`scripts/bench/` 下只允许放脚本/探针/文档，不放编译产物（编译产物写 `target/bench/`）。

## 12. 依据文件

- `docs/3.0_M1_细化计划.md`（M1-11、§4 NFR-06 验收、§6 交付物）
- `docs/FitnessAnalyzer_3.0_产品与技术设计规范.md` §9 NFR-06 与性能验收方法
- `docs/3.0_M0_基线报告.md` §4（现有测量方法与未验证项）
- `AGENT.md` §2/§8/§9（命令、限制环境临时目录、验证清单）

## 13. 本目录文件

| 文件 | 说明 |
|---|---|
| `Measure-M1.ps1` | 一键测量主脚本（输出 JSON + Markdown 到 target/bench） |
| `BenchProbe.java` | 合成数据生成 + saveSession 采样 + 核心统计采样的 Java 探针 |
| `README.md` | 本文件 |

