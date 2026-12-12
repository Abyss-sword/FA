# FitnessAnalyzer 构建说明

项目：Java 22 + JavaFX 21 + Maven。源码根目录是 `src/`，测试在 `test/`。

## 一、环境要求

1. **JDK 22**（或与 pom.xml 一致的 JDK），配置好 `JAVA_HOME`
2. **Maven 3.6+**
3. **JavaFX SDK 21**：解压到 `lib/javafx-sdk-21/`（本仓库已包含，若缺失需自行下载）
4. 仅生成 exe/app-image 时需要 Windows；生成 `.msi` 安装包才额外需要 WiX Toolset（app-image 不需要）

## 二、常用命令

### 1. 只构建 Fat JAR（默认，推荐）

```bash
mvn clean package
```

- 运行测试（122 个 JUnit 用例，40 个测试类；行覆盖率门槛 25%，实测 36.7%）
- 产物：`target/FitnessAnalyzer-3.0.jar`
- 默认不会执行 jpackage，因此没有桌面环境/没有 WiX 的 CI 也能构建

运行应用：

```bash
java -jar target/FitnessAnalyzer-3.0.jar
```

### 2. 生成可直接双击的 exe/app-image

```bash
mvn clean package -Pexe
```

- 产物：`dist/FitnessAnalyzer/FitnessAnalyzer.exe`（整个 `dist/FitnessAnalyzer` 目录可复制到其他电脑，无需另装 Java）
- 该 profile 会把 jpackage 步骤打开；如果当前环境无法写数据目录或缺少 JDK 运行时，jpackage 会失败，此时改用 `build-exe.bat`
- 也可以直接运行 `build-exe.bat`（内部调用 jpackage，使用 `target` 下已构建的 JAR）

### 3. 开发时运行

```bash
mvn javafx:run
```

### 4. 只编译 / 只跑测试

```bash
mvn compile
mvn test
```

## 三、产物说明

| 命令 | 产物 |
|------|------|
| `mvn clean package` | `target/FitnessAnalyzer-3.0.jar`（Fat JAR：应用 + SQLite 驱动，不含 JavaFX） |
| `mvn clean package -Pexe` | 上述 JAR + `dist/FitnessAnalyzer/FitnessAnalyzer.exe`（含内嵌运行时） |
| `build-exe.bat` | `dist/FitnessAnalyzer/FitnessAnalyzer.exe` |

## 四、注意事项

1. **JavaFX 运行时**：Fat JAR 不包含 JavaFX。直接 `java -jar` 时由 `app.Launcher` 在 JAR 同目录/上一级/当前目录查找 `lib/javafx-sdk-21/lib`；也可手动指定：
   ```bash
   java --module-path lib/javafx-sdk-21/lib --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base -jar target/FitnessAnalyzer-3.0.jar
   ```
2. **数据文件**：数据库/计划/模板默认保存在 `%APPDATA%\FitnessAnalyzer\`，可用 `-Dfitnessanalyzer.dataDir=<目录>` 或环境变量 `FITNESSANALYZER_DATA_DIR` 覆盖；启动时自动备份数据库到 `backup\`。
3. **日志**：运行日志在数据目录的 `logs\app.log`。
4. **版本号**：pom 中 `<version>3.0</version>`，产物文件名 `FitnessAnalyzer-3.0.jar`。

## 五、故障排除

- **`mvn package` 报 jpackage 相关错误**：说明 JDK 不是完整 JDK 或没有写 `dist` 的权限。默认构建不需要 jpackage，可直接 `mvn clean package`；需要 exe 时改用 `build-exe.bat` 或检查 `JAVA_HOME`。
- **双击 exe 没反应**：查看 `dist/FitnessAnalyzer/app/FitnessAnalyzer.cfg` 与数据目录 `logs/app.log`；历史上 `修复exe运行时.bat` 是临时补丁，正常情况下不再需要。
- **JavaFX 模块错误**：确认 `lib/javafx-sdk-21/lib` 下存在 `javafx.controls.jar` 等文件，或使用 `-Pexe` 让 jpackage 打包运行时。
- **数据写入失败**：检查数据目录权限；应用会自动回退并写日志，界面会弹出错误提示。
- **双击 `start-fa.bat` 弹「程序启动失败：初始化数据库失败」且 `%APPDATA%\FitnessAnalyzer\logs\app.log` 没有新增内容**：多半是 JDK 所在目录带 `Low Mandatory Level` 完整性标签，导致 `java.exe` 以低完整性级别运行、写不了 `%APPDATA%`。`icacls D:\Java | Select-String Mandatory` 可确认；管理员执行 `icacls "D:\Java" /setintegritylevel (OI)(CI)M` 后重开终端再启动。
