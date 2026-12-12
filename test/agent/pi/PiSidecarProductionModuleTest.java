package agent.pi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.AgentEvent;
import agent.AgentRequest;
import agent.ContextBuilder;
import agent.ToolRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import util.StoragePaths;

/** 真实 agent-sidecar 模块（pi-agent-core/pi-ai mock provider）+ Java PI_SIDECAR 运行时的跨进程验收。 */
class PiSidecarProductionModuleTest {

    private Path root;
    private PiSidecarRuntime runtime;

    @BeforeEach
    void setUp() throws Exception {
        root = Path.of("target", "pi-prod-test-" + java.util.UUID.randomUUID());
        Files.createDirectories(root.resolve("data"));
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (runtime != null) {
            runtime.close();
        }
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (java.io.IOException ignored) {
                }
            });
        }
    }

    private static Path findNode() {
        String configured = System.getenv("PI_SIDECAR_NODE");
        List<String> candidates = new ArrayList<>();
        if (configured != null && !configured.isBlank()) {
            candidates.add(configured);
        }
        candidates.add("C:\\Program Files\\nodejs\\node.exe");
        candidates.add("C:\\Program Files (x86)\\nodejs\\node.exe");
        for (String candidate : candidates) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        return null;
    }

    @Test
    @DisplayName("真实 agent-sidecar：握手能力 + mock provider 文本增量 + DONE（无网络/无真实模型）")
    void realSidecarHandshakeAndRun() throws Exception {
        Path node = findNode();
        assumeTrue(node != null, "本机无 Node.js，跳过真实 sidecar 模块测试");
        Path script = Path.of("agent-sidecar", "dist", "main.js").toAbsolutePath();
        assumeTrue(Files.isRegularFile(script), "agent-sidecar/dist 未构建，跳过（npm run build）");
        assumeTrue(Files.isDirectory(script.getParent().getParent().resolve("node_modules")),
                "agent-sidecar/node_modules 未安装，跳过（cd agent-sidecar && npm ci）");
        Path supervisor = Path.of("agent-sidecar", "production", "fa-pi-supervisor.exe")
                .toAbsolutePath();
        PiConfig config = new PiConfig(true, List.of(node.toString(), script.toString()),
                root.resolve("work"), root.resolve("agent-home"), 45_000L, 10_000L,
                Map.of("PI_SIDECAR_TOOL_EXEC", "proxy", "PI_SIDECAR_MODEL_MODE", "mock"),
                Files.isRegularFile(supervisor) ? supervisor : null);
        ToolRegistry registry = new ToolRegistry();
        runtime = new PiSidecarRuntime(config, registry, new ContextBuilder(registry));
        assertTrue(runtime.available());
        List<AgentEvent> events = new ArrayList<>();
        AgentRequest request = AgentRequest.of(null, "合成问题").withSessionId("prod-run-1")
                .withConversationId("prod-conv-1").withPrebuiltContext("合成测试上下文");
        runtime.start(request, events::add);
        String text = events.stream().filter(e -> e.type() == AgentEvent.Type.DELTA)
                .map(AgentEvent::text).reduce("", String::concat);
        assertFalse(text.isBlank(), "mock provider 应产生文本增量：" + events);
        assertEquals(AgentEvent.Type.DONE, events.get(events.size() - 1).type(),
                "真实 sidecar 应完成：" + events);
        ProviderCapabilities caps = runtime.capabilities();
        assertTrue(caps.streaming());
        assertTrue(caps.tools().contains("today_summary"));
        assertTrue(caps.tools().contains("propose_schedule_weight_adjustment"));
        assertFalse(caps.realModelEnabled(), "默认 mock provider 不应启用真实模型");
        assertEquals("mock", caps.modelMode());
        assertTrue(runtime.pid() > 0);
    }
}