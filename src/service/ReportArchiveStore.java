package service;

import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 报告存档：把生成的训练分析报告保存到数据目录 reports/ 下，可查看/删除/导出。
 */
public final class ReportArchiveStore {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    public record ArchivedReport(String fileName, String title, LocalDateTime savedAt, Path path) {
    }

    private ReportArchiveStore() {
    }

    private static Path dirFor(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        safe = safe.replaceAll("[\\\\/:*?\"<>|]", "_");
        return StoragePaths.dataDir().resolve("reports").resolve(safe);
    }

    public static ArchivedReport save(String planName, String title, String text) throws IOException {
        Path dir = dirFor(planName);
        Files.createDirectories(dir);
        String safeTitle = (title == null || title.isBlank() ? "report" : title.trim())
                .replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        String fileName = LocalDateTime.now().format(FILE_TIME) + "_" + safeTitle + ".md";
        Path file = dir.resolve(fileName);
        Files.writeString(file, text == null ? "" : text, StandardCharsets.UTF_8);
        return new ArchivedReport(fileName, title == null ? fileName : title,
                LocalDateTime.now(), file);
    }

    public static List<ArchivedReport> list(String planName) {
        List<ArchivedReport> reports = new ArrayList<>();
        Path dir = dirFor(planName);
        if (!Files.isDirectory(dir)) {
            return reports;
        }
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".md"))
                    .forEach(path -> reports.add(toReport(path)));
        } catch (IOException e) {
            util.AppLog.warn("读取报告存档失败：" + e.getMessage());
        }
        reports.sort(Comparator.comparing(ArchivedReport::savedAt).reversed());
        return reports;
    }

    public static String load(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    public static boolean delete(Path file) {
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            return false;
        }
    }

    private static ArchivedReport toReport(Path path) {
        String fileName = path.getFileName().toString();
        String base = fileName.substring(0, fileName.length() - 3);
        String[] parts = base.split("_", 3);
        LocalDateTime time;
        String title;
        try {
            String stamp = parts.length >= 2 ? parts[0] + "_" + parts[1] : parts[0];
            time = LocalDateTime.parse(stamp,
                    DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss"));
            title = parts.length >= 3 ? parts[2].replace('_', ' ') : base;
        } catch (RuntimeException e) {
            title = base;
            try {
                time = LocalDateTime.ofInstant(Files.getLastModifiedTime(path).toInstant(),
                        java.time.ZoneId.systemDefault());
            } catch (IOException ex) {
                time = LocalDateTime.now();
            }
        }
        return new ArchivedReport(fileName, title, time, path);
    }
}
