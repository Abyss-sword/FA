package agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.AiAnalysisService;
import util.AppPreferences;
import util.SimpleJson;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在线 Function Calling 循环：工具、预算、usage、错误恢复。 */
class OnlineToolLoopTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        AppPreferences.setString(AiAnalysisService.KEY_ENABLED, "true");
        AppPreferences.setString(AiAnalysisService.KEY_ENDPOINT, "http://127.0.0.1:1/v1/chat/completions");
        AppPreferences.setString(AiAnalysisService.KEY_MODEL, "test-model");
        System.clearProperty("agent.online.maxRunTokens");
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("agent.online.maxRunTokens");
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("工具调用→结果→最终回答；usage 输入/输出/缓存分别上报")
    void runsToolLoopAndReportsUsage() {
        ScriptedTransport transport = new ScriptedTransport(
                toolCallResponse(120),
                finalResponse(230, true));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.ok("analysis_query", payload())).start(request(4), events::add);

        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.TOOL_CALL
                && "analysis_query".equals(e.toolName())));
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.TOOL_RESULT));
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DELTA
                && e.text() != null && e.text().contains("4 次")));
        AgentEvent done = events.stream().filter(e -> e.type() == AgentEvent.Type.DONE)
                .findFirst().orElseThrow();
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(done.payloadJson()));
        Map<String, Object> usage = SimpleJson.asObject(payload.get("usage"));
        assertEquals(true, usage.get("available"));
        assertEquals(300, ((Number) usage.get("inputTokens")).intValue());
        assertEquals(50, ((Number) usage.get("outputTokens")).intValue());
        assertEquals(50, ((Number) usage.get("cachedTokens")).intValue());
        assertEquals(350, ((Number) usage.get("totalTokens")).intValue());
        assertEquals("MODEL_REPORTED", payload.get("usageSource"));
        assertEquals(1, ((Number) payload.get("toolCalls")).intValue());
        assertEquals(2, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("\"tools\""));
        assertTrue(transport.bodies.get(1).contains("\"role\":\"tool\""));
    }

    @Test
    @DisplayName("usage 缺失时不得假定为 0：DONE 标记 available=false 且不做费用结论")
    void unknownUsageIsExplicit() {
        ScriptedTransport transport = new ScriptedTransport(finalResponse(0, false));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.ok("today_summary", payload())).start(request(2), events::add);
        AgentEvent done = events.stream().filter(e -> e.type() == AgentEvent.Type.DONE)
                .findFirst().orElseThrow();
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(done.payloadJson()));
        Map<String, Object> usage = SimpleJson.asObject(payload.get("usage"));
        assertEquals(false, usage.get("available"));
        assertEquals("UNAVAILABLE", payload.get("usageSource"));
    }

    @Test
    @DisplayName("运行级 token 预算：有 usage 且超限时报 BUDGET_EXCEEDED")
    void budgetExceededFailsClosed() {
        System.setProperty("agent.online.maxRunTokens", "100");
        ScriptedTransport transport = new ScriptedTransport(finalResponse(200, true));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.ok("today_summary", payload())).start(request(2), events::add);
        AgentEvent error = events.stream().filter(e -> e.type() == AgentEvent.Type.ERROR)
                .findFirst().orElseThrow();
        assertTrue(error.payloadJson().contains("BUDGET_EXCEEDED"));
    }

    @Test
    @DisplayName("循环上限：超过 maxToolCalls 时报 TOOL_LIMIT")
    void toolLimitFailsClosed() {
        ScriptedTransport transport = new ScriptedTransport(toolCallResponse(100), toolCallResponse(100));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.ok("analysis_query", payload())).start(request(1), events::add);
        AgentEvent error = events.stream().filter(e -> e.type() == AgentEvent.Type.ERROR)
                .findFirst().orElseThrow();
        assertTrue(error.payloadJson().contains("TOOL_LIMIT"));
    }

    @Test
    @DisplayName("可恢复工具错误：工具失败后模型可继续完成，不被当作最终失败")
    void recoverableToolError() {
        ScriptedTransport transport = new ScriptedTransport(
                toolCallResponse(100), finalResponse(150, true));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.error("analysis_query", "INVALID_ARGUMENT", "windowDays 非法"))
                .start(request(3), events::add);
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.TOOL_RESULT
                && e.payloadJson() != null && e.payloadJson().contains("\"ok\":false")));
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE),
                "工具错误后仍应允许模型恢复并完成");
    }

    @Test
    @DisplayName("必调工具缺失时重试一次：模型先给结论、被要求补 weekly_review")
    void retriesWhenRequiredToolMissing() {
        ScriptedTransport transport = new ScriptedTransport(
                finalResponse(100, true),
                weeklyToolCallResponse(120),
                finalResponse(150, true));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.ok("weekly_review", payload())).start(
                AgentRequest.of(null, "本周训练负荷怎么样", AgentRequest.ContextScope.all())
                        .withSessionId("s-retry").withBudget(6, 60_000, 6_000),
                events::add);
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.TOOL_CALL
                && "weekly_review".equals(e.toolName())), "应补调 weekly_review");
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE));
        assertEquals(3, transport.bodies.size(), "多一次重试请求");
    }

    @Test
    @DisplayName("必调工具未成功完成时不得 DONE，必须 ERROR")
    void requiredToolFailureDoesNotReportSuccess() {
        ScriptedTransport transport = new ScriptedTransport(
                finalResponse(100, true), finalResponse(120, true));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.error("weekly_review", "INVALID_ARGUMENT", "失败")).start(
                AgentRequest.of(null, "本周训练负荷怎么样", AgentRequest.ContextScope.all())
                        .withSessionId("s-required").withBudget(6, 60_000, 6_000),
                events::add);
        AgentEvent error = events.stream().filter(e -> e.type() == AgentEvent.Type.ERROR)
                .findFirst().orElseThrow();
        assertTrue(error.payloadJson().contains("REQUIRED_TOOL_NOT_FULFILLED"));
        assertFalse(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE));
    }

    @Test
    @DisplayName("malformed claims 块不得被当成没有 claims 而放行")
    void malformedClaimsFailClosed() {
        String fence = String.valueOf((char) 96).repeat(3);
        String content = "结论：4 次。\n\n" + fence + "json\n{bad}\n" + fence;
        ScriptedTransport transport = new ScriptedTransport(finalWithContent(content, 100));
        List<AgentEvent> events = new ArrayList<>();
        runtime(transport, ToolResult.ok("today_summary", payload())).start(
                AgentRequest.of(null, "今天状态怎么样", AgentRequest.ContextScope.none())
                        .withSessionId("s-claims").withBudget(3, 60_000, 6_000),
                events::add);
        AgentEvent error = events.stream().filter(e -> e.type() == AgentEvent.Type.ERROR)
                .findFirst().orElseThrow();
        assertTrue(error.payloadJson().contains("CLAIM_VALIDATION_FAILED"));
    }

    private AgentRequest request(int maxToolCalls) {
        return AgentRequest.of(null, "卧推最近 28 天练了几次", AgentRequest.ContextScope.none())
                .withSessionId("s-online")
                .withBudget(maxToolCalls, 60_000, 6_000);
    }

    private OpenAiCompatibleRuntime runtime(ScriptedTransport transport, ToolResult toolResult) {
        ToolRegistry registry = new ToolRegistry();
        OpenAiCompatibleRuntime runtime = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry), new OnlineToolClient(transport));
        runtime.bindToolExecutor((sessionId, toolName, argsJson) -> toolResult);
        return runtime;
    }

    private static String payload() {
        return "{\"ok\":true,\"tool\":\"analysis_query\",\"data\":{\"workingSets\":12},"
                + "\"evidenceRefs\":[\"session:1\"]}";
    }

    private static String weeklyToolCallResponse(int totalTokens) {
        return "{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":[{\"id\":\"call_w\","
                + "\"type\":\"function\",\"function\":{\"name\":\"weekly_review\","
                + "\"arguments\":\"{\\\"basis\\\":\\\"ROLLING_7D\\\"}\"}}]},"
                + "\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":100,"
                + "\"completion_tokens\":20,\"total_tokens\":" + totalTokens + "}}";
    }

    private static String toolCallResponse(int totalTokens) {
        return "{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":[{\"id\":\"call_1\","
                + "\"type\":\"function\",\"function\":{\"name\":\"analysis_query\","
                + "\"arguments\":\"{\\\"exerciseName\\\":\\\"卧推\\\",\\\"windowDays\\\":28}\"}}]},"
                + "\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":100,"
                + "\"completion_tokens\":20,\"total_tokens\":" + totalTokens + "}}";
    }

    private static String finalWithContent(String content, int totalTokens) {
        return "{\"choices\":[{\"message\":{\"content\":" + quoteJson(content) + "},"
                + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":100,"
                + "\"completion_tokens\":20,\"total_tokens\":" + totalTokens + "}}";
    }

    private static String quoteJson(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    private static String finalResponse(int totalTokens, boolean withUsage) {
        String usage = withUsage
                ? ",\"usage\":{\"prompt_tokens\":200,\"completion_tokens\":30,\"total_tokens\":"
                + totalTokens + ",\"prompt_tokens_details\":{\"cached_tokens\":50}}"
                : "";
        return "{\"choices\":[{\"message\":{\"content\":\"结论：最近 28 天 4 次训练。\"},"
                + "\"finish_reason\":\"stop\"}]" + usage + "}";
    }

    /** 有脚本的 HTTP 传输；记录请求体，验证工具结果被回传。 */
    private static final class ScriptedTransport implements OnlineToolClient.Transport {
        private final Deque<String> responses = new ArrayDeque<>();
        private final List<String> bodies = new ArrayList<>();

        ScriptedTransport(String... responses) {
            this.responses.addAll(List.of(responses));
        }

        @Override
        public String post(String endpoint, String body, String apiKey) {
            bodies.add(body);
            if (responses.isEmpty()) {
                throw new IllegalStateException("no scripted response");
            }
            return responses.removeFirst();
        }
    }
}
