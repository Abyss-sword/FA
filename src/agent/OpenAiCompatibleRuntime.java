package agent;

import agent.evidence.AnswerClaimProtocol;
import agent.evidence.EvidenceVerifier;
import agent.understanding.QueryUnderstanding;
import agent.understanding.RequiredToolPolicy;
import agent.understanding.ToolArgumentResolver;
import model.TrainingPlan;
import intelligence.JsonText;
import util.SimpleJson;
import service.AiAnalysisService;
import service.AiChatService;
import service.AiChatStore;
import util.AppLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * OpenAI 兼容运行时：仅在用户已启用并配置现有 {@code AiChatService} 时可用。
 *
 * <p><b>明确不是真流式</b>：复用既有阻塞接口 {@link AiChatService#chat}，拿到完整文本后
 * 一次 DELTA 发出，再发 DONE（事件里 {@code streaming=false}）。不解析模型动作协议，
 * 也不做模型工具循环——写操作只能走 {@link ToolRegistry} 的提案工具。</p>
 *
 * <p><b>失败处理</b>：网络/模型异常只发 ERROR 事件（终态），不自动回退到离线运行时，
 * 避免用户以为在用在线模型却看到离线规则文本；离线能力由 {@link LegacyOfflineRuntime}
 * 独立提供。模型异常不影响训练记录（本运行时从不写业务数据）。</p>
 *
 * <p><b>上下文</b>：只把 {@link ContextBuilder} 构建的受限上下文作为用户消息发送；
 * 传给 AiChatService 的 plan 为 null，避免其内置上下文额外附带计划/饮食明细。
 * AiChatService 自身仍会附加固定系统提示与指令协议（不含 API Key / 照片路径）。</p>
 */
public final class OpenAiCompatibleRuntime implements AgentRuntime, ToolBindable {

    /** 可替换的在线调用（测试注入；生产实现见 AiChatService#chatPrepared）。 */
    @FunctionalInterface
    interface ChatClient {
        String chatPrepared(List<AiChatStore.Message> history, String preparedUserContent);
    }

    /** 可选视觉扩展：仅当调用方实现了该接口时才会发送图片。 */
    interface ImageChatClient extends ChatClient {
        String chatPrepared(List<AiChatStore.Message> history, String preparedUserContent,
                            java.io.File imageFile);
    }

    private static ImageChatClient imageChatClient(AiChatService service) {
        return new ImageChatClient() {
            @Override
            public String chatPrepared(List<AiChatStore.Message> history,
                                       String preparedUserContent) {
                return service.chatPrepared(history, preparedUserContent);
            }

            @Override
            public String chatPrepared(List<AiChatStore.Message> history,
                                       String preparedUserContent, java.io.File imageFile) {
                return service.chatPrepared(history, preparedUserContent, imageFile);
            }
        };
    }

    private final ToolRegistry tools;
    private final ContextBuilder contextBuilder;
    private final ChatClient chatClient;
    private final OnlineToolClient toolClient;
    private final ConcurrentHashMap<String, AtomicBoolean> cancelled = new ConcurrentHashMap<>();
    private volatile ToolExecutor executor;

    /** 生产构造：配置了模型时走受控工具循环。 */
    public OpenAiCompatibleRuntime(ToolRegistry tools, ContextBuilder contextBuilder) {
        this(tools, contextBuilder, null, new OnlineToolClient());
    }

    /** 测试构造：可注入 OpenAI tools 客户端（transport 离线脚本化）。 */
    public OpenAiCompatibleRuntime(ToolRegistry tools, ContextBuilder contextBuilder,
                                   OnlineToolClient toolClient) {
        this(tools, contextBuilder, null, toolClient);
    }

    /** 测试/替换构造（legacy 单次对话，不循环工具）。 */
    public OpenAiCompatibleRuntime(ToolRegistry tools, ContextBuilder contextBuilder,
                                   AiChatService chatService) {
        this(tools, contextBuilder, imageChatClient(chatService == null
                ? new AiChatService() : chatService), null);
    }

    /** 测试注入构造：不联网，直接记录/返回 prepared 对话。 */
    OpenAiCompatibleRuntime(ToolRegistry tools, ContextBuilder contextBuilder, ChatClient chatClient) {
        this(tools, contextBuilder, chatClient, null);
    }

    private OpenAiCompatibleRuntime(ToolRegistry tools, ContextBuilder contextBuilder,
                                    ChatClient chatClient, OnlineToolClient toolClient) {
        this.tools = tools == null ? new ToolRegistry() : tools;
        this.contextBuilder = contextBuilder == null ? new ContextBuilder(this.tools) : contextBuilder;
        this.chatClient = chatClient == null ? new AiChatService()::chatPrepared : chatClient;
        this.toolClient = toolClient;
        this.executor = this.tools;
    }

    @Override
    public void bindToolExecutor(ToolExecutor toolExecutor) {
        this.executor = toolExecutor == null ? this.tools : toolExecutor;
    }

    @Override
    public boolean available() {
        return AiAnalysisService.isConfigured();
    }

    @Override
    public String name() {
        return "OPENAI_COMPATIBLE";
    }

    @Override
    public void cancel(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        cancelled.computeIfAbsent(sessionId.trim(), key -> new AtomicBoolean(true)).set(true);
    }

    @Override
    public void start(AgentRequest request, Consumer<AgentEvent> sink) {
        if (request == null || sink == null) {
            throw new IllegalArgumentException("运行时请求与事件接收器不能为空");
        }
        String sessionId = request.sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("运行时需要已分配 sessionId 的请求");
        }
        AtomicBoolean flag = cancelled.computeIfAbsent(sessionId,
                key -> new AtomicBoolean(false));
        try {
            if (flag.get()) {
                return;
            }
            boolean configured = available();
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.START,
                    configured ? "在线教练已启动（OpenAI 兼容接口，整段返回）"
                            : "在线教练不可用（未配置 AI 接口）",
                    null, JsonText.object()
                            .string("runtime", name())
                            .bool("offline", false)
                            .bool("streaming", false)
                            .bool("configured", configured)
                            .build()));
            if (!configured) {
                sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                        "未配置 AI 接口：请在设置中启用并填写 OpenAI 兼容接口，或使用离线教练",
                        null, JsonText.object()
                                .string("code", "AI_NOT_CONFIGURED")
                                .string("runtime", name())
                                .build()));
                return;
            }
            ContextBuilder.BuiltContext context;
            try {
                if (request.prebuiltContext() != null) {
                    // 用户已在预览中授权：必须原样使用，禁止运行时重建导致外发内容漂移。
                    context = new ContextBuilder.BuiltContext(request.prebuiltContext(),
                            List.of(), List.of("用户授权上下文"), false);
                } else {
                    context = contextBuilder.build(request);
                }
            } catch (RuntimeException e) {
                AppLog.warn("构建 Agent 上下文失败：" + e.getMessage());
                if (!flag.get()) {
                    sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                            "上下文构建失败", null, JsonText.object()
                                    .string("code", "CONTEXT_ERROR")
                                    .string("runtime", name())
                                    .build()));
                }
                return;
            }
            if (flag.get()) {
                return;
            }
            List<AiChatStore.Message> history = new java.util.ArrayList<>();
            for (AgentRequest.Turn turn : request.history()) {
                if (turn.content() == null || turn.content().isBlank()) {
                    continue;
                }
                history.add(new AiChatStore.Message(
                        "assistant".equals(turn.role()) ? "assistant" : "user", turn.content()));
            }
            if (toolClient != null && request.imagePath() == null && toolsEnabled()) {
                startWithToolLoop(request, context, sink, sessionId, flag);
                return;
            }
            String reply;
            try {
                java.io.File image = request.imagePath() == null ? null
                        : request.imagePath().toFile();
                reply = chatClient instanceof ImageChatClient aware
                        ? aware.chatPrepared(history, context.text(), image)
                        : chatClient.chatPrepared(history, context.text());
            } catch (RuntimeException failure) {
                AppLog.warn("在线 Agent 调用失败：" + failure.getMessage());
                if (!flag.get()) {
                    sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                            "模型调用失败：" + shorten(failure.getMessage()),
                            null, JsonText.object()
                                    .string("code", "MODEL_ERROR")
                                    .string("runtime", name())
                                    .build()));
                }
                return;
            }
            if (flag.get()) {
                return;
            }
            String text = reply == null ? "" : reply.trim();
            if (!text.isEmpty()) {
                sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DELTA, text, null,
                        JsonText.object().bool("streaming", false).build()));
            }
            if (flag.get()) {
                return;
            }
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, "", null,
                    JsonText.object()
                            .string("status", "SUCCESS")
                            .string("runtime", name())
                            .bool("streaming", false)
                            .build()));
        } finally {
            cancelled.remove(sessionId);
        }
    }

    /** 受控 Function Calling 循环：每轮必须经受控 executor（网关授权/预算/审计）。 */
    private void startWithToolLoop(AgentRequest request, ContextBuilder.BuiltContext context,
                                   Consumer<AgentEvent> sink, String sessionId, AtomicBoolean flag) {
        ToolExecutor exec = executor == null ? tools : executor;
        List<String> messages = new ArrayList<>();
        for (AgentRequest.Turn turn : request.history()) {
            if (turn.content() == null || turn.content().isBlank()) {
                continue;
            }
            messages.add("{\"role\":" + quoteJson("assistant".equals(turn.role()) ? "assistant" : "user")
                    + ",\"content\":" + quoteJson(turn.content()) + "}");
        }
        messages.add("{\"role\":\"user\",\"content\":" + quoteJson(context.text()) + "}");
        int callCount = 0;
        int rounds = 0;
        TrainingPlan plan = null;
        try {
            plan = tools.loadPlan(request.planName(), false);
        } catch (RuntimeException ignored) {
            // 无计划时仍可规范事件/区间参数
        }
        QueryUnderstanding understanding = QueryUnderstanding.analyze(request.userMessage(),
                plan, java.time.LocalDate.now());
        java.time.LocalDate grantFrom = request.dataGrant() == null ? null
                : request.dataGrant().from();
        java.util.List<RequiredToolPolicy.RequiredTool> requiredTools = RequiredToolPolicy
                .required(understanding, request.userMessage(), java.time.LocalDate.now()).stream()
                .filter(tool -> request.dataGrant() == null || request.dataGrant().allowsTool(tool.name()))
                .toList();
        boolean requiredRetryDone = false;
        Map<String, Map<String, Object>> collectedPayloads = new java.util.LinkedHashMap<>();
        java.util.Set<String> successfulTools = new java.util.LinkedHashSet<>();
        int maxRounds = request.maxToolCalls() + 2;
        OnlineToolClient.Usage total = OnlineToolClient.Usage.unknown();
        int budget = runTokenBudget();
        while (rounds < maxRounds) {
            if (flag.get()) {
                return;
            }
            rounds++;
            OnlineToolClient.Reply reply;
            try {
                reply = toolClient.chat(AgentJson.array(messages), ToolSchemas.toolsJsonFor(understanding));
            } catch (RuntimeException failure) {
                AppLog.warn("在线 Agent 工具调用失败：" + failure.getMessage());
                if (!flag.get()) {
                    sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                            "模型调用失败：" + shorten(failure.getMessage()), null,
                            JsonText.object().string("code", "MODEL_ERROR")
                                    .string("runtime", name()).build()));
                }
                return;
            }
            total = total.plus(reply.usage());
            if (total.available() && total.totalTokens() > budget) {
                if (!flag.get()) {
                    sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                            "本次运行超出 token 预算（" + budget + "）", null,
                            JsonText.object().string("code", "BUDGET_EXCEEDED")
                                    .string("runtime", name())
                                    .field("usage", usageJson(total)).build()));
                }
                return;
            }
            if (reply.toolCalls().isEmpty()) {
                String rawText = reply.content() == null ? "" : reply.content().trim();
                if (!requiredTools.isEmpty()) {
                    java.util.List<String> missing = requiredTools.stream()
                            .map(RequiredToolPolicy.RequiredTool::name)
                            .filter(name -> !successfulTools.contains(name)).toList();
                    if (!missing.isEmpty()) {
                        if (!requiredRetryDone) {
                            requiredRetryDone = true;
                            messages.add("{\"role\":\"user\",\"content\":" + quoteJson(
                                    "完成前检查：这些只读工具尚未成功执行：" + String.join("、", missing)
                                            + "。请先调用并基于成功结果回答；工具失败时如实说明，不得声称成功。参数可用上下文中的建议参数。")
                                    + "}");
                            continue;
                        }
                        sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                                "必调工具未成功完成：" + String.join("、", missing), null,
                                JsonText.object().string("code", "REQUIRED_TOOL_NOT_FULFILLED")
                                        .string("runtime", name())
                                        .strings("missing", missing).build()));
                        return;
                    }
                }
                AnswerClaimProtocol.Parsed parsed = AnswerClaimProtocol.parse(rawText);
                AnswerClaimProtocol.Report claims = AnswerClaimProtocol.validate(parsed,
                        collectedPayloads, new EvidenceVerifier(), request.profileId());
                String text = parsed.answerText();
                if (!claims.ok()) {
                    if (!flag.get()) {
                        sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                                "回答中的结构化 Claim 未通过证据校验", null,
                                JsonText.object().string("code", "CLAIM_VALIDATION_FAILED")
                                        .string("runtime", name())
                                        .field("claims", claimsJson(claims)).build()));
                    }
                    return;
                }
                if (text.isEmpty()) {
                    if (!flag.get()) {
                        sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                                "模型返回空内容", null, JsonText.object()
                                        .string("code", "EMPTY_RESPONSE")
                                        .string("runtime", name()).build()));
                    }
                    return;
                }
                if (flag.get()) {
                    return;
                }
                sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DELTA, text, null,
                        JsonText.object().bool("streaming", false).build()));
                if (flag.get()) {
                    return;
                }
                sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.DONE, "", null,
                        JsonText.object()
                                .string("status", "SUCCESS")
                                .string("runtime", name())
                                .bool("streaming", false)
                                .number("toolCalls", callCount)
                                .number("rounds", rounds)
                                .field("usage", usageJson(total))
                                .field("claims", claimsJson(claims))
                                .string("usageSource", total.available()
                                        ? "MODEL_REPORTED" : "UNAVAILABLE")
                                .build()));
                return;
            }
            List<String> callJson = new ArrayList<>();
            for (OnlineToolClient.ToolCall call : reply.toolCalls()) {
                callJson.add(JsonText.object()
                        .string("id", call.id() == null ? "" : call.id())
                        .string("type", "function")
                        .field("function", JsonText.object()
                                .string("name", call.name())
                                .string("arguments", call.argumentsJson()).build())
                        .build());
            }
            messages.add("{\"role\":\"assistant\",\"content\":null,\"tool_calls\":"
                    + AgentJson.array(callJson) + "}");
            for (OnlineToolClient.ToolCall call : reply.toolCalls()) {
                if (++callCount > request.maxToolCalls()) {
                    if (!flag.get()) {
                        sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                                "工具调用次数超出本次运行上限", null, JsonText.object()
                                        .string("code", "TOOL_LIMIT")
                                        .string("runtime", name()).build()));
                    }
                    return;
                }
                String effectiveArgs = ToolArgumentResolver.normalize(call.name(),
                        call.argumentsJson() == null ? "{}" : call.argumentsJson(),
                        understanding, java.time.LocalDate.now(), grantFrom);
                sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.TOOL_CALL, "", call.name(),
                        JsonText.object().field("args", effectiveArgs).build()));
                ToolResult result;
                try {
                    result = exec.invoke(sessionId, call.name(), effectiveArgs);
                } catch (RuntimeException failure) {
                    result = ToolResult.error(call.name(), "INTERNAL", "工具执行失败");
                }
                sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.TOOL_RESULT, "", call.name(),
                        result.toJson()));
                try {
                    Map<String, Object> payload = SimpleJson.asObject(
                            SimpleJson.parse(result.payloadJson() == null ? "{}" : result.payloadJson()));
                    collectedPayloads.put(call.name(), payload);
                    if (result.ok()) {
                        successfulTools.add(call.name());
                    }
                } catch (RuntimeException ignored) {
                    // 结果不可解析时不参与 claim 校验
                }
                messages.add("{\"role\":\"tool\",\"tool_call_id\":"
                        + quoteJson(call.id() == null ? "" : call.id())
                        + ",\"content\":" + quoteJson(modelToolPayload(result.payloadJson())) + "}");
                if (flag.get()) {
                    return;
                }
            }
        }
        if (!flag.get()) {
            sink.accept(AgentEvent.of(sessionId, AgentEvent.Type.ERROR,
                    "工具循环轮数超出上限", null, JsonText.object()
                            .string("code", "LOOP_LIMIT")
                            .string("runtime", name()).build()));
        }
    }

    /** 普通查询只把必要结果回传模型；完整 payload 仍用于证据/claim 校验。 */
    private static String modelToolPayload(String payload) {
        String text = payload == null ? "{}" : payload;
        int max = 6000;
        return text.length() <= max ? text : text.substring(0, max) + "...[工具结果已截断]";
    }

    private static String claimsJson(AnswerClaimProtocol.Report report) {
        if (report == null) {
            return JsonText.object().bool("present", false).build();
        }
        return JsonText.object()
                .bool("present", report.present())
                .number("total", report.total())
                .number("verified", report.verified())
                .bool("answerConsistent", report.answerConsistent())
                .strings("failures", report.failures())
                .build();
    }

    private static String usageJson(OnlineToolClient.Usage usage) {
        if (usage == null || !usage.available()) {
            return JsonText.object()
                    .bool("available", false)
                    .field("inputTokens", "null")
                    .field("outputTokens", "null")
                    .field("cachedTokens", "null")
                    .field("totalTokens", "null")
                    .build();
        }
        return JsonText.object()
                .bool("available", true)
                .number("inputTokens", usage.inputTokens())
                .number("outputTokens", usage.outputTokens())
                .number("cachedTokens", usage.cachedTokens())
                .number("totalTokens", usage.totalTokens())
                .build();
    }

    /** 模型/网关不支持 tools 时可显式关闭，回退到单次对话（默认开启）。 */
    private static boolean toolsEnabled() {
        return !"off".equalsIgnoreCase(System.getProperty("agent.online.tools", "on"));
    }

    private static int runTokenBudget() {
        String raw = System.getProperty("agent.online.maxRunTokens");
        if (raw == null || raw.isBlank()) {
            raw = System.getenv().getOrDefault("AGENT_ONLINE_MAX_RUN_TOKENS", "60000");
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : 60000;
        } catch (NumberFormatException invalid) {
            return 60000;
        }
    }

    private static String quoteJson(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    private static String shorten(String message) {
        if (message == null || message.isBlank()) {
            return "";
        }
        String text = message.trim();
        return text.length() <= 200 ? text : text.substring(0, 200) + "…";
    }
}
