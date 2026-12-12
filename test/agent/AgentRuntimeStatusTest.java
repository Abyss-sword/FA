package agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.AppPreferences;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 3.2.3：UI 必须能区分配置模式与实际运行模式，AUTO 不能误报为在线。 */
class AgentRuntimeStatusTest {

    @AfterEach
    void restore() {
        AppPreferences.remove(AgentRuntimeSelector.PREF_RUNTIME_MODE);
        AppPreferences.remove(AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID);
        AppPreferences.remove(util.StoragePaths.DATA_DIR_PROPERTY);
    }

    @Test
    @DisplayName("离线网关：配置/实际都明确为离线，online=false")
    void offlineGatewayReportsOffline() {
        AppPreferences.setString(AgentRuntimeSelector.PREF_RUNTIME_MODE, "OFFLINE");
        AgentGateway gateway = AgentGateway.offline();
        AgentGateway.RuntimeStatus status = gateway.runtimeStatus();
        assertFalse(status.online());
        assertEquals("OFFLINE", status.configuredMode());
        assertEquals("LEGACY_OFFLINE", status.actualName());
    }

    @Test
    @DisplayName("AUTO 网关返回真实底层运行时而非 AUTO 字面量，并带原因")
    void autoGatewayExposesActualRuntime(@TempDir Path temp) {
        AppPreferences.setString(AgentRuntimeSelector.PREF_RUNTIME_MODE, "AUTO");
        AppPreferences.setBoolean(AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID, false);
        ToolRegistry registry = new ToolRegistry();
        AgentGateway gateway = new AgentGateway(new AutoRoutingRuntime(registry, temp), registry);
        AgentGateway.RuntimeStatus status = gateway.runtimeStatus();
        assertEquals("AUTO", status.configuredMode());
        assertNotEquals("AUTO", status.actualName(), "UI 不能把 AUTO 当作实际运行时");
        assertFalse(status.actualName().isBlank());
        if (!status.online()) {
            assertFalse(status.reason() == null || status.reason().isBlank(),
                    "离线回退必须给出原因");
        }
    }
}
