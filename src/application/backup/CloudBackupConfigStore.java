package application.backup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import util.AppLog;

/** 云备份本地配置读写（原子写；损坏时只记日志并回退默认禁用，不伪造状态）。 */
public final class CloudBackupConfigStore {

    private final Path workspaceDir;

    public CloudBackupConfigStore(Path workspaceDir) {
        this.workspaceDir = BackupPaths.requireRoot(workspaceDir);
    }

    public Path file() {
        return BackupPaths.cloudConfigFile(workspaceDir);
    }

    public CloudBackupConfig load() {
        Path path = file();
        if (!Files.isRegularFile(path)) {
            return CloudBackupConfig.disabled();
        }
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            return CloudBackupConfig.fromJson(BackupJson.parseObject(text));
        } catch (IOException | RuntimeException e) {
            AppLog.warn("读取云备份配置失败，按未启用处理：" + e.getMessage());
            return CloudBackupConfig.disabled();
        }
    }

    public void save(CloudBackupConfig config) {
        if (config == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "云备份配置为空");
        }
        Path target = file();
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".cloud-backup-", ".tmp");
            try {
                Files.writeString(temp, BackupJson.stringify(config.toJson()), StandardCharsets.UTF_8);
                try {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "写入云备份配置失败", e);
        }
    }
}

