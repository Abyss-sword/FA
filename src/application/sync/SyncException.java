package application.sync;

/** 同步领域异常：带稳定错误码，UI/后台任务据此映射文案，不把云端异常直接抛给主流程。 */
public final class SyncException extends RuntimeException {

    /** 稳定错误分类。 */
    public enum Code {
        /** 参数不合法。 */
        INVALID_ARGUMENT,
        /** 同步记录结构/字段不合法。 */
        INVALID_RECORD,
        /** 加解密失败（密钥错误、AAD 不匹配或内容损坏）。 */
        CRYPTO_FAILURE,
        /** 本机没有可用的备份密钥。 */
        KEY_UNAVAILABLE,
        /** 本地同步状态文件损坏。 */
        CORRUPT_STATE,
        /** 本地同步状态读写失败。 */
        IO_FAILURE,
        /** 云服务未配置。 */
        NOT_CONFIGURED,
        /** 未登录或会话过期。 */
        NOT_SIGNED_IN,
        /** 当前工作区尚未绑定云端工作区。 */
        NOT_BOUND,
        /** 服务端未开放同步（FA_SYNC_ENABLED=false）。 */
        SYNC_NOT_ENABLED,
        /** 本机设备已被撤销。 */
        DEVICE_REVOKED,
        /** 工作区密钥已轮换，必须重新启用同步并重发信封。 */
        REENABLE_REQUIRED,
        /** 网络不可用。 */
        NETWORK_ERROR,
        /** 服务端 5xx。 */
        SERVER_ERROR,
        /** 服务端状态冲突。 */
        CONFLICT,
        /** 限流。 */
        RATE_LIMITED,
        /** ack 游标非法。 */
        INVALID_CURSOR,
        /** 幂等收据与请求不匹配。 */
        RECEIPT_MISMATCH,
        /** 响应无法解析。 */
        INVALID_RESPONSE,
        /** 本地内部错误。 */
        INTERNAL
    }

    private final Code code;

    public SyncException(Code code, String message) {
        super(message == null ? "" : message);
        this.code = code == null ? Code.INTERNAL : code;
    }

    public SyncException(Code code, String message, Throwable cause) {
        super(message == null ? "" : message, cause);
        this.code = code == null ? Code.INTERNAL : code;
    }

    public Code code() {
        return code;
    }

    /** 是否为“服务端未开放”一类可静默展示的状态（不当作错误弹窗）。 */
    public boolean expectedState() {
        return code == Code.SYNC_NOT_ENABLED || code == Code.NOT_CONFIGURED
                || code == Code.NOT_SIGNED_IN || code == Code.NOT_BOUND
                || code == Code.KEY_UNAVAILABLE || code == Code.REENABLE_REQUIRED
                || code == Code.DEVICE_REVOKED;
    }

    @Override
    public String toString() {
        return "SyncException{" + code + ": " + getMessage() + "}";
    }
}
