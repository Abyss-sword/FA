package agent;

import util.SimpleJson;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Agent 工具策略（§6.5、§6.6、E2E-10）：Java 侧硬约束，不依赖模型提示词。
 *
 * <p>规则：</p>
 * <ul>
 *   <li><b>READ</b>：只读工具可在当前授权范围直接执行；</li>
 *   <li><b>PROPOSE</b>：写操作只允许创建提案（{@code AWAITING_CONFIRMATION}），必须由用户确认后
 *       由 {@code ProposalService} 应用；</li>
 *   <li><b>DENY</b>：未知工具、shell/文件/URL/HTTP/SQL、直接写计划或训练记录、AI 自行确认提案
 *       一律拒绝，并写审计。</li>
 * </ul>
 *
 * <p>参数同样做服务端校验：只允许各工具的显式参数，键名/值中出现 path/file/url/http/shell/sql
 * 等系统能力痕迹时直接 DENY（模型看到的 schema 不能替代这里的校验）。</p>
 */
public final class AgentPolicy {

    /** 只读工具：今日摘要。 */
    public static final String TOOL_TODAY_SUMMARY = "today_summary";
    /** 只读工具：分析查询。 */
    public static final String TOOL_ANALYSIS_QUERY = "analysis_query";
    /** 只读工具：本周回顾。 */
    public static final String TOOL_WEEKLY_REVIEW = "weekly_review";
    /** 只读工具：营养目标。 */
    public static final String TOOL_NUTRITION_TARGETS = "nutrition_targets";
    /** 提案工具：未来日程重量调整（只创建提案，不应用）。 */
    public static final String TOOL_PROPOSE_SCHEDULE_WEIGHT = "propose_schedule_weight_adjustment";

    /** 训练历史（只读）。 */
    public static final String TOOL_TRAINING_HISTORY = "training_history";
    /** 肌群训练剂量（只读）。 */
    public static final String TOOL_MUSCLE_VOLUME = "muscle_volume";
    /** 饮食汇总（只读）。 */
    public static final String TOOL_DIET_SUMMARY = "diet_summary";
    /** 身体指标（只读）。 */
    public static final String TOOL_BODY_METRICS = "body_metrics";
    /** 未来日程查询（只读）。 */
    public static final String TOOL_SCHEDULE_QUERY = "schedule_query";
    /** 长期记忆检索（只读，用户可管理）。 */
    public static final String TOOL_MEMORY_SEARCH = "memory_search";
    /** 版本化 Fitness Skill 执行（只读）。 */
    public static final String TOOL_RUN_SKILL = "run_skill";
    /** Fitness Profile/目标（只读）。 */
    public static final String TOOL_PROFILE_SUMMARY = "profile_summary";
    /** 自适应目标/决策/结果查询（只读）。 */
    public static final String TOOL_ADAPTIVE_STATUS = "adaptive_status";

    /** 只读工具白名单（顺序稳定，供 UI/后续 Pi 契约复用）。 */
    public static final List<String> READ_TOOLS = List.of(TOOL_TODAY_SUMMARY, TOOL_ANALYSIS_QUERY,
            TOOL_WEEKLY_REVIEW, TOOL_NUTRITION_TARGETS, TOOL_TRAINING_HISTORY,
            TOOL_MUSCLE_VOLUME, TOOL_DIET_SUMMARY, TOOL_BODY_METRICS, TOOL_SCHEDULE_QUERY,
            TOOL_MEMORY_SEARCH, TOOL_RUN_SKILL, TOOL_PROFILE_SUMMARY, TOOL_ADAPTIVE_STATUS);

    /** 提案工具白名单。 */
    public static final List<String> PROPOSE_TOOLS = List.of(TOOL_PROPOSE_SCHEDULE_WEIGHT);

    /** 策略结论。 */
    public enum Decision {
        /** 可直接执行（只读）。 */
        ALLOW,
        /** 仅创建待用户确认的提案，不得直接应用。 */
        NEEDS_CONFIRMATION,
        /** 拒绝执行。 */
        DENY
    }

    /**
     * 一次授权结论。
     *
     * @param decision   结论
     * @param reasonCode 稳定原因码（审计/测试/UI 本地化）
     */
    public record Authorization(Decision decision, String reasonCode) {

        public Authorization {
            decision = decision == null ? Decision.DENY : decision;
            reasonCode = reasonCode == null || reasonCode.isBlank() ? "UNKNOWN" : reasonCode.trim();
        }

        public boolean allowed() {
            return decision != Decision.DENY;
        }

        static Authorization allow() {
            return new Authorization(Decision.ALLOW, "READ_ALLOWED");
        }

        static Authorization propose() {
            return new Authorization(Decision.NEEDS_CONFIRMATION,
                    "PROPOSAL_REQUIRES_USER_CONFIRMATION");
        }

        static Authorization deny(String reasonCode) {
            return new Authorization(Decision.DENY, reasonCode);
        }
    }

    /** 原因码常量（测试/审计引用）。 */
    public static final String REASON_UNKNOWN_TOOL = "UNKNOWN_TOOL";
    public static final String REASON_FORBIDDEN_ARGUMENT = "FORBIDDEN_ARGUMENT";
    public static final String REASON_UNKNOWN_ARGUMENT = "UNKNOWN_ARGUMENT";
    public static final String REASON_INVALID_ARGUMENT = "INVALID_ARGUMENT";
    public static final String REASON_AI_CANNOT_CONFIRM = "AI_CANNOT_CONFIRM";

    /** 系统能力痕迹（键名或值出现即拒绝）。 */
    private static final List<String> FORBIDDEN_TOKENS = List.of(
            "sql", "shell", "cmd", "powershell", "exec", "command", "file", "path", "dir",
            "url", "http", "https", "ftp", "endpoint", "apikey", "api_key", "secret",
            "password", "token", "photo", "attachment", "vault");

    /** 各工具允许的参数名（additionalProperties=false 的服务端等价物）。 */
    private static final Map<String, Set<String>> ALLOWED_ARGS = Map.ofEntries(
            Map.entry(TOOL_TODAY_SUMMARY, Set.of("date", "planName")),
            Map.entry(TOOL_ANALYSIS_QUERY, Set.of("exerciseName", "windowDays", "metric", "planName")),
            Map.entry(TOOL_WEEKLY_REVIEW, Set.of("basis", "referenceDate", "planName")),
            Map.entry(TOOL_NUTRITION_TARGETS, Set.of("asOfDate")),
            Map.entry(TOOL_TRAINING_HISTORY, Set.of("planName", "from", "to", "limit")),
            Map.entry(TOOL_MUSCLE_VOLUME, Set.of("planName", "windowDays", "asOfDate")),
            Map.entry(TOOL_DIET_SUMMARY, Set.of("from", "to")),
            Map.entry(TOOL_BODY_METRICS, Set.of("from", "to")),
            Map.entry(TOOL_SCHEDULE_QUERY, Set.of("planName", "from", "to")),
            Map.entry(TOOL_MEMORY_SEARCH, Set.of("query", "category", "limit")),
            Map.entry(TOOL_RUN_SKILL, Set.of("skillId", "payload")),
            Map.entry(TOOL_PROFILE_SUMMARY, Set.of()),
            Map.entry(TOOL_ADAPTIVE_STATUS, Set.of("goalId", "limit", "planName")),
            Map.entry(TOOL_PROPOSE_SCHEDULE_WEIGHT, Set.of("workoutUuid", "exerciseName",
                    "fromWeightKg", "toWeightKg", "expectedRevision", "recommendationId")));

    /**
     * 授权一次工具调用。
     *
     * @param toolName 工具名（大小写不敏感，统一转小写比较）
     * @param args     参数（null 视为空对象）
     */
    public Authorization authorize(String toolName, Map<String, Object> args) {
        String name = normalize(toolName);
        if (name.isEmpty()) {
            return Authorization.deny(REASON_UNKNOWN_TOOL);
        }
        if (name.contains("confirm") || name.contains("approve") || name.contains("apply")
                || name.contains("accept") || name.contains("commit")) {
            // §6.6：禁止 Agent 自行确认/应用提案；这类工具根本不存在。
            return Authorization.deny(REASON_AI_CANNOT_CONFIRM);
        }
        Map<String, Object> effective = args == null ? Map.of() : args;
        String forbidden = firstForbidden(argsOrEmpty(effective));
        if (forbidden != null) {
            return Authorization.deny(REASON_FORBIDDEN_ARGUMENT);
        }
        if (READ_TOOLS.contains(name)) {
            String problem = validateReadArgs(name, effective);
            return problem == null ? Authorization.allow()
                    : Authorization.deny(problem);
        }
        if (TOOL_PROPOSE_SCHEDULE_WEIGHT.equals(name)) {
            String problem = validateProposalArgs(effective);
            return problem == null ? Authorization.propose()
                    : Authorization.deny(problem);
        }
        return Authorization.deny(REASON_UNKNOWN_TOOL);
    }

    /** 字符串参数版本：解析失败按 INVALID_ARGUMENT 拒绝，不吞异常。 */
    public Authorization authorize(String toolName, String argsJson) {
        String text = argsJson == null ? "" : argsJson.trim();
        if (text.isEmpty()) {
            return authorize(toolName, Map.of());
        }
        try {
            Object parsed = SimpleJson.parse(text);
            if (!(parsed instanceof Map<?, ?>)) {
                return Authorization.deny(REASON_INVALID_ARGUMENT);
            }
            return authorize(toolName, SimpleJson.asObject(parsed));
        } catch (IllegalArgumentException e) {
            return Authorization.deny(REASON_INVALID_ARGUMENT);
        }
    }

    /** 工具是否在任一白名单中（大小写敏感，便于注册表校验）。 */
    public boolean isKnownTool(String toolName) {
        return READ_TOOLS.contains(toolName) || PROPOSE_TOOLS.contains(toolName);
    }

    private static String validateReadArgs(String toolName, Map<String, Object> args) {
        Set<String> allowed = ALLOWED_ARGS.getOrDefault(toolName, Set.of());
        for (String key : args.keySet()) {
            if (!allowed.contains(key)) {
                return REASON_UNKNOWN_ARGUMENT;
            }
        }
        if (TOOL_ANALYSIS_QUERY.equals(toolName)) {
            String exercise = stringArg(args, "exerciseName");
            if (exercise == null || exercise.isBlank() || exercise.length() > 128) {
                return REASON_INVALID_ARGUMENT;
            }
            Integer windowDays = intArg(args, "windowDays");
            if (args.containsKey("windowDays") && (windowDays == null || windowDays < 7 || windowDays > 365)) {
                return REASON_INVALID_ARGUMENT;
            }
            String metric = stringArg(args, "metric");
            if (metric != null && !metric.isBlank() && !validAnalysisMetric(metric)) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_WEEKLY_REVIEW.equals(toolName)) {
            String basis = stringArg(args, "basis");
            if (basis != null && !basis.isBlank()
                    && !List.of("NATURAL_WEEK", "ROLLING_7D").contains(basis)) {
                return REASON_INVALID_ARGUMENT;
            }
            if (args.containsKey("referenceDate") && parseDate(stringArg(args, "referenceDate")) == null) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_TODAY_SUMMARY.equals(toolName)) {
            if (args.containsKey("date") && parseDate(stringArg(args, "date")) == null) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_NUTRITION_TARGETS.equals(toolName)) {
            if (args.containsKey("asOfDate") && parseDate(stringArg(args, "asOfDate")) == null) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_TRAINING_HISTORY.equals(toolName)) {
            if (!validRangeAndLimit(args)) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_MUSCLE_VOLUME.equals(toolName)) {
            Integer windowDays = intArg(args, "windowDays");
            if (args.containsKey("windowDays")
                    && (windowDays == null || windowDays < 7 || windowDays > 365)) {
                return REASON_INVALID_ARGUMENT;
            }
            if (args.containsKey("asOfDate") && parseDate(stringArg(args, "asOfDate")) == null) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_DIET_SUMMARY.equals(toolName) || TOOL_BODY_METRICS.equals(toolName)
                || TOOL_SCHEDULE_QUERY.equals(toolName)) {
            if (!validRange(args)) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_MEMORY_SEARCH.equals(toolName)) {
            String query = stringArg(args, "query");
            if (query != null && query.length() > 100) {
                return REASON_INVALID_ARGUMENT;
            }
            String category = stringArg(args, "category");
            if (category != null && !category.isBlank()
                    && !List.of("PROFILE", "GOAL", "PREFERENCE", "EPISODIC", "SEMANTIC",
                            "PROCEDURAL", "DECISION").contains(category)) {
                return REASON_INVALID_ARGUMENT;
            }
            Integer limit = intArg(args, "limit");
            if (args.containsKey("limit") && (limit == null || limit < 1 || limit > 20)) {
                return REASON_INVALID_ARGUMENT;
            }
        } else if (TOOL_RUN_SKILL.equals(toolName)) {
            String skillId = stringArg(args, "skillId");
            if (skillId == null || skillId.isBlank() || skillId.length() > 40) {
                return REASON_INVALID_ARGUMENT;
            }
        }
        return null;
    }

    private static boolean validRange(Map<String, Object> args) {
        String from = stringArg(args, "from");
        String to = stringArg(args, "to");
        LocalDate fromDate = from == null || from.isBlank() ? null : parseDate(from);
        LocalDate toDate = to == null || to.isBlank() ? null : parseDate(to);
        if (args.containsKey("from") && fromDate == null) {
            return false;
        }
        if (args.containsKey("to") && toDate == null) {
            return false;
        }
        return fromDate == null || toDate == null || !fromDate.isAfter(toDate);
    }

    private static boolean validRangeAndLimit(Map<String, Object> args) {
        if (!validRange(args)) {
            return false;
        }
        Integer limit = intArg(args, "limit");
        return !args.containsKey("limit") || (limit != null && limit >= 1 && limit <= 50);
    }

    private static boolean validAnalysisMetric(String raw) {
        String metric = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (metric) {
            case "E1RM" -> true;
            case "REPS_AT_LOAD", "REPS", "REPSATLOAD" -> true;
            case "WORK_SETS", "WORKINGSETS", "WORKING_SETS", "WORKSETS", "VOLUME" -> true;
            default -> false;
        };
    }

    private static String validateProposalArgs(Map<String, Object> args) {
        Set<String> allowed = ALLOWED_ARGS.get(TOOL_PROPOSE_SCHEDULE_WEIGHT);
        for (String key : args.keySet()) {
            if (!allowed.contains(key)) {
                return REASON_UNKNOWN_ARGUMENT;
            }
        }
        String workoutUuid = stringArg(args, "workoutUuid");
        String exerciseName = stringArg(args, "exerciseName");
        Double fromWeightKg = doubleArg(args, "fromWeightKg");
        Double toWeightKg = doubleArg(args, "toWeightKg");
        Long expectedRevision = longArg(args, "expectedRevision");
        if (workoutUuid == null || workoutUuid.isBlank() || workoutUuid.length() > 64) {
            return REASON_INVALID_ARGUMENT;
        }
        if (exerciseName == null || exerciseName.isBlank() || exerciseName.length() > 128) {
            return REASON_INVALID_ARGUMENT;
        }
        if (fromWeightKg == null || !Double.isFinite(fromWeightKg) || fromWeightKg < 0
                || fromWeightKg > 1000) {
            return REASON_INVALID_ARGUMENT;
        }
        if (toWeightKg == null || !Double.isFinite(toWeightKg) || toWeightKg <= 0
                || toWeightKg > 1000) {
            return REASON_INVALID_ARGUMENT;
        }
        if (expectedRevision == null || expectedRevision < 1) {
            return REASON_INVALID_ARGUMENT;
        }
        return null;
    }

    private static String firstForbidden(Map<String, Object> args) {
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.ROOT);
            for (String token : FORBIDDEN_TOKENS) {
                if (key.contains(token)) {
                    return key;
                }
            }
            if (entry.getValue() instanceof String value) {
                String lower = value.toLowerCase(Locale.ROOT);
                if (lower.contains("://") || lower.startsWith("file:")
                        || value.indexOf((char) 92) >= 0
                        || lower.contains("select ") || lower.contains("insert into")
                        || lower.contains("drop table")) {
                    return key;
                }
            }
        }
        return null;
    }

    private static Map<String, Object> argsOrEmpty(Map<String, Object> args) {
        return args == null ? Map.of() : args;
    }

    private static String normalize(String toolName) {
        return toolName == null ? "" : toolName.trim().toLowerCase(Locale.ROOT);
    }

    private static String stringArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static Integer intArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                double parsed = Double.parseDouble(text.trim());
                if (parsed == Math.rint(parsed) && parsed >= Integer.MIN_VALUE
                        && parsed <= Integer.MAX_VALUE) {
                    return (int) parsed;
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return null;
    }

    private static Long longArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Double doubleArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static java.time.LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(text.trim());
        } catch (java.time.format.DateTimeParseException ignored) {
            return null;
        }
    }
}
