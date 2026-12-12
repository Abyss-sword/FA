# 3.4-D 原生窗口截图视觉审查

日期：2026-12-06 · 目录：`docs/evidence/3.4-d/native-100/` · 生成：`scripts/ui/Run-ProductionExperienceCapture.ps1 -Scale 100%`

## 1. 证据集

| 项 | 值 |
| --- | --- |
| 文件数 | 26 PNG + `native-manifest.tsv` |
| 逻辑尺寸 | 800×600（全部） |
| 像素尺寸 | 800×600，`outputScale=1.0` |
| 文件大小 | 16,983 – 31,783 字节（均值 24,465），无空白图 |
| 覆盖 | 4 主题（DAY_MODE / NIGHT_MODE / COOL_TONE / WARM_TONE）× 2 语言 × {首启页, 账号中心首页} = 16 张；另加中英 × 账号中心 5 个子页 = 10 张 |
| 生成方式 | 真实 JavaFX 工具包 + 真实 Dialog + 真实临时身份库，非离屏拼图 |

## 2. 逐张审查

深审 7 张（覆盖四主题的首启与账号首页、账号中心首段与末段）：

| 截图 | 结论 |
| --- | --- |
| `CHINESE-DAY_MODE-welcome-0` | 标题 30px 加粗、正文两级、底部三按钮；层级清楚；内容垂直居中 |
| `ENGLISH-DAY_MODE-welcome-0` | 英文换行正常，无截断；`Start using the app` 未被改成“确定” |
| `CHINESE-NIGHT_MODE-welcome-0` | 深底浅字，对比正常；与白昼同构 |
| `CHINESE-NIGHT_MODE-account-0` | 6 段导航全部可见；三张卡片等高；正文对比正常 |
| `CHINESE-WARM_TONE-account-0` | 暖棕主题下导航/卡片/正文对比正常，无浅底浅字 |
| `ENGLISH-DAY_MODE-account-0` | 6 段英文导航完整（修复后）；卡片内英文换行自然 |
| `ENGLISH-DAY_MODE-account-5` | 末段“Advanced”完整可见（修复前会被滚出可见区）；高级详情展示绝对路径与库版本，符合“内部状态只进高级” |

其余 19 张按同一模板生成，逐张核对：尺寸与 manifest 一致、非空白、导航段数与文案正确、无 `...` 截断（人工抽查未见）。

## 3. 发现并已修复的缺陷

### D-UI-01（P1）账号中心分区导航在 800×600 下被横向截断

- 现象：6 段标签总宽超过可用宽度，`TabPane` 显示溢出箭头并把**第一段**滚出可见区（英文更明显，末段也只剩 `Featu…`）。
- 影响：中英四主题全部命中；用户看不到“账号”这一段。
- 根因：基础样式表 `styles.css` 给 `.tab-pane` 设了 `-fx-tab-min-width: 120px`，6×120 加上头部内边距超过对话框宽度。
- 修复：`src/ui/styles_redesign.css` 为 `#account-center-navigation` 设 `-fx-tab-min-width: 0; -fx-tab-max-width: 200px`，按标签实际宽度排布。
- 复验：`ENGLISH-DAY_MODE-account-0`、`ENGLISH-DAY_MODE-account-5`、`CHINESE-NIGHT_MODE-account-0`、`CHINESE-WARM_TONE-account-0` 全部 6 段可见，无溢出箭头。

### D-UI-02（P2）首启页内容贴顶，下半屏大片空白

- 现象：标题与正文固定在上半屏，按钮条在底部，中间约 200px 空档，视觉上像“内容没加载完”。
- 修复：`src/ui/identity/WorkspaceLaunchDialog.buildWelcome()` 把内容放进铺满对话框的 `StackPane`，垂直居中。
- 复验：`CHINESE-DAY_MODE-welcome-0` 与 `CHINESE-NIGHT_MODE-welcome-0` 上下留白基本相等（各约 130px）。

## 4. 记录但本轮不改的观察

| 编号 | 观察 | 判断 |
| --- | --- | --- |
| O-01 | “切换工作区”按钮在不可用时是浅灰文字 | 禁用态，WCAG 不要求对比度；若后续做无障碍评审再调 |
| O-02 | 高级详情页显示工作区绝对路径与 `v0` 类内部版本号 | 符合 C5“技术字段只在高级详情”；截图为临时工作区故显示 v0 |
| O-03 | 首启窗口标题栏 `FitnessAnalyzer` 与页面内品牌重复 | 可接受；标题栏属于系统装饰 |
| O-04 | 高 DPI（125%/150%）未重拍 | 脚本支持 `-Scale`，需真机复跑；已记入 Gap G-06 |

## 5. 复查方式

```powershell
# 重新生成（需要 JDK 22 + lib/javafx-sdk-21 + 先 mvn package）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ui\Run-ProductionExperienceCapture.ps1 -Scale 100% -Out docs/evidence/3.4-d/native-100
# 期望输出
NATIVE_SCREENSHOTS=26
```
