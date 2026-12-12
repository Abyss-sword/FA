package application;

/**
 * 应用服务层统一异常。
 *
 * <p>M1 用错误码表达服务契约语义，让 UI 不必理解 SQLException / StorageException：
 * <ul>
 *   <li>{@link Code#CONFLICT}：乐观锁 revision 不匹配（HTTP 409）；</li>
 *   <li>{@link Code#NOT_FOUND}：目标不存在（HTTP 404）；</li>
 *   <li>{@link Code#INVALID}：参数非法（HTTP 422）；</li>
 *   <li>{@link Code#INTERNAL}：存储层失败等内部错误（HTTP 500）。</li>
 * </ul>
 */
public class DomainError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 领域错误码。 */
    public enum Code {
        CONFLICT,
        NOT_FOUND,
        INVALID,
        INTERNAL
    }

    private final Code code;

    public DomainError(Code code) {
        this(code, defaultMessage(code));
    }

    public DomainError(Code code, String message) {
        super(message);
        this.code = code;
    }

    public DomainError(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }

    /** 映射到 HTTP 状态码，供未来本地 HTTP/前端协议复用（M1 无网络层）。 */
    public int httpStatus() {
        return switch (code) {
            case CONFLICT -> 409;
            case NOT_FOUND -> 404;
            case INVALID -> 422;
            case INTERNAL -> 500;
        };
    }

    private static String defaultMessage(Code code) {
        return switch (code) {
            case CONFLICT -> "版本冲突";
            case NOT_FOUND -> "目标不存在";
            case INVALID -> "参数非法";
            case INTERNAL -> "内部错误";
        };
    }
}
