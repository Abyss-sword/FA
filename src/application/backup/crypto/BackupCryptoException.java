package application.backup.crypto;

/**
 * 备份加密/密钥恢复基础设施的统一失败类型。
 *
 * <p>安全边界：本异常的文案只描述动作（读取、解密、校验）和固定原因分类，
 * 绝不包含工作区主密钥、备份 DEK、恢复凭据、明文载荷、DPAPI blob 或文件内容。
 * 调用方可以把 {@link #code()} 直接用于界面提示/诊断分类。</p>
 */
public final class BackupCryptoException extends RuntimeException {

    /** 失败分类。调用方应优先按分类处理，而不是匹配消息文本。 */
    public enum Code {
        /** 当前工作区尚无备份密钥。 */
        NO_KEY,
        /** 本机密钥保护器不可用（例如非 Windows 或 DPAPI 失败）。 */
        KEY_STORE_UNAVAILABLE,
        /** 密钥库/信封/容器结构损坏、字段越界或绑定不一致。 */
        CORRUPT_CONTAINER,
        /** 使用了错误的工作区密钥/DEK，或密钥版本不匹配。 */
        WRONG_KEY,
        /** 恢复凭据错误（AES-GCM 认证失败）。 */
        WRONG_RECOVERY_CREDENTIAL,
        /** 格式/算法版本不受支持。 */
        UNSUPPORTED_VERSION,
        /** 超出本实现声明的资源上限。 */
        LIMIT_EXCEEDED,
        /** 调用参数不合法。 */
        INVALID_ARGUMENT
    }

    private final Code code;

    public BackupCryptoException(Code code, String message) {
        super(requireCode(code) + ": " + requireMessage(message), null, false, false);
        this.code = code;
    }

    /** 诊断用构造：底层原因只允许是本机 I/O/密码学异常，不得携带密钥材料。 */
    public BackupCryptoException(Code code, String message, Throwable cause) {
        super(requireCode(code) + ": " + requireMessage(message), cause, false, false);
        this.code = code;
    }

    public Code code() {
        return code;
    }

    private static Code requireCode(Code code) {
        if (code == null) {
            throw new IllegalArgumentException("错误分类为空");
        }
        return code;
    }

    private static String requireMessage(String message) {
        return message == null || message.isBlank() ? "备份加密操作失败" : message;
    }
}
