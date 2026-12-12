package service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackupServiceTest {

    @TempDir
    static Path tempDir;

    @Test
    void zipContentsIncludesDbPhotosWeeklyPlansAndPrefs() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir.resolve("photos").resolve("计划"));
        Files.createDirectories(dataDir.resolve("weekly_plans"));
        Files.writeString(dataDir.resolve("photos").resolve("计划").resolve("2026-01-01_1.png"), "img");
        Files.writeString(dataDir.resolve("weekly_plans").resolve("计划.md"), "# week");
        Files.writeString(dataDir.resolve("app_prefs.properties"), "welcome.show=false\n");
        Path db = dataDir.resolve("fitness_analyzer.db");
        Files.writeString(db, "dummy-db");

        File zip = tempDir.resolve("backup.zip").toFile();
        BackupService.zipContents(dataDir, zip, db);
        assertTrue(zip.isFile());

        boolean hasDb = false;
        boolean hasPhoto = false;
        boolean hasWeekly = false;
        boolean hasPrefs = false;
        try (ZipFile zipFile = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                hasDb |= name.equals("fitness_analyzer.db");
                hasPhoto |= name.startsWith("photos/");
                hasWeekly |= name.startsWith("weekly_plans/");
                hasPrefs |= name.equals("app_prefs.properties");
            }
        }
        assertTrue(hasDb, "应包含数据库");
        assertTrue(hasPhoto, "应包含照片目录");
        assertTrue(hasWeekly, "应包含周计划目录");
        assertTrue(hasPrefs, "应包含偏好设置");
    }

    @Test
    void restoreToExtractsFilesIntoDataDirectory() throws Exception {
        Path sourceDir = tempDir.resolve("source");
        Files.createDirectories(sourceDir.resolve("weekly_plans"));
        Files.writeString(sourceDir.resolve("weekly_plans").resolve("a.md"), "hello");
        File zip = tempDir.resolve("restore.zip").toFile();
        BackupService.zipContents(sourceDir, zip, null);

        Path target = tempDir.resolve("target");
        Files.createDirectories(target);
        BackupService.restoreTo(zip, target);

        assertEquals("hello", Files.readString(target.resolve("weekly_plans").resolve("a.md")));
    }

    @Test
    void restoreRestoresNutritionTargetsAndDatabase() throws Exception {
        Path source = tempDir.resolve("restore-source");
        Files.createDirectories(source.resolve("nutrition"));
        Files.writeString(source.resolve("nutrition").resolve("targets.json"),
                "{\"version\":1,\"entries\":[{\"id\":\"t1\"}]}");
        Path db = source.resolve("fitness_analyzer.db");
        Files.writeString(db, "db-bytes");
        File zip = tempDir.resolve("restore-nutrition.zip").toFile();
        BackupService.zipContents(source, zip, db);

        Path target = tempDir.resolve("restore-target");
        Files.createDirectories(target);
        BackupService.restoreTo(zip, target);
        assertEquals("{\"version\":1,\"entries\":[{\"id\":\"t1\"}]}",
                Files.readString(target.resolve("nutrition").resolve("targets.json")));
        assertEquals("db-bytes", Files.readString(target.resolve("fitness_analyzer.db")));
    }

    @Test
    void restoreRejectsMissingZip() {
        boolean threw = false;
        try {
            BackupService.restoreTo(tempDir.resolve("missing.zip").toFile(), tempDir.resolve("x"));
        } catch (Exception e) {
            threw = true;
        }
        assertTrue(threw, "不存在的备份应报错");
    }

    @Test
    void zipContentsSkipsMissingOptionalDirectories() throws Exception {
        Path dataDir = tempDir.resolve("bare");
        Files.createDirectories(dataDir);
        File zip = tempDir.resolve("bare.zip").toFile();
        BackupService.zipContents(dataDir, zip, null);

        try (ZipFile zipFile = new ZipFile(zip)) {
            assertFalse(zipFile.entries().hasMoreElements(), "没有可选内容时 zip 应为空");
        }
    }

    @Test
    void zipContentsIncludesAllUserDataAndExcludesApiKey() throws Exception {
        Path dataDir = tempDir.resolve("complete");
        Files.createDirectories(dataDir.resolve("photos").resolve("计划"));
        Files.createDirectories(dataDir.resolve("weekly_plans"));
        Files.createDirectories(dataDir.resolve("planned_workouts"));
        Files.createDirectories(dataDir.resolve("ai_chat").resolve("计划"));
        Files.createDirectories(dataDir.resolve("ai_chat_agent"));
        Files.createDirectories(dataDir.resolve("nutrition"));
        Files.createDirectories(dataDir.resolve("reports").resolve("计划"));
        Files.writeString(dataDir.resolve("photos").resolve("计划").resolve("p.png"), "img");
        Files.writeString(dataDir.resolve("weekly_plans").resolve("w.md"), "week");
        Files.writeString(dataDir.resolve("planned_workouts").resolve("s.tsv"), "2026-01-01");
        Files.writeString(dataDir.resolve("ai_chat").resolve("计划").resolve("c.log"), "chat");
        Files.writeString(dataDir.resolve("ai_chat_agent").resolve("plan-1.json"), "{\"conversations\":[]}");
        Files.writeString(dataDir.resolve("nutrition").resolve("targets.json"), "{\"entries\":[]}");
        Files.writeString(dataDir.resolve("reports").resolve("计划").resolve("r.md"), "report");
        Files.writeString(dataDir.resolve("templates.dat"), "templates");
        Files.writeString(dataDir.resolve("training_plans.dat"), "plans");
        Files.writeString(dataDir.resolve("diet_plans.tsv"), "diet");
        Files.writeString(dataDir.resolve("app_prefs.properties"),
                "welcome.show=false\nai.apiKey=secret-key\nai.model=test\n");
        Path db = dataDir.resolve("fitness_analyzer.db");
        Files.writeString(db, "db");

        File zip = tempDir.resolve("complete.zip").toFile();
        BackupService.zipContents(dataDir, zip, db);

        boolean hasPlanned = false, hasChat = false, hasAgentChat = false, hasReports = false, hasNutrition = false;
        boolean hasTemplates = false, hasPlans = false, hasDiet = false;
        String prefs = "";
        try (ZipFile zipFile = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                hasPlanned |= name.startsWith("planned_workouts/");
                hasChat |= name.startsWith("ai_chat/");
                hasAgentChat |= name.startsWith("ai_chat_agent/");
                hasNutrition |= name.startsWith("nutrition/");
                hasReports |= name.startsWith("reports/");
                hasTemplates |= name.equals("templates.dat");
                hasPlans |= name.equals("training_plans.dat");
                hasDiet |= name.equals("diet_plans.tsv");
                if (name.equals("app_prefs.properties")) {
                    prefs = new String(zipFile.getInputStream(entry).readAllBytes());
                }
            }
        }
        assertTrue(hasPlanned, "应包含训练日程");
        assertTrue(hasChat, "应包含旧 AI 对话");
        assertTrue(hasAgentChat, "应包含 AI 教练新对话（ai_chat_agent）");
        assertTrue(hasNutrition, "应包含营养目标历史（nutrition/targets.json）");
        assertTrue(hasReports, "应包含报告");
        assertTrue(hasTemplates, "应包含模板");
        assertTrue(hasPlans, "应包含计划文件");
        assertTrue(hasDiet, "应包含饮食安排");
        assertFalse(prefs.contains("ai.apiKey"), "备份不应包含 API Key");
        assertTrue(prefs.contains("welcome.show"), "其他偏好应保留");
    }

    @Test
    void restorePreservesLocalApiKey() throws Exception {
        Path source = tempDir.resolve("restore-src");
        Files.createDirectories(source);
        Files.writeString(source.resolve("app_prefs.properties"),
                "ai.model=backup-model\nwelcome.show=false\n");
        File zip = tempDir.resolve("restore-prefs.zip").toFile();
        BackupService.zipContents(source, zip, null);

        Path target = tempDir.resolve("restore-dst");
        Files.createDirectories(target);
        Files.writeString(target.resolve("app_prefs.properties"),
                "ai.apiKey=local-secret\nai.model=old\n");
        BackupService.restoreTo(zip, target);

        String restored = Files.readString(target.resolve("app_prefs.properties"));
        assertTrue(restored.contains("local-secret"), "恢复时应保留本机 API Key");
        assertTrue(restored.contains("backup-model"), "恢复应应用备份中的非敏感配置");
    }
}
