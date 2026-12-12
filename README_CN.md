# FitnessAnalyzer

[English](README.md)

> **版本 3.5.0 — Beta（邀请制）** · Windows 10/11 x64 · 本地优先的桌面应用  
> **开发状态：当前为未开发完成的半成品，后续将持续升级完善。**  
> **专有软件，非开源。** 源代码仅用于评估、审计与可复现构建验证。

FitnessAnalyzer 是一款面向力量训练记录与分析的 Windows 桌面应用，提供训练计划编排、训练执行记录、饮食记录、身体数据追踪、趋势分析与教练建议。核心数据保存在本地 SQLite 数据库中，全部核心流程可在离线状态下完成。账号登录、客户端加密云备份与受控跨设备同步均为可选能力，默认关闭，须显式启用。

## 产品状态

| 项目 | 当前状态 |
|------|----------|
| 发布通道 | 3.5.0 Beta，邀请制 |
| 支持平台 | Windows 10/11 x64 桌面端 |
| 交付形态 | MSI 安装包、便携版 ZIP、可执行 Fat JAR、源码归档 |
| 核心可用性 | 默认完全离线，无遥测 |
| 可选服务 | 账号登录、端到端加密云备份、受控 Beta 同步——默认关闭 |
| 打包说明 | Beta 安装包未做代码签名，SmartScreen 可能提示警告 |

## 核心能力

### 训练

- 自由创建与编辑训练计划，支持每组重量、次数、RPE/RIR、休息、热身与失败标记；可从模板创建，并将计划发布为不可变版本快照。
- 按日期安排训练日程，日历区分“已安排”与“已训练”；4/8/12 周周期计划可在写入前预览冲突。
- 现场训练模式按回车记录一组，自动开始组间休息并跳转至下一组；输入错误就地提示，草稿自动保存并恢复。
- 内置 1,154 个动作的稳定 ID、别名、追踪类型与多对多肌群映射；36 个核心动作提供文字要领。
- 训练历史、个人纪录识别、复用上次训练、回收站软删除与撤销。

### 饮食

- 食物与餐次记录，包含热量与三大营养素；支持常吃食物、页内快速录入与删除后撤销。
- 按日期与餐次安排饮食，支持一键标记为已吃。
- 当日汇总与近 7 天趋势。

### 进展与分析

- 体重、体脂、围度等身体指标卡，展示当前值、距目标差值与较上次变化；体重折线展示最近 30 次记录。
- 进度照片、体成分趋势、e1RM 与负荷趋势。
- 7 天急性负荷 / 28 天周均负荷与 ACWR、肌群恢复热力图，以及可自选板块并导出为 Markdown 的结构化训练报告。

### 教练

- 规则化周小结，不依赖任何外部 API。
- 可解释训练建议，包含结论、理由、证据、置信档与算法版本；采纳须二次确认并单事务写入，拒绝不改动任何训练或日程数据。
- 自适应目标管理支持数值、单位、范围、最小有意义变化与达成状态；力量目标使用同动作 e1RM 与处方达成率，而非总训练量。约束策略限制变化上限、置信要求、护栏与冷却期。
- 可选 AI 分析支持任意用户自备的 OpenAI 兼容接口，提供多会话、训练/饮食数据引用与图片估餐。AI 只能写入未来日程，不能修改既有计划；未配置凭据时不会产生任何网络请求。

### 隐私与可选云能力

- 本地备份与导入支持 CSV、Strong、Hevy 格式。
- 加密云备份使用工作区级包装密钥与数据加密密钥、AES-256-GCM 分块加密，以及独立于账号密码的恢复凭据。恢复默认创建新工作区；覆盖须确认、预先备份并安全重启。
- 受控 Beta 同步将桌面日程发布到 PWA 伴侣端。移动端可离线记录，携带稳定 UUID、日程来源、处方 revision 与组级证据；联网后经事务 Outbox 同步，冲突保留双方记录。同步默认关闭（`FA_SYNC_ENABLED=false`），仅面向授权测试账号。

## 技术架构

分层：`app → ui → application → service → storage → model`。`domain` 与 `intelligence` 承载纯领域模型与计算，`util` 提供横切基础设施。

| 目录 | 职责 |
|------|------|
| `src/app` | JavaFX 入口、启动引导、单实例锁与应用装配 |
| `src/ui` | 主壳、页面、对话框、图表、主题与国际化 |
| `src/application` | 训练事务服务、计划版本、周期计划、提案确认与审计 |
| `src/service` | 评分、疲劳、进步、风险、强度、报告、AI、备份与导入 |
| `src/domain`、`src/intelligence` | 稳定标识、指标信封、训练量/e1RM/PR、剂量、频率、进阶决策 |
| `src/storage` | SQLite 持久化、迁移 runner 与仓储 |
| `src/model` | 训练计划、会话、记录、组、身体数据与饮食模型 |
| `src/util` | 路径、日志、i18n、单位、主题、字体、导出与 HTML 转换 |
| `test` | JUnit 5 测试，含 JavaFX 冒烟与迁移测试 |

## 运行要求

| 项目 | 要求 |
|------|------|
| 操作系统 | Windows 10 或 11 |
| JDK | 22 |
| JavaFX | 21 SDK，解压至 `lib/javafx-sdk-21/`（不入库） |
| 构建工具 | Maven 3.6 或更高版本 |
| 可选打包 | 完整 JDK 与写权限；MSI 生成另需 WiX Toolset |

## 构建与运行

```powershell
$env:JAVA_HOME = '<JDK22_HOME>'
$env:MAVEN_OPTS = '-Duser.language=en -Duser.country=US'

# 如需自定义 Maven 配置，追加 -s <settings.xml>。
mvn -B clean package

# 启动应用；--console 用于查看启动日志。
.\start-fa.bat --console
```

构建产物为 `target/FitnessAnalyzer-3.5.0.jar`。直接运行 Fat JAR：

```powershell
java --module-path lib\javafx-sdk-21\lib `
     --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base `
     -jar target\FitnessAnalyzer-3.5.0.jar
```

生成可双击运行的 Windows 可执行程序请执行 `build-exe.bat`，输出位于 `dist/FitnessAnalyzer/FitnessAnalyzer.exe`。

## 数据存储与隐私

| 内容 | 位置 |
|------|------|
| 数据目录 | `%APPDATA%\FitnessAnalyzer` |
| 覆盖方式 | `-Dfitnessanalyzer.dataDir=<目录>` 或环境变量 `FITNESSANALYZER_DATA_DIR` |
| 数据库 | `<data>\fitness_analyzer.db`（SQLite，WAL，`PRAGMA user_version` 迁移） |
| 日志 | `<data>\logs\app.log` |
| 偏好与凭据 | `<data>\app_prefs.properties`、`<data>\ai_credential.dat`（AES-GCM 加密） |
| 备份 | `<data>\backup\*.zip` 与数据库快照（保留 7 份） |
| 报告归档 | `<data>\reports\<计划>\*.md` |

仓库中不放任何运行数据。旧版本遗留在工作目录的数据会在启动时复制到数据目录，原文件改名为 `*.migrated` 保留。

## 测试与质量

- `test/` 下为 JUnit 5 测试；上次记录共 1,301 个用例，其中 6 个按条件跳过。
- 打包阶段执行 JaCoCo 行覆盖率 34% 门槛；报告位于 `target/site/jacoco/index.html`。
- `scripts/ui/Run-UiAudit.ps1` 在真实 JavaFX 工具箱中按四套主题与中英双语检查文字截断与对比度。
- 数据层测试使用临时 SQLite 数据库；UI 冒烟测试构造真实 JavaFX 场景，无显示环境时自动跳过。

## 文档

- `README.md` — 英文用户与开发者概览
- `AGENT.md` — 面向 Agent 与新参与者的工程约定
- `BUILD_INSTRUCTIONS.md` — 详细构建说明与故障排除
- `提升清单.md` — 路线图与交付进度
- `docs/` — 设计规范、验收报告、发布门禁与验证证据
- `website/` — 官网静态资源与版本元数据

## 许可

FitnessAnalyzer **为专有软件，非开源项目**。源代码仅授权用于评估、审计与可复现构建验证，未授予复制、修改、分支、分发或创建衍生作品的权利。完整声明见 [`LICENSE`](LICENSE)。
