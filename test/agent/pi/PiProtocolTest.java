package agent.pi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PiProtocolTest {

    @Test
    @DisplayName("hello/run.start/tool.result 编解码往返且限制生效")
    void roundTripAndLimits() {
        String hello = PiProtocol.encode(PiProtocol.hello("h-1"));
        Map<String, Object> parsed = PiProtocol.parse(hello);
        assertEquals("hello", parsed.get("type"));
        assertEquals(1, ((Number) parsed.get("v")).intValue());
        assertEquals("h-1", parsed.get("id"));

        Map<String, Object> run = PiProtocol.runStart("r-1", "run-1", "问", 8, 6,
                120_000L, 5_000L, "conv-1");
        Map<String, Object> parsedRun = PiProtocol.parse(PiProtocol.encode(run));
        assertEquals("run.start", parsedRun.get("type"));
        assertEquals("run-1", parsedRun.get("runId"));
        assertEquals("conv-1", parsedRun.get("sessionId"));

        Map<String, Object> result = PiProtocol.toolResult("run-1", "call-1", false,
                Map.of(), "DENIED", "不允许");
        Map<String, Object> parsedResult = PiProtocol.parse(PiProtocol.encode(result));
        assertEquals(false, parsedResult.get("ok"));
        assertEquals("DENIED", parsedResult.get("errorCode"));
    }

    @Test
    @DisplayName("非法版本/非对象/超长消息被拒绝")
    void rejectsInvalid() {
        assertThrows(IllegalArgumentException.class, () -> PiProtocol.parse("[]"));
        assertThrows(IllegalArgumentException.class,
                () -> PiProtocol.parse("{\"v\":2,\"type\":\"hello\"}"));
        assertThrows(IllegalArgumentException.class, () -> PiProtocol.parse("..."));
        String huge = "{\"v\":1,\"type\":\"x\",\"data\":\"" + "a".repeat(300_000) + "\"}";
        assertThrows(IllegalArgumentException.class, () -> PiProtocol.parse(huge));
    }

    @Test
    @DisplayName("UTF-8 截断不切坏多字节字符")
    void truncateUtf8() {
        String text = PiProtocol.truncateUtf8("健身".repeat(10), 8);
        assertTrue(text.endsWith("…"));
        assertTrue(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 11);
    }
}