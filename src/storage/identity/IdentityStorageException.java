package storage.identity;

/** 本地身份注册库异常：与业务 StorageException 分开，避免启动阶段误触发业务库初始化。 */
public class IdentityStorageException extends RuntimeException {
    public IdentityStorageException(String message) {
        super(message);
    }

    public IdentityStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}