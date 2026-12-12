# 使用 Fat JAR 运行应用

## 一、打 Fat JAR 包

### 方式 1：只打 Fat JAR（不生成 exe，推荐）

在项目根目录执行：

```batch
mvn clean package -Pfat-jar
```

生成的 JAR 位置：`target\FitnessAnalyzer-3.0.jar`。

### 方式 2：正常打包（会同时打 Fat JAR 并执行 jpackage 生成 exe）

```batch
mvn clean package
```

Fat JAR 同样在 `target\FitnessAnalyzer-3.0.jar`。

---

## 二、用 Fat JAR 打开应用

### 前提

- 已安装 **JDK 22**（或与项目一致的 JDK），并配置好 `JAVA_HOME` 或 `PATH`。
- 项目下已有 **JavaFX SDK** 目录：`lib\javafx-sdk-21\`（内含 `lib` 子目录及若干 `javafx.*.jar`）。

### 方式 1：双击启动脚本（推荐）

双击项目根目录的 `start-fa.bat`，或在命令行执行：

```batch
start-fa.bat
```

脚本会自动完成：

- 检查 JavaFX 是否存在；
- 如果 JAR 缺失且本机有 Maven，则自动构建（跳过测试）；
- 依次从 `FA_JAVA_HOME` / `JAVA_HOME` / 同级 `jdk-22` / `PATH` 查找 Java；
- 把临时目录切到项目内 `.runtime-tmp`，避免受限环境无法解压 SQLite 原生库；
- 用 `javaw` 后台启动，不弹命令行窗口。

可选参数与环境变量：

- `start-fa.bat --console`：前台运行并保留控制台输出，便于排查启动问题；
- `FA_JAVA_HOME`：指定 JDK 目录；
- `FA_DATA_DIR`：指定数据目录；
- `FA_JAVA_OPTS`：追加 JVM 参数。

旧脚本 `run-fat-jar.bat` 仍保留，效果相同。

### 方式 2：命令行运行

在项目根目录执行：

```batch
java --module-path "lib\javafx-sdk-21\lib" --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base -Dfile.encoding=UTF-8 -jar target\FitnessAnalyzer-3.0.jar
```

若 `target` 或 `lib` 不在当前目录，请把路径改为实际路径。

### 方式 3：复制 JAR 到别处运行

1. 复制 **整个** `lib\javafx-sdk-21` 文件夹到与 JAR 同机某目录（例如 `D:\app\javafx-sdk-21`）。
2. 复制 `target\FitnessAnalyzer-3.0.jar` 到同一台机器（例如 `D:\app\`）。
3. 在该目录打开命令行，执行（路径按实际修改）：

```batch
java --module-path "D:\app\javafx-sdk-21\lib" --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base -Dfile.encoding=UTF-8 -jar D:\app\FitnessAnalyzer-3.0.jar
```

---

## 三、Fat JAR 说明

- **Fat JAR** 已包含：应用代码、SQLite JDBC 等依赖；**不包含** JavaFX（JavaFX 需通过 `--module-path` 指定）。
- 因此运行时必须使用上面的 `--module-path` 和 `--add-modules`，不能只写 `java -jar xxx.jar`。

---

## 四、常见问题

**Q: 提示找不到 Java 或不是内部命令？**  
A: 安装 JDK 22，并确保 `java` 在 PATH 中，或设置好 `JAVA_HOME` 后重试。

**Q: 提示找不到 JavaFX 或 module 相关错误？**  
A: 确认 `lib\javafx-sdk-21\lib` 存在且其中有 `javafx.controls.jar` 等；若 JAR 拷贝到别处，`--module-path` 要指向该机器上的 JavaFX `lib` 目录。

**Q: 只想得到 JAR、不想打 exe？**  
A: 使用 `mvn clean package -Pfat-jar`，不会执行 jpackage。

**Q: 双击 start-fa.bat 后弹「程序启动失败：初始化数据库失败：...」？**  
A: 这是 JVM 写不了数据目录（`%APPDATA%\FitnessAnalyzer`）。常见原因是 JDK 所在目录被沙箱/安全工具打上了 `Low Mandatory Level` 标签，`java.exe` 以低完整性级别运行，能读却写不了 `%APPDATA%`。
诊断：`icacls D:\Java | Select-String Mandatory` 出现 `Low Mandatory Level` 即命中。
修复（管理员终端）：`icacls "D:\Java" /setintegritylevel (OI)(CI)M`，重开终端后重新启动即可。
临时绕过：用 `FA_DATA_DIR` 把数据目录指到可写位置。
