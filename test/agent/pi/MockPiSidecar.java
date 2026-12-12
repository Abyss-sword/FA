package agent.pi;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 测试用 Pi 侧车（独立 JVM 进程）：实现 JSONL v1 握手与确定性 event/tool 循环。
 *
 * <p>只用于合成数据自动化，不联网、不读用户数据。模式由 userText 中的 MODE:* 决定：
 * TEXT/TOOL/SHELL/SLOW/ERROR/EXIT/MALFORMED。</p>
 */
public final class MockPiSidecar {

    private static final Object WRITE_LOCK = new Object();
    private static PrintWriter out;
    private static volatile boolean ready;
    private static volatile boolean cancelled;
    private static volatile String activeRunId;
    private static volatile String pendingCallId;
    private static volatile String mode = "TEXT";

    public static void main(String[] args) throws Exception {
        out = new PrintWriter(new java.io.OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        Thread heartbeat = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(500);
                    if (ready) {
                        Map<String, Object> message = new LinkedHashMap<>();
                        message.put("v", 1);
                        message.put("type", "heartbeat");
                        message.put("ts", System.currentTimeMillis());
                        send(message);
                    }
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "mock-pi-heartbeat");
        heartbeat.setDaemon(true);
        heartbeat.start();
        String line;
        while ((line = in.readLine()) != null) {
            Map<String, Object> message;
            try {
                message = PiProtocol.parse(line);
            } catch (RuntimeException failure) {
                continue;
            }
            String type = String.valueOf(message.get("type"));
            switch (type) {
                case "hello" -> {
                    ready = true;
                    send(readyMessage());
                }
                case "run.start" -> handleRunStart(message);
                case "tool.result" -> handleToolResult(message);
                case "run.cancel" -> {
                    cancelled = true;
                    Map<String, Object> event = event(activeRunId, "run.cancelled");
                    event.put("reason", "CLIENT_CANCELLED");
                    send(event);
                }
                case "shutdown" -> System.exit(0);
                default -> { }
            }
        }
    }

    private static Map<String, Object> readyMessage() {
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("streaming", true);
        capabilities.put("tools", java.util.List.of("echo", "shell", "query_training_history"));
        capabilities.put("cancel", true);
        capabilities.put("heartbeat", true);
        capabilities.put("usage", true);
        capabilities.put("proposals", false);
        capabilities.put("vision", false);
        capabilities.put("sessionPersistence", "in-memory");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("mode", "mock");
        model.put("modelId", "mock-1");
        model.put("realModelEnabled", false);
        capabilities.put("model", model);
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxToolCalls", 32);
        limits.put("maxTurns", 24);
        Map<String, Object> isolation = new LinkedHashMap<>();
        isolation.put("loadsUserPiConfig", false);
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("name", "mock-pi");
        runtime.put("version", "test");
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("v", 1);
        message.put("type", "ready");
        message.put("protocolVersion", 1);
        message.put("capabilities", capabilities);
        message.put("limits", limits);
        message.put("isolation", isolation);
        message.put("runtime", runtime);
        return message;
    }

    private static void handleRunStart(Map<String, Object> message) {
        String runId = String.valueOf(message.get("runId"));
        String userText = String.valueOf(message.getOrDefault("userText", ""));
        activeRunId = runId;
        cancelled = false;
        mode = extractMode(userText);
        Map<String, Object> started = event(runId, "run.started");
        started.put("modelMode", "mock");
        send(started);
        switch (mode) {
            case "TOOL" -> sendToolCall(runId, "echo", "{\"text\":\"hi\"}");
            case "SHELL" -> sendToolCall(runId, "shell", "{\"command\":\"rm\"}");
            case "SLOW" -> new Thread(() -> {
                for (int i = 0; i < 100 && !cancelled; i++) {
                    Map<String, Object> delta = event(runId, "text.delta");
                    delta.put("text", "tick");
                    send(delta);
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
            }, "mock-pi-slow").start();
            case "ERROR" -> {
                Map<String, Object> error = event(runId, "run.error");
                error.put("code", "MOCK_ERROR");
                error.put("message", "合成错误");
                send(error);
            }
            case "EXIT" -> new Thread(() -> {
                try {
                    Thread.sleep(150);
                } catch (InterruptedException ignored) {
                }
                System.exit(3);
            }, "mock-pi-exit").start();
            case "MALFORMED" -> {
                synchronized (WRITE_LOCK) {
                    out.println("this-is-not-json");
                    out.flush();
                }
            }
            default -> {
                Map<String, Object> first = event(runId, "text.delta");
                first.put("text", "你好");
                send(first);
                Map<String, Object> second = event(runId, "text.delta");
                second.put("text", "，世界");
                send(second);
                sendCompleted(runId);
            }
        }
    }

    private static void sendToolCall(String runId, String toolName, String argsJson) {
        pendingCallId = "call-" + System.nanoTime();
        Map<String, Object> call = event(runId, "tool.call");
        call.put("callId", pendingCallId);
        call.put("name", toolName);
        try {
            call.put("args", util.SimpleJson.parse(argsJson));
        } catch (RuntimeException ignored) {
            call.put("args", new LinkedHashMap<>());
        }
        send(call);
    }

    private static void handleToolResult(Map<String, Object> message) {
        if (activeRunId == null || pendingCallId == null) {
            return;
        }
        boolean ok = Boolean.TRUE.equals(message.get("ok"));
        Map<String, Object> delta = event(activeRunId, "text.delta");
        delta.put("text", "tool:" + (ok ? "ok" : "denied"));
        send(delta);
        sendCompleted(activeRunId);
        pendingCallId = null;
    }

    private static void sendCompleted(String runId) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("inputTokens", 1);
        usage.put("outputTokens", 1);
        Map<String, Object> completed = event(runId, "run.completed");
        completed.put("status", "success");
        completed.put("usage", usage);
        send(completed);
    }

    private static String extractMode(String userText) {
        for (String candidate : java.util.List.of("TOOL", "SHELL", "SLOW", "ERROR",
                "EXIT", "MALFORMED", "TEXT")) {
            if (userText.contains("MODE:" + candidate)) {
                return candidate;
            }
        }
        return "TEXT";
    }

    private static Map<String, Object> event(String runId, String type) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("v", 1);
        message.put("type", type);
        message.put("runId", runId);
        return message;
    }

    private static void send(Map<String, Object> message) {
        synchronized (WRITE_LOCK) {
            out.println(PiProtocol.encode(message));
            out.flush();
        }
    }
}