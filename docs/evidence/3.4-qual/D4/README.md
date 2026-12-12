# D4 RC1→RC2 安装升级/卸载演练证据（3.4 发布资格）

- 结论：**PASS（MSI 安装/升级/卸载、版本/ProductCode/UpgradeCode、安装 jar 哈希、数据保留标记、卸载清理、真实 %APPDATA% 未被改动）**。
- UI 启动路径：完整 UI 尝试完成了 RC1 安装与 RC2 升级，但升级后启动在临时用户下 90s 内未进入主界面；**UI 不虚构为通过**。最终验收报告为 `uiMode=skip`。
- 基线提交：`17cedf7`；主机：ABYSSWORD；会话：Windows 11 管理员/高完整性。
- 最终报告：`acceptance-report.json`（pass=true，uiMode=skip，cleanup 已验证）。

## 1. 最终验收结果

| 断言 | 结果 |
|---|---|
| RC1→RC2 MSI SHA256 与发布目录 SHA256SUMS 一致 | true |
| 发布 jar SHA256（RC1/RC2）与 SHA256SUMS 一致 | true |
| ProductVersion 3.4.1→3.4.2，exe FileVersion 3.4.1→3.4.2 且分别匹配各自 MSI | true |
| ProductCode 改变（{90A9897C-…}→{33239022-…}） | true |
| UpgradeCode 相同（{8B4E1D3C-…}） | true |
| 安装后 jar SHA = 发布 jar SHA（RC1=cc148310…，RC2=916b0bc1…） | true |
| 升级前后数据快照一致（脚本隔离数据目录 marker） | true |
| 卸载：msiexec exit 0、安装目录移除、无产品注册项、快捷方式移除 | true |
| 真实 %APPDATA%\FitnessAnalyzer 未被改动（37 个文件哈希集一致） | true |
| 临时用户 FA_RC1_124929 与 profile 删除 | true |

## 2. 完整 UI 尝试（未计入 PASS）

- 报告：`full-ui-attempt/acceptance-report.json`（accept-20261206-124321，uiMode=full）。
- RC1 安装成功（exe 3.4.1、jar 与发布 RC1 jar 一致），RC2 升级成功（exe 3.4.2、jar 与发布 RC2 jar 一致）。
- 升级后启动：仅出现标题为 `FitnessAnalyzer` 的窗口，UI Automation 在 90s 内未发现主界面；第一次启动 worker 未落 JSON，因此该次运行无法作为 UI PASS，也不再反复重试启动。
- 该次运行保留的 `data-rc1` 中，升级后快照含 identity.db 与 workspaces 数据库；但升级前快照因 worker 缺失而缺失，故不用它宣称“真实业务 DB before/after 严格一致”。

## 3. 限制（必须随报告阅读）

- 最终 PASS 的“数据保留”是脚本在隔离数据目录中写入的 53 字节 marker 跨 RC1→RC2 升级前后哈希一致；不是完整业务 DB 内容比对。真实业务 DB 的严格跨升级比对需要在 UI 可自动化的干净主机上补跑。
- 完整 UI 的升级后应用启动未验证；不可据此宣称 3.4.2 首启 UI 通过。
- 主机装有 360 安全卫士（Windows Defender 关闭），其自保护拒绝停止服务/进程；早前安装失败与安全软件/Windows Installer 交互相关（未最终定位）。最终干净运行未使用预置文件绕过。

## 4. 早前安装失败诊断（透明记录）

- 12:14/12:16 干净临时用户安装 RC1 失败：msiexec exit 1603，MSI log 报 Error 1310 写 `msvcp140_2.dll` 失败；12:27 当前用户同样失败；12:31 RC2 同样失败。
- 12:33 预置 `msvcp140_2.dll`（与 MSI cab 负载 SHA 一致）后，MSI 跳过该文件，但转到 `vcruntime140.dll` 继续报 1310；说明不是单个文件损坏。
- 12:40 使用 3.3-beta MSI（相同 VC runtime 文件 Fila 表项/SHA）安装成功（22s），说明 Windows Installer 与文件本身可用。
- 清理诊断产生的孤立 HKLM 卸载注册项与 3.3-beta 控制安装后，12:43 干净临时用户运行成功完成 RC1 安装与 RC2 升级（完整 UI 尝试）；12:49 的 SkipUi 运行进一步完成卸载并 PASS。根因未完全隔离，疑似 360 实时防护/文件过滤与 Windows Installer 的交互。

## 5. 证据文件

- `acceptance-report.json`：最终 SkipUi 验收报告（pass=true）。
- `msi-logs/msi-install-from-rc1.log`、`msi-logs/msi-install-to-rc2.log`：最终两次 MSI 安装/升级 verbose 日志（从临时用户 profile 复制）。
- `workers/`：最终运行的 probe/install/install/uninstall worker JSON。
- `full-ui-attempt/`：完整 UI 运行报告、worker JSON、app.log、data-manifest.json。
- `failures/`：早前失败报告与 MSI 日志、当前用户诊断日志、3.3-beta 控制安装日志。
- `run-logs/`：完整 UI 与 SkipUi 的 stdout/stderr/时间戳、启动脚本、孤立注册项导出、清理卸载日志。
- `msi-artifacts.json`：MSI/发布 jar 哈希、ProductVersion/ProductCode/UpgradeCode、BUILD_INFO 摘要、安装 jar 哈希核对。
- `environment.json`：主机/权限/安全产品/服务/真实 %APPDATA% 指纹/临时用户清理记录。
- `script/verify-install-rc1.diff`、`script/verify-install-rc1.sha256.txt`：脚本动态推导改动与哈希。

## 6. 复现命令

最终 SkipUi 运行（约 1 分钟）：

powershell.exe -NoProfile -ExecutionPolicy Bypass -File D:\Programs\FitnessAnalyzer\scripts\release\verify-install-rc1.ps1 -Root D:\Programs\FitnessAnalyzer -DevMsi D:\Programs\FitnessAnalyzer\dist\release-3.4-rc1\FitnessAnalyzer-3.4.1-rc1-user.msi -Rc1Msi D:\Programs\FitnessAnalyzer\dist\release-3.4-rc2\FitnessAnalyzer-3.4.2-rc2-user.msi -SkipUi -SkipUiReason "see D4 evidence"

完整 UI 运行（约 5 分钟，需交互桌面）：去掉 `-SkipUi -SkipUiReason`。

## 7. 清理状态

- 临时用户/Profile：最终报告 cleanup.userRemoved=true、profileRemoved=true、profileDirRemoved=true；运行后系统无 FA_RC1_* 用户。
- 测试残留：3.3-beta 控制安装已卸载；诊断安装产生的孤立 HKLM 卸载注册项已导出后删除；当前用户无 FitnessAnalyzer 安装目录。
- 真实 %APPDATA%\FitnessAnalyzer：37 个文件哈希集在最终运行前后一致，未被改动。