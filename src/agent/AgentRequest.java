package agent;

import storage.Database;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次 Agent 调用的纯数据请求（不持有连接、不持有可变状态）。
 *
 * <p>字段来自规范 §6.3：profileId、用户问题、外发上下文范围、预算（工具次数/时长/输出上限）。
 * {@code runId}（字段名仍为 sessionId，兼容既有事件协议）由网关为每次运行生成；
 * {@code conversationId} 是持久化会话标识，跨重启/多轮保持不变，二者必须区分。</p>
 *
 * @param profileId      档案 id；空则使用默认档案
 * @param userMessage    用户问题
 * @param contextScope   允许外发的只读上下文范围
 * @param maxToolCalls   单次运行最大工具调用次数（含只读与提案）
 * @param timeoutMillis  单次运行墙钟上限（毫秒）
 * @param maxOutputChars 单次运行输出文本上限（字符，近似 token 预算）
 * @param sessionId      runId；由 AgentGateway 生成，每次提交/重试唯一
 * @param planName       目标训练计划名；空则用最近创建的计划
 * @param conversationId 持久化会话 id；跨轮次/重启稳定，可空表示一次性问答
 * @param history        当前会话在本次提问之前的消息（旧→新），用于多轮上下文
 * @param prebuiltContext 用户已授权并预览过的上下文文本；非空时运行时必须原样使用，不得重建
 * @param imagePath      用户主动附加的单张图片（可空）；只允许在线视觉模型，Pi/离线不读取
 * @param dataGrant      运行级数据授权；为空时按 contextScope 生成最小只读授权
 */
public record AgentRequest(String profileId, String userMessage, ContextScope contextScope,
                           int maxToolCalls, long timeoutMillis, int maxOutputChars,
                           String sessionId, String planName, String conversationId,
                           List<Turn> history, String prebuiltContext,
                           java.nio.file.Path imagePath, AgentDataGrant dataGrant) {

    /** 默认工具调用上限。 */
    public static final int DEFAULT_MAX_TOOL_CALLS = 8;
    /** 默认运行时长上限（毫秒）。 */
    public static final long DEFAULT_TIMEOUT_MILLIS = 60_000L;
    /** 默认输出字符上限。 */
    public static final int DEFAULT_MAX_OUTPUT_CHARS = 6_000;
    /** 默认最多携带的历史轮次（user/assistant 各算一条）。 */
    public static final int DEFAULT_HISTORY_TURNS = 20;
    /** 默认历史总字符预算。 */
    public static final int DEFAULT_HISTORY_CHARS = 4_000;

    /** 一条历史消息：role=user/assistant。 */
    public record Turn(String role, String content) {
        public Turn {
            if (role == null || role.isBlank()) {
                throw new IllegalArgumentException("历史角色不能为空");
            }
            String normalized = role.trim().toLowerCase(java.util.Locale.ROOT);
            if (!"user".equals(normalized) && !"assistant".equals(normalized)
                    && !"system".equals(normalized)) {
                throw new IllegalArgumentException("历史角色只能是 user/assistant/system");
            }
            role = normalized;
            content = content == null ? "" : content;
        }

        public boolean user() {
            return "user".equals(role);
        }
    }

    /**
     * 外发上下文范围。默认不含完整健康数据正文；由用户按类别开启。
     *
     * @param todaySummary     今日摘要（计划/已完成训练/饮食汇总/体重）
     * @param analysisQuery    分析查询能力（不在上下文中预载全部历史，按需调用工具）
     * @param weeklyReview     本周结构化周报
     * @param nutritionTargets 营养目标估计
     */
    public record ContextScope(boolean todaySummary, boolean analysisQuery, boolean weeklyReview,
                               boolean nutritionTargets) {

        /** 全部只读摘要（默认；仍不含 Key/照片/完整健康数据正文）。 */
        public static ContextScope all() {
            return new ContextScope(true, true, true, true);
        }

        /** 不预载任何上下文（只发系统角色与用户问题）。 */
        public static ContextScope none() {
            return new ContextScope(false, false, false, false);
        }
    }

    /** 兼容旧调用（无会话 id/历史/预授权上下文）。 */
    public AgentRequest(String profileId, String userMessage, ContextScope contextScope,
                        int maxToolCalls, long timeoutMillis, int maxOutputChars,
                        String sessionId, String planName) {
        this(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis, maxOutputChars,
                sessionId, planName, null, List.of(), null, null, null);
    }

    public AgentRequest {
        profileId = profileId == null || profileId.isBlank()
                ? Database.DEFAULT_PROFILE_ID : profileId.trim();
        userMessage = userMessage == null ? "" : userMessage.trim();
        contextScope = contextScope == null ? ContextScope.all() : contextScope;
        if (maxToolCalls < 1) {
            throw new IllegalArgumentException("maxToolCalls 必须 >= 1");
        }
        if (timeoutMillis < 1_000L) {
            throw new IllegalArgumentException("timeoutMillis 必须 >= 1000");
        }
        if (maxOutputChars < 500) {
            throw new IllegalArgumentException("maxOutputChars 必须 >= 500");
        }
        sessionId = sessionId == null || sessionId.isBlank() ? null : sessionId.trim();
        planName = planName == null || planName.isBlank() ? null : planName.trim();
        conversationId = conversationId == null || conversationId.isBlank()
                ? null : conversationId.trim();
        List<Turn> copied = new ArrayList<>();
        if (history != null) {
            for (Turn turn : history) {
                if (turn != null) {
                    copied.add(turn);
                }
            }
        }
        history = List.copyOf(copied);
        prebuiltContext = prebuiltContext == null || prebuiltContext.isBlank()
                ? null : prebuiltContext;
        imagePath = imagePath == null ? null : imagePath.toAbsolutePath().normalize();
        dataGrant = dataGrant == null
                ? AgentDataGrant.forContextScope(contextScope, profileId) : dataGrant;
    }

    /** 默认预算的请求。 */
    public static AgentRequest of(String profileId, String userMessage) {
        return new AgentRequest(profileId, userMessage, ContextScope.all(),
                DEFAULT_MAX_TOOL_CALLS, DEFAULT_TIMEOUT_MILLIS, DEFAULT_MAX_OUTPUT_CHARS, null, null);
    }

    /** 指定上下文范围的请求。 */
    public static AgentRequest of(String profileId, String userMessage, ContextScope scope) {
        return new AgentRequest(profileId, userMessage, scope,
                DEFAULT_MAX_TOOL_CALLS, DEFAULT_TIMEOUT_MILLIS, DEFAULT_MAX_OUTPUT_CHARS, null, null);
    }

    /** 复制并附加/清除图片附件。 */
    public AgentRequest withImage(java.nio.file.Path newImagePath) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, sessionId, planName, conversationId, history, prebuiltContext,
                newImagePath, dataGrant);
    }

    /** 复制并设置运行级数据授权。 */
    public AgentRequest withDataGrant(AgentDataGrant newDataGrant) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, sessionId, planName, conversationId, history, prebuiltContext,
                imagePath, newDataGrant);
    }

    /** 复制并指定 runId（null 表示清空，由网关重新生成）。 */
    public AgentRequest withSessionId(String newSessionId) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, newSessionId, planName, conversationId, history, prebuiltContext, imagePath, dataGrant);
    }

    /** 复制并指定计划名。 */
    public AgentRequest withPlanName(String newPlanName) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, sessionId, newPlanName, conversationId, history, prebuiltContext, imagePath, dataGrant);
    }

    /** 复制并调整预算。 */
    public AgentRequest withBudget(int newMaxToolCalls, long newTimeoutMillis, int newMaxOutputChars) {
        return new AgentRequest(profileId, userMessage, contextScope, newMaxToolCalls,
                newTimeoutMillis, newMaxOutputChars, sessionId, planName, conversationId,
                history, prebuiltContext, imagePath, dataGrant);
    }

    /** 复制并指定持久化会话 id。 */
    public AgentRequest withConversationId(String newConversationId) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, sessionId, planName, newConversationId, history, prebuiltContext, imagePath, dataGrant);
    }

    /** 复制并设置历史（旧→新）。 */
    public AgentRequest withHistory(List<Turn> newHistory) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, sessionId, planName, conversationId, newHistory, prebuiltContext, imagePath, dataGrant);
    }

    /** 复制并设置用户已授权的预构建上下文。 */
    public AgentRequest withPrebuiltContext(String newPrebuiltContext) {
        return new AgentRequest(profileId, userMessage, contextScope, maxToolCalls, timeoutMillis,
                maxOutputChars, sessionId, planName, conversationId, history, newPrebuiltContext, imagePath, dataGrant);
    }

    /** 历史是否为空。 */
    public boolean hasHistory() {
        return !history.isEmpty();
    }
}