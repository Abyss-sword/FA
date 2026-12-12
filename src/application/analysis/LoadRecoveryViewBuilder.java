package application.analysis;

import intelligence.DataCompleteness;
import intelligence.LoadComponents;
import intelligence.LoadRecoveryService;
import intelligence.Metric;
import intelligence.MetricWindow;
import model.TrainingSession;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * LOAD_RECOVERY 视图（负荷/恢复）：按自然周输出负荷分量 + 描述性 ACWR + 恢复提示。
 *
 * <p>复用 M2 {@link LoadRecoveryService} 与 {@code MetricService.loadComponents}：</p>
 * <ul>
 *   <li>负荷分量分开输出工作组/可比负重吨位/时长×会话 RPE，不合成单一“负荷分”；</li>
 *   <li>ACWR 仅是 7 日/28 日描述性比值，分母含急性窗口；慢性负荷为 0 或历史不足 28 个日历日时
 *       返回 N/A（INSUFFICIENT），绝不把 0 当“低风险/恢复充分”；</li>
 *   <li>ACWR/恢复提示始终使用截至窗口结束的 28 日/7 日历史，与所选图表窗口无关（口径在结果中注明）；</li>
 *   <li>当前 schema 没有主观恢复记录表：主观输入显式列为缺失，不推断。</li>
 * </ul>
 */
final class LoadRecoveryViewBuilder {

    private LoadRecoveryViewBuilder() {
    }

    static AnalysisSupport.ViewBuildResult build(AnalysisContext ctx) {
        List<TrainingSession> sessions = ctx.sessionsInWindow();
        if (sessions.isEmpty()) {
            ctx.warn("所选时间窗内没有完成的训练记录：负荷周趋势为空；ACWR/恢复提示仍按截至窗口结束的历史计算。");
        }
        List<AnalysisSeries> series = new ArrayList<>();
        List<AnalysisPoint> setsPoints = new ArrayList<>();
        List<AnalysisPoint> tonnagePoints = new ArrayList<>();
        List<AnalysisPoint> srpePoints = new ArrayList<>();
        if (!sessions.isEmpty()) {
            LocalDate first = sessions.get(0).getDate();
            LocalDate last = sessions.get(sessions.size() - 1).getDate();
            for (AnalysisSupport.DateRange bucket : AnalysisSupport.weeklyBuckets(ctx.window(), first, last)) {
                List<TrainingSession> weekSessions = sessionsBetween(sessions, bucket.start(), bucket.end());
                if (weekSessions.isEmpty()) {
                    continue;
                }
                LoadComponents components = ctx.metricService().loadComponents(ctx.metricPlan(), weekSessions);
                LocalDate bucketDate = bucket.end();
                addPoint(setsPoints, bucketDate, components.workingSets(), "sets");
                addPoint(tonnagePoints, bucketDate, components.comparableTonnage(), "kg");
                addPoint(srpePoints, bucketDate, components.srpeLoad(), "RPE*min");
            }
        }
        series.add(weeklySeries("load.weekly.working_sets", "工作组（周）", "sets", setsPoints,
                MetricWindow.NATURAL_WEEK, ctx));
        series.add(weeklySeries("load.weekly.tonnage_kg", "可比负重吨位（周）", "kg", tonnagePoints,
                MetricWindow.NATURAL_WEEK, ctx));
        series.add(weeklySeries("load.weekly.srpe", "时长×会话 RPE（周）", "RPE*min", srpePoints,
                MetricWindow.NATURAL_WEEK, ctx));
        LoadRecoveryService.AcwrDescription acwr = ctx.loadRecoveryService().acwr(ctx.metricPlan(),
                ctx.window().end());
        if (!acwr.isAvailable()) {
            ctx.warn("ACWR 不可用：" + acwr.interpretation() + " 不把 0 当作低风险或恢复充分。");
        }
        if (acwr.historySpanDays() < intelligence.AlgorithmVersion.ACWR_MIN_HISTORY_DAYS) {
            ctx.warn("训练历史仅覆盖 " + acwr.historySpanDays() + " 个日历日（不足 28 日）：ACWR 标记为 N/A。");
        }
        LocalDateTime nowLocal = LocalDateTime.ofInstant(ctx.now(), ctx.zone());
        LoadRecoveryService.LastTrainingInfo lastTraining = ctx.loadRecoveryService()
                .lastTraining(ctx.metricPlan(), nowLocal);
        LoadRecoveryService.RecoveryHints hints = ctx.loadRecoveryService().recoveryHints(
                ctx.metricPlan(), nowLocal, LoadRecoveryService.SubjectiveState.empty());
        List<AnalysisSection> sections = new ArrayList<>();
        sections.add(currentSection(ctx, acwr, lastTraining));
        sections.add(recoverySection(hints));
        sections.add(methodSection(ctx, acwr));
        int workingSets = AnalysisSupport.countWorkingSets(sessions);
        AnalysisSourceCoverage coverage = new AnalysisSourceCoverage(0, sessions.size(), workingSets,
                0, 0, 0, 0, 0);
        return new AnalysisSupport.ViewBuildResult(series, sections, coverage);
    }

    private static void addPoint(List<AnalysisPoint> points, LocalDate date, Metric metric, String unit) {
        if (metric == null || metric.value() == null) {
            return;
        }
        double value = AnalysisSupport.round2(metric.value());
        points.add(AnalysisPoint.aggregate(date, value, unit, value,
                Math.max(1, metric.sampleCount()), metric.sourceIds()));
    }

    private static AnalysisSeries weeklySeries(String id, String label, String unit,
                                               List<AnalysisPoint> points, String metricKind,
                                               AnalysisContext ctx) {
        String note = "按自然周分桶；仅训练日统计；sRPE 需真实时长+会话 RPE；缺失不补 0。";
        if (points.isEmpty()) {
            return AnalysisSupport.emptySeries(id, label, unit, AnalysisSupport.ALGORITHM_VERSION,
                    metricKind, note, AnalysisSupport.WEEKLY_CADENCE);
        }
        List<AnalysisPoint> sorted = new ArrayList<>(points);
        sorted.sort(java.util.Comparator.comparing(AnalysisPoint::date));
        List<AnalysisGap> gaps = AnalysisSupport.gaps(sorted, AnalysisSupport.WEEKLY_CADENCE,
                "该自然周没有可计算的负荷记录（不补 0）");
        return new AnalysisSeries(id, label, unit, sorted, gaps,
                AnalysisSeries.completenessOf(sorted, gaps), AnalysisSupport.ALGORITHM_VERSION,
                metricKind, note, AnalysisSupport.WEEKLY_CADENCE);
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

    private static AnalysisSection currentSection(AnalysisContext ctx,
                                                    LoadRecoveryService.AcwrDescription acwr,
                                                    LoadRecoveryService.LastTrainingInfo lastTraining) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("window", "图表时间窗", ctx.window().label()));
        rows.add(AnalysisSection.Row.text("reference", "负荷口径",
                "ACWR/恢复提示使用截至 " + ctx.window().end() + " 的 7 日/28 日历史，与图表窗口无关。"));
        rows.add(AnalysisSection.Row.text("last_training", "距上次训练", lastTraining.displayText(),
                lastTraining.evidenceRefs()));
        if (acwr.denominatorIncludesAcuteWindow()) {
            rows.add(AnalysisSection.Row.dated(ctx.window().end(), "acute", "急性 7 日可比负重吨位",
                    String.valueOf(acwr.acuteLoadKg()), "kg", acwr.metric().sourceIds()));
            rows.add(AnalysisSection.Row.dated(ctx.window().end(), "chronic", "慢性周均可比负重吨位（28 日/4）",
                    String.valueOf(acwr.chronicWeeklyLoadKg()), "kg", acwr.metric().sourceIds()));
        }
        if (acwr.isAvailable()) {
            rows.add(AnalysisSection.Row.dated(ctx.window().end(), "acwr", "ACWR（描述性）",
                    String.valueOf(acwr.metric().value()), "ratio", acwr.metric().sourceIds()));
        } else {
            rows.add(AnalysisSection.Row.text("acwr", "ACWR（描述性）",
                    "N/A（数据不足：历史 " + acwr.historySpanDays() + " 日；慢性负荷 " + acwr.chronicWeeklyLoadKg() + " kg/周）"));
        }
        rows.add(AnalysisSection.Row.text("acwr_history", "历史覆盖天数", acwr.historySpanDays() + " 日"));
        rows.add(AnalysisSection.Row.text("interpretation", "解释", acwr.interpretation()));
        for (String limitation : acwr.limitations()) {
            rows.add(AnalysisSection.Row.text("limitation", "限制", limitation));
        }
        return new AnalysisSection("load.current", "当前负荷与恢复",
                "ACWR 仅用于回顾负荷变化，不用于个人伤害预测，也不代表安全区间。",
                rows, acwr.isAvailable() ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT);
    }

    private static AnalysisSection recoverySection(LoadRecoveryService.RecoveryHints hints) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("headline", "概要", hints.headline()));
        for (LoadRecoveryService.RecoveryHint hint : hints.hints()) {
            rows.add(AnalysisSection.Row.text("hint." + hint.kind().toLowerCase(java.util.Locale.ROOT),
                    hintLabel(hint.kind()), hint.message(), hint.evidenceRefs()));
        }
        rows.add(AnalysisSection.Row.text("missing_inputs", "缺失输入",
                hints.missingInputs().isEmpty() ? "无" : String.join("、", hints.missingInputs())));
        for (String disclaimer : hints.disclaimers()) {
            rows.add(AnalysisSection.Row.text("disclaimer", "免责声明", disclaimer));
        }
        return new AnalysisSection("load.recovery", "恢复提示",
                "没有训练记录不等于已恢复；恢复提示不输出精确恢复百分比，也不是医学建议。",
                rows, hints.completeness());
    }

    private static String hintLabel(String kind) {
        if (kind == null) {
            return "提示";
        }
        return switch (kind) {
            case LoadRecoveryService.RecoveryHint.KIND_LAST_TRAINING -> "距上次训练";
            case LoadRecoveryService.RecoveryHint.KIND_RECENT_DOSAGE -> "近期训练剂量";
            case LoadRecoveryService.RecoveryHint.KIND_ACWR -> "ACWR（描述性）";
            case LoadRecoveryService.RecoveryHint.KIND_SUBJECTIVE -> "主观状态";
            case LoadRecoveryService.RecoveryHint.KIND_DISCLAIMER -> "免责声明";
            default -> kind;
        };
    }

    private static AnalysisSection methodSection(AnalysisContext ctx,
                                                  LoadRecoveryService.AcwrDescription acwr) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("components", "负荷分量",
                "工作组、可比负重吨位、时长×会话 RPE 分开输出；不合成单一负荷分。"));
        rows.add(AnalysisSection.Row.text("acwr", "ACWR 定义",
                "ACWR = 7 日总量 /（28 日总量/4）；分母含急性窗口；不用于伤害预测、无固定安全区间。"));
        rows.add(AnalysisSection.Row.text("history_gate", "可用门槛",
                "历史不足 28 个日历日或慢性负荷为 0 → N/A，不显示为 0 低风险。"));
        rows.add(AnalysisSection.Row.text("subjective", "主观输入",
                "当前 schema 无恢复/主观记录表（v9）：睡眠/酸痛/准备度缺失，不推断。"));
        rows.add(AnalysisSection.Row.text("algorithm", "算法版本",
                acwr.metric().algorithmVersion() + "；" + AnalysisSupport.ALGORITHM_VERSION));
        return new AnalysisSection("load.method", "口径与方法", "", rows, DataCompleteness.FULL);
    }
}
