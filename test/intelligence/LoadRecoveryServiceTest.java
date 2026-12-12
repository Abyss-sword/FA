package intelligence;

import model.Exercise;
import model.InjuryRiskLevel;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadRecoveryServiceTest {

    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);
    private final Exercise pullUp = TestFixtures.bodyweight("测试引体", MuscleGroup.BACK);
    private final LoadRecoveryService service = new LoadRecoveryService();

    private TrainingSession session(TrainingPlan plan, String date, double weight, int reps) {
        return TestFixtures.session(plan, LocalDate.parse(date),
                TestFixtures.record(squat, TestFixtures.set(weight, reps)));
    }

    @Test
    void lastTrainingUsesRealEndedAtHours() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TrainingSession session = session(plan, "2026-11-28", 60, 10);
        TestFixtures.sessionWithTimes(session, "2026-11-28T17:30:00", "2026-11-28T18:30:00");
        LoadRecoveryService.LastTrainingInfo info = service.lastTraining(plan,
                LocalDateTime.of(2026, 11, 29, 8, 30));
        assertEquals(LoadRecoveryService.LastTrainingInfo.PRECISION_EXACT, info.precision());
        assertEquals(14.0, info.hoursSince(), 1e-9);
        assertTrue(info.exactTimeKnown());
        assertTrue(info.displayText().contains("14"));
        assertTrue(info.displayText().contains("距上次训练"));
    }

    @Test
    void dateOnlyHistoryNeverClaimsPreciseRecovery() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-25", 60, 10);
        LoadRecoveryService.LastTrainingInfo info = service.lastTraining(plan,
                LocalDateTime.of(2026, 11, 29, 10, 0));
        assertEquals(LoadRecoveryService.LastTrainingInfo.PRECISION_DATE_ONLY, info.precision());
        assertNull(info.hoursSince());
        assertEquals(4, info.daysSince());
        assertTrue(info.displayText().contains("约 4 天前"));
        assertFalse(info.displayText().contains("%"));
        assertTrue(info.rangeText().contains("未记录起止时间"));
    }

    @Test
    void noTrainingRecordIsUnknownNotRecovered() {
        LoadRecoveryService.LastTrainingInfo info = service.lastTraining(new TrainingPlan("空计划"),
                LocalDateTime.of(2026, 11, 29, 10, 0));
        assertEquals(LoadRecoveryService.LastTrainingInfo.PRECISION_UNKNOWN, info.precision());
        assertFalse(info.hasTraining());
        assertTrue(info.displayText().contains("暂无训练记录"));
        assertTrue(info.displayText().contains("不等于已恢复"));
    }

    @Test
    void acwrIsDescriptiveWhenHistoryIsLongEnough() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-02", 100, 10);
        session(plan, "2026-11-29", 200, 10);
        LoadRecoveryService.AcwrDescription acwr = service.acwr(plan, LocalDate.of(2026, 11, 29));
        assertTrue(acwr.isAvailable());
        assertEquals(2000.0, acwr.acuteLoadKg(), 1e-9);
        assertEquals(750.0, acwr.chronicWeeklyLoadKg(), 1e-9);
        assertEquals(2.67, acwr.metric().value(), 1e-9);
        assertEquals(28, acwr.historySpanDays());
        assertTrue(acwr.denominatorIncludesAcuteWindow());
        assertTrue(acwr.interpretation().contains("描述性"));
        assertEquals(DataCompleteness.FULL, acwr.metric().dataCompleteness());
    }

    @Test
    void acwrIsNotComputedWhenHistoryShorterThan28Days() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-25", 100, 10);
        session(plan, "2026-11-29", 100, 10);
        LoadRecoveryService.AcwrDescription acwr = service.acwr(plan, LocalDate.of(2026, 11, 29));
        assertFalse(acwr.isAvailable());
        assertNull(acwr.metric().value());
        assertEquals(DataCompleteness.INSUFFICIENT, acwr.metric().dataCompleteness());
        assertTrue(acwr.metric().qualityFlags().contains(QualityFlags.INSUFFICIENT_HISTORY));
        assertTrue(acwr.interpretation().contains("不可计算"));
    }

    @Test
    void acwrIsNotComputedWhenChronicLoadIsZero() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 11, 1),
                TestFixtures.record(pullUp, TestFixtures.set(0, 10)));
        TestFixtures.session(plan, LocalDate.of(2026, 11, 29),
                TestFixtures.record(pullUp, TestFixtures.set(0, 10)));
        LoadRecoveryService.AcwrDescription acwr = service.acwr(plan, LocalDate.of(2026, 11, 29));
        assertFalse(acwr.isAvailable());
        assertTrue(acwr.metric().qualityFlags().contains(QualityFlags.CHRONIC_LOAD_ZERO));
        assertTrue(acwr.interpretation().contains("不可计算"));
        assertFalse(acwr.interpretation().contains("低风险"));
    }

    @Test
    void acwrKeepsExtremeRatiosDescriptiveWithoutCap() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-02", 100, 10);
        session(plan, "2026-11-29", 1000, 10);
        LoadRecoveryService.AcwrDescription acwr = service.acwr(plan, LocalDate.of(2026, 11, 29));
        assertTrue(acwr.isAvailable());
        assertEquals(3.64, acwr.metric().value(), 1e-9);
        assertTrue(acwr.interpretation().contains("描述性"));
        assertTrue(acwr.interpretation().contains("伤害预测"));
    }

    @Test
    void sameDayMultipleSessionsAreSummedInAcuteLoad() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-02", 100, 10);
        session(plan, "2026-11-29", 100, 10);
        session(plan, "2026-11-29", 50, 10);
        LoadRecoveryService.AcwrDescription acwr = service.acwr(plan, LocalDate.of(2026, 11, 29));
        assertTrue(acwr.isAvailable());
        assertEquals(1500.0, acwr.acuteLoadKg(), 1e-9);
        assertEquals(625.0, acwr.chronicWeeklyLoadKg(), 1e-9);
        assertEquals(2.4, acwr.metric().value(), 1e-9);
    }

    @Test
    void recoveryHintsIncludeSubjectiveInputsAndMissingFields() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-25", 60, 10);
        LoadRecoveryService.RecoveryHints hints = service.recoveryHints(plan,
                LocalDateTime.of(2026, 11, 29, 10, 0),
                new LoadRecoveryService.SubjectiveState(7.5, null, null, null));
        assertEquals(DataCompleteness.PARTIAL, hints.completeness());
        assertTrue(hints.missingInputs().contains("睡眠质量"));
        assertTrue(hints.missingInputs().contains("肌肉酸痛"));
        assertTrue(hints.missingInputs().contains("主观准备度"));
        assertFalse(hints.missingInputs().contains("睡眠时长"));
        assertTrue(hints.headline().contains("ACWR"));
        assertTrue(hints.hints().stream().anyMatch(hint -> hint.kind().equals("SUBJECTIVE")
                && hint.message().contains("睡眠")));
        assertTrue(String.join(" ", hints.disclaimers()).contains("不预测伤害"));
        assertFalse(String.join(" ", hints.disclaimers()).contains("%"));
    }

    @Test
    void recoveryHintsWithNoTrainingMarkInsufficientButNotRecovered() {
        LoadRecoveryService.RecoveryHints hints = service.recoveryHints(new TrainingPlan("空计划"),
                LocalDateTime.of(2026, 11, 29, 10, 0), LoadRecoveryService.SubjectiveState.empty());
        assertEquals(DataCompleteness.INSUFFICIENT, hints.completeness());
        assertTrue(String.join(" ", hints.disclaimers()).contains("不代表肌肉已恢复"));
        assertTrue(hints.headline().contains("无记录"));
    }

    @Test
    void legacyLowLabelMigratesToNoElevatedSignalWithoutProbabilityWording() {
        LoadRecoveryService.LegacyRiskMigration migration = service.migrateLegacyRisk(
                InjuryRiskLevel.LOW, DataCompleteness.FULL, "旧报告说明");
        assertEquals(LoadRecoveryService.LoadRecoveryFocus.NO_ELEVATED_TRAINING_LOAD_SIGNAL,
                migration.focus());
        assertTrue(migration.title().contains("训练负荷/恢复关注"));
        assertTrue(migration.notes().stream().anyMatch(note -> note.contains("InjuryRiskAnalyzer")));
        String haystack = (migration.title() + " " + migration.explanation() + " "
                + String.join(" ", migration.notes())).toLowerCase();
        assertFalse(haystack.contains("injury probability"));
        assertFalse(haystack.contains("safe"));
        assertTrue(haystack.contains("原口径标签"));
        assertTrue(haystack.contains("low"));
    }

    @Test
    void legacyLowLabelWithInsufficientDataIsInsufficientData() {
        LoadRecoveryService.LegacyRiskMigration migration = service.migrateLegacyRisk(
                InjuryRiskLevel.LOW, DataCompleteness.INSUFFICIENT, null);
        assertEquals(LoadRecoveryService.LoadRecoveryFocus.INSUFFICIENT_DATA, migration.focus());
        assertTrue(migration.title().contains("数据不足"));
    }

    @Test
    void legacyHighLabelMapsToHighAttention() {
        LoadRecoveryService.LegacyRiskMigration migration = service.migrateLegacyRisk(
                InjuryRiskLevel.HIGH, DataCompleteness.PARTIAL, null);
        assertEquals(LoadRecoveryService.LoadRecoveryFocus.HIGH_TRAINING_LOAD_OR_RECOVERY_SIGNAL,
                migration.focus());
        assertTrue(migration.explanation().contains("恢复"));
    }

    @Test
    void newApiCopyNeverClaimsProbabilityOrSafety() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, "2026-11-01", 100, 10);
        session(plan, "2026-11-29", 200, 10);
        LoadRecoveryService.AcwrDescription acwr = service.acwr(plan, LocalDate.of(2026, 11, 29));
        LoadRecoveryService.RecoveryHints hints = service.recoveryHints(plan,
                LocalDateTime.of(2026, 11, 29, 20, 0), LoadRecoveryService.SubjectiveState.empty());
        LoadRecoveryService.LegacyRiskMigration migration = service.migrateLegacyRisk(
                InjuryRiskLevel.MEDIUM, DataCompleteness.FULL, null);
        List<String> copies = new ArrayList<>();
        copies.add(acwr.interpretation());
        copies.addAll(acwr.limitations());
        copies.add(hints.headline());
        hints.hints().forEach(hint -> copies.add(hint.message()));
        copies.addAll(hints.disclaimers());
        copies.add(migration.title());
        copies.add(migration.explanation());
        copies.addAll(migration.notes());
        String haystack = String.join(" ", copies).toLowerCase();
        assertFalse(haystack.contains("injury probability"));
        assertFalse(haystack.contains("safe"));
        assertFalse(haystack.contains("%"));
        assertNotNull(acwr.metric().algorithmVersion());
    }
}
