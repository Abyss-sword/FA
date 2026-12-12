package agent.pi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** PiConfig 环境变量白名单透传测试：确保生产路径可启用 real 模型与 AppContainer。 */
class PiConfigEnvironmentTest {

    private static Map<String, String> enabledEnv() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PI_SIDECAR_ENABLED", "1");
        env.put("PI_SIDECAR_NODE", "node");
        env.put("PI_SIDECAR_SCRIPT", "agent-sidecar/dist/main.js");
        return env;
    }

    @Test
    @DisplayName("生产环境路径透传 real 模型三要素与 AppContainer profile")
    void fromEnvironmentPassesRealModelAndAppContainerVariables() {
        Map<String, String> env = enabledEnv();
        env.put("PI_SIDECAR_MODEL_MODE", "real");
        env.put("PI_SIDECAR_OPENAI_BASE_URL", "http://127.0.0.1:1234/v1");
        env.put("PI_SIDECAR_OPENAI_MODEL", "test-model");
        env.put("PI_SIDECAR_OPENAI_API_KEY", "test-key");
        env.put("PI_SIDECAR_APPCONTAINER_PROFILE", "FitnessAnalyzer.PiAgent");

        PiConfig config = PiConfig.fromEnvironment(Path.of("data"), env);

        assertTrue(config.enabled());
        assertEquals("real", config.extraEnv().get("PI_SIDECAR_MODEL_MODE"));
        assertEquals("http://127.0.0.1:1234/v1",
                config.extraEnv().get("PI_SIDECAR_OPENAI_BASE_URL"));
        assertEquals("test-model", config.extraEnv().get("PI_SIDECAR_OPENAI_MODEL"));
        assertEquals("test-key", config.extraEnv().get("PI_SIDECAR_OPENAI_API_KEY"));
        assertEquals("FitnessAnalyzer.PiAgent", config.appContainerProfile());
        assertTrue(config.usesAppContainer(), "配置 supervisor 且 profile 非空时应启用 AppContainer");
    }

    @Test
    @DisplayName("非白名单环境变量不得进入侧车进程环境")
    void nonWhitelistedVariablesAreNotForwarded() {
        Map<String, String> env = enabledEnv();
        env.put("PI_SIDECAR_FAULT_UNSAFE_ARGS", "1");
        env.put("PI_SIDECAR_TOOL_EXEC", "local");
        env.put("PATH", "C:\\should-not-leak");

        PiConfig config = PiConfig.fromEnvironment(Path.of("data"), env);
        Map<String, String> processEnv = config.processEnvironment();

        assertFalse(processEnv.containsKey("PI_SIDECAR_FAULT_UNSAFE_ARGS"));
        assertFalse(processEnv.containsKey("PI_SIDECAR_TOOL_EXEC"));
        assertFalse(processEnv.containsKey("PATH"));
        assertEquals("proxy", processEnv.getOrDefault("PI_SIDECAR_TOOL_EXEC", "proxy"));
    }

    @Test
    @DisplayName("未设置 PI_SIDECAR_ENABLED 时保持默认关闭")
    void disabledByDefault() {
        assertFalse(PiConfig.fromEnvironment(Path.of("data"), Map.of()).enabled());
    }
}
