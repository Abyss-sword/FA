# FitnessAnalyzer · Agent 工作指南

> 本文件面向在此仓库工作的 AI Agent（以及新加入的开发者）。
> 目标：**快速建立上下文、按项目既有约定改动、每次改动都可编译/可测试/可冒烟验证**。
>
> 最后更新：2026-12-07（3.5-R Beta 上线加速冲刺） · 对应 HEAD：以本地 git log 为准 · 测试数：1301（6 个按条件跳过）

---

## 0. UI 铁律（最高优先级，任何改动不得违反）

- **所有文字必须与所在背景保持高对比度**：禁止白底白字、浅底浅字、暗底暗字。
- 每轮 UI 修改必须在 **COOL_TONE / WARM_TONE / DAY_MODE / NIGHT_MODE** 四套主题下检查文字、输入框、表格、图表、对话框按钮。
- 新增颜色必须使用 `styles_redesign.css` 中的 `-theme-*` 语义 token，禁止在控件里写死浅色/深色文字。
- 对话框、表格、图表、WebView、RichTextPane 都属于 UI 范围，必须跟随主题。
- 按钮文字不得因布局过窄显示为 `...`；标准按钮最小宽度至少 90px。
- 报告/正文不得出现重复标题、重复训练名称；训练名称只能出现一次。

---

## 1. 项目一句话

**FitnessAnalyzer** 是一个 Windows / PC 端、**默认完全离线、单机**的健身训练分析桌面应用：
训练计划与记录、评分/疲劳/受伤风险分析、动作教学、饮食记录、趋势与进度照片、
综合报告与 AI 教练（用户自配 OpenAI 兼容 API）、本地备份与数据导入导出。

- 技术栈：Java 22 + JavaFX 21 + SQLite（sqlite-jdbc）+ Maven
- 构建产物：`target/FitnessAnalyzer-3.5.0.jar`（Fat JAR，运行时需 JavaFX `lib/javafx-sdk-21/lib`；版本由 `version.properties` 单一来源生成）
- 3.4-B：可选云账号已具备**可运行的真实认证链路**（自托管 Keycloak 本地开发环境 + 桌面 Authorization Code+PKCE S256 + Spring Boot/PostgreSQL Cloud Server MVP + Windows DPAPI 令牌存储）；云入口默认关闭/显式启用，生产 IdP/Cloud Server 尚未部署；云同步、健康数据上传、云备份、支付未实现
- 3.5-A：新增统一备份核心、客户端端到端加密（WMK/DEK/KeyEnvelope/恢复凭据）、Cloud Server backup 模块与账号中心云备份页；真实 Keycloak+PostgreSQL+Cloud Server 跨设备恢复联调通过；仍不做实时同步/原生移动端/支付/公开部署
- 3.5-B Lite（受控 Beta，默认关闭）：桌面发布训练日程、PWA 离线记录（稳定 UUID/日程来源/处方 revision/组级证据）、事务 Outbox+push/pull/cursor/ack/幂等收据、独立同步密钥（HKDF）、服务端仅密文、冲突保留双方、接收后重建分析缓存；官网 `/app/` 提供独立账号入口。真实三方 E2E 未做，`FA_SYNC_ENABLED=false` 默认关闭
- 3.5-R：A1 3.5 MSI/便携版与安装验收脚本、A2 云备份敏感数据排除与安全门禁、A3 可用官网+生产部署预演+资源清单、C 历史认证 E2E 按 DeviceSession 契约修复（21/21）
- 明确不做：健康平台对接、社交、在线计划库；移动端仅只读 PWA 与局域网 API，不做完整移动客户端

---

## 2. 仓库位置与常用命令

```powershell
# 仓库根
cd D:\Programs\FitnessAnalyzer

# 构建（推荐；本地仓库与镜像设置见 §2.1）
$env:JAVA_HOME='D:\Java\jdk-22'
$env:MAVEN_OPTS='-Duser.language=en -Duser.country=US'
mvn -B -s D:\Java\_m2settings.xml clean package

# 只跑测试
mvn -B -s D:\Java\_m2settings.xml test

# 启动应用（双击亦可；--console 用于看启动日志）
start-fa.bat
start-fa.bat --console

# 启动前/构建前：先杀掉旧实例，否则 target jar 会被占用导致 clean 失败
Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
  Where-Object { $_.CommandLine -like '*FitnessAnalyzer*' } |
  ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
```

**3.0 实施依据**：`docs/FitnessAnalyzer_3.0_产品与技术设计规范.md`；M0 产物见 `docs/3.0_M0_基线报告.md`、`docs/3.0_M0_基线数据清单.md`、`docs/3.0_M0_Gap分析.md`、`docs/3.0_M0_PiAgent_PoC报告.md`、`docs/3.0_M0_技术选型与ADR.md`；M1/M2/M3 验收结果见 `docs/3.0_M1_验收报告.md`、`docs/3.0_M2_验收报告.md`、`docs/3.0_M3_验收报告.md`；M4 Java 侧基础见 `docs/3.0_M4_验收报告.md`；M4.5 第一批/旧能力矩阵/Pi 最小闭环见 `docs/3.0_M4.5_验收报告.md`、`docs/3.0_M4.5_旧AI能力矩阵.md`、`docs/3.0_M4.5_Pi生产集成评估.md`（第三四批未完成，Pi 默认关闭）；M5 计划见 `docs/3.0_M5_细化计划.md`。Pi PoC 代码在 `poc/pi-sidecar/`（不参与 Maven 构建，`node_modules/`、`dist/`、`build/`、`work/` 均已忽略）。

### 2.1 Maven 本地仓库

当前会话在 `D:\Java\_m2repo` 维护本地仓库，配置在 `D:\Java\_m2settings.xml`（**不入库**）。
若文件不存在，可重建（网络可用时用阿里云镜像，比 Maven Central 稳定）：

```powershell
@'
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <localRepository>D:\Java\_m2repo</localRepository>
  <mirrors>
    <mirror>
      <id>aliyun-central</id><name>Aliyun Central</name><url>https://maven.aliyun.com/repository/central</url><mirrorOf>central</mirrorOf>
    </mirror>
  </mirrors>
</settings>
'@ | Set-Content -LiteralPath D:\Java\_m2settings.xml -Encoding utf8
```

### 2.2 测试与质量

- JUnit 5，共 **1301** 个测试（真实模型多工具测试需 `PI_SIDECAR_REAL_SMOKE=1`，默认跳过；干净克隆中 Pi 真实模块 1 项因缺 node_modules 跳过；真实备份 E2E 需 `FA_E2E=1` 且本地云环境已启动）；测试源码在 `test/`（不是 `src/test/java`）
- JaCoCo 报告：`target/site/jacoco/index.html`；构建带 **行覆盖率 ≥34%** 门槛（上一轮实测 65.14%；RC2 本轮未重跑报告）
- UI 冒烟测试 `test/ui/MainViewSmokeTest`：真实 JavaFX 工具包构造主界面；无显示环境会自动跳过
- 数据层集成测试使用真实临时 SQLite，见 `test/storage/StorageIntegrationTest`

---

## 3. 目录结构

```
D:\Programs\FitnessAnalyzer\
├─ src/                     # 主源码（非标准 Maven 布局，见 pom <sourceDirectory>src）
│  ├─ app/                  # Launcher（java -jar 引导）、MainApp（JavaFX 入口/装配）
│  ├─ ui/                   # 主窗口、对话框、表格/图表、样式
│  │  ├─ chart/             # 主题化图表组件
│  │  ├─ dashboard/         # 分析仪表盘
│  │  └─ styles*.css        # 基础 + 四套主题（cool/warm/day/night）
│  ├─ service/              # 业务服务（评估、训练、健康、AI、数据运维、系统）
│  ├─ storage/              # SQLite/文件持久化
│  ├─ model/                # 领域模型与枚举
│  ├─ report/               # 报告数据模型
│  └─ util/                 # 配置、i18n、日志、单位、主题、导出、窗口缩放
├─ test/                    # JUnit 测试（service/storage/ui/util）
├─ lib/                     # JavaFX SDK + sqlite-jdbc jar 副本（两者都不入库，路径需自备）
├─ target/                  # 构建产物（不入库）
├─ start-fa.bat             # 一键启动（推荐）
├─ run-fat-jar.bat          # 旧启动脚本
├─ jpackage-build.bat       # jpackage app-image 打包脚本
├─ action.md                # 动作库清单（1425 条/1149 个不同动作，ExerciseCatalog 的来源）
├─ README.md                 # 面向使用者的说明（功能/构建/数据位置）
├─ 提升清单.md               # 产品/工程路线图与交付进度
├─ 使用Fat JAR运行应用.md      # 运行说明
└─ AGENT.md                 # 本文件（Agent 指南 + 需求日志）
```

另有 Normify 架构图（由 `normify-gen` 生成，不在仓库内）：
`C:\Users\shenm\.dsh\profiles\desktop\normify-fitness-analyzer\normify.html`

---

## 4. 架构与关键类

分层：`app → ui → service → storage → model`；`util` 为横切基础设施；`report` 为报告模型。

| 层 | 关键类 | 职责 |
|----|--------|------|
| app | `app.MainApp` | 初始化数据目录/数据库、装配服务、构造 `MainView`、托盘/提醒、无边框窗口 |
| app | `app.Launcher` | Fat JAR 的 Main-Class，定位 JavaFX 后转交 `MainApp` |
| ui | `ui.MainView` | 主壳：顶部菜单/窗口控制、左侧操作栏、4 个主标签（计划/记录/训练分析/身体数据） |
| ui | `ui.TrainingCalendarDialog` / `TrendViewDialog` | 日历热力图、负荷曲线、e1RM/体成分趋势、进度照片 |
| ui | `ui.TrainingSessionDialog` / `LiveWorkoutDialog` | 训练录入、现场训练 + 组间休息计时 |
| ui | `ui.AiChatPanel` | AI 教练：多会话历史、DeepSeek 风格布局、固定指令、图片估餐、AI 操作执行（动作协议） |
| ui | `ui.AnalysisResultPane` / `RichTextPane` | 报告 WebView 渲染 / 轻量 Markdown 富文本 |
| ui | `ui.StyleSupport` / `CustomWindowSupport` / `DialogButtons` | 对话框无边框外观、主题化、本地化按钮 |
| service | `PlanScoringService` / `FatigueEstimator` / `ProgressAnalyzer` / `InjuryRiskAnalyzer` | 评分/疲劳/进度/风险 |
| service | `SmartCoachService` / `AiAnalysisService` / `AiChatService` | 离线周小结 / 单次 LLM 分析 / 多轮对话 |
| service | `PlanGenerator` / `TemplateManager` / `WeeklyPlanStore` | 计划生成、模板、周计划 |
| service | `BackupService` / `CsvService` / `WorkoutImportService` / `RecycleBinService` | 备份恢复、CSV、Strong/Hevy 导入、回收站 |
| storage | `Database` | 统一 SQLite 连接、PRAGMA、建表、`PRAGMA user_version` 迁移 |
| storage | `TrainingSessionStorage` / `DatabaseTrainingPlanStorage` / `FileTrainingPlanStorage` | 计划/会话持久化 |
| model | `TrainingPlan/Session/Record/Set/Exercise` | 核心训练模型 |
| util | `LanguageManager` / `Units` / `AppPreferences` / `StoragePaths` / `UIStyleManager` | i18n、单位、偏好、数据目录、主题 |

数据流：UI 只调用 service；storage 不依赖 UI；service 不直接依赖 UI（`TrayService` 等系统服务除外）。

---

## 5. 数据、配置与文件位置

| 内容 | 位置 |
|------|------|
| 默认数据目录 | `%APPDATA%\FitnessAnalyzer`（**仓库内不放运行数据**；不可写时回退到程序/工作目录并打印警告） |
| 覆盖 | `-Dfitnessanalyzer.dataDir=...` 或环境变量 `FITNESSANALYZER_DATA_DIR` |
| 数据库 | `<data>/fitness_analyzer.db`（SQLite，WAL） |
| 日志 | `<data>/logs/app.log` |
| 偏好 | `<data>/app_prefs.properties`（主题、语言、单位、AI、提醒、欢迎页等） |
| 备份 | `<data>/backups/*.zip` + 启动自动备份（保留 7 份） |
| 报告存档 | `<data>/reports/<plan>/*.md` |
| AI 对话 | `<data>/ai_chat/<plan>/<conversationId>.log` |
| 周计划/照片/更新清单 | `<data>/weekly_plans/`、`photos/`、`updates/version.txt` |

数据库表：`training_plan / training_session / training_record / training_set / body_data / diet_entry / diet_favorite / deleted_item / plan_set / planned_workout / workout_session_draft / profile / plan_version / cycle / recommendation / action_proposal / audit_event / migration_log / exercise / exercise_alias / exercise_muscle / exercise_alternative / exercise_guide`。
结构版本：`Database.SCHEMA_VERSION`（当前 **20**），通过 `PRAGMA user_version` 自动升级；v8+ 由 `storage/migration/MigrationRunner` 统一执行（迁移前一致性备份 → 演练 → 事务 → migration_log → 校验，失败回滚并保留备份）。
组级明细：`training_set` 存 warmup/rpe/rir/rest_seconds/failed + M1 的 client_id/state/revision/completed_at + M2 的 uuid；计划组存 `plan_set`。
v6–v7：旧 velocity 休息秒数搬到 `training_record.rest_seconds`；组/会话稳定字段与 `workout_session_draft` 在 v7。
v8（DB-01）：profile/默认档案、核心表 uuid/profile_id、计划版本快照、日程 uuid/快照/状态/revision、推荐/提案/审计表。
v9（EX-01）：动作库 exercise* 表、1154 内置动作种子、历史名称映射 exercise_id（置信度与原因写入迁移报告）。
v10（PH-01）：progress_photo 加密照片索引表（uuid/日期/视角/条件/加密路径/缩略图/摘要/软删）；照片文件 AES-256-GCM 存 `photos/vault/`。
v11（M4）：agent_memory 记忆表（profile/category/key 唯一、revision）。
v20（Beta）：`training_session.source_planned_date`（计划日期与实际训练日期分离）；重建 `planned_workout` 移除 v7 的 `UNIQUE(plan_name, workout_date)`，允许同日多条日程并保留 UUID/revision。

---

## 6. UI 约定（JavaFX）

1. **主窗口无边框**：`MainApp` 使用 `StageStyle.UNDECORATED`；顶部栏由 `MainView` 自绘：
   侧栏折叠按钮 + 菜单（文件/编辑/视图/帮助）+ 拖动区 + 最小化/最大化/关闭。
   拖动区双击最大化；`util.WindowResizeSupport` 提供四边/四角缩放。
2. **对话框**：统一调用 `StyleSupport.applyDialogStyles(dialog, ownerScene)`，
   按钮使用 `DialogButtons.close()`；不要自己造白底标题栏。
3. **长文本**：用 `RichTextPane`（WebView + markdown-lite），不要塞 `TextArea`。
4. **主题**：四套 CSS，夜间通过根节点 `.night-mode` 类生效；新增控件必须检查 day/night 两套配色。
   图表需显式处理 `.chart-plot-background`、`TitledPane`、`ScrollPane.viewport` 等，否则夜间白底。
5. **i18n**：所有用户可见文案进 `src/messages_zh_CN.properties` 与 `messages_en_US.properties`，键名保持对称；
   语言切换时 `MainView.refreshUI()` 会更新菜单/标签/分析页/AI 面板等，新增界面需在其中补更新逻辑。
6. **字体**：全局 UI 字体为 `util.AppFont.FAMILY`（本机优先 Noto Sans SC Medium，回退 Microsoft YaHei UI / Segoe UI Variable），CSS 统一用 `-fx-font-family: 'Noto Sans SC Medium'`；对话框/独立窗口通过 `AppFont.apply(...)` 显式设置。**WebView/报告 HTML 必须用 `'Microsoft YaHei UI','Segoe UI Variable','Segoe UI',sans-serif`**——JavaFX WebView 对系统 Noto Sans SC 渲染会乱码，禁止在 HTML 里使用。不要再硬编码旧字体列表或 emoji（Noto 无 emoji 字形，会显示成方框）。
7. **单位**：存储统一 kg/cm，界面按 `util.Units` 换算显示。
8. **无 emoji 图形**：JavaFX WebView 在 Windows 上可能把 emoji 渲染成 �，报告/详情用 ASCII 标记（如 `[PR]`）。
9. **刻度与层级（2026-12 收敛，写在 `styles_redesign.css`）**：
   - 字号只用 12 / 13 / 14 / 16 / 20 / 24 / 32；圆角只用 6 / 8 / 12 / 16；间距取 4 的倍数。
   - 卡片只用 1px 描边，不加投影；投影只留给浮层（对话框、弹出面板、提示条）。
   - 按钮三级：主 `button-primary`（每屏只放一个）、次 `button-default`（描边）、安静 `button-quiet`（纯文字）；危险操作用 `button-danger`（描边红）。`button-success/info/purple/warning` 是历史类名，现在分别等同主/次按钮，新代码不要再用。
   - 强调色只用在每屏唯一的主按钮和「已完成/当前」状态上。
10. **反馈方式**：成功用 `Toast.success`；可撤销的操作用 `Toast.showWithAction(…, 撤销)`，不再弹确认框；失败用 `Toast.error`；
    输入错误给出错的输入框加 `field-invalid` 并在旁边用 `field-error-text` 说明，不弹窗、不用提示条；只有撤销不了的操作才用模态确认。
11. **界面体检**：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-UiAudit.ps1`（先 `mvn package`）。
    在真实 JavaFX 工具包里逐语言 × 主题 × 页面（五个一级页的所有子页、专注训练、21 个常用弹窗）检查两件事：文字是否被截成省略号、文字与背景对比度是否低于 4.5:1；
    结果写到 `report.tsv` / `summary.txt` 并存一张快照。它查不了对齐、留白和整体观感，这些仍要人看快照。
12. **不要让标签被压窄**：放进 `HBox` 的 `Label`/`Button` 默认可以被压到显示省略号；固定文案的控件设 `setMinWidth(Region.USE_PREF_SIZE)`，一行放不下就用 `FlowPane` 换行。英文文案普遍比中文长，两种语言都要看。

---

## 7. 常见改动配方

### 7.1 新增一个业务功能
1. 在 `service/` 写纯逻辑类（可单元测试，不依赖 UI/DB 优先）；
2. 在 `test/service/` 写 JUnit 测试；
3. 如需界面：`ui/` 新增 Dialog/Panel，遵循 §6；数据存取走 `storage/`；
4. 两份 properties 补中英文；
5. 构建 + 测试 + 启动冒烟 + 本地提交。

### 7.2 修改数据库结构
- 在 `Database.createSchema` 增加 `CREATE TABLE/INDEX IF NOT EXISTS`；
- 修改 `Database.SCHEMA_VERSION`，v8+ 在 `storage/migration/Migrations` 追加 `Migration`（自动获得备份/演练/事务/日志/校验）；
- 新存储类在 `storage/`，异常统一 `StorageException`；
- 在 `StorageIntegrationTest` 用临时数据目录覆盖写入/读取/级联；
- 测试里使用 `StoragePaths.DATA_DIR_PROPERTY` + `StoragePaths.resetForTesting()` 隔离。

### 7.3 新增/调整分析板块
- 计算逻辑放 `service`，报告文本由 `MainView.composeTrainingReport` 统一拼装（框线格式，`ReportHtmlConverter` 依赖）；
- 报告板块勾选/时间范围在 `createReportView()`；新增板块需同步：
  - `cbXxx` 字段与勾选、`composeTrainingReport` 分支、`updateAnalysisTexts` 文案、i18n；
- 报告存档走 `ReportArchiveStore`，导出为 Markdown。

### 7.4 AI 相关
- 单次规则分析：`SmartCoachService`（离线，无 API 依赖）；
- 单次 LLM：`AiAnalysisService`；多轮对话：`AiChatService` + `AiChatPanel`；
- API 配置键在 `AiAnalysisService`（`ai.enabled/endpoint/apiKey/model`），**未配置时不得联网**；
- 对话/报告等运行时文件不可入库（见 `.gitignore`）。

---

### 7.5 AI 操作（Agent）
- 模型在回复末尾输出 ```json {"actions":[...]} ```，`AiAgentParser` 解析后由 `ui.AiAgentHandler`
  （MainView 实现）执行；支持 create_week_plan（含 plan 数组，按 AI 描述原样生成日程）/ record_diet / record_training / open_feature。
- 图片：`AiChatPanel` 的「+ → 图片估餐」会把图片压缩为 JPEG data URL 传给视觉模型；
  模型返回 record_diet 动作后直接写入饮食记录。
- 计划指令有本地兜底：即使模型没输出 JSON，识别到“安排训练计划”也会调用 PlanGenerator 生成。
- 新增动作时同步：AiAgentParser 测试、AiAgentHandler 接口、MainView 实现、协议提示词、i18n。
- 周计划会经 `PlannedWorkoutStore` 绑定具体日期，显示在「训练计划」页下方日程表与训练日历；
  日历蓝框=有计划、绿底=已训练，点击日期弹出 `DayPlanDialog` 同时展示计划与实际记录。

## 8. 已知坑（务必先看）

1. **构建前杀进程**：`target\FitnessAnalyzer-3.0.jar` 被运行中的应用占用时 `mvn clean` 失败。
2. **限制环境的临时目录**：SQLite 需要向 `java.io.tmpdir` 解压原生库；受限环境请 `-Djava.io.tmpdir=<可写目录>`；`start-fa.bat` 已自动使用项目内 `.runtime-tmp`。
3. **`showAndWait` 限制**：不能在 JavaFX 动画/布局回调里弹对话框（会抛 "showAndWait is not allowed during animation or layout processing"）；用 `Platform.runLater`。
4. **i18n 占位符**：含 `{0}` 的文案用 `MessageFormat` 或手写替换；`String.format` 只认 `%s/%d`。历史上出过 `{0}` 原样显示、`%d` 不替换的 bug。
5. **夜间白底**：新容器/图表/滚动面板默认可能是白色；补 night CSS，验证 `TitledPane`、`chart-plot-background`、`check-box/radio-button`。
6. **CSS 作用域**：`.night-mode.dialog-pane`（同一节点）与 `.night-mode .dialog-pane`（后代）不同，按实际类挂载位置选。
7. **样本数据库/偏好文件**：根目录的 `fitness_analyzer.db`、`app_prefs.properties`、`logs/` 是运行数据，已 gitignore，勿提交。
8. **本地提交**：本项目**只做本地 git commit，绝不 push / 不联网上传**；无 remote。
9. **JavaFX 模块**：运行需 `--module-path lib/javafx-sdk-21/lib --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base`；Fat JAR 通过 `Launcher` 或 `start-fa.bat` 自动处理。
10. **JVM 写不了 `%APPDATA%`（先查 JDK 目录的完整性标签）**：根因通常不是会话限制，而是 JDK 所在目录（如 `D:\Java`）被沙箱会话打上了 `Low Mandatory Level` 标签；`java.exe` 继承 Low 完整性级别后能读、写不了 Medium 级别的 `%APPDATA%`、`Documents` 等目录，`start-fa.bat` 于是弹出「程序启动失败：初始化数据库失败：...」（`app.lock`、数据库备份也一起失败，且 `logs/app.log` 写不进去）。诊断：`icacls D:\Java | Select-String Mandatory`（出现 `Low Mandatory Level` 即命中），或在 JVM 里跑 `whoami /groups` 看 `S-1-16-4096`。修复（管理员，只改环境不改代码）：`icacls "D:\Java" /setintegritylevel (OI)(CI)M`，重开终端后再启动即可。受限会话里做启动冒烟仍要显式指定 `-Dfitnessanalyzer.dataDir=target\<dir>` 与 `-Djava.io.tmpdir=target\<dir>`，两者都在工作区内；不要用真实数据目录跑测试。
11. **Maven 的 fork 异常退出（`The forked VM terminated without properly saying goodbye`）**：历史上出现时，根因是上面第 10 条的 JDK `Low Mandatory Level` 标签——fork 出的 JVM 写不了临时目录/用户目录。把 JDK 目录重设为 Medium 后，单条 `mvn -B -s D:\Java\_m2settings.xml clean package` 已实测通过（152 个测试 + JaCoCo 门槛，2026-11-29）。若仍遇到，再拆成 `mvn -q package -DskipTests` + `mvn test` 两步。
12. **没有 CI**：本仓库只做本地提交、无 remote，`.github/workflows` 已移除，示例流水线留在 `docs/ci-sample-build.yml`（不生效）。验证一律在本机跑 `mvn clean package`。
13. **测试隔离**：任何会调用 `AppPreferences`/`StoragePaths` 的 harness、mock API、截图脚本，必须显式设置临时数据目录（`-Dfitnessanalyzer.dataDir` 或隔离环境变量），否则可能覆盖真实 `app_prefs.properties` 里的 AI 接口配置；禁止在真实数据目录跑 mock 测试。
    - 2026-12-01 实测：`mvn test` 确实写过真实目录——很多测试在收尾时清掉 `fitnessanalyzer.dataDir`，之后没有自己设目录的测试类一碰语言/偏好就落到 `%APPDATA%\FitnessAnalyzer`，重写 `app_prefs.properties`，并触发启动备份把 7 份备份名额全部换成当次测试的副本。
    - 现在 `pom.xml` 给测试 JVM 设了兜底环境变量 `FITNESSANALYZER_DATA_DIR=target/test-data-default`（解析顺序：系统属性 → 环境变量 → `%APPDATA%`）。新测试仍应自己设目录；兜底只防漏网。从 IDE 直接跑单个测试不经过 surefire，没有这层兜底。

14. **jpackage 产物缺 JavaFX 原生库（RC3 实际踩中）**：用 `--module-path lib\javafx-sdk-21\lib` 打包时，
    jpackage 不会复制 `lib\javafx-sdk-21\bin` 下的 `prism_sw.dll`/`glass.dll` 等原生 DLL，
    安装后启动弹 `Failed to launch JVM`（stderr 为 `no suitable pipeline found`）。
    `jpackage-build.bat` / `build-exe.bat` 已补“构建后复制 DLL 到 runtime\bin”并在缺失时失败。
    打包验证必须真正启动 exe，不能只看 MSI 安装/卸载退出码。

---

## 9. 每次改动的最低验证清单

- [x] `mvn package` 成功，**1248** 个测试 0 失败（6 个按条件跳过）
- [ ] 涉及 UI：至少启动一次（`start-fa.bat`），检查 day/night 两套主题与中英文
- [ ] 涉及 UI 布局：跑界面体检（`scripts/ui/Run-UiAudit.ps1`，见 §6 第 9 条），TRUNCATED 与 LOW_CONTRAST 都应为 0；快照另需人看
- [ ] 涉及数据：确认数据目录读写、旧库可升级（`PRAGMA user_version`）
- [ ] 涉及打包：安装/解压产物后**实际启动 exe**，确认欢迎页/主窗口与 `logs\app.log`，不能只看退出码
- [ ] 更新 `提升清单.md`（如完成路线图条目）
- [ ] `git status` 干净后本地 commit（中文说明，建议列出变更点与验证结果）

---

## 10. 路线图状态（摘要）

已交付（3.5-R Beta 冲刺）：本地桌面 3.5 MSI/便携版与安装验收脚本（真实启动/工作流/重启证据）、云备份照片引用闭包与 42 表敏感数据矩阵 + 默认关闭门禁、官网下载/指南/更新记录/反馈/账号与部署预演、历史认证 E2E 按 DeviceSession 契约 21/21、3.5-B Lite 三端实现（默认关闭）。证据与门禁见 `docs/3.5-R_*`。
已交付（3.4-C Account Experience & Security Hardening）：账号认证/绑定/切换/归属转移分离与事务审计；真实 DeviceSession（IdP sid）与撤销终止刷新；账号中心/首启/冲突体验；官网 BFF 统一账号；DPAPI 常驻 worker 性能优化；生产化方案与 3.4 RC1 构建/安装验收。
已交付（3.4-B Cloud Identity & Authentication）：真实自托管 Keycloak 26 本地环境（MailHog 邮箱验证/重置、PostgreSQL）、桌面系统浏览器 Authorization Code+PKCE S256+state/nonce+loopback 与 issuer/aud/azp/签名/有效期/nonce 校验、刷新轮换/撤销/登出/离线状态、Windows DPAPI 令牌存储、Spring Boot 3.4.5 Cloud Server MVP（JWT 资源服务器、账号映射/资料、工作区注册/绑定/解绑、设备、权益、审计、Flyway/PostgreSQL、服务端所有权），真实两账号越权 403 与账号/工作区隔离 E2E；生产部署/云同步/支付仍为 Gap。
已交付（3.4-A Identity Foundation）：独立 identity.db（账号/工作区/绑定/设备/授权/迁移审计）、workspaces/<id> 独立业务库与照片/备份/Agent 记忆/草稿/缓存、旧 V20 安全迁移（一致性快照+完整性/逐表行数/文件清单、原库保留、幂等重试与回滚）、安全重启切换工作区、LAN 设备令牌绑定工作区、首启本地模式/工作区选择/账号中心 UI、cloud-server 架构/DB/REST/部署设计（未部署）；真实 OIDC/云同步为 3.4-B Gap。
已交付（3.3）：统一分析数据集硬化（受控快照/稳定 ID/身体/饮食/计划版本）、目标与 MAINTAIN 决策、力量 e1RM 与处方达成率、受约束提案安全、结果评价与生命周期调度、自适应工作区 UI。
已交付（3.3）：统一分析数据集硬化（受控快照/稳定 ID/身体/饮食/计划版本）、目标与 MAINTAIN 决策、力量 e1RM 与处方达成率、受约束提案安全、结果评价与生命周期调度、自适应工作区 UI。
已交付：动作教学（36 个动作要领）、内置动作库（1154 个动作，按部位/细分肌群/器械，含胸/背细分）、复用上次训练 + PR、现场训练/休息计时、规则化周小结、
饮食记录、用户自配 LLM 分析、单位系统、回收站、记录筛选、计划生成器 + 周计划、
e1RM/体成分趋势 + 进度照片、备份恢复 + CSV/Strong/Hevy 导入、训练日历 + 负荷/ACWR、
肌肉恢复热力图、托盘/提醒、本地版本检查、UI 冒烟 + JaCoCo 覆盖率门槛、无边框窗口 + 训练分析重构。

仍可继续：安装包签名（需证书）、更多语言（目前中/英）、无障碍深化、TestFX 正式接入等。

---

## 11. 给 Agent 的硬性规则

1. 改代码前先读相关文件与 i18n，不要凭记忆改；保持现有分层与命名。
2. 不修改与本任务无关的代码；不删除历史数据/文件；不引入新依赖（除非明确必要且说明理由）。
3. 用户可见文案必须中英同步；日期/单位走 `DateFormats` / `Units`。
4. 改完必须编译、跑测试、冒烟；不能只跑部分测试就宣布完成。
5. **绝不执行 `git push`、不上传任何内容到远程**；只在本地提交。
6. 不提交 `target/`、`lib/javafx-sdk-21/`、数据库/日志/截图/运行时数据目录。
7. 遇到受限环境（临时目录不可写、Maven 仓库缺失）先按 §2/§8 处理，不要静默跳过验证。
8. 不确定产品决策时，优先保持与 `提升清单.md` 的范围边界一致（PC 离线单机版）。
9. **用户每提出新的项目要求，先追加到 §12 需求记录（日期 + 需求摘要），再开始实现；完成后更新状态与提交号。**

---

---

## 12. 需求记录（需求日志）

> **规则**：用户每提出新的项目要求，先在本节追加一条（日期 + 需求摘要），再开始实现；完成后把状态更新为“已完成”并补提交号。
> 本节第一条即 2026-11-07 的“改名并要求记录需求”指令，往后所有项目要求都按此维护。
>
> 文件名统一为 **`AGENT.md`**（大写）。Windows 文件系统大小写不敏感，重命名需用两次 `git mv` 规避缓存。

| 日期 | 需求 | 状态 / 提交 |
|---|---|---|
| 2026-11-07 | 将 `agent.md` 改为 `AGENT.md` 并更新；之后每提出项目要求都记录在本文件，本要求自身也加入 | 已完成（本次提交） |
| 2026-11-07 | 回溯：无边框自绘顶栏、训练分析页重构、AI 对话与报告存档 | 已交付 · `f43cb88` |
| 2026-11-07 | 回溯：英文 AI 界面、侧边栏品牌、报告配置可收起/紧凑 | 已交付 · `145290e`、`2dd2f53` |
| 2026-11-07 | 回溯：AI 思考中提示、历史会话自由切换、英文历史标题 | 已交付 · `281ce84` |
| 2026-11-07 | 回溯：AI Markdown 渲染（不显示 * #）、训练报告去 # 编号 | 已交付 · `899dba1` |
| 2026-11-07 | 回溯：全局字体 Noto Sans SC Medium + WebView 中文乱码修复 | 已交付 · `f173bdb`、`295d888` |
| 2026-11-07 | 回溯：AI 操作接管（计划/饮食/训练/打开功能、图片估餐） | 已交付 · `55a01d1` |
| 2026-11-07 | 回溯：生成计划日程化，训练计划页展示日程；日历融合计划与记录、点击日期看当日详情 | 已交付 · `e54513d` |
| 2026-11-07 | 修复训练日历点击某天报“操作失败”：DayPlanDialog 用 %.1f 格式化 int 重量导致异常 | 已完成 · `f48a41e` |
| 2026-11-07 | 训练计划页支持上下滚动、训练日程栏加大，日程行双击查看当日训练计划/实际记录 | 已完成 · 本次提交 |
| 2026-11-07 | 修复 AI 文字计划与训练日程不一致：create_week_plan 增加 plan 数组，按 AI 给出的日期/动作原样创建日程 | 已完成 · 本次提交 |
| 2026-11-07 | 训练日程/AI 计划补充组数、次数、重量：协议与日程模型增加 weight，日程与当日详情显示“N组×M次 · XX kg · RPE” | 已完成 · 本次提交 |
| 2026-11-07 | “饮食记录”改名为“饮食”，饮食弹窗拆为“饮食记录/饮食安排”两页；安排支持按日期/餐次添加、删除、记录为已吃 | 已完成 · 本次提交 |
| 2026-11-07 | AI 饮食安排：聊天上下文补全当前训练计划与训练日程；新增 plan_diet 动作；修复饮食请求误触发“已生成训练计划” | 已完成 · 本次提交 |
| 2026-11-07 | 修复 AI 请求失败显示 null：异常无 message 时显示异常类型并记录堆栈；清理被本地 mock 测试覆盖的 AI 配置 | 已完成 · 本次提交 |
| 2026-11-07 | 修复右键托盘菜单中文显示为方框：改用 JavaFX ContextMenu（应用字体）替代 Windows AWT 原生菜单 | 已完成 · 本次提交 |
| 2026-11-07 | 修复 AI 请求 StackOverflowError：改用 SimpleJson 解析 API 响应，移除长响应会爆栈的正则提取 | 已完成 · 本次提交 |
| 2026-11-08 | 按外部评估优先修数据可靠性：启动加载已保存计划/不因动作缺失丢记录；完整备份补齐日程/饮食/AI对话/报告/模板等并排除 API Key | 已完成 · 本次提交 |
| 2026-11-08 | 重量精度：训练组/记录改用小数 kg，数据库、文件序列化、输入表、实时训练、导入导出、单位换算全部支持 2.5kg，并兼容旧整数数据 | 已完成 · 本次提交 |
| 2026-11-08 | 现场训练闭环初版：今日计划带入、上次成绩预填、每组草稿自动保存/恢复、保存成功后清草稿 | 已完成 · 本次提交 |
| 2026-11-08 | 现场训练收尾：撤销上一组、训练量/计划完成度汇总、加宽对话框修复控件截断 | 已完成 · 本次提交 |
| 2026-11-08 | 新增「今日」首页：今日训练计划、开始/继续训练、本周统计、最近训练与快捷操作；主界面默认进入今日页 | 已完成 · 本次提交 |
| 2026-11-08 | 一级导航收敛为 今日/训练/饮食/进展/教练；训练页内嵌计划与记录子页，新增饮食概览页 | 已完成 · 本次提交 |
| 2026-11-08 | 首次启动向导：目标/每周天数/经验/单位 4 项设置后自动生成第一份计划与训练日程；已有计划自动跳过 | 已完成 · 本次提交 |
| 2026-11-08 | AI 操作执行前预览确认 + 撤销上次操作；API Key 迁移到 AES-GCM 凭据存储并兼容旧明文迁移 | 已完成 · 本次提交 |
| 2026-11-08 | 架构收敛：AI 操作执行器从 MainView 拆出；训练日程/饮食安排迁移 SQLite，旧 TSV 自动迁移并实测 3 日程/7 动作/12 饮食安排 | 已完成 · 本次提交 |
| 2026-11-08 | 训练计划定义/动作库写入 SQLite：启动优先数据库读取，旧 training_plans.dat 自动迁移，计划保存写穿数据库；实测 13 个动作迁移成功 | 已完成 · 本次提交 |
| 2026-11-08 | AI 对话与周计划迁移 SQLite：ai_conversation/ai_message/weekly_plan 表；旧 ai_chat/*.log、weekly_plans/*.md 自动迁移并改名 .migrated | 已完成 · 本次提交 |
| 2026-11-08 | 自定义模板迁移 SQLite：template/template_exercise 表，旧 templates.dat 自动迁移；模板增删改查全部数据库化 | 已完成 · 本次提交 |
| 2026-11-08 | 综合报告生成从 MainView 抽为 TrainingReportComposer：筛选计划/时间范围、按板块组合报告文本 | 已完成 · 本次提交 |
| 2026-11-08 | AI 历史会话支持重命名/删除，AI 消息支持右键复制/删除；移除按钮中无法显示的表情前缀 | 已完成 · 本次提交 |
| 2026-11-08 | 2026 视觉重构：安静训练工作台方向；今日页重排+最近训练；侧栏分组、一级下划线导航、训练表格对齐/操作分层、AI 历史与输入区、暗色弹窗统一 | 已完成 · 本次提交 |
| 2026-11-08 | 主题系统回炉：四套主题改成语义 token（冷蓝/暖棕/纸感白昼/中性夜），修复冷/暖/白昼同质化；重做欢迎页、设置弹窗与主题预览色块 | 已完成 · 本次提交 |
| 2026-11-08 | 修复欢迎页无法关闭：为 Dialog 保留隐藏 ButtonType，内容底部提供明确的「关闭 / 开始使用」；关闭链路实测通过 | 已完成 · 本次提交 |
| 2026-11-08 | 欢迎页只保留「开始使用」；冷色调/暖色调整体提亮，与黑夜模式拉开明度差；设置色块同步 | 已完成 · 本次提交 |
| 2026-11-08 | 修复设置弹窗暗色主题文字/输入框仍是浅色旧样式：提高对话框根选择器优先级，统一输入框、下拉框、单选与滚动区 | 已完成 · 本次提交 |
| 2026-11-08 | 修复 Alert 标准按钮被压成省略号：本地化时把按钮最小宽度设为文本首选宽度 | 已完成 · 本次提交 |
| 2026-11-08 | 修复综合报告页看不清：Report TitledPane/复选/日期跟随主题；AnalysisResultPane WebView 初始/加载/报告 HTML 支持四主题 | 已完成 · 本次提交 |
| 2026-11-08 | 修复查看报告报 util/ReportHtmlConverter：报告 HTML 转换失败时捕获 LinkageError 并回退纯文本报告，避免未捕获异常弹窗 | 已完成 · 本次提交 |
| 2026-11-08 | 日历显示每日饮食安排并在日详情中查看饮食计划/记录；修复日历日期错位；提升禁用日期与身体数据标签对比度；对话框按钮最小宽度 90 | 已完成 · 本次提交 |
| 2026-11-08 | 欢迎页正文恢复旧版「我们都需要健康」文案；修复白昼模式顶栏菜单 hover 文字消失，统一菜单文字主题色 | 已完成 · 本次提交 |
| 2026-11-08 | 欢迎页改为启动时单独显示（关闭后才显示主窗口，欢迎页开启时不再弹首次设置）；报告版式重做、去重训练名称/标题并把元信息收进页头 | 已完成 · 本次提交 |
| 2026-11-08 | 顶栏/欢迎页应用图标；身体对比去 emoji/框线；身体页和历史弹窗可滚动；图表日期轴与主题化；存档表格高对比；报告强度标题；显式数据目录不迁移旧库 | 已完成 · 本次提交 |
| 2026-11-08 | 存档报告统一用报告渲染器（去框线/符号、现代卡片版式）并可滚动；综合报告页外层可滚动；白昼模式设为默认主题 | 已完成 · 本次提交 |
| 2026-11-08 | 欢迎页去掉副文案/图标下方文字并缩小卡片；无边框窗口支持边缘拉伸；设置各页独立滚动；饮食当天/7天详情窗口；报告自动高度+外层滚动；术语解释改点击浮层；报告信息更密集 | 已完成 · 本次提交 |
| 2026-11-08 | 报告滚轮转交外层页面并加宽滚动条；说明性内容改为正文内关键词点击浮层；合并无标题板块、减少行分隔，让同板块内容聚在一起 | 已完成 · 本次提交 |
| 2026-11-08 | 托盘图标改用应用图标，缩放为 32px 并在加载失败时回退文字图标 | 已完成 · 本次提交 |
| 2026-11-08 | 关闭窗口行为可选最小化托盘/退出（默认托盘）；饮食记录增加餐次字段与旧库迁移、餐次输入/列/排序，移除删除按钮改为单击行弹出查看/删除 | 已完成 · 本次提交 |
| 2026-11-08 | AI 对话「+」可引用训练计划/训练记录/饮食记录/饮食安排；操作指南隐藏内层 WebView 滚动条；API Key 显示/隐藏开关；托盘右键菜单改方形背景去白角 | 已完成 · 本次提交 |
| 2026-11-08 | 稳定性收尾：草稿仅在数据库提交成功后清除；AI 撤销按新增 ID 删除，空训练会话同步删库并刷新界面；欢迎页后接首次设置；Today 800×600 纵向卡片+滚动；计划完成率按动作匹配并区分额外组 | 已完成 · 本次提交 |
| 2026-11-08 | AI 引用改为可多选具体训练/饮食/安排条目；饮食今日汇总改用 MessageFormat 并拆为两行布局，详情按钮和文案不再被截断 | 已完成 · 本次提交 |
| 2026-11-08 | 欢迎页图标缩至 34px、去掉 84px 背景块，与右侧两行标题正文视觉同高 | 已完成 · 本次提交 |
| 2026-11-08 | 操作指南 RichTextPane 自动高度并转交滚轮到外层设置页，移除内层滚动，内外层统一为一条滚动 | 已完成 · 本次提交 |
| 2026-11-08 | 报告「什么是伤害风险」等标题型说明段落也纳入术语折叠，正文不再显示解释段落 | 已完成 · 本次提交 |
| 2026-11-08 | 报告改为按主题独立卡片：独立标题条、边框、左侧强调线、卡片间距与轻阴影，板块区分更鲜明 | 已完成 · 本次提交 |
| 2026-11-08 | 报告生成器清理子报告框线/重复标题，按顶部板块成卡；训练建议固定排在报告最后 | 已完成 · 本次提交 |
| 2026-11-08 | 报告板块标题升级为 18px 加粗标题条，卡片间距 20px、独立边框/阴影/左侧强调线，深浅主题均强化板块分隔 | 已完成 · 本次提交 |
| 2026-11-08 | 修复报告只显示综合评分：板块分隔符改为单个顶层分隔，避免后续子标题被误判为独立板块；恢复 7 个顶部板块卡片 | 已完成 · 本次提交 |
| 2026-11-08 | 新增单实例锁，关闭到托盘后重复启动不再叠加托盘图标；托盘左键单击恢复主窗口并取消最小化 | 已完成 · 本次提交 |
| 2026-11-08 | 修复周小结被并入训练强度卡片：标题识别加入「小结」；周小结占位符改用 MessageFormat 正常填充 | 已完成 · 本次提交 |
| 2026-11-08 | Today 宽屏两栏改为等宽自适应，避免今日计划卡片过长、本周卡片固定过窄 | 已完成 · 本次提交 |
| 2026-11-08 | 移除弹窗重复关闭按钮：有底部标准按钮时不再显示标题栏 ×；ContextMenu/MenuButton/托盘菜单 popup 场景设透明，去圆角白角 | 已完成 · 本次提交 |
| 2026-11-08 | 计划页「查看详情」改「自由创建」；训练记录弹窗支持动作库选择/自定义动作、组别/完成情况列、添加/删除组、详情收起 | 已完成 · 本次提交 |
| 2026-11-08 | 训练记录支持标题：TrainingSession/DB schema v3/存储读写/添加编辑弹窗标题输入，记录表新增标题列 | 已完成 · 本次提交 |
| 2026-11-09 | 身体历史选择弹窗移除小详情区，改为单击/悬停提示「双击可查看详情」，双击打开完整详情窗口 | 已完成 · 本次提交 |
| 2026-11-09 | 身体数据页当前/目标左右分栏；BodyDataFormat 标题改用 MessageFormat，移除 {0} 原样显示 | 已完成 · 本次提交 |
| 2026-11-09 | 动作库升级：内置胸部动作目录、按肌群横向分栏/器械分组卡片展示、动作卡片双栏详情；动作管理改为卡片网格 | 已完成 · 本次提交 |
| 2026-11-09 | 动作库胸部增加三角展开「上胸/中下胸」细分，默认全部胸部；选择细分后按区域过滤动作卡片 | 已完成 · 本次提交 |
| 2026-11-09 | 胸部小三角移入胸部选项框内；细分区域条挂在胸部容器下，展开不再被 ScrollPane 固定高度裁掉 | 已完成 · 本次提交 |
| 2026-11-09 | 胸部细分三角改为 12×12 纯文字按钮，移除按钮底色/内边距，不超出一个字大小 | 已完成 · 本次提交 |
| 2026-11-09 | 训练记录/现场训练/动作管理/计划详情打开时同步 Seed 最新动作库，确保计划和记录中的动作选择器一致 | 已完成 · 本次提交 |
| 2026-11-09 | 动作选择器统一使用 ExerciseCatalog.displayList：内置最新动作排在列表最前，避免新增动作被旧动作挤出可见区域 | 已完成 · 本次提交 |
| 2026-11-09 | 训练记录添加动作、计划自由创建改用完整动作库界面：肌群/胸部细分/器械卡片/自定义动作，支持单选框选与多选 | 已完成 · 本次提交 |
| 2026-11-09 | 训练记录动作头部改 FlowPane 防文字截断；自由创建计划显示已选动作卡片、支持移除，未命名自动用「我的计划N」 | 已完成 · 本次提交 |
| 2026-11-09 | 自由创建计划窗口重排为与添加训练记录一致：计划名称、训练动作列表、动作卡片（动作选择/要领/删除/展开）、添加动作 | 已完成 · 本次提交 |
| 2026-11-09 | 自由创建计划直接复用 TrainingSessionDialog（planMode）：标题/日期/动作卡片/RPE/组表格/添加组/删除组/删除动作与添加训练记录完全一致 | 已完成 · 本次提交 |
| 2026-11-09 | 训练记录/自由创建动作列表默认空；收起按钮改为动作行末尾 12×12 小三角，展开▴/收起▾ | 已完成 · 本次提交 |
| 2026-11-09 | 计划详情不再注入整套动作库/伪造 3×10×0 参数，按实际计划动作展示；计划模式跳过 0 次数组避免未捕获异常；MainApp 异常弹窗套用样式 | 已完成 · 本次提交 |
| 2026-11-09 | TrainingPlan/FileTrainingPlanStorage 增加计划默认组数据；自由创建保存组数，计划详情展示每组次数/重量 | 已完成 · 本次提交 |
| 2026-11-09 | 计划详情无组数据时显示明确空状态，不再留白；旧计划需重新创建才能写入组数据 | 已完成 · 本次提交 |
| 2026-11-09 | 创建计划默认空动作列表；动作下拉支持搜索；计划详情增加「编辑计划」，复用同窗口修改动作/组数据并写回 | 已完成 · 本次提交 |
| 2026-11-09 | 编辑空组计划时用 TrainingRecord.forPlanning 允许空组，修复「训练组列表不能为空」；编辑按钮加宽到 120 避免省略号 | 已完成 · 本次提交 |
| 2026-11-09 | 编辑计划允许修改名称：TrainingPlan.rename、文件改名删旧、数据库 renamePlan；名称重复会提示 | 已完成 · 本次提交 |
| 2026-11-09 | 动作搜索改为独立搜索框过滤下拉，不再让 ComboBox 可编辑，修复 String→Exercise ClassCastException；动作要领改用当前 Exercise | 已完成 · 本次提交 |
| 2026-11-09 | 搜索框移入动作下拉条：可编辑 ComboBox + StringConverter 过滤，保持值为 Exercise，避免 CastException | 已完成 · 本次提交 |
| 2026-11-09 | 新增 ExerciseSearchBox：展开下拉第一行是搜索栏，下面动作列表；动作要领按钮定宽 100 不再省略 | 已完成 · 本次提交 |
| 2026-11-09 | 搜索下拉三角缩到 12×12 文字；popup 宽度绑定动作框宽度；动作要领按钮 120 宽，动作框收窄 | 已完成 · 本次提交 |
| 2026-11-09 | 编辑已有计划时不再 ensureSeeded，避免整套动作库被预填进训练动作列表 | 已完成 · 本次提交 |
| 2026-11-09 | 训练日程增加编辑/删除：表头按钮+右键菜单，编辑焦点与动作组数据写回 PlannedWorkoutStore，删除前确认 | 已完成 · 本次提交 |
| 2026-11-09 | 现场训练/日程编辑的动作选择统一为 ExerciseSearchBox 搜索下拉；日程编辑行改 FlowPane 自动换行，消除省略号 | 已完成 · 本次提交 |
| 2026-11-09 | 「添加动作」统一打开完整动作库：日程编辑、模板自定义动作；日程编辑默认不再自动塞入第一个动作 | 已完成 · 本次提交 |
| 2026-11-09 | 日程编辑删除键改为动作行末尾 12×12「×」，HBox 布局 + spacer 推到最右，不再换行 | 已完成 · 本次提交 |
| 2026-11-09 | 训练日程支持名称：PlannedWorkout(name)、DB v4 master 迁移、编辑名称输入、日程表名称列；行内控件收窄保证 × 可见 | 已完成 · 本次提交 |
| 2026-11-07 | 饮食安排支持双击查看详情、按日期筛选（默认按日期升序）；饮食记录页可上下滚动并增加日期查询/今天按钮 | 已完成 · 本次提交 |
| 2026-11-10 | 计划由用户编辑、日程由 AI 安排：AI 只写日程且上下文带上计划组数据；组上可记热身/RPE/RIR/休息/失败；休息独立字段；计划定义只写 SQLite；动作库覆盖各肌群；设置中展示分析前提 | 已完成 · `323ec0e` |
| 2026-11-15 | 动作库按胸部的形式增加子部位和器械分组，收纳截图里能辨认的背部动作（上斜方、竖脊肌） | 已完成 · `323ec0e`。其余截图宽仅 43–129 像素，动作名无法辨认 |
| 2026-11-27 | 重新整理、评估：复核构建/测试/覆盖率与目录结构；中英文案去重对齐；运行时偏好与重复 jar 移出版本控制；文档同步实测状态；归档构建目录内的审查产物 | 已完成 · `b07780e` |
| 2026-11-27 | UX 改进批次（评审清单 1–13）：窗口按钮对比度、重写应用内指南、记忆窗口/页签、今日页去重、内容区定宽、按钮层级、训练页表格、Toast、饮食内联录入、进展内嵌图表、教练默认报告、训练记录抽屉、键盘流 | 已完成 · `f883a5b` `df98b56` `f540e8e` |
| 2026-11-27 | 按评估结论依次完成 P0–P8：数据目录固定到 %APPDATA% 并迁移现有数据、拆分 MainView、计划存储收敛 SQLite、velocity→rest_seconds 迁移、重写 README、i18n 对称性测试、提升覆盖率、日志统一、处置失效 CI | 已完成 · `7e9e5f4` `30a64f5` `c235c0a` `f0b24cd` `d188ad2` `cff3b3b` `2d71ac3` `dc7d6a3` `2d7e75f` |
| 2026-11-29 | 修复双击 `start-fa.bat` 启动报错：JDK 目录（`D:\Java`）残留 `Low Mandatory Level` 完整性标签，JVM 以低完整性级别运行、写不了 `%APPDATA%`，数据库初始化失败；已把该目录重设为 Medium 完整性级别，并去掉脚本首行 UTF-8 BOM（消除 `'@echo' 不是内部或外部命令` 报错），文档同步修正旧仓库路径与排障说明 | 已完成 · 本次提交 |

| 2026-11-29 | 启动 3.0 的 M0：按 `docs/FitnessAnalyzer_3.0_产品与技术设计规范.md` 建立基线、Gap Analysis、修复现场训练交替动作撤销不一致（FIX-01）、Pi Agent Sidecar 独立 PoC、ADR/集成方案与 M1 细化；渐进式重构，保留现有功能与用户数据 | 已完成 · `0e5d70d`（规范）`5b69fb5`（FIX-01）`6938d5c`（基线）`93f90e3`（Pi PoC）`7a16a56`（Gap/ADR/M1）；环境修复 `a6a38b1` |

| 2026-11-29 | 完成 3.0 M1「体验核心」：DS-01 设计 token/6 组件、UX-01 今日任务驾驶舱与首启三路、TR-02 专注训练工作区（schema v7 + TrainingApplicationService 薄层 + 草稿恢复）、NU-01 饮食快速录入（份量/最近常吃/复制/完整性）、M1-07 RPE 诚实性、M1-11 基准脚本、M1-12 验收报告；保留旧 LiveWorkoutDialog 回退 | 已完成 · `2cdc399` `982bdb6` `a37b3cd` `b9870f8` `0a72364` `c3404ec` + 验收报告提交 |

| 2026-11-29 | 完成 3.0 M2「领域与决策」：DB-01 迁移 runner/v8+稳定 ID+计划版本/日程快照/推荐提案审计表、EX-01 动作库标准化（稳定 exerciseId/别名/追踪类型/多对多肌群/旧数据映射）、TR-01 周期计划（快照/多周生成/复制周/移动日/替换动作/未来生效）、ALG-01~03（Metric/Feature/Decision/Recommendation 分层、训练量/e1RM/PR/剂量/频率/遵从度、进阶规则、负荷恢复诚实化）、提案-确认-应用-审计闭环 + 教练建议/周期计划 UI；E2E-05/07/08 与旧数据一致、决策可追溯 | 已完成 · `9ec0db0` `488577d` `da5b970` `ddbf0e3` + 验收报告提交 |

| 2026-11-30 | M2 收尾（无需人工项）：新写入 `exercise_id` 接线（计划/训练记录，未知动作注册确定性 USER 动作，迁移校验通过）、迁移备份轮换（保留 5 份、失败备份保留）、教练建议 UI 交互测试（生成/忽略真实点击且不写业务数据）、导航切换基准（P50 5.69ms / P95 34.32ms）；其余人工项见 M2 验收报告 §9.2 | 已完成 · `dc79303` |

| 2026-11-30 | 完成 3.0 M3「营养与体型」：ALG-04 动态营养（TDEE 候选择/门槛/平滑/调整上限/安全边界）、ALG-05 周报与个人基线/周期复盘、AN-01 深度分析五视图（来源可查/缺失不虚构/缓存失效/分页/导出）、PH-01 加密照片库与 schema v10、SVG 人体肌群图与深度分析/照片 UI 接线；未做周报/营养目标 UI 与部分 i18n，已在验收报告 §3 明示 | 已完成 · `b8c0fd5` `cc14ff5` `982f3c1` `63d6da6` + 验收报告提交 |

| 2026-11-30 | M3 收口（周报/营养目标 UI + 深度分析与照片 i18n，197 个对称 key）与 M4 Agent Java 侧基础：AgentEvent/Gateway/Policy/ToolRegistry/ContextBuilder/MemoryService + schema v11、离线运行时、取消/预算/审计、提案-确认闭环；Pi 生产接入未实现、Agent UI 未接线 | 已完成 · `31d966b` `f502370` |

| 2026-11-30 | M4 Agent 对话 UI 接线（cda4835）：教练页 Agent 子页事件流/外发预览/停止重试/提案确认/记忆管理；旧 AI 保留回退；全量 593/593 绿 | 已完成 |

| 2026-11-30 | M4.5 第一批：多轮历史/runId-conversationId/外发 fail-closed/会话存储稳定 id+损坏保护+备份+旧 AI 能力矩阵；真实模型 smoke 与 UI 预览点击未复测；Pi/第三四批未开始 | 进行中 · `b4ff7c2` `529d499` `5e8c0c1` |

| 2026-12-01 | 界面与交互改进（三批全做）：①交互——专注训练回车完成一组并自动跳到下一组、当前组突出、大号休息倒计时、输入错误就地提示；提示条区分成功/出错并支持「撤销」；饮食删除改为可撤销；训练日程空状态给出按钮；修复今日页「安排本周训练」按钮无响应。②视觉——字号/圆角收敛到 token 刻度、卡片去投影、按钮收成主/次/安静三级，进展页改为指标卡 + 体重折线。③结构——侧栏入口归到各自页面，教练页隐藏内部运行时名称 | 已完成 · 本次提交。验证：708 测试 0 失败、行覆盖 63.07%；界面体检改前至少 36 处截断 / 162 处低对比度，改后均为 0；打包后启动冒烟通过。未做：人眼逐页看快照 |

| 2026-12-02 | 按用户 P0/P1 清单推进：先修「提案创建成功状态误报」——离线教练只要算出了调整方案就宣称提案已创建，现改为以工具结果（成功/失败/是否等待确认）为准，并补回归测试；其余 P0 需用户/设备/付费授权，P1 语义理解模块另列 | 已完成 P0-1 · 本次提交 |

| 2026-12-02 | 建立独立语义理解模块（时间语义/意图/动作实体）：新增 `agent/understanding`（TimeRange、TimeExpressionParser、IntentClassifier、ExerciseEntityExtractor、QueryUnderstanding），离线运行时改为消费结构化意图与时间区间；“接下来几天怎么排”“平时习惯什么时候练”“上次训练”不再靠散落关键词；同时修正 Benchmark 日期确定性（种子改为今天起每 7 天、V2-35/36/37 改稳定 0 标记、H-02 采用 30 天事实） | 已完成 · 本次提交。V2 44/44、Holdout 17/17（原 13/17） |

| 2026-12-02 | 安装 RC3 并按 P0 验收：实测 RC3（3.0.0）MSI/便携包缺 JavaFX 原生库、启动即 `Failed to launch JVM`；修复 `jpackage-build.bat`/`build-exe.bat` 补复制 `lib/javafx-sdk-21/bin/*.dll` 到镜像 `runtime/bin`，重建 3.0.1 并完成卸载旧版→干净安装→启动/便携包验证，发布 `dist/release-3.0-rc3.1` | 已完成 · 本次提交。RC3 目录保留但标记不可分发 |

| 2026-12-02 | Online / Pi V2.1 实测（用户授权 5 元，deepseek-flash 空闲时段）：Online 0/44 是运行时无工具循环的架构结论，不可当模型能力；Pi 25/44（工具有效 33/44、证据 42/44、权限 6/6），Holdout 9/17；失败集中在工具参数非法、授权窗口越界、循环超时与窗口口径差异；成本估算 1.5–2 元 | 已完成 · 本次提交。报告 `docs/3.0_M6_Online_Pi_V2.1评测报告.md` |

| 2026-12-02 | 3.1 证据真实性与结构化 Claim 校验：新增 `agent/evidence`（StructuredClaim/ClaimCheck/ClaimValidator），评测任务支持 `claims`（工具+字段+值+证据），提案创建校验 `fromWeightKg` 与日程实际重量一致；V2 44/44、Holdout v1 17/17（含 claims） | 已完成 · 本次提交。文档 `docs/3.1_证据与Claim校验.md` |

| 2026-12-02 | 3.1 进阶引擎个体化参数：新增 `ProgressionParameterResolver`（经验/目标/负荷 → 步长、规则、RIR 门槛），接入建议协调器、离线运行时与渐进超负荷 Skill；无档案保持原默认；6 项单元测试通过 | 已完成 · 本次提交。文档 `docs/3.1_进阶参数个体化.md` |

| 2026-12-02 | 3.1 扩充独立保留集：新增 `agent-eval/holdout-v2.json`（20 运行时 + 3 权限，来自真实口语变体与 Pi 失败模式），建立真实用户任务收集流程与脱敏模板；Offline 20/20、权限 3/3；全量 738 测试 0 失败 | 已完成 · 本次提交。文档 `docs/3.1_真实用户任务收集.md`、`agent-eval/README.md` |

| 2026-12-02 | 3.1 统一认知层：新增 `TimeIntentParser`/`QueryType`/`TimeIntent` 区分区间/事件/比较/未知，"上次训练"不再压成 7 天；新增 `QueryArgs` 统一 trainingHistory/diet/body/analysis 参数；`TaskComplexityClassifier` + `RuntimeRoutingPolicy`；`ContextBuilder` 输出共享语义/授权/工具规则；Offline V2 44/44、H1 17/17、H2 20/20 | 已完成 · 本次提交。文档 `docs/3.1_统一认知架构.md`；付费运行时未复测 |
| 2026-12-02 | 3.1 Agent Harness：`OpenAiCompatibleRuntime` 增加受控 Function Calling 循环（`ToolSchemas`/`OnlineToolClient`），工具调用仍走网关授权/预算/审计；usage 分项（输入/输出/缓存/总）、未知 usage 不按 0、运行级 token 预算 fail-closed；Pi 增加重复工具调用第 3 次拒绝与上下文参数/授权提示；`OnlineToolLoopTest` 5 项通过 | 已完成 · 本次提交。未调用真实付费模型（无新授权） |
| 2026-12-02 | 3.1 专业智能：新增 `TrainingGoal`（训练目标与营养目标分离，支持减脂期维持力量），档案字段/持久化/对话框接入；`ProgressionParameterResolver` 支持目标/器械/最小增量/历史 RIR/周期阶段，移除"高级 ≥80kg → 5kg"推断；ALG-02 升 v2；测试 6 项 + 引擎 22 项通过 | 已完成 · 本次提交。器械/周期真实数据源仍未接入（当前多为 null/名称启发式） |
| 2026-12-02 | 3.1 证据与 Claim 生产化：`EvidenceVerifier` 解析 session/diet/body/planned/memory 到真实 DB（兼容 ISO/epoch 毫秒/UUID）；`ClaimValidator` 改为工具级证据池并新增 `EVIDENCE_NOT_FOUND`；`AnswerClaimProtocol` 接入在线工具循环（剥离 claims 块、逐条校验、回答一致性，默认告警、`agent.claims.enforce=true` 才失败）；提案当前重量未知直接 CONFLICT；负例 4 类通过 | 已完成 · 本次提交。Pi 未接 claims；生产默认非强制 |
| 2026-12-02 | 3.1 发布验收：新增 `verify-install.ps1`（MSI 哈希→静默安装→JavaFX DLL→启动→欢迎页→业务 Tab→训练工作流→DB 日志）与 `verify-portable.ps1`（用户目录解压→启动→Tab→清理），本机均通过；新增 `write-build-info.ps1` 写入 Git SHA/构建时间/Java 版本/逐件 SHA-256 并接入 `assemble-release.ps1`；RC3 标记撤回不删除；`.oil-ui/` 已检查并加入 .gitignore | 已完成 · 本次提交。验收对象是 3.0.1，不是重新打包的 3.1；真实用户 0 |

| 2026-12-02 | 3.1 付费复测（用户本轮明确授权）：修复 DeepSeek 422 的 messages/tools 双重数组、weekly_review schema 枚举错误、模型时间参数未规范化（新增 `ToolArgumentResolver`）、memory category schema；Online V2 38/44、H1 13/17、H2 15/20；Pi V2 33/44、H1 11/17、H2 13/20；证据有效率 100%、权限 6/6；估算费用约 3–7 元 | 已完成 · 本次提交。付费调用已停止；真实用户仍为 0 |

| 2026-12-02 | 3.1 付费缺陷修复：Online 必调工具缺失重试（RequiredToolPolicy）、schedule_query 返回动作重量、提案协议；Pi 工具 args 兼容对象/字符串、windowDays 小数串、metric 别名、动作别名大小写；定向付费复测 Online V2-19/39/43 通过、Pi V2-03/08 通过（V2-34 任务表述歧义） | 已完成 · 本次提交。759 测试通过；付费调用已停止 |

| 2026-12-02 | 3.1 Release Hardening：Claim 声明后强制校验；Online/Pi 必调工具未成功不发 DONE；QueryArgs 合并保留合法筛选并支持比较窗口；AUTO 路由接入网关且付费需显式开关；器械库/周期数据接入进阶；普通查询裁剪工具 schema + 工具结果 6000 字符上限；构建 3.1 RC1（f25775f）并通过 MSI/便携验收 | 已完成 · 本次提交。jpackage runtime 重建受 msvcp140 AccessDenied 限制，复用 RC3.1 runtime + 3.1 JAR |

| 2026-12-04 | 3.3 自适应智能硬化（基线 `5ae6e8a`）：A 数据安全（替换 Java 反序列化、快照原子/版本/Schema/大小/计数校验、稳定 ID 与缓存签名、UUID 回填备份与隔离演练、数据集覆盖计划版本/动作 ID/身体/饮食）；B 目标与专业决策（GoalState 数值/单位/范围/最小有意义变化/达成状态、MAINTAIN 独立判断、力量 e1RM 与处方达成率、策略上限/置信/护栏/冷却进入决策与提案、决策事件证据与版本）；C 结果闭环（原决策窗口与目标版本、七类结果状态、WAIT/COLLECT 不生成虚假评价、数据不足不标完成、历史结果约束后续策略、应用内生命周期调度）；D 提案安全（决策/目标/证据关联、归属/revision/策略校验、审计与实际结果一致、反向提案）；E 自适应 UI 产品化（目标进度/策略/建议/历史/结果工作区、选择器与单位输入、修复 refresh 清空详情）；F 合成纵向场景、负向测试、UI 截图、全量回归、迁移验收与 3.3 候选构建 | 已完成 · `7472cfd`。首轮验证：915 测试 0 失败（2 跳过）、行覆盖 65.07%；数据安全 71/71、提案安全 21/21、合成纵向 13/13、v15 迁移 4/4、UI smoke 1/1、UI 截图 15 张 BLANK=0；候选 `dist/release-3.3` |

| 2026-12-05 | 3.3 RC4 Hotfix 生产接线：日程表/今日页开始训练把唯一选中日程的 workoutUuid+revision 经 FocusWorkoutView/WorkoutSessionModel/草稿传到 TrainingSession；自由训练为空；历史编辑/API 同步保留来源；Outcome 缺 revision/其他日程/动作变体不再算目标执行，earliest 只取目标组；ProposalService.apply 与处方快照同事务，缺有效组数/次数回滚且不默认 1组1次；生产模型集成测试+安装 smoke（计划→日程→组级训练→保存→重载 source→Outcome→报告→重开） | 完成 · 本次提交。核心 937+Pi8=945 测试 0 失败（核心 2 跳过） |
| 2026-12-05 | 3.3 RC4 最终验收：A 训练会话持久化 sourceWorkoutUuid/sourcePrescriptionRevision，提案应用冻结处方快照（日期/revision/动作ID/重量/组数/次数区间），Outcome 仅按稳定关联匹配，缺关联 UNVERIFIED，后续修改日程不影响评价；B 真实执行时间、POSTPONED/DELAYED/CANCELLED 生命周期、14 天执行宽限、手动时间/来源/数值/样本校验、器械增量只向下取整；C 工具契约测试更名、修复 97/100 矛盾、实际 Offline Runtime 自然语言 6 类任务独立评分、Pi mock 8/8、Online mock 未授权不跑；D 安装后创建计划/训练/保存/报告/自适应查询/重开 smoke、v18→v19 副本迁移、全量 931+Pi8=939 测试 0 失败、MSI/portable 重建 | 完成 · 本次提交。安装验收在默认路径和隔离数据库完成，源数据未修改 |
| 2026-12-05 | 3.3 Beta 入口补丁（基线 `c1d9bc0`）：A 训练入口一致性——新增 `WorkoutLaunchContext` 携带用户实际选中的 `ScheduledWorkout`（UUID/revision/计划日期/处方 JSON）与实际训练日期，日程表/今日页/旧 LiveWorkoutDialog 回退全部接线；同日多条日程显式选择；计划日期与实际训练日期分开显示/保存；B 会话与证据——clientId 幂等、按来源独立会话、同日多会话全量加载与按身份删除（schema v20 `source_planned_date`，重建 planned_workout 移除日期唯一约束），日程编辑保留 UUID；C 快照/移动端——ALREADY_APPLIED 不再用当前日程补造历史快照，缺快照标 UNVERIFIED；移动端按 workoutId/revision 绑定计划日期，同日处方要求显式选择，PWA 增加选择器；D 真实 JavaFX GUI 验收 3 项（非今日日程、同日两条日程+自由训练、草稿切换恢复）并修复保存/退出被二次确认拦截的真实缺陷 | 完成 · 本次提交。核心全量 956 测试 0 失败（2 跳过）；真实 JavaFX GUI 验收 3/3；候选包 `dist/release-3.3-beta` |
| 2026-12-05 | 3.3 RC3 执行证据与安装修复：A SQLite/jpackage 根因（全局 TEMP 残留 DLL 锁定）→ 应用私有 tmp，MSI 默认路径安装/真实 GUI/隔离 DB/tmp/重启/卸载/portable 实测；B 严格执行六状态（稳定日程/应用时间/处方版本/动作/重量/有效组/执行时间，同名其他日程/应用前/重量偏离不算执行）；C 决策/应用/首次执行时间分列 + 首次执行后重建窗口 + 手动样本独立 + minimumSamples(metricId) + 不足目标 UNKNOWN（v18）；D 推荐值为上限、仅允许下调一个器械增量，75kg 无依据负例拒绝；E Adaptive Agent Benchmark offline 8/8 + Pi mock 8/8；F 核心 923 + 真实库副本 1 + Pi 8 = 932 测试 0 失败，MSI/portable 重建 | 完成 · 本次提交。安装验收在当前 Windows 用户会话完成，源数据未修改；制品 `dist/release-3.3-rc3` |
| 2026-12-05 | 3.3 RC2 专业闭环：P0-1 建议参数/允许范围；P0-2 提案绑定目标动作/日程；P0-3 复用 ProgressionEngine 生成实际负荷；P0-4 验证真实训练执行；P0-5 手动/自动 Outcome 统一；P1-6 目标达成与干预改善拆分（v17）；P1-7 adaptive_status；P1-8 首屏+时间线；P1-9 RC2 安装包与迁移 | 完成（安装后启动待干净机复验）· 本次提交。验证：核心 917 + Pi 8 = 925 测试 0 失败（2 跳过）；UI 15/15 截图非空白；v17 迁移 4/4；MSI/便携包已构建 |

| 2026-12-04 | 3.3 硬化第二轮复核：①删除无专业依据的提案旁路（建议/Agent 路径必须回读 ACTIVE recommendation 并校验证据/主题，LEGACY 仅读历史；离线运行时/协调器/AgentTools 全接线）；②结果评价使用决策时的指标范围快照（v16 `metric_scope`/`expected_scope`，目标改 scope 后旧结果仍按原范围，旧行为空回退标 LEGACY_SCOPE_FALLBACK）；③补对应负向/纵向测试、v16 迁移验收、全量回归与候选重建 | 已完成 · 本次提交。验证：核心 910 + Pi 8 = 918 测试 0 失败（2 跳过），行覆盖 65.14%；ProposalSafety 23/23、OutcomeScope 1/1、v15+v16 迁移 4/4；候选重建于 dist/release-3.3 |

| 2026-12-05 | 3.3 Beta 会话身份兼容补丁（基线 `e381df5`）：旧业务调用路径迁移到 V20 会话身份规则——P0：历史记录编辑按 uuid/clientId 原位更新（改期保留来源/sourcePlannedDate/实际时间/组级证据，单事务不合并、不重复）、回收站恢复保留原始身份、导入不向已绑定日程会话追加未知来源数据；P1：同日不同 clientId 移动端同步不再日期冲突、today 聚合全部会话、旧 Agent/回滚/日程路径身份化；附回归、GUI 专项与 Beta 制品验收；修复回收站训练删除捕获缺失；全量 980 测试 0 失败（2 跳过），真实 JavaFX 编辑三来源会话通过，Beta 制品重建并完成隔离启动与 Rc4Smoke create/verify | 完成 · 本次提交。候选包 `dist/release-3.3-beta-session-identity` |

| 2026-12-05 | 3.4-A 身份与云基础（基线 `7fbbbb6`）：Local-first + Optional Cloud Account；新增独立 identity.db 与 AccountIdentity/LocalWorkspace/WorkspaceRegistry/WorkspaceContext/DeviceIdentity/AuthenticationService/AccountBindingService/EntitlementService；旧 V20 数据经 VACUUM INTO+完整性/逐表行数/文件清单校验迁移到独立工作区（保留原库/备份、幂等、失败回滚）；工作区拥有独立业务库/照片/备份/Agent 记忆/草稿/缓存；安全重启切换并绑定 LAN 设备令牌；首启本地模式/工作区选择/账号中心 UI；cloud-server 设计（OIDC+PKCE、PostgreSQL、REST、部署，不部署）；双工作区隔离与迁移/失败恢复验收 | 完成 · 本次提交。验证：全量 1200 测试 0 失败（4 跳过）；identity/迁移/切换/隔离/离线 22 项、API 工作区 8 项、UI 入口 7 项；真实 MainApp 冒烟：全新数据根首启显示「本地模式与工作区」，旧 V20 数据根自动迁移（源库 SHA-256 不变、迁移记录 VERIFIED、目标 schema v20、欢迎窗口）；3.3 制品与源码基线 `7fbbbb6` 保留；交付《3.4 用户账号与云服务产品技术设计规范 v1.0》、cloud-server 设计（未部署）、下一阶段 Gap 分析、实现与迁移报告 |

| 2026-12-05 | 3.4-B 云身份与认证（基线 `3bbf631`）：A 修复身份基础——工作区 PROVISIONING/MIGRATING/VERIFIED/FAILED 生命周期、未验证禁止激活、RUNNING/FAILED 启动恢复、真进程边界切换与单实例锁顺序、迁移故障注入（杀进程/DB已复制文件未复制）、路径/孤儿/回退与本地绑定恢复；B 自托管 Keycloak 26 本地环境（MailHog SMTP、PostgreSQL 便携）与 OIDC ADR，桌面系统浏览器 Authorization Code+PKCE S256+state/nonce+loopback，issuer/audience/签名/有效期/nonce 严格校验；C cloud-server Spring Boot MVP（JWT 资源服务器、账号映射/资料、工作区注册绑定解绑、设备、权益、审计、Flyway/PostgreSQL、服务端所有权）；D Windows 安全凭据存储（令牌不落配置/identity.db/日志/备份）、刷新轮换/登出撤销/状态机、云故障不阻塞本地；E 真实本地 IdP+Cloud Server 端到端、两账号越权与账号切换隔离、全量回归、3.4 候选制品与 Gap | 完成 · 本次提交。验证：全量 `mvn clean package` 1169 tests / 0 failures / 0 errors / 3 skipped；真实 Keycloak 集成 5/5；Cloud Server 单测+集成 38/38、运行期 23 项 curl PASS；真实 E2E 12/12（注册→邮箱验证→PKCE→账号/工作区/设备/权益→刷新→撤销→登出→离线→两账号 403→账号切换隔离）；Windows DPAPI 15/15；A 故障注入 48 项；3.4 候选制品 `dist/release-3.4-dev`（jar/MSI/portable/SHA，应用镜像首启冒烟通过，未签名） |

| 2026-12-06 | 3.4-C 账号体验与安全硬化（基线 `e415893`）：A 登录/工作区绑定/切换/归属转移分离，修复登录 B 自动解绑 A，未绑定须显式确认、已绑定他人保留并引导新工作区，绑定/解绑事务+审计，不自动上传；B 真实 DeviceSession（设备身份/IdP sid/云端授权），幂等登记，撤销终止真实会话/刷新，多设备/跨账号/离线/过期/刷新竞争负向测试，区分 LAN 配对令牌/云设备会话/OIDC 令牌；C 首启/本地/注册/登录/切换/退出与账号中心信息层级、资料/设备安全/数据隐私/权益/服务，DPAPI 性能，四主题中英 800×600/高DPI 截图审查；D 官网保留设计资产，独立 web OAuth client+BFF 安全 Cookie，注册/登录/资料/设备/登出本地联调，不公开部署；E 生产化最小方案（HTTPS/邮件/密钥/备份/限流/审计/隐私/注销），关闭开发 direct grants/邮件信任；F 真实系统浏览器、两账号、多设备、撤销、离线、官网/桌面互通验收，干净提交构建 3.4 RC1、源码来源/SHA256/独立 Windows 安装升级验收。保留 3.3/3.4-dev 制品，不写真实数据、不付费、不公开部署 | 完成 · 本次提交。验证：全量 1200 tests / 0 failures / 0 errors / 4 skipped；真实外部 Chrome E2E 14/14（两账号/多设备/撤销/离线/官网桌面同账号）；官网 BFF 64/64；Cloud Server 设备会话真实集成 9/9；DPAPI 23/23（热路径 2–22ms）；账号归属 27 项；四主题中英 800×600/高 DPI 51 张截图；RC1 从干净提交 c46e16a 构建（3.4.1-rc1，jar/MSI/portable/source + BUILD_INFO/SHA），临时 Windows 用户 3.4.0-dev→3.4.1 升级、数据保留、jar hash 一致、卸载干净，隔离数据目录首启通过；制品未签名 |

| 2026-12-06 | 3.4-D 生产可用性收尾（基线 `5b77c28`）：A 设备会话——`IdpSession` 带 issuer，实例校验 issuer/subject/sid 三元组，`fa_idp_session_guard` 记 sid 永久墓碑（撤销 sid 不能换 deviceKey 再登记），本地拒绝先提交再走 Keycloak 撤销 outbox（REVOKING + 指数退避重试 + 收敛 REVOKED），全端点先校验 sid 完整性/墓碑/账号级登出栅栏；B 工作区归属——新增 `cloud_workspace_ownership` 并回填历史事件，云端归属属于他人时禁止本地跨账号转移（`CLOUD_OWNERSHIP_TRANSFER_UNAVAILABLE`/`OWNER_AUTHORIZATION_REQUIRED`），保留未绑定空间自主绑定；C 账号体验——首启改为“登录/注册 + 直接开始使用”，账号中心改 6 段分区导航、内部状态只进“高级详情”，修复 800×600 分区导航横向截断与首启内容不居中；D 官网/BFF——服务端会话（空闲/绝对过期、LRU 容量、登出与刷新竞争、敏感清除）、账号注销/元数据导出/全部会话退出/当前设备退出、真实隐私说明，注销不动本地训练数据；E 生产化——`deploy/production` 可复现编排（PostgreSQL TLS+SCRAM、Keycloak 生产 realm、Cloud prod 启动校验、BFF、nginx 仅绑回环、备份加密与恢复、健康/告警、镜像 digest 锁定、默认关闭 direct grants/MailHog/不安全 HTTP）；F 验收——Cloud Server 74/0/0（11 跳过）、账号中心/首启 UI 10/10、BFF 会话 4/4、生产配置 2/2、桌面全量 1201（失败均为沙箱禁子进程管道/`%APPDATA%` 不可写，另修 3 个过期 UI 断言），26 张 800×600 真实窗口截图重拍并逐张审查。未做：真实 Docker/域名/TLS/邮件/签名环境验证、干净提交重建 RC2、真实浏览器 E2E 复跑；准入清单见 `docs/3.4-D_生产上线准入清单.md`（结论：未通过，等待外部资源） | 完成 · `c60e4cc` |
| 2026-12-06 | 落地 3.4-D 并重建 RC2（承接 codex 未完成项）：把工作树未提交的 3.4-D 实现整理成 `c60e4cc`（A–E 功能）与 `9ba1ce0`（800×600 导航截断/首启居中修复、交付文档、过期 UI 断言）两个提交（父 `5b77c28`）；从 `9ba1ce0` 干净树构建 3.4.2-rc2（jar 19,422,651 B、source 51,519,058 B、BUILD_INFO、SHA256SUMS），复跑 Cloud Server 74/0/0/11、账号 UI 10/10、BFF 4/4、生产配置 2/2、桌面全量 1201（8F/24E/9S，全部为沙箱子进程/未入库二进制限制），并用隔离数据目录启动 RC2、截图首启页；app-image/MSI/portable 因沙箱 `Files.isWritable()` 恒 false 未生成，已给出正常主机补齐命令 | 完成 · `9ba1ce0`；制品 `dist/release-3.4-rc2` |

| 2026-12-07 | 3.5-A 加密云备份基础（基线 `c212ec04`）：统一备份核心（VACUUM INTO 一致快照/表级范围过滤/版本化 FABK-1 容器/完整性校验/暂存恢复/旧 ZIP 受控导入）；客户端端到端加密（每工作区 WMK + 独立 DEK + KeyEnvelope + 128-bit 恢复凭据 + DPAPI 本地保护 + 照片密钥容器内迁移 + 轮换/撤销）；Cloud Server Flyway V5 七表与 12 条备份/信封/配额路径（OWNER+DeviceSession+CLOUD_BACKUP 门禁、对象存储抽象、幂等/断点/配额 CAS/保留策略/孤立对象清理/注销与解绑删除联动）；账号中心第 7 个云备份 Tab（启用/范围/恢复凭据/手动备份/进度取消/历史/恢复预览/恢复新空间/删除/容量与策略）；版本单一来源修复 AppInfo 3.3.0；真实 Keycloak+PostgreSQL+Cloud Server+LocalFileBackupObjectStore 跨设备恢复 E2E、安全负例、四主题中英 UI 截图、候选制品与 3.5-B Gap | 已完成 · `f80597d`。验证：桌面全量 1248 tests / 0F / 0E / 6 skipped、行覆盖 66.78%；Cloud Server 默认 119 tests / 0F/0E/12 skipped，FA_CLOUD_IT=1 119/0F/0E/0 skipped；真实备份恢复 E2E 1/1（A 上传→B 错凭据失败→正确凭据解密→恢复新空间→训练/饮食/身体/决策/照片一致；跨账号/撤销设备/幂等/非法清单/解绑清理）；真实 JavaFX 云备份页 4 主题 × 中英 × 顶/底/整页 24 张截图 PROBLEMS=0；隔离数据目录 Fat JAR 启动冒烟通过；候选制品 `dist/release-3.5-a`（portable 结构检查通过，宿主策略阻止实际启动，见制品记录） |

| 2026-12-07 | FA Beta 上线加速冲刺（基线 `5153697`）：A1 复用 3.4-Q 打包方案产出最新 3.5 MSI+独立便携版并做真实启动/工作区/记录/保存/报告/关闭重启验证与统一 SHA-256；A2 云备份敏感数据排除核查（全表/序列化/回收站/审计/照片引用闭包）与撤销设备/跨账号/容量竞争/删除任务验证，未过门禁默认关闭；A3 基于 website/website-server 交付可实际使用官网（介绍/真实下载/安装指南/更新记录/账号/隐私/反馈）与 deploy/production 隔离预演（HTTPS 反代/SMTP/DB 备份恢复/限流/健康检查）+ 最小生产资源清单；B 并行 3.5-B Lite（桌面发布日程、移动端离线会话+稳定 UUID/日程来源/处方 revision/组级证据、事务 Outbox+push/pull/cursor/ack/幂等收据、独立同步密钥、服务端仅密文、UUID 独立与冲突保留双方、接收后重建分析缓存、PWA 独立账号与恢复同步），不做全实体同步/复杂合并/多人/记忆/原生 App/支付；C 独立 worktree+契约集成、受影响测试与专项测试、修复历史认证 E2E 与 DeviceSession 契约不一致且不跳过；D 按本地桌面/账号服务/加密云备份/实时同步分设 GO/NO-GO，未过功能保持关闭，邀请制 Beta | 已完成（A2/A3/B/C 合并；A1 制品见 `dist/release-3.5-beta` 与 `docs/3.5-R_A1_制品与安装验收.md`）。证据：`docs/3.5-R_D_发布门禁.md`、`3.5-R_A2_云备份安全审计.md`、`3.5-R_A3_部署预演证据.md`、`3.5-R_B_实现进展与门禁.md`、`3.5-R_C_认证E2E契约修复.md`；契约 `2923216` |

*如命令/路径与实际环境不一致，以仓库当前 pom.xml、`start-fa.bat` 和实际目录为准。*
