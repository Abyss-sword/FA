package application.backup;

/** 备份阶段（UI 进度与测试断言共用）。 */
public enum BackupStage {
    SNAPSHOT,
    FILTER,
    VERIFY,
    ARCHIVE,
    ENCRYPT,
    LOCAL_WRITE,
    UPLOAD,
    DOWNLOAD,
    DECRYPT,
    RESTORE_PREPARE,
    RESTORE_APPLY,
    DONE
}

