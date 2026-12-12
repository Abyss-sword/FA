# 发布验收证据

日期：2026-12-02。对象：RC3.1（3.0.1）MSI 与便携包；3.1 代码尚未重新打包。

| 文件 | 内容 |
| --- | --- |
| `install-acceptance-20261202-202505.json` | 全量静默安装 + 启动 + 欢迎页 + 业务 Tab + 训练工作流 + DB 日志；`pass=true` |
| `install-acceptance-20261202-202446.json` | `-SkipInstall`（已安装副本）启动验收；`pass=true` |
| `portable-acceptance-20261202-202632.json` | 用户目录解压 + 启动 + Tab + 工作流 + 清理；`pass=true` |
| `portable-acceptance-20261202-202557.json` | 历史失败记录：欢迎页未关闭导致业务界面未到达；已修脚本 |
| `portable-acceptance-20261202-202528.json` | 历史失败记录：临时目录清理失败；已修等待逻辑 |

复跑：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/release/verify-install.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/release/verify-portable.ps1
```

注意：

- 这两个脚本会真实启动应用并切换 Tab；会关闭应用，但不会删除用户数据。
- `verify-install.ps1` 默认静默安装/修复 3.0.1，会保留安装；加 `-SkipInstall` 只验收当前安装。
- 3.1 正式发布前必须重新打包，并重跑这两个脚本；本目录的 3.0.1 结果不能替代 3.1 包验收。

## 3.1 RC1

- 安装：`install-acceptance-3.1-rc1-20261202.json`，注册 3.1.0，MSI/启动/业务 Tab/训练页/DB 日志通过。
- 便携：`portable-acceptance-3.1-rc1-20261202.json`，启动/业务 Tab/训练页/清理通过。
- 元数据：`3.1-rc1/BUILD_INFO.json`、`3.1-rc1/SHA256SUMS.txt`，Git SHA `f25775f`，sourceDirty=false。
- 注意：jpackage 重建 runtime 受 `msvcp140.dll` AccessDenied 限制，候选包复用 RC3.1 runtime + 3.1 JAR。
