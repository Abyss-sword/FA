package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.AiAnalysisService;
import service.AiChatStore;
import util.AppPreferences;

/** 在线运行时：历史以角色消息传给模型；用户授权的 prebuiltContext 原样发送、不重建。 */
class OpenAiCompatibleRuntimeHistoryTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        AppPreferences.setBoolean(AiAnalysisService.KEY_ENABLED, true);
        AppPreferences.setString(AiAnalysisService.KEY_ENDPOINT, "http://127.0.0.1:1/v1/chat");
        AppPreferences.setString(AiAnalysisService.KEY_MODEL, "test-model");
    }

    @AfterEach
    void tearDown() {
        AppPreferences.remove(AiAnalysisService.KEY_ENABLED);
        AppPreferences.remove(AiAnalysisService.KEY_ENDPOINT);
        AppPreferences.remove(AiAnalysisService.KEY_MODEL);
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("多轮历史 + 预授权上下文原样传给模型")
    void passesHistoryAndPrebuiltContextVerbatim() {
        ToolRegistry registry = new ToolRegistry();
        AtomicReference<List<AiChatStore.Message>> historyRef = new AtomicReference<>();
        AtomicReference<String> contextRef = new AtomicReference<>();
        OpenAiCompatibleRuntime runtime = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry), (history, context) -> {
                    historyRef.set(new ArrayList<>(history));
                    contextRef.set(context);
                    return "模型回复";
                });
        List<AgentEvent> events = new ArrayList<>();
        AgentRequest request = AgentRequest.of(null, "继续分析").withSessionId("run-1")
                .withConversationId("conv-1")
                .withHistory(List.of(new AgentRequest.Turn("user", "第一问"),
                        new AgentRequest.Turn("assistant", "第一答")))
                .withPrebuiltContext("用户已授权的精确上下文");
        runtime.start(request, events::add);

        assertEquals(2, historyRef.get().size());
        assertEquals("user", historyRef.get().get(0).role());
        assertEquals("第一问", historyRef.get().get(0).content());
        assertEquals("assistant", historyRef.get().get(1).role());
        assertEquals("用户已授权的精确上下文", contextRef.get(),
                "预授权上下文必须原样发送，运行时不得重建");
        assertEquals(AgentEvent.Type.START, events.get(0).type());
        assertEquals(AgentEvent.Type.DONE, events.get(events.size() - 1).type());
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DELTA));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.ERROR));
    }

    @Test
    @DisplayName("无预授权时由 ContextBuilder 构建，历史仍单独传入")
    void buildsContextWhenNoPrebuilt() {
        ToolRegistry registry = new ToolRegistry();
        AtomicReference<String> contextRef = new AtomicReference<>();
        AtomicReference<List<AiChatStore.Message>> historyRef = new AtomicReference<>();
        OpenAiCompatibleRuntime runtime = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry), (history, context) -> {
                    contextRef.set(context);
                    historyRef.set(new ArrayList<>(history));
                    return "ok";
                });
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "今天练什么").withSessionId("run-2")
                .withHistory(List.of(new AgentRequest.Turn("user", "旧问题"))), events::add);
        assertTrue(contextRef.get().contains("今天练什么"));
        assertEquals(1, historyRef.get().size());
        assertTrue(events.get(events.size() - 1).terminal());
    }
}