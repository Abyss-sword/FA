package storage;

import application.analysis.core.AnalysisDataset;
import application.analysis.core.AnalysisDatasetBuilder;
import application.analysis.core.AnalysisDatasetEnrichment;
import application.analysis.core.DatasetSnapshotCodec;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3 硬化 A：数据集快照原子保存、受控 JSON 编解码与完整性校验。 */
class AnalysisDatasetSnapshotStorageTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);
    private static final String PLAN_NAME = "完整数据集";
    private static final String PLAN_UUID = "plan-snapshot-uuid";

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectories(tempDir.resolve("data"));
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static TrainingPlan plan() {
        TrainingPlan plan = new TrainingPlan(PLAN_NAME);
        plan.setUuid(PLAN_UUID);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession session = new TrainingSession(DAY, "快照训练");
        session.setUuid("session-snapshot-uuid");
        session.setClientId("client-snapshot");
        TrainingRecord record = new TrainingRecord(bench, List.of(new TrainingSet(60, 8)), 8.0, 0);
        record.setUuid("record-snapshot-uuid");
        record.getSets().get(0).setUuid("set-snapshot-uuid");
        session.addRecord(record);
        plan.addSession(session);
        return plan;
    }

    private static AnalysisDataset dataset() {
        AnalysisDataset.PlanInfo planInfo = new AnalysisDataset.PlanInfo(PLAN_UUID, PLAN_NAME,
                "pv-2", 2, "2026-12-01T00:00:00Z");
        AnalysisDatasetEnrichment enrichment = new AnalysisDatasetEnrichment(planInfo,
                exercise -> "卧推".equals(exercise.getName()) ? "EX-BENCH" : "",
                List.of(new AnalysisDataset.MeasurementInfo("m-weight", "body_weight_kg", DAY, 80.5, "kg"),
                        new AnalysisDataset.MeasurementInfo("m-waist", "waist_cm", DAY, 82.0, "cm")),
                List.of(new AnalysisDataset.DietInfo("d-lunch", DAY, "LUNCH", "鸡胸肉", "MANUAL",
                        520, 48, 12, 14)));
        return AnalysisDatasetBuilder.from(plan(), Instant.EPOCH, enrichment);
    }

    private static void save(AnalysisDatasetSnapshotStorage storage, AnalysisDataset dataset) {
        storage.saveFull(dataset, "sig-full", "{\"totalSets\":1}", "[]",
                AnalysisDatasetSnapshotStorage.SOURCE_TEST_SYNTHETIC);
    }

    @Test
    @DisplayName("完整数据集往返：计划版本/身体/饮食/汇总/组均保留，读回的来源与校验列正确")
    void roundTripKeepsEnrichedDataset() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        AnalysisDataset original = dataset();
        assertEquals(1, original.sets().size());
        save(storage, original);

        AnalysisDatasetSnapshotStorage.LoadOutcome outcome =
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.OK, outcome.status());
        assertTrue(outcome.ok());
        AnalysisDataset loaded = outcome.dataset();
        assertEquals(original.datasetVersion(), loaded.datasetVersion());
        assertEquals(original.planName(), loaded.planName());
        assertEquals(original.planUuid(), loaded.planUuid());
        assertEquals(original.generatedAt(), loaded.generatedAt());
        assertEquals(original.counts(), loaded.counts());
        assertEquals(1, loaded.sets().size());
        assertEquals(original.sets().get(0).id(), loaded.sets().get(0).id());
        assertEquals("pv-2", loaded.planInfo().versionId());
        assertEquals(2, loaded.planInfo().versionNumber());
        assertEquals(PLAN_UUID, loaded.planInfo().planUuid());
        assertEquals(2, loaded.measurements().size());
        assertEquals("body_weight_kg", loaded.measurements().get(0).kind());
        assertEquals(80.5, loaded.measurements().get(0).value(), 1e-9);
        assertEquals(1, loaded.diets().size());
        assertEquals("鸡胸肉", loaded.diets().get(0).name());
        assertEquals("MANUAL", loaded.diets().get(0).provenance());

        AnalysisDatasetSnapshotStorage.Snapshot metadata = outcome.metadata();
        assertEquals(DatasetSnapshotCodec.FORMAT, metadata.payloadFormat());
        assertEquals(DatasetSnapshotCodec.SCHEMA_VERSION, metadata.schemaVersion());
        assertEquals(AnalysisDatasetSnapshotStorage.SOURCE_TEST_SYNTHETIC, metadata.source());
        assertEquals(1, metadata.recordCount());
        assertTrue(metadata.payloadBytes() > 0);
        assertEquals(64, metadata.payloadSha256().length());
        assertEquals(original.generatedAt().toString(), metadata.generatedAt());

        String payload = rawPayload();
        assertEquals(DatasetSnapshotCodec.sha256(payload), metadata.payloadSha256());
        assertEquals(payload.getBytes(StandardCharsets.UTF_8).length, metadata.payloadBytes());
        assertEquals(original.planName(), storage.load(PLAN_NAME, PLAN_UUID).orElseThrow().planName());
    }

    @Test
    @DisplayName("篡改 SHA-256 → BAD_HASH，loadFull 返回空，不伪造数据")
    void tamperedHashRejected() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        update("payload_sha256", "0".repeat(64), false);
        AnalysisDatasetSnapshotStorage.LoadOutcome outcome =
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.BAD_HASH, outcome.status());
        assertNull(outcome.dataset());
        assertTrue(storage.loadFull(PLAN_NAME, PLAN_UUID).isEmpty());
    }

    @Test
    @DisplayName("列 dataset_version 与载荷不一致 → VERSION_MISMATCH")
    void versionMismatchRejected() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        update("dataset_version", "other-version", false);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.VERSION_MISMATCH,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
    }

    @Test
    @DisplayName("schema_version 不是 2 → BAD_SCHEMA")
    void schemaMismatchRejected() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        update("schema_version", "1", true);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.BAD_SCHEMA,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
    }

    @Test
    @DisplayName("声明载荷超过 32MB → OVERSIZE")
    void oversizeRejected() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        update("payload_bytes", Integer.toString(DatasetSnapshotCodec.MAX_BYTES + 1), true);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.OVERSIZE,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
    }

    @Test
    @DisplayName("record_count 与 sets 行数不一致 → COUNT_MISMATCH")
    void countMismatchRejected() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        update("record_count", "2", true);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.COUNT_MISMATCH,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
    }

    @Test
    @DisplayName("旧 dataset_blob 有值但 dataset_json 为空 → LEGACY_BLOB，绝不反序列化")
    void legacyBlobNeverDeserialized() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO analysis_dataset_snapshot(plan_name, plan_uuid, dataset_version,
                        signature, counts_json, metrics_json, updated_at, dataset_blob)
                    VALUES (?,?,?,?,?,?,?,?)
                    """)) {
                ps.setString(1, "旧计划");
                ps.setString(2, "legacy-uuid");
                ps.setString(3, "legacy-version");
                ps.setString(4, "legacy-signature");
                ps.setString(5, "{}");
                ps.setString(6, "[]");
                ps.setString(7, Instant.now().toString());
                // 故意写入 Java 序列化魔数前缀：任何反序列化尝试都会暴露
                ps.setString(8, "rO0ABXNyABapplication/analysis/core/AnalysisDataset");
                ps.executeUpdate();
            }
            return null;
        }, "写入旧快照失败");
        AnalysisDatasetSnapshotStorage.LoadOutcome outcome =
                storage.loadFullChecked("旧计划", "legacy-uuid");
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.LEGACY_BLOB, outcome.status());
        assertNull(outcome.dataset());
        assertTrue(storage.loadFull("旧计划", "legacy-uuid").isEmpty());
    }

    @Test
    @DisplayName("来源或格式非法 → BAD_FORMAT")
    void illegalSourceOrFormatRejected() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        update("source", "HACKED", false);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.BAD_FORMAT,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
        update("source", AnalysisDatasetSnapshotStorage.SOURCE_TEST_SYNTHETIC, false);
        update("payload_format", "JAVA-SERIALIZED", false);
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.BAD_FORMAT,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
    }

    @Test
    @DisplayName("载荷被改但 SHA 同步伪造 → DECODE_ERROR（counts 无法重算）")
    void tamperedPayloadRejectedByCodec() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        save(storage, dataset());
        String payload = rawPayload();
        String tampered = payload.replaceFirst(java.util.regex.Pattern.quote(
                "\"effective\":true"), "\"effective\":false");
        assertNotEquals(payload, tampered, "测试前提：载荷里存在被修改的字段");
        String sha = DatasetSnapshotCodec.sha256(tampered);
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE analysis_dataset_snapshot SET dataset_json=?, payload_sha256=?, "
                            + "payload_bytes=? WHERE plan_name=? AND plan_uuid=?")) {
                ps.setString(1, tampered);
                ps.setString(2, sha);
                ps.setInt(3, tampered.getBytes(StandardCharsets.UTF_8).length);
                ps.setString(4, PLAN_NAME);
                ps.setString(5, PLAN_UUID);
                ps.executeUpdate();
            }
            return null;
        }, "篡改载荷失败");
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.DECODE_ERROR,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
        assertTrue(storage.loadFull(PLAN_NAME, PLAN_UUID).isEmpty());
    }

    @Test
    @DisplayName("不存在的快照 → MISSING；仅元数据的旧 save 不返回完整数据集")
    void missingAndMetadataOnly() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.MISSING,
                storage.loadFullChecked("不存在", "none").status());
        storage.save(PLAN_NAME, "meta-only", "v1", "sig", "{}", "[]");
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.MISSING,
                storage.loadFullChecked(PLAN_NAME, "meta-only").status());
        assertTrue(storage.loadFull(PLAN_NAME, "meta-only").isEmpty());
        assertEquals("v1", storage.load(PLAN_NAME, "meta-only").orElseThrow().datasetVersion());
    }

    @Test
    @DisplayName("旧 save 按计划/版本 upsert，重启读取不依赖内存缓存")
    void snapshotUpsertsAndLoads() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        storage.save("计划", "uuid", "v1", "sig-1", "{\"sets\":2}", "[]");
        AnalysisDatasetSnapshotStorage.Snapshot first = storage.load("计划", "uuid").orElseThrow();
        assertEquals("v1", first.datasetVersion());
        storage.save("计划", "uuid", "v2", "sig-2", "{\"sets\":3}", "[]");
        assertEquals("v2", storage.load("计划", "uuid").orElseThrow().datasetVersion());
    }

    @Test
    @DisplayName("saveFull 拒绝非法来源，且不写入任何行")
    void saveFullRejectsIllegalSource() {
        AnalysisDatasetSnapshotStorage storage = new AnalysisDatasetSnapshotStorage();
        assertThrows(IllegalArgumentException.class, () -> storage.saveFull(dataset(), "sig",
                "{}", "[]", "REMOTE"));
        assertEquals(AnalysisDatasetSnapshotStorage.LoadStatus.MISSING,
                storage.loadFullChecked(PLAN_NAME, PLAN_UUID).status());
    }

    private static void update(String column, String value, boolean integer) {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE analysis_dataset_snapshot SET " + column + "=? WHERE plan_name=? AND plan_uuid=?")) {
                if (integer) {
                    ps.setInt(1, Integer.parseInt(value));
                } else {
                    ps.setString(1, value);
                }
                ps.setString(2, PLAN_NAME);
                ps.setString(3, PLAN_UUID);
                ps.executeUpdate();
            }
            return null;
        }, "更新测试快照列失败");
    }

    private static String rawPayload() {
        try (var connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT dataset_json FROM analysis_dataset_snapshot WHERE plan_name=? AND plan_uuid=?")) {
            ps.setString(1, PLAN_NAME);
            ps.setString(2, PLAN_UUID);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        } catch (java.sql.SQLException e) {
            throw new AssertionError("读取载荷失败", e);
        }
    }
}
