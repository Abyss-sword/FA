package application.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import application.backup.crypto.BackupKeyBundle;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;
import application.identity.WorkspaceVerification;
import storage.Database;

/**
 * 备份恢复协调器（3.5-A）。
 *
 * <p>默认恢复到**新的本地工作区**：解密/解压/校验/迁移演练全部在暂存区完成，任何一步
 * 失败都不会触碰当前工作区。覆盖原空间是高风险操作：必须由界面二次确认、先生成
 * 恢复前备份，并在失败时按回滚目录恢复；成功后才允许安全重启。</p>
 */
public final class BackupRestoreCoordinator {

    private static final int BUFFER = 64 * 1024;

    /** 覆盖恢复的故障注入点（生产不注册；测试用于验证失败回滚）。 */
    public interface RestoreFaultInjector {
        RestoreFaultInjector NONE = new RestoreFaultInjector() {
        };

        default void afterPreRestoreBackup() {
        }

        default void afterSwap() {
        }
    }

    /** 恢复预览：不包含健康内容，只有结构信息。 */
    public record RestorePreview(String backupId, String sourceWorkspaceId, String createdAt,
                                 int backupSchemaVersion, int currentSchemaVersion,
                                 boolean requiresMigration, Map<String, Long> tableCounts,
                                 BackupScope scope, int photoCount, boolean photoKeyIncluded,
                                 long totalBytes, List<String> warnings) {
    }

    /** 已解密并完成校验的恢复会话；close() 删除暂存。 */
    public static final class RestoreSession implements AutoCloseable {
        private final BackupIntegrityVerifier.Verification verification;
        private final Path stagingRoot;
        private final RestorePreview preview;

        RestoreSession(BackupIntegrityVerifier.Verification verification, Path stagingRoot,
                       RestorePreview preview) {
            this.verification = verification;
            this.stagingRoot = stagingRoot;
            this.preview = preview;
        }

        public RestorePreview preview() {
            return preview;
        }

        public BackupManifest manifest() {
            return verification.extracted().manifest();
        }

        public Path preparedDatabase() {
            return verification.preparedDatabase();
        }

        public Path extractedFilesDir() {
            return verification.extracted().filesDir();
        }

        public Path stagingRoot() {
            return stagingRoot;
        }

        @Override
        public void close() {
            BackupPaths.deleteRecursivelyQuietly(stagingRoot);
        }
    }

    private final BackupArchiveCodec codec;
    private final BackupIntegrityVerifier verifier;

    public BackupRestoreCoordinator() {
        this(new BackupArchiveCodec(), new BackupIntegrityVerifier());
    }

    public BackupRestoreCoordinator(BackupArchiveCodec codec, BackupIntegrityVerifier verifier) {
        this.codec = codec;
        this.verifier = verifier;
    }

    /** 从加密容器准备恢复：解密、解压、校验、迁移演练均在暂存区。 */
    public RestoreSession prepare(Path container, BackupKeyBundle bundle, Path dataRoot,
                                  BackupProgressListener listener, CancellationToken cancellation) {
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        Path staging = null;
        try {
            staging = BackupPaths.newRestoreDir(dataRoot);
            BackupArchiveCodec.ExtractedBackup extracted = codec.extract(container, bundle, staging,
                    progress, cancel);
            BackupIntegrityVerifier.Verification verification = verifier.verify(extracted, progress,
                    cancel);
            RestorePreview preview = previewOf(verification);
            progress.onStage(BackupStage.DONE, "恢复预览已就绪");
            return new RestoreSession(verification, staging, preview);
        } catch (BackupException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw e;
        } catch (IOException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw new BackupException(BackupException.Code.RESTORE_INTERRUPTED, "准备恢复失败", e);
        } catch (RuntimeException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw e;
        }
    }

    /** 从旧版 ZIP 准备恢复（同样先暂存/校验/迁移演练）。 */
    public RestoreSession prepareLegacyZip(Path zipFile, Path dataRoot,
                                           BackupProgressListener listener,
                                           CancellationToken cancellation) {
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        Path staging = null;
        try {
            staging = BackupPaths.newRestoreDir(dataRoot);
            LegacyZipImporter.Result imported = new LegacyZipImporter().importZip(zipFile, staging,
                    progress, cancel);
            BackupIntegrityVerifier.Verification verification = verifier.verify(imported.extracted(),
                    progress, cancel);
            RestorePreview preview = previewOf(verification);
            progress.onStage(BackupStage.DONE, "旧版备份预览已就绪");
            return new RestoreSession(verification, staging, preview);
        } catch (BackupException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw e;
        } catch (IOException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw new BackupException(BackupException.Code.RESTORE_INTERRUPTED, "准备旧版恢复失败", e);
        }
    }

    private static RestorePreview previewOf(BackupIntegrityVerifier.Verification verification) {
        BackupManifest manifest = verification.extracted().manifest();
        int photos = 0;
        boolean photoKey = false;
        for (BackupFileEntry entry : manifest.entries()) {
            if (entry.kind() == BackupFileEntry.Kind.PHOTO) photos++;
            if (entry.kind() == BackupFileEntry.Kind.PHOTO_KEY) photoKey = true;
        }
        return new RestorePreview(manifest.backupId(), manifest.workspaceId(),
                manifest.createdAt(), verification.backupSchemaVersion(),
                verification.currentSchemaVersion(), verification.requiresMigration(),
                verification.tableCounts(), manifest.scope(), photos, photoKey,
                verification.totalBytes(), verification.warnings());
    }

    /**
     * 恢复为新的本地工作区（默认路径）。
     *
     * <p>创建 PROVISIONING 工作区 → 复制已验证数据库/照片/照片密钥 → 激活前校验 →
     * 标记 VERIFIED 并记录恢复来源。失败标记 FAILED，但当前工作区不变。</p>
     */
    public LocalWorkspace restoreToNewWorkspace(RestoreSession session, WorkspaceRegistry registry,
                                                String displayName, String accountId) {
        if (session == null || registry == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "恢复参数为空");
        }
        LocalWorkspace workspace = registry.createWorkspace(displayName, accountId);
        try {
            copyIntoWorkspace(session, workspace.directory());
            WorkspaceVerification.Result verification = WorkspaceVerification
                    .verifyForActivation(registry.rootDir(), workspace.directory());
            if (!verification.ok()) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "恢复后的工作区校验失败：" + verification.reason());
            }
            int schema = verification.schemaVersion() == null
                    ? BackupIntegrityVerifier.MAX_SUPPORTED_SCHEMA : verification.schemaVersion();
            registry.markWorkspaceVerified(workspace.id(), schema);
            writeRestoreInfo(session, workspace.directory(), "NEW_SPACE");
            registry.logEvent("WORKSPACE_RESTORED", accountId, workspace.id(),
                    "backup=" + session.preview().backupId() + ";mode=NEW_SPACE");
            return registry.findWorkspace(workspace.id()).orElse(workspace);
        } catch (RuntimeException e) {
            registry.markWorkspaceFailed(workspace.id(), "RESTORE_FAILED");
            throw e;
        }
    }

    /**
     * 覆盖当前工作区（高风险）：调用方必须已生成恢复前备份并取得用户确认。
     *
     * <p>先关闭数据库（checkpoint），把当前库/照片/照片密钥移入回滚目录，再复制校验过的
     * 恢复内容；任一步失败按回滚目录恢复。成功后提示安全重启。</p>
     */
    public LocalWorkspace overwriteCurrentWorkspace(RestoreSession session, WorkspaceRegistry registry,
                                                    LocalWorkspace current, Path preRestoreBackup,
                                                    RestoreFaultInjector injector) {
        if (session == null || registry == null || current == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "覆盖恢复参数为空");
        }
        if (preRestoreBackup == null || !Files.isRegularFile(preRestoreBackup)
                || fileSize(preRestoreBackup) <= 0) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT,
                    "覆盖恢复前必须先生成恢复前备份");
        }
        RestoreFaultInjector faults = injector == null ? RestoreFaultInjector.NONE : injector;
        faults.afterPreRestoreBackup();
        Path workspaceDir = current.directory().toAbsolutePath().normalize();
        Path rollback = workspaceDir.resolve(".restore-rollback-" + System.currentTimeMillis());
        List<MoveRecord> moved = new ArrayList<>();
        boolean committed = false;
        try {
            Database.closeForWorkspaceSwitch();
            Files.createDirectories(rollback);
            moveIfExists(workspaceDir.resolve("fitness_analyzer.db"),
                    rollback.resolve("fitness_analyzer.db"), moved);
            moveIfExists(workspaceDir.resolve("fitness_analyzer.db-wal"),
                    rollback.resolve("fitness_analyzer.db-wal"), moved);
            moveIfExists(workspaceDir.resolve("fitness_analyzer.db-shm"),
                    rollback.resolve("fitness_analyzer.db-shm"), moved);
            moveIfExists(workspaceDir.resolve("photos"), rollback.resolve("photos"), moved);
            moveIfExists(workspaceDir.resolve("vault").resolve("photo.key"),
                    rollback.resolve("vault-photo.key"), moved);
            copyIntoWorkspace(session, workspaceDir);
            faults.afterSwap();
            WorkspaceVerification.Result verification = WorkspaceVerification
                    .verifyForActivation(registry.rootDir(), workspaceDir);
            if (!verification.ok()) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "覆盖恢复后的工作区校验失败：" + verification.reason());
            }
            committed = true;
            writeRestoreInfo(session, workspaceDir, "OVERWRITE");
            registry.logEvent("WORKSPACE_RESTORED", current.createdByAccountId(), current.id(),
                    "backup=" + session.preview().backupId() + ";mode=OVERWRITE");
            BackupPaths.deleteRecursivelyQuietly(rollback);
            return current;
        } catch (IOException e) {
            rollbackOverwrite(workspaceDir, moved, rollback, committed);
            throw new BackupException(BackupException.Code.IO_FAILURE, "覆盖恢复写入失败，已回滚", e);
        } catch (RuntimeException e) {
            rollbackOverwrite(workspaceDir, moved, rollback, committed);
            throw e instanceof BackupException
                    ? e : new BackupException(BackupException.Code.RESTORE_INTERRUPTED,
                    "覆盖恢复失败，已尝试回滚", e);
        } finally {
            if (moved.isEmpty() && !committed) {
                BackupPaths.deleteRecursivelyQuietly(rollback);
            }
        }
    }

    private void copyIntoWorkspace(RestoreSession session, Path workspaceDir) {
        try {
            Files.createDirectories(workspaceDir);
            Path database = workspaceDir.resolve("fitness_analyzer.db");
            Path prepared = session.preparedDatabase();
            Path temp = workspaceDir.resolve(".restore-db-" + java.util.UUID.randomUUID() + ".tmp");
            Files.copy(prepared, temp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(temp, database, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            Files.deleteIfExists(workspaceDir.resolve("fitness_analyzer.db-wal"));
            Files.deleteIfExists(workspaceDir.resolve("fitness_analyzer.db-shm"));
            Path filesDir = session.extractedFilesDir();
            Path photosSource = filesDir.resolve("photos");
            if (Files.isDirectory(photosSource, LinkOption.NOFOLLOW_LINKS)) {
                Path photosTarget = workspaceDir.resolve("photos");
                copyTree(photosSource, photosTarget, "photos/");
            }
            Path keySource = filesDir.resolve("secrets").resolve("photo.key");
            if (Files.isRegularFile(keySource, LinkOption.NOFOLLOW_LINKS)) {
                Path keyTarget = workspaceDir.resolve("vault").resolve("photo.key");
                if (Files.isRegularFile(keyTarget)) {
                    String sourceHash = BackupIntegrityVerifier.hashFile(keySource);
                    String targetHash = BackupIntegrityVerifier.hashFile(keyTarget);
                    if (!sourceHash.equals(targetHash)) {
                        throw new BackupException(BackupException.Code.RESTORE_CONFLICT,
                                "目标工作区已有不同的照片密钥，拒绝覆盖");
                    }
                } else {
                    Files.createDirectories(keyTarget.getParent());
                    Files.copy(keySource, keyTarget, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        } catch (BackupException e) {
            throw e;
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "写入恢复内容失败", e);
        }
    }

    private static void copyTree(Path source, Path target, String prefix) throws IOException {
        List<Path> files = new ArrayList<>();
        try (var stream = Files.walk(source)) {
            stream.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> !Files.isSymbolicLink(path))
                    .forEach(files::add);
        }
        files.sort(Comparator.comparing(Path::toString));
        for (Path file : files) {
            String relative = source.relativize(file).toString().replace('\\', '/');
            Path destination = BackupPaths.resolveInside(target, relative);
            Files.createDirectories(destination.getParent());
            Files.copy(file, destination, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private static void writeRestoreInfo(RestoreSession session, Path workspaceDir, String mode) {
        try {
            BackupManifest manifest = session.manifest();
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("format", "FA-RESTORE-INFO/1");
            info.put("backupId", manifest.backupId());
            info.put("sourceWorkspaceId", manifest.workspaceId());
            info.put("restoredAt", Instant.now().toString());
            info.put("mode", mode);
            info.put("schemaVersion", session.preview().currentSchemaVersion());
            info.put("scope", manifest.scope().toPublicJson());
            info.put("photoKeyIncluded", session.preview().photoKeyIncluded());
            Files.writeString(workspaceDir.resolve("restore-info.json"),
                    BackupJson.stringify(info), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "写入恢复来源记录失败", e);
        }
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return -1;
        }
    }

    private static void rollbackOverwrite(Path workspaceDir, List<MoveRecord> moved, Path rollback,
                                          boolean committed) {
        if (committed) {
            return;
        }
        try {
            Files.deleteIfExists(workspaceDir.resolve("fitness_analyzer.db"));
            Files.deleteIfExists(workspaceDir.resolve("fitness_analyzer.db-wal"));
            Files.deleteIfExists(workspaceDir.resolve("fitness_analyzer.db-shm"));
            BackupPaths.deleteRecursivelyQuietly(workspaceDir.resolve("photos"));
            Files.deleteIfExists(workspaceDir.resolve("vault").resolve("photo.key"));
        } catch (IOException ignored) {
            // 回滚后仍保留原始异常
        }
        rollbackMoves(moved);
        BackupPaths.deleteRecursivelyQuietly(rollback);
        Database.resetForTesting();
    }

    private record MoveRecord(Path source, Path target) {
    }

    private static void moveIfExists(Path source, Path target, List<MoveRecord> moved)
            throws IOException {
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.createDirectories(target.getParent());
        Files.move(source, target);
        moved.add(new MoveRecord(source, target));
    }

    private static void rollbackMoves(List<MoveRecord> moved) {
        for (int index = moved.size() - 1; index >= 0; index--) {
            MoveRecord record = moved.get(index);
            try {
                if (Files.exists(record.target(), LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(record.source().getParent());
                    Files.move(record.target(), record.source(),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ignored) {
                // 回滚尽力而为；保留原始异常供上层报告
            }
        }
    }
}

