package storage;

import application.analysis.core.AnalysisDataset;
import application.analysis.core.DatasetSnapshotCodec;
import util.AppLog;
import util.SimpleJson;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 分析数据集快照持久化（3.3 硬化 A：原子保存 + 受控编解码 + 完整性校验）。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>元数据 + JSON 载荷在<strong>单事务单语句</strong>内 upsert，避免“写了元数据没写载荷”；</li>
 *   <li>载荷由 {@link DatasetSnapshotCodec} 生成版本化 JSON 并记录 SHA-256/字节数/记录数；</li>
 *   <li>读取时校验来源、格式、schema、datasetVersion、SHA-256、大小、记录数、counts 与计划身份；</li>
 *   <li>旧 v14 {@code dataset_blob}（Java 序列化）<strong>只识别、绝不反序列化</strong>，返回 {@link LoadStatus#LEGACY_BLOB}；</li>
 *   <li>任何校验失败都不写入、不伪造数据集；{@link #loadFull} 对非 OK 状态返回空。</li>
 * </ul>
 */
public final class AnalysisDatasetSnapshotStorage {

    public static final String SOURCE_LOCAL_SQLITE = "LOCAL_SQLITE";
    public static final String SOURCE_TEST_SYNTHETIC = "TEST_SYNTHETIC";

    public enum LoadStatus {
        OK, MISSING, LEGACY_BLOB, BAD_FORMAT, BAD_SCHEMA, BAD_HASH, OVERSIZE,
        COUNT_MISMATCH, VERSION_MISMATCH, DECODE_ERROR
    }

    /** 快照元数据；新增列为 v15 校验信息，旧调用方仍可用旧 7 参构造器。 */
    public record Snapshot(String planName, String planUuid, String datasetVersion, String signature,
                           String countsJson, String metricsJson, String updatedAt,
                           String payloadFormat, int schemaVersion, String payloadSha256,
                           int payloadBytes, int recordCount, String source, String generatedAt) {
        public Snapshot {
            planName = planName == null ? "" : planName;
            planUuid = planUuid == null ? "" : planUuid;
            datasetVersion = datasetVersion == null ? "" : datasetVersion;
            signature = signature == null ? "" : signature;
            countsJson = countsJson == null ? "{}" : countsJson;
            metricsJson = metricsJson == null ? "[]" : metricsJson;
            updatedAt = updatedAt == null ? "" : updatedAt;
            payloadFormat = payloadFormat == null ? "" : payloadFormat;
            payloadSha256 = payloadSha256 == null ? "" : payloadSha256;
            source = source == null ? "" : source;
            generatedAt = generatedAt == null ? "" : generatedAt;
        }

        /** 旧调用兼容：只含 v13 元数据列。 */
        public Snapshot(String planName, String planUuid, String datasetVersion, String signature,
                        String countsJson, String metricsJson, String updatedAt) {
            this(planName, planUuid, datasetVersion, signature, countsJson, metricsJson, updatedAt,
                    "", 0, "", 0, 0, "", "");
        }
    }

    /** 读取结果：status 决定调用方降级方式；dataset 仅 OK 时非空。 */
    public record LoadOutcome(LoadStatus status, AnalysisDataset dataset, Snapshot metadata) {
        public LoadOutcome {
            status = status == null ? LoadStatus.DECODE_ERROR : status;
        }

        public boolean ok() {
            return status == LoadStatus.OK && dataset != null;
        }
    }

    /**
     * 保存元数据 + JSON 载荷（单事务单语句）。旧调用保持可用，但不写完整载荷。
     */
    public void save(String planName, String planUuid, String datasetVersion, String signature,
                     String countsJson, String metricsJson) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO analysis_dataset_snapshot(plan_name, plan_uuid, dataset_version,
                        signature, counts_json, metrics_json, updated_at)
                    VALUES (?,?,?,?,?,?,?)
                    ON CONFLICT(plan_name, plan_uuid) DO UPDATE SET
                        dataset_version=excluded.dataset_version, signature=excluded.signature,
                        counts_json=excluded.counts_json, metrics_json=excluded.metrics_json,
                        updated_at=excluded.updated_at
                    """)) {
                ps.setString(1, planName == null ? "" : planName);
                ps.setString(2, planUuid == null ? "" : planUuid);
                ps.setString(3, datasetVersion == null ? "" : datasetVersion);
                ps.setString(4, signature == null ? "" : signature);
                ps.setString(5, countsJson == null ? "{}" : countsJson);
                ps.setString(6, metricsJson == null ? "[]" : metricsJson);
                ps.setString(7, Instant.now().toString());
                ps.executeUpdate();
            }
            return null;
        }, "保存数据集快照失败");
    }

    /** 保存完整数据集；来源固定为 LOCAL_SQLITE。 */
    public void saveFull(AnalysisDataset dataset, String signature, String countsJson,
                         String metricsJson) {
        saveFull(dataset, signature, countsJson, metricsJson, SOURCE_LOCAL_SQLITE);
    }

    /** 保存完整数据集：编码 + SHA-256 + 字节数 + 记录数，元数据与载荷同一条 upsert。 */
    public void saveFull(AnalysisDataset dataset, String signature, String countsJson,
                         String metricsJson, String source) {
        if (dataset == null) {
            throw new IllegalArgumentException("dataset 不能为空");
        }
        String normalizedSource = source == null ? "" : source.trim();
        if (!SOURCE_LOCAL_SQLITE.equals(normalizedSource)
                && !SOURCE_TEST_SYNTHETIC.equals(normalizedSource)) {
            throw new IllegalArgumentException("不支持的快照来源：" + source);
        }
        String payload = DatasetSnapshotCodec.encode(dataset);
        String sha256 = DatasetSnapshotCodec.sha256(payload);
        int payloadBytes = payload.getBytes(StandardCharsets.UTF_8).length;
        int recordCount = dataset.sets().size();
        String now = Instant.now().toString();
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO analysis_dataset_snapshot(plan_name, plan_uuid, dataset_version,
                        signature, counts_json, metrics_json, updated_at, dataset_json,
                        payload_format, schema_version, payload_sha256, payload_bytes, record_count,
                        source, generated_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(plan_name, plan_uuid) DO UPDATE SET
                        dataset_version=excluded.dataset_version, signature=excluded.signature,
                        counts_json=excluded.counts_json, metrics_json=excluded.metrics_json,
                        updated_at=excluded.updated_at, dataset_json=excluded.dataset_json,
                        payload_format=excluded.payload_format,
                        schema_version=excluded.schema_version,
                        payload_sha256=excluded.payload_sha256,
                        payload_bytes=excluded.payload_bytes,
                        record_count=excluded.record_count, source=excluded.source,
                        generated_at=excluded.generated_at
                    """)) {
                int index = 1;
                ps.setString(index++, dataset.planName());
                ps.setString(index++, dataset.planUuid());
                ps.setString(index++, dataset.datasetVersion());
                ps.setString(index++, signature == null ? "" : signature);
                ps.setString(index++, countsJson == null ? "{}" : countsJson);
                ps.setString(index++, metricsJson == null ? "[]" : metricsJson);
                ps.setString(index++, now);
                ps.setString(index++, payload);
                ps.setString(index++, DatasetSnapshotCodec.FORMAT);
                ps.setInt(index++, DatasetSnapshotCodec.SCHEMA_VERSION);
                ps.setString(index++, sha256);
                ps.setInt(index++, payloadBytes);
                ps.setInt(index++, recordCount);
                ps.setString(index++, normalizedSource);
                ps.setString(index, dataset.generatedAt().toString());
                ps.executeUpdate();
            }
            return null;
        }, "保存完整数据集快照失败");
    }

    /**
     * 读取并校验完整数据集；所有数据问题映射为 {@link LoadStatus}，不抛异常。
     * 数据库访问失败仍抛 {@link StorageException}（基础设施错误，不是数据状态）。
     */
    public LoadOutcome loadFullChecked(String planName, String planUuid) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT * FROM analysis_dataset_snapshot WHERE plan_name=? AND plan_uuid=?")) {
            ps.setString(1, planName == null ? "" : planName);
            ps.setString(2, planUuid == null ? "" : planUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new LoadOutcome(LoadStatus.MISSING, null, null);
                }
                Snapshot snapshot = readSnapshot(rs);
                return verify(planName == null ? "" : planName, planUuid == null ? "" : planUuid,
                        snapshot, rs.getString("dataset_json"), rs.getString("dataset_blob"));
            }
        } catch (SQLException e) {
            throw new StorageException("读取数据集快照失败", e);
        }
    }

    /** 跨进程 rehydrate；非 OK 一律 empty，绝不反序列化旧 blob。 */
    public Optional<AnalysisDataset> loadFull(String planName, String planUuid) {
        try {
            LoadOutcome outcome = loadFullChecked(planName, planUuid);
            if (outcome.ok()) {
                return Optional.of(outcome.dataset());
            }
            if (outcome.status() == LoadStatus.LEGACY_BLOB) {
                AppLog.warn("数据集快照仍为旧 dataset_blob，已拒绝反序列化：plan=" + planName);
            }
            return Optional.empty();
        } catch (StorageException e) {
            AppLog.warn("读取数据集快照失败（按空处理）：" + e.getMessage());
            return Optional.empty();
        }
    }

    public Optional<Snapshot> load(String planName, String planUuid) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT * FROM analysis_dataset_snapshot WHERE plan_name=? AND plan_uuid=?")) {
            ps.setString(1, planName == null ? "" : planName);
            ps.setString(2, planUuid == null ? "" : planUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(readSnapshot(rs));
            }
        } catch (SQLException e) {
            throw new StorageException("读取数据集快照失败", e);
        }
    }

    private static Snapshot readSnapshot(ResultSet rs) throws SQLException {
        return new Snapshot(rs.getString("plan_name"), rs.getString("plan_uuid"),
                rs.getString("dataset_version"), rs.getString("signature"),
                rs.getString("counts_json"), rs.getString("metrics_json"),
                rs.getString("updated_at"), rs.getString("payload_format"),
                rs.getInt("schema_version"), rs.getString("payload_sha256"),
                rs.getInt("payload_bytes"), rs.getInt("record_count"),
                rs.getString("source"), rs.getString("generated_at"));
    }

    /** 按契约顺序校验：来源/格式/schema/大小/版本/SHA/计数/plan 身份，最后交给 codec 构造对象。 */
    private static LoadOutcome verify(String expectedPlanName, String expectedPlanUuid,
                                      Snapshot snapshot, String payload, String legacyBlob) {
        if (payload == null || payload.isBlank()) {
            if (legacyBlob != null && !legacyBlob.isBlank()) {
                return failure(LoadStatus.LEGACY_BLOB, snapshot);
            }
            return failure(LoadStatus.MISSING, snapshot);
        }
        String source = snapshot.source();
        if (!SOURCE_LOCAL_SQLITE.equals(source) && !SOURCE_TEST_SYNTHETIC.equals(source)) {
            return failure(LoadStatus.BAD_FORMAT, snapshot);
        }
        if (!DatasetSnapshotCodec.FORMAT.equals(snapshot.payloadFormat())) {
            return failure(LoadStatus.BAD_FORMAT, snapshot);
        }
        if (snapshot.schemaVersion() != DatasetSnapshotCodec.SCHEMA_VERSION) {
            return failure(LoadStatus.BAD_SCHEMA, snapshot);
        }
        int actualBytes = payload.getBytes(StandardCharsets.UTF_8).length;
        if (actualBytes > DatasetSnapshotCodec.MAX_BYTES
                || snapshot.payloadBytes() > DatasetSnapshotCodec.MAX_BYTES) {
            return failure(LoadStatus.OVERSIZE, snapshot);
        }
        String actualSha256 = DatasetSnapshotCodec.sha256(payload);
        if (snapshot.payloadSha256().isBlank()
                || !actualSha256.equalsIgnoreCase(snapshot.payloadSha256().trim())) {
            return failure(LoadStatus.BAD_HASH, snapshot);
        }
        Object parsed;
        try {
            parsed = SimpleJson.parse(payload);
        } catch (RuntimeException e) {
            return failure(LoadStatus.DECODE_ERROR, snapshot);
        }
        if (!(parsed instanceof Map<?, ?>)) {
            return failure(LoadStatus.DECODE_ERROR, snapshot);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object format = root.get("format");
        if (!DatasetSnapshotCodec.FORMAT.equals(format)) {
            return failure(LoadStatus.BAD_FORMAT, snapshot);
        }
        Object datasetVersion = root.get("datasetVersion");
        if (!(datasetVersion instanceof String version)) {
            return failure(LoadStatus.DECODE_ERROR, snapshot);
        }
        if (!version.equals(snapshot.datasetVersion())) {
            return failure(LoadStatus.VERSION_MISMATCH, snapshot);
        }
        Object sets = root.get("sets");
        if (!(sets instanceof List<?> setRows)) {
            return failure(LoadStatus.DECODE_ERROR, snapshot);
        }
        if (setRows.size() != snapshot.recordCount()) {
            return failure(LoadStatus.COUNT_MISMATCH, snapshot);
        }
        Object planName = root.get("planName");
        Object planUuid = root.get("planUuid");
        if (!(planName instanceof String payloadPlanName)
                || !(planUuid instanceof String payloadPlanUuid)) {
            return failure(LoadStatus.DECODE_ERROR, snapshot);
        }
        if (!payloadPlanName.equals(expectedPlanName) || !payloadPlanUuid.equals(expectedPlanUuid)) {
            return failure(LoadStatus.BAD_FORMAT, snapshot);
        }
        try {
            DatasetSnapshotCodec.Decoded decoded = DatasetSnapshotCodec.decode(payload,
                    snapshot.datasetVersion(), snapshot.payloadSha256(), snapshot.recordCount());
            return new LoadOutcome(LoadStatus.OK, decoded.dataset(), snapshot);
        } catch (StorageException e) {
            return failure(LoadStatus.DECODE_ERROR, snapshot);
        }
    }

    private static LoadOutcome failure(LoadStatus status, Snapshot snapshot) {
        return new LoadOutcome(status, null, snapshot);
    }
}
