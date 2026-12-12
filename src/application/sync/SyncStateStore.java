package application.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import util.AppLog;

/**
 * 本地同步状态与公开密钥信封存储。
 *
 * <p>状态文件 {@code <workspace>/sync/sync-state.json} 只包含：开关、游标、最近同步时间、
 * 设备键、工作区/密钥版本与已发布日程 revision 摘要；<strong>不含任何密钥或恢复凭据</strong>。
 * 原子写（临时文件 + move），损坏时按禁用处理并保留原文件。</p>
 *
 * <p>{@code key-envelope.json} 单独保存契约 §2 的公开信封（本身已加密，可被服务端看到），
 * 便于网络恢复后幂等重发，不进入状态文件。</p>
 */
public final class SyncStateStore {

    public static final String FORMAT = "FA-SYNC-STATE/1";
    public static final String STATE_FILE = "sync-state.json";
    public static final String ENVELOPE_FILE = "key-envelope.json";

    private static final Set<String> STATE_FIELDS = Set.of("format", "enabled", "workspaceId",
            "deviceId", "keyVersion", "lastAckSeq", "lastSyncAt", "lastAttemptAt",
            "syncAvailable", "lastErrorCode", "publishedSchedules", "envelopeRevision");
    private static final Set<String> PUBLISHED_FIELDS = Set.of("revision", "payloadSha256");

    /** 已发布日程摘要；payloadSha256 是上一次发布的密文 payload 哈希。 */
    public record PublishedSchedule(int revision, String payloadSha256) {
        public PublishedSchedule {
            if (revision < 1) {
                throw new IllegalArgumentException("revision 必须 >= 1");
            }
            payloadSha256 = payloadSha256 == null ? "" : payloadSha256;
        }
    }

    /** 同步状态；不可变快照。 */
    public record SyncState(boolean enabled, String workspaceId, String deviceId, int keyVersion,
                            long lastAckSeq, String lastSyncAt, String lastAttemptAt,
                            Boolean syncAvailable, String lastErrorCode,
                            Map<String, PublishedSchedule> publishedSchedules,
                            int envelopeRevision) {
        public SyncState {
            workspaceId = workspaceId == null ? "" : workspaceId;
            deviceId = deviceId == null ? "" : deviceId;
            if (keyVersion < 0) {
                keyVersion = 0;
            }
            if (lastAckSeq < 0) {
                lastAckSeq = 0;
            }
            if (envelopeRevision < 0) {
                envelopeRevision = 0;
            }
            lastSyncAt = blankToNull(lastSyncAt);
            lastAttemptAt = blankToNull(lastAttemptAt);
            lastErrorCode = blankToNull(lastErrorCode);
            publishedSchedules = publishedSchedules == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(publishedSchedules));
        }

        public static SyncState disabled() {
            return new SyncState(false, "", "", 0, 0, null, null, null, null, Map.of(), 0);
        }

        public SyncState withEnabled(boolean value, String workspaceId, String deviceId,
                                     int keyVersion) {
            return new SyncState(value, workspaceId, deviceId, keyVersion, lastAckSeq, lastSyncAt,
                    lastAttemptAt, syncAvailable, lastErrorCode, publishedSchedules,
                    envelopeRevision);
        }

        public SyncState withAttempt(String at) {
            return new SyncState(enabled, workspaceId, deviceId, keyVersion, lastAckSeq,
                    lastSyncAt, at, syncAvailable, lastErrorCode, publishedSchedules,
                    envelopeRevision);
        }

        public SyncState withResult(long ackSeq, String syncAt, boolean available) {
            return new SyncState(enabled, workspaceId, deviceId, keyVersion, ackSeq, syncAt,
                    lastAttemptAt, available, null, publishedSchedules, envelopeRevision);
        }

        public SyncState withError(String code, Boolean available) {
            return new SyncState(enabled, workspaceId, deviceId, keyVersion, lastAckSeq,
                    lastSyncAt, lastAttemptAt, available, code, publishedSchedules,
                    envelopeRevision);
        }

        public SyncState withPublished(Map<String, PublishedSchedule> published) {
            return new SyncState(enabled, workspaceId, deviceId, keyVersion, lastAckSeq,
                    lastSyncAt, lastAttemptAt, syncAvailable, lastErrorCode, published,
                    envelopeRevision);
        }

        /** 密钥信封 revision（契约 §2：同 entityId 轮换后必须递增）。 */
        public SyncState withEnvelopeRevision(int revision) {
            return new SyncState(enabled, workspaceId, deviceId, keyVersion, lastAckSeq,
                    lastSyncAt, lastAttemptAt, syncAvailable, lastErrorCode, publishedSchedules,
                    revision);
        }
    }

    private final Path directory;
    private final Path stateFile;
    private final Path envelopeFile;

    public SyncStateStore(Path workspaceDir) {
        if (workspaceDir == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "工作区目录为空");
        }
        this.directory = workspaceDir.resolve("sync").toAbsolutePath().normalize();
        this.stateFile = directory.resolve(STATE_FILE);
        this.envelopeFile = directory.resolve(ENVELOPE_FILE);
    }

    public Path stateFile() {
        return stateFile;
    }

    public Path envelopeFile() {
        return envelopeFile;
    }

    /** 读取状态；文件不存在或损坏时返回 disabled（绝不静默启用）。 */
    public SyncState load() {
        if (!Files.isRegularFile(stateFile)) {
            return SyncState.disabled();
        }
        try {
            String text = Files.readString(stateFile, StandardCharsets.UTF_8);
            Map<String, Object> root = SyncJson.parseObject(text, "同步状态");
            SyncJson.requireKeys(root, "同步状态", STATE_FIELDS.toArray(String[]::new));
            if (!FORMAT.equals(SyncJson.requireString(root, "format", "同步状态"))) {
                throw corrupt("同步状态格式不匹配");
            }
            boolean enabled = SyncJson.requireBoolean(root, "enabled", "同步状态");
            String workspaceId = SyncJson.optionalString(root, "workspaceId", "同步状态");
            String deviceId = SyncJson.optionalString(root, "deviceId", "同步状态");
            int keyVersion = SyncJson.optionalInt(root, "keyVersion", "同步状态", 0,
                    Integer.MAX_VALUE) == null ? 0
                    : SyncJson.optionalInt(root, "keyVersion", "同步状态", 0, Integer.MAX_VALUE);
            long lastAckSeq = SyncJson.requireLong(root, "lastAckSeq", "同步状态", 0,
                    Long.MAX_VALUE);
            String lastSyncAt = SyncJson.optionalString(root, "lastSyncAt", "同步状态");
            String lastAttemptAt = SyncJson.optionalString(root, "lastAttemptAt", "同步状态");
            Boolean syncAvailable = optionalBoolean(root.get("syncAvailable"));
            String lastErrorCode = SyncJson.optionalString(root, "lastErrorCode", "同步状态");
            Integer envelopeRevision = SyncJson.optionalInt(root, "envelopeRevision", "同步状态",
                    0, 1_000_000);
            Map<String, PublishedSchedule> published = new LinkedHashMap<>();
            Object rawPublished = root.get("publishedSchedules");
            if (rawPublished != null) {
                Map<String, Object> publishedMap = objectOf(rawPublished, "publishedSchedules");
                for (Map.Entry<String, Object> entry : publishedMap.entrySet()) {
                    Map<String, Object> item = objectOf(entry.getValue(), "publishedSchedules[]");
                    SyncJson.requireKeys(item, "published", PUBLISHED_FIELDS.toArray(String[]::new));
                    int revision = SyncJson.requireInt(item, "revision", "published", 1,
                            1_000_000);
                    String sha = SyncJson.requireString(item, "payloadSha256", "published");
                    published.put(entry.getKey(), new PublishedSchedule(revision, sha));
                }
            }
            return new SyncState(enabled, workspaceId, deviceId, keyVersion, lastAckSeq,
                    lastSyncAt, lastAttemptAt, syncAvailable, lastErrorCode, published,
                    envelopeRevision == null ? 0 : envelopeRevision);
        } catch (IOException e) {
            AppLog.warn("读取同步状态失败，按未启用处理：" + e.getMessage());
            return SyncState.disabled();
        } catch (RuntimeException e) {
            AppLog.warn("同步状态损坏，按未启用处理：" + e.getMessage());
            return SyncState.disabled();
        }
    }

    /** 原子写入；失败抛 IO_FAILURE。 */
    public void save(SyncState state) {
        if (state == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "同步状态为空");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT);
        root.put("enabled", state.enabled());
        root.put("workspaceId", state.workspaceId());
        root.put("deviceId", state.deviceId());
        root.put("keyVersion", state.keyVersion());
        root.put("lastAckSeq", state.lastAckSeq());
        root.put("lastSyncAt", state.lastSyncAt());
        root.put("lastAttemptAt", state.lastAttemptAt());
        root.put("syncAvailable", state.syncAvailable());
        root.put("lastErrorCode", state.lastErrorCode());
        root.put("envelopeRevision", state.envelopeRevision());
        Map<String, Object> published = new LinkedHashMap<>();
        state.publishedSchedules().forEach((entityId, item) -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("revision", item.revision());
            entry.put("payloadSha256", item.payloadSha256());
            published.put(entityId, entry);
        });
        root.put("publishedSchedules", published);
        writeAtomically(stateFile, SyncJson.write(root));
    }

    /** 读取公开密钥信封 JSON；不存在返回 null。 */
    public String loadEnvelope() {
        if (!Files.isRegularFile(envelopeFile)) {
            return null;
        }
        try {
            String text = Files.readString(envelopeFile, StandardCharsets.UTF_8).trim();
            return text.isEmpty() ? null : text;
        } catch (IOException e) {
            AppLog.warn("读取同步密钥信封失败：" + e.getMessage());
            return null;
        }
    }

    /** 保存公开密钥信封（已加密，可安全落盘/重发）。 */
    public void saveEnvelope(String envelopeJson) {
        if (envelopeJson == null || envelopeJson.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "同步密钥信封为空");
        }
        writeAtomically(envelopeFile, envelopeJson.trim());
    }

    public void clearEnvelope() {
        try {
            Files.deleteIfExists(envelopeFile);
        } catch (IOException e) {
            AppLog.warn("删除同步密钥信封失败：" + e.getMessage());
        }
    }

    private void writeAtomically(Path target, String content) {
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".fa-sync-", ".tmp");
            try {
                Files.writeString(temp, content, StandardCharsets.UTF_8);
                try {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new SyncException(SyncException.Code.IO_FAILURE, "写入同步状态失败", e);
        }
    }

    private static Boolean optionalBoolean(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        throw corrupt("syncAvailable 不是布尔值");
    }

    private static Map<String, Object> objectOf(Object value, String what) {
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put("value", value);
        return SyncJson.requireObject(wrapped, "value", what);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static SyncException corrupt(String message) {
        return new SyncException(SyncException.Code.CORRUPT_STATE, message);
    }
}
