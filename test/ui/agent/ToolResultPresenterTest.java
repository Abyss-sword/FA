package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import agent.ToolResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ToolResultPresenterTest {

    @Test
    @DisplayName("解析工具信封：指标/证据/充分度/肌群剂量，不伪造缺失")
    void parsesMuscleVolumeEnvelope() {
        String data = "{\"sessionCount\":2,\"groups\":[{\"muscle\":\"CHEST\","
                + "\"workingSets\":6,\"volumeKg\":3000},{\"muscle\":\"LEGS\","
                + "\"workingSets\":4,\"volumeKg\":5000}]}";
        String payload = "{\"ok\":true,\"tool\":\"muscle_volume\",\"asOf\":\"2026-11-30\","
                + "\"algorithmVersion\":\"FA-ALG-1\",\"dataCompleteness\":\"PARTIAL\","
                + "\"evidenceRefs\":[\"session:a\",\"session:b\"],\"truncated\":false,\"data\":"
                + data + "}";
        ToolResult result = ToolResult.ok("muscle_volume", payload);
        ToolResultPresenter.Summary summary = ToolResultPresenter.parse("muscle_volume",
                result.toJson());
        assertTrue(summary.ok());
        assertEquals("PARTIAL", summary.completeness());
        assertEquals("FA-ALG-1", summary.algorithmVersion());
        assertEquals(2, summary.evidenceCount());
        assertEquals(6.0, summary.muscleSets().get("CHEST"), 1e-9);
        assertEquals(4.0, summary.muscleSets().get("LEGS"), 1e-9);
        assertTrue(summary.metrics().stream().anyMatch(metric ->
                "sessionCount".equals(metric.key()) && metric.value() == 2.0));
    }

    @Test
    @DisplayName("损坏负载：返回不可用摘要，不抛异常、不伪造指标")
    void malformedPayloadIsSafe() {
        ToolResultPresenter.Summary summary = ToolResultPresenter.parse("x", "{broken");
        assertFalse(summary.ok());
        assertTrue(summary.metrics().isEmpty());
        assertTrue(summary.muscleSets().isEmpty());
        assertEquals(0, summary.evidenceCount());
    }
}