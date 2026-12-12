package application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import intelligence.DataCompleteness;
import intelligence.LoadRecoveryService;
import intelligence.Metric;
import intelligence.MetricService;
import intelligence.Recommendation;
import intelligence.RecommendationType;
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
import storage.Database;
import storage.ProposalStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * M2 诚实性 E2E-07：28 日缺失数据时负荷/营养分析显示不充分，绝不给出虚假安全/精确恢复结论。
 *
 * <p>只验证 ALG-01~03 与建议协调器输出；不启用 UI。
 */
class M2DecisionHonestyTest {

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

    private static TrainingPlan plan(String suffix) {
        TrainingPlan plan = new TrainingPlan("M2诚实-" + suffix + "-" + System.nanoTime());
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        return plan;
    }

    private static void addHistory(TrainingPlan plan, LocalDate date, int sets) {
        TrainingSession session = new TrainingSession(date);
        List<TrainingSet> trainingSets = new ArrayList<>();
        for (int i = 0; i < sets; i++) {
            trainingSets.add(new TrainingSet(60, 8));
        }
        session.addRecord(new TrainingRecord(plan.getExercises().get(0), trainingSets, 8, 0));
        plan.addSession(session);
        new TrainingSessionStorage().saveSession(plan, session);
    }

    @Test
    @DisplayName("E2E-07：空数据 → 训练量不可计算（null/INSUFFICIENT），不写 0 冒充")
    void emptyDataNeverReportsZeroAsFact() {
        TrainingPlan plan = plan("empty");
        Metric volume = new MetricService().volume(plan);
        assertEquals(null, volume.value(), "无数据时指标值为 null");
        assertEquals(DataCompleteness.INSUFFICIENT, volume.dataCompleteness());
        assertFalse(volume.toJson().contains("\"value\":0"), "JSON 不得把未知写 0");
    }

    @Test
    @DisplayName("E2E-07：28 日内数据不足 → ACWR 不可计算；建议明确数据不足且无安全/伤害结论")
    void insufficientHistoryLeadsToHonestRecommendation() {
        TrainingPlan plan = plan("short");
        addHistory(plan, LocalDate.now().minusDays(3), 3);

        LoadRecoveryService loadRecovery = new LoadRecoveryService();
        LocalDateTime now = LocalDateTime.now();
        LoadRecoveryService.LastTrainingInfo last = loadRecovery.lastTraining(plan, now);
        assertTrue(last.hasTraining());
        assertEquals(LoadRecoveryService.LastTrainingInfo.PRECISION_DATE_ONLY, last.precision(),
                "只有日期时不得伪造精确到分钟");
        LoadRecoveryService.AcwrDescription acwr = loadRecovery.acwr(plan, LocalDate.now());
        assertFalse(acwr.isAvailable(), "历史不足 28 日时 ACWR 必须不可用");

        RecommendationCoordinator coordinator = new RecommendationCoordinator();
        RecommendationCoordinator.GenerationReport report = coordinator.generate(plan,
                LocalDate.now(), 14);
        assertTrue(report.loadRecoveryCreated() >= 1, "应生成负荷/恢复建议（明确不足）");
        Recommendation loadRecommendation = coordinator.listActive().stream()
                .map(RecommendationCoordinator.ActiveRecommendation::recommendation)
                .filter(r -> r.type() == RecommendationType.LOAD_RECOVERY)
                .findFirst().orElseThrow(() -> new AssertionError("缺少负荷/恢复建议"));
        assertEquals(intelligence.ConfidenceClass.INSUFFICIENT, loadRecommendation.confidenceClass(),
                "数据不足时置信档为 INSUFFICIENT");
        String summary = loadRecommendation.summary().toLowerCase(java.util.Locale.ROOT);
        assertFalse(summary.contains("safe") || summary.contains("injury probability")
                || summary.contains("安全区间") || summary.contains("伤害概率"),
                "不得声称安全/伤害概率：" + loadRecommendation.summary());
    }

    @Test
    @DisplayName("E2E-07：缺少可比历史 → 不生成进阶提案（不伪造加重建议）")
    void noHistoryMeansNoProgressionProposal() {
        TrainingPlan plan = plan("nohist");
        LocalDate date = LocalDate.now().plusDays(2);
        PlannedWorkoutStore.save(plan.getName(), List.of(new PlannedWorkoutStore.PlannedWorkout(
                date, "推力日", "push", List.of(
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8, 60)))));
        RecommendationCoordinator coordinator = new RecommendationCoordinator();
        coordinator.generate(plan, LocalDate.now(), 14);
        long progressionProposals = new ProposalStorage().listByState(
                ProposalStorage.STATE_AWAITING, 50).stream()
                .filter(p -> p.kind().equals(ProposalService.KIND_SCHEDULE_WEIGHT)).count();
        assertEquals(0, progressionProposals, "无可比历史时不生成加重提案");
        assertTrue(coordinator.listActive().stream().noneMatch(item ->
                        item.recommendation().type() == RecommendationType.PROGRESSION),
                "无可比历史时不生成进阶建议");
    }
}