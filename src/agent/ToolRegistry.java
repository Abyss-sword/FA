package agent;

import application.DomainError;
import intelligence.JsonText;
import storage.AuditStorage;
import util.AppLog;
import util.SimpleJson;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工具注册表：白名单、策略校验、分发与审计的唯一入口。
 *
 * <p>每次调用都会追加 {@code audit_event}：</p>
 * <ul>
 *   <li>策略拒绝：{@code action=POLICY_DENIED}，记录原因码与参数摘要；</li>
 *   <li>通过策略（无论执行成功失败）：{@code action=AGENT_TOOL_CALL}，记录 ok/是否有提案/错误码；</li>
 * </ul>
 *
 * <p>审计只保留工具、时间、参数摘要与结果计数，不保存 API Key、照片内容或完整健康数据；
 * 未注册工具一律拒绝，不存在 execute_sql/read_file/shell/http 等通用能力。</p>
 */
public final class ToolRegistry implements ToolExecutor {

    /**
     * 工具描述（供 UI 展示/未来 Pi JSON Schema 契约复用；模型看到的 schema 不替代服务端校验）。
     *
     * @param name        工具名
     * @param mode        策略模式（ALLOW/NEEDS_CONFIRMATION）
     * @param description 中文说明
     */
    public record ToolSpec(String name, AgentPolicy.Decision mode, String description) {
    }

    /** 内置工具清单（顺序稳定）。 */
    public static final List<ToolSpec> SPECS = List.of(
            new ToolSpec(AgentPolicy.TOOL_TODAY_SUMMARY, AgentPolicy.Decision.ALLOW,
                    "今日训练日程、已完成训练、饮食汇总与最近体重（只读）"),
            new ToolSpec(AgentPolicy.TOOL_ANALYSIS_QUERY, AgentPolicy.Decision.ALLOW,
                    "按动作名查询窗口内可比历史、工作组、训练量与 e1RM（只读）"),
            new ToolSpec(AgentPolicy.TOOL_WEEKLY_REVIEW, AgentPolicy.Decision.ALLOW,
                    "本周结构化周报：计划完成、PR、饮食完整度、体重趋势（只读）"),
            new ToolSpec(AgentPolicy.TOOL_NUTRITION_TARGETS, AgentPolicy.Decision.ALLOW,
                    "基于真实体重/饮食数据的营养目标估计（只读，数据不足时明确标注）"),
            new ToolSpec(AgentPolicy.TOOL_TRAINING_HISTORY, AgentPolicy.Decision.ALLOW,
                    "窗口内已完成训练历史摘要（只读；缺失不补 0）"),
            new ToolSpec(AgentPolicy.TOOL_MUSCLE_VOLUME, AgentPolicy.Decision.ALLOW,
                    "按肌群汇总窗口内工作组与训练量（只读，不做恢复/损伤结论）"),
            new ToolSpec(AgentPolicy.TOOL_DIET_SUMMARY, AgentPolicy.Decision.ALLOW,
                    "窗口内饮食热量/宏量按日汇总，区分完整/部分/估算（只读）"),
            new ToolSpec(AgentPolicy.TOOL_BODY_METRICS, AgentPolicy.Decision.ALLOW,
                    "窗口内体重/体脂/腰围等原始身体记录（只读）"),
            new ToolSpec(AgentPolicy.TOOL_SCHEDULE_QUERY, AgentPolicy.Decision.ALLOW,
                    "未来窗口内日程查询（只读；含状态/版本/计划组数）"),
            new ToolSpec(AgentPolicy.TOOL_MEMORY_SEARCH, AgentPolicy.Decision.ALLOW,
                    "长期记忆结构化检索（来源/置信度/时间；冲突需用户确认）"),
            new ToolSpec(AgentPolicy.TOOL_RUN_SKILL, AgentPolicy.Decision.ALLOW,
                    "版本化 Fitness Skill：训练规划/渐进超负荷/营养分析/周期复盘（只读）"),
            new ToolSpec(AgentPolicy.TOOL_PROFILE_SUMMARY, AgentPolicy.Decision.ALLOW,
                    "Fitness Profile/目标摘要（只读；缺失字段保持未知）"),
            new ToolSpec(AgentPolicy.TOOL_ADAPTIVE_STATUS, AgentPolicy.Decision.ALLOW,
                    "自适应目标进度/策略/最近决策与结果评价（只读；不修改计划）"),
            new ToolSpec(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, AgentPolicy.Decision.NEEDS_CONFIRMATION,
                    "创建未来日程重量调整提案；只进入待确认，不修改日程"));

    private static final int AUDIT_ARG_CAP = 400;

    private final AgentPolicy policy;
    private final AuditStorage auditStorage;
    private final AgentTools tools;

    /** 生产构造。 */
    public ToolRegistry() {
        this(new AgentPolicy(), new AuditStorage(), new AgentTools());
    }

    /** 测试/替换构造。 */
    public ToolRegistry(AgentPolicy policy, AuditStorage auditStorage, AgentTools tools) {
        this.policy = policy == null ? new AgentPolicy() : policy;
        this.auditStorage = auditStorage == null ? new AuditStorage() : auditStorage;
        this.tools = tools == null ? new AgentTools() : tools;
    }

    /** 直接调用（无会话上下文；仅供测试/内部只读使用，生产走 {@link AgentGateway}）。 */
    @Override
    public ToolResult invoke(String sessionId, String toolName, String argsJson) {
        return invoke(sessionId, AgentToolContext.defaults(), toolName, argsJson);
    }

    /**
     * 带档案/计划上下文的工具调用。
     *
     * @param sessionId 会话 id（写入审计 request_id；context 中的档案/计划由网关补齐）
     */
    public ToolResult invoke(String sessionId, AgentToolContext context, String toolName,
                             String argsJson) {
        String name = toolName == null ? "" : toolName.trim();
        AgentToolContext effective = context == null ? AgentToolContext.defaults() : context;
        AgentPolicy.Authorization authorization = policy.authorize(name, argsJson);
        if (!authorization.allowed()) {
            util.AppLog.warn("工具授权拒绝: " + name + " reason=" + authorization.reasonCode()
                    + " args=" + summarizeArgs(argsJson));
            audit(sessionId, "POLICY_DENIED", name, summarizeArgs(argsJson),
                    JsonText.object()
                            .string("reasonCode", authorization.reasonCode())
                            .string("decision", authorization.decision().name())
                            .build());
            String errorCode = AgentPolicy.REASON_UNKNOWN_TOOL.equals(authorization.reasonCode())
                    ? "FORBIDDEN"
                    : AgentPolicy.REASON_INVALID_ARGUMENT.equals(authorization.reasonCode())
                    ? "INVALID_ARGUMENT" : "FORBIDDEN";
            return ToolResult.error(name, errorCode, authorization.reasonCode());
        }
        ToolResult result;
        try {
            result = dispatch(name, effective, argsJson);
        } catch (DomainError domainError) {
            result = ToolResult.error(name, mapDomainCode(domainError.getCode()),
                    domainError.getMessage() == null ? "工具执行失败" : domainError.getMessage());
        } catch (IllegalArgumentException invalid) {
            result = ToolResult.error(name, "INVALID_ARGUMENT",
                    invalid.getMessage() == null ? "参数非法" : invalid.getMessage());
        } catch (RuntimeException failure) {
            AppLog.warn("Agent 工具执行失败：" + name + " - " + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage());
            result = ToolResult.error(name, "INTERNAL", "工具执行失败（已记录本地日志）");
        }
        if (result.ok() && effective.dataGrant() != null) {
            String violation = effective.dataGrant().validateResult(name, result.payloadJson());
            if (violation != null) {
                audit(sessionId, "TOOL_RESULT_DENIED", name, summarizeArgs(argsJson),
                        JsonText.object().string("reason", violation).build());
                result = ToolResult.error(name, "TOOL_RESULT_OUT_OF_GRANT", violation);
            }
        }
        audit(sessionId, "AGENT_TOOL_CALL", name, summarizeArgs(argsJson), resultSummary(result));
        return result;
    }

    /** 策略授权（供网关/UI 预检）。 */
    public AgentPolicy.Authorization authorize(String toolName, String argsJson) {
        return policy.authorize(toolName, argsJson);
    }

    /** 内置工具清单。 */
    public List<ToolSpec> tools() {
        return SPECS;
    }

    /** 工具清单 JSON（UI/Pi 契约展示用）。 */
    public String describeToolsJson() {
        List<String> items = SPECS.stream()
                .map(spec -> JsonText.object()
                        .string("name", spec.name())
                        .string("mode", spec.mode().name())
                        .string("description", spec.description())
                        .build())
                .toList();
        return AgentJson.array(items);
    }

    /** 读取训练计划（运行时用于离线文本生成；只读）。 */
    public model.TrainingPlan loadPlan(String planName, boolean includeSessions) {
        return tools.loadPlan(planName, includeSessions);
    }

    private ToolResult dispatch(String name, AgentToolContext context, String argsJson) {
        return switch (name) {
            case AgentPolicy.TOOL_TODAY_SUMMARY -> tools.todaySummary(context, argsJson);
            case AgentPolicy.TOOL_ANALYSIS_QUERY -> tools.analysisQuery(context, argsJson);
            case AgentPolicy.TOOL_WEEKLY_REVIEW -> tools.weeklyReview(context, argsJson);
            case AgentPolicy.TOOL_NUTRITION_TARGETS -> tools.nutritionTargets(context, argsJson);
            case AgentPolicy.TOOL_TRAINING_HISTORY -> tools.trainingHistory(context, argsJson);
            case AgentPolicy.TOOL_MUSCLE_VOLUME -> tools.muscleVolume(context, argsJson);
            case AgentPolicy.TOOL_DIET_SUMMARY -> tools.dietSummary(context, argsJson);
            case AgentPolicy.TOOL_BODY_METRICS -> tools.bodyMetrics(context, argsJson);
            case AgentPolicy.TOOL_SCHEDULE_QUERY -> tools.scheduleQuery(context, argsJson);
            case AgentPolicy.TOOL_MEMORY_SEARCH -> tools.memorySearch(context, argsJson);
            case AgentPolicy.TOOL_RUN_SKILL -> tools.runSkill(context, argsJson);
            case AgentPolicy.TOOL_PROFILE_SUMMARY -> tools.profileSummary(context, argsJson);
            case AgentPolicy.TOOL_ADAPTIVE_STATUS -> tools.adaptiveStatus(context, argsJson);
            case AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT ->
                    tools.proposeScheduleWeightAdjustment(context, argsJson);
            default -> throw new IllegalArgumentException("未注册工具：" + name);
        };
    }

    private void audit(String sessionId, String action, String toolName, String argsSummary,
                       String afterJson) {
        try {
            auditStorage.append(new AuditStorage.AuditEvent(UUID.randomUUID().toString(),
                    Instant.now().toString(), "agent", action, "agent_tool", toolName,
                    argsSummary, afterJson, null, sessionId));
        } catch (RuntimeException e) {
            // 审计失败不能反向阻断只读工具；但会写本地日志便于排查
            AppLog.error("写入 Agent 工具审计失败：" + toolName, e);
        }
    }

    private static String summarizeArgs(String argsJson) {
        String text = argsJson == null ? "" : argsJson.trim();
        if (text.isEmpty()) {
            return "{}";
        }
        return text.length() <= AUDIT_ARG_CAP ? text : text.substring(0, AUDIT_ARG_CAP) + "…";
    }

    private static String resultSummary(ToolResult result) {
        String proposalId = null;
        if (result.payloadJson() != null) {
            try {
                Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(result.payloadJson()));
                Map<String, Object> data = SimpleJson.asObject(payload.get("data"));
                String candidate = SimpleJson.string(data, "proposalId");
                proposalId = candidate == null || candidate.isBlank() ? null : candidate;
            } catch (IllegalArgumentException ignored) {
                // 负载不可解析时只记录 ok/错误码
            }
        }
        return JsonText.object()
                .bool("ok", result.ok())
                .bool("needsConfirmation", result.needsConfirmation())
                .string("errorCode", result.errorCode())
                .string("proposalId", proposalId)
                .build();
    }

    private static String mapDomainCode(DomainError.Code code) {
        return switch (code) {
            case NOT_FOUND -> "NOT_FOUND";
            case CONFLICT -> "STALE_REVISION";
            case INVALID -> "INVALID_ARGUMENT";
            case INTERNAL -> "INTERNAL";
        };
    }
}