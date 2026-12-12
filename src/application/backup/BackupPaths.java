package application.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

/**
 * 备份相关目录与路径边界。
 *
 * <p>所有路径都由调用方提供的绝对 dataRoot 派生；备份暂存、恢复暂存、本地备份目录、
 * 密钥目录都在工作区或数据根内。任何来自清单/容器的相对路径都必须经过
 * {@link #resolveInside(Path, String)} 校验，禁止绝对路径、父目录与符号链接逃逸。</p>
 */
public final class BackupPaths {

    /** 本地备份目录（工作区内，不进入备份本身）。 */
    public static final String BACKUP_DIR = "backups";

    /** 云备份本地配置目录（工作区内，不进入备份本身）。 */
    public static final String CLOUD_CONFIG_DIR = "backup";

    /** 数据根下的备份暂存目录。 */
    public static final String STAGING_DIR = "backup-temp";

    /** 数据根下的恢复暂存目录。 */
    public static final String RESTORE_DIR = "restore";

    /** 数据根下的本地备份密钥目录（DPAPI 保护）。 */
    public static final String KEY_DIR = "backup-keys";

    private BackupPaths() {
    }

    public static Path stagingRoot(Path dataRoot) {
        return requireRoot(dataRoot).resolve(STAGING_DIR);
    }

    public static Path newStagingDir(Path dataRoot, String prefix) throws IOException {
        Path root = stagingRoot(dataRoot);
        Files.createDirectories(root);
        return Files.createDirectory(root.resolve(prefix + "-" + UUID.randomUUID()));
    }

    public static Path restoreRoot(Path dataRoot) {
        return requireRoot(dataRoot).resolve(RESTORE_DIR);
    }

    public static Path newRestoreDir(Path dataRoot) throws IOException {
        Path root = restoreRoot(dataRoot);
        Files.createDirectories(root);
        return Files.createDirectory(root.resolve("restore-" + UUID.randomUUID()));
    }

    public static Path localBackupDir(Path workspaceDir) {
        return requireRoot(workspaceDir).resolve(BACKUP_DIR);
    }

    public static Path cloudConfigFile(Path workspaceDir) {
        return requireRoot(workspaceDir).resolve(CLOUD_CONFIG_DIR).resolve("cloud-backup.json");
    }

    public static Path keyDir(Path dataRoot, String workspaceId) {
        return requireRoot(dataRoot).resolve(KEY_DIR).resolve(requireSafeName(workspaceId));
    }

    /**
     * 把清单中的相对路径解析到 base 内。
     *
     * @throws BackupException 路径为空、绝对、包含父目录跳转、解析后越界
     */
    public static Path resolveInside(Path base, String relative) {
        Path root = requireRoot(base);
        if (relative == null || relative.isBlank()) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份条目路径为空");
        }
        String normalized = relative.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.contains("../") || normalized.equals("..")
                || normalized.startsWith("../") || normalized.contains(":/")) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "备份条目路径非法：" + relative);
        }
        Path resolved = root.resolve(normalized).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                    "备份条目路径越界：" + relative);
        }
        return resolved;
    }

    /** 删除临时目录（尽力而为）；失败不影响主结果。 */
    public static void deleteRecursivelyQuietly(Path path) {
        if (path == null) return;
        try (var stream = Files.walk(path)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                    // 清理失败不覆盖原始异常
                }
            });
        } catch (IOException ignored) {
            // 同上
        }
    }

    public static Path requireRoot(Path path) {
        if (path == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "目录不能为空");
        }
        return path.toAbsolutePath().normalize();
    }

    public static boolean isSymlink(Path path) {
        return Files.isSymbolicLink(path);
    }

    static String requireSafeName(String value) {
        if (value == null || value.isBlank()) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "标识不能为空");
        }
        String text = value.trim();
        if (text.length() < 3 || text.length() > 100) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "标识长度非法");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!allowed) {
                throw new BackupException(BackupException.Code.INVALID_ARGUMENT,
                        "标识包含非法字符");
            }
        }
        return text;
    }

    /** 真实路径必须仍在 root 内；用于恢复写入前的二次校验。 */
    public static Path requireRealInside(Path root, Path candidate) {
        try {
            Path realRoot = requireRoot(root).toRealPath(LinkOption.NOFOLLOW_LINKS);
            Path parent = candidate.toAbsolutePath().normalize().getParent();
            if (parent == null) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "恢复路径非法");
            }
            Files.createDirectories(parent);
            Path realParent = parent.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (!realParent.startsWith(realRoot)) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "恢复路径越界：" + candidate);
            }
            return candidate;
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "校验恢复路径失败", e);
        }
    }
}

