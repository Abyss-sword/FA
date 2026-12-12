package api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import storage.TrainingSessionStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import util.StoragePaths;

/** M5.5：原子写入、payloadHash、重复/并发/日期冲突。 */
class ApiTrainingWriteServiceTest {

    @TempDir
    Path tempDir;

    private ApiTrainingWriteService service;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        TrainingPlan plan = new TrainingPlan("Atomic Plan");
        plan.addExercise(new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        service = new ApiTrainingWriteService();
    }

    @AfterEach
    void tearDown() {
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("同一幂等请求返回 ALREADY；内容变化同 revision 返回 PAYLOAD_MISMATCH")
    void idempotencyAndPayloadMismatch() {
        Map<String, Object> body = body("client-1", 1, 60);
        ApiTrainingWriteService.Applied first = service.apply(body);
        assertTrue(!first.alreadyApplied());
        ApiTrainingWriteService.Applied again = service.apply(body);
        assertTrue(again.alreadyApplied());
        assertEquals(first.sessionId(), again.sessionId());

        Map<String, Object> changed = body("client-1", 1, 62.5);
        assertThrows(ApiTrainingWriteService.ConflictException.class, () -> service.apply(changed));
    }

    @Test
    @DisplayName("并发同一请求只插入一条，另一个幂等返回")
    void concurrentSameRequestIsIdempotent() throws Exception {
        Map<String, Object> body = body("client-concurrent", 1, 60);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ApiTrainingWriteService.Applied>> futures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.apply(body);
            }));
        }
        start.countDown();
        List<ApiTrainingWriteService.Applied> results = new ArrayList<>();
        for (Future<ApiTrainingWriteService.Applied> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();
        assertEquals(2, results.size());
        assertTrue(results.stream().anyMatch(result -> !result.alreadyApplied()));
        assertTrue(results.stream().anyMatch(ApiTrainingWriteService.Applied::alreadyApplied));
        assertEquals(results.get(0).sessionId(), results.get(1).sessionId());
    }

    @Test
    @DisplayName("两个不同 clientId 并发提交同一天：各自新增，日期不是会话身份")
    void concurrentDifferentClientsSameDayStayIndependent() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (String id : List.of("client-x", "client-y")) {
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try { return service.apply(body(id, 1, 60)); }
                catch (ApiTrainingWriteService.ConflictException conflict) { return conflict.code(); }
            }));
        }
        start.countDown();
        List<Object> results = new ArrayList<>();
        for (Future<Object> future : futures) results.add(future.get(30, TimeUnit.SECONDS));
        pool.shutdownNow();
        long applied = results.stream()
                .filter(value -> value instanceof ApiTrainingWriteService.Applied).count();
        assertEquals(2, applied, "同日两个不同 clientId 必须都成功，不能互相判日期冲突");
        assertEquals(2, results.stream().map(value -> ((ApiTrainingWriteService.Applied) value).sessionId())
                .distinct().count(), "两个 clientId 必须是两条独立会话");
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        assertEquals(2, new TrainingSessionStorage().loadSessions(plan,
                LocalDate.now().minusDays(1)).size());
    }

    @Test
    @DisplayName("保留实际开始/结束时间；未知 RPE 为 0 而不是默认 8；返回 serverSyncedAt")
    void timestampsAndUnknownRpe() {
        String startedAt = "2026-11-30T08:00:00Z";
        String endedAt = "2026-11-30T09:00:00Z";
        Map<String, Object> body = body("client-time", 1, 60);
        body.put("startedAt", startedAt);
        body.put("endedAt", endedAt);
        body.put("payloadHash", ApiTrainingWriteService.canonicalHash(body));
        ApiTrainingWriteService.Applied applied = service.apply(body);
        assertNotNull(applied.serverSyncedAt());
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        TrainingSession session = new TrainingSessionStorage().loadSession(plan,
                LocalDate.now().minusDays(1));
        assertEquals(startedAt, session.getLocalStartedAt());
        assertEquals(endedAt, session.getEndedAt());
        assertEquals(0.0, session.getRecords().get(0).getRpe(), 1e-9);
    }
    @Test
    @DisplayName("日期边界：未来超过 1 天或超过 60 天拒绝")
    void dateBoundaries() {
        Map<String, Object> future = body("client-future", 1, 60);
        future.put("date", LocalDate.now().plusDays(2).toString());
        assertThrows(IllegalArgumentException.class, () -> service.apply(future));
        Map<String, Object> old = body("client-old", 1, 60);
        old.put("date", LocalDate.now().minusDays(61).toString());
        assertThrows(IllegalArgumentException.class, () -> service.apply(old));
    }
    @Test
    @DisplayName("持久化 SyncReceipt：已成功请求重放优先于已失效处方")
    void receiptReplayBeforeScheduleConflict() {
        String workoutId = Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection,
                new PlannedWorkoutStore.NewScheduledWorkout("Atomic Plan", LocalDate.now().minusDays(1),
                        "Day A", "chest", "plan-v1", "", List.of(), "PLANNED")),
                "seed receipt workout");
        Map<String, Object> body = body("client-receipt", 1, 60);
        body.put("workoutId", workoutId);
        body.put("planRevision", 1);
        body.put("planVersionId", "plan-v1");
        body.put("payloadHash", ApiTrainingWriteService.canonicalHash(body));
        ApiTrainingWriteService.Applied first = service.apply(body);
        TrainingSessionStorage.SyncReceipt receipt = new TrainingSessionStorage()
                .findSyncReceipt("client-receipt", 1);
        assertNotNull(receipt);
        assertEquals(first.sessionId(), receipt.sessionId());
        assertEquals(body.get("payloadHash"), receipt.payloadHash());
        TrainingPlan syncedPlan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        TrainingSession synced = new TrainingSessionStorage().loadSession(syncedPlan,
                LocalDate.now().minusDays(1));
        assertNotNull(synced);
        assertEquals(workoutId, synced.getSourceWorkoutUuid());
        assertEquals(1, synced.getSourcePrescriptionRevision());

        Database.inTransaction(connection -> {
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM planned_workout WHERE uuid = '" + workoutId + "'");
            }
            return null;
        }, "delete scheduled workout");
        ApiTrainingWriteService.Applied replay = service.apply(body);
        assertTrue(replay.alreadyApplied());
        assertEquals(first.serverSyncedAt(), replay.serverSyncedAt());

        Map<String, Object> changed = new LinkedHashMap<>(body);
        changed.put("startedAt", "2026-11-30T08:00:00Z");
        changed.put("payloadHash", ApiTrainingWriteService.canonicalHash(changed));
        assertThrows(ApiTrainingWriteService.ConflictException.class, () -> service.apply(changed));
    }

    @Test
    @DisplayName("移动端延迟训练：workoutId/revision 绑定计划日期，date 单独表达实际训练日期")
    void delayedMobileWorkoutKeepsPlannedAndActualDatesSeparate() {
        LocalDate planned = LocalDate.now().minusDays(2);
        LocalDate actual = LocalDate.now().minusDays(1);
        String workoutId = Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection,
                new PlannedWorkoutStore.NewScheduledWorkout("Atomic Plan", planned,
                        "Day delayed", "chest", "plan-v1", "", List.of(), "PLANNED")),
                "seed delayed workout");
        Map<String, Object> body = body("client-delayed", 1, 62.5);
        body.put("date", actual.toString());
        body.put("workoutId", workoutId);
        body.put("planRevision", 1);
        body.put("planVersionId", "plan-v1");
        body.put("payloadHash", ApiTrainingWriteService.canonicalHash(body));
        ApiTrainingWriteService.Applied applied = service.apply(body);
        assertNotNull(applied);
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        TrainingSession session = new TrainingSessionStorage().loadSessionByClientId(plan,
                "client-delayed");
        assertNotNull(session);
        assertEquals(actual, session.getDate(), "训练日期是实际执行日期");
        assertEquals(planned, session.getSourcePlannedDate(), "计划日期来自被选中的日程对象");
        assertEquals(workoutId, session.getSourceWorkoutUuid());
        assertEquals(1, session.getSourcePrescriptionRevision());

        // revision 不匹配仍拒绝，不能用日期差异掩盖处方已变化。
        Map<String, Object> stale = body("client-delayed-stale", 1, 62.5);
        stale.put("workoutId", workoutId);
        stale.put("planRevision", 2);
        stale.put("payloadHash", ApiTrainingWriteService.canonicalHash(stale));
        ApiTrainingWriteService.ConflictException conflict = assertThrows(
                ApiTrainingWriteService.ConflictException.class, () -> service.apply(stale));
        assertEquals("PLAN_REVISION_CONFLICT", conflict.code());
    }

    @Test
    @DisplayName("历史成功收据重放不受当前日期窗口限制")
    void oldReceiptReplayBypassesDateWindow() {
        Map<String, Object> body = body("client-old-receipt", 1, 60);
        body.put("date", LocalDate.now().minusDays(365).toString());
        body.put("payloadHash", ApiTrainingWriteService.canonicalHash(body));
        new TrainingSessionStorage().saveReceiptIfAbsent(new TrainingSessionStorage.SyncReceipt(
                "client-old-receipt", 1, String.valueOf(body.get("payloadHash")), 999,
                "Atomic Plan", "2025-01-01T00:00:00Z"));
        ApiTrainingWriteService.Applied replay = service.apply(body);
        assertTrue(replay.alreadyApplied());
        assertEquals(999, replay.sessionId());
        assertEquals("2025-01-01T00:00:00Z", replay.serverSyncedAt());
    }
    @Test
    @DisplayName("未知实际开始/结束/组完成时间保持缺失")
    void unknownTimesStayNull() {
        ApiTrainingWriteService.Applied applied = service.apply(body("client-unknown-time", 1, 60));
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        TrainingSession session = new TrainingSessionStorage().loadSession(plan,
                LocalDate.now().minusDays(1));
        assertEquals(applied.sessionId(), new TrainingSessionStorage().findSessionIdByClientId(
                "Atomic Plan", "client-unknown-time"));
        assertEquals(null, session.getLocalStartedAt());
        assertEquals(null, session.getEndedAt());
        assertEquals(null, session.getRecords().get(0).getSets().get(0).getCompletedAt());
    }
    @Test
    @DisplayName("同日不同 clientId 各自新增；同 clientId 不同 revision/内容仍冲突")
    void sameDayDifferentClientsButSameClientConflicts() {
        ApiTrainingWriteService.Applied a = service.apply(body("client-a", 1, 60));
        ApiTrainingWriteService.Applied b = service.apply(body("client-b", 1, 70));
        assertTrue(a.sessionId() != b.sessionId(), "同日两个 clientId 必须是两条独立会话");
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        assertEquals(2, new TrainingSessionStorage().loadSessions(plan,
                LocalDate.now().minusDays(1)).size());
        ApiTrainingWriteService.ConflictException revision = assertThrows(
                ApiTrainingWriteService.ConflictException.class,
                () -> service.apply(body("client-a", 2, 65)));
        assertEquals("REVISION_CONFLICT", revision.code());
        ApiTrainingWriteService.ConflictException payload = assertThrows(
                ApiTrainingWriteService.ConflictException.class,
                () -> service.apply(body("client-a", 1, 62.5)));
        assertEquals("PAYLOAD_MISMATCH", payload.code());
    }

    @Test
    @DisplayName("同一请求重复同步/失败重试只落一条会话一条收据")
    void repeatedSyncDoesNotDuplicate() {
        Map<String, Object> body = body("client-retry", 1, 60);
        ApiTrainingWriteService.Applied first = service.apply(body);
        ApiTrainingWriteService.Applied retry = service.apply(body);
        assertTrue(retry.alreadyApplied());
        assertEquals(first.sessionId(), retry.sessionId());
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Atomic Plan");
        List<TrainingSession> sameDay = new TrainingSessionStorage().loadSessions(plan,
                LocalDate.now().minusDays(1));
        assertEquals(1, sameDay.size(), "重复同步不能产生重复会话");
        assertEquals(1, sameDay.get(0).getRecords().get(0).getSets().size());
    }

    private static Map<String, Object> body(String clientId, int revision, double weight) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientId", clientId);
        body.put("revision", revision);
        body.put("date", LocalDate.now().minusDays(1).toString());
        body.put("planName", "Atomic Plan");
        Map<String, Object> exercise = new LinkedHashMap<>();
        exercise.put("name", "Bench Press");
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("weightKg", weight);
        set.put("reps", 8);
        set.put("completed", true);
        set.put("clientId", "set-" + clientId);
        set.put("uuid", "set-" + clientId);
        set.put("revision", 1);
        exercise.put("sets", List.of(set));
        body.put("exercises", List.of(exercise));
        body.put("payloadHash", ApiTrainingWriteService.canonicalHash(body));
        return body;
    }
}
