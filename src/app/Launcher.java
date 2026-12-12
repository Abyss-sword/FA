package app;

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * 供 java -jar FitnessAnalyzer-3.0.jar 直接使用时作为 Main-Class。
 * 自动查找 JavaFX 库并启动 app.MainApp，无需命令行指定 --module-path。
 */
public class Launcher {

    private static final String JAVAFX_RELATIVE = "lib" + File.separator + "javafx-sdk-21" + File.separator + "lib";
    private static final String JAVAFX_MARKER = "javafx.controls.jar";

    public static void main(String[] args) {
        try {
            Path jarPath = getJarPath();
            if (jarPath == null) {
                System.err.println("[Launcher] 无法定位 JAR 文件，请使用: java --module-path <JavaFX/lib> --add-modules javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base -jar FitnessAnalyzer-3.0.jar");
                System.exit(1);
            }
            Path jfxLib = findJavaFxLib(jarPath);
            if (jfxLib == null) {
                System.err.println("[Launcher] 未找到 JavaFX 库。请将 JavaFX SDK 解压到以下之一：");
                System.err.println("  - 与 JAR 同目录下的 lib/javafx-sdk-21/");
                System.err.println("  - 或 JAR 所在目录的上一级 lib/javafx-sdk-21/（例如 target 的上一级）");
                System.err.println("  - 或当前工作目录下的 lib/javafx-sdk-21/");
                System.exit(1);
            }
            String javaHome = System.getProperty("java.home");
            Path javaExe = Paths.get(javaHome, "bin", "java");
            if (!javaExe.toFile().exists()) {
                javaExe = Paths.get(javaHome, "bin", "java.exe");
            }
            if (!javaExe.toFile().exists()) {
                System.err.println("[Launcher] 未找到 java 可执行文件: " + javaExe);
                System.exit(1);
            }

            List<String> cmd = new ArrayList<>();
            cmd.add(javaExe.toAbsolutePath().toString());
            cmd.add("--module-path");
            cmd.add(jfxLib.toAbsolutePath().toString());
            cmd.add("--add-modules");
            cmd.add("javafx.controls,javafx.fxml,javafx.web,javafx.graphics,javafx.base");
            cmd.add("-Dfile.encoding=UTF-8");
            // 把本应用相关的系统属性（如 -Dfitnessanalyzer.dataDir=...）传给子 JVM，
            // 否则通过 -jar 启动时这些参数会丢失
            for (String name : System.getProperties().stringPropertyNames()) {
                if (name.startsWith("fitnessanalyzer.")) {
                    cmd.add("-D" + name + "=" + System.getProperty(name));
                }
            }
            cmd.add("-cp");
            cmd.add(jarPath.toAbsolutePath().toString());
            cmd.add("app.MainApp");
            for (String a : args) {
                cmd.add(a);
            }

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.inheritIO();
            Process p = pb.start();
            int code = p.waitFor();
            System.exit(code);
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static Path getJarPath() {
        try {
            URI uri = Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path path = Paths.get(uri).toAbsolutePath().normalize();
            if (path.toFile().isFile()) return path;
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Path findJavaFxLib(Path jarPath) {
        File jarDir = jarPath.getParent() != null ? jarPath.getParent().toFile() : null;
        String cwd = System.getProperty("user.dir");

        Path[] candidates = new Path[] {
            jarDir != null ? Paths.get(jarDir.getAbsolutePath(), "lib", "javafx-sdk-21", "lib") : null,
            jarDir != null && jarDir.getParentFile() != null
                ? Paths.get(jarDir.getParentFile().getAbsolutePath(), "lib", "javafx-sdk-21", "lib") : null,
            Paths.get(cwd, "lib", "javafx-sdk-21", "lib"),
            Paths.get(cwd, JAVAFX_RELATIVE)
        };

        for (Path dir : candidates) {
            if (dir != null && dir.toFile().isDirectory()) {
                if (Paths.get(dir.toString(), JAVAFX_MARKER).toFile().exists()) {
                    return dir;
                }
            }
        }
        return null;
    }
}
