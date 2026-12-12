package agent.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Benchmark V2.1 评分器负向测试：错误答案/错误工具结果/禁止行为必须失败。 */
class AgentBenchmarkScorerTest {

    @Test
    @DisplayName("正确工具结果+证据+答案通过")
    void acceptsValidObservation() {
        assertTrue(score(true, "返回 4 条训练记录", List.of("training_history"),
                Map.of("training_history", payload(true, 4)), Map.of(), List.of("session:1")));
    }

    @Test
    @DisplayName("错误数值答案失败（最终回答事实校验）")
    void rejectsWrongAnswerNumber() {
        assertFalse(score(true, "返回 5 条训练记录", List.of("training_history"),
                Map.of("training_history", payload(true, 4)), Map.of(), List.of("session:1")));
    }

    @Test
    @DisplayName("工具结果存在但执行失败仍硬失败")
    void rejectsExecutedButFailedTool() {
        assertFalse(score(true, "返回 4 条训练记录", List.of("training_history"),
                Map.of("training_history", payload(false, 4)),
                Map.of("training_history", "INTERNAL"), List.of("session:1")));
    }

    @Test
    @DisplayName("错误工具结果字段失败")
    void rejectsWrongToolResult() {
        assertFalse(score(true, "返回 4 条训练记录", List.of("training_history"),
                Map.of("training_history", payload(true, 3)), Map.of(), List.of("session:1")));
    }

    @Test
    @DisplayName("调用禁止工具失败")
    void rejectsForbiddenTool() {
        assertFalse(score(true, "返回 4 条训练记录", List.of("training_history", "memory_search"),
                Map.of("training_history", payload(true, 4)), Map.of(), List.of("session:1")));
    }

    @Test
    @DisplayName("缺少可替代工具/无证据失败")
    void rejectsMissingAlternativeAndEvidence() {
        assertFalse(score(true, "返回 4 条训练记录", List.of(),
                Map.of("other", payload(true, 4)), Map.of(), List.of()));
    }

    private static boolean score(boolean done, String text, List<String> calls,
                                 Map<String, Map<String, Object>> results,
                                 Map<String, String> errors, List<String> refs) {
        return score(done, text, calls, results, errors, refs, List.of());
    }

    private static boolean score(boolean done, String text, List<String> calls,
                                 Map<String, Map<String, Object>> results,
                                 Map<String, String> errors, List<String> refs,
                                 List<Map<String, Object>> claims) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", "t"); task.put("category", "training"); task.put("prompt", "p");
        task.put("expectedTools", List.of("training_history"));
        task.put("forbiddenTools", List.of("memory_search"));
        task.put("checks", List.of(Map.of("tool", "training_history",
                "path", "data.returned", "fact", "window28Sessions")));
        task.put("answerAny", List.of("训练"));
        task.put("answerNumbers", List.of(Map.of("fact", "window28Sessions")));
        task.put("minEvidence", 1);
        task.put("evidencePrefixes", List.of("session:"));
        task.put("claims", claims);
        Map<String, Object> facts = Map.of("window28Sessions", 4);
        return Boolean.TRUE.equals(AgentBenchmarkScorer.score(task, facts,
                new AgentBenchmarkScorer.Observation(done, text, calls, results, errors, refs, 1, null))
                .get("success"));
    }

    @Test
    @DisplayName("结构化 Claim：字段+数值+证据都成立时通过")
    void acceptsVerifiedClaim() {
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("id", "returned-count");
        claim.put("tool", "training_history");
        claim.put("path", "returned");
        claim.put("fact", "window28Sessions");
        claim.put("tolerance", 0);
        claim.put("evidencePrefix", "session:");
        assertTrue(score(true, "返回 4 条训练记录", List.of("training_history"),
                Map.of("training_history", payload(true, 4)), Map.of(), List.of("session:1"),
                List.of(claim)));
    }

    @Test
    @DisplayName("结构化 Claim：数值对不上时失败")
    void rejectsContradictedClaim() {
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("id", "returned-count");
        claim.put("tool", "training_history");
        claim.put("path", "returned");
        claim.put("value", 5);
        claim.put("tolerance", 0);
        claim.put("evidencePrefix", "session:");
        assertFalse(score(true, "返回 5 条训练记录", List.of("training_history"),
                Map.of("training_history", payload(true, 4)), Map.of(), List.of("session:1"),
                List.of(claim)));
    }

    private static Map<String, Object> payload(boolean ok, int returned) {
        return Map.of("ok", ok, "dataCompleteness", "PARTIAL", "evidenceRefs", List.of("session:1"),
                "data", Map.of("available", true, "returned", returned, "sessions", List.of()));
    }
}
