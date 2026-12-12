package identity;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 测试用 Java 子进程启动器：用当前 JVM 的 classpath 启一个独立进程跑 probe main。 */
final class TestJavaProcesses {

    private TestJavaProcesses() {
    }

    static ProcessBuilder builder(String mainClass, List<String> jvmArgs, List<String> args) {
        String executable = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java")
                .toString();
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) {
            classpath = System.getProperty("java.class.path");
        }
        List<String> command = new ArrayList<>();
        command.add(executable);
        command.add("-cp");
        command.add(classpath);
        command.addAll(jvmArgs);
        command.add(mainClass);
        command.addAll(args);
        return new ProcessBuilder(command).redirectErrorStream(true);
    }

    static String output(Process process) {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line).append('\n');
            }
        } catch (Exception ignored) {
            // 进程被强杀时读输出可能失败，保留已读内容
        }
        return text.toString();
    }

    static void awaitFile(Path file, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (Files.isRegularFile(file)) {
                return;
            }
            Thread.sleep(50L);
        }
        throw new IllegalStateException("等待 marker 文件超时：" + file);
    }

    static void killForcibly(Process process) throws Exception {
        process.destroyForcibly();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("测试子进程未能退出：" + process.pid());
        }
    }

    static String readReport(Path report, Process process) throws Exception {
        if (!Files.isRegularFile(report)) {
            throw new IllegalStateException("子进程未写出报告：" + report + "\n--- 输出 ---\n"
                    + output(process));
        }
        return Files.readString(report, StandardCharsets.UTF_8);
    }
}
