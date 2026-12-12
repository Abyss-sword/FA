package sync;

import application.planning.PlanSnapshotCodec;
import application.sync.SchedulePublisher;
import application.sync.SyncScheduleRecord;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 契约 §3.2/§7：同一 (workoutUuid, revision) 的 SCHEDULE 明文与 payload 必须逐字节可复现；
 * 不得包含发布时刻/设备/随机数；窗口外日程不发布。
 */
class SchedulePublisherTest {

    private static final String PLAN_NAME = "Push A";
    private static final String PLAN_VERSION = "version-1";
    private static final LocalDate TODAY = LocalDate.parse("2026-12-07");

    @BeforeEach
    void setUp() {
        SyncTestHarness.clearAll();
    }

    @Test
    void sameRevisionProducesByteIdenticalPlaintextAndPayload() {
        seedPlanVersion();
        String workoutUuid = seedSchedule(TODAY, "Push A");
        byte[] key = SyncTestHarness.syncKey();

        SchedulePublisher.PublishBatch first = SchedulePublisher.build(SyncTestHarness.WORKSPACE,
                key, 1, TODAY);
        SchedulePublisher.PublishBatch second = SchedulePublisher.build(SyncTestHarness.WORKSPACE,
                key, 1, TODAY);

        assertEquals(1, first.size());
        assertEquals(1, second.size());
        SchedulePublisher.PublishRecord left = first.records().get(0);
        SchedulePublisher.PublishRecord right = second.records().get(0);
        assertEquals(workoutUuid, left.entityId());
        assertEquals(2, left.revision(), "revision 必须来自处方 revision");
        assertEquals(left.plaintext(), right.plaintext(), "明文必须逐字节可复现");
        assertEquals(left.payload(), right.payload(), "确定性 nonce 使 payload 完全稳定");
        assertEquals(left.payloadSha256(), right.payloadSha256());
        assertEquals(SyncEnvelopeSha.sha(left.payload()), left.payloadSha256());
    }

    @Test
    void plaintextCarriesScheduleFieldsAndGroupPrescription() {
        seedPlanVersion();
        String workoutUuid = seedSchedule(TODAY, "Push A");
        SchedulePublisher.PublishRecord record = SchedulePublisher.build(SyncTestHarness.WORKSPACE,
                SyncTestHarness.syncKey(), 1, TODAY).records().get(0);

        SyncScheduleRecord decoded = SyncScheduleRecord.fromPlaintextJson(record.plaintext());

        assertEquals(workoutUuid, decoded.workoutId());
        assertEquals(PLAN_NAME, decoded.planName());
        assertEquals(PLAN_VERSION, decoded.planVersionId());
        assertEquals(2, decoded.revision());
        assertEquals("2026-12-07", decoded.scheduledDate());
        assertEquals("Push A", decoded.name());
        assertFalse(decoded.deleted());
        assertEquals("2026-12-01T08:00:00Z", decoded.publishedAt(),
                "publishedAt 只能取计划版本稳定时间，不能是本次发布时刻");
        assertEquals(1, decoded.exercises().size());
        SyncScheduleRecord.Exercise exercise = decoded.exercises().get(0);
        assertEquals("Bench Press", exercise.name());
        assertEquals(2, exercise.plannedSets());
        assertEquals(8, exercise.repsMin());
        assertEquals(8, exercise.repsMax());
        assertEquals(2, exercise.sets().size());
        assertEquals(60.0, exercise.sets().get(0).weightKg());
        assertEquals(8, exercise.sets().get(0).reps());
        assertEquals(90, exercise.sets().get(0).restSeconds());
        assertEquals(Boolean.TRUE, exercise.sets().get(1).warmup());
        // 明文里不得出现“本次发布时刻/随机数”字段。
        assertFalse(record.plaintext().contains("2026-12-07T09:00"), "不得包含发布时刻");
        assertFalse(record.plaintext().contains("nonce"));
    }

    @Test
    void revisionChangeProducesDifferentPayload() {
        seedPlanVersion();
        seedSchedule(TODAY, "Push A");
        byte[] key = SyncTestHarness.syncKey();
        SchedulePublisher.PublishRecord before = SchedulePublisher.build(SyncTestHarness.WORKSPACE,
                key, 1, TODAY).records().get(0);
        SyncTestHarness.executeUpdate("UPDATE planned_workout SET revision = 3");
        SchedulePublisher.PublishRecord after = SchedulePublisher.build(SyncTestHarness.WORKSPACE,
                key, 1, TODAY).records().get(0);
        assertEquals(3, after.revision());
        assertNotEquals(before.plaintext(), after.plaintext());
        assertNotEquals(before.payload(), after.payload());
    }

    @Test
    void scheduleOutsideWindowIsNotPublished() {
        seedPlanVersion();
        seedSchedule(TODAY, "Push A");
        seedSchedule(TODAY.minusDays(60), "Old Day");
        SchedulePublisher.PublishBatch batch = SchedulePublisher.build(SyncTestHarness.WORKSPACE,
                SyncTestHarness.syncKey(), 1, TODAY);
        assertEquals(1, batch.size());
        assertTrue(batch.records().get(0).plaintext().contains("Push A"));
    }

    private void seedPlanVersion() {
        SyncTestHarness.insertPlanVersion(PLAN_VERSION, "plan-uuid-1", 1, "2026-12-01 08:00:00");
    }

    private String seedSchedule(LocalDate date, String workoutName) {
        String prescription = PlanSnapshotCodec.encodeWorkout(
                new PlanSnapshotCodec.WorkoutPrescription(PLAN_VERSION, PLAN_NAME, workoutName,
                        "胸", null,
                        List.of(new PlanSnapshotCodec.ExercisePrescription("Bench Press",
                                "CHEST", "WEIGHTED",
                                List.of(new PlanSnapshotCodec.SetPrescription(60.0, 8, null, null,
                                                90, false, false),
                                        new PlanSnapshotCodec.SetPrescription(40.0, 10, null, null,
                                                null, true, false))))));
        return SyncTestHarness.insertPlanned(PLAN_NAME, date, workoutName, PLAN_VERSION,
                prescription);
    }

    /** 独立计算 payload SHA-256，避免直接依赖被测类的哈希实现。 */
    private static final class SyncEnvelopeSha {
        static String sha(String payload) {
            try {
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest
                        .getInstance("SHA-256").digest(payload.getBytes(
                                java.nio.charset.StandardCharsets.UTF_8)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
