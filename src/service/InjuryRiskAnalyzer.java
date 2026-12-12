package service;

import model.*;
import util.LanguageManager;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 伤害风险分析服务
 * 
 * 基于历史训练数据评估伤害风险，反映结构性超负荷和恢复失败，
 * 而非预测实际伤害。
 * 
 * 为什么使用历史数据分析？
 * 1. 伤害风险是累积性的，需要时间才能体现
 * 2. 单次训练的风险难以评估，需要观察训练模式
 * 3. 结构性超负荷和恢复失败是渐进过程
 * 4. 早期检测不安全的负荷模式可以预防伤害
 * 
 * 分析方法：
 * 1. 使用至少28天的历史训练数据
 * 2. 分析多个风险因素：
 *    - 连续高强度训练日：反映累积的结构性压力
 *    - 连续高疲劳日：反映恢复失败
 *    - 效率下降：反映训练质量下降和过度疲劳
 *    - ACWR（急性-慢性负荷比）：反映负荷突增风险
 * 3. 汇总风险点数并分类
 * 
 * 风险等级：
 * - 低风险（0-1点）：训练模式安全，恢复充分
 * - 中等风险（2-3点）：存在一些风险因素，需要关注
 * - 高风险（≥4点）：存在多个风险因素，需要立即调整
 */
public class InjuryRiskAnalyzer {
    private final VolumeCalculator volumeCalculator;
    private final IntensityCalculator intensityCalculator;
    private final FatigueEstimator fatigueEstimator;
    
    /**
     * 所需的最小历史数据天数
     */
    private static final int MIN_HISTORICAL_DAYS = 28;
    
    /**
     * 急性负荷计算窗口（天）
     */
    private static final int ACUTE_WINDOW_DAYS = 7;
    
    /**
     * 慢性负荷计算窗口（天）
     */
    private static final int CHRONIC_WINDOW_DAYS = 28;
    
    /**
     * 效率分析窗口（天）
     */
    private static final int EFFICIENCY_WINDOW_DAYS = 7;
    
    /**
     * 高强度阈值（%1RM）
     */
    private static final double HEAVY_INTENSITY_THRESHOLD = 0.75;
    
    /**
     * 高疲劳阈值
     */
    private static final double HIGH_FATIGUE_THRESHOLD = 6300.0;
    
    /**
     * 效率下降阈值（百分比）
     */
    private static final double EFFICIENCY_DROP_MAJOR = 0.15; // 15%
    private static final double EFFICIENCY_DROP_MINOR = 0.08; // 8%
    
    /**
     * ACWR风险阈值
     */
    private static final double ACWR_HIGH_THRESHOLD = 1.5;
    private static final double ACWR_MODERATE_THRESHOLD = 1.3;
    
    /**
     * 风险点数阈值
     */
    private static final int RISK_POINTS_LOW_MAX = 1;
    private static final int RISK_POINTS_MODERATE_MAX = 3;
    
    /**
     * 连续高强度训练日风险点数
     */
    private static final int RISK_POINTS_CONSECUTIVE_HEAVY_3PLUS = 2;
    private static final int RISK_POINTS_CONSECUTIVE_HEAVY_2 = 1;
    
    /**
     * 连续高疲劳日风险点数
     */
    private static final int RISK_POINTS_CONSECUTIVE_HIGH_FATIGUE = 2;
    private static final int RISK_POINTS_HIGH_FATIGUE_FOLLOWED_BY_INTENSITY = 1;
    
    /**
     * 效率下降风险点数
     */
    private static final int RISK_POINTS_EFFICIENCY_DROP_MAJOR = 2;
    private static final int RISK_POINTS_EFFICIENCY_DROP_MINOR = 1;
    
    /**
     * ACWR风险点数
     */
    private static final int RISK_POINTS_ACWR_HIGH = 2;
    private static final int RISK_POINTS_ACWR_MODERATE = 1;
    
    /**
     * 效率计算中的疲劳归一化因子
     */
    private static final double FATIGUE_NORMALIZATION_FACTOR = 1000.0;
    
    public InjuryRiskAnalyzer(VolumeCalculator volCalc, IntensityCalculator intCalc, FatigueEstimator fatEst) {
        this.volumeCalculator = volCalc;
        this.intensityCalculator = intCalc;
        this.fatigueEstimator = fatEst;
    }
    
    /**
     * 分析训练计划的伤害风险等级
     * 
     * 基于至少28天的历史数据，分析多个风险因素并汇总风险点数。
     * 
     * @param plan 训练计划
     * @return 伤害风险等级（LOW/MEDIUM/HIGH）
     */
    public InjuryRiskLevel analyzeRisk(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return InjuryRiskLevel.LOW;
        }
        
        // 获取按日期排序的训练会话
        List<TrainingSession> sortedSessions = getSortedSessions(plan);
        
        // 历史数据必须覆盖至少 28 个日历天，而不是 28 个会话（3 次/周的用户 28 个会话≈9 周）
        if (!hasSufficientHistory(sortedSessions)) {
            return analyzeRiskWithLimitedData(plan, sortedSessions);
        }
        
        // 计算每个会话的指标
        List<WorkoutMetrics> metrics = calculateWorkoutMetrics(plan, sortedSessions);
        
        // 计算风险点数
        int riskPoints = 0;
        
        // a) 连续高强度训练日
        riskPoints += calculateConsecutiveHeavyIntensityRisk(metrics);
        
        // b) 连续高疲劳日
        riskPoints += calculateConsecutiveHighFatigueRisk(metrics);
        
        // c) 效率下降
        riskPoints += calculateEfficiencyDeclineRisk(metrics);
        
        // d) ACWR（急性-慢性负荷比）
        riskPoints += calculateACWRRisk(metrics);
        
        // 根据风险点数分类
        return classifyRisk(riskPoints);
    }
    
    /**
     * 获取按日期排序的训练会话
     */
    private List<TrainingSession> getSortedSessions(TrainingPlan plan) {
        return plan.getSessions().stream()
                .filter(session -> !session.isEmpty())
                .sorted(Comparator.comparing(TrainingSession::getDate))
                .collect(Collectors.toList());
    }
    
    /**
     * 判断训练历史是否覆盖至少 28 个日历天（用于决定是否进入完整风险分析）。
     *
     * @param plan 训练计划
     * @return 历史跨度是否足够
     */
    public boolean hasSufficientHistory(TrainingPlan plan) {
        return hasSufficientHistory(getSortedSessions(plan));
    }

    boolean hasSufficientHistory(List<TrainingSession> sortedSessions) {
        if (sortedSessions.size() < 2) {
            return false;
        }
        LocalDate first = sortedSessions.get(0).getDate();
        LocalDate last = sortedSessions.get(sortedSessions.size() - 1).getDate();
        return historySpanDays(sortedSessions) >= MIN_HISTORICAL_DAYS;
    }

    /**
     * 训练历史的日历跨度（天，含首尾）。
     */
    long historySpanDays(List<TrainingSession> sortedSessions) {
        if (sortedSessions.size() < 2) {
            return sortedSessions.isEmpty() ? 0 : 1;
        }
        LocalDate first = sortedSessions.get(0).getDate();
        LocalDate last = sortedSessions.get(sortedSessions.size() - 1).getDate();
        return ChronoUnit.DAYS.between(first, last) + 1;
    }

    /**
     * 计算每个训练会话的指标
     */
    private List<WorkoutMetrics> calculateWorkoutMetrics(TrainingPlan plan, List<TrainingSession> sessions) {
        List<WorkoutMetrics> metrics = new ArrayList<>();
        
        for (TrainingSession session : sessions) {
            double workoutIntensity = intensityCalculator.calculateSessionIntensity(plan, session);
            double workoutFatigue = fatigueEstimator.calculateSessionFatigue(session);
            
            // 计算效率比
            double efficiencyRatio = 0.0;
            if (workoutFatigue > 0) {
                efficiencyRatio = workoutIntensity / (workoutFatigue / FATIGUE_NORMALIZATION_FACTOR);
            }
            
            metrics.add(new WorkoutMetrics(session.getDate(), workoutIntensity, workoutFatigue, efficiencyRatio));
        }
        
        return metrics;
    }
    
    /**
     * 计算连续高强度训练日的风险点数
     * 
     * 风险规则：
     * - >=3天连续高强度：+2点
     * - >=2天连续高强度：+1点
     */
    private int calculateConsecutiveHeavyIntensityRisk(List<WorkoutMetrics> metrics) {
        int riskPoints = 0;
        int consecutiveHeavyDays = 0;
        
        for (WorkoutMetrics m : metrics) {
            if (m.intensity >= HEAVY_INTENSITY_THRESHOLD) {
                consecutiveHeavyDays++;
            } else {
                // 重置连续计数
                if (consecutiveHeavyDays >= 3) {
                    riskPoints += RISK_POINTS_CONSECUTIVE_HEAVY_3PLUS;
                } else if (consecutiveHeavyDays >= 2) {
                    riskPoints += RISK_POINTS_CONSECUTIVE_HEAVY_2;
                }
                consecutiveHeavyDays = 0;
            }
        }
        
        // 检查末尾的连续高强度日
        if (consecutiveHeavyDays >= 3) {
            riskPoints += RISK_POINTS_CONSECUTIVE_HEAVY_3PLUS;
        } else if (consecutiveHeavyDays >= 2) {
            riskPoints += RISK_POINTS_CONSECUTIVE_HEAVY_2;
        }
        
        return riskPoints;
    }
    
    /**
     * 计算连续高疲劳日的风险点数
     * 
     * 风险规则：
     * - >=2天连续高疲劳：+2点
     * - 高疲劳后接中/高强度训练：+1点
     */
    private int calculateConsecutiveHighFatigueRisk(List<WorkoutMetrics> metrics) {
        int riskPoints = 0;
        int consecutiveHighFatigueDays = 0;
        
        for (int i = 0; i < metrics.size(); i++) {
            WorkoutMetrics m = metrics.get(i);
            
            if (m.fatigue >= HIGH_FATIGUE_THRESHOLD) {
                consecutiveHighFatigueDays++;
                
                // 检查高疲劳后是否接中/高强度训练
                if (i < metrics.size() - 1) {
                    WorkoutMetrics next = metrics.get(i + 1);
                    if (next.intensity >= HEAVY_INTENSITY_THRESHOLD || 
                        (next.intensity >= 0.60 && next.intensity < HEAVY_INTENSITY_THRESHOLD)) {
                        riskPoints += RISK_POINTS_HIGH_FATIGUE_FOLLOWED_BY_INTENSITY;
                    }
                }
            } else {
                // 重置连续计数
                if (consecutiveHighFatigueDays >= 2) {
                    riskPoints += RISK_POINTS_CONSECUTIVE_HIGH_FATIGUE;
                }
                consecutiveHighFatigueDays = 0;
            }
        }
        
        // 检查末尾的连续高疲劳日
        if (consecutiveHighFatigueDays >= 2) {
            riskPoints += RISK_POINTS_CONSECUTIVE_HIGH_FATIGUE;
        }
        
        return riskPoints;
    }
    
    /**
     * 计算最近 7 天与前一个 7 天“效率”下降的风险点数（按日历天取窗口）。
     * 效率 = 会话强度 /（会话疲劳 / 1000）。
     */
    private int calculateEfficiencyDeclineRisk(List<WorkoutMetrics> metrics) {
        if (metrics.isEmpty()) {
            return 0;
        }
        LocalDate lastDate = metrics.get(metrics.size() - 1).date;
        double recent = averageEfficiencyInRange(metrics,
                lastDate.minusDays(EFFICIENCY_WINDOW_DAYS - 1L), lastDate);
        double previous = averageEfficiencyInRange(metrics,
                lastDate.minusDays(EFFICIENCY_WINDOW_DAYS * 2L - 1L),
                lastDate.minusDays(EFFICIENCY_WINDOW_DAYS));
        if (previous <= 0) {
            return 0;
        }
        double drop = (previous - recent) / previous;
        if (drop >= EFFICIENCY_DROP_MAJOR) {
            return RISK_POINTS_EFFICIENCY_DROP_MAJOR;
        }
        if (drop >= EFFICIENCY_DROP_MINOR) {
            return RISK_POINTS_EFFICIENCY_DROP_MINOR;
        }
        return 0;
    }

    private double averageEfficiencyInRange(List<WorkoutMetrics> metrics, LocalDate start, LocalDate end) {
        double sum = 0.0;
        int count = 0;
        for (WorkoutMetrics m : metrics) {
            if (!m.date.isBefore(start) && !m.date.isAfter(end)) {
                sum += m.efficiencyRatio;
                count++;
            }
        }
        return count > 0 ? sum / count : 0.0;
    }

    /**
     * 计算 ACWR 风险点数：急性负荷（最近 7 天总负荷）/ 慢性周均负荷（最近 28 天总负荷 / 4）。
     */
    private int calculateACWRRisk(List<WorkoutMetrics> metrics) {
        double acwr = calculateACWRValue(metrics);
        if (acwr >= ACWR_HIGH_THRESHOLD) {
            return RISK_POINTS_ACWR_HIGH;
        }
        if (acwr >= ACWR_MODERATE_THRESHOLD) {
            return RISK_POINTS_ACWR_MODERATE;
        }
        return 0;
    }

    /**
     * 计算计划的 ACWR 数值（供测试与展示）。
     *
     * @param plan 训练计划
     * @return ACWR；历史或慢性负荷不足时返回 0
     */
    public double calculateACWR(TrainingPlan plan) {
        return calculateACWRValue(calculateWorkoutMetrics(plan, getSortedSessions(plan)));
    }

    double calculateACWRValue(List<WorkoutMetrics> metrics) {
        if (metrics.size() < 2) {
            return 0.0;
        }
        LocalDate lastDate = metrics.get(metrics.size() - 1).date;
        double acuteLoad = sumLoadInRange(metrics,
                lastDate.minusDays(ACUTE_WINDOW_DAYS - 1L), lastDate);
        double chronicTotal = sumLoadInRange(metrics,
                lastDate.minusDays(CHRONIC_WINDOW_DAYS - 1L), lastDate);
        if (chronicTotal <= 0) {
            return 0.0;
        }
        double chronicWeeklyAverage = chronicTotal / 4.0;
        if (chronicWeeklyAverage <= 0) {
            return 0.0;
        }
        return acuteLoad / chronicWeeklyAverage;
    }

    private double sumLoadInRange(List<WorkoutMetrics> metrics, LocalDate start, LocalDate end) {
        double sum = 0.0;
        for (WorkoutMetrics m : metrics) {
            if (!m.date.isBefore(start) && !m.date.isAfter(end)) {
                sum += m.fatigue;
            }
        }
        return sum;
    }

    /** 最近 7 天总负荷（报告展示用）。 */
    private double calculateAcuteLoad(List<WorkoutMetrics> metrics) {
        if (metrics.isEmpty()) {
            return 0.0;
        }
        LocalDate last = metrics.get(metrics.size() - 1).date;
        return sumLoadInRange(metrics, last.minusDays(ACUTE_WINDOW_DAYS - 1L), last);
    }

    /** 最近 28 天总负荷折算的周均负荷（报告展示用）。 */
    private double calculateChronicWeeklyLoad(List<WorkoutMetrics> metrics) {
        if (metrics.isEmpty()) {
            return 0.0;
        }
        LocalDate last = metrics.get(metrics.size() - 1).date;
        return sumLoadInRange(metrics, last.minusDays(CHRONIC_WINDOW_DAYS - 1L), last) / 4.0;
    }

    /**
     * 历史不足 28 个日历天时的简化风险分析：仍检查连续高强度、平均疲劳与近 7 天负荷突增，
     * 保证中/高风险可达，避免“数据不足”被当成低风险。
     */
    private InjuryRiskLevel analyzeRiskWithLimitedData(TrainingPlan plan, List<TrainingSession> sessions) {
        if (sessions.isEmpty()) {
            return InjuryRiskLevel.LOW;
        }
        List<WorkoutMetrics> metrics = calculateWorkoutMetrics(plan, sessions);
        int riskPoints = 0;
        riskPoints += calculateConsecutiveHeavyIntensityRisk(metrics);
        riskPoints += calculateConsecutiveHighFatigueRisk(metrics);
        double averageFatigue = metrics.stream().mapToDouble(m -> m.fatigue).average().orElse(0.0);
        if (averageFatigue >= HIGH_FATIGUE_THRESHOLD) {
            riskPoints += RISK_POINTS_CONSECUTIVE_HIGH_FATIGUE;
        }
        riskPoints += calculateACWRRisk(metrics);
        return classifyRisk(riskPoints);
    }

    /**
     * 根据风险点数分类风险等级
     * 
     * - 低风险：0-1点
     * - 中等风险：2-3点
     * - 高风险：≥4点
     */
    private InjuryRiskLevel classifyRisk(int riskPoints) {
        if (riskPoints <= RISK_POINTS_LOW_MAX) {
            return InjuryRiskLevel.LOW;
        } else if (riskPoints <= RISK_POINTS_MODERATE_MAX) {
            return InjuryRiskLevel.MEDIUM;
        } else {
            return InjuryRiskLevel.HIGH;
        }
    }
    
    /**
     * 训练会话指标
     */
    private static class WorkoutMetrics {
        @SuppressWarnings("unused")
        final LocalDate date;  // 保留用于将来扩展（如按日期显示）
        final double intensity;
        final double fatigue;
        final double efficiencyRatio;
        
        WorkoutMetrics(LocalDate date, double intensity, double fatigue, double efficiencyRatio) {
            this.date = date;
            this.intensity = intensity;
            this.fatigue = fatigue;
            this.efficiencyRatio = efficiencyRatio;
        }
    }
    
    /**
     * 生成详细的伤害风险分析报告
     * 用人性化的语言向用户呈现分析过程和结果
     * 
     * @param plan 训练计划
     * @return 详细的风险分析报告字符串
     */
    public String generateDetailedRiskReport(TrainingPlan plan) {
        LanguageManager langManager = LanguageManager.getInstance();
        
        if (plan == null || plan.getSessions().isEmpty()) {
            return langManager.getString("report.no.data.risk");
        }
        
        StringBuilder sb = new StringBuilder();
        sb.append("╔═══════════════════════════════════════════════════════════╗\n");
        String title = langManager.getString("report.title.risk");
        sb.append("║           ").append(title).append("                              ║\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.plan.name.label")).append(" ").append(plan.getName()).append("\n");
        sb.append("║ ").append(langManager.getString("report.session.count.label"))
          .append(" ").append(plan.getSessions().size())
          .append(" ").append(langManager.getString("report.times")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        
        // 获取按日期排序的训练会话
        List<TrainingSession> sortedSessions = getSortedSessions(plan);
        
        // 如果历史跨度不足 28 个日历天，使用简化分析
        if (!hasSufficientHistory(sortedSessions)) {
            InjuryRiskLevel risk = analyzeRiskWithLimitedData(plan, sortedSessions);
            String riskDesc = risk.getDescription();
            sb.append("║ ").append(langManager.getString("report.risk.level.label")).append(" ").append(riskDesc).append("\n");
            sb.append("╠═══════════════════════════════════════════════════════════╣\n");
            sb.append("║ ").append(langManager.getString("report.risk.insufficient.data.title")).append("\n");
            sb.append("║   ").append(langManager.getString("report.risk.insufficient.data.content")).append("\n");
            sb.append("║   ").append(langManager.getString("report.risk.insufficient.data.current"))
              .append(" ").append(historySpanDays(sortedSessions))
              .append(" ").append(langManager.getString("report.risk.insufficient.data.days")).append("\n");
            sb.append("║   ").append(langManager.getString("report.risk.insufficient.data.suggestion")).append("\n");
            sb.append("╠═══════════════════════════════════════════════════════════╣\n");
            sb.append("║ ").append(langManager.getString("report.risk.what.is.title")).append("\n");
            String[] whatIsRiskLines = langManager.getString("report.risk.what.is.content").split("\n");
            for (String line : whatIsRiskLines) {
                sb.append("║   ").append(line).append("\n");
            }
            sb.append("╚═══════════════════════════════════════════════════════════╝\n");
            return sb.toString();
        }
        
        // 计算每个会话的指标
        List<WorkoutMetrics> metrics = calculateWorkoutMetrics(plan, sortedSessions);
        
        // 计算各项风险点数
        int consecutiveHeavyPoints = calculateConsecutiveHeavyIntensityRisk(metrics);
        int consecutiveFatiguePoints = calculateConsecutiveHighFatigueRisk(metrics);
        int efficiencyDeclinePoints = calculateEfficiencyDeclineRisk(metrics);
        int acwrPoints = calculateACWRRisk(metrics);
        
        int totalRiskPoints = consecutiveHeavyPoints + consecutiveFatiguePoints + 
                             efficiencyDeclinePoints + acwrPoints;
        
        InjuryRiskLevel riskLevel = classifyRisk(totalRiskPoints);
        String riskDesc = riskLevel.getDescription();
        sb.append("║ ").append(langManager.getString("report.risk.level.label")).append(" ").append(riskDesc).append("\n");
        sb.append("║ ").append(langManager.getString("report.risk.points"))
          .append(" ").append(totalRiskPoints)
          .append(" ").append(langManager.getString("report.risk.points.unit")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.risk.what.is.title")).append("\n");
        String[] whatIsRiskLines = langManager.getString("report.risk.what.is.content").split("\n");
        for (String line : whatIsRiskLines) {
            sb.append("║   ").append(line).append("\n");
        }
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.risk.standards.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.risk.standards.low")).append("\n");
        sb.append("║   ").append(langManager.getString("report.risk.standards.medium")).append("\n");
        sb.append("║   ").append(langManager.getString("report.risk.standards.high")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.risk.analysis.title")).append("\n");
        sb.append("║ ───────────────────────────────────────────────────────\n");
        
        // a) 连续高强度训练日
        sb.append("║ a) ").append(langManager.getString("report.risk.consecutive.heavy.title")).append("\n");
        if (consecutiveHeavyPoints > 0) {
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.points"))
              .append(" +").append(consecutiveHeavyPoints)
              .append(" ").append(langManager.getString("report.risk.points.unit")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.explanation")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.impact")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.advice")).append("\n");
        } else {
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.no.risk")).append("\n");
        }
        sb.append("║ ───────────────────────────────────────────────────────\n");
        
        // b) 连续高疲劳日
        sb.append("║ b) ").append(langManager.getString("report.risk.consecutive.fatigue.title")).append("\n");
        if (consecutiveFatiguePoints > 0) {
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.points"))
              .append(" +").append(consecutiveFatiguePoints)
              .append(" ").append(langManager.getString("report.risk.points.unit")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.fatigue.explanation")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.fatigue.impact")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.fatigue.advice")).append("\n");
        } else {
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.fatigue.no.risk")).append("\n");
        }
        sb.append("║ ───────────────────────────────────────────────────────\n");
        
        // c) 效率下降
        sb.append("║ c) ").append(langManager.getString("report.risk.efficiency.decline.title")).append("\n");
        if (efficiencyDeclinePoints > 0) {
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.points"))
              .append(" +").append(efficiencyDeclinePoints)
              .append(" ").append(langManager.getString("report.risk.points.unit")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.efficiency.decline.explanation")).append("\n");
            if (efficiencyDeclinePoints >= RISK_POINTS_EFFICIENCY_DROP_MAJOR) {
                sb.append("║    ").append(langManager.getString("report.risk.efficiency.decline.major")).append("\n");
            } else {
                sb.append("║    ").append(langManager.getString("report.risk.efficiency.decline.minor")).append("\n");
            }
            sb.append("║    ").append(langManager.getString("report.risk.efficiency.decline.impact")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.efficiency.decline.advice")).append("\n");
        } else {
            sb.append("║    ").append(langManager.getString("report.risk.efficiency.decline.no.risk")).append("\n");
        }
        sb.append("║ ───────────────────────────────────────────────────────\n");
        
        // d) ACWR
        sb.append("║ d) ").append(langManager.getString("report.risk.acwr.title")).append("\n");
        if (acwrPoints > 0) {
            sb.append("║    ").append(langManager.getString("report.risk.consecutive.heavy.points"))
              .append(" +").append(acwrPoints)
              .append(" ").append(langManager.getString("report.risk.points.unit")).append("\n");
            
            // 计算 ACWR 用于显示（按日历窗口）
            double acuteLoad = calculateAcuteLoad(metrics);
            double chronicLoad = calculateChronicWeeklyLoad(metrics);
            double acwr = chronicLoad > 0 ? acuteLoad / chronicLoad : 0.0;
            
            sb.append("║    ").append(langManager.getString("report.risk.acwr.acute.load"))
              .append(" ").append(String.format("%.0f", acuteLoad))
              .append(" ").append(langManager.getString("report.fatigue.unit")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.acwr.chronic.load"))
              .append(" ").append(String.format("%.0f", chronicLoad))
              .append(" ").append(langManager.getString("report.fatigue.unit")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.acwr.value"))
              .append(" ").append(String.format("%.2f", acwr)).append("\n");
            if (acwr >= ACWR_HIGH_THRESHOLD) {
                sb.append("║    ").append(langManager.getString("report.risk.acwr.status.surge")).append("\n");
            } else {
                sb.append("║    ").append(langManager.getString("report.risk.acwr.status.increase")).append("\n");
            }
            sb.append("║    ").append(langManager.getString("report.risk.acwr.impact")).append("\n");
            sb.append("║    ").append(langManager.getString("report.risk.acwr.advice")).append("\n");
        } else {
            sb.append("║    ").append(langManager.getString("report.risk.acwr.no.risk")).append("\n");
        }
        
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.risk.overall.advice.title")).append("\n");
        String overallAdvice = getOverallRiskAdvice(riskLevel, totalRiskPoints);
        String[] adviceLines = overallAdvice.split("\n");
        for (String line : adviceLines) {
            sb.append("║   ").append(line).append("\n");
        }
        
        sb.append("╚═══════════════════════════════════════════════════════════╝\n");
        
        return sb.toString();
    }
    
    /**
     * 获取总体风险建议
     */
    private String getOverallRiskAdvice(InjuryRiskLevel risk, int riskPoints) {
        LanguageManager langManager = LanguageManager.getInstance();
        
        switch (risk) {
            case LOW:
                return langManager.getString("report.risk.advice.low");
            case MEDIUM:
                return langManager.getString("report.risk.advice.medium");
            case HIGH:
                return langManager.getString("report.risk.advice.high");
            default:
                return "";
        }
    }
}
