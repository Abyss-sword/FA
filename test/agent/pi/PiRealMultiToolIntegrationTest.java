package agent.pi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.AgentEvent;
import agent.AgentGateway;
import agent.AgentRequest;
import agent.ContextBuilder;
import agent.ToolRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import service.AiAnalysisService;
import util.AppPreferences;
import util.StoragePaths;

/**
 * M5-0：真实模型多步骤工具调用（opt-in，默认跳过）。
 *
 * <p>运行方式：设置 PI_SIDECAR_REAL_SMOKE=1，且数据目录中有真实模型配置；
 * 例如 {@code -Dfitnessanalyzer.dataDir=.runtime-tmp/pireal/data}。测试会真实调用模型与 Pi 侧车。</p>
 */
@Tag("real-model")
@EnabledIfEnvironmentVariable(named = "PI_SIDECAR_REAL_SMOKE", matches = "1")
class PiRealMultiToolIntegrationTest {

    @Test
    @DisplayName("真实模型依次调用 today_summary/weekly_review 并完成")
    void realModelCallsMultipleTools() throws Exception {
        Path data = Path.of(System.getProperty("fitnessanalyzer.dataDir", ".runtime-tmp/pireal/data"))
                .toAbsolutePath();
        assumeTrue(Files.isDirectory(data), "真实模型隔离数据目录不存在");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        String endpoint = AppPreferences.getString(AiAnalysisService.KEY_ENDPOINT, "").trim();
        String model = AppPreferences.getString(AiAnalysisService.KEY_MODEL, "").trim();
        String key = AiAnalysisService.loadApiKey();
        assumeTrue(!endpoint.isBlank() && !model.isBlank(), "未配置真实模型");

        Path prod = Path.of("agent-sidecar", "production").toAbsolutePath();
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PI_SIDECAR_MODEL_MODE", "real");
        String baseUrl = endpoint.endsWith("/chat/completions")
                ? endpoint.substring(0, endpoint.length() - "/chat/completions".length()) : endpoint;
        env.put("PI_SIDECAR_OPENAI_BASE_URL", baseUrl);
        env.put("PI_SIDECAR_OPENAI_MODEL", model);
        env.put("PI_SIDECAR_OPENAI_API_KEY", key == null ? "" : key);
        env.put("PI_SIDECAR_TOOL_EXEC", "proxy");
        PiConfig config = new PiConfig(true,
                List.of(prod.resolve("node.exe").toString(), prod.resolve("app/dist/main.js").toString()),
                data.resolve("pi-work"), data.resolve("pi-agent"), 30000L, 300000L, env,
                prod.resolve("fa-pi-supervisor.exe"));
        assumeTrue(config.isRunnable(), "Pi 生产侧车不可运行");

        ToolRegistry registry = new ToolRegistry();
        PiSidecarRuntime runtime = new PiSidecarRuntime(config, registry, new ContextBuilder(registry));
        AgentGateway gateway = new AgentGateway(runtime, registry);
        List<AgentEvent> events = java.util.Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        try {
            gateway.addListener(event -> {
                events.add(event);
                if (event.type() == AgentEvent.Type.DONE || event.type() == AgentEvent.Type.ERROR) {
                    done.countDown();
                }
            });
            gateway.submit(AgentRequest.of(null,
                    "请按顺序真实调用 today_summary 与 weekly_review 两个工具，再用一句话总结。"
                    + "最多 3 次工具调用；总结包含 PI_MULTI_OK。")
                    .withBudget(30, 300000L, 8000));
            assertTrue(done.await(300, TimeUnit.SECONDS), "真实模型调用超时");
        } finally {
            gateway.close();
            runtime.close();
        }
        List<String> calls = new ArrayList<>();
        List<String> results = new ArrayList<>();
        boolean doneSeen = false;
        boolean errorSeen = false;
        for (AgentEvent event : events) {
            if (event.type() == AgentEvent.Type.TOOL_CALL) {
                calls.add(event.toolName());
            }
            if (event.type() == AgentEvent.Type.TOOL_RESULT) {
                results.add(event.toolName() + ":" + event.payloadJson());
            }
            doneSeen |= event.type() == AgentEvent.Type.DONE;
            errorSeen |= event.type() == AgentEvent.Type.ERROR;
        }
        assertTrue(doneSeen, "真实模型应正常完成；事件=" + events);
        assertTrue(!errorSeen, "真实模型不应以 ERROR 结束；事件=" + events);
        assertTrue(calls.contains("today_summary"), "应真实调用 today_summary；实际=" + calls);
        assertTrue(calls.contains("weekly_review"), "应真实调用 weekly_review；实际=" + calls);
        assertTrue(results.stream().anyMatch(row -> row.startsWith("today_summary:")
                && row.contains("\"ok\":true")), "today_summary 应成功返回");
        assertTrue(results.stream().anyMatch(row -> row.startsWith("weekly_review:")
                && row.contains("\"ok\":true")), "weekly_review 应成功返回");
    }
}
