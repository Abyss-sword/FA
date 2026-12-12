package application.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.BackupKeyBundle;
import application.backup.crypto.WorkspaceKeyStore;
import application.cloud.credentials.WindowsDpapiKeyProtector;
import application.backup.crypto.LocalKeyProtector;

/**
 * 本地加密备份（3.5-A 统一核心的本地路径）。
 *
 * <p>使用与云备份相同的快照/容器/密钥实现，产物落在工作区 {@code backups/} 下；
 * 每份备份配一份不含健康内容的回执 JSON，便于历史列表与恢复定位。本地备份不依赖
 * 账号/云服务，但在密钥不可用（非 Windows 或无 DPAPI）时失败闭合，不会写明文备份。</p>
 */
public final class LocalBackupService implements AutoCloseable {

    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final Path dataRoot;
    private final Path workspaceDir;
    private final String workspaceId;
    private final WorkspaceKeyStore keyStore;
    private final BackupSnapshotService snapshots;
    private final BackupArchiveCodec codec;
    private final BackupRestoreCoordinator restores;

    public LocalBackupService(Path dataRoot, Path workspaceDir, String workspaceId) {
        this(dataRoot, workspaceDir, workspaceId, new WindowsDpapiKeyProtector());
    }

    public LocalBackupService(Path dataRoot, Path workspaceDir, String workspaceId,
                              LocalKeyProtector protector) {
        this.dataRoot = BackupPaths.requireRoot(dataRoot);
        this.workspaceDir = BackupPaths.requireRoot(workspaceDir);
        this.workspaceId = BackupPaths.requireSafeName(workspaceId);
        this.keyStore = new WorkspaceKeyStore(this.dataRoot, this.workspaceId, protector);
        this.snapshots = new BackupSnapshotService(this.dataRoot, this.workspaceDir, this.workspaceId);
        this.codec = new BackupArchiveCodec();
        this.restores = new BackupRestoreCoordinator();
    }

    /** 本地备份文件（回执 + 文件）。 */
    public record LocalBackup(BackupReceipt receipt, Path file, Path receiptFile) {
    }

    /**
     * 创建本地加密备份。
     *
     * @throws BackupException KEY_UNAVAILABLE 当本地密钥保护不可用
     */
    public LocalBackup create(BackupScope scope, BackupProgressListener listener,
                              CancellationToken cancellation) {
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        BackupKeyBundle bundle = ensureKey();
        BackupSnapshotService.BackupSnapshot snapshot = snapshots.create(scope, progress, cancel);
        Path target = null;
        try {
            BackupManifest manifest = snapshot.manifest();
            Path backupDir = BackupPaths.localBackupDir(workspaceDir);
            Files.createDirectories(backupDir);
            String fileName = STAMP.format(Instant.now()) + "-" + manifest.backupId() + ".fabin";
            target = backupDir.resolve(fileName);
            progress.onStage(BackupStage.LOCAL_WRITE, "写入本地备份");
            BackupArchiveCodec.ArchiveResult result = codec.write(snapshot, target, bundle,
                    progress, cancel);
            BackupPublicManifest publicManifest = result.publicManifest();
            BackupReceipt receipt = new BackupReceipt(BackupReceipt.FORMAT, fileName,
                    manifest.backupId(), manifest.createdAt(), manifest.schemaVersion(),
                    bundle.keyVersion(), publicManifest.chunkSize(), publicManifest.chunkCount(),
                    publicManifest.plaintextBytes(), publicManifest.ciphertextBytes(),
                    publicManifest.contentSha256(), manifest.scope(), manifest.photoKeyIncluded(),
                    manifest.appVersion());
            Path receiptFile = backupDir.resolve(fileName + ".json");
            writeAtomically(receiptFile, receiptText(receipt));
            progress.onStage(BackupStage.DONE, "本地备份完成");
            return new LocalBackup(receipt, target, receiptFile);
        } catch (IOException e) {
            if (target != null) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException ignored) {
                    // 清理失败不影响错误
                }
            }
            throw new BackupException(BackupException.Code.IO_FAILURE, "写入本地备份失败", e);
        } finally {
            snapshot.deleteStaging();
        }
    }

    /** 列出本地备份（按创建时间倒序；损坏回执跳过并记录到日志）。 */
    public List<LocalBackup> list() {
        Path backupDir = BackupPaths.localBackupDir(workspaceDir);
        List<LocalBackup> result = new ArrayList<>();
        if (!Files.isDirectory(backupDir)) {
            return result;
        }
        try (var stream = Files.list(backupDir)) {
            stream.filter(path -> path.getFileName().toString().endsWith(".fabin.json"))
                    .forEach(receiptFile -> {
                        try {
                            BackupReceipt receipt = BackupReceipt.fromJsonText(
                                    Files.readString(receiptFile, StandardCharsets.UTF_8));
                            Path file = backupDir.resolve(receipt.fileName());
                            if (Files.isRegularFile(file)) {
                                result.add(new LocalBackup(receipt, file, receiptFile));
                            }
                        } catch (RuntimeException | IOException e) {
                            util.AppLog.warn("跳过损坏的本地备份回执：" + receiptFile.getFileName());
                        }
                    });
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "列出本地备份失败", e);
        }
        result.sort(Comparator.comparing((LocalBackup backup) -> backup.receipt().createdAt()).reversed());
        return result;
    }

    /** 删除本地备份（文件 + 回执）。 */
    public void delete(LocalBackup backup) {
        if (backup == null) {
            return;
        }
        try {
            Files.deleteIfExists(backup.file());
            Files.deleteIfExists(backup.receiptFile());
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "删除本地备份失败", e);
        }
    }

    /** 准备本地恢复；使用该备份的 keyVersion 对应 DEK。 */
    public BackupRestoreCoordinator.RestoreSession prepareRestore(LocalBackup backup,
                                                                  BackupProgressListener listener,
                                                                  CancellationToken cancellation) {
        if (backup == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "本地备份为空");
        }
        BackupKeyBundle bundle;
        try {
            bundle = keyStore.forVersion(backup.receipt().keyVersion());
        } catch (RuntimeException e) {
            throw new BackupException(BackupException.Code.KEY_UNAVAILABLE,
                    "本地备份密钥不可用（无法解密该版本）", e);
        }
        return restores.prepare(backup.file(), bundle, dataRoot, listener, cancellation);
    }

    /** 初始化/读取本地密钥；DPAPI 不可用时失败闭合。 */
    public BackupKeyBundle ensureKey() {
        try {
            return keyStore.hasKey() ? keyStore.current() : keyStore.initialize();
        } catch (BackupCryptoException e) {
            throw new BackupException(BackupException.Code.KEY_UNAVAILABLE,
                    "本地备份密钥不可用：" + e.getMessage(), e);
        }
    }

    public int currentKeyVersion() {
        return keyStore.currentKeyVersion();
    }

    public BackupKeyBundle rotateKey() {
        try {
            return keyStore.rotate();
        } catch (BackupCryptoException e) {
            throw new BackupException(BackupException.Code.KEY_UNAVAILABLE, "轮换本地备份密钥失败", e);
        }
    }

    private static String receiptText(BackupReceipt receipt) {
        return BackupJson.stringify(receipt.toJson());
    }

    private static void writeAtomically(Path target, String text) throws IOException {
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".receipt-", ".tmp");
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public void close() {
        // 密钥材料在每次调用内解析并在方法结束时清零；本服务不持有常驻密钥句柄。
    }
}

