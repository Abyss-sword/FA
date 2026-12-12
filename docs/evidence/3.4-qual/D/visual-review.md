# 3.4-Q 原生窗口截图视觉审查（100% / 125% / 150%）

日期：2026-12-06 · 目录：`docs/evidence/3.4-qual/D/native-{100,125,150}/` · 生成：`scripts/ui/Run-ProductionExperienceCapture.ps1`

## 1. 证据集

| 缩放 | 文件数 | scene 尺寸 | 窗口物理尺寸 | 说明 |
| --- | ---: | --- | --- | --- |
| 100% | 52 PNG + manifest | 800×600 | 800×600 | 26 张窗口 + 26 张 scene |
| 125% | 52 PNG + manifest | 800×600 | 1000×750 | 同上 |
| 150% | 52 PNG + manifest | 800×600 | 1200×900 | 同上 |

- 覆盖：4 主题（DAY_MODE / NIGHT_MODE / COOL_TONE / WARM_TONE）× 2 语言 × {首启页, 账号中心首页} = 16；另加中英 × 账号中心 5 个子页 = 10；共 26 个场景。
- 生成方式：真实 JavaFX 工具包 + 真实 `WorkspaceLaunchDialog` / `AccountCenterDialog` + 真实临时身份库；窗口截图用 `Robot.getScreenCapture`，scene 快照用 `DialogPane.snapshot`。

## 2. 三档逐项审查

| 检查项 | 100% | 125% | 150% |
| --- | --- | --- | --- |
| 账号中心 6 段导航全部可见 | 通过（中/英/四主题） | 通过 | 通过 |
| 无横向溢出箭头、无 `...` 截断 | 通过 | 通过 | 通过 |
| 首启标题 30px / FA 28px | 通过 | 通过 | 通过 |
| 首启内容垂直居中（上下留白基本相等） | 通过 | 通过 | 通过 |
| 首启按钮：登录/注册、直接开始使用（默认）、关闭 | 通过 | 通过 | 通过 |
| 账号中心三卡片/正文不重叠、不越界 | 通过 | 通过 | 通过 |
| 中/英、四主题均无空白图 | 通过 | 通过 | 通过 |

单张抽查（每档）：`CHINESE-DAY_MODE-welcome-0`、`ENGLISH-DAY_MODE-account-0`、`ENGLISH-COOL_TONE-account-0`、`CHINESE-NIGHT_MODE-account-0`、`CHINESE-WARM_TONE-account-0`、`ENGLISH-DAY_MODE-account-5`。

## 3. 旧 native-100 三疑点的定性

1. **导航截断**：旧图是 `c74d43a`（修复前）截图；`a2161a1` 未更新 PNG。现行三档实测 6 段全可见，不是现行程序缺陷。
2. **字号**：旧图标题约 14px；现行代码设置 30px 标题、28px FA、16px 正文、14px 说明，三档实测一致。旧图是过期证据。
3. **首启居中**：旧图内容贴顶；现行用铺满的 `StackPane` + 垂直居中，三档实测上下留白均衡。旧图是过期证据。
4. **旧图 `ENGLISH-COOL_TONE-account-0.png` 是桌面**：截图工具在窗口未就绪/未置顶时抓到了桌面（341 KB），属于截图工具缺陷；新证据用 scene 快照判定布局，窗口截图仅作真实窗口证明。

## 4. 截图工具的修复

- `-Scale 100%` 原样传给 `glass.win.uiScale` 会抛 `NumberFormatException`；已改为百分比→数值。
- 纯 Robot 截屏可能被 360 弹窗/桌面覆盖；已新增 `-scene.png` 快照（无覆盖、固定 800×600 逻辑尺寸），窗口截图保留物理像素证据。

## 5. 限制

- scene 快照是 JavaFX 真实布局渲染，但不含系统窗口装饰；窗口尺寸/标题栏以窗口截图为准。
- 125%/150% 通过 `glass.win.uiScale` 控制，不是修改 Windows 全局显示缩放；这与真实 DPI 感知路径一致，但不覆盖多显示器混合 DPI 场景。
- 仍未覆盖：720p + 125% 的更小可用区（G-07）、签名后的安装版同场景截图。
