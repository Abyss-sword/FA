package application.analysis.core;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.StorageException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3 硬化 A：数据集快照编解码的往返、确定性与负向校验。 */
class DatasetSnapshotCodecTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    private static AnalysisDataset dataset() {
        TrainingPlan plan = new TrainingPlan("编解码计划");
        plan.setUuid("plan-codec-uuid");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession session = new TrainingSession(DAY, "编解码训练");
        session.setUuid("session-codec-uuid");
        TrainingRecord record = new TrainingRecord(bench,
                List.of(new TrainingSet(60, 8), new TrainingSet(62.5, 6)), 8.0, 0);
        record.setUuid("record-codec-uuid");
        record.getSets().get(0).setUuid("set-codec-1");
        record.getSets().get(1).setUuid("set-codec-2");
        session.addRecord(record);
        plan.addSession(session);
        AnalysisDatasetEnrichment enrichment = new AnalysisDatasetEnrichment(
                new AnalysisDataset.PlanInfo("plan-codec-uuid", "编解码计划", "pv-9", 9, "2026-12-01T00:00:00Z"),
                exercise -> "EX-BENCH",
                List.of(new AnalysisDataset.MeasurementInfo("m-1", "body_weight_kg", DAY, 79.5, "kg")),
                List.of(new AnalysisDataset.DietInfo("d-1", DAY, "DINNER", "米饭", "MANUAL",
                        300, 6, 60, 2)));
        return AnalysisDatasetBuilder.from(plan, Instant.EPOCH, enrichment);
    }

    @Test
    @DisplayName("encode/decode 往返保留全部组件，sha256/bytes 与实际载荷一致")
    void roundTrip() {
        AnalysisDataset original = dataset();
        String payload = DatasetSnapshotCodec.encode(original);
        String sha = DatasetSnapshotCodec.sha256(payload);
        assertEquals(64, sha.length());
        DatasetSnapshotCodec.Decoded decoded = DatasetSnapshotCodec.decode(payload,
                original.datasetVersion(), sha, original.sets().size());
        assertEquals(DatasetSnapshotCodec.SCHEMA_VERSION, decoded.schemaVersion());
        assertEquals(sha, decoded.sha256());
        assertEquals(payload.getBytes(StandardCharsets.UTF_8).length, decoded.bytes());
        AnalysisDataset loaded = decoded.dataset();
        assertEquals(original.datasetVersion(), loaded.datasetVersion());
        assertEquals(original.planName(), loaded.planName());
        assertEquals(original.planUuid(), loaded.planUuid());
        assertEquals(original.generatedAt(), loaded.generatedAt());
        assertEquals(original.counts(), loaded.counts());
        assertEquals(original.firstDate(), loaded.firstDate());
        assertEquals(original.lastDate(), loaded.lastDate());
        assertEquals(original.historyDays(), loaded.historyDays());
        assertEquals(2, loaded.sets().size());
        assertEquals(original.sets().get(0), loaded.sets().get(0));
        assertEquals(original.records().get(0), loaded.records().get(0));
        assertEquals(original.sessions().get(0), loaded.sessions().get(0));
        assertEquals("EX-BENCH", loaded.exercises().get(0).catalogExerciseId());
        assertEquals(9, loaded.planInfo().versionNumber());
        assertEquals(1, loaded.measurements().size());
        assertEquals(79.5, loaded.measurements().get(0).value(), 1e-9);
        assertEquals(1, loaded.diets().size());
        assertEquals(300.0, loaded.diets().get(0).calories(), 1e-9);
    }

    @Test
    @DisplayName("编码确定：同一数据集两次 encode 字节一致")
    void deterministicEncoding() {
        AnalysisDataset dataset = dataset();
        assertEquals(DatasetSnapshotCodec.encode(dataset), DatasetSnapshotCodec.encode(dataset));
    }

    @Test
    @DisplayName("旧 12 参数构造器生成的数据也能编码/解码，计划身份自动写入 planInfo")
    void legacyConstructorRoundTrip() {
        AnalysisDataset legacy = new AnalysisDataset("v-legacy", "旧计划", "legacy-uuid", Instant.EPOCH,
                List.of(), List.of(), List.of(), List.of(),
                new AnalysisDataset.Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null), null, null, 0);
        assertEquals("旧计划", legacy.planInfo().planName());
        String payload = DatasetSnapshotCodec.encode(legacy);
        DatasetSnapshotCodec.Decoded decoded = DatasetSnapshotCodec.decode(payload, "v-legacy",
                DatasetSnapshotCodec.sha256(payload), 0);
        assertEquals("legacy-uuid", decoded.dataset().planInfo().planUuid());
        assertEquals("旧计划", decoded.dataset().planInfo().planName());
    }

    @Test
    @DisplayName("格式/schema/未知字段/缺失字段一律拒绝")
    void structuralTamperingRejected() {
        String payload = DatasetSnapshotCodec.encode(dataset());
        String wrongFormat = payload.replace(DatasetSnapshotCodec.FORMAT, "OTHER-FORMAT");
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(wrongFormat,
                null, null, 2));
        String wrongSchema = payload.replace("\"schemaVersion\":2", "\"schemaVersion\":3");
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(wrongSchema,
                null, null, 2));
        String unknownField = payload.substring(0, payload.length() - 1) + ",\"extra\":1}";
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(unknownField,
                null, null, 2));
        String emptyPayload = DatasetSnapshotCodec.encode(new AnalysisDataset("v-empty", "空计划",
                "empty-plan", Instant.EPOCH, List.of(), List.of(), List.of(), List.of(),
                new AnalysisDataset.Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null), null, null, 0));
        String missingField = emptyPayload.replace(",\"diets\":[]", "");
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(missingField,
                null, null, 0));
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode("{not-json}",
                null, null, 0));
    }

    @Test
    @DisplayName("版本/SHA/记录数不符一律拒绝")
    void integrityTamperingRejected() {
        AnalysisDataset dataset = dataset();
        String payload = DatasetSnapshotCodec.encode(dataset);
        String sha = DatasetSnapshotCodec.sha256(payload);
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(payload,
                "other-version", sha, dataset.sets().size()));
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(payload,
                dataset.datasetVersion(), "0".repeat(64), dataset.sets().size()));
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(payload,
                dataset.datasetVersion(), sha, dataset.sets().size() + 1));
    }

    @Test
    @DisplayName("载荷超 32MB 上限直接拒绝，不解析")
    void oversizeRejected() {
        String oversize = " ".repeat(DatasetSnapshotCodec.MAX_BYTES + 1);
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(oversize,
                null, null, 0));
    }

    @Test
    @DisplayName("counts 与 sets/sessions 重算不一致 → 拒绝（不能相信自报汇总）")
    void inconsistentCountsRejected() {
        String payload = DatasetSnapshotCodec.encode(dataset());
        String tampered = payload.replaceFirst(java.util.regex.Pattern.quote(
                "\"effective\":true"), "\"effective\":false");
        assertNotEquals(payload, tampered);
        String sha = DatasetSnapshotCodec.sha256(tampered);
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(tampered, null, sha, 2));
    }

    @Test
    @DisplayName("planInfo 与顶层计划身份不一致 → 拒绝")
    void planIdentityMismatchRejected() {
        String payload = DatasetSnapshotCodec.encode(dataset());
        String tampered = payload.replaceFirst(java.util.regex.Pattern.quote(
                "\"planName\":\"编解码计划\""), "\"planName\":\"另一个计划\"");
        String sha = DatasetSnapshotCodec.sha256(tampered);
        assertThrows(StorageException.class, () -> DatasetSnapshotCodec.decode(tampered, null, sha, 2));
    }
}
