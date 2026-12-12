package service;

import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.MemoryTrainingPlanStorage;
import util.LanguageManager;
import util.Units;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 3.2.3：组状态、有效组统计范围、未知 RPE、分分析充分度与导出一致性。 */
class StructuredReportSetStateTest {

    private static StructuredReportModel.Document build(TrainingPlan plan) {
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
        return StructuredReportModel.build(plan, null, null,
                new TrainingReportComposer.Sections(true, true, true, true, true, true, true),
                scoring, fatigue, progress, suggestion, risk);
    }

    @Test
    @DisplayName("完成/跳过/未完成/热身分别计数，训练量/RPE 只统计有效组")
    void setStatusesAndEffectiveScope() {
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        var exercise = plan.getExercises().get(0);

        TrainingSet completed = new TrainingSet(60, 8);
        completed.setState(TrainingSet.STATE_COMPLETED);
        TrainingSet skipped = new TrainingSet(80, 5);
        skipped.setState(TrainingSet.STATE_SKIPPED);
        TrainingSet pending = new TrainingSet(70, 6);
        pending.setState(TrainingSet.STATE_PLANNED);
        TrainingSet warmup = new TrainingSet(40, 10);
        warmup.setWarmup(true);
        warmup.setState(TrainingSet.STATE_COMPLETED);
        TrainingSession first = new TrainingSession(LocalDate.now().minusDays(5));
        first.addRecord(new TrainingRecord(exercise, List.of(completed, skipped, pending, warmup), 0.0, 0));

        TrainingSet effective = new TrainingSet(70, 8);
        effective.setState(TrainingSet.STATE_COMPLETED);
        TrainingSession second = new TrainingSession(LocalDate.now());
        second.addRecord(new TrainingRecord(exercise, List.of(effective), 8.0, 0));
        plan.addSession(first);
        plan.addSession(second);

        StructuredReportModel.Document doc = build(plan);
        assertEquals(2, doc.setCount(), "有效组=2（两组完成且非热身）");
        assertEquals(1, doc.skippedSetCount());
        assertEquals(1, doc.pendingSetCount());
        assertEquals(1, doc.warmupSetCount());
        assertEquals(Units.formatVolume(1040), doc.totalVolume(), "480+560，排除跳过/未完成/热身");
        assertEquals("8.0", doc.averageRpe());
        assertTrue(doc.sets().stream().anyMatch(row -> row.status().contains("跳过")));
        assertTrue(doc.sets().stream().anyMatch(row -> row.status().contains("未完成")));
        assertTrue(doc.sets().stream().anyMatch(row -> row.status().contains("热身")));
        assertTrue(doc.sets().stream().anyMatch(row -> row.status().equals("完成")));
        assertFalse(doc.findings().isEmpty());
        assertTrue(doc.findings().stream().noneMatch(f -> "risk".equals(f.kind())),
                "风险历史不足时不能输出确定的风险结论");
        assertTrue(doc.conclusions().stream().noneMatch(c -> c.endsWith("分析报告")));
        service.StructuredReportModel.Section riskSection = doc.sections().stream()
                .filter(section -> section.title().contains("风险")).findFirst().orElseThrow();
        assertTrue(riskSection.paragraphs().isEmpty() && riskSection.bullets().isEmpty(),
                "风险历史不足时该节不能输出确定分析");
        // 两次有效训练：进展足够；跨度 6 天：风险不足
        // 顺序：评分、疲劳、进展、风险、强度、周小结、建议
        assertTrue(doc.sufficiency().get(1).sufficient());
        assertTrue(doc.sufficiency().get(2).sufficient());
        assertFalse(doc.sufficiency().get(3).sufficient());

        String markdown = doc.toMarkdown();
        assertTrue(markdown.contains("摘要指标"));
        assertTrue(markdown.contains("核心发现"));
        assertTrue(markdown.contains("训练会话明细"));
        assertTrue(markdown.contains("组级明细"));
        assertTrue(markdown.contains("跳过"));
        assertTrue(markdown.contains("未完成"));
        assertTrue(markdown.contains("热身"));
        assertTrue(markdown.contains(Units.formatVolume(1040)));
        assertFalse(markdown.contains("中等风险"), "周小结不能绕过风险充分度输出确定风险");
        assertTrue(markdown.contains("证据与算法边界"));
        assertTrue(markdown.contains(Units.volumeUnit()), "导出与报告一致显示训练量单位");
    }

    @Test
    @DisplayName("单次训练时只有疲劳足够；进展/风险独立标记数据不足，未知 RPE 显示 —")
    void perAnalysisSufficiencyAndUnknownRpe() {
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        TrainingSet only = new TrainingSet(50, 10);
        only.setState(TrainingSet.STATE_COMPLETED);
        TrainingSession session = new TrainingSession(LocalDate.now());
        session.addRecord(new TrainingRecord(plan.getExercises().get(0), List.of(only), 0.0, 0));
        plan.addSession(session);
        StructuredReportModel.Document doc = build(plan);
        assertEquals("—", doc.averageRpe());
        assertTrue(doc.sufficiency().get(1).sufficient());
        assertFalse(doc.sufficiency().get(2).sufficient());
        assertFalse(doc.sufficiency().get(3).sufficient());
        assertFalse(doc.dataSufficiency().isBlank());
        assertTrue(doc.toMarkdown().contains("数据不足"));
        assertTrue(doc.toMarkdown().contains("—"));
    }
}
