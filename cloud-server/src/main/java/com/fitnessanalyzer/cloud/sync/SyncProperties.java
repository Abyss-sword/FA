package com.fitnessanalyzer.cloud.sync;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 3.5-B Lite 同步开关与硬上限。
 *
 * <p>默认关闭；只有授权测试环境才通过 {@code FA_SYNC_ENABLED=true} 打开。关闭时所有
 * sync 端点返回 403 {@code sync_not_enabled}。本类中的契约硬上限（单批 100 条、单条
 * payload 262144 字符、请求体 1 MiB、每页 500 条）不允许通过配置突破。</p>
 */
@ConfigurationProperties(prefix = "fa.sync")
public class SyncProperties {

    public static final int HARD_MAX_RECORDS_PER_BATCH = 100;
    public static final int HARD_MAX_PAYLOAD_CHARS = 262_144;
    public static final long HARD_MAX_REQUEST_BYTES = 1_048_576L;
    public static final int HARD_MAX_CHANGES_LIMIT = 500;

    private boolean enabled = false;
    private int maxRecordsPerBatch = HARD_MAX_RECORDS_PER_BATCH;
    private int maxPayloadChars = HARD_MAX_PAYLOAD_CHARS;
    private long maxRequestBytes = HARD_MAX_REQUEST_BYTES;
    private int rateLimitPerMinute = 60;
    private int defaultChangesLimit = 100;
    private int maxChangesLimit = HARD_MAX_CHANGES_LIMIT;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxRecordsPerBatch() {
        return maxRecordsPerBatch;
    }

    public void setMaxRecordsPerBatch(int maxRecordsPerBatch) {
        this.maxRecordsPerBatch = maxRecordsPerBatch;
    }

    public int getMaxPayloadChars() {
        return maxPayloadChars;
    }

    public void setMaxPayloadChars(int maxPayloadChars) {
        this.maxPayloadChars = maxPayloadChars;
    }

    public long getMaxRequestBytes() {
        return maxRequestBytes;
    }

    public void setMaxRequestBytes(long maxRequestBytes) {
        this.maxRequestBytes = maxRequestBytes;
    }

    public int getRateLimitPerMinute() {
        return rateLimitPerMinute;
    }

    public void setRateLimitPerMinute(int rateLimitPerMinute) {
        this.rateLimitPerMinute = rateLimitPerMinute;
    }

    public int getDefaultChangesLimit() {
        return defaultChangesLimit;
    }

    public void setDefaultChangesLimit(int defaultChangesLimit) {
        this.defaultChangesLimit = defaultChangesLimit;
    }

    public int getMaxChangesLimit() {
        return maxChangesLimit;
    }

    public void setMaxChangesLimit(int maxChangesLimit) {
        this.maxChangesLimit = maxChangesLimit;
    }

    public int validatedMaxRecordsPerBatch() {
        if (maxRecordsPerBatch < 1 || maxRecordsPerBatch > HARD_MAX_RECORDS_PER_BATCH) {
            throw new IllegalStateException("fa.sync.max-records-per-batch must be 1..100");
        }
        return maxRecordsPerBatch;
    }

    public int validatedMaxPayloadChars() {
        if (maxPayloadChars < 1 || maxPayloadChars > HARD_MAX_PAYLOAD_CHARS) {
            throw new IllegalStateException("fa.sync.max-payload-chars must be 1..262144");
        }
        return maxPayloadChars;
    }

    public long validatedMaxRequestBytes() {
        if (maxRequestBytes < 1 || maxRequestBytes > HARD_MAX_REQUEST_BYTES) {
            throw new IllegalStateException("fa.sync.max-request-bytes must be 1..1048576");
        }
        return maxRequestBytes;
    }

    public int validatedRateLimitPerMinute() {
        if (rateLimitPerMinute < 0) {
            throw new IllegalStateException("fa.sync.rate-limit-per-minute must be >= 0");
        }
        return rateLimitPerMinute;
    }

    public int validatedDefaultChangesLimit() {
        int limit = defaultChangesLimit;
        if (limit < 1 || limit > validatedMaxChangesLimit()) {
            throw new IllegalStateException(
                    "fa.sync.default-changes-limit must be between 1 and fa.sync.max-changes-limit");
        }
        return limit;
    }

    public int validatedMaxChangesLimit() {
        if (maxChangesLimit < 1 || maxChangesLimit > HARD_MAX_CHANGES_LIMIT) {
            throw new IllegalStateException("fa.sync.max-changes-limit must be 1..500");
        }
        return maxChangesLimit;
    }
}
