package service;

import java.util.List;
import model.FatigueLevel;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import util.LanguageManager;

/**
 * 疲劳评估服务
 * 
 * 基于恢复成本导向的疲劳模型，综合考虑训练量、RPE（主观疲劳度）和训练密度来评估训练疲劳。
 * 
 * 疲劳计算原理：
 * 疲劳代表训练对身体的累积恢复成本，而非单纯的训练量或强度。
 * 
 * 1. 单组疲劳计算：
 *    - 基础训练量：volume = weight * reps
 *    - RPE疲劳放大因子：反映神经疲劳和代谢压力
 *    - 训练密度因子：基于组间休息时间，反映恢复压力
 *    - 单组疲劳 = volume * RPE因子 * 密度因子
 * 
 * 2. 训练会话疲劳：
 *    - 所有工作组的疲劳累加：workoutFatigue = Σ(setFatigue)
 * 
 * 3. 疲劳分类：
 *    - 基于参考疲劳单位（F_ref = 1050）进行分类
 *    - 低疲劳: < 3150 (3 × F_ref)
 *    - 中等疲劳: 3150 - 6300 (3-6 × F_ref)
 *    - 高疲劳: ≥ 6300 (≥ 6 × F_ref)
 * 
 * 该模型将疲劳视为累积的恢复成本，与训练强度（相对负荷）区分开来。
 */
public class FatigueEstimator {
    
    /**
     * 参考疲劳单位（F_ref）
     * 用于定义疲劳分类的基准值
     */
    private static final double REFERENCE_FATIGUE_UNIT = 1050.0;
    
    /**
     * 低疲劳阈值（3 × F_ref）
     */
    private static final double LOW_FATIGUE_THRESHOLD = 3150.0;
    
    /**
     * 中等疲劳阈值（6 × F_ref）
     */
    private static final double MODERATE_FATIGUE_THRESHOLD = 6300.0;
    
    /**
     * 默认密度因子（当休息时间不可用时使用）
     */
    private static final double DEFAULT_DENSITY_FACTOR = 1.0;
    
    /**
     * 标准休息时间（秒），用于计算默认密度因子
     * 60秒是典型的组间休息时间
     */
    private static final double STANDARD_REST_SECONDS = 60.0;
    
    /**
     * 评估训练计划的疲劳等级
     * 
     * 基于所有训练会话的平均疲劳值进行分类。
     * 
     * @param plan 训练计划
     * @return 疲劳等级（LOW/MEDIUM/HIGH）
     */
    public FatigueLevel estimatePlanFatigue(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return FatigueLevel.LOW;
        }
        
        double avgFatigue = calculateAveragePlanFatigue(plan);
        return classifyFatigue(avgFatigue);
    }
    
    /**
     * 计算训练计划的平均疲劳值
     * 
     * 对所有训练会话的疲劳值进行平均。
     * 
     * @param plan 训练计划
     * @return 平均疲劳值
     */
    public double calculateAveragePlanFatigue(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return 0.0;
        }
        
        return plan.getSessions().stream()
                .mapToDouble(this::calculateSessionFatigue)
                .filter(fatigue -> fatigue > 0.0) // 过滤掉没有有效疲劳数据的会话
                .average()
                .orElse(0.0);
    }
    
    /**
     * 计算单个训练会话的疲劳值
     * 
     * 累加所有工作组的疲劳值。
     * 公式：workoutFatigue = Σ(setFatigue)
     * 
     * @param session 训练会话
     * @return 会话疲劳值，如果没有有效数据则返回0.0
     */
    public double calculateSessionFatigue(TrainingSession session) {
        if (session == null || session.getRecords().isEmpty()) {
            return 0.0;
        }
        
        double totalFatigue = 0.0;
        
        for (TrainingRecord record : session.getRecords()) {
            // 遍历该记录的所有组
            for (TrainingSet set : record.getSets()) {
                // 只考虑负重训练（weight > 0）
                if (set.getWeight() <= 0 || set.isWarmup()) {
                    continue;
                }
                
                double setFatigue = calculateSetFatigue(
                    set.getWeight(), 
                    set.getReps(), 
                    set.getRpe() != null ? set.getRpe() : record.getRpe(),
                    getRestSeconds(record)
                );
                
                // 累加每组的疲劳
                totalFatigue += setFatigue;
            }
        }
        
        return totalFatigue;
    }
    
    /**
     * 计算单组训练的疲劳值
     * 
     * 基于恢复成本模型：
     * 1. 基础训练量：volume = weight * reps
     * 2. RPE疲劳放大因子：反映神经疲劳和代谢压力
     * 3. 训练密度因子：基于组间休息时间
     * 4. 单组疲劳 = volume * RPE因子 * 密度因子
     * 
     * @param weight 训练重量（kg）
     * @param reps 重复次数
     * @param rpe 主观疲劳度（0-10）
     * @param restSeconds 组间休息时间（秒），如果为null或<=0则使用默认密度因子
     * @return 单组疲劳值
     */
    public double calculateSetFatigue(double weight, int reps, double rpe, Double restSeconds) {
        if (weight <= 0 || reps <= 0) {
            return 0.0;
        }
        
        // 1. 计算基础训练量
        double volume = weight * reps;
        
        // 2. 获取RPE疲劳放大因子
        double rpeFactor = getRpeFatigueFactor(rpe);
        
        // 3. 计算训练密度因子
        double densityFactor = calculateDensityFactor(restSeconds);
        
        // 4. 计算单组疲劳
        return volume * rpeFactor * densityFactor;
    }
    
    /**
     * 根据RPE值获取疲劳放大因子
     * 
     * RPE（Rate of Perceived Exertion）反映训练者的主观努力程度。
     * 较高的RPE表示更高的神经疲劳和代谢压力，需要更多的恢复成本。
     * 
     * RPE疲劳放大因子映射表：
     * - RPE >= 9.5 -> 1.50 (接近力竭，极高的恢复成本)
     * - RPE = 9.0  -> 1.35 (非常困难，高恢复成本)
     * - RPE = 8.5  -> 1.20 (困难，较高恢复成本)
     * - RPE = 8.0  -> 1.05 (较困难，略高于基础)
     * - RPE = 7.0  -> 0.90 (中等偏难，略低于基础)
     * - RPE = 6.0  -> 0.75 (中等，较低恢复成本)
     * - RPE <= 5.0 -> 0.60 (轻松，低恢复成本)
     * 
     * 对于中间值，使用线性插值。
     * 
     * @param rpe 主观疲劳度（0-10）
     * @return RPE疲劳放大因子
     */
    public double getRpeFatigueFactor(double rpe) {
        // 限制RPE范围
        if (rpe >= 9.5) {
            return 1.50;
        } else if (rpe >= 9.0) {
            // 9.0-9.5: 线性插值
            return 1.35 + (rpe - 9.0) * (1.50 - 1.35) / 0.5;
        } else if (rpe >= 8.5) {
            // 8.5-9.0: 线性插值
            return 1.20 + (rpe - 8.5) * (1.35 - 1.20) / 0.5;
        } else if (rpe >= 8.0) {
            // 8.0-8.5: 线性插值
            return 1.05 + (rpe - 8.0) * (1.20 - 1.05) / 0.5;
        } else if (rpe >= 7.0) {
            // 7.0-8.0: 线性插值
            return 0.90 + (rpe - 7.0) * (1.05 - 0.90) / 1.0;
        } else if (rpe >= 6.0) {
            // 6.0-7.0: 线性插值
            return 0.75 + (rpe - 6.0) * (0.90 - 0.75) / 1.0;
        } else if (rpe >= 5.0) {
            // 5.0-6.0: 线性插值
            return 0.60 + (rpe - 5.0) * (0.75 - 0.60) / 1.0;
        } else {
            // RPE < 5.0
            return 0.60;
        }
    }
    
    /**
     * 计算训练密度因子
     * 
     * 训练密度反映组间休息时间对恢复压力的影响。
     * 较短的休息时间意味着更高的训练密度和更大的恢复压力。
     * 
     * 公式：densityFactor = 60.0 / restSeconds
     * 
     * 如果休息时间不可用或无效，使用默认密度因子1.0（基于标准60秒休息时间）。
     * 
     * @param restSeconds 组间休息时间（秒），如果为null或<=0则使用默认值
     * @return 训练密度因子
     */
    public double calculateDensityFactor(Double restSeconds) {
        if (restSeconds == null || restSeconds <= 0) {
            return DEFAULT_DENSITY_FACTOR;
        }
        
        // 防止除零错误，设置最小休息时间为1秒
        double safeRestSeconds = Math.max(restSeconds, 1.0);
        return STANDARD_REST_SECONDS / safeRestSeconds;
    }
    
    /**
     * 从训练记录中获取休息时间（秒）
     * 
     * 如果TrainingRecord中没有休息时间字段，返回null以使用默认密度因子。
     * 此方法为扩展点，如果将来添加休息时间字段，可以在此实现。
     * 
     * @param record 训练记录
     * @return 休息时间（秒），如果不可用则返回null
     */
    private Double getRestSeconds(TrainingRecord record) {
        if (record == null) {
            return null;
        }
        if (record.getRestSeconds() > 0) {
            return (double) record.getRestSeconds();
        }
        for (TrainingSet set : record.getSets()) {
            if (!set.isWarmup() && set.getRestSeconds() > 0) {
                return (double) set.getRestSeconds();
            }
        }
        return null;
    }
    
    /**
     * 根据疲劳值分类疲劳等级
     * 
     * 基于参考疲劳单位（F_ref = 1050）进行分类：
     * - 低疲劳: < 3150 (3 × F_ref)
     * - 中等疲劳: 3150 - 6300 (3-6 × F_ref)
     * - 高疲劳: ≥ 6300 (≥ 6 × F_ref)
     * 
     * @param fatigue 疲劳值
     * @return 疲劳等级
     */
    private FatigueLevel classifyFatigue(double fatigue) {
        if (fatigue < LOW_FATIGUE_THRESHOLD) {
            return FatigueLevel.LOW;
        } else if (fatigue < MODERATE_FATIGUE_THRESHOLD) {
            return FatigueLevel.MEDIUM;
        } else {
            return FatigueLevel.HIGH;
        }
    }
    
    /**
     * 生成详细的疲劳分析报告
     * 用人性化的语言向用户呈现分析过程和结果
     * 
     * @param plan 训练计划
     * @return 详细的疲劳分析报告字符串
     */
    public String generateDetailedFatigueReport(TrainingPlan plan) {
        LanguageManager langManager = LanguageManager.getInstance();
        
        if (plan == null || plan.getSessions().isEmpty()) {
            return langManager.getString("report.no.data.fatigue");
        }
        
        StringBuilder sb = new StringBuilder();
        sb.append("╔═══════════════════════════════════════════════════════════╗\n");
        String title = langManager.getString("report.title.fatigue");
        sb.append("║           ").append(title).append("                      ║\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.plan.name.label")).append(" ").append(plan.getName()).append("\n");
        sb.append("║ ").append(langManager.getString("report.session.count.label"))
          .append(" ").append(plan.getSessions().size())
          .append(" ").append(langManager.getString("report.times")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        
        // 计算计划总体疲劳
        double planFatigue = calculateAveragePlanFatigue(plan);
        FatigueLevel planLevel = classifyFatigue(planFatigue);
        String levelDesc = switch (planLevel) {
            case LOW -> langManager.getString("report.fatigue.low");
            case MEDIUM -> langManager.getString("report.fatigue.medium");
            case HIGH -> langManager.getString("report.fatigue.high");
        };
        sb.append("║ ").append(langManager.getString("report.overall.fatigue"))
          .append(" ").append(String.format("%.0f", planFatigue))
          .append(" ").append(langManager.getString("report.fatigue.unit"))
          .append(" (").append(levelDesc).append(")\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        String[] whatIsFatigueLines = langManager.getString("report.what.is.fatigue.content").split("\n");
        sb.append("║ ").append(langManager.getString("report.what.is.fatigue.title")).append("\n");
        for (String line : whatIsFatigueLines) {
            sb.append("║   ").append(line).append("\n");
        }
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.fatigue.standards.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.standards.low")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.standards.medium")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.standards.high")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        
        // 遍历每个训练会话
        int sessionIndex = 1;
        for (TrainingSession session : plan.getSessions()) {
            if (session.getRecords().isEmpty()) {
                continue;
            }
            
            sb.append("║ ┌─────────────────────────────────────────────────────┐\n");
            sb.append("║ │ ").append(langManager.getString("report.session")).append(" ").append(sessionIndex).append(" - ")
              .append(session.getDate().toString()).append("\n");
            sb.append("║ └─────────────────────────────────────────────────────┘\n");
            
            double sessionFatigue = calculateSessionFatigue(session);
            FatigueLevel sessionLevel = classifyFatigue(sessionFatigue);
            String sessionLevelDesc = switch (sessionLevel) {
                case LOW -> langManager.getString("report.fatigue.low");
                case MEDIUM -> langManager.getString("report.fatigue.medium");
                case HIGH -> langManager.getString("report.fatigue.high");
            };
            sb.append("║ ").append(langManager.getString("report.session.fatigue")).append(" ").append(String.format("%.0f", sessionFatigue))
              .append(" ").append(langManager.getString("report.fatigue.unit"))
              .append(" (").append(sessionLevelDesc).append(")\n");
            sb.append("║ ───────────────────────────────────────────────────────\n");
            
            // 遍历会话中的每个训练记录
            int recordIndex = 1;
            double totalFatigue = 0.0;
            
            for (TrainingRecord record : session.getRecords()) {
                List<TrainingSet> sets = record.getSets();
                boolean hasWeightedSet = sets.stream().anyMatch(set -> set.getWeight() > 0);
                
                if (!hasWeightedSet) {
                    sb.append("║ [").append(langManager.getString("report.fatigue.action")).append(" ").append(recordIndex).append("] ")
                      .append(record.getExercise().getName())
                      .append(" - ").append(langManager.getString("report.fatigue.bodyweight")).append("\n");
                    recordIndex++;
                    continue;
                }
                
                sb.append("║ [").append(langManager.getString("report.fatigue.action")).append(" ").append(recordIndex).append("] ")
                  .append(record.getExercise().getName())
                  .append(" (").append(sets.size()).append(" ").append(langManager.getString("report.fatigue.sets"))
                  .append(String.format("%.1f", record.getRpe())).append(")\n");
                
                Double restSeconds = getRestSeconds(record);
                double rpeFactor = getRpeFatigueFactor(record.getRpe());
                double densityFactor = calculateDensityFactor(restSeconds);
                
                double totalFatigueForRecord = 0.0;
                int setIndex = 1;
                for (TrainingSet set : sets) {
                    if (set.getWeight() <= 0 || set.isWarmup()) {
                        continue;
                    }
                    
                    double volume = set.getWeight() * set.getReps();
                    double setRpe = set.getRpe() != null ? set.getRpe() : record.getRpe();
                    double setFatigue = calculateSetFatigue(
                        set.getWeight(), 
                        set.getReps(), 
                        setRpe,
                        restSeconds
                    );
                    totalFatigueForRecord += setFatigue;
                    
                    sb.append("║   ").append(String.format(langManager.getString("report.fatigue.set.index"), setIndex))
                      .append(" ").append(set.getWeight()).append(" ").append(langManager.getString("report.fatigue.kg"))
                      .append(" × ").append(set.getReps()).append(" ").append(langManager.getString("report.fatigue.reps"));
                    if (restSeconds != null && restSeconds > 0 && setIndex == 1) {
                        sb.append(" (").append(langManager.getString("report.fatigue.rest"))
                          .append(String.format("%.0f", restSeconds)).append(" ").append(langManager.getString("report.fatigue.seconds")).append(")");
                    }
                    sb.append("\n");
                    sb.append("║     ").append(langManager.getString("report.fatigue.volume"))
                      .append(String.format("%.0f", volume))
                      .append(", ").append(langManager.getString("report.fatigue.label")).append(": ")
                      .append(String.format("%.0f", setFatigue)).append("\n");
                    
                    setIndex++;
                }
                
                if (setIndex > 1) {
                    sb.append("║   ").append(langManager.getString("report.fatigue.total.action"))
                      .append(String.format("%.0f", totalFatigueForRecord)).append("\n");
                }
                totalFatigue += totalFatigueForRecord;
                
                recordIndex++;
            }
            
            if (totalFatigue > 0) {
                sb.append("║ ───────────────────────────────────────────────────────\n");
                sb.append("║ ").append(langManager.getString("report.fatigue.total.session"))
                  .append(String.format("%.0f", sessionFatigue)).append(" ").append(langManager.getString("report.fatigue.unit")).append("\n");
                
                // 添加人性化的解释
                String interpretation = getFatigueInterpretation(sessionFatigue, langManager);
                sb.append("║ ").append(interpretation).append("\n");
            }
            
            sb.append("║\n");
            sessionIndex++;
        }
        
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(langManager.getString("report.fatigue.calculation.title")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.1")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.2")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.3")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.4")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.5")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.6")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.7")).append("\n");
        sb.append("║   ").append(langManager.getString("report.fatigue.calculation.method.8")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════════╣\n");
        
        // 添加总体建议
        String overallAdvice = getOverallFatigueAdvice(planFatigue, planLevel, langManager);
        sb.append("║ ").append(langManager.getString("report.fatigue.overall.advice.title")).append("\n");
        String[] adviceLines = overallAdvice.split("\n");
        for (String line : adviceLines) {
            sb.append("║   ").append(line).append("\n");
        }
        
        sb.append("╚═══════════════════════════════════════════════════════════╝\n");
        
        return sb.toString();
    }
    
    /**
     * 获取RPE值的人性化解释
     */
    private String getRpeInterpretation(double rpe) {
        if (rpe >= 9.5) {
            return "接近力竭，极高恢复成本";
        } else if (rpe >= 9.0) {
            return "非常困难，高恢复成本";
        } else if (rpe >= 8.5) {
            return "困难，较高恢复成本";
        } else if (rpe >= 8.0) {
            return "较困难，略高于基础";
        } else if (rpe >= 7.0) {
            return "中等偏难，略低于基础";
        } else if (rpe >= 6.0) {
            return "中等，较低恢复成本";
        } else {
            return "轻松，低恢复成本";
        }
    }
    
    /**
     * 获取疲劳值的人性化解释
     */
    private String getFatigueInterpretation(double fatigue, LanguageManager langManager) {
        if (fatigue < LOW_FATIGUE_THRESHOLD) {
            return langManager.getString("report.fatigue.interpretation.low");
        } else if (fatigue < MODERATE_FATIGUE_THRESHOLD) {
            return langManager.getString("report.fatigue.interpretation.medium");
        } else {
            return langManager.getString("report.fatigue.interpretation.high");
        }
    }
    
    /**
     * 获取总体疲劳建议
     */
    private String getOverallFatigueAdvice(double fatigue, FatigueLevel level, LanguageManager langManager) {
        switch (level) {
            case LOW:
                return langManager.getString("report.fatigue.advice.low");
            case MEDIUM:
                return langManager.getString("report.fatigue.advice.medium");
            case HIGH:
                return langManager.getString("report.fatigue.advice.high");
            default:
                return "";
        }
    }
}
