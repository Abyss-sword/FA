package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AgentRequestHistoryTest {

    @Test
    @DisplayName("历史/预授权上下文/conversationId 规范化且防御性复制")
    void normalizesHistoryAndPrebuiltContext() {
        AgentRequest request = AgentRequest.of(null, "  继续  " )
                .withConversationId("conv-1")
                .withHistory(List.of(new AgentRequest.Turn("USER", "旧问题"),
                        new AgentRequest.Turn("assistant", "旧回答")))
                .withPrebuiltContext("已授权上下文");
        assertEquals("继续", request.userMessage());
        assertEquals("conv-1", request.conversationId());
        assertEquals(2, request.history().size());
        assertEquals("user", request.history().get(0).role());
        assertEquals("已授权上下文", request.prebuiltContext());
        assertTrue(request.hasHistory());
        assertThrows(IllegalArgumentException.class,
                () -> new AgentRequest.Turn("tool", "x"));
    }

    @Test
    @DisplayName("空白预授权上下文视为未授权；历史空值安全")
    void blankPrebuiltIsNull() {
        AgentRequest request = AgentRequest.of(null, "问题").withPrebuiltContext("   ");
        assertNull(request.prebuiltContext());
        assertEquals(List.of(), request.history());
        assertFalse(request.hasHistory());
    }

    @Test
    @DisplayName("历史预览文本按条数裁剪；超字符预算时显式标注截断")
    void renderHistoryTrims() {
        List<AgentRequest.Turn> turns = List.of(
                new AgentRequest.Turn("user", "一".repeat(300)),
                new AgentRequest.Turn("assistant", "答".repeat(300)),
                new AgentRequest.Turn("user", "最新问题"));
        String byTurns = ContextBuilder.renderHistory(turns, 2, 10_000);
        assertTrue(byTurns.contains("最新问题"), byTurns);
        assertFalse(byTurns.contains("一".repeat(300)), "超出条数的旧消息应被裁剪");
        String truncated = ContextBuilder.renderHistory(
                List.of(new AgentRequest.Turn("assistant", "答".repeat(400))), 2, 120);
        assertTrue(truncated.contains("历史已截断"), truncated);
        assertTrue(truncated.length() <= 240, truncated);
    }
}