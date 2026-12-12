package application.identity;

import application.JsonLite;
import storage.identity.IdentityDatabase;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 旧数据 → 本地工作区的安全迁移。
 *
 * <p>原则：源目录只读不删；目标使用新工作区目录；数据库用 SQLite VACUUM INTO 生成一致性副本，
 * 迁移后做 integrity_check、user_version 与逐表行数比对；照片/备份/Agent 记忆/草稿/缓存按白名单复制
 * 并记录文件清单。任一步失败只把迁移记录标 FAILED，原数据与旧库仍可启动，下次可重试。</p>
 */
public final class WorkspaceMigrationService {

    /** 业务数据目录白名单（工作区必须独立持有）。 */
    private static final String[] LEGACY_DIRECTORIES = {
            "photos", "vault", "backup", "backups", "ai_chat", "ai_chat_agent", "nutrition",
            "reports", "weekly_plans", "planned_workouts", "cache", "updates", "keys", "api"
    };

    /** 业务数据文件白名单。 */
    private static final String[] LEGACY_FILES = {
            "diet_plans.tsv", "workout_draft.tsv", "training_plans.dat", "templates.dat",
            "app_prefs.properties", "ui_style_pref.properties", "ai_credential.dat"
    };

    /** 故障注入：命中的暂停点（db-copied / files-started / files-done）。 */
    public static final String PAUSE_PROPERTY = "fa.migration.pauseAfter";
    /** 故障注入：暂停时写出的 marker 文件绝对路径（缺省为工作区目录下 .migration-paused）。 */
    public static final String PAUSE_MARKER_PROPERTY = "fa.migration.marker";
    /** 故障注入：暂停最长等待毫秒数（测试子进程会在 marker 出现后强杀进程）。 */
    public static final String PAUSE_TIMEOUT_PROPERTY = "fa.migration.pauseTimeoutMs";
    public static final String PAUSE_AFTER_DB_COPIED = "db-copied";
    public static final String PAUSE_AFTER_FILES_STARTED = "files-started";
    public static final String PAUSE_AFTER_FILES_DONE = "files-done";

    public record Outcome(boolean success, LocalWorkspace workspace,
                          WorkspaceRegistry.MigrationRecord record, String message) {
    }

    /** 旧业务库是否存在（用于判断是否需要首次升级迁移）。 */
    public static boolean legacyDataPresent(Path rootDir) {
        return Files.isRegularFile(rootDir.resolve("fitness_analyzer.db"));
    }

    /** 已存在且校验通过的迁移目标（幂等：重启不重复迁移）。 */
    public static LocalWorkspace findVerifiedWorkspace(WorkspaceRegistry registry, Path rootDir) {
        if (registry == null || rootDir == null) {
            return null;
        }
        String source = rootDir.toAbsolutePath().normalize().toString();
        for (WorkspaceRegistry.MigrationRecord record : registry.listMigrations()) {
            if (!WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED.equalsIgnoreCase(record.status())
                    || !source.equals(record.sourceDir()) || record.targetWorkspaceId() == null) {
                continue;
            }
            LocalWorkspace workspace = registry.findWorkspace(record.targetWorkspaceId()).orElse(null);
            if (workspace == null || !workspace.verified()) {
                continue;
            }
            // 幂等复用只认 VERIFIED + 目标库 integrity ok + user_version 在支持范围内。
            WorkspaceVerification.Result verification = WorkspaceVerification
                    .verifyForActivation(rootDir, workspace.directory());
            if (verification.ok() && verification.schemaVersion() != null
                    && verification.schemaVersion() >= 1) {
                return workspace;
            }
        }
        return null;
    }

    /** 该根目录是否已有成功迁移记录（即使目标工作区后来归档，也避免把保留的旧库重复迁移出副本）。 */
    public static boolean hasVerifiedMigration(WorkspaceRegistry registry, Path rootDir) {
        if (registry == null || rootDir == null) {
            return false;
        }
        String source = rootDir.toAbsolutePath().normalize().toString();
        for (WorkspaceRegistry.MigrationRecord record : registry.listMigrations()) {
            if (WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED.equalsIgnoreCase(record.status())
                    && source.equals(record.sourceDir())) {
                return true;
            }
        }
        return false;
    }

    /** 执行一次迁移；调用方必须保证当前没有业务库连接（应用启动早期）。 */
    public Outcome migrateLegacy(WorkspaceRegistry registry, Path legacyRoot, String workspaceName) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        Path root = legacyRoot.toAbsolutePath().normalize();
        Path sourceDb = root.resolve("fitness_analyzer.db");
        if (!Files.isRegularFile(sourceDb)) {
            return new Outcome(false, null, null, "未找到旧业务数据库：" + sourceDb);
        }
        LocalWorkspace verified = findVerifiedWorkspace(registry, root);
        if (verified != null) {
            return new Outcome(true, verified, null, "检测到已校验的迁移目标，跳过重复迁移");
        }
        LocalWorkspace workspace = registry.createWorkspace(
                workspaceName == null || workspaceName.isBlank() ? "本地工作区" : workspaceName, null);
        WorkspaceRegistry.MigrationRecord record = registry.createMigration(root.toString(), workspace.id());
        // 迁移一开始就标 MIGRATING：在完成复制+校验+回滚副本前，该工作区绝不能出现在可选列表/被激活。
        registry.markWorkspaceMigrating(workspace.id());
        try {
            Path targetDb = workspace.databaseFile();
            Files.deleteIfExists(targetDb);
            copyDatabase(sourceDb, targetDb);
            // 故障注入：DB 已复制、业务文件尚未开始复制。
            pauseIfRequested(PAUSE_AFTER_DB_COPIED, workspace.directory());
            int sourceSchema = WorkspaceVerification.userVersion(sourceDb);
            int targetSchema = WorkspaceVerification.userVersion(targetDb);
            Map<String, Object> sourceCounts = tableCounts(sourceDb);
            Map<String, Object> targetCounts = tableCounts(targetDb);
            if (!sourceCounts.equals(targetCounts)) {
                throw new IOException("迁移后业务表行数不一致：source=" + sourceCounts + " target=" + targetCounts);
            }
            String integrity = WorkspaceVerification.integrityCheck(targetDb);
            if (!"ok".equalsIgnoreCase(integrity)) {
                throw new IOException("目标库完整性检查失败：" + integrity);
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("sourceDatabase", sourceDb.toString());
            details.put("targetDatabase", targetDb.toString());
            details.put("integrity", integrity);
            details.put("sourceSchema", sourceSchema);
            details.put("targetSchema", targetSchema);
            details.put("tableCounts", sourceCounts);
            int copiedFiles = copyLegacyArtifacts(root, workspace.directory(), details);
            details.put("copiedFileCount", copiedFiles);
            writeMigrationBackup(targetDb, workspace.directory());
            // 故障注入：全部业务文件已复制、回滚副本已写完，但尚未标记 VERIFIED。
            pauseIfRequested(PAUSE_AFTER_FILES_DONE, workspace.directory());
            details.put("verifiedAt", Instant.now().toString());
            String sourceSha = sha256(sourceDb);
            String targetSha = sha256(targetDb);
            registry.updateMigration(record.id(), WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED,
                    sourceSchema, targetSchema, sourceSha, targetSha, null, JsonLite.write(details));
            registry.updateBusinessSchemaVersion(workspace.id(), targetSchema);
            // 全部迁移+校验+回滚副本完成之后才允许标 VERIFIED / 设为 active。
            registry.markWorkspaceVerified(workspace.id(), targetSchema);
            registry.setActiveWorkspace(workspace.id());
            registry.logEvent("WORKSPACE_LEGACY_MIGRATED", null, workspace.id(), sourceDb.toString());
            WorkspaceRegistry.MigrationRecord refreshed = registry.findMigration(record.id()).orElse(record);
            LocalWorkspace refreshedWorkspace = registry.findWorkspace(workspace.id()).orElse(workspace);
            return new Outcome(true, refreshedWorkspace, refreshed, "旧数据已迁移到工作区并完成完整性校验");
        } catch (Exception failure) {
            String message = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            // 失败的工作区保持 FAILED（不再归档）：不参与选择/激活，目录保留供诊断，源数据完全不动。
            registry.markWorkspaceFailed(workspace.id(), "迁移失败：" + message);
            registry.updateMigration(record.id(), WorkspaceRegistry.MigrationRecord.STATUS_FAILED,
                    null, null, null, null, message, null);
            registry.logEvent("WORKSPACE_LEGACY_MIGRATION_FAILED", null, workspace.id(), message);
            WorkspaceRegistry.MigrationRecord refreshed = registry.findMigration(record.id()).orElse(record);
            return new Outcome(false, null, refreshed, "旧数据迁移失败，已保留原始数据：" + message);
        }
    }

    /**
     * 生成一致性副本：先把源库（含 -wal/-shm）复制到临时目录，再对**临时副本**执行
     * VACUUM INTO。源库全程只被读取字节，不打开写入连接，所以不会被 checkpoint 改写，
     * 满足“原库原样保留 + 可回滚”。
     */
    private static void copyDatabase(Path sourceDb, Path targetDb) throws IOException, SQLException {
        Files.createDirectories(targetDb.getParent());
        // 显式使用当前 java.io.tmpdir：一是与启动时 configureSqliteTemp 对齐，
        // 二是让受限/不可写临时目录可被测试稳定注入（TempFileHelper 会缓存首次值）。
        Path tempRoot = Path.of(System.getProperty("java.io.tmpdir", "."))
                .toAbsolutePath().normalize();
        Files.createDirectories(tempRoot);
        Path stage = Files.createTempDirectory(tempRoot, "fa-workspace-migrate-");
        try {
            Path staged = stage.resolve("source.db");
            Files.copy(sourceDb, staged, StandardCopyOption.REPLACE_EXISTING);
            Path wal = sourceDb.resolveSibling(sourceDb.getFileName() + "-wal");
            if (Files.isRegularFile(wal)) {
                Files.copy(wal, stage.resolve("source.db-wal"), StandardCopyOption.REPLACE_EXISTING);
            }
            Path shm = sourceDb.resolveSibling(sourceDb.getFileName() + "-shm");
            if (Files.isRegularFile(shm)) {
                Files.copy(shm, stage.resolve("source.db-shm"), StandardCopyOption.REPLACE_EXISTING);
            }
            String integrity = WorkspaceVerification.integrityCheck(staged);
            if (!"ok".equalsIgnoreCase(integrity)) {
                throw new IOException("源库快照完整性检查失败：" + integrity);
            }
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                    + staged.toString().replace((char) 92, '/'));
                 Statement statement = connection.createStatement()) {
                String target = targetDb.toString().replace((char) 92, '/').replace("'", "''");
                statement.execute("VACUUM INTO '" + target + "'");
            }
        } finally {
            deleteTree(stage);
        }
    }

    private static void deleteTree(Path root) {
        try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响迁移结果
                }
            });
        } catch (IOException ignored) {
            // 同上；临时目录在系统临时区，不进入用户工作区
        }
    }

    /** 复制白名单业务目录/文件，并记录每个文件的相对路径与大小做二次核对。 */
    private static int copyLegacyArtifacts(Path sourceRoot, Path targetRoot, Map<String, Object> details)
            throws IOException {
        List<String> manifest = new ArrayList<>();
        long bytes = 0;
        CopyProgress progress = new CopyProgress(targetRoot);
        for (String directory : LEGACY_DIRECTORIES) {
            Path source = sourceRoot.resolve(directory);
            if (!Files.isDirectory(source)) {
                continue;
            }
            Path target = targetRoot.resolve(directory);
            bytes += copyTree(source, target, manifest, progress);
        }
        for (String file : LEGACY_FILES) {
            Path source = sourceRoot.resolve(file);
            if (!Files.isRegularFile(source)) {
                continue;
            }
            Path target = targetRoot.resolve(file);
            Files.createDirectories(target.getParent());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES);
            long size = Files.size(source);
            if (Files.size(target) != size) {
                throw new IOException("文件复制大小不一致：" + file);
            }
            manifest.add(file + "|" + size);
            bytes += size;
            progress.copiedOne();
        }
        details.put("fileManifest", manifest);
        details.put("totalBytes", bytes);
        return manifest.size();
    }

    /** 文件复制进度：第一个文件复制完成后命中 files-started 故障注入暂停点。 */
    private static final class CopyProgress {
        private final Path workspaceDirectory;
        private boolean pauseTriggered;

        private CopyProgress(Path workspaceDirectory) {
            this.workspaceDirectory = workspaceDirectory;
        }

        private void copiedOne() {
            if (!pauseTriggered) {
                pauseTriggered = true;
                pauseIfRequested(PAUSE_AFTER_FILES_STARTED, workspaceDirectory);
            }
        }
    }

    private static long copyTree(Path source, Path target, List<String> manifest,
                                 CopyProgress progress) throws IOException {
        final long[] bytes = { 0L };
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path destination = target.resolve(source.relativize(dir).toString());
                Files.createDirectories(destination);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Path relative = source.relativize(file);
                Path destination = target.resolve(relative.toString());
                Files.createDirectories(destination.getParent());
                Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.COPY_ATTRIBUTES);
                long size = Files.size(file);
                if (Files.size(destination) != size) {
                    throw new IOException("文件复制大小不一致：" + relative);
                }
                manifest.add(target.getParent().relativize(destination).toString().replace((char) 92, '/')
                        + "|" + size);
                bytes[0] += size;
                progress.copiedOne();
                return FileVisitResult.CONTINUE;
            }
        });
        return bytes[0];
    }

    /**
     * 可测试的迁移暂停点：系统属性 {@value #PAUSE_PROPERTY} 命中时先写 marker 文件，再循环等待。
     *
     * <p>测试子进程在“DB 已复制但业务文件未复制”等时刻被强杀，用于验证重启后的 reconcile/重试。
     * 生产环境未设置该属性时立即返回，没有任何行为变化。</p>
     */
    static void pauseIfRequested(String point, Path workspaceDirectory) {
        String requested = System.getProperty(PAUSE_PROPERTY);
        if (requested == null || !requested.trim().equalsIgnoreCase(point)) {
            return;
        }
        String markerProperty = System.getProperty(PAUSE_MARKER_PROPERTY);
        Path marker = markerProperty == null || markerProperty.isBlank()
                ? workspaceDirectory.resolve(".migration-paused-" + point)
                : Path.of(markerProperty).toAbsolutePath().normalize();
        try {
            Files.createDirectories(marker.toAbsolutePath().getParent());
            Files.writeString(marker, point + System.lineSeparator()
                    + workspaceDirectory + System.lineSeparator() + Instant.now());
        } catch (IOException markerFailure) {
            System.err.println("警告：写入迁移暂停 marker 失败：" + markerFailure.getMessage());
        }
        long timeout = 120000L;
        try {
            String timeoutProperty = System.getProperty(PAUSE_TIMEOUT_PROPERTY);
            if (timeoutProperty != null && !timeoutProperty.isBlank()) {
                timeout = Math.max(0L, Long.parseLong(timeoutProperty.trim()));
            }
        } catch (NumberFormatException ignored) {
            // 使用默认等待时间
        }
        long deadline = System.currentTimeMillis() + timeout;
        while (System.currentTimeMillis() < deadline
                && System.getProperty(PAUSE_PROPERTY) != null
                && !Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 迁移成功后的校验副本：放在工作区 backup/migrations，作为可打开的完整回滚点。 */
    private static void writeMigrationBackup(Path verifiedDb, Path workspaceDir)
            throws IOException {
        Path dir = workspaceDir.resolve("backup").resolve("migrations");
        Files.createDirectories(dir);
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                .format(java.time.LocalDateTime.now());
        Files.copy(verifiedDb, dir.resolve("legacy-source-" + stamp + ".db"),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }

    /** 手工回滚：只标记记录并归档目标目录，不删除源目录与源数据库。 */
    public boolean rollback(WorkspaceRegistry registry, String migrationId) {
        if (registry == null || migrationId == null) {
            return false;
        }
        WorkspaceRegistry.MigrationRecord record = registry.findMigration(migrationId).orElse(null);
        if (record == null || record.targetWorkspaceId() == null) {
            return false;
        }
        LocalWorkspace workspace = registry.findWorkspace(record.targetWorkspaceId()).orElse(null);
        if (workspace == null) {
            return false;
        }
        try {
            Path failedRoot = registry.workspacesRoot().resolve(".failed");
            Files.createDirectories(failedRoot);
            Path archived = failedRoot.resolve(workspace.id() + "-" + System.currentTimeMillis());
            if (Files.isDirectory(workspace.directory())) {
                Files.move(workspace.directory(), archived, StandardCopyOption.ATOMIC_MOVE);
            }
            registry.archiveWorkspace(workspace.id());
            registry.updateMigration(migrationId, WorkspaceRegistry.MigrationRecord.STATUS_ROLLED_BACK,
                    null, null, null, null, "manual rollback", "{\"archivedTo\":\""
                            + archived.toString().replace("\\", "\\\\") + "\"}");
            registry.logEvent("WORKSPACE_MIGRATION_ROLLED_BACK", null, workspace.id(), archived.toString());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** 逐表行数（只统计业务表；顺序稳定，便于失败对比）。 */
    private static Map<String, Object> tableCounts(Path db) throws SQLException {
        Map<String, Object> counts = new LinkedHashMap<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:"
                + db.toString().replace((char) 92, '/'));
             Statement statement = connection.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = statement.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' "
                            + "ORDER BY name")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            for (String table : tables) {
                try (Statement countStatement = connection.createStatement();
                     ResultSet rs = countStatement.executeQuery(
                             "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"")) {
                    counts.put(table, rs.next() ? rs.getInt(1) : 0);
                }
            }
        }
        return counts;
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}