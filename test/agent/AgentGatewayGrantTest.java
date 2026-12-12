package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M5-0：网关在工具调用与图片附件入口强制执行运行级授权。 */
class AgentGatewayGrantTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
    }

    @AfterEach
    void tearDown() throws Exception {
        AgentTestSupport.cleanup();
        Thread.sleep(300);
    }

    private static final class HoldingRuntime implements AgentRuntime {
        @Override public boolean available() { return true; }
        @Override public String name() { return "HOLD"; }
        @Override public void start(AgentRequest request, java.util.function.Consumer<AgentEvent> sink) { }
        @Override public void cancel(String sessionId) { }
    }

    @Test
    @DisplayName("未授权工具经网关返回 TOOL_NOT_GRANTED，授权工具放行")
    void deniesToolOutsideGrant() throws Exception {
        AgentGateway gateway = new AgentGateway(new HoldingRuntime(), new ToolRegistry());
        AgentDataGrant grant = AgentDataGrant.explicit(Set.of(AgentPolicy.TOOL_TODAY_SUMMARY),
                LocalDate.now().minusDays(7), LocalDate.now(), 10, false, false);
        String session = gateway.submit(AgentRequest.of(null, "test").withDataGrant(grant));
        ToolResult denied = gateway.invoke(session, AgentPolicy.TOOL_WEEKLY_REVIEW, "{}");
        assertEquals("TOOL_NOT_GRANTED", denied.errorCode());
        try {
            ToolResult allowed = gateway.invoke(session, AgentPolicy.TOOL_TODAY_SUMMARY, "{}");
            assertEquals(false, allowed.errorCode() != null
                    && allowed.errorCode().equals("TOOL_NOT_GRANTED"));
        } finally {
            gateway.cancel(session);
            gateway.close();
        }
    }

    @Test
    @DisplayName("图片附件未授权时网关拒绝提交")
    void rejectsUnauthorizedAttachment() throws Exception {
        Path image = tempDir.resolve("meal.png");
        Files.write(image, new byte[] {1, 2, 3});
        AgentGateway gateway = AgentGateway.offline();
        AgentRequest request = AgentRequest.of(null, "估算").withImage(image);
        assertThrows(IllegalArgumentException.class, () -> gateway.submit(request));
        gateway.close();
    }
}
