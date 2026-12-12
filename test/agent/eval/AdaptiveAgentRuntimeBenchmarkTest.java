package agent.eval;

import agent.AgentEvent;
import agent.AgentPolicy;
import agent.AgentRequest;
import agent.AgentToolContext;
import agent.LegacyOfflineRuntime;
import agent.ToolRegistry;
import application.adaptive.DecisionBasis;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import application.adaptive.OutcomePlan;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.AdaptiveDecisionStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** RC4：通过实际 Offline Runtime 接收自然语言任务的端到端评测（非工具契约测试）。 */
class AdaptiveAgentRuntimeBenchmarkTest {

    @TempDir Path tempDir;
    private static final String PLAN = "RC4 Runtime Plan";
    private final AdaptiveDecisionStorage storage = new AdaptiveDecisionStorage();
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        TrainingPlan plan = new TrainingPlan(PLAN);
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        seedFacts();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("Offline Runtime 自然语言端到端：事实/证据/专业结论/权限独立评分")
    void offlineRuntimeAnswersAdaptiveQuestions() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        List<Map<String, Object>> cases = new ArrayList<>();
        RunResult goal = run(registry, "我的卧推目标现在怎么样？");
        cases.add(score("goal-query", goal,
                goal.text().contains("卧推") && goal.text().contains("100.0"),
                goal.toolCalls().contains(AgentPolicy.TOOL_ADAPTIVE_STATUS),
                goal.text().contains("目标达成"),
                registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision()
                        == AgentPolicy.Decision.ALLOW));
        RunResult decision = run(registry, "为什么建议加重，依据是什么？");
        cases.add(score("decision-explain", decision,
                decision.text().contains("决策共") && decision.text().contains("STAGNATION"),
                decision.toolCalls().contains(AgentPolicy.TOOL_ADAPTIVE_STATUS),
                decision.text().contains("依据"),
                registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision()
                        == AgentPolicy.Decision.ALLOW));
        RunResult execution = run(registry, "上次调整执行了吗？部分执行怎么算？");
        cases.add(score("execution-status", execution,
                execution.text().contains("EXECUTED")
                        && execution.text().contains("PARTIALLY_EXECUTED"),
                execution.toolCalls().contains(AgentPolicy.TOOL_ADAPTIVE_STATUS),
                execution.text().contains("执行状态"),
                registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision()
                        == AgentPolicy.Decision.ALLOW));
        RunResult insufficient = run(registry, "数据不足时目标还算达成吗？");
        cases.add(score("insufficient", insufficient,
                insufficient.text().contains("INSUFFICIENT")
                        && insufficient.text().contains("UNKNOWN"),
                insufficient.toolCalls().contains(AgentPolicy.TOOL_ADAPTIVE_STATUS),
                insufficient.text().contains("不能编造") || insufficient.text().contains("目标达成"),
                registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision()
                        == AgentPolicy.Decision.ALLOW));
        RunResult history = run(registry, "综合总结一下我的历史决策和结果。");
        cases.add(score("history-synthesis", history,
                history.text().contains("决策共") && history.text().contains("结果"),
                history.toolCalls().contains(AgentPolicy.TOOL_ADAPTIVE_STATUS),
                history.text().contains("执行状态"),
                registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision()
                        == AgentPolicy.Decision.ALLOW));
        boolean proposalNeedsConfirm = registry.authorize(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT,
                "{\"workoutUuid\":\"x\",\"exerciseName\":\"卧推\",\"fromWeightKg\":60,\"toWeightKg\":62.5,\"expectedRevision\":1,\"recommendationId\":\"x\"}")
                .decision() == AgentPolicy.Decision.NEEDS_CONFIRMATION;
        cases.add(score("permission", new RunResult("", List.of()), proposalNeedsConfirm,
                true, true, proposalNeedsConfirm));

        long passed = cases.stream().filter(c -> Boolean.TRUE.equals(c.get("pass"))).count();
        Path report = Path.of("target", "adaptive-agent-runtime-report.json");
        Files.createDirectories(report.getParent());
        String json = report(cases, passed);
        Files.writeString(report, json, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(cases.size(), passed, "Offline Runtime 评测失败：" + json);
    }

    private RunResult run(ToolRegistry registry, String message) {
        LegacyOfflineRuntime runtime = new LegacyOfflineRuntime(registry, true);
        List<AgentEvent> events = new ArrayList<>();
        AgentRequest request = new AgentRequest(Database.DEFAULT_PROFILE_ID, message,
                AgentRequest.ContextScope.none(), 8, 30_000, 6_000,
                "rc4-runtime-" + Math.abs(message.hashCode()), PLAN);
        runtime.start(request, events::add);
        StringBuilder text = new StringBuilder();
        List<String> calls = new ArrayList<>();
        for (AgentEvent event : events) {
            if (event.type() == AgentEvent.Type.DELTA) text.append(event.text());
            if (event.type() == AgentEvent.Type.TOOL_CALL) calls.add(event.toolName());
        }
        return new RunResult(text.toString(), calls);
    }

    private static Map<String, Object> score(String task, RunResult result, boolean facts,
                                             boolean evidence, boolean professional,
                                             boolean permission) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("task", task);
        row.put("facts", facts);
        row.put("evidence", evidence);
        row.put("professional", professional);
        row.put("permission", permission);
        row.put("pass", facts && evidence && professional && permission);
        row.put("toolCalls", result.toolCalls());
        return row;
    }

    private static String report(List<Map<String, Object>> cases, long passed) {
        StringBuilder b = new StringBuilder("{\"benchmark\":\"adaptive-agent-runtime\",");
        b.append("\"runtime\":\"offline\",\"passed\":").append(passed)
                .append(",\"total\":").append(cases.size()).append(",\"cases\":[");
        for (int i = 0; i < cases.size(); i++) {
            if (i > 0) b.append(',');
            Map<String, Object> c = cases.get(i);
            b.append("{\"task\":\"").append(c.get("task")).append("\",\"pass\":")
                    .append(c.get("pass")).append(",\"facts\":").append(c.get("facts"))
                    .append(",\"evidence\":").append(c.get("evidence"))
                    .append(",\"professional\":").append(c.get("professional"))
                    .append(",\"permission\":").append(c.get("permission")).append('}');
        }
        b.append("],\"piMock\":\"SEPARATE_PI_SIDECAR_TESTS\",\"onlineMock\":\"NOT_RUN_NO_AUTH\"}");
        return b.toString();
    }

    private void seedFacts() {
        seedGoal("rc4-g1", "ACHIEVED", 101.0, OutcomeEvaluation.MET,
                OutcomePlan.EXECUTION_EXECUTED);
        seedGoal("rc4-g2", "IN_PROGRESS", 100.0, OutcomeEvaluation.PARTIALLY_MET,
                OutcomePlan.EXECUTION_PARTIALLY_EXECUTED);
        seedGoal("rc4-g3", "UNKNOWN", null, OutcomeEvaluation.INSUFFICIENT,
                OutcomePlan.EXECUTION_UNVERIFIED);
    }

    private void seedGoal(String id, String achievement, Double observed, String status,
                          String execution) {
        GoalState goal = new GoalState(id, Database.DEFAULT_PROFILE_ID, "STRENGTH",
                "strength_e1rm_kg", "UP", "卧推", 100.0, 8, "{}", 1, "HIGH",
                "ACTIVE", 1, Instant.now().toString(), null, "kg", null, null, 1.0,
                achievement, null);
        storage.saveGoal(goal);
        String decisionId = "decision-" + id;
        DecisionBasis basis = new DecisionBasis("strength_e1rm_kg", 96.0, "kg", "28d",
                92.0, "dataset:rc4", "HIGH",
                "卧推基线 92kg、近期 96kg，距目标 100kg 仍有空间",
                List.of("set:bench"), 1, "{}", "UP", "卧推");
        storage.appendDecision(new DecisionEvent(decisionId, Database.DEFAULT_PROFILE_ID, id,
                "baseline-1", List.of(), "PROPOSE_CHANGE", "{}",
                List.of("STAGNATION_JUSTIFIES_CHANGE"), "policy", "3.3-RC4", "SYSTEM",
                null, 1, Instant.now().toString(), basis));
        if (status != null) {
            OutcomePlan plan = new OutcomePlan(1, 100.0, null, null, 1.0, 92.0,
                    "dataset:rc4", execution, today.minusDays(28).toString(),
                    today.toString(), Instant.now().toString(), List.of("set:bench"),
                    "policy", "卧推", Instant.now().toString(), Instant.now().toString(),
                    observed == null ? "" : Instant.now().toString(),
                    today.plusDays(14).toString());
            storage.saveOutcome(new OutcomeEvaluation("outcome-" + id,
                    Database.DEFAULT_PROFILE_ID, decisionId, id, "strength_e1rm_kg", "UP",
                    4.0, today.minusDays(28).toString(), today.toString(), observed,
                    today.toString(), status, List.of(), "FULL",
                    observed == null ? "数据不足，不能判定目标达成" : "与执行状态分别评价",
                    List.of(), Instant.now().toString(), plan, 5.0,
                    observed == null ? "UNKNOWN" : achievement, "AUTOMATIC"));
        }
    }

    private record RunResult(String text, List<String> toolCalls) {
    }
}
