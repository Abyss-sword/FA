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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** 数据集短 TTL 缓存：同签名复用、内容变化失效、逐字段签名覆盖、显式清空。 */
class AnalysisDatasetCacheTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    /** 可变测试夹具：每个参数化用例独立构造，只改一个字段。 */
    private static final class Spec {
        String planName = "缓存计划";
        String planUuid = "cache-plan-uuid";
        String versionId = "pv-1";
        Integer versionNumber = 1;
        String versionCreatedAt = "2026-12-01T00:00:00Z";
        String catalogId = "EX-BENCH";
        String exerciseName = "卧推";
        LocalDate date = DAY;
        String sessionUuid = "cache-session-uuid";
        String clientId = "cache-client";
        String title = "缓存训练";
        String status = TrainingSession.STATUS_COMPLETED;
        int sessionRevision = 1;
        String startedAt = "";
        String endedAt = "";
        String zoneId = "";
        String recordUuid = "cache-record-uuid";
        double recordRpe = 8.0;
        double velocity = 0.5;
        int recordRest = 0;
        String setUuid = "cache-set-uuid";
        String setClientId = null;
        String setState = TrainingSet.STATE_COMPLETED;
        boolean warmup = false;
        double weight = 60.0;
        int reps = 8;
        Double rpe = 8.0;
        Double rir = null;
        int setRest = 0;
        boolean failed = false;
        int setRevision = 1;
        String completedAt = "";
        double measurementWeight = 80.0;
        double dietCalories = 500.0;
    }

    private static TrainingPlan plan(Spec spec) {
        TrainingPlan plan = new TrainingPlan(spec.planName);
        plan.setUuid(spec.planUuid);
        Exercise exercise = new Exercise(spec.exerciseName, MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(exercise);
        TrainingSession session = new TrainingSession(spec.date, spec.title);
        session.setUuid(spec.sessionUuid);
        session.setClientId(spec.clientId);
        session.setStatus(spec.status);
        session.setRevision(spec.sessionRevision);
        session.setLocalStartedAt(spec.startedAt);
        session.setEndedAt(spec.endedAt);
        session.setZoneId(spec.zoneId);
        TrainingSet set = new TrainingSet(spec.weight, spec.reps);
        set.setUuid(spec.setUuid);
        set.setClientId(spec.setClientId);
        set.setState(spec.setState);
        set.setWarmup(spec.warmup);
        set.setRpe(spec.rpe);
        set.setRir(spec.rir);
        set.setRestSeconds(spec.setRest);
        set.setFailed(spec.failed);
        set.setRevision(spec.setRevision);
        set.setCompletedAt(spec.completedAt);
        TrainingRecord record = new TrainingRecord(exercise, List.of(set), spec.recordRpe, spec.velocity);
        record.setUuid(spec.recordUuid);
        record.setRestSeconds(spec.recordRest);
        session.addRecord(record);
        plan.addSession(session);
        return plan;
    }

    private static AnalysisDatasetEnrichment enrichment(Spec spec) {
        AnalysisDataset.PlanInfo info = new AnalysisDataset.PlanInfo(spec.planUuid, spec.planName,
                spec.versionId, spec.versionNumber, spec.versionCreatedAt);
        return new AnalysisDatasetEnrichment(info, exercise -> spec.catalogId,
                List.of(new AnalysisDataset.MeasurementInfo("m-weight", "body_weight_kg", DAY,
                        spec.measurementWeight, "kg")),
                List.of(new AnalysisDataset.DietInfo("d-lunch", DAY, "LUNCH", "鸡胸肉", "MANUAL",
                        spec.dietCalories, 40, 10, 12)));
    }

    private static Stream<Arguments> mutations() {
        return Stream.of(
                Arguments.of("计划名称", (Consumer<Spec>) spec -> spec.planName = "改名计划"),
                Arguments.of("计划uuid", (Consumer<Spec>) spec -> spec.planUuid = "cache-plan-uuid-2"),
                Arguments.of("planVersion id", (Consumer<Spec>) spec -> spec.versionId = "pv-2"),
                Arguments.of("planVersion number", (Consumer<Spec>) spec -> spec.versionNumber = 2),
                Arguments.of("planVersion createdAt", (Consumer<Spec>) spec ->
                        spec.versionCreatedAt = "2026-12-02T00:00:00Z"),
                Arguments.of("动作库 catalogId", (Consumer<Spec>) spec -> spec.catalogId = "EX-OTHER"),
                Arguments.of("动作名称", (Consumer<Spec>) spec -> spec.exerciseName = "上斜卧推"),
                Arguments.of("会话 uuid", (Consumer<Spec>) spec -> spec.sessionUuid = "session-2"),
                Arguments.of("会话 clientId", (Consumer<Spec>) spec -> spec.clientId = "client-2"),
                Arguments.of("会话日期", (Consumer<Spec>) spec -> spec.date = DAY.minusDays(1)),
                Arguments.of("会话标题", (Consumer<Spec>) spec -> spec.title = "改标题"),
                Arguments.of("会话状态", (Consumer<Spec>) spec -> spec.status = TrainingSession.STATUS_IN_PROGRESS),
                Arguments.of("会话 revision", (Consumer<Spec>) spec -> spec.sessionRevision = 2),
                Arguments.of("会话 startedAt", (Consumer<Spec>) spec -> spec.startedAt = "2026-12-01T08:00:00Z"),
                Arguments.of("会话 endedAt", (Consumer<Spec>) spec -> spec.endedAt = "2026-12-01T09:00:00Z"),
                Arguments.of("会话 zoneId", (Consumer<Spec>) spec -> spec.zoneId = "Asia/Shanghai"),
                Arguments.of("记录 uuid", (Consumer<Spec>) spec -> spec.recordUuid = "record-2"),
                Arguments.of("记录 RPE", (Consumer<Spec>) spec -> spec.recordRpe = 9.0),
                Arguments.of("记录 velocity", (Consumer<Spec>) spec -> spec.velocity = 0.8),
                Arguments.of("记录休息", (Consumer<Spec>) spec -> spec.recordRest = 90),
                Arguments.of("组 uuid", (Consumer<Spec>) spec -> spec.setUuid = "set-2"),
                Arguments.of("组 clientId", (Consumer<Spec>) spec -> spec.setClientId = "set-client-2"),
                Arguments.of("组状态", (Consumer<Spec>) spec -> spec.setState = TrainingSet.STATE_SKIPPED),
                Arguments.of("组热身", (Consumer<Spec>) spec -> spec.warmup = true),
                Arguments.of("组重量", (Consumer<Spec>) spec -> spec.weight = 62.5),
                Arguments.of("组次数", (Consumer<Spec>) spec -> spec.reps = 10),
                Arguments.of("组 RPE", (Consumer<Spec>) spec -> spec.rpe = 9.0),
                Arguments.of("组 RIR", (Consumer<Spec>) spec -> spec.rir = 2.0),
                Arguments.of("组休息", (Consumer<Spec>) spec -> spec.setRest = 120),
                Arguments.of("组失败", (Consumer<Spec>) spec -> spec.failed = true),
                Arguments.of("组 revision", (Consumer<Spec>) spec -> spec.setRevision = 2),
                Arguments.of("组完成时间", (Consumer<Spec>) spec -> spec.completedAt = "2026-12-01T08:30:00Z"),
                Arguments.of("身体测量", (Consumer<Spec>) spec -> spec.measurementWeight = 81.0),
                Arguments.of("饮食热量", (Consumer<Spec>) spec -> spec.dietCalories = 600.0)
        );
    }

    @ParameterizedTest(name = "{0} 变化 → 缓存签名变化")
    @MethodSource("mutations")
    @DisplayName("缓存签名逐字段覆盖：任一影响指标的字段变化都生成新签名")
    void signatureCoversEveryField(String name, Consumer<Spec> mutation) {
        Spec baselineSpec = new Spec();
        String baseline = AnalysisDatasetCache.signature(plan(baselineSpec), enrichment(baselineSpec));
        Spec changedSpec = new Spec();
        mutation.accept(changedSpec);
        String changed = AnalysisDatasetCache.signature(plan(changedSpec), enrichment(changedSpec));
        assertNotEquals(baseline, changed, "字段变化必须改变缓存签名：" + name);
    }

    @Test
    @DisplayName("旧一参签名委托空 enrichment，保持既有调用行为")
    void legacySignatureDelegatesEmptyEnrichment() {
        Spec spec = new Spec();
        TrainingPlan plan = plan(spec);
        assertEquals(AnalysisDatasetCache.signature(plan),
                AnalysisDatasetCache.signature(plan, AnalysisDatasetEnrichment.empty()));
        assertNotEquals(AnalysisDatasetCache.signature(plan),
                AnalysisDatasetCache.signature(plan, enrichment(spec)),
                "带身体/饮食/版本的签名不能与空 enrichment 相同");
    }

    @Test
    @DisplayName("相同内容复用缓存；增加训练/权重变化生成新签名")
    void cacheReusesAndInvalidates() {
        Spec spec = new Spec();
        TrainingPlan plan = plan(spec);
        AnalysisDatasetCache cache = new AnalysisDatasetCache(60_000, 4);
        String signature = AnalysisDatasetCache.signature(plan);
        AnalysisDataset dataset = AnalysisDatasetBuilder.from(plan);
        cache.put(signature, dataset);
        assertSame(dataset, cache.get(signature));
        assertEquals(1, cache.size());

        TrainingSession second = new TrainingSession(DAY.minusDays(1));
        TrainingSet set = new TrainingSet(70, 8);
        set.setUuid("set-cache-2");
        second.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), List.of(set), 8, 0));
        plan.addSession(second);
        assertNotEquals(signature, AnalysisDatasetCache.signature(plan));
        cache.invalidateAll();
        assertEquals(0, cache.size());
    }

    @Test
    @DisplayName("UnifiedAnalysisService 对同计划复用同一数据集实例")
    void serviceUsesCache() {
        UnifiedAnalysisService.invalidateCache();
        TrainingPlan plan = plan(new Spec());
        UnifiedAnalysisService service = new UnifiedAnalysisService();
        assertSame(service.dataset(plan), service.dataset(plan));
        assertTrue(UnifiedAnalysisService.cacheSize() >= 1);
        UnifiedAnalysisService.invalidateCache();
        assertEquals(0, UnifiedAnalysisService.cacheSize());
    }
}
