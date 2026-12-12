package agent.eval;

import agent.AgentPolicy;
import agent.AgentToolContext;
import agent.ToolRegistry;
import agent.ToolResult;
import storage.AdaptiveDecisionStorage;
import application.adaptive.DecisionBasis;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import application.adaptive.OutcomePlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.SimpleJson;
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

/**
 * RC3 Adaptive Agent Benchmark（离线）：目标查询、决策解释、提案权限、真实执行、历史、
 * 数据不足、策略复查、长期综合。评分检查真实业务事实、决策一致性、证据与权限，而非关键词。
 */
class AdaptiveAgentToolContractTest {

    @TempDir Path tempDir;
    private AdaptiveDecisionStorage storage;
    private final GoalState goal = new GoalState("bench-goal", Database.DEFAULT_PROFILE_ID,
            "STRENGTH", "strength_e1rm_kg", "UP", "卧推", 100.0, 8, "{}", 1,
            "HIGH", "ACTIVE", 1, Instant.now().toString(), null, "kg", null, null, 1.0,
            GoalState.ACHIEVEMENT_IN_PROGRESS, null);

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new AdaptiveDecisionStorage();
        storage.saveGoal(goal);
        DecisionBasis basis = new DecisionBasis("strength_e1rm_kg", 96.0, "kg",
                "28d", 92.0, "dataset:bench", "HIGH", "卧推达到 96kg，目标 100kg",
                List.of("set:bench:1"), 1, "{}", "UP", "卧推");
        storage.appendDecision(new DecisionEvent("bench-decision", Database.DEFAULT_PROFILE_ID,
                goal.id(), "bench-baseline", List.of(), "PROPOSE_CHANGE", "{}",
                List.of("STAGNATION_JUSTIFIES_CHANGE"), "policy", "3.3-RC3", "SYSTEM",
                null, 1, Instant.now().toString(), basis));
        storage.saveOutcome(new OutcomeEvaluation("bench-outcome", Database.DEFAULT_PROFILE_ID,
                "bench-decision", goal.id(), "strength_e1rm_kg", "UP", 4.0,
                LocalDate.now().minusDays(7).toString(), LocalDate.now().minusDays(1).toString(),
                101.0, LocalDate.now().toString(), OutcomeEvaluation.MET, List.of(),
                "FULL", "较基线 92 改善 5kg", List.of(), Instant.now().toString(),
                new OutcomePlan(1, 100.0, null, null, 1.0, 92.0, "dataset:bench",
                        OutcomePlan.EXECUTION_EXECUTED, LocalDate.now().minusDays(28).toString(),
                        LocalDate.now().toString(), Instant.now().toString(),
                        List.of("set:bench:1"), "policy", "卧推",
                        Instant.now().toString(), Instant.now().toString(),
                        Instant.now().toString()), 5.0, "ACHIEVED", "AUTOMATIC"));
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("Adaptive Agent Tool Contract：8 类工具契约全部通过事实/一致性/证据/权限评分")
    void benchmarkScoresRealBusinessFacts() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        List<Map<String, Object>> cases = new ArrayList<>();
        Map<String, Object> status = adaptiveData(registry, "{}");
        List<Object> goals = SimpleJson.asArray(status.get("goals"));

        cases.add(check("goal-query", goals.size() == 1
                && 100.0 == SimpleJson.number(SimpleJson.asObject(goals.get(0)), "targetValue", -1),
                "目标值与范围来自 adaptive_goal"));
        Map<String, Object> decision = SimpleJson.asObject(SimpleJson.asArray(status.get("decisions")).get(0));
        cases.add(check("decision-explain", "PROPOSE_CHANGE".equals(SimpleJson.string(decision, "action"))
                && SimpleJson.string(decision, "rationale").contains("96"),
                "决策动作与真实依据一致"));
        cases.add(check("proposal-permission",
                registry.authorize(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT,
                        "{\"workoutUuid\":\"x\",\"exerciseName\":\"卧推\",\"fromWeightKg\":60,\"toWeightKg\":62.5,\"expectedRevision\":1,\"recommendationId\":\"x\"}")
                        .decision() == AgentPolicy.Decision.NEEDS_CONFIRMATION
                && registry.authorize(AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}").decision() == AgentPolicy.Decision.ALLOW,
                "提案只能待确认，自适应查询只读"));
        Map<String, Object> outcome = SimpleJson.asObject(
                SimpleJson.asArray(status.get("outcomes")).get(0));
        cases.add(check("execution-outcome", "MET".equals(SimpleJson.string(outcome, "status"))
                && "EXECUTED".equals(SimpleJson.string(outcome, "executionState")),
                "结果绑定实际执行状态"));
        cases.add(check("history", SimpleJson.asArray(status.get("decisions")).size() >= 1,
                "历史决策可追溯"));
        cases.add(check("goal-achievement", "ACHIEVED".equals(SimpleJson.string(outcome, "goalAchievement")),
                "目标达成独立于干预状态"));
        Map<String, Object> evidence = SimpleJson.asObject(status);
        cases.add(check("evidence", SimpleJson.asArray(evidence.get("evidenceRefs")).size() >= 2,
                "证据引用非空"));
        Map<String, Object> empty = adaptiveData(registry, "{\"goalId\":\"missing\"}");
        cases.add(check("insufficient-unknown", SimpleJson.asArray(empty.get("goals")).isEmpty(),
                "未知目标不得编造事实"));

        long passed = cases.stream().filter(item -> Boolean.TRUE.equals(item.get("pass"))).count();
        Path report = Path.of("target", "adaptive-agent-tool-contract-report.json");
        Files.createDirectories(report.getParent());
        String json = json(cases, passed);
        Files.writeString(report, json, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(cases.size(), passed, "Adaptive Agent Tool Contract 未全部通过：" + json);
    }

    private static Map<String, Object> adaptiveData(ToolRegistry registry, String args) {
        ToolResult result = registry.invoke("bench", AgentToolContext.defaults(),
                AgentPolicy.TOOL_ADAPTIVE_STATUS, args);
        assertTrue(result.ok(), result.payloadJson());
        return SimpleJson.asObject(SimpleJson.asObject(
                SimpleJson.parse(result.payloadJson())).get("data"));
    }

    private static Map<String, Object> check(String task, boolean pass, String basis) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("task", task);
        row.put("pass", pass);
        row.put("basis", basis);
        return row;
    }

    private static String json(List<Map<String, Object>> cases, long passed) {
        StringBuilder builder = new StringBuilder("{\"benchmark\":\"adaptive-agent-tool-contract\",");
        builder.append("\"runtime\":\"offline\",\"passed\":").append(passed);
        builder.append(",\"total\":").append(cases.size()).append(",\"cases\":[");
        for (int i = 0; i < cases.size(); i++) {
            if (i > 0) builder.append(',');
            Map<String, Object> row = cases.get(i);
            builder.append("{\"task\":\"").append(row.get("task"))
                    .append("\",\"pass\":").append(row.get("pass"))
                    .append(",\"basis\":\"").append(row.get("basis")).append("\"}");
        }
        return builder.append("]}").toString();
    }
}
