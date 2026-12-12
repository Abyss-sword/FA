package service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import model.IntensityZone;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import util.LanguageManager;

/**
 * 训练强度计算服务。
 *
 * <p>强度统一用“相对负荷 × RPE 调整因子”表示：
 * <ol>
 *   <li>用 Epley 公式估算每组 1RM：{@code e1RM = weight × (1 + reps / 30)}</li>
 *   <li>取该动作在计划历史中的<b>最佳估算 1RM</b> 作为参考基准（reference1RM）；</li>
 *   <li>相对负荷 = weight / reference1RM，反映这一组相对个人历史最佳水平的百分比；</li>
 *   <li>单组强度 = 相对负荷 × RPE 调整因子；</li>
 *   <li>会话/计划强度 = 以次数为权重的加权平均。</li>
 * </ol>
 *
 * <p>与旧实现的关键区别：旧实现直接用 {@code weight / 本组估算1RM}，重量被约掉，
 * 40kg 和 200kg 做同样的次数/ RPE 会得到完全相同的“强度”，导致“高强度日”
 * 与评分阈值只由次数和 RPE 决定。现在必须有历史参考 1RM，重量才会真正影响强度：
 * 同一动作做 100kg×10 的强度高于 80kg×10。
 *
 * <p>注意：参考 1RM 使用整份计划的历史最佳值（含当前会话），用于展示、评分与风险判断；
 * 进度分析不使用本类的强度变化，而是直接比较各动作 e1RM 的趋势（见 {@link ProgressAnalyzer}）。
 *
 * <p>强度分类（相对负荷 × RPE 因子）：
 * <ul>
 *   <li>轻度 Light：&lt; 0.60</li>
 *   <li>中度 Medium：0.60 – 0.75</li>
 *   <li>重度 Heavy：≥ 0.75</li>
 * </ul>
 */
public class IntensityCalculator {

    /** Epley 公式常数：1RM = weight × (1 + reps / 30)。 */
    private static final double EPLEY_CONSTANT = 30.0;

    /** 轻度强度阈值。 */
    private static final double LIGHT_THRESHOLD = 0.60;

    /** 中度强度阈值。 */
    private static final double MODERATE_THRESHOLD = 0.75;

    /**
     * 计算训练计划的强度等级。
     *
     * @param plan 训练计划
     * @return 强度等级（LIGHT/MEDIUM/HEAVY）；无有效负重数据时返回 LIGHT
     */
    public IntensityZone calculatePlanIntensity(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return IntensityZone.LIGHT;
        }
        return classifyIntensity(calculateAveragePlanIntensity(plan));
    }

    /**
     * 计算训练计划的平均强度（会话强度按有数据的会话平均）。
     *
     * @param plan 训练计划
     * @return 平均强度（0.0-1.0），无有效负重数据时返回 0.0
     */
    public double calculateAveragePlanIntensity(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return 0.0;
        }
        Map<String, Double> reference1RMs = calculateReference1RMs(plan);
        return plan.getSessions().stream()
                .mapToDouble(session -> calculateSessionIntensity(session, reference1RMs))
                .filter(intensity -> intensity > 0.0)
                .average()
                .orElse(0.0);
    }

    /**
     * 计算单个训练会话的强度（使用计划内各动作的历史参考 1RM）。
     *
     * @param plan 训练计划（用于提供参考 1RM）
     * @param session 训练会话
     * @return 会话强度（0.0-1.0），无有效负重数据时返回 0.0
     */
    public double calculateSessionIntensity(TrainingPlan plan, TrainingSession session) {
        if (plan == null) {
            return calculateSessionIntensity(session);
        }
        return calculateSessionIntensity(session, calculateReference1RMs(plan));
    }

    /**
     * 计算单个训练会话的强度（无计划上下文时的兼容入口）。
     *
     * <p>没有历史参考 1RM 时只能退化为“本组估算 1RM”为基准，此时强度只取决于次数与 RPE，
     * 无法反映绝对重量差异。新代码请优先使用 {@link #calculateSessionIntensity(TrainingPlan, TrainingSession)}。
     *
     * @param session 训练会话
     * @return 会话强度（0.0-1.0）
     * @deprecated 使用 {@link #calculateSessionIntensity(TrainingPlan, TrainingSession)}
     */
    @Deprecated
    public double calculateSessionIntensity(TrainingSession session) {
        if (session == null || session.getRecords().isEmpty()) {
            return 0.0;
        }
        return calculateSessionIntensity(session, Map.of());
    }

    private double calculateSessionIntensity(TrainingSession session, Map<String, Double> reference1RMs) {
        if (session == null || session.getRecords().isEmpty()) {
            return 0.0;
        }
        double totalWeightedIntensity = 0.0;
        int totalReps = 0;
        for (TrainingRecord record : session.getRecords()) {
            double reference1RM = reference1RMs.getOrDefault(exerciseKey(record), 0.0);
            for (TrainingSet set : record.getSets()) {
                if (set.getWeight() <= 0) {
                    continue;
                }
                double setIntensity = calculateSetIntensity(
                        set.getWeight(), set.getReps(), record.getRpe(), reference1RM);
                totalWeightedIntensity += setIntensity * set.getReps();
                totalReps += set.getReps();
            }
        }
        if (totalReps == 0) {
            return 0.0;
        }
        return totalWeightedIntensity / totalReps;
    }

    /**
     * 计算各动作的参考 1RM：取该动作历史所有组中 Epley 估算 1RM 的最大值。
     *
     * @param plan 训练计划
     * @return 动作名 → 参考 1RM（kg）；无负重数据的动作为 0
     */
    public Map<String, Double> calculateReference1RMs(TrainingPlan plan) {
        Map<String, Double> references = new HashMap<>();
        if (plan == null) {
            return references;
        }
        for (TrainingSession session : plan.getSessions()) {
            for (TrainingRecord record : session.getRecords()) {
                String key = exerciseKey(record);
                for (TrainingSet set : record.getSets()) {
                    if (set.getWeight() <= 0 || set.getReps() <= 0) {
                        continue;
                    }
                    double estimated = estimate1RM(set.getWeight(), set.getReps());
                    if (estimated > references.getOrDefault(key, 0.0)) {
                        references.put(key, estimated);
                    }
                }
            }
        }
        return references;
    }

    /**
     * 计算单组训练强度（相对参考 1RM）。
     *
     * @param weight 重量（kg）
     * @param reps 次数
     * @param rpe 主观疲劳度（0-10）
     * @param reference1RM 该动作的参考 1RM（kg）；&le;0 时退化为本组估算 1RM
     * @return 单组强度（0.0-1.0 区间内）
     */
    public double calculateSetIntensity(double weight, int reps, double rpe, double reference1RM) {
        if (weight <= 0 || reps <= 0) {
            return 0.0;
        }
        double reference = reference1RM > 0 ? reference1RM : estimate1RM(weight, reps);
        double relativeLoad = weight / reference;
        // 理论上参考 1RM 为历史最大 e1RM，不会小于本组重量；防御性截断到 100%
        if (relativeLoad > 1.0) {
            relativeLoad = 1.0;
        }
        return relativeLoad * getRpeAdjustmentFactor(rpe);
    }

    /**
     * 计算单组训练强度（无参考 1RM 的兼容入口）。
     *
     * @param weight 重量（kg）
     * @param reps 次数
     * @param rpe 主观疲劳度（0-10）
     * @return 单组强度
     * @deprecated 使用 {@link #calculateSetIntensity(double, int, double, double)}
     */
    @Deprecated
    public double calculateSetIntensity(double weight, int reps, double rpe) {
        return calculateSetIntensity(weight, reps, rpe, estimate1RM(weight, reps));
    }

    /**
     * 使用 Epley 公式估算 1RM：{@code 1RM = weight × (1 + reps / 30)}。
     *
     * @param weight 训练重量（kg）
     * @param reps 重复次数
     * @return 估算的 1RM（kg）；参数非法时返回 0
     */
    public double estimate1RM(double weight, int reps) {
        if (weight <= 0 || reps <= 0) {
            return 0.0;
        }
        return weight * (1.0 + reps / EPLEY_CONSTANT);
    }

    /**
     * 根据 RPE 获取强度调整因子（RPE 越高，说明实际努力越接近极限）。
     *
     * <p>映射：RPE≥9.5→1.00，9.0→0.95，8.5→0.92，8.0→0.88，7.0→0.82，
     * 6.0→0.75，≤5.0→0.65，中间值线性插值。
     *
     * @param rpe 主观疲劳度
     * @return 调整因子（0.65-1.00）
     */
    public double getRpeAdjustmentFactor(double rpe) {
        if (rpe >= 9.5) {
            return 1.00;
        } else if (rpe >= 9.0) {
            return 0.95 + (rpe - 9.0) * (1.00 - 0.95) / 0.5;
        } else if (rpe >= 8.5) {
            return 0.92 + (rpe - 8.5) * (0.95 - 0.92) / 0.5;
        } else if (rpe >= 8.0) {
            return 0.88 + (rpe - 8.0) * (0.92 - 0.88) / 0.5;
        } else if (rpe >= 7.0) {
            return 0.82 + (rpe - 7.0) * (0.88 - 0.82) / 1.0;
        } else if (rpe >= 6.0) {
            return 0.75 + (rpe - 6.0) * (0.82 - 0.75) / 1.0;
        } else if (rpe >= 5.0) {
            return 0.65 + (rpe - 5.0) * (0.75 - 0.65) / 1.0;
        }
        return 0.65;
    }

    private IntensityZone classifyIntensity(double intensity) {
        if (intensity < LIGHT_THRESHOLD) {
            return IntensityZone.LIGHT;
        } else if (intensity < MODERATE_THRESHOLD) {
            return IntensityZone.MEDIUM;
        }
        return IntensityZone.HEAVY;
    }

    private String exerciseKey(TrainingRecord record) {
        return record.getExercise() == null ? "" : record.getExercise().getName();
    }

    /**
     * 生成详细的强度分析报告（含参考 1RM、相对负荷与单组强度）。
     *
     * @param plan 训练计划
     * @return 报告文本；无数据时返回提示文案
     */
    public String generateDetailedIntensityReport(TrainingPlan plan) {
        LanguageManager langManager = LanguageManager.getInstance();
        if (plan == null || plan.getSessions().isEmpty()) {
            return langManager.getString("report.no.data.intensity");
        }

        Map<String, Double> reference1RMs = calculateReference1RMs(plan);
        StringBuilder sb = new StringBuilder();
        sb.append("╔═══════════════════════════════════════════════════════════╗\n");
        sb.append("║           ").append(langManager.getString("report.title.intensity"))
                .append("                              ║\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.plan.name.label")).append(" ")
                .append(plan.getName()).append("\n");
        sb.append("║ ").append(langManager.getString("report.session.count.label")).append(" ")
                .append(plan.getSessions().size()).append(" ")
                .append(langManager.getString("report.times")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");

        double planIntensity = calculateAveragePlanIntensity(plan);
        IntensityZone planZone = classifyIntensity(planIntensity);
        String zoneDesc = switch (planZone) {
            case LIGHT -> langManager.getString("report.intensity.light");
            case MEDIUM -> langManager.getString("report.intensity.medium");
            case HEAVY -> langManager.getString("report.intensity.heavy");
        };
        sb.append("║ ").append(langManager.getString("report.intensity.overall")).append(" ")
                .append(String.format("%.1f%%", planIntensity * 100))
                .append(" (").append(zoneDesc).append(")\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.intensity.reference.title")).append("\n");
        reference1RMs.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> sb.append("║   ").append(entry.getKey()).append(": ")
                        .append(String.format("%.1f", entry.getValue())).append(" ")
                        .append(langManager.getString("report.intensity.kg")).append("\n"));
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.intensity.standards.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.standards.light")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.standards.medium")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.standards.heavy")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");

        int sessionIndex = 1;
        for (TrainingSession session : plan.getSessions()) {
            if (session.getRecords().isEmpty()) {
                continue;
            }
            sb.append("║ ┌─────────────────────────────────────────────────────┐\n");
            sb.append("║ │ ").append(langManager.getString("report.session")).append(" ")
                    .append(sessionIndex).append(" - ").append(session.getDate()).append("\n");
            sb.append("║ └─────────────────────────────────────────────────────┘\n");

            double sessionIntensity = calculateSessionIntensity(session, reference1RMs);
            IntensityZone sessionZone = classifyIntensity(sessionIntensity);
            String sessionZoneDesc = switch (sessionZone) {
                case LIGHT -> langManager.getString("report.intensity.light");
                case MEDIUM -> langManager.getString("report.intensity.medium");
                case HEAVY -> langManager.getString("report.intensity.heavy");
            };
            sb.append("║ ").append(langManager.getString("report.intensity.session")).append(" ")
                    .append(String.format("%.1f%%", sessionIntensity * 100))
                    .append(" (").append(sessionZoneDesc).append(")\n");
            sb.append("║ ───────────────────────────────────────────────────────\n");

            int recordIndex = 1;
            for (TrainingRecord record : session.getRecords()) {
                List<TrainingSet> sets = record.getSets();
                boolean hasWeightedSet = sets.stream().anyMatch(set -> set.getWeight() > 0);
                if (!hasWeightedSet) {
                    sb.append("║ [").append(langManager.getString("report.intensity.record"))
                            .append(" ").append(recordIndex).append("] ")
                            .append(record.getExercise().getName()).append(" - ")
                            .append(langManager.getString("report.intensity.bodyweight")).append("\n");
                    recordIndex++;
                    continue;
                }
                sb.append("║ [").append(langManager.getString("report.intensity.record")).append(" ")
                        .append(recordIndex).append("] ").append(record.getExercise().getName())
                        .append("  (").append(sets.size()).append(" ")
                        .append(langManager.getString("report.intensity.sets")).append(" ")
                        .append(String.format("%.1f", record.getRpe())).append(")\n");
                double reference = reference1RMs.getOrDefault(exerciseKey(record), 0.0);
                int setIndex = 1;
                for (TrainingSet set : sets) {
                    if (set.getWeight() <= 0) {
                        continue;
                    }
                    double relativeLoad = reference > 0 ? set.getWeight() / reference : 0.0;
                    double setIntensity = calculateSetIntensity(
                            set.getWeight(), set.getReps(), record.getRpe(), reference);
                    sb.append("║   ").append(langManager.getString("report.intensity.set"))
                            .append(setIndex).append(langManager.getString("report.intensity.set.unit"))
                            .append(" ").append(set.getWeight()).append(" ")
                            .append(langManager.getString("report.intensity.kg"))
                            .append(" × ").append(set.getReps()).append(" ")
                            .append(langManager.getString("report.intensity.reps.unit")).append("\n");
                    sb.append("║     ").append(langManager.getString("report.intensity.reference.1rm"))
                            .append(" ").append(String.format("%.1f", reference)).append(" ")
                            .append(langManager.getString("report.intensity.kg")).append("\n");
                    sb.append("║     ").append(langManager.getString("report.intensity.relative.load"))
                            .append(" ").append(String.format("%.1f%%", relativeLoad * 100))
                            .append(", ").append(langManager.getString("report.intensity.label"))
                            .append(" ").append(String.format("%.1f%%", setIntensity * 100)).append("\n");
                    setIndex++;
                }
                recordIndex++;
            }
            sb.append("║\n");
            sessionIndex++;
        }

        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.intensity.calculation.method.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.calculation.method.1")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.calculation.method.2")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.calculation.method.3")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.calculation.method.4")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.calculation.method.5")).append("\n");
        sb.append("║   ").append(langManager.getString("report.intensity.calculation.method.6")).append("\n");
        sb.append("╚═══════════════════════════════════════════════════════════╝\n");
        return sb.toString();
    }
}
