package service;

import storage.Database;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 饮食安排（计划餐次）：结构化数据存 SQLite（diet_plan），
 * 旧版 diet_plans.tsv 首次读取时自动迁移。
 */
public final class DietPlanStore {

    public record PlannedMeal(long id, LocalDate date, String meal, String food,
                              double calories, double protein, double carbs, double fat,
                              boolean done) {
    }

    private static boolean migrationChecked;

    public static long add(LocalDate date, String meal, String food, double calories,
                           double protein, double carbs, double fat) {
        String sql = "INSERT INTO diet_plan (plan_date, meal, food, calories, protein, carbs, fat, done) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, 0)";
        return Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement stmt = connection.prepareStatement(sql,
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                stmt.setDate(1, java.sql.Date.valueOf(date == null ? LocalDate.now() : date));
                stmt.setString(2, meal == null ? "" : meal);
                stmt.setString(3, food == null ? "" : food);
                stmt.setDouble(4, Math.max(0, calories));
                stmt.setDouble(5, Math.max(0, protein));
                stmt.setDouble(6, Math.max(0, carbs));
                stmt.setDouble(7, Math.max(0, fat));
                stmt.executeUpdate();
                try (java.sql.ResultSet keys = stmt.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1L;
                }
            }
        }, "保存饮食安排失败");
    }

    public static List<PlannedMeal> all() {
        migrateLegacyIfNeeded();
        List<PlannedMeal> meals = new ArrayList<>();
        String sql = "SELECT id, plan_date, meal, food, calories, protein, carbs, fat, done "
                + "FROM diet_plan ORDER BY plan_date, id";
        try (java.sql.Connection connection = Database.getConnection();
             java.sql.PreparedStatement stmt = connection.prepareStatement(sql);
             java.sql.ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                meals.add(new PlannedMeal(rs.getLong("id"),
                        rs.getDate("plan_date").toLocalDate(),
                        rs.getString("meal"), rs.getString("food"),
                        rs.getDouble("calories"), rs.getDouble("protein"),
                        rs.getDouble("carbs"), rs.getDouble("fat"),
                        rs.getInt("done") != 0));
            }
        } catch (java.sql.SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("no such table")) {
                return new ArrayList<>();
            }
            throw new storage.StorageException("读取饮食安排失败", e);
        }
        return meals;
    }

    public static List<PlannedMeal> entriesBetween(LocalDate start, LocalDate end) {
        List<PlannedMeal> result = new ArrayList<>();
        for (PlannedMeal meal : all()) {
            if (!meal.date().isBefore(start) && !meal.date().isAfter(end)) {
                result.add(meal);
            }
        }
        return result;
    }

    public static void markDone(long id) {
        Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE diet_plan SET done = 1 WHERE id = ?")) {
                stmt.setLong(1, id);
                stmt.executeUpdate();
            }
            return null;
        }, "更新饮食安排失败");
    }

    public static boolean delete(long id) {
        return Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement stmt = connection.prepareStatement(
                    "DELETE FROM diet_plan WHERE id = ?")) {
                stmt.setLong(1, id);
                return stmt.executeUpdate() > 0;
            }
        }, "删除饮食安排失败");
    }

    private static Path legacyFile() {
        return StoragePaths.dataDir().resolve("diet_plans.tsv");
    }

    private static synchronized void migrateLegacyIfNeeded() {
        if (migrationChecked) {
            return;
        }
        migrationChecked = true;
        Path file = legacyFile();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            int count = 0;
            try (java.sql.Connection connection = Database.getConnection();
                 java.sql.Statement stmt = connection.createStatement();
                 java.sql.ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM diet_plan")) {
                if (rs.next()) {
                    count = rs.getInt(1);
                }
            }
            if (count > 0) {
                return;
            }
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", -1);
                if (parts.length < 9) {
                    continue;
                }
                long id = add(LocalDate.parse(parts[1]), decode(parts[2]), decode(parts[3]),
                        parseDouble(parts[4]), parseDouble(parts[5]),
                        parseDouble(parts[6]), parseDouble(parts[7]));
                if (Boolean.parseBoolean(parts[8]) && id > 0) {
                    markDone(id);
                }
            }
            Files.move(file, file.resolveSibling(file.getFileName() + ".migrated"));
        } catch (Exception e) {
            util.AppLog.warn("迁移旧饮食安排失败：" + e.getMessage());
        }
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
}
