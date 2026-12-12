package service;

import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 现场训练草稿：每记录一组即写入，异常退出或取消后可恢复。
 * 只保留一份当前草稿；正式保存到数据库后清除。
 */
public final class WorkoutDraftStore {

    public record Entry(LocalDate date, String exercise, double weight, int reps, double rpe) {
    }

    private WorkoutDraftStore() {
    }

    private static Path file() {
        return StoragePaths.dataDir().resolve("workout_draft.tsv");
    }

    public static void save(List<Entry> entries) {
        StringBuilder sb = new StringBuilder();
        for (Entry entry : entries) {
            sb.append(entry.date()).append('\t')
                    .append(encode(entry.exercise())).append('\t')
                    .append(String.format(java.util.Locale.ROOT, "%.2f", entry.weight())).append('\t')
                    .append(entry.reps()).append('\t')
                    .append(String.format(java.util.Locale.ROOT, "%.1f", entry.rpe())).append('\n');
        }
        try {
            Path path = file();
            Files.createDirectories(path.getParent());
            Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            util.AppLog.error("保存训练草稿失败", e);
        }
    }

    public static List<Entry> load() {
        Path path = file();
        List<Entry> entries = new ArrayList<>();
        if (!Files.exists(path)) {
            return entries;
        }
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", -1);
                if (parts.length < 5) {
                    continue;
                }
                entries.add(new Entry(LocalDate.parse(parts[0]), decode(parts[1]),
                        parseDouble(parts[2]), parseInt(parts[3]), parseDouble(parts[4])));
            }
        } catch (Exception e) {
            util.AppLog.error("读取训练草稿失败", e);
        }
        return entries;
    }

    public static void clear() {
        try {
            Files.deleteIfExists(file());
        } catch (IOException e) {
            util.AppLog.warn("清除训练草稿失败：" + e.getMessage());
        }
    }

    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(
                (value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        try {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static double parseDouble(String value) {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
