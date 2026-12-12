package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.AiChatStore;

class AgentPreviewPolicyTest {

    @Test
    @DisplayName("未开启预览：不构建、不授权")
    void disabledPreviewDoesNotBuild() {
        AgentPreviewPolicy.Decision decision = AgentPreviewPolicy.authorize(false,
                () -> { throw new AssertionError("不应构建"); }, built -> true);
        assertTrue(!decision.authorized());
        assertTrue(!decision.failed());
    }

    @Test
    @DisplayName("构建异常 fail-closed，不得返回可直接发送")
    void builderFailureFailsClosed() {
        AgentPreviewPolicy.Decision decision = AgentPreviewPolicy.authorize(true,
                () -> { throw new IllegalStateException("db down"); }, built -> true);
        assertNull(decision.text());
        assertTrue(decision.failed());
    }

    @Test
    @DisplayName("用户取消 / 确认异常 fail-closed")
    void cancelAndConfirmFailureFailClosed() {
        ContextBuilder.BuiltContext built = new ContextBuilder.BuiltContext("ctx", List.of(),
                List.of(), false);
        AgentPreviewPolicy.Decision cancelled = AgentPreviewPolicy.authorize(true, () -> built,
                value -> false);
        assertNull(cancelled.text());
        assertTrue(!cancelled.failed());
        AgentPreviewPolicy.Decision error = AgentPreviewPolicy.authorize(true, () -> built,
                value -> { throw new IllegalStateException("dialog"); });
        assertNull(error.text());
        assertTrue(error.failed());
    }

    @Test
    @DisplayName("用户确认：返回与预览完全相同的文本")
    void authorizedReturnsExactPreviewText() {
        ContextBuilder.BuiltContext built = new ContextBuilder.BuiltContext("exact ctx", List.of(),
                List.of(), false);
        AgentPreviewPolicy.Decision decision = AgentPreviewPolicy.authorize(true, () -> built,
                value -> true);
        assertTrue(decision.authorized());
        assertEquals("exact ctx", decision.text());
    }
}