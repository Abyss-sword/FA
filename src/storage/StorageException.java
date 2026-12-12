package storage;

/**
 * 数据存储层异常。
 *
 * <p>用于把“数据库/文件读写失败”与“没有数据”区分开：写操作失败时抛出本异常，
 * 由界面层统一捕获并提示用户，而不是静默返回 -1/false 被忽略。
 */
public class StorageException extends RuntimeException {

    public StorageException(String message) {
        super(message);
    }

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
