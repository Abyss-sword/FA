package service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import report.SimpleReport;
import storage.MemoryTrainingPlanStorage;
import util.LanguageManager;

/**
 * 报告生成的集成测试：确保报告用到的所有 i18n key 都存在于两个语言文件中，
 * 不会把 "report.xxx.yyy" 这种原始 key 直接显示给用户。
 *
 * <p>该用例同时覆盖中文/英文两套资源与四份报告（强度、进度、风险、综合）。
 * 需要 JavaFX 的 property 类（LanguageManager 使用），但不需要启动 JavaFX 工具包。
 */
class ReportTextIntegrationTest {

    /** 资源缺失时 report 文本里会残留的 key 形态，例如 report.progress.strength.title。 */
    private static final Pattern RAW_KEY = Pattern.compile("report\\.[a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+");

    private final IntensityCalculator intensityCalculator = new IntensityCalculator();
    private final FatigueEstimator fatigueEstimator = new FatigueEstimator();
    private final ProgressAnalyzer progressAnalyzer = new ProgressAnalyzer(intensityCalculator, fatigueEstimator);
    private final InjuryRiskAnalyzer riskAnalyzer =
            new InjuryRiskAnalyzer(new VolumeCalculator(), intensityCalculator, fatigueEstimator);

    private LanguageManager languageManager;

    @BeforeEach
    void setUp() {
        languageManager = LanguageManager.getInstance();
        languageManager.setCurrentLanguage(LanguageManager.Language.CHINESE);
    }

    @AfterEach
    void tearDown() {
        languageManager.setCurrentLanguage(LanguageManager.Language.CHINESE);
    }

    private TrainingPlan samplePlan() {
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        List<Exercise> exercises = plan.getExercises();
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int week = 0; week < 8; week++) {
            TrainingSession session = new TrainingSession(start.plusWeeks(week));
            session.addRecord(new TrainingRecord(exercises.get(0), 100 + week * 2, 5, 3, 8, 0));
            session.addRecord(new TrainingRecord(exercises.get(1), 60 + week, 8, 3, 7, 0));
            plan.addSession(session);
        }
        return plan;
    }

    private void assertNoRawKeys(String reportText) {
        Matcher matcher = RAW_KEY.matcher(reportText);
        StringBuilder leaked = new StringBuilder();
        while (matcher.find()) {
            leaked.append(matcher.group()).append(' ');
        }
        assertFalse(reportText.isEmpty(), "报告不应为空");
        assertFalse(leaked.length() > 0, "报告中残留了未翻译的资源 key: " + leaked);
        assertTrue(reportText.contains("╔"), "报告应包含格式化边框");
        assertFalse(reportText.contains("#"), "报告不应向用户展示 # 标记");
        assertFalse(reportText.contains("**"), "报告不应向用户展示 ** 标记");
    }

    private void generateAllReports(TrainingPlan plan) {
        assertNoRawKeys(intensityCalculator.generateDetailedIntensityReport(plan));
        assertNoRawKeys(fatigueEstimator.generateDetailedFatigueReport(plan));
        assertNoRawKeys(progressAnalyzer.generateDetailedProgressReport(plan));
        assertNoRawKeys(riskAnalyzer.generateDetailedRiskReport(plan));

        PlanScoringService scoringService = new PlanScoringService(
                new VolumeCalculator(), intensityCalculator, fatigueEstimator, riskAnalyzer);
        TrainingSuggestionEngine suggestionEngine = new TrainingSuggestionEngine(
                new VolumeCalculator(), intensityCalculator, fatigueEstimator, progressAnalyzer);
        SimpleReport report = new SimpleReport(scoringService, progressAnalyzer, suggestionEngine, riskAnalyzer);
        assertNoRawKeys(report.generateFullReport(plan));
    }

    @Test
    @DisplayName("中文报告的 i18n key 全覆盖且不缩水")
    void chineseReportsHaveAllKeys() {
        generateAllReports(samplePlan());
    }

    @Test
    @DisplayName("英文报告的 i18n key 全覆盖")
    void englishReportsHaveAllKeys() {
        languageManager.setCurrentLanguage(LanguageManager.Language.ENGLISH);
        generateAllReports(samplePlan());
    }


    @Test
    @DisplayName("训练会话/动作编号不使用 # 标记")
    void reportLabelsDoNotContainHash() {
        assertFalse(languageManager.getString("dialog.training.details.exercise.item").contains("#"));
        assertFalse(languageManager.getString("report.session").contains("#"));
        assertFalse(languageManager.getString("report.intensity.record").contains("#"));
        assertFalse(languageManager.getString("report.fatigue.action").contains("#"));
    }
}
