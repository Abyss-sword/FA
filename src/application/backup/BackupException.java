package application.backup;

/**
 * 统一备份核心的受控异常。
 *
 * <p>错误码用于 UI/测试断言；message 只描述动作与阶段，绝不包含密钥、恢复凭据、
 * 密文或健康数据内容。</p>
 */
public final class BackupException extends RuntimeException {

    public enum Code {
        SCOPE_INVALID,
        KEY_UNAVAILABLE,
        SNAPSHOT_FAILED,
        INTEGRITY_FAILED,
        ENCRYPTION_FAILED,
        SCHEMA_TOO_NEW,
        SCHEMA_TOO_OLD,
        MIGRATION_REHEARSAL_FAILED,
        DISK_INSUFFICIENT,
        CORRUPT_CONTAINER,
        WRONG_KEY,
        WRONG_RECOVERY_CREDENTIAL,
        RESTORE_INTERRUPTED,
        RESTORE_CONFLICT,
        NOT_CONFIGURED,
        NOT_SIGNED_IN,
        NOT_BOUND,
        ENTITLEMENT_REQUIRED,
        QUOTA_EXCEEDED,
        DEVICE_REVOKED,
        CLOUD_UNAVAILABLE,
        CLOUD_CONFLICT,
        UPLOAD_INCOMPLETE,
        CANCELLED,
        IO_FAILURE,
        INVALID_ARGUMENT
    }

    private final Code code;

    public BackupException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public BackupException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}

