package com.fitnessanalyzer.cloud.backup;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 3.5-A 云备份策略。所有值均可通过环境变量覆盖，默认值只适用于本地开发。
 *
 * <p>备份内容始终在桌面端加密；本服务只保存密文对象、服务端重建的公开清单和
 * 客户端加密的恢复密钥信封，不保存明文、恢复口令或数据密钥。</p>
 */
@ConfigurationProperties(prefix = "fa.backup")
public class BackupProperties {

    /** 单个备份明文上限 80 GiB（需求硬上限）。 */
    public static final long MAX_PLAINTEXT_BYTES = 80L * 1024 * 1024 * 1024;
    /** 保留策略 maxBytes 的系统上限 100 GiB。 */
    public static final long MAX_POLICY_BYTES = 100L * 1024 * 1024 * 1024;
    public static final int MIN_CHUNK_SIZE = 65_536;
    public static final int MAX_CHUNK_SIZE = 4_194_304;
    public static final int MAX_CHUNKS = 4_096;

    private String storageDir = "./storage/backups";
    private long uploadTtlHours = 24L;
    private long defaultQuotaBytes = 10L * 1024 * 1024 * 1024;
    private long cleanupIntervalMs = 60_000L;
    private long cleanupInitialDelayMs = 30_000L;
    private long orphanMaxAgeHours = 24L;
    private int deletionMaxAttempts = 10;
    private long maxManifestBytes = 65_536L;
    private long maxJsonRequestBytes = 262_144L;
    private int cleanupBatchSize = 20;
    private boolean cleanupEnabled = true;

    public String getStorageDir() {
        return storageDir;
    }

    public void setStorageDir(String storageDir) {
        this.storageDir = storageDir;
    }

    public long getUploadTtlHours() {
        return uploadTtlHours;
    }

    public void setUploadTtlHours(long uploadTtlHours) {
        this.uploadTtlHours = uploadTtlHours;
    }

    public long getDefaultQuotaBytes() {
        return defaultQuotaBytes;
    }

    public void setDefaultQuotaBytes(long defaultQuotaBytes) {
        this.defaultQuotaBytes = defaultQuotaBytes;
    }

    public long getCleanupIntervalMs() {
        return cleanupIntervalMs;
    }

    public void setCleanupIntervalMs(long cleanupIntervalMs) {
        this.cleanupIntervalMs = cleanupIntervalMs;
    }

    public long getCleanupInitialDelayMs() {
        return cleanupInitialDelayMs;
    }

    public void setCleanupInitialDelayMs(long cleanupInitialDelayMs) {
        this.cleanupInitialDelayMs = cleanupInitialDelayMs;
    }

    public long getOrphanMaxAgeHours() {
        return orphanMaxAgeHours;
    }

    public void setOrphanMaxAgeHours(long orphanMaxAgeHours) {
        this.orphanMaxAgeHours = orphanMaxAgeHours;
    }

    public int getDeletionMaxAttempts() {
        return deletionMaxAttempts;
    }

    public void setDeletionMaxAttempts(int deletionMaxAttempts) {
        this.deletionMaxAttempts = deletionMaxAttempts;
    }

    public long getMaxManifestBytes() {
        return maxManifestBytes;
    }

    public void setMaxManifestBytes(long maxManifestBytes) {
        this.maxManifestBytes = maxManifestBytes;
    }

    public long getMaxJsonRequestBytes() {
        return maxJsonRequestBytes;
    }

    public void setMaxJsonRequestBytes(long maxJsonRequestBytes) {
        this.maxJsonRequestBytes = maxJsonRequestBytes;
    }

    public int getCleanupBatchSize() {
        return cleanupBatchSize;
    }

    public void setCleanupBatchSize(int cleanupBatchSize) {
        this.cleanupBatchSize = cleanupBatchSize;
    }

    public boolean isCleanupEnabled() {
        return cleanupEnabled;
    }

    public void setCleanupEnabled(boolean cleanupEnabled) {
        this.cleanupEnabled = cleanupEnabled;
    }

    /** 上传会话 TTL 的显式校验：配置错误时快速失败。 */
    public long validatedUploadTtlHours() {
        if (uploadTtlHours < 1 || uploadTtlHours > 24 * 30) {
            throw new IllegalStateException("fa.backup.upload-ttl-hours must be 1..720");
        }
        return uploadTtlHours;
    }

    public long maxChunkBodyBytes() {
        return MAX_CHUNK_SIZE;
    }

    /** 规范化后的绝对存储根目录；启动时由 LocalFileBackupObjectStore 创建。 */
    public java.nio.file.Path storageRoot() {
        return java.nio.file.Path.of(storageDir).toAbsolutePath().normalize();
    }
}