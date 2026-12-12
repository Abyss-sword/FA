package com.fitnessanalyzer.cloud.backup;

/** 对象存储失败；消息只包含操作类别，绝不包含密文或密钥。 */
public class BackupStorageException extends RuntimeException {

    public BackupStorageException(String message) {
        super(message);
    }

    public BackupStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
