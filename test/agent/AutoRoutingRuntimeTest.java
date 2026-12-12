package agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.AppPreferences;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** AUTO 路由已接入应用网关，而不是只在 API 里存在。 */
class AutoRoutingRuntimeTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        AppPreferences.remove(AgentRuntimeSelector.PREF_RUNTIME_MODE);
        AppPreferences.remove(service.AiAnalysisService.KEY_ENABLED);
    }

    @AfterEach
    void tearDown() {
        AppPreferences.remove(AgentRuntimeSelector.PREF_RUNTIME_MODE);
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("createForApplication 在 AUTO 下走自动路由并完成离线请求")
    void gatewayUsesAutoRouting() throws Exception {
        AgentGateway gateway = AgentGateway.createForApplication(tempDir.resolve("data"));
        List<AgentEvent> events = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        Runnable listener = gateway.addListener(event -> {
            events.add(event);
            if (event.type() == AgentEvent.Type.DONE || event.type() == AgentEvent.Type.ERROR) {
                done.countDown();
            }
        });
        try {
            gateway.submit(AgentRequest.of(null, "今天状态怎么样",
                    AgentRequest.ContextScope.none()).withSessionId("auto-run"));
            assertTrue(done.await(30, TimeUnit.SECONDS), "运行应在 30 秒内结束");
        } finally {
            listener.run();
            gateway.close();
        }
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE));
    }
}
