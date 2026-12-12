package service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import model.ProgressLevel;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import util.LanguageManager;

/**
 * 训练进度分析服务。
 *
 * <p>旧实现的两个问题：
 * <ul>
 *   <li>效率比 = 1000 × 强度 / 疲劳 与训练负荷成反比：加重量会让疲劳上升、效率下降，
 *       于是“加重 10%”被判停滞，“减重+减次数”反而被判强劲进步；</li>
 *   <li>7 个会话的滚动窗口由 6/7 重叠，真实变化被相邻窗口稀释约 7 倍。</li>
 * </ul>
 *
 * <p>现在改为直接衡量力量趋势：
 * <ol>
 *   <li>对每个动作的每一组用 Epley 公式估算 1RM，取每次训练中该动作的最好一组 e1RM；</li>
 *   <li>把按日期排序的会话分成前后两个<b>互不重叠</b>的阶段（每阶段最多 7 次训练）；</li>
 *   <li>对两个阶段都出现的动作，计算平均 e1RM 的相对变化，再对各动作取平均；</li>
 *   <li>变化 ≥ +2% 判强劲进步，≥ +0.5% 判稳步进步，> -1% 判停滞，否则判退步。</li>
 * </ol>
 *
 * <p>该指标随重量/次数的真实提高而上升，不再反向惩罚大重量或把减量误判为进步。
 */
public class ProgressAnalyzer {

    /** 每个阶段最多包含的训练会话数。 */
    static final int WINDOW_SESSIONS = 7;

    /** 强劲进步：平均 e1RM 相对提升 ≥ 2%。 */
    static final double STRONG_PROGRESS_THRESHOLD = 0.02;

    /** 稳步进步：平均 e1RM 相对提升 ≥ 0.5%。 */
    static final double STEADY_PROGRESS_THRESHOLD = 0.005;

    /** 退步：平均 e1RM 相对下降 > 1%；介于 -1% 与 +0.5% 之间为停滞。 */
    static final double REGRESSION_THRESHOLD = -0.01;

    @SuppressWarnings("unused")
    private final IntensityCalculator intensityCalculator;
    @SuppressWarnings("unused")
    private final FatigueEstimator fatigueEstimator;

    /**
     * @param intensityCalculator 强度计算器（保留参数以兼容既有构造方式）
     * @param fatigueEstimator 疲劳评估器（保留参数以兼容既有构造方式）
     */
    public ProgressAnalyzer(IntensityCalculator intensityCalculator, FatigueEstimator fatigueEstimator) {
        this.intensityCalculator = intensityCalculator;
        this.fatigueEstimator = fatigueEstimator;
    }

    /**
     * 分析训练计划的进度状态。
     *
     * @param plan 训练计划
     * @return 进度等级；会话少于 2 次时返回停滞
     */
    public ProgressLevel analyzeProgress(TrainingPlan plan) {
        List<TrainingSession> sessions = getSortedSessions(plan);
        if (sessions.size() < 2) {
            return ProgressLevel.STAGNATION;
        }
        int window = Math.max(1, Math.min(WINDOW_SESSIONS, sessions.size() / 2));
        List<TrainingSession> current = sessions.subList(sessions.size() - window, sessions.size());
        List<TrainingSession> previous = sessions.subList(
                sessions.size() - 2 * window, sessions.size() - window);
        return classifyStrengthChange(calculateStrengthChange(previous, current));
    }

    /**
     * 计算“当前阶段相对上一阶段”的平均 e1RM 相对变化。
     *
     * @param previous 上一阶段的训练会话（按日期升序）
     * @param current 当前阶段的训练会话（按日期升序）
     * @return 各动作 e1RM 相对变化的平均值；没有可比动作时返回 0
     */
    double calculateStrengthChange(List<TrainingSession> previous, List<TrainingSession> current) {
        Map<String, Double> previousAverages = averageE1RMByExercise(previous);
        Map<String, Double> currentAverages = averageE1RMByExercise(current);
        double sum = 0.0;
        int matched = 0;
        for (Map.Entry<String, Double> entry : currentAverages.entrySet()) {
            Double previousValue = previousAverages.get(entry.getKey());
            if (previousValue != null && previousValue > 0) {
                sum += (entry.getValue() - previousValue) / previousValue;
                matched++;
            }
        }
        return matched == 0 ? 0.0 : sum / matched;
    }

    /**
     * 计算每个动作在给定阶段内的平均 e1RM（每次训练取该动作最好一组）。
     *
     * @param sessions 训练会话
     * @return 动作名 → 平均 e1RM（kg）
     */
    Map<String, Double> averageE1RMByExercise(List<TrainingSession> sessions) {
        Map<String, List<Double>> values = new LinkedHashMap<>();
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                String name = record.getExercise() == null ? "" : record.getExercise().getName();
                double bestE1RM = 0.0;
                for (TrainingSet set : record.getSets()) {
                    if (set.getWeight() <= 0 || set.getReps() <= 0) {
                        continue;
                    }
                    bestE1RM = Math.max(bestE1RM, estimateE1RM(set.getWeight(), set.getReps()));
                }
                if (bestE1RM > 0) {
                    values.computeIfAbsent(name, key -> new ArrayList<>()).add(bestE1RM);
                }
            }
        }
        Map<String, Double> averages = new HashMap<>();
        for (Map.Entry<String, List<Double>> entry : values.entrySet()) {
            averages.put(entry.getKey(),
                    entry.getValue().stream().mapToDouble(Double::doubleValue).average().orElse(0.0));
        }
        return averages;
    }

    private double estimateE1RM(double weight, int reps) {
        return weight * (1.0 + reps / 30.0);
    }

    private ProgressLevel classifyStrengthChange(double change) {
        if (change >= STRONG_PROGRESS_THRESHOLD) {
            return ProgressLevel.STRONG_PROGRESS;
        }
        if (change >= STEADY_PROGRESS_THRESHOLD) {
            return ProgressLevel.STEADY_PROGRESS;
        }
        if (change > REGRESSION_THRESHOLD) {
            return ProgressLevel.STAGNATION;
        }
        return ProgressLevel.REGRESSION;
    }

    private List<TrainingSession> getSortedSessions(TrainingPlan plan) {
        if (plan == null) {
            return List.of();
        }
        return plan.getSessions().stream()
                .filter(session -> !session.isEmpty())
                .sorted(Comparator.comparing(TrainingSession::getDate))
                .collect(Collectors.toList());
    }

    /**
     * 生成详细的进度分析报告。
     *
     * @param plan 训练计划
     * @return 报告文本；无数据时返回提示文案
     */
    public String generateDetailedProgressReport(TrainingPlan plan) {
        LanguageManager langManager = LanguageManager.getInstance();
        if (plan == null || plan.getSessions().isEmpty()) {
            return langManager.getString("report.no.data.progress");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("╔═══════════════════════════════════════════════════════════╗\n");
        sb.append("║           ").append(langManager.getString("report.title.progress"))
                .append("                      ║\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.plan.name.label")).append(" ")
                .append(plan.getName()).append("\n");
        sb.append("║ ").append(langManager.getString("report.session.count.label")).append(" ")
                .append(plan.getSessions().size()).append(" ")
                .append(langManager.getString("report.times")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");

        List<TrainingSession> sortedSessions = getSortedSessions(plan);
        if (sortedSessions.size() < 2) {
            sb.append("║ ").append(langManager.getString("report.progress.insufficient.data.title")).append("\n");
            sb.append("║   ").append(langManager.getString("report.progress.insufficient.data.content")).append("\n");
            sb.append("║   ").append(langManager.getString("report.progress.insufficient.data.hint")).append("\n");
            sb.append("╚═══════════════════════════════════════════════════════════╝\n");
            return sb.toString();
        }

        int window = Math.max(1, Math.min(WINDOW_SESSIONS, sortedSessions.size() / 2));
        List<TrainingSession> current = sortedSessions.subList(
                sortedSessions.size() - window, sortedSessions.size());
        List<TrainingSession> previous = sortedSessions.subList(
                sortedSessions.size() - 2 * window, sortedSessions.size() - window);
        double strengthChange = calculateStrengthChange(previous, current);
        ProgressLevel progressLevel = classifyStrengthChange(strengthChange);

        String progressDesc = describe(progressLevel, langManager);
        sb.append("║ ").append(langManager.getString("report.progress.status.label"))
                .append(" ").append(progressDesc).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");

        double previousAverage = averageE1RM(previous);
        double currentAverage = averageE1RM(current);
        sb.append("║ ").append(langManager.getString("report.progress.strength.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.strength.window"))
                .append(" ").append(window).append(" ")
                .append(langManager.getString("report.times")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.strength.previous"))
                .append(" ").append(String.format("%.1f", previousAverage)).append(" ")
                .append(langManager.getString("report.progress.strength.unit")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.strength.current"))
                .append(" ").append(String.format("%.1f", currentAverage)).append(" ")
                .append(langManager.getString("report.progress.strength.unit")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.strength.change"))
                .append(" ").append(String.format("%+.1f%%", strengthChange * 100)).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");

        sb.append("║ ").append(langManager.getString("report.progress.method.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.method.1")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.method.2")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.method.3")).append("\n");
        sb.append("║   ").append(langManager.getString("report.progress.method.4")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");

        sb.append("║ ").append(langManager.getString("report.progress.advice.title")).append("\n");
        for (String line : getProgressAdvice(progressLevel).split("\n")) {
            sb.append("║   ").append(line).append("\n");
        }
        sb.append("╚═══════════════════════════════════════════════════════════╝\n");
        return sb.toString();
    }

    private String describe(ProgressLevel level, LanguageManager langManager) {
        return switch (level) {
            case STRONG_PROGRESS -> langManager.getString("report.progress.strong");
            case STEADY_PROGRESS -> langManager.getString("report.progress.steady");
            case STAGNATION -> langManager.getString("report.progress.stagnation");
            case REGRESSION -> langManager.getString("report.progress.regression");
            default -> level.getDescription();
        };
    }

    private String getProgressAdvice(ProgressLevel progress) {
        LanguageManager langManager = LanguageManager.getInstance();
        return switch (progress) {
            case STRONG_PROGRESS -> langManager.getString("report.progress.advice.strong");
            case STEADY_PROGRESS -> langManager.getString("report.progress.advice.steady");
            case STAGNATION -> langManager.getString("report.progress.advice.stagnation");
            case REGRESSION -> langManager.getString("report.progress.advice.regression");
            default -> "";
        };
    }

    /**
     * 阶段内各动作平均 e1RM 的均值（用于报告展示）。
     */
    private double averageE1RM(List<TrainingSession> sessions) {
        return averageE1RMByExercise(sessions).values().stream()
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
    }
}
