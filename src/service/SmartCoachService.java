package service;

import model.FatigueLevel;
import model.InjuryRiskLevel;
import model.MuscleGroup;
import model.ProgressLevel;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则化“智能教练”：把现有评分/疲劳/进度/风险/PR 数据汇总成
 * 「本周训练小结 + 优先级建议」，完全离线、可测试，不依赖任何 LLM。
 */
public final class SmartCoachService {

    private static final String LINE = "═══════════════════════════════════════════\n";
    private static final String SEP = "╠═══════════════════════════════════════════\n";

    private final PlanScoringService scoringService;
    private final ProgressAnalyzer progressAnalyzer;
    private final FatigueEstimator fatigueEstimator;
    private final InjuryRiskAnalyzer injuryRiskAnalyzer;

    public SmartCoachService(PlanScoringService scoringService,
                             ProgressAnalyzer progressAnalyzer,
                             FatigueEstimator fatigueEstimator,
                             InjuryRiskAnalyzer injuryRiskAnalyzer) {
        this.scoringService = scoringService;
        this.progressAnalyzer = progressAnalyzer;
        this.fatigueEstimator = fatigueEstimator;
        this.injuryRiskAnalyzer = injuryRiskAnalyzer;
    }

    /** 生成本周训练小结（纯文本，交给报告渲染器排版）。 */
    public String generateWeeklySummary(TrainingPlan plan) {
        LanguageManager lang = LanguageManager.getInstance();
        LocalDate today = LocalDate.now();
        LocalDate weekStart = today.minusDays(6);
        LocalDate prevStart = weekStart.minusDays(7);
        LocalDate prevEnd = weekStart.minusDays(1);

        List<TrainingSession> weekSessions = sessionsBetween(plan, weekStart, today);
        List<TrainingSession> prevSessions = sessionsBetween(plan, prevStart, prevEnd);

        StringBuilder sb = new StringBuilder();
        sb.append(LINE);
        sb.append("║  ").append(lang.getString("smart.weekly.title")).append("\n");
        sb.append(SEP);
        sb.append("║  ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.range"),
                weekStart, today)).append("\n");

        if (weekSessions.isEmpty()) {
            sb.append(SEP);
            sb.append("║  ").append(lang.getString("smart.weekly.no.data")).append("\n");
            TrainingSession last = latestSession(plan);
            if (last != null) {
                sb.append("║  ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.last.session"),
                        last.getDate())).append("\n");
            }
            sb.append("╚═══════════════════════════════════════════\n");
            return sb.toString();
        }

        // ---------- 关键数据 ----------
        double weekVolume = totalVolume(weekSessions);
        double prevVolume = totalVolume(prevSessions);
        double avgRpe = averageRpe(weekSessions);
        String volumeChange = volumeChangeText(prevVolume, weekVolume);
        int prCount = countPrs(plan, weekStart, today);
        String balance = muscleBalanceText(lang, weekSessions);

        FatigueLevel fatigue = fatigueEstimator.estimatePlanFatigue(plan);
        ProgressLevel progress = progressAnalyzer.analyzeProgress(plan);
        InjuryRiskLevel risk = injuryRiskAnalyzer.analyzeRisk(plan);
        boolean sufficientRiskHistory = injuryRiskAnalyzer.hasSufficientHistory(plan);
        double score = scoringService.calculatePlanScore(plan);
        model.PlanRating rating = scoringService.getPlanRating(plan);

        sb.append(SEP);
        sb.append("║  【").append(lang.getString("smart.weekly.section.data")).append("】\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.sessions"),
                weekSessions.size(), prevSessions.size())).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.volume"),
                String.format("%,.0f", weekVolume), volumeChange)).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.rpe"),
                String.format("%.1f", avgRpe))).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.prs"), prCount)).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.balance"), balance)).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.fatigue"),
                fatigue.getDescription())).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.progress"),
                progress.getDescription())).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.risk"),
                sufficientRiskHistory ? risk.getDescription()
                        : risk.getDescription() + " (" + lang.getString("smart.weekly.risk.limited") + ")")).append("\n");
        sb.append("║  · ").append(java.text.MessageFormat.format(lang.getString("smart.weekly.score"),
                String.format("%.0f", score), rating.getDescription())).append("\n");

        // ---------- 建议 ----------
        List<String> suggestions = buildSuggestions(lang, weekSessions, prevVolume, weekVolume,
                fatigue, progress, risk, sufficientRiskHistory, balanceWeakGroup(weekSessions));
        sb.append(SEP);
        sb.append("║  【").append(lang.getString("smart.weekly.section.suggestions")).append("】\n");
        for (int i = 0; i < suggestions.size(); i++) {
            sb.append("║  ").append(i + 1).append(". ").append(suggestions.get(i)).append("\n");
        }
        sb.append("╚═══════════════════════════════════════════\n");
        return sb.toString();
    }

    private List<String> buildSuggestions(LanguageManager lang, List<TrainingSession> weekSessions,
                                          double prevVolume, double weekVolume,
                                          FatigueLevel fatigue, ProgressLevel progress,
                                          InjuryRiskLevel risk, boolean sufficientRiskHistory,
                                          MuscleGroup weakGroup) {
        List<String> list = new ArrayList<>();
        if (risk == InjuryRiskLevel.HIGH) {
            list.add(lang.getString("smart.weekly.suggestion.risk.high"));
        } else if (fatigue == FatigueLevel.HIGH) {
            list.add(lang.getString("smart.weekly.suggestion.fatigue.high"));
        } else if (fatigue == FatigueLevel.MEDIUM) {
            list.add(lang.getString("smart.weekly.suggestion.fatigue.medium"));
        }
        if (progress == ProgressLevel.REGRESSION) {
            list.add(lang.getString("smart.weekly.suggestion.progress.regression"));
        }
        if (weekSessions.size() < 2) {
            list.add(lang.getString("smart.weekly.suggestion.frequency.low"));
        }
        if (weakGroup != null) {
            list.add(java.text.MessageFormat.format(lang.getString("smart.weekly.suggestion.balance"),
                    weakGroup.getDescription()));
        }
        if (prevVolume > 0 && weekVolume > prevVolume * 1.3) {
            list.add(lang.getString("smart.weekly.suggestion.volume.jump"));
        }
        if (list.isEmpty()) {
            list.add(lang.getString("smart.weekly.suggestion.keep"));
        }
        return list;
    }

    private String muscleBalanceText(LanguageManager lang, List<TrainingSession> sessions) {
        Map<MuscleGroup, Double> volumes = new LinkedHashMap<>();
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                volumes.merge(record.getExercise().getMuscleGroup(), record.getVolume(), Double::sum);
            }
        }
        double total = volumes.values().stream().mapToDouble(Double::doubleValue).sum();
        if (total <= 0) {
            return lang.getString("smart.weekly.balance.none");
        }
        List<Map.Entry<MuscleGroup, Double>> sorted = new ArrayList<>(volumes.entrySet());
        sorted.sort(Comparator.comparingDouble(Map.Entry<MuscleGroup, Double>::getValue).reversed());
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Map.Entry<MuscleGroup, Double> entry : sorted) {
            if (shown++ >= 3) {
                break;
            }
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(entry.getKey().getDescription()).append(" ")
                    .append(String.format("%.0f%%", entry.getValue() / total * 100));
        }
        return sb.toString();
    }

    /** 找出训练量占比明显偏低的肌群（仅在有足够对比时返回）。 */
    private MuscleGroup balanceWeakGroup(List<TrainingSession> sessions) {
        Map<MuscleGroup, Double> volumes = new HashMap<>();
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                volumes.merge(record.getExercise().getMuscleGroup(), record.getVolume(), Double::sum);
            }
        }
        if (volumes.size() < 2) {
            return null;
        }
        double total = volumes.values().stream().mapToDouble(Double::doubleValue).sum();
        double max = volumes.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
        double min = volumes.values().stream().mapToDouble(Double::doubleValue).min().orElse(0);
        if (total <= 0 || max <= 0) {
            return null;
        }
        boolean severe = max / Math.max(min, 1e-9) >= 3.0 || (min / total) < 0.12;
        if (!severe) {
            return null;
        }
        return volumes.entrySet().stream()
                .min(Comparator.comparingDouble(Map.Entry::getValue))
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    private String volumeChangeText(double prevVolume, double weekVolume) {
        LanguageManager lang = LanguageManager.getInstance();
        if (prevVolume <= 0) {
            return lang.getString("smart.weekly.volume.first");
        }
        double percent = (weekVolume - prevVolume) / prevVolume * 100;
        return String.format("%+.0f%%", percent);
    }

    private int countPrs(TrainingPlan plan, LocalDate start, LocalDate end) {
        int count = 0;
        for (String key : PersonalRecordService.prKeys(plan)) {
            try {
                LocalDate date = LocalDate.parse(key.substring(0, 10));
                if (!date.isBefore(start) && !date.isAfter(end)) {
                    count++;
                }
            } catch (Exception ignored) {
                // 不符合预期格式的 key 直接跳过
            }
        }
        return count;
    }

    private List<TrainingSession> sessionsBetween(TrainingPlan plan, LocalDate start, LocalDate end) {
        List<TrainingSession> result = new ArrayList<>();
        if (plan == null) {
            return result;
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (!session.getDate().isBefore(start) && !session.getDate().isAfter(end)) {
                result.add(session);
            }
        }
        return result;
    }

    private TrainingSession latestSession(TrainingPlan plan) {
        TrainingSession latest = null;
        if (plan == null) {
            return null;
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (latest == null || session.getDate().isAfter(latest.getDate())) {
                latest = session;
            }
        }
        return latest;
    }

    private double totalVolume(List<TrainingSession> sessions) {
        double volume = 0;
        for (TrainingSession session : sessions) {
            volume += session.getTotalVolume();
        }
        return volume;
    }

    private double averageRpe(List<TrainingSession> sessions) {
        double sum = 0;
        int count = 0;
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                sum += record.getRpe();
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }
}
