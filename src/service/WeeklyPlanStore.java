package service;

import storage.Database;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 周计划文本：存 SQLite（weekly_plan），旧版 weekly_plans/*.md 首次读取自动迁移。
 */
public final class WeeklyPlanStore {

    private WeeklyPlanStore() {
    }

    private static Path legacyFile(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        safe = safe.replaceAll("[\\\\/:*?\"<>|]", "_");
        return StoragePaths.dataDir().resolve("weekly_plans").resolve(safe + ".md");
    }

    public static void save(String planName, String text) {
        String key = planName == null || planName.isBlank() ? "default" : planName.trim();
        Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO weekly_plan (plan_name, content, updated_at) VALUES (?, ?, CURRENT_TIMESTAMP) "
                            + "ON CONFLICT(plan_name) DO UPDATE SET content = excluded.content, "
                            + "updated_at = CURRENT_TIMESTAMP")) {
                stmt.setString(1, key);
                stmt.setString(2, text == null ? "" : text);
                stmt.executeUpdate();
            }
            return null;
        }, "保存周计划失败");
    }

    public static Optional<String> load(String planName) {
        String key = planName == null || planName.isBlank() ? "default" : planName.trim();
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement stmt = connection.prepareStatement(
                     "SELECT content FROM weekly_plan WHERE plan_name = ?")) {
            stmt.setString(1, key);
            try (java.sql.ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.ofNullable(rs.getString(1)).map(s -> s == null ? "" : s);
                }
            }
        } catch (java.sql.SQLException e) {
            if (e.getMessage() == null || !e.getMessage().contains("no such table")) {
                util.AppLog.warn("读取周计划失败：" + e.getMessage());
            }
        }
        return migrateLegacy(key);
    }

    private static Optional<String> migrateLegacy(String planName) {
        Path file = legacyFile(planName);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            save(planName, text);
            Files.move(file, file.resolveSibling(file.getFileName() + ".migrated"));
            return Optional.of(text);
        } catch (Exception e) {
            util.AppLog.warn("迁移旧周计划失败：" + e.getMessage());
            return Optional.empty();
        }
    }
}
