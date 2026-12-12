package service;

import application.analysis.core.AnalysisDataset;
import application.analysis.core.AnalysisFinding;
import application.analysis.core.AnalysisRules;
import application.analysis.core.AnalysisTask;
import application.analysis.core.EvidenceRef;
import application.analysis.core.MetricObservation;
import application.analysis.core.ProfessionalSufficiency;
import application.analysis.core.SufficiencyAssessment;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.DataCompleteness;
import model.FatigueLevel;
import model.InjuryRiskLevel;
import model.ProgressLevel;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import util.LanguageManager;
import util.Units;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/**
 * 3.2.3 结构化训练报告：组状态/统计口径/充分度/核心发现/导出均显式建模。
 *
 * <p>算法口径不在这里改变：评分/疲劳/进展/风险/建议仍由原服务计算。本类只负责
 * 组织模型、区分有效组与跳过/未完成/热身，并把组级明细交给表格而不是重复写进分析段落。</p>
 */
public final class StructuredReportModel {

    public record Metric(String label, String value, String unit) {
    }

    public record Section(String title, List<String> paragraphs, List<String> bullets) {
    }

    public record SessionRow(String date, String exercises, int sets, String volume, String rpe) {
    }

    public record SetRow(String date, String exercise, int setNo, String weight, int reps,
                         String rpe, String status) {
    }

    public record ChartPoint(String date, double volume) {
    }

    public record Sufficiency(String label, boolean sufficient, String reason) {
    }

    public record Document(String title, String subtitle, String range, LocalDate generatedAt,
                           int sessionCount, int setCount, int skippedSetCount, int pendingSetCount,
                           int warmupSetCount, String totalVolume, String averageRpe,
                           String score, String rating, String dataSufficiency,
                           List<Metric> summary, List<AnalysisFinding> findings,
                           List<String> conclusions, List<Section> sections,
                           List<SessionRow> sessions, List<SetRow> sets,
                           List<ChartPoint> volumePoints, List<String> actions,
                           List<Sufficiency> sufficiency, List<String> evidence) {

        /** Markdown 导出与存档：摘要、核心发现、结论、明细与应用内结构一致。 */
        public String toMarkdown() {
            LanguageManager lang = LanguageManager.getInstance();
            StringBuilder md = new StringBuilder();
            md.append("# ").append(title).append("\n\n");
            md.append(subtitle).append("\n\n");
            md.append("- ").append(range).append("\n");
            md.append("- ").append(dataSufficiency).append("\n\n");

            md.append("## ").append(lang.getString("report4.summary.title")).append("\n\n");
            for (Metric metric : summary) {
                md.append("- ").append(metric.label()).append(": ").append(metric.value());
                if (metric.unit() != null && !metric.unit().isBlank()) {
                    md.append(" ").append(metric.unit());
                }
                md.append("\n");
            }
            md.append("\n## ").append(lang.getString("report4.findings.title")).append("\n\n");
            for (AnalysisFinding finding : findings) {
                md.append("- **").append(finding.title()).append("**: ")
                        .append(finding.detail()).append("\n");
            }
            for (String c : conclusions) {
                md.append("- ").append(c).append("\n");
            }

            md.append("\n## ").append(lang.getString("report4.sessions.title")).append("\n\n");
            md.append("| ").append(lang.getString("report4.col.date")).append(" | ")
                    .append(lang.getString("report4.col.exercises")).append(" | ")
                    .append(lang.getString("report4.col.sets")).append(" | ")
                    .append(lang.getString("report4.col.volume"))
                    .append(" (").append(Units.volumeUnit()).append(") | ")
                    .append(lang.getString("report4.col.rpe")).append(" |\n");
            md.append("|---|---|---:|---:|---:|\n");
            for (SessionRow row : sessions) {
                md.append("| ").append(row.date()).append(" | ").append(row.exercises()).append(" | ")
                        .append(row.sets()).append(" | ").append(row.volume()).append(" | ")
                        .append(row.rpe()).append(" |\n");
            }

            md.append("\n## ").append(lang.getString("report4.sections.title")).append("\n\n");
            for (Section section : sections) {
                md.append("### ").append(section.title()).append("\n\n");
                for (String p : section.paragraphs()) {
                    md.append(p).append("\n\n");
                }
                for (String b : section.bullets()) {
                    md.append("- ").append(b).append("\n");
                }
                md.append("\n");
            }

            md.append("## ").append(lang.getString("report4.sets.title")).append("\n\n");
            md.append("| ").append(lang.getString("report4.col.date")).append(" | ")
                    .append(lang.getString("report4.col.exercise")).append(" | ")
                    .append(lang.getString("report4.col.status")).append(" | ")
                    .append(lang.getString("report4.col.setNo")).append(" | ")
                    .append(lang.getString("report4.col.weight")).append(" | ")
                    .append(lang.getString("report4.col.reps")).append(" | ")
                    .append(lang.getString("report4.col.rpe")).append(" |\n");
            md.append("|---|---|---|---:|---:|---:|---:|\n");
            for (SetRow row : sets) {
                md.append("| ").append(row.date()).append(" | ").append(row.exercise()).append(" | ")
                        .append(row.status()).append(" | ").append(row.setNo()).append(" | ")
                        .append(row.weight()).append(" | ").append(row.reps()).append(" | ")
                        .append(row.rpe()).append(" |\n");
            }

            md.append("\n## ").append(lang.getString("report4.chart.title")).append("\n\n");
            for (ChartPoint p : volumePoints) {
                md.append("- ").append(p.date()).append(": ")
                        .append(String.format(Locale.ROOT, "%.1f", p.volume())).append("\n");
            }
            md.append("\n## ").append(lang.getString("report4.actions.title")).append("\n\n");
            for (String action : actions) {
                md.append("- ").append(action).append("\n");
            }
            md.append("\n## ").append(lang.getString("report4.evidence.title")).append("\n\n");
            for (Sufficiency item : sufficiency) {
                md.append("- ").append(item.label()).append(": ")
                        .append(item.sufficient() ? lang.getString("report4.suff.ok") : item.reason()).append("\n");
            }
            md.append("\n");
            for (String item : evidence) {
                md.append("- ").append(item).append("\n");
            }
            return md.toString();
        }
    }

    private StructuredReportModel() {
    }

    public static Document build(TrainingPlan target, LocalDate from, LocalDate to,
                                 TrainingReportComposer.Sections selected,
                                 PlanScoringService scoring, FatigueEstimator fatigue,
                                 ProgressAnalyzer progress, TrainingSuggestionEngine suggestion,
                                 InjuryRiskAnalyzer risk) {
        LanguageManager lang = LanguageManager.getInstance();
        UnifiedAnalysisService analysisService = new UnifiedAnalysisService();
        AnalysisDataset fullDataset = analysisService.dataset(target);
        AnalysisDataset data = fullDataset.window(from, to);
        List<MetricObservation> observations = analysisService.observations(data);
        AnalysisDataset.Counts counts = data.counts();
        int effectiveSets = counts.effectiveWorkingSets();
        int skippedSets = counts.skippedSets();
        int pendingSets = counts.pendingSets();
        int warmupSets = counts.warmupSets();
        int completedSessions = counts.effectiveSessions();
        double totalVolume = counts.effectiveVolumeKg();
        long historyDays = data.historyDays();
        List<SessionRow> sessionRows = new ArrayList<>();
        List<SetRow> setRows = new ArrayList<>();
        List<ChartPoint> chart = new ArrayList<>();
        Map<String, List<AnalysisDataset.SetInfo>> setsBySession = new java.util.LinkedHashMap<>();
        for (AnalysisDataset.SetInfo set : data.sets()) {
            setsBySession.computeIfAbsent(set.sessionId(), key -> new ArrayList<>()).add(set);
        }
        for (AnalysisDataset.SessionInfo session : data.sessions()) {
            List<AnalysisDataset.SetInfo> sessionSets = setsBySession.getOrDefault(session.id(), List.of());
            Set<String> names = new LinkedHashSet<>();
            int sessionEffectiveSets = 0;
            double sessionVolume = 0;
            double sessionRpeSum = 0;
            int sessionRpeCount = 0;
            for (AnalysisDataset.SetInfo set : sessionSets) {
                names.add(set.exerciseName());
                String status;
                if (set.warmup()) {
                    status = TrainingSet.STATE_SKIPPED.equals(set.state())
                            ? lang.getString("report4.status.warmup.skipped")
                            : TrainingSet.STATE_COMPLETED.equals(set.state())
                            ? lang.getString("report4.status.warmup.completed")
                            : lang.getString("report4.status.warmup.pending");
                } else if (set.effective()) {
                    status = lang.getString("report4.status.completed");
                } else if (TrainingSet.STATE_SKIPPED.equals(set.state())) {
                    status = lang.getString("report4.status.skipped");
                } else {
                    status = lang.getString("report4.status.pending");
                }
                setRows.add(new SetRow(set.date().toString(), set.exerciseName(), set.setIndex(),
                        set.weightKg() > 0 ? Units.formatWeightCompact(set.weightKg()) + " " + Units.weightUnit() : "—",
                        set.reps(), set.effectiveRpe() == null ? "—"
                        : String.format(Locale.ROOT, "%.1f", set.effectiveRpe()), status));
                if (set.effective()) {
                    sessionEffectiveSets++;
                    sessionVolume += set.volumeKg();
                    if (set.effectiveRpe() != null) {
                        sessionRpeSum += set.effectiveRpe();
                        sessionRpeCount++;
                    }
                }
            }
            sessionRows.add(new SessionRow(session.date().toString(), String.join("、", names),
                    sessionEffectiveSets, Units.formatVolume(sessionVolume),
                    sessionRpeCount == 0 ? "—" : String.format(Locale.ROOT, "%.1f",
                            sessionRpeSum / sessionRpeCount)));
            chart.add(new ChartPoint(session.date().toString(), sessionVolume));
        }
        String averageRpe = counts.averageRpe() == null ? "—" : String.format(Locale.ROOT, "%.1f", counts.averageRpe());
        String score = selected.score() ? String.format(Locale.ROOT, "%.1f", scoring.calculatePlanScore(target)) : "—";
        String rating = selected.score() ? scoring.getPlanRating(target).getDescription() : "—";
        String rangeText = from == null ? lang.getString("analysis.time.all")
                : (from.equals(to) ? util.DateFormats.display(from)
                : util.DateFormats.display(from) + " – " + util.DateFormats.display(to));

        Map<AnalysisTask, SufficiencyAssessment> assessments =
                ProfessionalSufficiency.assessAll(data);
        boolean scoreOk = assessments.get(AnalysisTask.SCORE).sufficient();
        boolean fatigueOk = assessments.get(AnalysisTask.FATIGUE).sufficient();
        boolean progressOk = assessments.get(AnalysisTask.PROGRESS).sufficient();
        boolean riskOk = assessments.get(AnalysisTask.RISK).sufficient();
        boolean intensityOk = assessments.get(AnalysisTask.INTENSITY).sufficient();
        boolean weeklyOk = assessments.get(AnalysisTask.WEEKLY).sufficient();
        boolean suggestionOk = assessments.get(AnalysisTask.SUGGESTION).sufficient();

        // 专业服务使用同一“有效组”输入，避免报告统计与算法口径矛盾
        TrainingPlan analysisPlan = data.effectivePlan(target);

        List<AnalysisFinding> findings = new ArrayList<>();
        if (selected.score() && scoreOk) {
            findings.add(new AnalysisFinding("score", "INFO",
                    lang.getString("report4.finding.score"),
                    score + " / 100 · " + rating));
        }
        if (selected.fatigue() && fatigueOk) {
            double fatigueValue = fatigue.calculateAveragePlanFatigue(analysisPlan);
            FatigueLevel level = fatigue.estimatePlanFatigue(analysisPlan);
            findings.add(new AnalysisFinding("fatigue", "WARNING".equals(level.name()) ? "WARNING" : "INFO",
                    lang.getString("report4.finding.fatigue"),
                    String.format(Locale.ROOT, "%.0f", fatigueValue) + " " + lang.getString("report.fatigue.unit")
                            + " · " + level.getDescription()));
        }
        if (selected.risk() && riskOk) {
            InjuryRiskLevel level = risk.analyzeRisk(analysisPlan);
            findings.add(new AnalysisFinding("finding:risk", "risk",
                    level == InjuryRiskLevel.HIGH ? "WARNING" : "INFO",
                    lang.getString("report4.finding.risk"), level.getDescription(),
                    rangeText, "", AnalysisRules.RULE_VERSION, DataCompleteness.FULL,
                    List.of("effective_sessions", "effective_sets"), evidenceFor(data, 8),
                    List.of(lang.getString("report4.finding.risk.limit"))));
        }
        if (selected.progress() && progressOk) {
            ProgressLevel progressLevel = progress.analyzeProgress(analysisPlan);
            findings.add(new AnalysisFinding("finding:progress", "progress", "INFO",
                    lang.getString("report4.finding.progress"),
                    java.text.MessageFormat.format(lang.getString("report4.finding.progress.detail"),
                            progressLevel.getDescription()),
                    rangeText, "", AnalysisRules.RULE_VERSION, DataCompleteness.FULL,
                    List.of("effective_sessions", "effective_sets"), evidenceFor(data, 8), List.of()));
        }

        List<Section> sections = new ArrayList<>();
        if (selected.score()) {
            sections.add(new Section(lang.getString("analysis.section.score"),
                    List.of(lang.getString("report.score.overall") + " " + score + " / 100",
                            lang.getString("report.score.rating") + " " + rating), List.of()));
        }
        if (selected.fatigue()) {
            sections.add(fatigueOk ? toSection(lang.getString("analysis.section.fatigue"),
                    fatigue.generateDetailedFatigueReport(analysisPlan), true)
                    : new Section(lang.getString("analysis.section.fatigue"), List.of(), List.of()));
        }
        if (selected.progress()) {
            sections.add(progressOk ? toSection(lang.getString("analysis.section.progress"),
                    progress.generateDetailedProgressReport(analysisPlan), false)
                    : new Section(lang.getString("analysis.section.progress"), List.of(), List.of()));
        }
        if (selected.risk()) {
            sections.add(riskOk ? toSection(lang.getString("analysis.section.risk"),
                    risk.generateDetailedRiskReport(analysisPlan), true)
                    : new Section(lang.getString("analysis.section.risk"), List.of(), List.of()));
        }
        if (selected.intensity()) {
            sections.add(intensityOk ? toSection(lang.getString("analysis.section.intensity"),
                    new IntensityCalculator().generateDetailedIntensityReport(analysisPlan), true)
                    : new Section(lang.getString("analysis.section.intensity"), List.of(), List.of()));
        }
        if (selected.weekly()) {
            SmartCoachService coach = new SmartCoachService(scoring, progress, fatigue, risk);
            String weeklyText = coach.generateWeeklySummary(analysisPlan);
            if (!riskOk) {
                String riskLabel = lang.getString("analysis.section.risk");
                weeklyText = weeklyText.lines()
                        .filter(line -> !line.contains(riskLabel))
                        .collect(java.util.stream.Collectors.joining("\n"));
            }
            sections.add(weeklyOk ? toSection(lang.getString("analysis.section.weekly"),
                    weeklyText, false)
                    : new Section(lang.getString("analysis.section.weekly"), List.of(), List.of()));
        }
        if (selected.suggestion()) {
            sections.add(suggestionOk ? toSection(lang.getString("analysis.section.suggestion"),
                    suggestion.generateSuggestion(analysisPlan), false)
                    : new Section(lang.getString("analysis.section.suggestion"), List.of(), List.of()));
        }

        List<String> actions = new ArrayList<>();
        if (selected.suggestion()) {
            for (String line : cleanLines(suggestion.generateSuggestion(analysisPlan))) {
                if (line.length() >= 4 && !line.endsWith(":") && !line.endsWith("：")) {
                    actions.add(stripBullet(line));
                }
            }
        }
        if (actions.isEmpty()) {
            actions.add(lang.getString("report4.actions.none"));
        }
        if (actions.size() > 8) {
            actions = new ArrayList<>(actions.subList(0, 8));
        }

        List<String> conclusions = new ArrayList<>();
        if (selected.progress() && progressOk) {
            ProgressLevel progressLevel = progress.analyzeProgress(analysisPlan);
            conclusions.add(java.text.MessageFormat.format(
                    lang.getString("report4.conclusion.progress"), progressLevel.getDescription()));
        }
        if (conclusions.isEmpty()) {
            conclusions.add(lang.getString("report4.conclusion.none"));
        }

        List<Sufficiency> sufficiency = new ArrayList<>();
        if (selected.score()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.score"), scoreOk,
                    lang.getString("report4.suff.score")));
        }
        if (selected.fatigue()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.fatigue"), fatigueOk,
                    java.text.MessageFormat.format(lang.getString("report4.suff.fatigue"), completedSessions)));
        }
        if (selected.progress()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.progress"), progressOk,
                    java.text.MessageFormat.format(lang.getString("report4.suff.progress"), completedSessions)));
        }
        if (selected.risk()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.risk"), riskOk,
                    java.text.MessageFormat.format(lang.getString("report4.suff.risk"),
                            counts.effectiveSessions(), counts.effectiveWorkingSets(),
                            data.historyDays())));
        }
        if (selected.intensity()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.intensity"), intensityOk,
                    lang.getString("report4.suff.intensity")));
        }
        if (selected.weekly()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.weekly"), weeklyOk,
                    lang.getString("report4.suff.weekly")));
        }
        if (selected.suggestion()) {
            sufficiency.add(new Sufficiency(lang.getString("analysis.section.suggestion"), suggestionOk,
                    lang.getString("report4.suff.suggestion")));
        }
        List<String> insufficientLabels = sufficiency.stream().filter(item -> !item.sufficient())
                .map(Sufficiency::label).toList();
        String dataSufficiency = insufficientLabels.isEmpty()
                ? lang.getString("report4.data.sufficient.independent")
                : java.text.MessageFormat.format(lang.getString("report4.data.insufficient.names"),
                String.join("、", insufficientLabels));

        List<Metric> summary = List.of(
                new Metric(lang.getString("report3.kpi.score"), score, "/ 100"),
                new Metric(lang.getString("report3.kpi.sessions"), String.valueOf(completedSessions), ""),
                new Metric(lang.getString("report4.kpi.sets"), String.valueOf(effectiveSets), ""),
                new Metric(lang.getString("report4.kpi.volume"), Units.formatVolume(totalVolume), ""),
                new Metric(lang.getString("report4.kpi.rpe"), averageRpe, ""));

        List<String> evidence = List.of(
                lang.getString("report4.evidence.range") + " " + rangeText,
                lang.getString("report4.evidence.dataset") + " " + data.datasetVersion()
                        + " · " + AnalysisRules.RULE_VERSION,
                lang.getString("report4.evidence.sample") + " " + completedSessions + " · " + effectiveSets + " "
                        + lang.getString("report4.kpi.sets"),
                lang.getString("report4.evidence.setScope") + " " + skippedSets + " · " + pendingSets + " · " + warmupSets,
                lang.getString("report4.evidence.local"),
                lang.getString("report4.evidence.rules"),
                lang.getString("report4.evidence.missing"),
                lang.getString("report4.evidence.units"));

        return new Document(lang.getString("analysis.report.title"),
                lang.getString("report4.subtitle"), rangeText, LocalDate.now(),
                completedSessions, effectiveSets, skippedSets, pendingSets, warmupSets,
                Units.formatVolume(totalVolume), averageRpe, score, rating, dataSufficiency,
                summary, findings, conclusions, sections, sessionRows, setRows, chart,
                actions, sufficiency, evidence);
    }

    private static List<EvidenceRef> evidenceFor(AnalysisDataset data, int limit) {
        return data.sets().stream().filter(AnalysisDataset.SetInfo::effective).limit(limit)
                .map(set -> EvidenceRef.set(set.id(), set.date(), set.exerciseName())).toList();
    }

    private static Section toSection(String title, String text, boolean compact) {
        List<String> paragraphs = new ArrayList<>();
        List<String> bullets = new ArrayList<>();
        String sessionWord = LanguageManager.getInstance().getString("report.session");
        for (String line : cleanLines(text)) {
            if (compact && sessionWord != null && !sessionWord.isBlank()
                    && line.contains(sessionWord)) {
                break;
            }
            if (line.startsWith("· ") || line.startsWith("• ") || line.startsWith("- ") || line.startsWith("* ")) {
                bullets.add(stripBullet(line));
            } else if (line.matches("^\\d+[.、]\\s+.*")) {
                bullets.add(line.replaceFirst("^\\d+[.、]\\s+", "").trim());
            } else {
                paragraphs.add(line);
            }
        }
        return new Section(title, paragraphs, bullets);
    }

    private static List<String> cleanLines(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String raw : text.split("\\R")) {
            String line = raw.replaceAll("[╔╗╚╝╠╣║═─│┌┐└┘├┤┬┴┼]", "")
                    .replaceAll("\\s+$", "").strip();
            if (line.isEmpty() || line.matches("^[=_~—\\-]{3,}$")) {
                continue;
            }
            String planLabel = LanguageManager.getInstance().getString("report.plan.name.label");
            String sessionLabel = LanguageManager.getInstance().getString("report.session.count.label");
            if ((!planLabel.isBlank() && line.startsWith(planLabel))
                    || (!sessionLabel.isBlank() && line.startsWith(sessionLabel))) {
                continue;
            }
            // 去掉子报告自带的标题/重复章节名，避免主报告出现“标题当作结论”
            boolean sectionTitle = false;
            for (String key : new String[]{ "analysis.section.score", "analysis.section.fatigue",
                    "analysis.section.progress", "analysis.section.risk", "analysis.section.intensity",
                    "analysis.section.weekly", "analysis.section.suggestion" }) {
                if (line.equals(LanguageManager.getInstance().getString(key))) {
                    sectionTitle = true;
                    break;
                }
            }
            if (sectionTitle || (line.length() < 48 && (line.endsWith("分析报告") || line.endsWith("Report")))) {
                continue;
            }
            out.add(line);
        }
        return out;
    }

    private static String stripBullet(String line) {
        return line.replaceFirst("^[·•*\\-]\\s*", "").replaceFirst("^\\d+[.、]\\s*", "").trim();
    }

    private static String lang(String key) {
        return LanguageManager.getInstance().getString(key);
    }
}
