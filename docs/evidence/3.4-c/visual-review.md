# 3.4-C 账号中心视觉审查（截图证据）

日期：2026-12-06 · 任务：task-21（账号中心/首启体验与视觉审查）
基线：HEAD e415893（叠加 3.4-C 未提交改动）· 截图目录：`docs/evidence/3.4-c`

## 结论摘要

- 账号中心已按「登录 ≠ 绑定」重排：顶部三卡（云账号状态 / 当前工作区 / 数据归属）→ 核心功能无需账号 → 账号与绑定 → 资料 → 设备与安全 → 数据与隐私 → 权益 → 服务。
- 三种关键状态均已用真实 JavaFX 工具包渲染并取证：**本地模式**、**已登录未绑定**、**工作区归属冲突**；24 张主截图覆盖 3 状态 × 4 主题 × 中英 × 800×600，无缺失组合。
- 归属冲突时登录账号与现 owner 分离展示（脱敏），页面不自动解绑/改绑；「保持现状（推荐）」为默认选择，「转移归属…」为独立危险入口，需二次确认。
- 本地模式明确「核心功能无需账号」；云登录/注册均说明在系统浏览器完成真实 OIDC 授权，界面不存在「模拟登录」。
- 四主题、中英、800×600 主矩阵 24/24 通过像素健全检查；补充 12 张真实 2x 高 DPI、8 张绑定面板聚焦、3 张下半部分、4 张首启对话框截图。共 51 张 PNG + `manifest.tsv`。
- 自动取证结果：**TOTAL=51 / FAILED=0 / SENSITIVE=0**（脱敏扫描未发现 JWT、完整测试邮箱或 token 字样）。

## 截图环境与可信度

| 项目 | 说明 |
| --- | --- |
| 工具 | `scripts/ui/AccountCenterCapture.java`（真实 JavaFX toolkit，`-Dprism.order=sw` 软件渲染） |
| 运行脚本 | `scripts/ui/Run-AccountCenterCapture.ps1` |
| 数据隔离 | 每次运行在临时目录创建独立 identity.db 与工作区；不读取真实 `%APPDATA%` 数据 |
| 云服务 | 进程内假 IdP + 假 Cloud API（仅 127.0.0.1 loopback），真实执行 OIDC PKCE 登录链路 |
| 账号 | 固定测试身份 `Test User`（脱敏邮箱 `t***@example.test`），无真实 token/邮箱/账号 |
| 输出校验 | 每张图检查唯一色数/平均亮度/标准差，空白或纯色图直接失败；文本扫描 JWT、token 关键词、完整测试邮箱 |
| 尺寸 | 主矩阵 800×600；2x 为真实 2 倍渲染 1674×1273（含对话框阴影边距，见已知问题）；首启对话框为完整高度 801×771 |

## 关键状态

1. **local**：未配置/未连接云服务，本地模式；顶部数据归属为「本地（本机工作区）」，页面明示核心功能无需账号。
2. **signed-in-unbound**：已通过系统浏览器登录云账号，但当前工作区尚未绑定；显示「已登录 Test User，本工作区尚未绑定云账号」，并提供显式「绑定此工作区」按钮（二次确认后才写归属）。
3. **ownership-conflict**：工作区已属于 Y Owner（脱敏 `Y***`），当前登录 Test User；顶部与冲突面板同时说明「登录不会改变归属」，默认保持现状，转移归属单独二次确认。

## 主截图矩阵（24 张）

命名：`account-center-{state}-{lang}-{theme}-800x600.png`，state ∈ local / signed-in-unbound / ownership-conflict；lang ∈ zh / en；theme ∈ day / night / cool / warm。

- 覆盖检查：MISSING_MATRIX=0（24/24）。
- 四主题均走设计 token（`-fa-*` / `-theme-*`），未引入硬编码颜色；夜间/冷色/暖色下正文、状态色、危险按钮与卡片边框保持可读。
- 中英均无缺键占位；英文长句在 800px 宽度下正常换行，无横向溢出。

代表性截图：

| 状态 | 中文白昼 | 英文夜间 |
| --- | --- | --- |
| 本地 | ![local-zh-day](account-center-local-zh-day-800x600.png) | ![local-en-night](account-center-local-en-night-800x600.png) |
| 已登录未绑定（顶部） | ![unbound-zh-day](account-center-signed-in-unbound-zh-day-800x600.png) | ![unbound-en-night](account-center-signed-in-unbound-en-night-800x600.png) |
| 归属冲突（顶部） | ![conflict-zh-day](account-center-ownership-conflict-zh-day-800x600.png) | ![conflict-en-night](account-center-ownership-conflict-en-night-800x600.png) |

## 补充截图

- **绑定面板聚焦（8 张）**：`account-center-{signed-in-unbound|ownership-conflict}-{zh|en}-{day|night}-800x600-binding.png`。滚动到工作区归属区域，验证未绑定按钮/冲突面板在 800×600 下可见、按钮 ≥90px、危险操作与默认操作区分明显。
  - 例：![conflict-binding](account-center-ownership-conflict-zh-day-800x600-binding.png)
- **下半部分（3 张）**：`account-center-{state}-zh-day-800x600-lower.png`，覆盖设备与安全、数据与隐私、权益、服务。
- **高 DPI（12 张）**：`*-2x.png`，3 状态 × 中英 × day/night，真实 2x 渲染（1674×1273）。
- **首启对话框（4 张）**：`workspace-launch-{zh|en}-{day|night}.png`，验证本地模式说明与真实浏览器登录提示。

## 视觉与交互发现

1. **信息层级**：三卡顶部摘要使得「账号状态 / 当前工作区 / 数据归属」在一屏内同时可见；本地/未绑定/冲突三种状态都先回答“这个工作区属于谁”，再给操作。
2. **登录 ≠ 绑定**：未绑定状态只显示显式「绑定此工作区」；冲突状态不显示直接绑定按钮，改由「保持现状（推荐）」「转移归属…」「选择或新建工作区」组成，符合“不得自动解绑/绑定”。
3. **安全按钮**：危险操作使用 `button-danger`（主题语义色），默认焦点在取消/保持；所有自定义按钮最小宽度 ≥90px，中英文案均未被截断。
4. **本地模式**：顶部与独立 callout 两次强调“核心功能无需账号”，并明确数据只在本机；云账号被表述为可选跨设备服务。
5. **资料/设备/隐私/权益/服务**：云账号资料只在登录后展示；本机身份明确“仅本机、不影响云归属”；设备与安全同时展示云会话状态、本机设备与云端设备；数据与隐私列出本机数据、云端元数据和当前工作区详情；权益分本机/云端；服务展示 issuer、DPAPI 令牌存储说明与云端工作区映射。
6. **设备会话**：UI 已展示云设备列表、登记/撤销与云会话状态；工作区级 API 的 `X-Device-Key` 由 `CloudAccountCoordinator` 自动注入（设备登记走请求体 deviceKey，后续列表走请求头），UI 无需直接处理。设备行的 sessionId 尾号可作为后续增强。
7. **中英对称**：新增键在 `messages_zh_CN.properties` / `messages_en_US.properties` 全部成对存在；截图未出现原始 key 名；`MessagesParityTest` 通过。

## 已知问题 / 限制

1. **单屏高度**：800×600 无法一次展示账号中心全部 8 个区块；主截图聚焦顶部摘要与关键状态，绑定面板与下半部分用 `-binding` / `-lower` 补充。实际产品窗口 920px 宽、可滚动，不构成功能缺陷。
2. **2x 图尺寸**：高 DPI 截图包含 DialogPane 的 drop shadow 边距，实际为 1674×1273（逻辑 800×600 的 2 倍 + 阴影）。这是 JavaFX 节点快照的真实边界，已记录在 manifest。
3. **首启对话框高度**：内容高于 800×600（实际 801×771），因此按完整高度输出，未强行裁剪；其尺寸不属于主矩阵。
4. **临时路径**：视觉证据中的工作区目录为临时路径（`target/account-center-capture` 或系统临时目录），仅用于证明布局；真实用户路径会按实际显示，长路径在窄卡片中换行。
5. **证据数据**：假 IdP/Cloud 仅用于渲染状态；真实 Keycloak/Cloud Server 端到端验收由 task-20 负责，本目录不替代 E2E 证据。
6. **设备会话 UI**：当前展示设备与撤销，不展示每个设备会话的独立过期时间/sid 尾号；新 API 已具备字段，可在后续迭代加入。

## 复现命令

```powershell
# 先构建主工程（根 Maven 由 Lead 执行），或指定已构建 classes 目录
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-AccountCenterCapture.ps1
# 指定已有 classes（例如本任务私有验证目录）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-AccountCenterCapture.ps1 -Out docs\evidence\3.4-c -Classes target\classes
```

输出：`docs/evidence/3.4-c/*.png` + `manifest.tsv`（文件名、状态/语言/主题、逻辑视口、倍率、实际宽高、唯一色数、平均亮度）。正常结束打印 `TOTAL=51 FAILED=0 SENSITIVE=0`。

## 验收对照

| 需求 | 证据 |
| --- | --- |
| 登录 ≠ 绑定，未绑定显式确认 | `AccountCenterBindingFlowTest`（取消不改归属、确认后绑定）+ `*-signed-in-unbound-*-binding.png` |
| 归属冲突醒目展示、默认保持、独立转移二次确认 | `AccountCenterBindingFlowTest`（不自动改、保持不改、转移需确认）+ `*-ownership-conflict-*-binding.png` |
| 已绑定当前账号显示一致 | `AccountCenterBindingFlowTest.boundToCurrentAccountShowsConsistentState` |
| 信息层级与本地模式无需账号 | `AccountCenterBindingFlowTest.informationHierarchyAndLocalMode` + `account-center-local-*.png` |
| 首启/本地/登录/注册/切换/退出导航 | `WorkspaceLaunchDialogSmokeTest` + `workspace-launch-*.png` + `AccountCenterDialogSmokeTest` |
| 设备与安全/会话状态/设备撤销 | `account-center-*-lower.png`（设备与安全）+ `CloudAccountCenterDialogSmokeTest`（设备列表与进度时序，device-session 新契约） |
| 四主题 × 中英 × 800×600 + 高 DPI | 24 张主矩阵 + 12 张 2x，MISSING_MATRIX=0，manifest.tsv |
| 无硬编码颜色/按钮 ≥90/中英对称 | 全部使用语义 class/token；`informationHierarchyAndLocalMode` 断言按钮 ≥90；`MessagesParityTest` 通过 |
| 截图不含真实 token/邮箱 | 运行期敏感文本扫描 SENSITIVE=0；固定假身份 + 脱敏邮箱 |
