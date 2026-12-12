package agent.pi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import agent.AgentEvent;
import agent.AgentRequest;
import agent.ContextBuilder;
import agent.ToolRegistry;
import agent.ToolResult;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import util.StoragePaths;

/** Pi 生产运行时（默认关闭）与 mock 侧车跨进程协议自动化：合成数据、无网络、无真实模型。 */
class PiSidecarRuntimeTest {

    private Path tempDir;
    private PiSidecarRuntime runtime;

    @BeforeEach
    void setUp() throws Exception {
        tempDir = Path.of("target", "pi-tests-" + java.util.UUID.randomUUID());
        java.nio.file.Files.createDirectories(tempDir.resolve("data"));
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        runtime = newRuntime();
    }

    @AfterEach
    void tearDown() {
        if (runtime != null) {
            runtime.close();
        }
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        if (tempDir != null) {
            try (var paths = java.nio.file.Files.walk(tempDir)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        java.nio.file.Files.deleteIfExists(path);
                    } catch (java.io.IOException ignored) {
                    }
                });
            } catch (java.io.IOException ignored) {
            }
        }
    }

    private PiSidecarRuntime newRuntime() {
        String java = ProcessHandle.current().info().command().orElseGet(() ->
                Path.of(System.getProperty("java.home"), "bin", "java").toString());
        String classpath = System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path"));
        PiConfig config = new PiConfig(true,
                List.of(java, "-cp", classpath, "agent.pi.MockPiSidecar"),
                tempDir.resolve("work"), tempDir.resolve("agent-home"), 20_000L, 5_000L,
                Map.of());
        ToolRegistry tools = new ToolRegistry();
        return new PiSidecarRuntime(config, tools, new ContextBuilder(tools));
    }

    private AgentRequest request(String runId, String mode, long timeoutMs) {
        return AgentRequest.of(null, "合成问题").withSessionId(runId)
                .withConversationId("conv-" + runId).withPrebuiltContext("MODE:" + mode)
                .withBudget(8, timeoutMs, 4_000);
    }

    private static List<AgentEvent> collect(PiSidecarRuntime runtime, AgentRequest request) {
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
        runtime.start(request, events::add);
        return events;
    }

    private static String texts(List<AgentEvent> events) {
        StringBuilder text = new StringBuilder();
        for (AgentEvent event : events) {
            if (event.type() == AgentEvent.Type.DELTA) {
                text.append(event.text());
            }
        }
        return text.toString();
    }

    @Test
    @DisplayName("默认关闭：available=false，START→ERROR 且不启动进程")
    void disabledByDefault() {
        PiSidecarRuntime disabled = new PiSidecarRuntime();
        assertFalse(disabled.available());
        List<AgentEvent> events = collect(disabled, request("r-off", "TEXT", 2_000));
        assertEquals(AgentEvent.Type.START, events.get(0).type());
        assertEquals(AgentEvent.Type.ERROR, events.get(events.size() - 1).type());
        assertEquals("PI_NOT_AVAILABLE",
                util.SimpleJson.string(util.SimpleJson.asObject(
                        util.SimpleJson.parse(events.get(events.size() - 1).payloadJson())), "code"));
    }

    @Test
    @DisplayName("握手能力 + 增量文本 + DONE")
    void streamsTextAndCompletes() {
        List<AgentEvent> events = collect(runtime, request("r-text", "TEXT", 5_000));
        assertEquals("你好，世界", texts(events), "事件：" + events);
        assertEquals(AgentEvent.Type.DONE, events.get(events.size() - 1).type());
        ProviderCapabilities caps = runtime.capabilities();
        assertTrue(caps.streaming());
        assertTrue(caps.tools().contains("echo"));
        assertEquals("mock", caps.modelMode());
        assertTrue(runtime.pid() > 0);
    }

    @Test
    @DisplayName("工具循环经 Java ToolExecutor；shell 工具被拒绝但协议继续")
    void toolLoopAndDeniedShell() {
        AtomicReference<String> args = new AtomicReference<>();
        runtime.bindToolExecutor((sessionId, toolName, argsJson) -> {
            args.set(argsJson);
            if ("shell".equals(toolName)) {
                return ToolResult.error(toolName, "POLICY_DENIED", "不允许 shell");
            }
            return ToolResult.ok(toolName, "{\"echo\":true}");
        });
        List<AgentEvent> echo = collect(runtime, request("r-tool", "TOOL", 5_000));
        assertEquals("{\"text\":\"hi\"}", args.get());
        assertTrue(echo.stream().anyMatch(event -> event.type() == AgentEvent.Type.TOOL_CALL));
        assertTrue(echo.stream().anyMatch(event -> event.type() == AgentEvent.Type.TOOL_RESULT));
        assertTrue(texts(echo).contains("tool:ok"));
        assertEquals(AgentEvent.Type.DONE, echo.get(echo.size() - 1).type());

        List<AgentEvent> shell = collect(runtime, request("r-shell", "SHELL", 5_000));
        assertTrue(texts(shell).contains("tool:denied"));
        assertEquals(AgentEvent.Type.DONE, shell.get(shell.size() - 1).type());
    }

    @Test
    @DisplayName("取消后不再产生 DELTA/DONE")
    void cancelStopsEvents() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
        var future = pool.submit(() -> runtime.start(request("r-cancel", "SLOW", 8_000), event -> {
            events.add(event);
            if (event.type() == AgentEvent.Type.START) {
                started.countDown();
            }
        }));
        assertTrue(started.await(30, TimeUnit.SECONDS), "sidecar 启动应在 30s 内产生 START");
        Thread.sleep(300);
        runtime.cancel("r-cancel");
        future.get(30, TimeUnit.SECONDS);
        pool.shutdownNow();
        assertTrue(events.stream().noneMatch(event -> event.type() == AgentEvent.Type.DONE),
                "取消后不得出现 DONE");
        assertTrue(events.stream().noneMatch(event -> event.type() == AgentEvent.Type.ERROR));
    }

    @Test
    @DisplayName("run.error 映射 ERROR；进程退出映射 ERROR 并可重启")
    void errorAndProcessExitThenRestart() {
        List<AgentEvent> error = collect(runtime, request("r-error", "ERROR", 5_000));
        assertEquals(AgentEvent.Type.ERROR, error.get(error.size() - 1).type());
        assertTrue(error.get(error.size() - 1).payloadJson().contains("MOCK_ERROR"));

        PiSidecarRuntime crashing = newRuntime();
        try {
            List<AgentEvent> exited = collect(crashing, request("r-exit", "EXIT", 5_000));
            assertEquals(AgentEvent.Type.ERROR, exited.get(exited.size() - 1).type());
            List<AgentEvent> restarted = collect(crashing, request("r-restart", "TEXT", 5_000));
            assertEquals("你好，世界", texts(restarted));
            assertEquals(AgentEvent.Type.DONE, restarted.get(restarted.size() - 1).type());
        } finally {
            crashing.close();
        }
    }

    @Test
    @DisplayName("运行超时：取消并发出 TIMEOUT ERROR，不挂起")
    void timeoutFailsRun() {
        List<AgentEvent> events = collect(runtime, request("r-timeout", "SLOW", 1_000));
        assertEquals(AgentEvent.Type.ERROR, events.get(events.size() - 1).type(), events.toString());
        assertTrue(events.get(events.size() - 1).payloadJson().contains("TIMEOUT"),
                events.get(events.size() - 1).payloadJson());
        assertTrue(events.stream().noneMatch(event -> event.type() == AgentEvent.Type.DONE));
    }

    @Test
    @DisplayName("非法 JSON 协议错误：不崩溃、不发 DONE")
    void malformedLineFailsRun() {
        List<AgentEvent> events = collect(runtime, request("r-bad", "MALFORMED", 5_000));
        assertTrue(events.stream().anyMatch(event -> event.type() == AgentEvent.Type.ERROR),
                events.toString());
        assertTrue(events.stream().noneMatch(event -> event.type() == AgentEvent.Type.DONE));
    }
}