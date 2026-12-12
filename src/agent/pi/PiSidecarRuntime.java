package agent.pi;

import agent.AgentEvent;
import agent.AgentRequest;
import agent.AgentRuntime;
import agent.AgentToolContext;
import agent.ContextBuilder;
import agent.ToolBindable;
import agent.ToolExecutor;
import agent.ToolRegistry;
import agent.ToolResult;
import agent.understanding.QueryUnderstanding;
import agent.understanding.RequiredToolPolicy;
import agent.understanding.ToolArgumentResolver;
import intelligence.JsonText;
import model.TrainingPlan;
import util.AppLog;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Pi Agent 生产运行时（默认关闭）：通过 JSONL v1 与独立 agent-sidecar 进程通信。
 *
 * <p>安全边界：</p>
 * <ul>
 *   <li>模型不直接接触工具：侧车只发出 tool.call，Java 通过 {@link ToolExecutor}（生产为
 *       AgentGateway→AgentPolicy→ToolRegistry）校验并执行，结果再回传；</li>
 *   <li>不开放 shell/任意文件/任意 HTTP/SQL；侧车内置工具在生产配置中为白名单代理；</li>
 *   <li>侧车进程独立工作目录/HOME、环境变量白名单、无 shell 启动；OS 级隔离未实现/未验证；</li>
 *   <li>默认关闭：必须显式配置命令+脚本并设置 enabled=true 才可用；不自动回退到联网模型。</li>
 * </ul>
 */
public final class PiSidecarRuntime implements AgentRuntime, ToolBindable, AutoCloseable {

    /** 运行时名称（写入审计）。 */
    public static final String RUNTIME_NAME = "PI_SIDECAR";

    private final PiConfig config;
    private final ToolRegistry tools;
    private final ContextBuilder contextBuilder;
    private final PiProcessManager processManager;
    private final Object processLock = new Object();
    private final ReentrantLock runLock = new ReentrantLock();
    private final Map<String, RunState> activeRuns = new ConcurrentHashMap<>();
    private volatile ToolExecutor executor;
    private volatile PiProtocol.Ready ready;
    private volatile boolean closed;
    /** 已被用户取消的 runId：取消后不再补发任何错误事件（避免 UI 把“取消”显示成失败）。 */
    private final java.util.Set<String> cancelledRunIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final class RunState {
        final String runId;
        final java.util.function.Consumer<AgentEvent> sink;
        final CountDownLatch terminal = new CountDownLatch(1);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final java.util.Map<String, Integer> toolCallCounts = new java.util.concurrent.ConcurrentHashMap<>();
        volatile QueryUnderstanding understanding;
        volatile java.time.LocalDate grantFrom;
        volatile java.util.List<String> requiredTools = java.util.List.of();
        final java.util.Set<String> successfulTools = java.util.concurrent.ConcurrentHashMap.newKeySet();
        volatile int maxToolCalls = 0;
        final java.util.concurrent.atomic.AtomicInteger toolCallCount = new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean cancelled;

        RunState(String runId, java.util.function.Consumer<AgentEvent> sink) {
            this.runId = runId;
            this.sink = sink;
        }

        void finish() {
            if (finished.compareAndSet(false, true)) {
                terminal.countDown();
            }
        }
    }

    /** 生产构造：默认 PiConfig.disabled()。 */
    public PiSidecarRuntime() {
        this(PiConfig.disabled(), new ToolRegistry(), new ContextBuilder(new ToolRegistry()));
    }

    /** 可配置构造（测试/受控启用）。 */
    public PiSidecarRuntime(PiConfig config, ToolRegistry tools, ContextBuilder contextBuilder) {
        this.config = config == null ? PiConfig.disabled() : config;
        this.tools = tools == null ? new ToolRegistry() : tools;
        this.contextBuilder = contextBuilder == null ? new ContextBuilder(this.tools) : contextBuilder;
        this.processManager = new PiProcessManager(this.config);
        this.processManager.setListener(new PiProcessManager.Listener() {
            @Override public void onMessage(Map<String, Object> message) {
                PiSidecarRuntime.this.onMessage(message);
            }

            @Override public void onExit(int exitCode) {
                failActiveRuns("PI_PROCESS_EXIT", "侧车进程退出（exit=" + exitCode + "）");
                ready = null;
            }

            @Override public void onFailure(String code, String detail) {
                failActiveRuns(code == null ? "PI_PROCESS_FAILED" : code, detail);
                ready = null;
            }
        });
    }

    @Override
    public void bindToolExecutor(ToolExecutor toolExecutor) {
        this.executor = toolExecutor;
    }

    @Override
    public boolean available() {
        return !closed && config.isRunnable();
    }

    @Override
    public String name() {
        return RUNTIME_NAME;
    }

    /** 最近一次握手能力；未启动返回 unsupported。 */
    public ProviderCapabilities capabilities() {
        PiProtocol.Ready current = ready;
        return current == null ? ProviderCapabilities.unsupported(PiProtocol.VERSION)
                : current.capabilities();
    }

    public long pid() {
        return processManager.pid();
    }

    @Override
    public void start(AgentRequest request, java.util.function.Consumer<AgentEvent> sink) {
        if (request == null || sink == null) {
            throw new IllegalArgumentException("请求与事件接收器不能为空");
        }
        String runId = request.sessionId();
        if (request.imagePath() != null) {
            sink.accept(AgentEvent.of(runId, AgentEvent.Type.ERROR,
                    "Pi 侧车暂不支持图片输入；请切换在线视觉模型或仅发送文字", null,
                    intelligence.JsonText.object().string("code", "IMAGE_UNSUPPORTED")
                            .string("runtime", RUNTIME_NAME).build()));
            return;
        }
        if (runId == null || runId.isBlank()) {
            sink.accept(AgentEvent.of("unknown", AgentEvent.Type.ERROR, "缺少 runId", null,
                    JsonText.object().string("code", "INVALID_REQUEST").build()));
            return;
        }
        if (!available()) {
            // 未启用：保持 START→ERROR 的既有契约（UI 能把“不可用”与“运行失败”区分开）
            sink.accept(AgentEvent.of(runId, AgentEvent.Type.START,
                    "Pi 侧车不可用（未启用/未配置）", null,
                    JsonText.object()
                            .string("runtime", RUNTIME_NAME)
                            .bool("enabled", config.enabled())
                            .field("capabilities", capabilities().toJson())
                            .build()));
            sink.accept(AgentEvent.of(runId, AgentEvent.Type.ERROR,
                    "Pi 侧车不可用（默认关闭或未配置）", null,
                    JsonText.object().string("code", "PI_NOT_AVAILABLE").build()));
            return;
        }
        boolean locked = false;
        try {
            // 先拿运行锁再发 START：并发占用时只报 PI_BUSY，避免“先运行后失败”的假状态。
            locked = runLock.tryLock(Math.max(1_000L, request.timeoutMillis()), TimeUnit.MILLISECONDS);
            if (!locked) {
                sink.accept(AgentEvent.of(runId, AgentEvent.Type.ERROR, "Pi 侧车正忙", null,
                        JsonText.object().string("code", "PI_BUSY").build()));
                return;
            }
            PiProtocol.Ready current = ensureProcess();
            if (current != null) {
                ready = current;
            }
            RunState state = new RunState(runId, sink);
            TrainingPlan plan = null;
            try {
                plan = tools.loadPlan(request.planName(), false);
            } catch (RuntimeException ignored) {
                // 无计划时仍可规范事件/区间参数
            }
            state.understanding = QueryUnderstanding.analyze(request.userMessage(), plan,
                    java.time.LocalDate.now());
            state.grantFrom = request.dataGrant() == null ? null : request.dataGrant().from();
            java.util.List<String> required = RequiredToolPolicy.required(state.understanding,
                    request.userMessage(), java.time.LocalDate.now()).stream()
                    .map(RequiredToolPolicy.RequiredTool::name)
                    .filter(name -> request.dataGrant() == null
                            || request.dataGrant().allowsTool(name))
                    .toList();
            state.requiredTools = required;
            state.maxToolCalls = request.maxToolCalls();
            activeRuns.put(runId, state);
            try {
                // 进程握手成功后才发 START：启动/握手失败时只报 ERROR，UI 不会先显示“运行中”再失败。
                sink.accept(AgentEvent.of(runId, AgentEvent.Type.START,
                        "Pi 侧车已启动", null,
                        JsonText.object()
                                .string("runtime", RUNTIME_NAME)
                                .bool("enabled", config.enabled())
                                .field("capabilities", capabilities().toJson())
                                .build()));
                sendRunStart(request, state);
                boolean terminal = state.terminal.await(request.timeoutMillis(),
                        TimeUnit.MILLISECONDS);
                if (!terminal && !state.cancelled) {
                    try {
                        processManager.send(PiProtocol.runCancel("c-" + UUID.randomUUID(), runId));
                    } catch (RuntimeException ignored) {
                    }
                    emitError(state, "TIMEOUT", "Pi 运行超时");
                }
            } finally {
                state.finish();
                activeRuns.remove(runId);
            }
        } catch (PiProcessManager.PiException e) {
            emitError(runId, sink, e.code(), e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            emitError(runId, sink, "INTERRUPTED", "Pi 运行等待被中断");
        } finally {
            if (locked) {
                runLock.unlock();
            }
        }
    }

    private PiProtocol.Ready ensureProcess() {
        if (processManager.isAlive()) {
            return ready;
        }
        synchronized (processLock) {
            if (processManager.isAlive()) {
                return ready;
            }
            if (closed) {
                throw new PiProcessManager.PiException("CLOSED", "Pi 运行时已关闭");
            }
            return processManager.start();
        }
    }

    private void sendRunStart(AgentRequest request, RunState state) {
        String context;
        try {
            context = request.prebuiltContext() != null ? request.prebuiltContext()
                    : contextBuilder.build(request).text();
        } catch (RuntimeException e) {
            throw new PiProcessManager.PiException("CONTEXT_ERROR", "构建外发上下文失败");
        }
        String history = ContextBuilder.renderHistory(request.history(),
                AgentRequest.DEFAULT_HISTORY_TURNS, AgentRequest.DEFAULT_HISTORY_CHARS);
        String userText = history.isBlank() ? context : "[对话历史]\n" + history + "\n" + context;
        Map<String, Object> message = PiProtocol.runStart("r-" + UUID.randomUUID(), state.runId,
                userText, request.maxToolCalls(), 6, request.timeoutMillis(), 5_000L,
                request.conversationId());
        try {
            processManager.send(message);
        } catch (PiProcessManager.PiException e) {
            throw e;
        }
    }

    @Override
    public void cancel(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        RunState state = activeRuns.get(sessionId.trim());
        if (state == null) {
            return;
        }
        state.cancelled = true;
        cancelledRunIds.add(state.runId);
        state.finish();
        try {
            processManager.send(PiProtocol.runCancel("c-" + UUID.randomUUID(), state.runId));
        } catch (RuntimeException failure) {
            AppLog.warn("Pi 取消失败：" + failure.getMessage());
        }
    }

    private void onMessage(Map<String, Object> message) {
        String type = String.valueOf(message.get("type"));
        String runId = message.get("runId") instanceof String text ? text : null;
        RunState state = runId == null ? null : activeRuns.get(runId);
        if (state == null) {
            return;
        }
        switch (type) {
            case "run.started" -> { }
            case "text.delta" -> {
                String text = message.get("text") instanceof String value ? value : "";
                if (!state.cancelled && !state.finished.get() && !text.isEmpty()) {
                    state.sink.accept(AgentEvent.of(runId, AgentEvent.Type.DELTA, text, null,
                            JsonText.object().string("runtime", RUNTIME_NAME).build()));
                }
            }
            case "tool.call" -> handleToolCall(state, message);
            case "tool.progress" -> { }
            case "run.completed" -> {
                if (!state.cancelled && !state.finished.get()) {
                    java.util.List<String> missing = state.requiredTools.stream()
                            .filter(name -> !state.successfulTools.contains(name)).toList();
                    if (!missing.isEmpty()) {
                        emitError(state, "REQUIRED_TOOL_NOT_FULFILLED",
                                "必调工具未成功完成：" + String.join("、", missing));
                        state.finish();
                        break;
                    }
                    state.sink.accept(AgentEvent.of(runId, AgentEvent.Type.DONE, "", null,
                            JsonText.object()
                                    .string("status", "SUCCESS")
                                    .string("runtime", RUNTIME_NAME)
                                    .field("usage", usageJson(message.get("usage")))
                                    .build()));
                }
                state.finish();
            }
            case "run.cancelled" -> {
                if (!state.cancelled && !state.finished.get()) {
                    state.sink.accept(AgentEvent.of(runId, AgentEvent.Type.CANCELLED, "已取消",
                            null, JsonText.object().string("runtime", RUNTIME_NAME).build()));
                }
                state.finish();
            }
            case "run.error" -> {
                if (!state.cancelled && !state.finished.get()) {
                    String code = String.valueOf(message.getOrDefault("code", "RUN_ERROR"));
                    String detail = message.get("message") instanceof String text ? text : "Pi 运行失败";
                    emitError(state, code, detail);
                }
                state.finish();
            }
            case "error" -> {
                if (!state.cancelled && !state.finished.get()) {
                    String code = String.valueOf(message.getOrDefault("code", "PROTOCOL_ERROR"));
                    String detail = String.valueOf(message.getOrDefault("message", "侧车协议错误"));
                    emitError(state, code, detail);
                }
                state.finish();
            }
            case "heartbeat" -> { } // 存活检测由进程管理器处理，不是终态
            default -> { }
        }
    }

    private void handleToolCall(RunState state, Map<String, Object> message) {
        String callId = message.get("callId") instanceof String text ? text : null;
        String toolName = message.get("name") instanceof String text ? text : "";
        Object args = message.get("args");
        String argsJson = args == null ? "{}" : extractArgsJson(args);
        String effectiveArgs = ToolArgumentResolver.normalize(toolName, argsJson,
                state.understanding, java.time.LocalDate.now(), state.grantFrom);
        if (callId == null || callId.isBlank()) {
            return;
        }
        if (state.cancelled || state.finished.get()) {
            return;
        }
        if (state.maxToolCalls > 0 && state.toolCallCount.incrementAndGet() > state.maxToolCalls) {
            emitError(state, "TOOL_LIMIT", "Pi 工具调用次数超出本次运行上限");
            state.finish();
            return;
        }
        String callKey = toolName + "|" + effectiveArgs;
        int seen = state.toolCallCounts.merge(callKey, 1, Integer::sum);
        state.sink.accept(AgentEvent.of(state.runId, AgentEvent.Type.TOOL_CALL, "", toolName,
                JsonText.object().string("tool", toolName).string("callId", callId)
                        .field("args", effectiveArgs).build()));
        ToolResult result;
        if (seen > 2) {
            // 同一工具+同一参数重复第三次：判定为循环，直接返回可恢复错误，不再执行。
            result = ToolResult.error(toolName, "DUPLICATE_TOOL_CALL",
                    "同一工具/参数已重复调用；请使用已有结果或改为一次汇总");
        } else try {
            ToolExecutor bound = executor;
            if (bound != null) {
                result = bound.invoke(state.runId, toolName, effectiveArgs);
            } else {
                result = tools.invoke(state.runId, new AgentToolContext(null, null), toolName,
                        effectiveArgs);
            }
            if (result == null) {
                result = ToolResult.error(toolName, "INTERNAL", "工具执行器返回空结果");
            }
        } catch (RuntimeException failure) {
            result = ToolResult.error(toolName, "TOOL_ERROR", "工具执行失败");
        }
        if (result.needsConfirmation() && executor == null) {
            state.sink.accept(AgentEvent.of(state.runId, AgentEvent.Type.PROPOSAL, "", toolName,
                    result.payloadJson()));
        }
        if (result.ok()) {
            state.successfulTools.add(toolName);
        }
        state.sink.accept(AgentEvent.of(state.runId, AgentEvent.Type.TOOL_RESULT, "", toolName,
                result.toJson()));
        try {
            processManager.send(PiProtocol.toolResult(state.runId, callId, result.ok(),
                    parseToolData(result.payloadJson()), result.errorCode(), result.errorCode()));
        } catch (RuntimeException failure) {
            AppLog.warn("回传 Pi 工具结果失败：" + failure.getMessage());
        }
    }

    private static String extractArgsJson(Object args) {
        if (args == null) {
            return "{}";
        }
        try {
            if (args instanceof String text) {
                String trimmed = text.trim();
                return trimmed.startsWith("{") ? trimmed : PiProtocol.encode(Map.of("value", text));
            }
            if (args instanceof Map<?, ?> rawMap) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) rawMap;
                if (typed.size() == 1 && typed.containsKey("args")) {
                    Object inner = typed.get("args");
                    if (inner instanceof String innerText && innerText.trim().startsWith("{")) {
                        return innerText.trim();
                    }
                    if (inner instanceof Map<?, ?> innerMap) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> innerTyped = (Map<String, Object>) innerMap;
                        return PiProtocol.encode(innerTyped);
                    }
                }
                return PiProtocol.encode(typed);
            }
            return PiProtocol.encode(Map.of("value", args));
        } catch (RuntimeException ignored) {
            return "{}";
        }
    }

    private static Object parseToolData(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = SimpleJson.parse(payloadJson);
            if (parsed instanceof Map<?, ?>) {
                return parsed;
            }
        } catch (RuntimeException ignored) {
        }
        return Map.of("payload", payloadJson);
    }

    private static String usageJson(Object usage) {
        if (usage instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            try {
                return PiProtocol.encode(typed);
            } catch (RuntimeException ignored) {
            }
        }
        return "null";
    }

    private void failActiveRuns(String code, String detail) {
        for (RunState state : new ArrayList<>(activeRuns.values())) {
            if (!state.cancelled) {
                emitError(state, code, detail);
            }
            state.finish();
        }
    }

    private void emitError(RunState state, String code, String detail) {
        if (state.finished.get()) {
            return;
        }
        state.sink.accept(AgentEvent.of(state.runId, AgentEvent.Type.ERROR,
                detail == null ? "Pi 运行失败" : detail, null,
                JsonText.object()
                        .string("code", code == null ? "PI_ERROR" : code)
                        .string("runtime", RUNTIME_NAME)
                        .build()));
    }

    private void emitError(String runId, java.util.function.Consumer<AgentEvent> sink,
                           String code, String detail) {
        if (runId != null && cancelledRunIds.contains(runId)) {
            return;
        }
        sink.accept(AgentEvent.of(runId, AgentEvent.Type.ERROR,
                detail == null ? "Pi 侧车不可用" : detail, null,
                JsonText.object()
                        .string("code", code == null ? "PI_ERROR" : code)
                        .string("runtime", RUNTIME_NAME)
                        .build()));
    }

    @Override
    public void close() {
        closed = true;
        failActiveRuns("PI_CLOSED", "Pi 运行时已关闭");
        processManager.close();
        ready = null;
    }
}