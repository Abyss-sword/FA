package application.backup;

/**
 * 备份内单个文件条目的哈希与大小（来自内部清单）。
 *
 * @param path      容器内相对路径（正斜杠）
 * @param kind      DATABASE / PHOTO / PHOTO_KEY
 * @param sizeBytes 明文字节数
 * @param sha256    明文 SHA-256（小写 hex）
 */
public record BackupFileEntry(String path, Kind kind, long sizeBytes, String sha256) {

    public enum Kind {
        DATABASE,
        PHOTO,
        PHOTO_KEY
    }

    public BackupFileEntry {
        if (path == null || path.isBlank()) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "条目路径为空");
        }
        if (kind == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "条目类型为空");
        }
        if (sizeBytes < 0) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "条目大小非法");
        }
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "条目哈希非法");
        }
    }
}

