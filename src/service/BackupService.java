package service;

import storage.Database;
import util.AppLog;
import util.StoragePaths;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 完整备份 / 恢复：数据库 + 进度照片 + 周计划 + 偏好设置打包为 zip。
 *
 * <p>恢复会覆盖数据目录内容，界面必须提示用户重启应用后生效；
 * 恢复前会自动在数据目录 backups/ 下留一份安全备份。
 */
public final class BackupService {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private BackupService() {
    }

    /** 创建完整备份，返回备份文件路径。 */
    public static Path createBackup(File targetZip) throws IOException {
        if (targetZip == null) {
            throw new IOException("backup target is null");
        }
        checkpointWal();
        return zipContents(StoragePaths.dataDir(), targetZip, StoragePaths.dbPath());
    }

    /** 恢复备份到数据目录；返回恢复后的数据目录。 */
    public static Path restoreBackup(File zipFile) throws IOException {
        if (zipFile == null || !zipFile.isFile()) {
            throw new IOException("backup file not found");
        }
        Path dataDir = StoragePaths.dataDir();
        Path safetyDir = dataDir.resolve("backups");
        Files.createDirectories(safetyDir);
        Path safety = safetyDir.resolve("auto_before_restore_" + LocalDateTime.now().format(FILE_TIME) + ".zip");
        createBackup(safety.toFile());
        restoreTo(zipFile, dataDir);
        StoragePaths.resetForTesting();
        return dataDir;
    }

    /** 把数据目录内容打包为 zip（包级可见，便于测试；不触碰数据库）。 */
    static Path zipContents(Path dataDir, File targetZip, Path dbFile) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(targetZip.toPath()))) {
            if (dbFile != null && Files.exists(dbFile)) {
                addFile(zip, "fitness_analyzer.db", dbFile);
            }
            addTree(zip, dataDir, "photos");
            addTree(zip, dataDir, "weekly_plans");
            addTree(zip, dataDir, "planned_workouts");
            addTree(zip, dataDir, "ai_chat");
        addTree(zip, dataDir, "ai_chat_agent");
        addTree(zip, dataDir, "nutrition");
            addTree(zip, dataDir, "reports");
            addFileIfExists(zip, "templates.dat", dataDir.resolve("templates.dat"));
            addFileIfExists(zip, "training_plans.dat", dataDir.resolve("training_plans.dat"));
            addFileIfExists(zip, "diet_plans.tsv", dataDir.resolve("diet_plans.tsv"));
            addPrefsWithoutSecrets(zip, dataDir.resolve("app_prefs.properties"));
        }
        return targetZip.toPath();
    }

    /** 解压备份到数据目录（包级可见，便于测试；不做安全备份）。 */
    static void restoreTo(File zipFile, Path dataDir) throws IOException {
        String localApiKey = readLocalApiKey(dataDir);
        Path tempDir = Files.createTempDirectory("fitness-restore");
        try (ZipFile zip = new ZipFile(zipFile)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            List<Path> files = new ArrayList<>();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                Path target = safeResolve(tempDir, entry.getName());
                if (target == null) {
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
                files.add(target);
            }
            for (Path file : files) {
                Path relative = tempDir.relativize(file);
                Path target = safeResolve(dataDir, relative.toString());
                if (target == null) {
                    continue;
                }
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
                if ("app_prefs.properties".equals(relative.toString().replace('\\', '/'))) {
                    preserveLocalApiKey(target, localApiKey);
                }
            }
        } finally {
            deleteQuietly(tempDir);
        }
    }

    private static String readLocalApiKey(Path dataDir) {
        try {
            Path localPrefs = dataDir.resolve("app_prefs.properties");
            if (Files.exists(localPrefs)) {
                Properties local = new Properties();
                try (InputStream in = Files.newInputStream(localPrefs)) {
                    local.load(in);
                }
                return local.getProperty("ai.apiKey", "");
            }
        } catch (IOException e) {
            AppLog.warn("读取本机 AI Key 失败：" + e.getMessage());
        }
        return "";
    }

    /** 恢复偏好文件时保留本机已有 API Key，避免备份中故意排除的凭据被清空。 */
    private static void preserveLocalApiKey(Path restoredPrefs, String localKey) {
        if (localKey == null || localKey.isBlank()) {
            return;
        }
        try {
            Properties restored = new Properties();
            try (InputStream in = Files.newInputStream(restoredPrefs)) {
                restored.load(in);
            }
            if (restored.getProperty("ai.apiKey", "").isBlank()) {
                restored.setProperty("ai.apiKey", localKey);
                try (OutputStream out = Files.newOutputStream(restoredPrefs)) {
                    restored.store(out, "FitnessAnalyzer application preferences");
                }
            }
        } catch (IOException e) {
            AppLog.warn("恢复 AI Key 失败：" + e.getMessage());
        }
    }

    /** 自动备份目录（供界面展示）。 */
    public static Path backupDirectory() {
        return StoragePaths.dataDir().resolve("backups");
    }

    private static void checkpointWal() {
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (Exception e) {
            AppLog.warn("备份前 WAL checkpoint 失败：" + e.getMessage());
        }
    }

    private static Path safeResolve(Path base, String entryName) {
        Path target = base.resolve(entryName).normalize();
        return target.startsWith(base.normalize()) ? target : null;
    }

    private static void addTree(ZipOutputStream zip, Path dataDir, String dirName) throws IOException {
        Path dir = dataDir.resolve(dirName);
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> files = new ArrayList<>();
        try (var stream = Files.walk(dir)) {
            stream.filter(Files::isRegularFile).forEach(files::add);
        }
        for (Path file : files) {
            String relative = dataDir.relativize(file).toString().replace('\\', '/');
            addFile(zip, relative, file);
        }
    }

    private static void addFileIfExists(ZipOutputStream zip, String entryName, Path file) throws IOException {
        if (Files.exists(file)) {
            addFile(zip, entryName, file);
        }
    }

    /** 偏好设置进入备份，但排除 API Key 等凭据。 */
    private static void addPrefsWithoutSecrets(ZipOutputStream zip, Path prefs) throws IOException {
        if (!Files.exists(prefs)) {
            return;
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(prefs)) {
            properties.load(in);
        }
        properties.remove("ai.apiKey");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        properties.store(output, "FitnessAnalyzer application preferences (credentials excluded)");
        zip.putNextEntry(new ZipEntry("app_prefs.properties"));
        zip.write(output.toByteArray());
        zip.closeEntry();
    }

    private static void addFile(ZipOutputStream zip, String entryName, Path file) throws IOException {
        zip.putNextEntry(new ZipEntry(entryName));
        Files.copy(file, zip);
        zip.closeEntry();
    }

    private static void deleteQuietly(Path path) {
        try (var stream = Files.walk(path)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 清理失败不影响恢复结果
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }
}
