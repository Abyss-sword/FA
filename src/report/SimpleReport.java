package report;

import model.TrainingPlan;
import model.FatigueLevel;
import model.ProgressLevel;
import model.InjuryRiskLevel;
import model.PlanRating;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import util.LanguageManager;

import java.time.format.DateTimeFormatter;
import java.time.LocalDate;

/**
 * 简单报告生成器
 * 用于生成训练计划的综合分析报告
 */
public class SimpleReport {
    private final PlanScoringService scoringService;
    private final ProgressAnalyzer progressAnalyzer;
    private final TrainingSuggestionEngine suggestionEngine;
    private final InjuryRiskAnalyzer riskAnalyzer;
    private final IntensityCalculator intensityCalculator;
    private final LanguageManager languageManager;

    public SimpleReport(PlanScoringService scoring, ProgressAnalyzer progress,
                        TrainingSuggestionEngine suggestion, InjuryRiskAnalyzer risk) {
        this.scoringService = scoring;
        this.progressAnalyzer = progress;
        this.suggestionEngine = suggestion;
        this.riskAnalyzer = risk;
        this.intensityCalculator = new IntensityCalculator();
        this.languageManager = LanguageManager.getInstance();
    }

    /**
     * 生成完整报告
     */
    public String generateFullReport(TrainingPlan plan) {
        StringBuilder sb = new StringBuilder();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd");
        
        sb.append("╔═══════════════════════════════════════════════════════╗\n");
        String reportTitle = languageManager.getString("report.full.title");
        // 格式化标题，确保在框内居中（简化处理）
        sb.append("║         ").append(reportTitle).append("                      ║\n");
        sb.append("║      ").append(LocalDate.now().format(formatter)).append("                        ║\n");
        sb.append("╠═══════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(languageManager.getString("report.plan.name")).append(" ").append(plan.toString()).append("\n");
        sb.append("║ ").append(languageManager.getString("report.training.count"))
          .append(" ").append(plan.getSessions().size())
          .append(" ").append(languageManager.getString("report.times")).append("\n");
        sb.append("╠═══════════════════════════════════════════════════════╣\n");
        
        // 计划评分
        double score = scoringService.calculatePlanScore(plan);
        PlanRating rating = scoringService.getPlanRating(plan);
        sb.append("║ ").append(languageManager.getString("report.plan.score"))
          .append(" ").append(String.format("%.1f", score))
          .append(" / 100 (").append(rating.getDescription()).append(")\n");
        
        // 训练强度
        double planIntensityValue = intensityCalculator.calculateAveragePlanIntensity(plan);
        String intensityKey = switch (intensityCalculator.calculatePlanIntensity(plan)) {
            case LIGHT -> "report.intensity.light";
            case MEDIUM -> "report.intensity.medium";
            case HEAVY -> "report.intensity.heavy";
        };
        String intensity = languageManager.getString(intensityKey);
        sb.append("║ ").append(languageManager.getString("report.training.intensity"))
          .append(" ").append(intensity)
          .append(" (").append(String.format("%.1f%%", planIntensityValue * 100))
          .append(" ").append(languageManager.getString("report.rm")).append(")\n");
        
        // 疲劳评估
        FatigueLevel fatigue = scoringService.getFatigueLevel(plan);
        sb.append("║ ").append(languageManager.getString("report.fatigue.level"))
          .append(" ").append(fatigue.getDescription()).append("\n");
        
        // 进步分析
        ProgressLevel progress = progressAnalyzer.analyzeProgress(plan);
        sb.append("║ ").append(languageManager.getString("report.progress.status"))
          .append(" ").append(progress.getDescription()).append("\n");
        
        // 伤害风险
        InjuryRiskLevel risk = riskAnalyzer.analyzeRisk(plan);
        sb.append("║ ").append(languageManager.getString("report.risk.level"))
          .append(" ").append(risk.getDescription()).append("\n");
        
        sb.append("╠═══════════════════════════════════════════════════════╣\n");
        sb.append("║ ").append(languageManager.getString("report.training.suggestion"))
          .append("                                            ║\n");
        
        String suggestion = suggestionEngine.generateSuggestion(plan);
        String[] lines = suggestion.split("\n");
        for (String line : lines) {
            sb.append("║ ").append(line).append("\n");
        }
        
        sb.append("╚═══════════════════════════════════════════════════════╝\n");
        
        return sb.toString();
    }
}
