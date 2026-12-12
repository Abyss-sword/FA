package application.adaptive;

import intelligence.JsonText;
import util.SimpleJson;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 受约束的自适应策略：白名单动作、变化上限、置信要求、护栏、冷却期与评估窗口。
 *
 * <p>本记录只表达策略；真正执行校验在 AdaptiveDecisionService 与 ProposalService 的
 * ProposalSafetyValidator 中。护栏 JSON 解析失败时必须 fail-closed（{@link Guardrails#valid()} false）。</p>
 */
public record AdaptivePolicy(String id, String profileId, String version, String goalType,
                             List<String> allowedActions, String guardrailsJson,
                             double maxChangePerCycle, int minCooldownDays,
                             String requiredConfidence, boolean enabled, String createdAt,
                             int evaluationWindowDays) {

    public static final int DEFAULT_EVALUATION_WINDOW_DAYS = 28;

    /** 兼容 3.3-B 旧构造：评估窗口默认 28 天。 */
    public AdaptivePolicy(String id, String profileId, String version, String goalType,
                          List<String> allowedActions, String guardrailsJson,
                          double maxChangePerCycle, int minCooldownDays,
                          String requiredConfidence, boolean enabled, String createdAt) {
        this(id, profileId, version, goalType, allowedActions, guardrailsJson, maxChangePerCycle,
                minCooldownDays, requiredConfidence, enabled, createdAt, DEFAULT_EVALUATION_WINDOW_DAYS);
    }

    public AdaptivePolicy {
        id = required(id, "policy id");
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        version = version == null || version.isBlank() ? "3.3" : version;
        goalType = goalType == null || goalType.isBlank() ? "STRENGTH"
                : goalType.trim().toUpperCase(Locale.ROOT);
        allowedActions = allowedActions == null || allowedActions.isEmpty()
                ? List.of("COLLECT_MORE_DATA", "WAIT", "REVIEW", "HOLD")
                : List.copyOf(allowedActions.stream().filter(java.util.Objects::nonNull)
                        .map(action -> action.trim().toUpperCase(Locale.ROOT)).toList());
        guardrailsJson = guardrailsJson == null || guardrailsJson.isBlank() ? "{}" : guardrailsJson;
        maxChangePerCycle = Double.isFinite(maxChangePerCycle) ? Math.max(0, maxChangePerCycle) : 0;
        minCooldownDays = Math.max(0, minCooldownDays);
        requiredConfidence = requiredConfidence == null ? "" : requiredConfidence;
        createdAt = createdAt == null ? Instant.now().toString() : createdAt;
        evaluationWindowDays = Math.max(1, evaluationWindowDays);
    }

    public boolean allows(String action) {
        return enabled && action != null
                && allowedActions.contains(action.trim().toUpperCase(Locale.ROOT));
    }

    public ConfidenceLevel minConfidence() {
        return ConfidenceLevel.parse(requiredConfidence);
    }

    /** 解析护栏；JSON 损坏/类型不符返回 invalid（调用方必须拒绝变化动作）。 */
    public Guardrails guardrails() {
        try {
            Object raw = SimpleJson.parse(guardrailsJson);
            if (!(raw instanceof Map<?, ?>)) {
                return Guardrails.invalid();
            }
            Map<String, Object> map = SimpleJson.asObject(raw);
            double maxWeightKg = SimpleJson.number(map, "maxWeightIncreaseKg", 0);
            double maxWeightPct = SimpleJson.number(map, "maxWeightIncreasePct", 0);
            double maxVolumePct = SimpleJson.number(map, "maxWeeklyVolumeIncreasePct", 0);
            int minSessions = (int) Math.round(SimpleJson.number(map, "minEffectiveSessionsForChange", 0));
            int maxMisses = (int) Math.round(SimpleJson.number(map, "maxConsecutiveMisses", 2));
            boolean requireActiveGoal = !Boolean.FALSE.equals(map.get("requireActiveGoal"));
            List<String> painFlags = new ArrayList<>();
            for (Object item : SimpleJson.asArray(map.get("painFlags"))) {
                if (item != null) {
                    painFlags.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
            return new Guardrails(maxWeightKg, maxWeightPct, maxVolumePct, Math.max(0, minSessions),
                    Math.max(1, maxMisses), requireActiveGoal, List.copyOf(painFlags), true);
        } catch (RuntimeException e) {
            return Guardrails.invalid();
        }
    }

    /** 决策审计用策略参数快照（键顺序固定）。 */
    public String policyParamsJson() {
        return JsonText.object()
                .string("policyId", id)
                .string("version", version)
                .field("allowedActions", JsonText.stringArray(allowedActions))
                .number("maxChangePerCycle", maxChangePerCycle)
                .number("minCooldownDays", minCooldownDays)
                .string("requiredConfidence", minConfidence().name())
                .number("evaluationWindowDays", evaluationWindowDays)
                .field("guardrails", guardrailsJson)
                .build();
    }

    /**
     * 护栏快照。
     *
     * @param valid false 表示 JSON 损坏/类型不符，所有改变计划的动作必须拒绝
     */
    public record Guardrails(double maxWeightIncreaseKg, double maxWeightIncreasePct,
                             double maxWeeklyVolumeIncreasePct, int minEffectiveSessionsForChange,
                             int maxConsecutiveMisses, boolean requireActiveGoal,
                             List<String> painFlags, boolean valid) {

        public static Guardrails permissive() {
            return new Guardrails(0, 0, 0, 0, 2, true, List.of(), true);
        }

        public static Guardrails invalid() {
            return new Guardrails(0, 0, 0, Integer.MAX_VALUE, 1, true, List.of(), false);
        }

        public boolean hasPainFlags(List<String> flags) {
            if (flags == null || flags.isEmpty() || painFlags.isEmpty()) {
                return false;
            }
            for (String flag : flags) {
                if (flag != null && painFlags.contains(flag.trim().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " 不能为空");
        return value.trim();
    }
}
