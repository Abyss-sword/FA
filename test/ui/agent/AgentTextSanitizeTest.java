package ui.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 3.2.3：AI 最终回答不暴露内部协议标记；技术信息留给执行详情。 */
class AgentTextSanitizeTest {

    @Test
    @DisplayName("清理 ALG-05/INSUFFICIENT/hash/proposalId 等内部字段")
    void removesInternalMarkers() {
        String raw = "数据充分度：INSUFFICIENT；算法版本：ALG-05。\n"
                + "proposalId=abc123 hash=0123456789abcdef0123456789abcdef "
                + "runId=run-9f8e7d toolCallId=call-1";
        String clean = AgentChatPanel.sanitizeForDisplay(raw);
        assertFalse(clean.contains("ALG-05"), clean);
        assertFalse(clean.contains("INSUFFICIENT"), clean);
        assertFalse(clean.contains("proposalId"), clean);
        assertFalse(clean.contains("runId"), clean);
        assertFalse(clean.contains("toolCallId"), clean);
        assertFalse(clean.contains("0123456789abcdef"), clean);
        assertTrue(clean.contains("数据充分度"), clean);
    }

    @Test
    @DisplayName("普通建议文本不被误删")
    void keepsHumanAdvice() {
        String clean = AgentChatPanel.sanitizeForDisplay("本周保持 3 次训练，注意 RPE 8.0 的技术动作质量。");
        assertTrue(clean.contains("3 次训练"));
        assertTrue(clean.contains("RPE 8.0"));
    }
}
