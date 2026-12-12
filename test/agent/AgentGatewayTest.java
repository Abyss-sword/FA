package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.SimpleJson;

/**
 * AgentGateway：事件顺序、取消/迟到事件丢弃、工具次数/输出/时间上限、重试与审计。
 */
class AgentGatewayTest {

    @TempDir
    Path tempDir;

    private AgentGateway gateway;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
    }

    @AfterEach
    void tearDown() {
        if (gateway != null) {
            gateway.close();
            gateway = null;
        }
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("离线网关：submit 返回 sessionId，事件 START→DELTA…→DONE 且写提交/工具审计")
    void offlineGatewayEmitsOrderedStreamAndAudits() {
        TrainingPlan plan = AgentTestSupport.createPlan("网关计划", "卧推", "深蹲");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(1), "卧推", 60.0, 8, 3);
        ToolRegistry registry = new ToolRegistry();
        gateway = new AgentGateway(new LegacyOfflineRuntime(registry), registry, Runnable::run);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(events::add);

        String sessionId = gateway.submit(AgentRequest.of(null, "本周训练总结")
                .withPlanName("网关计划"));

        assertFalse(sessionId.isBlank());
        assertFalse(events.isEmpty());
        assertEquals(AgentEvent.Type.START, events.get(0).type());
        assertEquals(AgentEvent.Type.DONE, events.get(events.size() - 1).type());
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DELTA));
        for (AgentEvent event : events) {
            assertEquals(sessionId, event.sessionId());
        }
        assertEquals(events, gateway.history(sessionId), "历史事件应与监听器收到的一致");
        assertFalse(gateway.isRunning(sessionId));
        assertEquals(1, AgentTestSupport.auditCount("AGENT_SUBMIT"));
        assertTrue(AgentTestSupport.auditCount("AGENT_TOOL_CALL") >= 2,
                "只读工具调用应写审计");
        assertEquals(0, AgentTestSupport.auditCount("AGENT_CANCEL"));
        assertEquals("LEGACY_OFFLINE", gateway.runtimeName());
        assertTrue(gateway.available());
    }

    @Test
    @DisplayName("取消立即生效：迟到 DELTA/DONE 被丢弃，迟到提案工具返回 CANCELLED 且不落库")
    void cancelDropsLateEventsAndRejectsLateProposalWrite() {
        AgentTestSupport.ScriptedRuntime runtime = new AgentTestSupport.ScriptedRuntime((sessionId, sink, executor) -> {
            ToolResult late = executor.invoke(sessionId,
                    AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, "{\"workoutUuid\":\"w-1\"}");
            cancelledToolResults.add(late);
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DELTA, "迟到文本"));
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.PROPOSAL, "迟到提案"));
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, "迟到完成"));
        });
        gateway = new AgentGateway(runtime, new ToolRegistry(), Runnable::run);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(event -> {
            events.add(event);
            if (event.type() == AgentEvent.Type.START) {
                assertTrue(gateway.cancel(event.sessionId()), "监听器内取消应成功");
            }
        });
        String sessionId = gateway.submit(AgentRequest.of(null, "取消我"));

        assertEquals(2, events.size(), "取消后只能收到 START 与 CANCELLED：" + events);
        assertEquals(AgentEvent.Type.START, events.get(0).type());
        assertEquals(AgentEvent.Type.CANCELLED, events.get(1).type());
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DONE));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DELTA));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.PROPOSAL));
        assertEquals(1, cancelledToolResults.size());
        assertFalse(cancelledToolResults.get(0).ok());
        assertEquals("CANCELLED", cancelledToolResults.get(0).errorCode());
        assertEquals(0, AgentTestSupport.count("SELECT COUNT(*) FROM action_proposal"),
                "取消后迟到提案不得落库");
        assertEquals(1, AgentTestSupport.auditCount("AGENT_CANCEL"));
        assertTrue(runtime.cancelledSessions().contains(sessionId), "应通知运行时取消");
        assertTrue(gateway.activeSessionIds().isEmpty(), "取消后不应仍在运行");
    }

    @Test
    @DisplayName("工具次数上限：第 N+1 次调用被拒绝并写 AGENT_TOOL_LIMIT 审计")
    void toolCallLimitEnforced() {
        AgentTestSupport.ScriptedRuntime runtime = new AgentTestSupport.ScriptedRuntime((sessionId, sink, executor) -> {
            for (int i = 0; i < 3; i++) {
                limitedToolResults.add(executor.invoke(sessionId,
                        AgentPolicy.TOOL_TODAY_SUMMARY, "{}"));
            }
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, ""));
        });
        gateway = new AgentGateway(runtime, new ToolRegistry(), Runnable::run);
        String sessionId = gateway.submit(AgentRequest.of(null, "工具上限")
                .withBudget(2, 60_000L, 6_000));
        assertTrue(sessionId != null && !sessionId.isBlank());
        assertEquals(3, limitedToolResults.size());
        assertTrue(limitedToolResults.get(0).ok());
        assertTrue(limitedToolResults.get(1).ok());
        assertFalse(limitedToolResults.get(2).ok());
        assertEquals("TOOL_LIMIT", limitedToolResults.get(2).errorCode());
        assertEquals(1, AgentTestSupport.auditCount("AGENT_TOOL_LIMIT"));
    }

    @Test
    @DisplayName("输出字符上限：超限发 ERROR(OUTPUT_LIMIT)，不转发超限 DELTA 且无 DONE")
    void outputLimitEnforced() {
        AgentTestSupport.ScriptedRuntime runtime = new AgentTestSupport.ScriptedRuntime((sessionId, sink, executor) -> {
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DELTA, "x".repeat(600)));
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, ""));
        });
        gateway = new AgentGateway(runtime, new ToolRegistry(), Runnable::run);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(events::add);
        gateway.submit(AgentRequest.of(null, "输出上限").withBudget(8, 60_000L, 500));

        assertEquals(AgentEvent.Type.START, events.get(0).type());
        AgentEvent last = events.get(events.size() - 1);
        assertEquals(AgentEvent.Type.ERROR, last.type());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(last.payloadJson()));
        assertEquals("OUTPUT_LIMIT", SimpleJson.string(payload, "code"));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DELTA));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DONE));
    }

    @Test
    @DisplayName("运行时长上限：超时发 ERROR(TIMEOUT)")
    void timeoutEnforced() {
        AgentTestSupport.ScriptedRuntime runtime = new AgentTestSupport.ScriptedRuntime((sessionId, sink, executor) -> {
            try {
                Thread.sleep(1_200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DELTA, "too late"));
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, ""));
        });
        gateway = new AgentGateway(runtime, new ToolRegistry(), Runnable::run);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(events::add);
        gateway.submit(AgentRequest.of(null, "超时").withBudget(8, 1_000L, 6_000));

        AgentEvent last = events.get(events.size() - 1);
        assertEquals(AgentEvent.Type.ERROR, last.type());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(last.payloadJson()));
        assertEquals("TIMEOUT", SimpleJson.string(payload, "code"));
    }

    @Test
    @DisplayName("重试：已结束会话可用同一请求重新提交（新 sessionId）并写审计")
    void retryCreatesNewSession() {
        TrainingPlan plan = AgentTestSupport.createPlan("重试计划", "卧推");
        AgentTestSupport.saveSession(plan, LocalDate.now().minusDays(1), "卧推", 60.0, 8, 2);
        ToolRegistry registry = new ToolRegistry();
        gateway = new AgentGateway(new LegacyOfflineRuntime(registry), registry, Runnable::run);
        String first = gateway.submit(AgentRequest.of(null, "本周总结").withPlanName("重试计划"));
        assertFalse(gateway.isRunning(first));
        String second = gateway.retry(first);
        assertNotEquals(first, second);
        assertFalse(gateway.isRunning(second));
        assertEquals(1, AgentTestSupport.auditCount("AGENT_RETRY"));
        assertEquals(AgentEvent.Type.DONE,
                gateway.history(second).get(gateway.history(second).size() - 1).type());
    }

    @Test
    @DisplayName("在线运行时未配置：START 后 ERROR(AI_NOT_CONFIGURED)，不发起网络请求")
    void unconfiguredOnlineRuntimeEmitsError() {
        ToolRegistry registry = new ToolRegistry();
        OpenAiCompatibleRuntime online = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry));
        gateway = new AgentGateway(online, registry, Runnable::run);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(events::add);
        gateway.submit(AgentRequest.of(null, "你好"));

        assertEquals(AgentEvent.Type.START, events.get(0).type());
        AgentEvent last = events.get(events.size() - 1);
        assertEquals(AgentEvent.Type.ERROR, last.type());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(last.payloadJson()));
        assertEquals("AI_NOT_CONFIGURED", SimpleJson.string(payload, "code"));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DONE));
        assertEquals("OPENAI_COMPATIBLE", gateway.runtimeName());
        assertFalse(gateway.available());
    }

    private final List<ToolResult> cancelledToolResults = new ArrayList<>();
    private final List<ToolResult> limitedToolResults = new ArrayList<>();
}