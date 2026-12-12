package agent;

import application.ProposalService;
import agent.pi.PiConfig;
import agent.pi.PiSidecarRuntime;
import intelligence.JsonText;
import service.AiAnalysisService;
import storage.AuditStorage;
import util.AppLog;
import util.SimpleJson;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Agent 统一入口（AG-01/AG-02）：提交、事件流、取消、预算、审计与提案确认。
 *
 * <p>职责：</p>
 * <ul>
 *   <li>{@link #submit(AgentRequest)} 分配 sessionId 并在后台执行运行时；</li>
 *   <li>事件流：监听器收到 START → DELTA/TOOL_CALL/TOOL_RESULT/PROPOSAL → DONE/ERROR/CANCELLED；</li>
 *   <li>{@link #cancel(String)} 立即生效：取消后迟到事件全部丢弃，迟到工具调用（尤其提案写入）
 *       返回 CANCELLED，不再落库；</li>
 *   <li>预算：工具次数、运行时长、输出字符上限；</li>
 *   <li>{@link #confirmProposal(String)} / {@link #rejectProposal(String)}：只有用户侧可调用，
 *       AI 无法通过工具自我确认；每次提交/取消/提案确认都写 audit_event；</li>
 *   <li>{@link #retry(String)}：对已结束会话用同一请求重新提交（新 sessionId）。</li>
 * </ul>
 *
 * <p>线程模型：监听器回调发生在运行线程；UI 必须自行切换到 JavaFX Application Thread
 * （例如 {@code Platform.runLater}）后再更新控件。监听器异常不会中断运行。</p>
 */
public final class AgentGateway implements ToolExecutor, AutoCloseable {

    /** 单会话保留的历史事件上限（事件流重放/测试用）。 */
    public static final int MAX_RECORDED_EVENTS = 1_000;

    private static final class SessionState {
        private final String sessionId;
        private final AgentRequest request;
        private final long deadlineNanos;
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicBoolean terminal = new AtomicBoolean(false);
        private final AtomicInteger toolCalls = new AtomicInteger();
        private final AtomicInteger outputChars = new AtomicInteger();
        private final List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());

        private SessionState(String sessionId, AgentRequest request, long deadlineNanos) {
            this.sessionId = sessionId;
            this.request = request;
            this.deadlineNanos = deadlineNanos;
        }
    }

    private final AgentRuntime runtime;
    private final ToolRegistry tools;
    private final AuditStorage auditStorage;
    private final ProposalService proposalService;
    private final Executor executor;
    private final boolean ownsExecutor;
    private final ConcurrentHashMap<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<AgentEvent>> listeners = new CopyOnWriteArrayList<>();

    /** 生产构造：默认守护线程池 + 默认审计/提案服务。 */
    public AgentGateway(AgentRuntime runtime, ToolRegistry tools) {
        this(runtime, tools, new AuditStorage(), new ProposalService(), defaultExecutor(), true);
    }

    /** 指定执行器（测试可传 {@code Runnable::run} 做同步确定性验证）。 */
    public AgentGateway(AgentRuntime runtime, ToolRegistry tools, Executor executor) {
        this(runtime, tools, new AuditStorage(), new ProposalService(), executor, false);
    }

    /** 完整构造。 */
    public AgentGateway(AgentRuntime runtime, ToolRegistry tools, AuditStorage auditStorage,
                        ProposalService proposalService, Executor executor, boolean ownsExecutor) {
        if (runtime == null) {
            throw new IllegalArgumentException("AgentRuntime 不能为空");
        }
        if (executor == null) {
            throw new IllegalArgumentException("Executor 不能为空");
        }
        this.runtime = runtime;
        this.tools = tools == null ? new ToolRegistry() : tools;
        this.auditStorage = auditStorage == null ? new AuditStorage() : auditStorage;
        this.proposalService = proposalService == null ? new ProposalService() : proposalService;
        this.executor = executor;
        this.ownsExecutor = ownsExecutor;
        if (runtime instanceof ToolBindable bindable) {
            bindable.bindToolExecutor(this);
        }
    }

    /**
     * 默认网关：用户已配置现有 AI 接口时使用在线运行时，否则使用离线运行时。
     * Pi 不在此路径启用（见 {@link #createProduction(Path)}，默认关闭且需显式环境闸门）。
     */
    public static AgentGateway createDefault() {
        ToolRegistry registry = new ToolRegistry();
        AgentRuntime selected = AiAnalysisService.isConfigured()
                ? new OpenAiCompatibleRuntime(registry, new ContextBuilder(registry))
                : new LegacyOfflineRuntime(registry);
        return new AgentGateway(selected, registry);
    }

    /**
     * 生产选择路径：显式 `PI_SIDECAR_ENABLED=1` 且命令/脚本存在时使用 Pi 侧车；
     * 否则回退原有在线/离线运行时。Pi 默认关闭，真实模型/OS 隔离闸门未通过前不得开启。
     *
     * @param dataDir 应用数据目录（侧车专用工作目录/agentDir 放在其下）
     */
    public static AgentGateway createProduction(Path dataDir) {
        ToolRegistry registry = new ToolRegistry();
        PiConfig config = PiConfig.fromEnvironment(dataDir);
        AgentRuntime selected;
        if (config.isRunnable()) {
            selected = new PiSidecarRuntime(config, registry, new ContextBuilder(registry));
        } else if (AiAnalysisService.isConfigured()) {
            selected = new OpenAiCompatibleRuntime(registry, new ContextBuilder(registry));
        } else {
            selected = new LegacyOfflineRuntime(registry);
        }
        return new AgentGateway(selected, registry);
    }

    /**
     * 应用运行时选择：按偏好 AUTO/OFFLINE/ONLINE/PI；Pi 需显式模式和 PIPRODUCTION_ACK，
     * 未通过生产闸门时回退离线，不会因为环境里存在 sidecar 就自动启用。
     */
    public static AgentGateway createForApplication(Path dataDir) {
        ToolRegistry registry = new ToolRegistry();
        if (AgentRuntimeSelector.currentMode() == AgentRuntimeMode.AUTO) {
            return new AgentGateway(new AutoRoutingRuntime(registry, dataDir), registry);
        }
        AgentRuntimeSelector.Selection selection = AgentRuntimeSelector.select(registry, dataDir);
        return new AgentGateway(selection.runtime(), registry);
    }

    /** 强制离线网关（无 Key/无网络场景，NFR-01）。 */
    public static AgentGateway offline() {
        ToolRegistry registry = new ToolRegistry();
        return new AgentGateway(new LegacyOfflineRuntime(registry), registry);
    }

    /** 提交一次运行，返回会话 id（事件通过监听器推送）。 */
    public String submit(AgentRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("AgentRequest 不能为空");
        }
        String sessionId = request.sessionId() == null || request.sessionId().isBlank()
                ? UUID.randomUUID().toString() : request.sessionId().trim();
        AgentRequest effective = request.withSessionId(sessionId);
        if (effective.imagePath() != null && !effective.dataGrant().allowAttachments()) {
            throw new IllegalArgumentException("图片附件未在本次运行授权中允许");
        }
        SessionState state = new SessionState(sessionId, effective,
                System.nanoTime() + effective.timeoutMillis() * 1_000_000L);
        if (sessions.putIfAbsent(sessionId, state) != null) {
            throw new IllegalStateException("会话已存在：" + sessionId);
        }
        audit("agent", "AGENT_SUBMIT", "agent_session", sessionId, null, submitSummary(effective),
                null, sessionId);
        try {
            executor.execute(() -> runSession(state));
        } catch (RuntimeException e) {
            sessions.remove(sessionId);
            throw e;
        }
        return sessionId;
    }

    /** 注册事件监听器；返回的 Runnable 用于注销。 */
    public Runnable addListener(Consumer<AgentEvent> listener) {
        if (listener == null) {
            throw new IllegalArgumentException("监听器不能为空");
        }
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** 取消会话；返回是否真正由本次调用触发取消（重复取消返回 false，不重复审计）。 */
    public boolean cancel(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        SessionState state = sessions.get(sessionId.trim());
        if (state == null || state.terminal.get()) {
            return false;
        }
        if (!state.cancelled.compareAndSet(false, true)) {
            return false;
        }
        try {
            runtime.cancel(state.sessionId);
        } catch (RuntimeException e) {
            AppLog.warn("运行时取消失败：" + e.getMessage());
        }
        state.terminal.set(true);
        recordAndNotify(state, AgentEvent.of(state.sessionId, AgentEvent.Type.CANCELLED,
                "已取消", null, JsonText.object().string("reason", "user").build()));
        audit("user", "AGENT_CANCEL", "agent_session", state.sessionId, null,
                JsonText.object().string("runtime", runtime.name()).build(), null, state.sessionId);
        return true;
    }

    /** 会话是否仍在运行（未结束且未取消）。 */
    public boolean isRunning(String sessionId) {
        SessionState state = sessionId == null ? null : sessions.get(sessionId.trim());
        return state != null && !state.cancelled.get() && !state.terminal.get();
    }

    @Override
    public ToolResult invoke(String sessionId, String toolName, String argsJson) {
        String name = toolName == null ? "" : toolName.trim();
        SessionState state = sessionId == null ? null : sessions.get(sessionId.trim());
        if (state == null) {
            return ToolResult.error(name, "SESSION_UNKNOWN", "未知会话，拒绝工具调用");
        }
        if (state.cancelled.get() || state.terminal.get()) {
            return ToolResult.error(name, "CANCELLED", "会话已取消或结束，拒绝迟到工具调用");
        }
        if (System.nanoTime() > state.deadlineNanos) {
            expire(state, "TIMEOUT", "运行超时");
            return ToolResult.error(name, "TIMEOUT", "运行超时，拒绝工具调用");
        }
        int calls = state.toolCalls.incrementAndGet();
        if (calls > state.request.maxToolCalls()) {
            audit("agent", "AGENT_TOOL_LIMIT", "agent_session", state.sessionId, null,
                    JsonText.object()
                            .number("toolCalls", calls)
                            .number("maxToolCalls", state.request.maxToolCalls())
                            .string("tool", name)
                            .build(), null, state.sessionId);
            return ToolResult.error(name, "TOOL_LIMIT",
                    "工具调用次数超过上限 " + state.request.maxToolCalls());
        }
        String denial = state.request.dataGrant().validate(name, argsJson);
        if (denial != null) {
            audit("agent", "AGENT_TOOL_DENIED", "agent_session", state.sessionId, null,
                    JsonText.object().string("tool", name).string("reason", denial).build(),
                    null, state.sessionId);
            return ToolResult.error(name, "TOOL_NOT_GRANTED", denial);
        }
        AgentToolContext context = new AgentToolContext(state.request.profileId(),
                state.request.planName(), state.request.dataGrant());
        ToolResult result = tools.invoke(state.sessionId, context, name, argsJson);
        if (result.ok() && result.needsConfirmation()) {
            notifyProposal(state, result);
        }
        return result;
    }

    /** 用户确认提案（委托 ProposalService，单事务应用并写审计）；AI 不能调用。 */
    public ProposalService.AcceptResult confirmProposal(String proposalId) {
        String id = requireProposalId(proposalId);
        try {
            ProposalService.AcceptResult result = proposalService.accept(id);
            audit("user", "AGENT_PROPOSAL_CONFIRM", "action_proposal", id, null,
                    JsonText.object()
                            .string("state", "APPLIED")
                            .string("workoutUuid", result.workoutUuid())
                            .number("newRevision", result.newRevision())
                            .build(), id, null);
            return result;
        } catch (RuntimeException e) {
            audit("user", "AGENT_PROPOSAL_CONFIRM", "action_proposal", id, null,
                    JsonText.object()
                            .string("state", "FAILED")
                            .string("error", e.getClass().getSimpleName())
                            .build(), id, null);
            throw e;
        }
    }

    /** 读取提案（UI 只读预览：当前值 vs 提案值；不会写入业务数据）。 */
    public java.util.Optional<ProposalService.ProposalView> proposalView(String proposalId) {
        String id = requireProposalId(proposalId);
        return proposalService.view(id);
    }

    /** 用户拒绝提案（只改提案/建议状态并审计，不写业务数据）；AI 不能调用。 */
    public void rejectProposal(String proposalId) {
        String id = requireProposalId(proposalId);
        try {
            proposalService.reject(id);
            audit("user", "AGENT_PROPOSAL_REJECT", "action_proposal", id, null,
                    JsonText.object().string("state", "REJECTED").build(), id, null);
        } catch (RuntimeException e) {
            audit("user", "AGENT_PROPOSAL_REJECT", "action_proposal", id, null,
                    JsonText.object()
                            .string("state", "FAILED")
                            .string("error", e.getClass().getSimpleName())
                            .build(), id, null);
            throw e;
        }
    }

    /** 对已结束会话用同一请求重试，返回新会话 id。 */
    public String retry(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        SessionState previous = sessions.get(sessionId.trim());
        if (previous == null) {
            throw new IllegalArgumentException("会话不存在：" + sessionId);
        }
        if (!previous.terminal.get() && !previous.cancelled.get()) {
            throw new IllegalStateException("会话仍在运行，不能重试：" + sessionId);
        }
        String newSessionId = submit(previous.request.withSessionId(null));
        audit("user", "AGENT_RETRY", "agent_session", newSessionId, null,
                JsonText.object().string("fromSessionId", previous.sessionId).build(), null,
                newSessionId);
        return newSessionId;
    }

    /** 配置模式、实际运行模式与回退原因（供 UI 明确显示，不把 AUTO 误报成在线）。 */
    public record RuntimeStatus(String configuredMode, String actualName, boolean online, String reason) {
    }

    public RuntimeStatus runtimeStatus() {
        if (runtime instanceof AutoRoutingRuntime auto) {
            return auto.status();
        }
        boolean online = runtime instanceof OpenAiCompatibleRuntime;
        return new RuntimeStatus(AgentRuntimeSelector.currentMode().name(),
                runtime.name(), online, "");
    }

    /** 运行时是否可用（在线运行时未配置时为 false；离线运行时恒 true）。 */
    public boolean available() {
        return runtime.available();
    }

    /** 当前运行时名称。 */
    public String runtimeName() {
        return runtime.name();
    }

    /** 会话历史事件（最多 {@link #MAX_RECORDED_EVENTS} 条）。 */
    public List<AgentEvent> history(String sessionId) {
        SessionState state = sessionId == null ? null : sessions.get(sessionId.trim());
        if (state == null) {
            return List.of();
        }
        synchronized (state.events) {
            return List.copyOf(state.events);
        }
    }

    /** 仍在运行的会话 id。 */
    public List<String> activeSessionIds() {
        List<String> active = new ArrayList<>();
        for (SessionState state : sessions.values()) {
            if (!state.cancelled.get() && !state.terminal.get()) {
                active.add(state.sessionId);
            }
        }
        return active;
    }

    /** 活跃工具注册表（UI 展示工具清单/权限说明）。 */
    public ToolRegistry toolRegistry() {
        return tools;
    }

    @Override
    public void close() {
        for (SessionState state : sessions.values()) {
            if (!state.terminal.get()) {
                cancel(state.sessionId);
            }
        }
        if (ownsExecutor && executor instanceof ExecutorService service) {
            service.shutdownNow();
        }
        if (runtime instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception failure) {
                AppLog.warn("关闭 Agent 运行时失败：" + failure.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------
    // 运行/事件/审计
    // ------------------------------------------------------------------

    private void runSession(SessionState state) {
        try {
            runtime.start(state.request, event -> dispatch(state, event));
        } catch (RuntimeException failure) {
            AppLog.error("Agent 运行失败：" + failure.getClass().getSimpleName()
                    + " - " + failure.getMessage());
            terminalError(state, "RUNTIME_ERROR", "运行时异常，未产生有效结果");
        } finally {
            if (!state.terminal.get() && !state.cancelled.get()) {
                terminalError(state, "NO_TERMINAL_EVENT", "运行时未发出结束事件");
            }
        }
    }

    private void dispatch(SessionState state, AgentEvent event) {
        if (event == null || state.cancelled.get() || state.terminal.get()) {
            return;
        }
        if (System.nanoTime() > state.deadlineNanos) {
            expire(state, "TIMEOUT", "运行超时，已取消");
            return;
        }
        AgentEvent normalized = normalize(state, event);
        if (normalized.type() == AgentEvent.Type.DELTA && normalized.text() != null) {
            int total = state.outputChars.addAndGet(normalized.text().length());
            if (total > state.request.maxOutputChars()) {
                expire(state, "OUTPUT_LIMIT", "输出超过单次上限，已取消");
                return;
            }
        }
        if (normalized.terminal()) {
            state.terminal.set(true);
        }
        recordAndNotify(state, normalized);
    }

    private void notifyProposal(SessionState state, ToolResult result) {
        String proposalId = null;
        try {
            Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(result.payloadJson()));
            Map<String, Object> data = SimpleJson.asObject(payload.get("data"));
            String candidate = SimpleJson.string(data, "proposalId");
            proposalId = candidate == null || candidate.isBlank() ? null : candidate;
        } catch (RuntimeException ignored) {
            // 负载不可解析时仍发出提案事件，只是不带 proposalId
        }
        if (state.cancelled.get() || state.terminal.get()) {
            return;
        }
        recordAndNotify(state, AgentEvent.of(state.sessionId, AgentEvent.Type.PROPOSAL,
                "已创建待用户确认的提案（尚未修改任何业务数据）", result.toolName(),
                JsonText.object().string("proposalId", proposalId).build()));
    }

    private void terminalError(SessionState state, String code, String message) {
        if (!state.terminal.compareAndSet(false, true)) {
            return;
        }
        recordAndNotify(state, AgentEvent.of(state.sessionId, AgentEvent.Type.ERROR, message, null,
                JsonText.object().string("code", code).build()));
        audit("agent", "AGENT_RUN_ERROR", "agent_session", state.sessionId, null,
                JsonText.object().string("code", code).build(), null, state.sessionId);
    }

    private void expire(SessionState state, String code, String message) {
        if (!state.terminal.compareAndSet(false, true)) {
            return;
        }
        state.cancelled.set(true);
        try {
            runtime.cancel(state.sessionId);
        } catch (RuntimeException e) {
            AppLog.warn("运行时取消失败：" + e.getMessage());
        }
        recordAndNotify(state, AgentEvent.of(state.sessionId, AgentEvent.Type.ERROR, message, null,
                JsonText.object().string("code", code).build()));
        audit("agent", "AGENT_LIMIT", "agent_session", state.sessionId, null,
                JsonText.object().string("code", code).build(), null, state.sessionId);
    }

    private static AgentEvent normalize(SessionState state, AgentEvent event) {
        if (state.sessionId.equals(event.sessionId())) {
            return event;
        }
        return new AgentEvent(event.eventId(), state.sessionId, event.type(), event.text(),
                event.toolName(), event.payloadJson(), event.at());
    }

    private void recordAndNotify(SessionState state, AgentEvent event) {
        if (state.events.size() < MAX_RECORDED_EVENTS) {
            state.events.add(event);
        }
        for (Consumer<AgentEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException e) {
                AppLog.warn("Agent 事件监听器异常（已忽略）：" + e.getMessage());
            }
        }
    }

    private void audit(String actor, String action, String entity, String entityId,
                       String beforeJson, String afterJson, String proposalId, String requestId) {
        try {
            auditStorage.append(new AuditStorage.AuditEvent(UUID.randomUUID().toString(),
                    Instant.now().toString(), actor, action, entity, entityId, beforeJson,
                    afterJson, proposalId, requestId));
        } catch (RuntimeException e) {
            AppLog.error("写入 Agent 审计失败：" + action, e);
        }
    }

    private static String submitSummary(AgentRequest request) {
        AgentRequest.ContextScope scope = request.contextScope();
        return JsonText.object()
                .string("runtime", "AGENT_GATEWAY")
                .number("userMessageLength", request.userMessage().length())
                .field("contextScope", JsonText.object()
                        .bool("todaySummary", scope.todaySummary())
                        .bool("analysisQuery", scope.analysisQuery())
                        .bool("weeklyReview", scope.weeklyReview())
                        .bool("nutritionTargets", scope.nutritionTargets())
                        .build())
                .number("maxToolCalls", request.maxToolCalls())
                .number("timeoutMillis", request.timeoutMillis())
                .number("maxOutputChars", request.maxOutputChars())
                .string("planName", request.planName())
                .string("conversationId", request.conversationId())
                .field("runId", JsonText.quote(request.sessionId()))
                .number("historyTurns", request.history().size())
                .bool("prebuiltContext", request.prebuiltContext() != null)
                .field("dataGrant", request.dataGrant().auditJson())
                .build();
    }

    private static String requireProposalId(String proposalId) {
        if (proposalId == null || proposalId.isBlank()) {
            throw new IllegalArgumentException("proposalId 不能为空");
        }
        return proposalId.trim();
    }

    private static ExecutorService defaultExecutor() {
        return Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fa-agent-gateway");
            thread.setDaemon(true);
            return thread;
        });
    }
}
