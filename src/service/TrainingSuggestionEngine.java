package service;

import model.*;
import util.LanguageManager;

/**
 * 训练建议生成引擎
 * 基于疲劳度和训练进度生成个性化训练建议
 */
public class TrainingSuggestionEngine {
    private final VolumeCalculator volumeCalculator;
    private final IntensityCalculator intensityCalculator;
    private final FatigueEstimator fatigueEstimator;
    private final ProgressAnalyzer progressAnalyzer;

    public TrainingSuggestionEngine(VolumeCalculator volCalc, IntensityCalculator intCalc,
                                    FatigueEstimator fatEst, ProgressAnalyzer progAnalyzer) {
        this.volumeCalculator = volCalc;
        this.intensityCalculator = intCalc;
        this.fatigueEstimator = fatEst;
        this.progressAnalyzer = progAnalyzer;
    }

    /**
     * 生成训练建议
     * 根据当前疲劳等级和训练进度生成针对性建议
     */
    public String generateSuggestion(TrainingPlan plan) {
        LanguageManager langManager = LanguageManager.getInstance();
        
        if (plan == null || plan.getSessions().isEmpty()) {
            return langManager.getString("report.suggestion.no.data");
        }
        
        FatigueLevel fatigue = fatigueEstimator.estimatePlanFatigue(plan);
        ProgressLevel progress = progressAnalyzer.analyzeProgress(plan);
        StringBuilder suggestion = new StringBuilder();
        
        suggestion.append(langManager.getString("report.suggestion.based.on")).append("\n\n");
        
        // 基于疲劳度的建议
        switch (fatigue) {
            case HIGH:
                suggestion.append(langManager.getString("report.suggestion.fatigue.high")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.high.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.high.2")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.high.3")).append("\n");
                break;
            case MEDIUM:
                suggestion.append(langManager.getString("report.suggestion.fatigue.medium")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.medium.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.medium.2")).append("\n");
                break;
            case LOW:
                suggestion.append(langManager.getString("report.suggestion.fatigue.low")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.low.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.fatigue.low.2")).append("\n");
                break;
        }
        
        suggestion.append("\n");
        
        // 基于训练进度的建议
        switch (progress) {
            case STRONG_PROGRESS:
                suggestion.append(langManager.getString("report.suggestion.progress.strong")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.strong.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.strong.2")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.strong.3")).append("\n");
                break;
            case STEADY_PROGRESS:
                suggestion.append(langManager.getString("report.suggestion.progress.steady")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.steady.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.steady.2")).append("\n");
                break;
            case STAGNATION:
                suggestion.append(langManager.getString("report.suggestion.progress.stagnation")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.stagnation.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.stagnation.2")).append("\n");
                break;
            case REGRESSION:
                suggestion.append(langManager.getString("report.suggestion.progress.regression")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.regression.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.regression.2")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.regression.3")).append("\n");
                break;
            // 向后兼容旧枚举值
            case IMPROVING:
                suggestion.append(langManager.getString("report.suggestion.progress.improving")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.improving.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.improving.2")).append("\n");
                break;
            case DECLINING:
                suggestion.append(langManager.getString("report.suggestion.progress.declining")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.declining.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.declining.2")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.declining.3")).append("\n");
                break;
            case STABLE:
                suggestion.append(langManager.getString("report.suggestion.progress.stable")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.stable.1")).append("\n");
                suggestion.append(langManager.getString("report.suggestion.progress.stable.2")).append("\n");
                break;
        }
        
        return suggestion.toString();
    }
}
