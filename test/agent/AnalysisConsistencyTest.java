package agent;

import application.analysis.AnalysisExporter;
import application.analysis.AnalysisFilter;
import application.analysis.AnalysisResult;
import application.analysis.AnalysisSection;
import application.analysis.AnalysisService;
import application.analysis.AnalysisView;
import application.analysis.AnalysisWindow;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.UnifiedAnalysisService;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.StructuredReportModel;
import service.TrainingReportComposer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.TrainingSessionStorage;
import util.Units;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3-A 跨模块一致性：同一合成数据在报告/深度分析/导出/Agent 工具中口径相同。 */
class AnalysisConsistencyTest {

    @TempDir
    Path tempDir;

    private TrainingPlan plan;
    private LocalDate from;
    private LocalDate to;
    private AgentToolContext context;

    private static TrainingSet set(double weight, int reps, String state, boolean warmup, Double rpe) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setState(state);
        set.setWarmup(warmup);
        set.setRpe(rpe);
        return set;
    }

    private void save(TrainingSession session) {
        new TrainingSessionStorage().saveSession(plan, session);
        plan.addSession(session);
    }

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        plan = AgentTestSupport.createPlan("一致性计划", "卧推", "深蹲");
        LocalDate today = LocalDate.now();
        from = today.minusDays(10);
        to = today;
        TrainingSession first = new TrainingSession(today.minusDays(10), "混合组");
        first.setClientId("consistency-1");
        first.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set(60, 8, TrainingSet.STATE_COMPLETED, false, null),
                        set(40, 10, TrainingSet.STATE_COMPLETED, true, null),
                        set(80, 5, TrainingSet.STATE_SKIPPED, false, 9.0),
                        set(70, 6, TrainingSet.STATE_PLANNED, false, null)), 8.0, 0));
        first.addRecord(new TrainingRecord(plan.getExerciseByName("深蹲"),
                List.of(set(100, 5, TrainingSet.STATE_COMPLETED, false, null)), 8.0, 0));
        save(first);
        TrainingSession second = new TrainingSession(today.minusDays(5), "第二次");
        second.setClientId("consistency-2");
        second.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set(65, 5, TrainingSet.STATE_COMPLETED, false, 7.0)), 0.0, 0));
        second.addRecord(new TrainingRecord(plan.getExerciseByName("深蹲"),
                List.of(set(110, 3, TrainingSet.STATE_SKIPPED, false, null)), 0.0, 0));
        save(second);
        TrainingSession third = new TrainingSession(today, "第三次");
        third.setClientId("consistency-3");
        third.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set(70, 3, TrainingSet.STATE_COMPLETED, false, 8.0)), 0.0, 0));
        third.addRecord(new TrainingRecord(plan.getExerciseByName("深蹲"),
                List.of(set(120, 3, TrainingSet.STATE_COMPLETED, false, 8.0)), 0.0, 0));
        save(third);
        context = new AgentToolContext(null, plan.getName());
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("报告、数据集、Agent 历史/动作查询、深度分析与导出共享工作组/训练量")
    void reportDatasetAgentAndDeepAnalysisAgree() {
        UnifiedAnalysisService service = new UnifiedAnalysisService();
        AnalysisDataset dataset = service.dataset(plan).window(from, to);
        assertEquals(5, dataset.counts().effectiveWorkingSets());
        assertEquals(1875.0, dataset.counts().effectiveVolumeKg(), 1e-9);

        StructuredReportModel.Document report = report(plan);
        assertEquals(5, report.setCount());
        assertEquals(3, report.sessionCount());
        assertEquals(Units.formatVolume(1875), report.totalVolume());
        assertEquals("7.8", report.averageRpe());
        String reportMarkdown = report.toMarkdown();
        assertTrue(reportMarkdown.contains(Units.formatVolume(1875)));
        assertTrue(reportMarkdown.contains("5"));

        AgentTools tools = new AgentTools();
        ToolResult historyResult = tools.trainingHistory(context,
                "{\"from\":\"" + from + "\",\"to\":\"" + to + "\",\"limit\":10}");
        assertTrue(historyResult.ok(), historyResult.payloadJson());
        Map<String, Object> history = AgentTestSupport.payloadData(historyResult);
        assertEquals(3.0, ((Number) history.get("returned")).doubleValue(), 1e-9);
        double historyVolume = 0;
        int historySets = 0;
        for (Object row : (List<?>) history.get("sessions")) {
            Map<String, Object> item = util.SimpleJson.asObject((Map<?, ?>) row);
            historyVolume += ((Number) item.get("volumeKg")).doubleValue();
            historySets += ((Number) item.get("workingSets")).intValue();
        }
        assertEquals(1875.0, historyVolume, 1e-9);
        assertEquals(5, historySets);

        ToolResult analysisResult = tools.analysisQuery(context,
                "{\"exerciseName\":\"卧推\",\"windowDays\":30}");
        assertTrue(analysisResult.ok(), analysisResult.payloadJson());
        Map<String, Object> analysis = AgentTestSupport.payloadData(analysisResult);
        assertEquals(3.0, ((Number) analysis.get("workingSets")).doubleValue(), 1e-9);
        assertEquals(1015.0, ((Number) analysis.get("volumeKg")).doubleValue(), 1e-9);

        AnalysisResult deep = new AnalysisService().query(plan, AnalysisView.STRENGTH,
                AnalysisWindow.custom(from, to), AnalysisFilter.none());
        assertFalse(deep.datasetVersion().isBlank());
        AnalysisSection summary = deep.sectionById("strength.summary").orElseThrow();
        String working = summary.rows().stream().filter(row -> row.key().equals("working_sets"))
                .findFirst().orElseThrow().value();
        assertTrue(working.contains("5"), working);
        String tonnage = summary.rows().stream().filter(row -> row.key().equals("tonnage"))
                .findFirst().orElseThrow().value();
        assertTrue(tonnage.contains("1875"), tonnage);
        String deepMarkdown = AnalysisExporter.toMarkdown(deep);
        assertTrue(deepMarkdown.contains("完成工作组"), deepMarkdown);
        assertTrue(deepMarkdown.contains("5 组"), deepMarkdown);
    }

    private StructuredReportModel.Document report(TrainingPlan plan) {
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
        return StructuredReportModel.build(plan, from, to,
                new TrainingReportComposer.Sections(true, true, true, true, true, true, true),
                scoring, fatigue, progress, suggestion, risk);
    }
}
