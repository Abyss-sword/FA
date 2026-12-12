package service;

import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.MemoryTrainingPlanStorage;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 3.2.2 结构化报告：直接模型、完整字段与可导出的 Markdown。 */
class StructuredReportModelTest {

    @Test
    @DisplayName("报告模型包含头/摘要/结论/分节/会话/组/图表/建议/证据")
    void buildsCompleteStructuredReport() {
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        for (int day = 9; day >= 1; day -= 3) {
            TrainingSession session = new TrainingSession(LocalDate.now().minusDays(day));
            for (int i = 0; i < 3; i++) {
                TrainingSet a = new TrainingSet(60 + i * 10, 8);
                a.setState(TrainingSet.STATE_COMPLETED);
                TrainingSet b = new TrainingSet(62.5 + i * 10, 6);
                b.setState(TrainingSet.STATE_COMPLETED);
                session.addRecord(new TrainingRecord(plan.getExercises().get(i), List.of(a, b), 8.0, 0));
            }
            plan.addSession(session);
        }
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);

        StructuredReportModel.Document report = StructuredReportModel.build(plan, null, null,
                new TrainingReportComposer.Sections(true, true, true, true, true, true, true),
                scoring, fatigue, progress, suggestion, risk);

        assertEquals(3, report.sessions().size());
        assertEquals(18, report.sets().size());
        assertEquals(3, report.volumePoints().size());
        assertFalse(report.summary().isEmpty());
        assertFalse(report.conclusions().isEmpty());
        assertFalse(report.evidence().isEmpty());
        assertFalse(report.sections().isEmpty());
        assertTrue(report.score().matches("\\d+\\.\\d"), "评分应来自真实评分服务");
        // 关键：算法分节按行保留，不再把数据行用空格拼成超长段落
        assertTrue(report.sections().stream().flatMap(section -> section.paragraphs().stream())
                        .allMatch(paragraph -> paragraph.length() < 1200),
                "数据行不应被拼接成超长段落");
        String markdown = report.toMarkdown();
        assertTrue(markdown.contains("# " + report.title()));
        assertTrue(markdown.contains("训练会话明细"));
        assertTrue(markdown.contains("组级明细"));
        assertTrue(markdown.contains("证据与算法边界"));
    }
}
