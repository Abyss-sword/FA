package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.AiAnalysisService;
import util.AppPreferences;
import util.SimpleJson;

/** 在线运行时：未配置时明确不可用并返回 ERROR，不联网、不阻塞本地功能。 */
class OpenAiCompatibleRuntimeTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        AppPreferences.remove(AiAnalysisService.KEY_ENABLED);
        AppPreferences.remove(AiAnalysisService.KEY_ENDPOINT);
        AppPreferences.remove(AiAnalysisService.KEY_MODEL);
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("未配置 AI 接口：available=false，START→ERROR(AI_NOT_CONFIGURED) 且无 DELTA/DONE")
    void unconfiguredRuntimeFailsCleanly() {
        ToolRegistry registry = new ToolRegistry();
        OpenAiCompatibleRuntime runtime = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry));
        assertFalse(AiAnalysisService.isConfigured());
        assertFalse(runtime.available());

        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "今天练什么").withSessionId("s-online"),
                events::add);

        assertEquals(AgentEvent.Type.START, events.get(0).type());
        AgentEvent last = events.get(events.size() - 1);
        assertEquals(AgentEvent.Type.ERROR, last.type());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(last.payloadJson()));
        assertEquals("AI_NOT_CONFIGURED", SimpleJson.string(payload, "code"));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DELTA));
        assertFalse(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.DONE));
    }

    @Test
    @DisplayName("取消在线运行：不产生迟到事件（阻塞调用返回后也不再发 DELTA/DONE）")
    void cancelledRuntimeEmitsNothingLater() {
        ToolRegistry registry = new ToolRegistry();
        OpenAiCompatibleRuntime runtime = new OpenAiCompatibleRuntime(registry,
                new ContextBuilder(registry));
        runtime.cancel("s-cancel");
        List<AgentEvent> events = new ArrayList<>();
        runtime.start(AgentRequest.of(null, "取消").withSessionId("s-cancel"), events::add);
        assertTrue(events.isEmpty(), "提前取消后不应发出事件");
    }
}
