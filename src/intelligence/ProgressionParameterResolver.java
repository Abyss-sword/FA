package intelligence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 个体化进阶参数（3.1）：训练目标、器械最小增量、个体历史、周期阶段与经验共同决定
 * 步长/规则/RIR 门槛；不改变用户处方的组数与次数区间。
 *
 * <p>两条硬约束：</p>
 * <ul>
 *   <li>不因为“高级训练者”身份直接放大加重步长；步长只来自器械/用户显式最小增量或默认值。</li>
 *   <li>缺少 RIR 历史时不强制 RIR（否则会长期卡住），但会显式记录参数来源。</li>
 * </ul>
 */
public final class ProgressionParameterResolver {

    /** 解析后的进阶参数。reasonCodes 只用于审计/展示，不改变引擎决策语义。 */
    public record Parameters(double loadStepKg, ProgressionRule rule, boolean requireRir,
                             String experienceBand, List<String> reasonCodes) {

        public Parameters {
            if (!Double.isFinite(loadStepKg) || loadStepKg < 0) {
                throw new IllegalArgumentException("loadStepKg 必须是非负有限数");
            }
            rule = rule == null ? ProgressionRule.DOUBLE_PROGRESSION : rule;
            experienceBand = experienceBand == null || experienceBand.isBlank()
                    ? "UNKNOWN" : experienceBand.trim();
            reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
        }
    }

    private ProgressionParameterResolver() {
    }

    /** 兼容旧调用（无训练目标/器械/周期/历史信息）。 */
    public static Parameters resolve(String experience, String goal, Double targetRir,
                                     double currentLoadKg, double fallbackStepKg,
                                     ProgressionRule fallbackRule, boolean defaultRequireRir) {
        return resolve(experience, goal, null, null, null, targetRir, currentLoadKg,
                fallbackStepKg, fallbackRule, defaultRequireRir, true, 0);
    }

    /**
     * @param experience          档案经验（BEGINNER/INTERMEDIATE/ADVANCED，可空/小写）
     * @param trainingGoal        训练目标名（HYPERTROPHY/STRENGTH/FAT_LOSS_MAINTAIN_STRENGTH/GENERAL_FITNESS；
     *                            兼容旧参数传营养目标名，仅 STRENGTH 影响规则）
     * @param cyclePhase          周期阶段（可空；DELOAD 时只维持，不自动加重）
     * @param equipment           器械名（可空；只进入证据元数据，不推测步长）
     * @param minimumIncrementKg  器械/用户显式最小负荷增量（kg，可空）
     * @param targetRir           目标 RIR（可空）
     * @param currentLoadKg       当前处方重量（未知传 0）
     * @param fallbackStepKg      调用方默认步长（<=0 时用 2.5）
     * @param fallbackRule        默认规则（可空 → DOUBLE_PROGRESSION）
     * @param defaultRequireRir   无档案/中间水平时的 RIR 门槛默认值
     * @param historyHasRir       最近可比历史是否带 RIR
     * @param comparableSessions  最近可比会话数（仅进入证据元数据）
     */
    public static Parameters resolve(String experience, String trainingGoal, String cyclePhase,
                                     String equipment, Double minimumIncrementKg, Double targetRir,
                                     double currentLoadKg, double fallbackStepKg,
                                     ProgressionRule fallbackRule, boolean defaultRequireRir,
                                     boolean historyHasRir, int comparableSessions) {
        double step = minimumIncrementKg != null
                && Double.isFinite(minimumIncrementKg) && minimumIncrementKg > 0
                ? minimumIncrementKg
                : (Double.isFinite(fallbackStepKg) && fallbackStepKg > 0
                ? fallbackStepKg : AlgorithmVersion.DEFAULT_LOAD_STEP_KG);
        String band = normalize(experience);
        String goal = normalize(trainingGoal);
        String phase = normalize(cyclePhase);
        List<String> reasons = new ArrayList<>();
        boolean requireRir = defaultRequireRir && targetRir != null;

        switch (band) {
            case "BEGINNER" -> {
                reasons.add("PROFILE_EXPERIENCE_BEGINNER");
                // 仅在“没有器械最小增量”时使用保守默认；不会因为经验身份放大步长。
                if ((minimumIncrementKg == null || minimumIncrementKg <= 0)
                        && currentLoadKg > 0 && currentLoadKg < 40) {
                    step = Math.min(step, 1.0);
                    reasons.add("STEP_1KG_SMALL_LOAD");
                }
                requireRir = false;
            }
            case "ADVANCED" -> {
                reasons.add("PROFILE_EXPERIENCE_ADVANCED");
                // C3：高级身份不直接放大步长，步长由器械/用户增量决定。
                reasons.add("STEP_FROM_EQUIPMENT_ONLY");
            }
            case "INTERMEDIATE" -> reasons.add("PROFILE_EXPERIENCE_INTERMEDIATE");
            default -> reasons.add("PROFILE_EXPERIENCE_UNKNOWN");
        }

        ProgressionRule rule = "STRENGTH".equals(goal)
                ? ProgressionRule.LINEAR
                : (fallbackRule == null ? ProgressionRule.DOUBLE_PROGRESSION : fallbackRule);
        if (rule == ProgressionRule.LINEAR) {
            reasons.add("RULE_LINEAR_STRENGTH");
        }
        if ("BEGINNER".equals(band) && rule == ProgressionRule.RIR_GUIDED) {
            rule = ProgressionRule.DOUBLE_PROGRESSION;
            reasons.add("RULE_DOUBLE_PROGRESSION_BEGINNER");
        }
        if ("DELOAD".equals(phase)) {
            rule = ProgressionRule.MANUAL;
            reasons.add("CYCLE_PHASE_DELOAD");
        }
        if ("FAT_LOSS_MAINTAIN_STRENGTH".equals(goal) && targetRir != null) {
            requireRir = true;
            reasons.add("GOAL_FAT_LOSS_MAINTAIN_STRENGTH");
        }
        if (targetRir == null) {
            requireRir = false;
        } else if (!historyHasRir) {
            requireRir = false;
            reasons.add("NO_RIR_HISTORY_REPS_MODE");
        }
        if (!Double.isFinite(step) || step <= 0) {
            step = AlgorithmVersion.DEFAULT_LOAD_STEP_KG;
        }
        reasons.add("PARAM_STEP_" + trim(step));
        reasons.add("PARAM_RULE_" + rule.name());
        reasons.add("PARAM_RIR_REQUIRED_" + requireRir);
        if (equipment != null && !equipment.isBlank()) {
            reasons.add("EQUIPMENT_" + equipment.trim());
        }
        if (minimumIncrementKg != null && minimumIncrementKg > 0) {
            reasons.add("MIN_INCREMENT_" + trim(minimumIncrementKg));
        }
        reasons.add("COMPARABLE_SESSIONS_" + Math.max(0, comparableSessions));
        return new Parameters(step, rule, requireRir, band, reasons);
    }

    private static String trim(double value) {
        String text = String.format(Locale.ROOT, "%.2f", value);
        while (text.contains(".") && (text.endsWith("0") || text.endsWith("."))) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    private static String normalize(String raw) {
        return raw == null || raw.isBlank() ? "UNKNOWN" : raw.trim().toUpperCase(Locale.ROOT);
    }
}
