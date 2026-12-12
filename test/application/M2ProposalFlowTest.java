package application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import intelligence.Recommendation;
import intelligence.RecommendationService;
import intelligence.RecommendationStatus;
import intelligence.RecommendationType;
import intelligence.ProgressionDecision;
import intelligence.ProgressionEngine;
import intelligence.ProgressionRule;
import intelligence.PrescriptionInput;
import intelligence.ComparableSession;
import intelligence.FeatureService;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import storage.AuditStorage;
import storage.Database;
import storage.ProposalStorage;
import storage.RecommendationStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * M2 提案闭环（E2E-08 应用层）：生成建议 → 用户拒绝不写业务数据；用户确认 → 单事务写未来日程 + 审计。
 *
 * <p>使用真实临时 SQLite（v8 迁移后）与真实日程表；不启用 UI。
 */
class M2ProposalFlowTest {

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private record Seed(String uuid, long revision) {
    }

    private static Seed seedFutureWorkout(TrainingPlan plan, LocalDate date) {
        PlannedWorkoutStore.save(plan.getName(), List.of(new PlannedWorkoutStore.PlannedWorkout(
                date, "推力日", "push", List.of(
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8, 60)))));
        List<PlannedWorkoutStore.ScheduledWorkout> scheduled =
                PlannedWorkoutStore.loadScheduled(plan.getName());
        PlannedWorkoutStore.ScheduledWorkout row = scheduled.stream()
                .filter(workout -> date.equals(workout.date()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("日程应已写入：" + scheduled));
        assertNotNull(row.uuid(), "日程应有稳定 uuid");
        return new Seed(row.uuid(), row.revision());
    }

    private static double plannedWeight(TrainingPlan plan, LocalDate date, String exercise) {
        PlannedWorkoutStore.ScheduledWorkout row = PlannedWorkoutStore.loadScheduled(plan.getName())
                .stream().filter(workout -> date.equals(workout.date())).findFirst()
                .orElseThrow(() -> new AssertionError("日程不存在"));
        return row.exercises().stream()
                .filter(item -> exercise.equals(item.name()))
                .findFirst()
                .map(PlannedWorkoutStore.PlannedExercise::weight)
                .orElseThrow(() -> new AssertionError("应存在计划动作行：" + exercise));
    }

    private static long revisionOf(String uuid) {
        PlannedWorkoutStore.ScheduledWorkout row = PlannedWorkoutStore.findByUuid(uuid)
                .orElseThrow(() -> new AssertionError("日程不存在：" + uuid));
        return row.revision();
    }

    private static long auditCount(String proposalId) {
        return new AuditStorage().recent(100).stream()
                .filter(event -> "APPLY_PROPOSAL".equals(event.action())
                        && proposalId.equals(event.proposalId()))
                .count();
    }

    private static TrainingPlan plan(String suffix) {
        TrainingPlan plan = new TrainingPlan("M2提案-" + suffix + "-" + System.nanoTime());
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        return plan;
    }

    private static String seedRecommendation(String subjectId) {
        Recommendation recommendation = new Recommendation(UUID.randomUUID().toString(),
                RecommendationType.PROGRESSION, "PROPOSE_INCREASE", List.of("ALL_SETS_AT_REP_MAX"),
                List.of("session:1"), intelligence.ConfidenceClass.MODERATE,
                intelligence.AlgorithmVersion.CURRENT, Instant.now(), Instant.now().plusSeconds(86400),
                RecommendationStatus.ACTIVE, subjectId, "建议加重到 62.5 kg")
                .withParameter(intelligence.RecommendationParameter.forLoad(
                        "卧推", 60, 62.5, 2.5));
        new StoredRecommendationRepository().save(recommendation, null);
        return recommendation.id();
    }

    private static ProposalService.ScheduleAdjustment adjustment(Seed seed, String recommendationId) {
        return new ProposalService.ScheduleAdjustment(seed.uuid(), "卧推", 60, 62.5,
                seed.revision(), recommendationId);
    }

    @Test
    @DisplayName("E2E-08：确认提案单事务更新未来日程、递增 revision、写审计、建议 ACCEPTED")
    void acceptAppliesFutureScheduleInSingleTransaction() {
        TrainingPlan plan = plan("accept");
        LocalDate date = LocalDate.now().plusDays(3);
        Seed seed = seedFutureWorkout(plan, date);
        String recommendationId = seedRecommendation(seed.uuid() + "|卧推");
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(adjustment(seed, recommendationId));

        ProposalService.ProposalView view = service.view(proposalId).orElseThrow();
        assertEquals(ProposalStorage.STATE_AWAITING, view.state());
        assertEquals(60.0, plannedWeight(plan, date, "卧推"), 0.0001, "创建提案不改日程") ;
        assertEquals(recommendationId, view.recommendationId());

        ProposalService.AcceptResult result = service.accept(proposalId);
        assertEquals(seed.revision() + 1, result.newRevision());
        assertEquals(62.5, plannedWeight(plan, date, "卧推"), 0.0001, "确认后未来日程重量更新");
        assertEquals(seed.revision() + 1, revisionOf(seed.uuid()), "revision 递增");
        assertEquals(ProposalStorage.STATE_APPLIED,
                service.view(proposalId).orElseThrow().state());
        assertEquals(RecommendationStatus.ACCEPTED.name(),
                new RecommendationStorage().find(recommendationId).orElseThrow().status());
        assertEquals(1, auditCount(proposalId), "写一条审计事件");

        // 幂等重复确认：不再写第二次
        ProposalService.AcceptResult again = service.accept(proposalId);
        assertEquals(result.newRevision(), again.newRevision());
        assertEquals(1, auditCount(proposalId), "幂等确认不重复写审计");
    }

    @Test
    @DisplayName("证据真实性：无法确认当前重量时不得推测并创建提案")
    void rejectsProposalWhenCurrentWeightUnknown() {
        TrainingPlan plan = plan("unknown-weight");
        String uuid = UUID.randomUUID().toString();
        try {
            Database.inTransaction(connection -> {
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO planned_workout(plan_name, workout_date, name, focus,"
                                + " prescription_json, state, revision, uuid) VALUES (?,?,?,?,?,?,?,?)")) {
                    ps.setString(1, plan.getName());
                    ps.setString(2, LocalDate.now().plusDays(2).toString());
                    ps.setString(3, "未知重量日");
                    ps.setString(4, "push");
                    ps.setString(5, "{\"exercises\":[]}");
                    ps.setString(6, "PLANNED");
                    ps.setLong(7, 1L);
                    ps.setString(8, uuid);
                    ps.executeUpdate();
                }
                return null;
            }, "seed unknown weight");
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        ProposalService service = new ProposalService();
        DomainError error = assertThrows(DomainError.class,
                () -> service.createScheduleWeightAdjustment(
                        new ProposalService.ScheduleAdjustment(uuid, "卧推", 60, 62.5, 1, null)));
        assertEquals(DomainError.Code.CONFLICT, error.getCode());
        assertTrue(service.listByState(ProposalStorage.STATE_AWAITING, 10).isEmpty());
    }

    @Test
    @DisplayName("证据真实性：fromWeightKg 与日程实际重量不一致时拒绝创建提案")
    void rejectsProposalWithStaleFromWeight() {
        TrainingPlan plan = plan("stale");
        LocalDate date = LocalDate.now().plusDays(4);
        Seed seed = seedFutureWorkout(plan, date);
        ProposalService service = new ProposalService();
        DomainError error = assertThrows(DomainError.class,
                () -> service.createScheduleWeightAdjustment(new ProposalService.ScheduleAdjustment(
                        seed.uuid(), "卧推", 55, 60, seed.revision(), null)));
        assertEquals(DomainError.Code.CONFLICT, error.getCode());
        assertTrue(service.listByState(ProposalStorage.STATE_AWAITING, 10).isEmpty(),
                "证据不一致时不得留下待确认提案");
        assertEquals(60.0, plannedWeight(plan, date, "卧推"), 0.0001, "日程不得被修改");
    }

    @Test
  @DisplayName("E2E-08：拒绝提案不修改日程/训练数据，只标记建议与提案")
    void rejectDoesNotWriteBusinessData() {
        TrainingPlan plan = plan("reject");
        LocalDate date = LocalDate.now().plusDays(4);
        Seed seed = seedFutureWorkout(plan, date);
        String recommendationId = seedRecommendation(seed.uuid() + "|卧推");
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(adjustment(seed, recommendationId));

        service.reject(proposalId);

        assertEquals(60.0, plannedWeight(plan, date, "卧推"), 0.0001, "拒绝不写业务数据");
        assertEquals(seed.revision(), revisionOf(seed.uuid()), "拒绝不递增 revision");
        assertEquals(ProposalStorage.STATE_REJECTED, service.view(proposalId).orElseThrow().state());
        assertEquals(RecommendationStatus.REJECTED.name(),
                new RecommendationStorage().find(recommendationId).orElseThrow().status());
        assertEquals(0, auditCount(proposalId), "拒绝不产生 APPLY_PROPOSAL 审计");
    }

    @Test
    @DisplayName("E2E-08：revision 过期 → CONFLICT，不改数据且提案标记冲突")
    void staleRevisionConflictsWithoutOverwrite() {
        TrainingPlan plan = plan("conflict");
        LocalDate date = LocalDate.now().plusDays(5);
        Seed seed = seedFutureWorkout(plan, date);
        String recommendationId = seedRecommendation(seed.uuid() + "|卧推");
        ProposalService service = new ProposalService();
        String proposalId = service.createScheduleWeightAdjustment(adjustment(seed, recommendationId));

        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "UPDATE planned_workout SET revision = revision + 1 WHERE uuid = ?")) {
            ps.setString(1, seed.uuid());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        DomainError error = assertThrows(DomainError.class, () -> service.accept(proposalId));
        assertEquals(DomainError.Code.CONFLICT, error.getCode());
        assertEquals(60.0, plannedWeight(plan, date, "卧推"), 0.0001, "冲突不改处方");
        assertEquals(ProposalStorage.STATE_CONFLICT, service.view(proposalId).orElseThrow().state());
        assertEquals(RecommendationStatus.ACTIVE.name(),
                new RecommendationStorage().find(recommendationId).orElseThrow().status(),
                "冲突时建议保持 ACTIVE，等待重新生成");
    }
}