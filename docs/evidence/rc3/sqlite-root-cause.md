# RC3 SQLite / jpackage 启动阻塞证据

## 根因

RC2 安装包启动时 `SQLiteJDBCLoader` 报 `NativeLibraryNotFoundException`，完整异常链还包含：

```
java.nio.file.AccessDeniedException: C:\Users\...\AppData\Local\Temp\sqlite-3.51.1.0-...-sqlitejdbc.dll
  at org.sqlite.SQLiteJDBCLoader.cleanup(SQLiteJDBCLoader.java:98)
  at org.sqlite.SQLiteJDBCLoader.initialize(SQLiteJDBCLoader.java:74)
Caused by: org.sqlite.NativeLibraryNotFoundException ...
```

证据：
- JAR 内存在 `org/sqlite/native/Windows/x86_64/sqlitejdbc.dll`（999,424 B），JAR 和内置 Runtime 均 x86_64/Java 22。
- 用内置 Runtime 直接运行探针，资源 URL 可解析、`org.sqlite.tmpdir` 可写、`jdbc:sqlite::memory:` 返回 `SQLITE_OK`，排除架构/模块/资源缺失。
- 实际阻塞是全局 `%TEMP%` 中上一轮进程残留的 sqlite 原生 DLL 被锁定，`AccessDeniedException` 导致加载回退失败；不是 MSI 缺少文件，也不是安全策略。

## 修复

`app.MainApp` 在类初始化时把 `org.sqlite.tmpdir` 与 `java.io.tmpdir` 固定到：
`<应用数据目录>/tmp`（`-Dfitnessanalyzer.dataDir` 或 `%APPDATA%/FitnessAnalyzer`）。
这样每次安装/启动使用应用自己的临时目录，不再复用全局 `%TEMP%` 的残留 DLL。

## 修复后证据
- 默认路径安装：`C:\Users\shenm\AppData\Local\FitnessAnalyzer`。
- 启动后窗口标题：`欢迎使用 FitnessAnalyzer`。
- 隔离数据：`fitness_analyzer.db`、`backup/migrations/pre-v8..pre-v18`、`tmp/sqlite-...dll` 均写入隔离 APPDATA。
- 重启：同一数据库再次启动，进程存在。
- 卸载：MSI `/x /qn` 返回 0，安装目录/开始菜单快捷方式被移除。

## 证据文件
- `docs/evidence/rc3/install-acceptance.json`
- `docs/evidence/rc3/sqlite-root-cause.md`
