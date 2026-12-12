package application.analysis;

import intelligence.DataCompleteness;
import intelligence.ExerciseMeta;
import intelligence.MetricWindow;
import intelligence.SetDosageReport;
import model.MuscleGroup;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * MUSCLE_VOLUME 视图（肌群训练量）：按自然周输出直接组/间接组/等效组，复用 M2 {@link SetDosageReport}。
 *
 * <p>口径：</p>
 * <ul>
 *   <li>直接组 = 动作主肌群计入；间接组 = 次肌群计入；同一动作同时命中主/次时不重复计直接组；</li>
 *   <li>等效组 = 直接组 + alpha × 间接组（alpha 默认 0.5，仅启发式敏感性分析，可禁用）；
 *       它不是精确肌肉刺激，UI 必须显示该口径；</li>
 *   <li>只统计已完成、非热身、次数>0 的工作组；热身与未完成组单列计数；</li>
 *   <li>按自然周（周一起）分桶，窗口边界周为部分周；无训练记录的周不补 0，用缺失区间表达；</li>
 *   <li>动作过滤在本视图忽略（剂量按计划整体统计），肌群过滤只保留该肌群序列。</li>
 * </ul>
 */
final class MuscleVolumeViewBuilder {

    private static final String METHOD_NOTE = "直接组/间接组来自动作主/次肌群映射；等效组=直接+alpha×间接（启发式，非精确刺激）；只含已完成非热身工作组。";

    private MuscleVolumeViewBuilder() {
    }

    static AnalysisSupport.ViewBuildResult build(AnalysisContext ctx) {
        if (ctx.filter().hasExercise()) {
            ctx.warn("MUSCLE_VOLUME 不支持动作过滤（剂量按计划全部动作统计），已忽略：" + ctx.filter().exerciseName());
        }
        List<TrainingSession> sessions = ctx.sessionsInWindow();
        List<AnalysisSection> sections = new ArrayList<>();
        if (sessions.isEmpty()) {
            ctx.warn("所选时间窗内没有完成的训练记录：肌群剂量为空，不显示 0 组冒充“未训练”。");
            List<AnalysisSeries> empty = new ArrayList<>();
            if (ctx.filter().hasMuscleGroup()) {
                addEmptyMuscleSeries(empty, ctx.filter().muscleGroup(), ctx);
            }
            sections.add(emptySummarySection(ctx));
            sections.add(methodSection(ctx));
            return new AnalysisSupport.ViewBuildResult(empty, sections, AnalysisSourceCoverage.empty());
        }
        LocalDate first = sessions.get(0).getDate();
        LocalDate last = sessions.get(sessions.size() - 1).getDate();
        List<AnalysisSupport.DateRange> buckets = AnalysisSupport.weeklyBuckets(ctx.window(), first, last);
        Map<MuscleGroup, List<AnalysisPoint>> direct = new EnumMap<>(MuscleGroup.class);
        Map<MuscleGroup, List<AnalysisPoint>> indirect = new EnumMap<>(MuscleGroup.class);
        Map<MuscleGroup, List<AnalysisPoint>> equivalent = new EnumMap<>(MuscleGroup.class);
        double alpha = ctx.options().equivalentSetAlpha();
        boolean equivalentEnabled = ctx.options().equivalentSetsEnabled();
        for (AnalysisSupport.DateRange bucket : buckets) {
            List<TrainingSession> weekSessions = sessionsBetween(sessions, bucket.start(), bucket.end());
            if (weekSessions.isEmpty()) {
                continue;
            }
            SetDosageReport report = ctx.metricService().setDosage(ctx.metricPlan(),
                    MetricWindow.range(bucket.start(), bucket.end()), alpha, equivalentEnabled);
            Map<MuscleGroup, Set<String>> directSources = new EnumMap<>(MuscleGroup.class);
            Map<MuscleGroup, Set<String>> indirectSources = new EnumMap<>(MuscleGroup.class);
            collectSources(ctx, weekSessions, directSources, indirectSources);
            for (SetDosageReport.MuscleDosage dosage : report.muscles()) {
                LocalDate bucketDate = bucket.end();
                if (dosage.directSets() > 0) {
                    addPoint(direct, dosage.muscle(), bucketDate, dosage.directSets(),
                            dosage.directSets(), directSources.getOrDefault(dosage.muscle(), Set.of()));
                }
                if (dosage.indirectSets() > 0) {
                    addPoint(indirect, dosage.muscle(), bucketDate, dosage.indirectSets(),
                            dosage.indirectSets(), indirectSources.getOrDefault(dosage.muscle(), Set.of()));
                }
                if (dosage.equivalentSets() > 0) {
                    Set<String> sources = new LinkedHashSet<>();
                    sources.addAll(directSources.getOrDefault(dosage.muscle(), Set.of()));
                    sources.addAll(indirectSources.getOrDefault(dosage.muscle(), Set.of()));
                    addPoint(equivalent, dosage.muscle(), bucketDate, dosage.equivalentSets(),
                            Math.max(1, dosage.directSets() + dosage.indirectSets()), sources);
                }
            }
        }
        List<MuscleGroup> muscles = new ArrayList<>();
        for (MuscleGroup muscle : MuscleGroup.values()) {
            if (ctx.filter().hasMuscleGroup() && muscle != ctx.filter().muscleGroup()) {
                continue;
            }
            if (direct.containsKey(muscle) || indirect.containsKey(muscle) || equivalent.containsKey(muscle)) {
                muscles.add(muscle);
            }
        }
        List<AnalysisSeries> series = new ArrayList<>();
        for (MuscleGroup muscle : muscles) {
            series.add(muscleSeries(muscle, "direct", "直接组", direct.get(muscle), ctx));
            series.add(muscleSeries(muscle, "indirect", "间接组", indirect.get(muscle), ctx));
            series.add(muscleSeries(muscle, "equivalent", "等效组", equivalent.get(muscle), ctx));
        }
        if (muscles.isEmpty()) {
            if (ctx.filter().hasMuscleGroup()) {
                ctx.warn("肌群 " + ctx.filter().muscleGroup().getDescription() + " 在窗口内没有可计入的工作组。");
                addEmptyMuscleSeries(series, ctx.filter().muscleGroup(), ctx);
            } else {
                ctx.warn("窗口内没有可映射到肌群的工作组（动作库缺少肌群元数据）。");
            }
        }
        sections.add(summarySection(ctx, sessions, alpha, equivalentEnabled));
        sections.add(methodSection(ctx));
        int workingSets = AnalysisSupport.countWorkingSets(sessions);
        AnalysisSourceCoverage coverage = new AnalysisSourceCoverage(0, sessions.size(), workingSets,
                0, 0, 0, 0, 0);
        return new AnalysisSupport.ViewBuildResult(series, sections, coverage);
    }

    private static void addPoint(Map<MuscleGroup, List<AnalysisPoint>> target, MuscleGroup muscle,
                                 LocalDate date, double value, int sampleCount, Set<String> sources) {
        if (sources == null || sources.isEmpty()) {
            return;
        }
        double rounded = AnalysisSupport.round2(value);
        target.computeIfAbsent(muscle, key -> new ArrayList<>()).add(
                AnalysisPoint.aggregate(date, rounded, "sets", rounded, sampleCount, List.copyOf(sources)));
    }

    private static AnalysisSeries muscleSeries(MuscleGroup muscle, String metric, String metricLabel,
                                               List<AnalysisPoint> points, AnalysisContext ctx) {
        String id = "muscle." + muscle.name().toLowerCase(java.util.Locale.ROOT) + "." + metric;
        String label = muscle.getDescription() + " · " + metricLabel;
        if (points == null || points.isEmpty()) {
            return AnalysisSupport.emptySeries(id, label, "sets", AnalysisSupport.ALGORITHM_VERSION,
                    SetDosageReport.class.getSimpleName(), METHOD_NOTE, AnalysisSupport.WEEKLY_CADENCE);
        }
        List<AnalysisPoint> sorted = new ArrayList<>(points);
        sorted.sort(java.util.Comparator.comparing(AnalysisPoint::date));
        List<AnalysisGap> gaps = AnalysisSupport.gaps(sorted, AnalysisSupport.WEEKLY_CADENCE,
                "该自然周没有该肌群的工作组记录（不补 0）");
        String note = "equivalent".equals(metric) && !ctx.options().equivalentSetsEnabled()
                ? "等效组已禁用：value=直接组；alpha 仅作启发式敏感性分析，不是精确刺激。"
                : METHOD_NOTE;
        return new AnalysisSeries(id, label, "sets", sorted, gaps,
                AnalysisSeries.completenessOf(sorted, gaps), AnalysisSupport.ALGORITHM_VERSION,
                SetDosageReport.class.getSimpleName(), note, AnalysisSupport.WEEKLY_CADENCE);
    }

    private static void addEmptyMuscleSeries(List<AnalysisSeries> series, MuscleGroup muscle,
                                             AnalysisContext ctx) {
        series.add(muscleSeries(muscle, "direct", "直接组", null, ctx));
        series.add(muscleSeries(muscle, "indirect", "间接组", null, ctx));
        series.add(muscleSeries(muscle, "equivalent", "等效组", null, ctx));
    }

    private static List<TrainingSession> sessionsBetween(List<TrainingSession> sessions,
                                                         LocalDate start, LocalDate end) {
        List<TrainingSession> result = new ArrayList<>();
        for (TrainingSession session : sessions) {
            if (session != null && !session.getDate().isBefore(start) && !session.getDate().isAfter(end)) {
                result.add(session);
            }
        }
        return result;
    }

    private static void collectSources(AnalysisContext ctx, List<TrainingSession> sessions,
                                       Map<MuscleGroup, Set<String>> direct,
                                       Map<MuscleGroup, Set<String>> indirect) {
        for (TrainingSession session : sessions) {
            String source = AnalysisSourceIds.session(session);
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || record.getExercise() == null) {
                    continue;
                }
                boolean hasWorkingSet = false;
                for (TrainingSet set : record.getSets()) {
                    if (AnalysisSupport.isCompletedWorkingSet(set)) {
                        hasWorkingSet = true;
                        break;
                    }
                }
                if (!hasWorkingSet) {
                    continue;
                }
                ExerciseMeta meta = ctx.metricService().metaOf(record.getExercise());
                for (MuscleGroup muscle : meta.primaryMuscles()) {
                    direct.computeIfAbsent(muscle, key -> new LinkedHashSet<>()).add(source);
                }
                for (MuscleGroup muscle : meta.secondaryMuscles()) {
                    if (!meta.primaryMuscles().contains(muscle)) {
                        indirect.computeIfAbsent(muscle, key -> new LinkedHashSet<>()).add(source);
                    }
                }
            }
        }
    }

    private static AnalysisSection summarySection(AnalysisContext ctx, List<TrainingSession> sessions,
                                                  double alpha, boolean equivalentEnabled) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("window", "时间窗口径", ctx.window().label()));
        rows.add(AnalysisSection.Row.text("filter", "肌群过滤",
                ctx.filter().hasMuscleGroup() ? ctx.filter().muscleGroup().getDescription() : "全部肌群"));
        rows.add(AnalysisSection.Row.text("equivalent_policy", "等效组口径",
                "直接组 + " + alpha + " × 间接组" + (equivalentEnabled ? "（启发式，可禁用）" : "（已禁用：等于直接组）")));
        MetricWindow metricWindow = ctx.window().metricWindow();
        SetDosageReport report = ctx.metricService().setDosage(ctx.metricPlan(), metricWindow,
                alpha, equivalentEnabled);
        rows.add(AnalysisSection.Row.text("working_sets", "窗口内工作组", report.workingSets() + " 组"));
        rows.add(AnalysisSection.Row.text("warmup_sets", "热身组（不计入）", report.warmupSets() + " 组"));
        rows.add(AnalysisSection.Row.text("incomplete_sets", "未完成组（不计入）", report.incompleteSets() + " 组"));
        rows.add(AnalysisSection.Row.text("missing_rir", "缺 RIR 的工作组", report.missingRirSets() + " 组"));
        rows.add(AnalysisSection.Row.text("unclassified", "无法映射肌群的组", report.unclassifiedSets() + " 组"));
        Map<MuscleGroup, Set<String>> sources = new EnumMap<>(MuscleGroup.class);
        for (TrainingSession session : sessions) {
            String source = AnalysisSourceIds.session(session);
            for (TrainingRecord record : session.getRecords()) {
                ExerciseMeta meta = ctx.metricService().metaOf(record.getExercise());
                for (MuscleGroup muscle : meta.primaryMuscles()) {
                    sources.computeIfAbsent(muscle, key -> new LinkedHashSet<>()).add(source);
                }
                for (MuscleGroup muscle : meta.secondaryMuscles()) {
                    sources.computeIfAbsent(muscle, key -> new LinkedHashSet<>()).add(source);
                }
            }
        }
        for (SetDosageReport.MuscleDosage dosage : report.muscles()) {
            if (ctx.filter().hasMuscleGroup() && dosage.muscle() != ctx.filter().muscleGroup()) {
                continue;
            }
            String text = "直接 " + dosage.directSets() + " 组；间接 " + dosage.indirectSets()
                    + " 组；等效 " + AnalysisSupport.round2(dosage.equivalentSets()) + " 组";
            rows.add(AnalysisSection.Row.text("muscle." + dosage.muscle().name().toLowerCase(java.util.Locale.ROOT),
                    dosage.muscle().getDescription(), text,
                    List.copyOf(sources.getOrDefault(dosage.muscle(), Set.of()))));
        }
        return new AnalysisSection("muscle.summary", "肌群剂量汇总",
                "汇总为本窗口内全部自然周合计；等效组是启发式，不是精确肌肉刺激。",
                rows, report.workingSets() > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT);
    }

    private static AnalysisSection emptySummarySection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("window", "时间窗口径", ctx.window().label()));
        rows.add(AnalysisSection.Row.text("working_sets", "窗口内工作组", "N/A（没有完成的训练记录）"));
        return new AnalysisSection("muscle.summary", "肌群剂量汇总",
                "没有训练记录时不显示 0 组；缺失与真实 0 组必须区分。",
                rows, DataCompleteness.INSUFFICIENT);
    }

    private static AnalysisSection methodSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("mapping", "肌群映射",
                "直接组=动作主肌群；间接组=次肌群；多对多映射来自动作库（EX-01），未映射的动作计为 unclassified。"));
        rows.add(AnalysisSection.Row.text("alpha", "等效组启发式",
                "alpha=" + ctx.options().equivalentSetAlpha() + " 仅用于敏感性分析；禁用时等效组=直接组并标注。"));
        rows.add(AnalysisSection.Row.text("buckets", "分桶",
                "按自然周（周一起）分桶；窗口边界周为部分周；无记录周不补 0，用缺失区间表达。"));
        rows.add(AnalysisSection.Row.text("algorithm", "算法版本", AnalysisSupport.ALGORITHM_VERSION));
        return new AnalysisSection("muscle.method", "口径与方法", "", rows, DataCompleteness.FULL);
    }
}
