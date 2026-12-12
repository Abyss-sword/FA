package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.AppPreferences;

/** M5-0：运行时选择显式化；Pi 未确认生产闸门时不会因 sidecar 存在而自动启用。 */
class AgentRuntimeSelectorTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        AppPreferences.remove(AgentRuntimeSelector.PREF_RUNTIME_MODE);
    }

    @AfterEach
    void tearDown() {
        AppPreferences.remove(AgentRuntimeSelector.PREF_RUNTIME_MODE);
        AppPreferences.remove(AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID);
        AppPreferences.remove(service.AiAnalysisService.KEY_ENABLED);
        AppPreferences.remove(service.AiAnalysisService.KEY_ENDPOINT);
        AppPreferences.remove(service.AiAnalysisService.KEY_MODEL);
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("默认 AUTO 未配置在线模型时使用离线；OFFLINE 强制离线")
    void defaultsToOffline() {
        ToolRegistry registry = new ToolRegistry();
        AgentRuntimeSelector.Selection auto = AgentRuntimeSelector.select(registry, tempDir);
        assertEquals("LEGACY_OFFLINE", auto.runtime().name());
        AppPreferences.setString(AgentRuntimeSelector.PREF_RUNTIME_MODE, "OFFLINE");
        AgentRuntimeSelector.Selection offline = AgentRuntimeSelector.select(registry, tempDir);
        assertEquals("LEGACY_OFFLINE", offline.runtime().name());
    }

    @Test
    @DisplayName("AUTO 默认不允许付费：即使配置在线模型也回落离线")
    void autoPaidIsOptIn() {
        util.AppPreferences.setBoolean(service.AiAnalysisService.KEY_ENABLED, true);
        util.AppPreferences.setString(service.AiAnalysisService.KEY_ENDPOINT,
                "http://127.0.0.1:1/v1/chat/completions");
        util.AppPreferences.setString(service.AiAnalysisService.KEY_MODEL, "test-model");
        util.AppPreferences.remove(AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID);
        String message = "比上周多练了几次，饮食完整几天，卧推重量怎么调";
        AgentRuntimeSelector.Selection off = AgentRuntimeSelector.selectForMessage(
                new ToolRegistry(), tempDir.resolve("data"), message);
        assertEquals("LEGACY_OFFLINE", off.runtime().name());
        assertTrue(off.reason().contains("付费") || off.reason().contains("AUTO"));

        util.AppPreferences.setBoolean(AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID, true);
        AgentRuntimeSelector.Selection on = AgentRuntimeSelector.selectForMessage(
                new ToolRegistry(), tempDir.resolve("data"), message);
        assertEquals("OPENAI_COMPATIBLE", on.runtime().name());
    }

    @Test
    @DisplayName("请求 PI 但未显式生产确认时回退离线并说明原因")
    void piRequiresProductionAcknowledgement() {
        AppPreferences.setString(AgentRuntimeSelector.PREF_RUNTIME_MODE, "PI");
        AgentRuntimeSelector.Selection selection = AgentRuntimeSelector.select(new ToolRegistry(), tempDir);
        assertEquals("LEGACY_OFFLINE", selection.runtime().name());
        assertTrue(selection.reason().contains("生产闸门") || selection.reason().contains("确认"));
    }

    @Test
    @DisplayName("AUTO 入口不会自动路由到 Pi：闸门未过时显式拒绝")
    void autoEntryNeverSelectsPi() {
        // 默认 AUTO 且无 PI_SIDECAR_PRODUCTION_ACK，即使配置在线模型也不得选 Pi。
        // 本机环境变量不可在测试中修改，因此断言 select() 路径永远返回在线/离线。
        AgentRuntimeSelector.Selection selection =
                AgentRuntimeSelector.select(new ToolRegistry(), tempDir);
        assertTrue(selection.runtime().name().equals("LEGACY_OFFLINE")
                        || selection.runtime().name().equals("OPENAI_COMPATIBLE"),
                "AUTO/ONLINE 入口不得自动选择 Pi：" + selection.runtime().name());
    }
}
