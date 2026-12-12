package service;

import model.BodyMeasurement;
import model.PlanRating;
import model.TrainingPlan;
import model.TrainingSession;
import util.LanguageManager;

import java.time.LocalDate;

/**
 * 综合训练报告生成：从 MainView 抽出的纯文本组合逻辑，便于复用与测试。
 */
public final class TrainingReportComposer {

    public record Sections(boolean score, boolean fatigue, boolean progress, boolean suggestion,
                           boolean risk, boolean intensity, boolean weekly) {
    }

    private TrainingReportComposer() {
    }

    public static TrainingPlan filter(TrainingPlan plan, LocalDate from, LocalDate to) {
        TrainingPlan filtered = new TrainingPlan(plan.getName());
        for (model.Exercise exercise : plan.getExercises()) {
            filtered.addExercise(exercise);
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            LocalDate date = session.getDate();
            if ((from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to))) {
                filtered.addSession(session);
            }
        }
        for (BodyMeasurement measurement : plan.getBodyDataManager().getAllMeasurements()) {
            LocalDate date = measurement.getDate();
            if ((from == null || !date.isBefore(from)) && (to == null || !date.isAfter(to))) {
                filtered.getBodyDataManager().addMeasurement(measurement);
            }
        }
        return filtered;
    }

    public static String compose(TrainingPlan target, LocalDate from, LocalDate to, Sections sections,
                                 PlanScoringService scoringService, FatigueEstimator fatigueEstimator,
                                 ProgressAnalyzer progressAnalyzer,
                                 TrainingSuggestionEngine suggestionEngine,
                                 InjuryRiskAnalyzer injuryRiskAnalyzer) {
        LanguageManager languageManager = LanguageManager.getInstance();
        StringBuilder sb = new StringBuilder();
        sb.append("════════════════════════════════════════\n");
        sb.append("║             ").append(languageManager.getString("analysis.report.title")).append("\n");
        sb.append("╠════════════════════════════════════════\n\n");
        String range = from == null ? languageManager.getString("analysis.time.all")
                : (from.equals(to) ? util.DateFormats.display(from)
                : util.DateFormats.display(from) + " ~ " + util.DateFormats.display(to));
        sb.append(languageManager.getString("analysis.report.range")).append(": ").append(range).append("\n");

        if (sections.score()) {
            double total = scoringService.calculatePlanScore(target);
            PlanRating rating = scoringService.getPlanRating(target);
            appendSection(sb, languageManager.getString("analysis.section.score"));
            sb.append(languageManager.getString("report.score.overall")).append(" ")
                    .append(String.format("%.1f / 100", total)).append("\n")
                    .append(languageManager.getString("report.score.rating")).append(" ")
                    .append(rating.getDescription()).append("\n\n");
        }
        if (sections.fatigue()) {
            appendSection(sb, languageManager.getString("analysis.section.fatigue"));
            appendDetailed(sb, fatigueEstimator.generateDetailedFatigueReport(target));
        }
        if (sections.progress()) {
            appendSection(sb, languageManager.getString("analysis.section.progress"));
            appendDetailed(sb, progressAnalyzer.generateDetailedProgressReport(target));
        }
        if (sections.risk()) {
            appendSection(sb, languageManager.getString("analysis.section.risk"));
            appendDetailed(sb, injuryRiskAnalyzer.generateDetailedRiskReport(target));
        }
        if (sections.intensity()) {
            appendSection(sb, languageManager.getString("analysis.section.intensity"));
            appendDetailed(sb, new IntensityCalculator().generateDetailedIntensityReport(target));
        }
        if (sections.weekly()) {
            SmartCoachService coach = new SmartCoachService(scoringService, progressAnalyzer,
                    fatigueEstimator, injuryRiskAnalyzer);
            appendSection(sb, languageManager.getString("analysis.section.weekly"));
            appendDetailed(sb, coach.generateWeeklySummary(target));
        }
        // 训练建议固定在报告最后
        if (sections.suggestion()) {
            appendSection(sb, languageManager.getString("analysis.section.suggestion"));
            appendDetailed(sb, suggestionEngine.generateSuggestion(target));
        }
        return sb.toString();
    }

    private static void appendDetailed(StringBuilder sb, String text) {
        String cleaned = cleanDetailed(text);
        if (!cleaned.isBlank()) {
            sb.append(cleaned).append("\n\n");
        }
    }

    /** 去掉子报告自己的框线、标题和重复计划名，只保留正文给当前主题卡片。 */
    private static String cleanDetailed(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String raw : text.split("\n")) {
            String line = raw
                    .replaceAll("[╔╗╚╝╠╣║═─│┌┐└┘├┤┬┴┼]", "")
                    .trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.matches("^[=_~—]+$")) {
                continue;
            }
            if (line.endsWith("详细分析报告") || line.endsWith("分析报告")) {
                continue;
            }
            if (line.startsWith("训练名称") || line.startsWith("训练会话数")) {
                continue;
            }
            out.append(line).append("\n");
        }
        return out.toString().trim();
    }

    private static void appendSection(StringBuilder sb, String title) {
        sb.append("\n╠════════════════════════════════════════\n");
        sb.append("║ ").append(title).append("\n\n");
    }
}
