# Third-Party Notices (FitnessAnalyzer 3.0)

本文件列出随桌面应用分发的第三方组件及主要许可证。完整许可证文本以各组件发布包为准。

| 组件 | 版本 | 许可证 | 用途 |
|---|---|---|---|
| OpenJFX (JavaFX controls/fxml/graphics/web/base) | 21.0.9 | GPL-2.0 with Classpath Exception | 桌面 UI |
| Xerial sqlite-jdbc | 3.51.1.0 | Apache-2.0 | SQLite JDBC 驱动 |
| SQLite | 随 sqlite-jdbc | Public Domain | 本地数据库 |
| Google ZXing core | 3.5.3 | Apache-2.0 | 设置页二维码配对 |
| JUnit Jupiter | 5.10.2 | EPL-2.0 | 仅测试，不随发布包分发 |
| Pi Sidecar (可选组件) | 见随包 package-lock | 以各依赖声明为准 | 可选在线 Agent sidecar，默认关闭 |

发行包中的 `lib/javafx-sdk-21` 为 OpenJFX 运行时；如再分发，请保留其 LICENSE 文件。
