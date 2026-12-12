package application.backup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 一致性备份快照服务（3.5-A）。
 *
 * <p>流程：对当前业务库执行 SQLite {@code VACUUM INTO} 得到一致快照，然后在快照副本上
 * 按 {@link BackupScope} 做表级过滤并用 {@code VACUUM} 物理清除被排除数据；接着校验
 * {@code integrity_check}/{@code foreign_key_check}、统计表行数、复制照片文件与照片密钥
 * （仅当包含照片），最后写入内部清单。</p>
 *
 * <p><b>绝不直接复制正在写入的 SQLite 文件。</b>WAL 模式下主库文件可能缺少已提交页，
 * 直接复制会生成损坏或不完整的备份。</p>
 *
 * <p>本类不加密、不压缩、不上传；输出暂存目录由调用方在归档/加密完成后删除。</p>
 */
public final class BackupSnapshotService {

    private static final Object LOCK = new Object();
    private static final int BUFFER = 64 * 1024;
    private static final long MAX_FILE_BYTES = 2L * 1024L * 1024L * 1024L;

    private final Path dataRoot;
    private final Path workspaceDir;
    private final String workspaceId;
    private final Path liveDatabase;
    private final String appVersion;

    public BackupSnapshotService(Path dataRoot, Path workspaceDir, String workspaceId) {
        this(dataRoot, workspaceDir, workspaceId, currentAppVersion());
    }

    public BackupSnapshotService(Path dataRoot, Path workspaceDir, String workspaceId,
                                 String appVersion) {
        this.dataRoot = BackupPaths.requireRoot(dataRoot);
        this.workspaceDir = BackupPaths.requireRoot(workspaceDir);
        this.workspaceId = BackupPaths.requireSafeName(workspaceId);
        this.liveDatabase = this.workspaceDir.resolve("fitness_analyzer.db");
        this.appVersion = appVersion == null ? "" : appVersion;
    }

    private static String currentAppVersion() {
        try {
            return util.AppInfo.VERSION;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 生成快照；调用方负责删除 staging。 */
    public BackupSnapshot create(BackupScope scope, BackupProgressListener listener,
                                 CancellationToken cancellation) {
        if (scope == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份范围为空");
        }
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        synchronized (LOCK) {
            if (!Files.isRegularFile(liveDatabase)) {
                throw new BackupException(BackupException.Code.SNAPSHOT_FAILED, "业务数据库不存在");
            }
            Path staging = null;
            try {
                staging = BackupPaths.newStagingDir(dataRoot, "snapshot");
                Path snapshotDb = staging.resolve("snapshot.db");
                progress.onStage(BackupStage.SNAPSHOT, "创建一致快照");
                checkDiskSpace(staging, Files.size(liveDatabase));
                vacuumInto(liveDatabase, snapshotDb);
                cancel.throwIfCancelled();
                progress.onStage(BackupStage.FILTER, "按授权范围过滤敏感数据");
                filterSnapshot(snapshotDb, scope);
                cancel.throwIfCancelled();
                progress.onStage(BackupStage.VERIFY, "校验快照完整性");
                verifySnapshot(snapshotDb);
                int schemaVersion = readUserVersion(snapshotDb);
                Map<String, Long> tableCounts = readTableCounts(snapshotDb);
                progress.onStage(BackupStage.SNAPSHOT, "收集照片与文件");
                Path filesDir = staging.resolve("files");
                Files.createDirectories(filesDir);
                List<BackupFileEntry> entries = new ArrayList<>();
                FileDigest databaseDigest = digest(snapshotDb);
                entries.add(new BackupFileEntry("database/fitness_analyzer.db",
                        BackupFileEntry.Kind.DATABASE, databaseDigest.size, databaseDigest.sha256));
                boolean photoKeyIncluded = false;
                if (scope.photos()) {
                    photoKeyIncluded = copyPhotos(filesDir, snapshotDb, entries, progress, cancel);
                }
                cancel.throwIfCancelled();
                String backupId = "bk-" + java.util.UUID.randomUUID();
                String createdAt = Instant.now().toString();
                BackupManifest manifest = new BackupManifest(BackupManifest.FORMAT, backupId,
                        workspaceId, createdAt, schemaVersion, scope, appVersion,
                        deviceLabel(), databaseDigest.size, databaseDigest.sha256,
                        tableCounts, entries, photoKeyIncluded);
                Path manifestFile = staging.resolve("backup-manifest.json");
                Files.writeString(manifestFile, manifest.toJsonText(), StandardCharsets.UTF_8);
                return new BackupSnapshot(staging, snapshotDb, filesDir, manifestFile, manifest);
            } catch (BackupException e) {
                BackupPaths.deleteRecursivelyQuietly(staging);
                throw e;
            } catch (IOException | SQLException e) {
                BackupPaths.deleteRecursivelyQuietly(staging);
                throw new BackupException(BackupException.Code.SNAPSHOT_FAILED,
                        "生成备份快照失败", e);
            } catch (RuntimeException e) {
                BackupPaths.deleteRecursivelyQuietly(staging);
                throw e;
            }
        }
    }

    // ---------------------------------------------------------------- SQLite

    private static void vacuumInto(Path source, Path target) throws SQLException, IOException {
        ensureDriver();
        String url = "jdbc:sqlite:" + source.toAbsolutePath().toString().replace('\\', '/');
        try (Connection connection = DriverManager.getConnection(url)) {
            try (Statement pragma = connection.createStatement()) {
                pragma.execute("PRAGMA busy_timeout = 10000");
            }
            try (PreparedStatement statement = connection.prepareStatement("VACUUM INTO ?")) {
                statement.setString(1, target.toAbsolutePath().toString().replace('\\', '/'));
                statement.execute();
            }
        }
        if (!Files.isRegularFile(target) || Files.size(target) == 0L) {
            throw new IOException("SQLite 快照文件为空");
        }
    }

    private static void filterSnapshot(Path snapshotDb, BackupScope scope)
            throws SQLException, IOException {
        ensureDriver();
        String url = "jdbc:sqlite:" + snapshotDb.toAbsolutePath().toString().replace('\\', '/');
        try (Connection connection = DriverManager.getConnection(url)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA secure_delete = ON");
                statement.execute("PRAGMA journal_mode = DELETE");
            }
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                // 缓存永远不进入备份（可重建，且可能含健康聚合）。
                deleteTable(connection, statement, "analysis_dataset_snapshot");
                if (!scope.aiChat()) {
                    deleteTable(connection, statement, "ai_message");
                    deleteTable(connection, statement, "ai_conversation");
                }
                if (!scope.agentMemory()) {
                    deleteTable(connection, statement, "agent_memory");
                } else {
                    // 用户已软删除的记忆不得通过备份“复活”。
                    deleteSoftDeletedRows(connection, statement, "agent_memory");
                }
                if (!scope.photos()) {
                    deleteTable(connection, statement, "progress_photo");
                } else {
                    // 软删除照片既不是“实际引用”，也不应把索引/note 带进备份。
                    deleteSoftDeletedRows(connection, statement, "progress_photo");
                }
                if (!(scope.aiChat() && scope.agentMemory())) {
                    redactAgentAuditArguments(connection, statement);
                }
                connection.commit();
            } catch (SQLException e) {
                try {
                    connection.rollback();
                } catch (SQLException ignored) {
                    // 保留原始异常
                }
                throw e;
            }
        }
        // VACUUM 必须在独立连接、无活动事务时执行；它会重写文件并物理清除被排除表的残留页。
        try (Connection vacuum = DriverManager.getConnection(url);
             Statement statement = vacuum.createStatement()) {
            statement.execute("VACUUM");
        }
        Files.deleteIfExists(snapshotDb.resolveSibling(snapshotDb.getFileName() + "-wal"));
        Files.deleteIfExists(snapshotDb.resolveSibling(snapshotDb.getFileName() + "-shm"));
    }

    private static void deleteTable(Connection connection, Statement statement, String table)
            throws SQLException {
        if (!tableExists(connection, table)) {
            return;
        }
        statement.executeUpdate("DELETE FROM " + quote(table));
    }

    /** 删除带 {@code deleted_at} 软删除标记的行；表/列不存在时直接跳过。 */
    private static void deleteSoftDeletedRows(Connection connection, Statement statement,
                                              String table) throws SQLException {
        if (!tableExists(connection, table) || !columnExists(connection, table, "deleted_at")) {
            return;
        }
        statement.executeUpdate("DELETE FROM " + quote(table) + " WHERE deleted_at IS NOT NULL");
    }

    /**
     * AI 聊天或 Agent 记忆任一未授权时，清空 Agent 工具审计里的调用参数摘要。
     *
     * <p>{@code audit_event} 属 BASE 范围，但 Agent 工具参数可能带对话/记忆上下文
     * （例如 {@code memory_search} 的 query）。这里保留事件行与结构化结果
     * （ok/errorCode/proposalId），只清空参数原文，避免未授权的 AI 内容随 BASE 备份离开本机。</p>
     */
    private static void redactAgentAuditArguments(Connection connection, Statement statement)
            throws SQLException {
        if (!tableExists(connection, "audit_event")
                || !columnExists(connection, "audit_event", "before_json")) {
            return;
        }
        statement.executeUpdate("UPDATE audit_event SET before_json = '{}' "
                + "WHERE entity = 'agent_tool' AND before_json IS NOT NULL AND before_json <> '{}'");
    }

    private static boolean columnExists(Connection connection, String table, String column)
            throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA table_info(" + quote(table) + ")")) {
            while (result.next()) {
                if (column.equalsIgnoreCase(result.getString("name"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void verifySnapshot(Path snapshotDb) throws SQLException {
        ensureDriver();
        String url = "jdbc:sqlite:" + snapshotDb.toAbsolutePath().toString().replace('\\', '/');
        try (Connection connection = DriverManager.getConnection(url)) {
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("PRAGMA integrity_check")) {
                List<String> problems = new ArrayList<>();
                while (result.next()) {
                    String value = result.getString(1);
                    if (value != null && !"ok".equalsIgnoreCase(value)) {
                        problems.add(value);
                    }
                }
                if (!problems.isEmpty()) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                            "快照完整性检查失败");
                }
            }
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("PRAGMA foreign_key_check")) {
                List<String> violations = new ArrayList<>();
                while (result.next()) {
                    violations.add(result.getString(1));
                    if (violations.size() >= 5) {
                        break;
                    }
                }
                if (!violations.isEmpty()) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                            "快照外键完整性检查失败：" + String.join(",", violations));
                }
            }
        }
    }

    private static int readUserVersion(Path snapshotDb) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + snapshotDb.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("PRAGMA user_version")) {
            return result.next() ? result.getInt(1) : 0;
        }
    }

    private static Map<String, Long> readTableCounts(Path snapshotDb) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + snapshotDb.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet result = statement.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' "
                            + "AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                while (result.next()) {
                    tables.add(result.getString(1));
                }
            }
            for (String table : tables) {
                try (Statement count = connection.createStatement();
                     ResultSet result = count.executeQuery(
                             "SELECT COUNT(*) FROM " + quote(table))) {
                    counts.put(table, result.next() ? result.getLong(1) : 0L);
                }
            }
        }
        return counts;
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            statement.setString(1, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    // ---------------------------------------------------------------- files

    /**
     * 复制 photos/vault 下**实际被照片索引引用**的加密照片与缩略图。
     *
     * <p>引用闭包 = 快照 {@code progress_photo} 中未软删行的 encrypted_path/thumb_path，
     * 且必须是工作区 {@code photos/vault/} 内真实存在、非符号链接的 {@code .fapv} 文件。
     * 绝不整目录复制：未被任何未软删照片引用的孤儿文件、软删除照片文件、其他工作区/
     * 库外路径都不会进入备份。引用存在但文件缺失时失败闭合。</p>
     *
     * <p>照片密钥只在至少存在一张引用照片时才进入容器；没有照片时不做无意义的密钥暴露。</p>
     *
     * @return 是否包含照片密钥
     */
    private boolean copyPhotos(Path filesDir, Path snapshotDb, List<BackupFileEntry> entries,
                               BackupProgressListener progress, CancellationToken cancel)
            throws IOException, SQLException {
        Path photosRoot = workspaceDir.resolve("photos").resolve("vault").toAbsolutePath()
                .normalize();
        LinkedHashSet<Path> unique = new LinkedHashSet<>();
        for (String raw : readReferencedPhotoPaths(snapshotDb)) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            Path file;
            try {
                file = BackupPaths.resolveInside(workspaceDir, raw);
            } catch (BackupException e) {
                // 不回显原始路径：照片索引可能被篡改指向其他工作区/系统路径。
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "照片索引包含非法路径");
            }
            if (!file.startsWith(photosRoot)) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "照片索引包含照片库之外的路径");
            }
            requirePhotoFile(file, photosRoot, workspaceDir);
            unique.add(file);
        }
        List<Path> photoFiles = new ArrayList<>(unique);
        photoFiles.sort(java.util.Comparator.comparing(Path::toString));
        long index = 0;
        for (Path file : photoFiles) {
            cancel.throwIfCancelled();
            long size = Files.size(file);
            if (size > MAX_FILE_BYTES) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "照片文件超过上限");
            }
            String relative = workspaceDir.relativize(file).toString().replace('\\', '/');
            Path target = BackupPaths.resolveInside(filesDir, relative);
            Files.createDirectories(target.getParent());
            FileDigest digest = copyAndDigest(file, target);
            entries.add(new BackupFileEntry("files/" + relative, BackupFileEntry.Kind.PHOTO,
                    digest.size, digest.sha256));
            index++;
            progress.onProgress(index, photoFiles.size());
        }
        if (photoFiles.isEmpty()) {
            return false;
        }
        Path photoKey = workspaceDir.resolve("vault").resolve("photo.key");
        if (!Files.isRegularFile(photoKey, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(photoKey)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "照片范围包含引用照片，但照片密钥缺失或不安全，拒绝生成无法解密的备份");
        }
        Path target = filesDir.resolve("secrets").resolve("photo.key");
        Files.createDirectories(target.getParent());
        FileDigest digest = copyAndDigest(photoKey, target);
        entries.add(new BackupFileEntry("files/secrets/photo.key",
                BackupFileEntry.Kind.PHOTO_KEY, digest.size, digest.sha256));
        return true;
    }

    /**
     * 校验引用文件真实位于照片库：普通文件、非符号链接、{@code .fapv} 后缀，且
     * realpath 不逃逸出工作区 photo vault（阻止 junction/symlink 指向其他工作区）。
     */
    private static void requirePhotoFile(Path file, Path photosRoot, Path workspaceDir)
            throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(file)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "照片索引引用的文件缺失（数量 1，路径未回显）");
        }
        if (!file.getFileName().toString().endsWith(".fapv")) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "照片索引引用的对象类型非法");
        }
        Path realWorkspace = workspaceDir.toRealPath();
        Path realVault = photosRoot.toRealPath();
        if (!realVault.startsWith(realWorkspace) || realVault.equals(realWorkspace)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "照片库真实路径越界");
        }
        Path realFile = file.toRealPath();
        if (!realFile.startsWith(realVault) || realFile.equals(realVault)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "照片索引引用的文件越界");
        }
    }

    private static List<String> readReferencedPhotoPaths(Path snapshotDb) throws SQLException {
        List<String> paths = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + snapshotDb.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT encrypted_path, thumb_path FROM progress_photo "
                             + "WHERE deleted_at IS NULL")) {
            while (result.next()) {
                String encrypted = result.getString(1);
                String thumb = result.getString(2);
                if (encrypted != null && !encrypted.isBlank()) paths.add(encrypted);
                if (thumb != null && !thumb.isBlank()) paths.add(thumb);
            }
        } catch (SQLException e) {
            throw e;
        }
        return paths;
    }

    private static FileDigest copyAndDigest(Path source, Path target) throws IOException {
        MessageDigest digest = sha256();
        long total = 0;
        try (InputStream input = Files.newInputStream(source);
             java.io.OutputStream output = Files.newOutputStream(target)) {
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                    output.write(buffer, 0, read);
                    total += read;
                }
            }
        }
        return new FileDigest(total, hex(digest.digest()));
    }

    private static void checkDiskSpace(Path staging, long databaseBytes) {
        try {
            var store = Files.getFileStore(staging);
            long usable = store.getUsableSpace();
            long needed = Math.max(64L * 1024 * 1024, databaseBytes * 2L);
            if (usable > 0 && usable < needed) {
                throw new BackupException(BackupException.Code.DISK_INSUFFICIENT,
                        "磁盘空间不足，无法创建备份快照");
            }
        } catch (IOException ignored) {
            // 无法读取文件系统容量时不阻断（后续写入会失败并给出明确错误）
        }
    }

    static FileDigest digest(Path file) throws IOException {
        MessageDigest digest = sha256();
        long total = 0;
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                    total += read;
                }
            }
        }
        return new FileDigest(total, hex(digest.digest()));
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("运行环境缺少 SHA-256", e);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0xF, 16));
            out.append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    private static void ensureDriver() {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new BackupException(BackupException.Code.SNAPSHOT_FAILED,
                    "SQLite JDBC 驱动不可用", e);
        }
    }

    private String deviceLabel() {
        String name = System.getenv("COMPUTERNAME");
        return name == null || name.isBlank() ? "Windows" : name.trim();
    }

    /** 文件大小 + 哈希。 */
    record FileDigest(long size, String sha256) {
    }

    /** 快照结果：调用方在归档/加密后必须删除 staging 目录。 */
    public static final class BackupSnapshot {
        private final Path stagingDir;
        private final Path databaseFile;
        private final Path filesDir;
        private final Path manifestFile;
        private final BackupManifest manifest;

        BackupSnapshot(Path stagingDir, Path databaseFile, Path filesDir, Path manifestFile,
                       BackupManifest manifest) {
            this.stagingDir = stagingDir;
            this.databaseFile = databaseFile;
            this.filesDir = filesDir;
            this.manifestFile = manifestFile;
            this.manifest = manifest;
        }

        public Path stagingDir() {
            return stagingDir;
        }

        public Path databaseFile() {
            return databaseFile;
        }

        public Path filesDir() {
            return filesDir;
        }

        public Path manifestFile() {
            return manifestFile;
        }

        public BackupManifest manifest() {
            return manifest;
        }

        public void deleteStaging() {
            BackupPaths.deleteRecursivelyQuietly(stagingDir);
        }
    }
}

