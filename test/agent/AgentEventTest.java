package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import util.SimpleJson;

/** AgentEvent 纯数据：类型/终态/toJson 字段与转义。 */
class AgentEventTest {

    @Test
    @DisplayName("toJson 字段稳定且 payloadJson 按字符串安全转义")
    void toJsonContainsStableFields() {
        AgentEvent event = new AgentEvent("ev-1", "s-1", AgentEvent.Type.DELTA, "你好\"世界",
                null, "{\"k\":1}", "2026-11-30T00:00:00Z");
        Map<String, Object> json = SimpleJson.asObject(SimpleJson.parse(event.toJson()));
        assertEquals("ev-1", SimpleJson.string(json, "eventId"));
        assertEquals("s-1", SimpleJson.string(json, "sessionId"));
        assertEquals("DELTA", SimpleJson.string(json, "type"));
        assertEquals("你好\"世界", SimpleJson.string(json, "text"));
        assertEquals("{\"k\":1}", SimpleJson.string(json, "payloadJson"));
        assertEquals("2026-11-30T00:00:00Z", SimpleJson.string(json, "at"));
    }

    @Test
    @DisplayName("工厂方法自动生成 eventId/时间；终态判定正确")
    void factoryGeneratesIdsAndTerminalFlags() {
        AgentEvent start = AgentEvent.of("s-2", AgentEvent.Type.START, "开始");
        assertNotNull(start.eventId());
        assertFalse(start.eventId().isBlank());
        assertNotNull(start.at());
        assertFalse(start.terminal());
        assertTrue(AgentEvent.of("s-2", AgentEvent.Type.DONE, "").terminal());
        assertTrue(AgentEvent.of("s-2", AgentEvent.Type.ERROR, "").terminal());
        assertTrue(AgentEvent.of("s-2", AgentEvent.Type.CANCELLED, "").terminal());
        assertTrue(Instant.parse(start.at()) != null);
    }

    @Test
    @DisplayName("工具事件携带 toolName，普通事件为 null")
    void toolNameRoundTrips() {
        AgentEvent call = AgentEvent.of("s-3", AgentEvent.Type.TOOL_CALL, "", "today_summary",
                "{\"args\":{}}");
        assertEquals("today_summary", call.toolName());
        assertTrue(call.toJson().contains("today_summary"));
        AgentEvent delta = AgentEvent.of("s-3", AgentEvent.Type.DELTA, "文本");
        assertEquals(null, delta.toolName());
    }
}
