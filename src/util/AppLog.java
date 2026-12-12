package util;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 轻量级应用日志。
 *
 * <p>输出到标准错误流，同时追加写入数据目录下的 {@code logs/app.log}。
 * 数据目录不可写时只输出到标准错误流，不影响应用启动。
 */
public final class AppLog {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final Object LOCK = new Object();

    private AppLog() {
    }

    public static void info(String message) {
        write("INFO", message, null);
    }

    public static void warn(String message) {
        write("WARN", message, null);
    }

    public static void error(String message) {
        write("ERROR", message, null);
    }

    public static void error(String message, Throwable throwable) {
        write("ERROR", message, throwable);
    }

    private static void write(String level, String message, Throwable throwable) {
        StringBuilder line = new StringBuilder()
                .append(LocalDateTime.now().format(TIMESTAMP))
                .append(" [").append(level).append("] ")
                .append(message == null ? "" : message);
        if (throwable != null) {
            StringWriter writer = new StringWriter();
            throwable.printStackTrace(new PrintWriter(writer));
            line.append(System.lineSeparator()).append(writer);
        }
        String text = line.toString();
        System.err.println(text);
        synchronized (LOCK) {
            try {
                Path file = logFile();
                if (file != null) {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, text + System.lineSeparator(),
                            StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND,
                            StandardOpenOption.WRITE);
                }
            } catch (Exception ignored) {
                // 日志写不进去不能让应用崩溃
            }
        }
    }

    public static Path logFile() {
        try {
            return StoragePaths.dataDir().resolve("logs").resolve("app.log");
        } catch (Exception e) {
            return null;
        }
    }
}
