package application.analysis;

import intelligence.DataCompleteness;
import intelligence.ComparableSession;
import intelligence.E1rmCalculator;
import intelligence.ExerciseMeta;
import intelligence.FeatureSnapshot;
import intelligence.Metric;
import intelligence.MetricService;
import intelligence.PersonalRecordCategory;
import intelligence.TrackingType;
import model.Exercise;
import model.MuscleGroup;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * STRENGTH 视图（力量表现）：按动作输出 e1RM / 重量 / 次数序列与 PR 事件。
 *
 * <p>复用 M2 {@link MetricService}（e1RM 口径、可比负重吨位）与 {@link E1rmCalculator}：</p>
 * <ul>
 *   <li>e1RM：Epley，2–10 次；单次实测重量直接作为实测；高次数不估计；</li>
 *   <li>重量/次数：只统计已完成、非热身、次数>0 的工作组；</li>
 *   <li>PR：按日期聚合后与历史运行最大值比较，四类口径（最大重量/最多次数/最高 e1RM/单次训练量）
 *       分开记录，不混算；</li>
 *   <li>重量一律 kg（rawValue 保留原值），lb 只由界面换算；不同动作/器械不横比。</li>
 * </ul>
 */
final class StrengthViewBuilder {

    private StrengthViewBuilder() {
    }

    static AnalysisSupport.ViewBuildResult build(AnalysisContext ctx) {
        MetricService metricService = ctx.metricService();
        List<TrainingSession> allSessions = ctx.completedSessions();
        List<TrainingSession> windowSessions = ctx.sessionsInWindow();
        Map<String, ExerciseAggregate> aggregates = aggregate(metricService, ctx.filter(), allSessions);
        boolean filterApplied = ctx.filter().hasExercise() || ctx.filter().hasMuscleGroup();
        if (filterApplied && aggregates.isEmpty()) {
            ctx.warn("过滤条件（" + ctx.filter().describe() + "）没有命中任何完成的训练工作组。");
        }
        List<ExerciseAggregate> ordered = new ArrayList<>();
        for (ExerciseAggregate aggregate : aggregates.values()) {
            if (aggregate.hasWindowData(ctx.window())) {
                ordered.add(aggregate);
            }
        }
        ordered.sort(Comparator.comparing((ExerciseAggregate item) -> item.lastDate(ctx.window())).reversed()
                .thenComparing(item -> item.name));
        if (ordered.isEmpty()) {
            ctx.warn("所选时间窗内没有可用的训练工作表：不显示力量序列，也不虚构趋势。");
        }
        int limit = ctx.options().maxStrengthExercises();
        boolean capped = ordered.size() > limit;
        if (capped) {
            ordered = new ArrayList<>(ordered.subList(0, limit));
            ctx.warn("窗口内动作数超过上限 " + limit + "，仅展示最近训练的 " + limit + " 个动作；请用动作或肌群过滤缩小范围。");
        }
        List<AnalysisSeries> series = new ArrayList<>();
        List<AnalysisSection.Row> exerciseRows = new ArrayList<>();
        List<AnalysisSection.Row> prRows = new ArrayList<>();
        List<AnalysisSection.Row> featureRows = new ArrayList<>();
        for (ExerciseAggregate aggregate : ordered) {
            addExerciseSeries(series, aggregate, ctx);
            exerciseRows.addAll(exerciseSummaryRows(aggregate, ctx));
            prRows.addAll(prRows(aggregate, ctx.window()));
            featureRows.addAll(featureRows(aggregate, ctx));
        }
        List<AnalysisSection> sections = new ArrayList<>();
        sections.add(summarySection(ctx, windowSessions));
        if (prRows.isEmpty()) {
            prRows.add(AnalysisSection.Row.text("pr_none", "个人纪录", "窗口内没有新的个人纪录（或该动作没有可比的负重工作记录）"));
        }
        sections.add(new AnalysisSection("strength.prs", "个人纪录（窗口内）",
                "PR 先按日期聚合再与历史运行最大值比较；四类口径分开，不跨动作/器械比较。",
                prRows, DataCompleteness.FULL));
        if (!featureRows.isEmpty()) {
            sections.add(new AnalysisSection("strength.baseline", "个人基线（ALG-02）",
                    "基线=同动作/同追踪类型/同器械历史的个人中位数；样本不足返回数据不足，不返回 0；趋势为 e1RM 线性斜率（kg/周）。",
                    featureRows, DataCompleteness.FULL));
        }
        if (!exerciseRows.isEmpty()) {
            sections.add(new AnalysisSection("strength.exercises", "动作明细",
                    "每个动作的窗口内工作组与最优表现；数值单位 kg/reps，lb 只由界面换算。",
                    exerciseRows, DataCompleteness.FULL));
        }
        sections.add(methodSection(ctx));
        int windowSets = AnalysisSupport.countWorkingSets(windowSessions);
        AnalysisSourceCoverage coverage = new AnalysisSourceCoverage(0, windowSessions.size(), windowSets,
                0, 0, 0, 0, 0);
        return new AnalysisSupport.ViewBuildResult(series, sections, coverage);
    }

    private static void addExerciseSeries(List<AnalysisSeries> series, ExerciseAggregate aggregate,
                                          AnalysisContext ctx) {
        List<AnalysisPoint> e1rmPoints = new ArrayList<>();
        List<AnalysisPoint> weightPoints = new ArrayList<>();
        List<AnalysisPoint> repsPoints = new ArrayList<>();
        for (WindowDate date : aggregate.windowDates(ctx.window())) {
            if (date.bestE1rm != null) {
                double value = AnalysisSupport.round2(date.bestE1rm);
                e1rmPoints.add(AnalysisPoint.aggregate(date.date, value, "kg", value, date.e1rmSamples, List.copyOf(date.sources)));
            }
            if (date.maxWeight != null) {
                double value = AnalysisSupport.round2(date.maxWeight);
                weightPoints.add(AnalysisPoint.aggregate(date.date, value, "kg", value, date.weightSamples, List.copyOf(date.sources)));
            }
            if (date.maxReps != null) {
                repsPoints.add(AnalysisPoint.aggregate(date.date, date.maxReps, "reps", date.maxReps,
                        date.repSamples, List.copyOf(date.sources)));
            }
        }
        series.add(exerciseSeries(aggregate.name, "e1rm", aggregate.name + " · e1RM", "kg", e1rmPoints,
                MetricService.METRIC_E1RM_KG, "e1RM=Epley（2–10 次）；单次实测直接采用；高次数/缺 RIR 按 ALG-01 规则标记；不同器械/动作不横比。", ctx));
        series.add(exerciseSeries(aggregate.name, "top_weight", aggregate.name + " · 最大重量", "kg",
                weightPoints, MetricService.METRIC_PR_MAX_WEIGHT, "仅已完成、非热身、重量>0 的工作组；按日取最大值。", ctx));
        series.add(exerciseSeries(aggregate.name, "best_reps", aggregate.name + " · 最多次数", "reps",
                repsPoints, MetricService.METRIC_PR_MAX_REPS, "仅已完成、非热身的次数>0 工作组；不按重量归一，只用于个人纵向对比。", ctx));
    }

    private static AnalysisSeries exerciseSeries(String exerciseName, String suffix, String label, String unit,
                                                 List<AnalysisPoint> points, String metricId, String note,
                                                 AnalysisContext ctx) {
        String id = "strength." + AnalysisSupport.slug(exerciseName) + "." + suffix;
        if (points.isEmpty()) {
            return AnalysisSupport.emptySeries(id, label, unit, AnalysisSupport.ALGORITHM_VERSION, metricId, note,
                    AnalysisSupport.TRAINING_CADENCE);
        }
        return new AnalysisSeries(id, label, unit, points, List.of(), DataCompleteness.FULL,
                AnalysisSupport.ALGORITHM_VERSION, metricId, note, AnalysisSupport.TRAINING_CADENCE);
    }

    // ------------------------------------------------------------------
    // 聚合
    // ------------------------------------------------------------------

    private static final class ExerciseAggregate {
        private final String name;
        private ExerciseMeta meta;
        private final TreeMap<LocalDate, WindowDate> dates = new TreeMap<>();

        private ExerciseAggregate(String name) {
            this.name = name;
        }

        private WindowDate date(LocalDate value) {
            return dates.computeIfAbsent(value, key -> new WindowDate(key));
        }

        private boolean hasWindowData(AnalysisWindow.Resolved window) {
            for (LocalDate date : dates.keySet()) {
                if (window.contains(date)) {
                    return true;
                }
            }
            return false;
        }

        private LocalDate lastDate(AnalysisWindow.Resolved window) {
            LocalDate latest = null;
            for (LocalDate date : dates.keySet()) {
                if (window.contains(date)) {
                    latest = date;
                }
            }
            return latest == null ? LocalDate.MIN : latest;
        }

        private List<WindowDate> windowDates(AnalysisWindow.Resolved window) {
            List<WindowDate> result = new ArrayList<>();
            for (LocalDate date : dates.keySet()) {
                if (window.contains(date)) {
                    result.add(dates.get(date));
                }
            }
            return result;
        }
    }

    private static final class WindowDate {
        private final LocalDate date;
        private Double bestE1rm;
        private int e1rmSamples;
        private Double maxWeight;
        private int weightSamples;
        private Integer maxReps;
        private int repSamples;
        private double volumeKg;
        private int workingSets;
        private final Set<String> sources = new TreeSet<>();

        private WindowDate(LocalDate date) {
            this.date = date;
        }
    }

    private static Map<String, ExerciseAggregate> aggregate(MetricService metricService, AnalysisFilter filter,
                                                             List<TrainingSession> sessions) {
        Map<String, ExerciseAggregate> result = new LinkedHashMap<>();
        for (TrainingSession session : sessions) {
            if (session == null) {
                continue;
            }
            String sessionSource = AnalysisSourceIds.session(session);
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || record.getExercise() == null) {
                    continue;
                }
                Exercise exercise = record.getExercise();
                if (!AnalysisSupport.matchesFilter(filter, metricService, exercise)) {
                    continue;
                }
                ExerciseMeta meta = metricService.metaOf(exercise);
                ExerciseAggregate aggregate = result.computeIfAbsent(exercise.getName(),
                        ExerciseAggregate::new);
                if (aggregate.meta == null) {
                    aggregate.meta = meta;
                }
                WindowDate date = aggregate.date(session.getDate());
                boolean trackingWeighted = meta.trackingType() == TrackingType.WEIGHT_REPS;
                Set<String> estimateFlags = new TreeSet<>();
                for (TrainingSet set : record.getSets()) {
                    if (!AnalysisSupport.isCompletedWorkingSet(set)) {
                        continue;
                    }
                    date.workingSets++;
                    date.sources.add(sessionSource);
                    if (set.getReps() > 0) {
                        date.repSamples++;
                        if (date.maxReps == null || set.getReps() > date.maxReps) {
                            date.maxReps = set.getReps();
                        }
                    }
                    if (trackingWeighted && set.getWeight() > 0) {
                        date.weightSamples++;
                        if (date.maxWeight == null || set.getWeight() > date.maxWeight) {
                            date.maxWeight = set.getWeight();
                        }
                        date.volumeKg += set.getWeight() * set.getReps();
                    }
                    Double estimate = E1rmCalculator.estimate(set.getWeight(), set.getReps(), true,
                            false, set.getRir(), set.getRpe(), set.isFailed(), estimateFlags);
                    if (estimate != null) {
                        date.e1rmSamples++;
                        if (date.bestE1rm == null || estimate > date.bestE1rm) {
                            date.bestE1rm = estimate;
                        }
                    }
                }
            }
        }
        return result;
    }

    // ------------------------------------------------------------------
    // PR / 明细
    // ------------------------------------------------------------------

    private static List<AnalysisSection.Row> prRows(ExerciseAggregate aggregate,
                                                    AnalysisWindow.Resolved window) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        Double runningWeight = null;
        Integer runningReps = null;
        Double runningE1rm = null;
        Double runningVolume = null;
        for (WindowDate date : aggregate.dates.values()) {
            List<String> sources = List.copyOf(date.sources);
            if (date.maxWeight != null && (runningWeight == null || date.maxWeight > runningWeight)) {
                runningWeight = date.maxWeight;
                if (window.contains(date.date)) {
                    rows.add(prRow(aggregate.name, PersonalRecordCategory.MAX_WEIGHT, date.date,
                            AnalysisSupport.round2(date.maxWeight), "kg", sources));
                }
            }
            if (date.maxReps != null && (runningReps == null || date.maxReps > runningReps)) {
                runningReps = date.maxReps;
                if (window.contains(date.date)) {
                    rows.add(prRow(aggregate.name, PersonalRecordCategory.MAX_REPS, date.date,
                            date.maxReps.doubleValue(), "reps", sources));
                }
            }
            if (date.bestE1rm != null && (runningE1rm == null || date.bestE1rm > runningE1rm)) {
                runningE1rm = date.bestE1rm;
                if (window.contains(date.date)) {
                    rows.add(prRow(aggregate.name, PersonalRecordCategory.MAX_E1RM, date.date,
                            AnalysisSupport.round2(date.bestE1rm), "kg", sources));
                }
            }
            if (date.volumeKg > 0 && (runningVolume == null || date.volumeKg > runningVolume)) {
                runningVolume = date.volumeKg;
                if (window.contains(date.date)) {
                    rows.add(prRow(aggregate.name, PersonalRecordCategory.SESSION_VOLUME, date.date,
                            AnalysisSupport.round2(date.volumeKg), "kg", sources));
                }
            }
        }
        return rows;
    }

    private static AnalysisSection.Row prRow(String exerciseName, PersonalRecordCategory category,
                                             LocalDate date, double value, String unit,
                                             List<String> sources) {
        return AnalysisSection.Row.dated(date, "pr." + category.name(),
                exerciseName + " · " + category.getDescription() + " 个人纪录",
                String.valueOf(value), unit, sources);
    }

    private static List<AnalysisSection.Row> exerciseSummaryRows(ExerciseAggregate aggregate,
                                                                  AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        int workingSets = 0;
        Double bestE1rm = null;
        Double maxWeight = null;
        Integer maxReps = null;
        List<String> sources = new ArrayList<>();
        for (WindowDate date : aggregate.windowDates(ctx.window())) {
            workingSets += date.workingSets;
            sources.addAll(date.sources);
            if (date.bestE1rm != null && (bestE1rm == null || date.bestE1rm > bestE1rm)) {
                bestE1rm = date.bestE1rm;
            }
            if (date.maxWeight != null && (maxWeight == null || date.maxWeight > maxWeight)) {
                maxWeight = date.maxWeight;
            }
            if (date.maxReps != null && (maxReps == null || date.maxReps > maxReps)) {
                maxReps = date.maxReps;
            }
        }
        StringBuilder text = new StringBuilder("工作组 " + workingSets);
        if (bestE1rm != null) {
            text.append("；最佳 e1RM ").append(AnalysisSupport.round2(bestE1rm)).append(" kg");
        }
        if (maxWeight != null) {
            text.append("；最大重量 ").append(AnalysisSupport.round2(maxWeight)).append(" kg");
        }
        if (maxReps != null) {
            text.append("；最多次数 ").append(maxReps).append(" 次");
        }
        rows.add(AnalysisSection.Row.text("exercise." + AnalysisSupport.slug(aggregate.name),
                aggregate.name, text.toString(), AnalysisSupport.distinctSources(sources)));
        return rows;
    }

    /** 复用 M2 FeatureService：个人基线（重量/e1RM 中位数）与 e1RM 趋势（kg/周）。 */
    private static List<AnalysisSection.Row> featureRows(ExerciseAggregate aggregate, AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        FeatureSnapshot snapshot;
        try {
            snapshot = ctx.featureService().features(ctx.metricPlan(), aggregate.name);
        } catch (RuntimeException e) {
            return rows;
        }
        StringBuilder value = new StringBuilder("历史可比会话 " + snapshot.comparableSessionCount() + " 次");
        value.append("；基线重量 ").append(snapshot.baselineWeightKg().value() == null ? "数据不足"
                : snapshot.baselineWeightKg().value() + " kg");
        value.append("；基线 e1RM ").append(snapshot.baselineE1rmKg().value() == null ? "数据不足"
                : snapshot.baselineE1rmKg().value() + " kg");
        value.append("；e1RM 趋势 ").append(snapshot.trendE1rmKgPerWeek().value() == null ? "数据不足"
                : snapshot.trendE1rmKgPerWeek().value() + " kg/周");
        value.append("；数据充分性 ").append(snapshot.completeness().name());
        List<String> sources = new ArrayList<>();
        for (ComparableSession session : snapshot.recentSessions()) {
            sources.add(session.sourceId());
        }
        rows.add(AnalysisSection.Row.text("baseline." + AnalysisSupport.slug(aggregate.name),
                aggregate.name + " · 个人基线（ALG-02）", value.toString(),
                AnalysisSupport.distinctSources(sources)));
        return rows;
    }

    private static AnalysisSection summarySection(AnalysisContext ctx, List<TrainingSession> windowSessions) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("window", "时间窗口径", ctx.window().label()));
        rows.add(AnalysisSection.Row.text("sessions", "完成训练会话", windowSessions.size() + " 次"));
        int workingSets = AnalysisSupport.countWorkingSets(windowSessions);
        rows.add(AnalysisSection.Row.text("working_sets", "完成工作组", workingSets + " 组"));
        Metric volume = ctx.metricService().volume(ctx.metricPlan(), ctx.window().metricWindow());
        if (volume.value() == null) {
            rows.add(AnalysisSection.Row.text("tonnage", "可比负重吨位",
                    "N/A（" + volume.qualityFlags() + "）"));
        } else {
            rows.add(AnalysisSection.Row.dated(ctx.window().end(), "tonnage", "可比负重吨位",
                    String.valueOf(volume.value()), "kg", volume.sourceIds()));
        }
        rows.add(AnalysisSection.Row.text("filter", "过滤条件", ctx.filter().describe()));
        return new AnalysisSection("strength.summary", "力量汇总",
                "吨位只统计可比负重（WEIGHT_REPS、已完成非热身、重量>0 的组）；不同动作/器械不横比。",
                rows, workingSets > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT);
    }

    private static AnalysisSection methodSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("e1rm", "e1RM 口径",
                "Epley = w × (1 + r/30)，仅 2–10 次；单次实测不放大；高次数/缺 RIR 不估计；同动作同器械才可比。"));
        rows.add(AnalysisSection.Row.text("pr", "PR 口径",
                "分最大重量/最多次数/最高 e1RM/单次训练量四类，先按日期聚合再与历史运行最大值比较。"));
        rows.add(AnalysisSection.Row.text("units", "单位",
                "存储/导出为 kg；界面 lb 只做展示换算，rawValue 不变。"));
        rows.add(AnalysisSection.Row.text("algorithm", "算法版本", AnalysisSupport.ALGORITHM_VERSION));
        return new AnalysisSection("strength.method", "口径与方法", "", rows, DataCompleteness.FULL);
    }
}
