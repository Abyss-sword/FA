package application.cloud.credentials;

/**
 * Windows 安全令牌存储失败（适配器不可用、DPAPI 调用失败、文件写入/删除失败）。
 *
 * <p>本异常的消息只使用固定文案与退出码/超时等非敏感信息，绝不包含令牌、
 * DPAPI 明文、PowerShell 输出或令牌文件内容。调用方可以把消息直接写入诊断日志。</p>
 */
public final class CloudTokenStorageException extends RuntimeException {

    public CloudTokenStorageException(String message) {
        super(message);
    }

    /**
     * 诊断用构造：保留底层 I/O 原因（只可能含本机文件路径，不含令牌/DPAPI 明文）。
     * 消息仍使用调用方提供的固定文案。
     */
    public CloudTokenStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
