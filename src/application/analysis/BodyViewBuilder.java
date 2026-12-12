package application.analysis;

import intelligence.DataCompleteness;
import model.BodyMeasurement;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * BODY 视图（身体变化）：体重/体脂/围度实测序列 + 7 日滑动中位数平滑趋势。
 *
 * <p>诚实性规则：</p>
 * <ul>
 *   <li>没有测量记录 → 空序列 + INSUFFICIENT，不画趋势、不插值；</li>
 *   <li>趋势只在窗口内有效样本数 ≥ trendMinSamples 时输出；不足时只显示实测点并告警；</li>
 *   <li>体脂数值是用户录入的实测值；数据库没有测量方式字段，因此明确写“方式未记录”，绝不从照片推断体脂；</li>
 *   <li>单位存储口径 kg/cm/%；lb/in 只由界面换算，不改变这里 rawValue。</li>
 * </ul>
 */
final class BodyViewBuilder {

    private static final String BODY_FAT_METHOD_NOTE = "体脂测量方式：当前数据库（schema v9）未保存测量方法字段，无法区分体脂秤/皮褶/公式；数值为用户录入的实测值，不从照片或 AI 自动推断。";

    /** 身体测量指标定义（固定顺序，保证 UI 槽位稳定）。 */
    private record MetricDef(String id, String label, String unit, Function<BodyMeasurement, Double> getter) {
    }

    private static final List<MetricDef> METRICS = List.of(
            new MetricDef("body.weight", "体重", "kg", BodyMeasurement::getWeight),
            new MetricDef("body.fat", "体脂率", "%", BodyMeasurement::getBodyFatPercentage),
            new MetricDef("body.arm", "上臂围", "cm", BodyMeasurement::getArmCircumference),
            new MetricDef("body.chest", "胸围", "cm", BodyMeasurement::getChestCircumference),
            new MetricDef("body.waist", "腰围", "cm", BodyMeasurement::getWaistCircumference),
            new MetricDef("body.hip", "臀围", "cm", BodyMeasurement::getHipCircumference),
            new MetricDef("body.thigh", "大腿围", "cm", BodyMeasurement::getThighCircumference),
            new MetricDef("body.calf", "小腿围", "cm", BodyMeasurement::getCalfCircumference),
            new MetricDef("body.forearm", "前臂围", "cm", BodyMeasurement::getForearmCircumference),
            new MetricDef("body.neck", "颈围", "cm", BodyMeasurement::getNeckCircumference));

    private BodyViewBuilder() {
    }

    static AnalysisSupport.ViewBuildResult build(AnalysisContext ctx) {
        List<BodyMeasurement> inWindow = ctx.measurementsInWindow();
        if (!ctx.filter().isEmpty()) {
            ctx.warn("BODY 视图没有动作/肌群/计划版本维度，已忽略过滤条件：" + ctx.filter().describe());
        }
        if (inWindow.isEmpty()) {
            ctx.warn("所选时间窗内没有身体测量记录：不显示测量点与趋势，也不虚构趋势。");
        }
        List<AnalysisSeries> series = new ArrayList<>();
        for (MetricDef metric : METRICS) {
            List<AnalysisPoint> measuredPoints = measuredPoints(inWindow, metric);
            List<AnalysisGap> measuredGaps = AnalysisSupport.gaps(measuredPoints, AnalysisSupport.DAILY_CADENCE, "每日身体测量序列中断（该日期没有记录）");
            String measuredNote = metric.id().equals("body.fat")
                    ? "实测值：sourceIds=body:<日期>；" + BODY_FAT_METHOD_NOTE
                    : "实测值：sourceIds=body:<日期>，按日历日唯一（同日只有一条测量记录）。";
            series.add(new AnalysisSeries(metric.id(), metric.label() + "（实测）", metric.unit(), measuredPoints, measuredGaps, AnalysisSeries.completenessOf(measuredPoints, measuredGaps), AnalysisSupport.ALGORITHM_VERSION, "", measuredNote, AnalysisSupport.DAILY_CADENCE));
            List<AnalysisPoint> trend = trendPoints(ctx, metric);
            List<AnalysisGap> trendGaps = AnalysisSupport.gaps(trend, AnalysisSupport.DAILY_CADENCE, "该区间缺少足够样本，未输出平滑趋势点");
            DataCompleteness trendCompleteness;
            if (trend.isEmpty()) {
                trendCompleteness = DataCompleteness.INSUFFICIENT;
            } else if (!trendGaps.isEmpty() || trend.size() < measuredPoints.size()) {
                trendCompleteness = DataCompleteness.PARTIAL;
            } else {
                trendCompleteness = DataCompleteness.FULL;
            }
            String trendNote = "平滑方法：" + ctx.options().trendWindowDays() + " 日滑动中位数；要求窗口内至少有 " + ctx.options().trendMinSamples() + " 个有效样本才输出趋势点；缺失日期不插值、不补零；算法版本 " + AnalysisSupport.SMOOTHING_VERSION + "。";
            series.add(new AnalysisSeries(metric.id() + ".trend", metric.label() + "（" + ctx.options().trendWindowDays() + "日中位数趋势）", metric.unit(), trend, trendGaps, trendCompleteness, AnalysisSupport.SMOOTHING_VERSION, "", trendNote, AnalysisSupport.DAILY_CADENCE));
        }
        warnTrendInsufficient(ctx, inWindow);
        List<AnalysisSection> sections = List.of(summarySection(ctx, inWindow), methodSection(ctx));
        AnalysisSourceCoverage coverage = new AnalysisSourceCoverage(inWindow.size(), 0, 0, 0, 0, 0, 0, 0);
        return new AnalysisSupport.ViewBuildResult(series, sections, coverage);
    }

    private static List<AnalysisPoint> measuredPoints(List<BodyMeasurement> measurements, MetricDef metric) {
        List<AnalysisPoint> points = new ArrayList<>();
        for (BodyMeasurement measurement : measurements) {
            Double value = metric.getter().apply(measurement);
            if (value == null || !Double.isFinite(value)) {
                continue;
            }
            points.add(AnalysisPoint.of(measurement.getDate(), AnalysisSupport.round2(value), metric.unit(), AnalysisSourceIds.body(measurement.getDate())));
        }
        return points;
    }

    /** 7 日滑动中位数：允许使用窗口起点之前的历史样本（平滑不额外造点）。 */
    private static List<AnalysisPoint> trendPoints(AnalysisContext ctx, MetricDef metric) {
        int windowDays = ctx.options().trendWindowDays();
        int minSamples = ctx.options().trendMinSamples();
        List<AnalysisPoint> points = new ArrayList<>();
        List<BodyMeasurement> all = ctx.measurements();
        for (BodyMeasurement current : ctx.measurementsInWindow()) {
            Double currentValue = metric.getter().apply(current);
            if (currentValue == null || !Double.isFinite(currentValue)) {
                continue;
            }
            LocalDate windowStart = current.getDate().minusDays(windowDays - 1L);
            List<Double> values = new ArrayList<>();
            List<String> sources = new ArrayList<>();
            for (BodyMeasurement candidate : all) {
                if (candidate.getDate().isBefore(windowStart) || candidate.getDate().isAfter(current.getDate())) {
                    continue;
                }
                Double value = metric.getter().apply(candidate);
                if (value == null || !Double.isFinite(value)) {
                    continue;
                }
                values.add(value);
                sources.add(AnalysisSourceIds.body(candidate.getDate()));
            }
            if (values.size() < minSamples) {
                continue;
            }
            Double median = AnalysisSupport.median(values);
            if (median == null) {
                continue;
            }
            double rounded = AnalysisSupport.round2(median);
            points.add(AnalysisPoint.aggregate(current.getDate(), rounded, metric.unit(), rounded, values.size(), sources));
        }
        return points;
    }

    private static void warnTrendInsufficient(AnalysisContext ctx, List<BodyMeasurement> inWindow) {
        if (inWindow.isEmpty()) {
            return;
        }
        long weightSamples = inWindow.stream().filter(item -> item.getWeight() != null).count();
        if (weightSamples == 0) {
            ctx.warn("窗口内没有体重记录：体重趋势不可用（不虚构趋势）。");
        } else if (weightSamples < ctx.options().trendMinSamples()) {
            ctx.warn("体重平滑趋势不可用：窗口内只有 " + weightSamples + " 个有效样本，要求至少 " + ctx.options().trendMinSamples() + " 个；只显示实测点，不插值。");
        }
    }

    private static AnalysisSection summarySection(AnalysisContext ctx, List<BodyMeasurement> inWindow) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("count", "窗口内测量记录", inWindow.size() + " 条"));
        rows.add(AnalysisSection.Row.text("window", "时间窗口径", ctx.window().label()));
        BodyMeasurement first = inWindow.isEmpty() ? null : inWindow.get(0);
        BodyMeasurement last = inWindow.isEmpty() ? null : inWindow.get(inWindow.size() - 1);
        List<BodyMeasurement> weights = new ArrayList<>();
        for (BodyMeasurement measurement : inWindow) {
            if (measurement.getWeight() != null && Double.isFinite(measurement.getWeight())) {
                weights.add(measurement);
            }
        }
        if (!weights.isEmpty()) {
            BodyMeasurement latest = weights.get(weights.size() - 1);
            rows.add(AnalysisSection.Row.dated(latest.getDate(), "latest_weight", "最新体重", String.valueOf(AnalysisSupport.round2(latest.getWeight())), "kg", List.of(AnalysisSourceIds.body(latest.getDate()))));
            if (weights.size() >= 2) {
                BodyMeasurement earliest = weights.get(0);
                double change = earliest.getWeight() - latest.getWeight();
                rows.add(AnalysisSection.Row.dated(latest.getDate(), "weight_change", "体重变化（窗口内首末差）", String.valueOf(AnalysisSupport.round2(change)), "kg", List.of(AnalysisSourceIds.body(earliest.getDate()), AnalysisSourceIds.body(latest.getDate()))));
            } else {
                rows.add(AnalysisSection.Row.text("weight_change", "体重变化（窗口内首末差）", "数据不足：需要至少 2 条体重记录（当前 " + weights.size() + " 条）"));
            }
        } else {
            rows.add(AnalysisSection.Row.text("latest_weight", "最新体重", "窗口内没有体重记录"));
        }
        BodyMeasurement latestFat = null;
        for (BodyMeasurement measurement : inWindow) {
            if (measurement.getBodyFatPercentage() != null && Double.isFinite(measurement.getBodyFatPercentage())) {
                latestFat = measurement;
            }
        }
        if (latestFat != null) {
            rows.add(AnalysisSection.Row.dated(latestFat.getDate(), "latest_fat", "最新体脂率（方式未记录）", String.valueOf(AnalysisSupport.round2(latestFat.getBodyFatPercentage())), "%", List.of(AnalysisSourceIds.body(latestFat.getDate()))));
        } else {
            rows.add(AnalysisSection.Row.text("latest_fat", "最新体脂率", "窗口内没有体脂记录"));
        }
        if (first != null && last != null) {
            rows.add(AnalysisSection.Row.text("range", "测量日期范围", first.getDate() + " 至 " + last.getDate()));
        }
        return new AnalysisSection("body.summary", "身体数据汇总", "每个实测点的 sourceIds 形如 body:<日期>，可在身体数据表按日期定位原始记录。", rows, inWindow.isEmpty() ? DataCompleteness.INSUFFICIENT : DataCompleteness.FULL);
    }

    private static AnalysisSection methodSection(AnalysisContext ctx) {
        List<AnalysisSection.Row> rows = new ArrayList<>();
        rows.add(AnalysisSection.Row.text("smoothing", "平滑方法", ctx.options().trendWindowDays() + " 日滑动中位数；窗口内 ≥ " + ctx.options().trendMinSamples() + " 个有效样本才输出；缺失不插值/不补零；版本 " + AnalysisSupport.SMOOTHING_VERSION));
        rows.add(AnalysisSection.Row.text("body_fat_method", "体脂测量方式", "未记录（数据库无测量方法字段）；数值为用户录入，不从照片推断。"));
        rows.add(AnalysisSection.Row.text("units", "单位与换算", "存储与导出统一 kg/cm/%；界面 kg↔lb、cm↔in 只做展示换算，不改变 rawValue 与数据库值。"));
        rows.add(AnalysisSection.Row.text("algorithm", "算法版本", AnalysisSupport.ALGORITHM_VERSION));
        return new AnalysisSection("body.method", "口径与方法", "体脂不由照片自动推断；缺失数据不生成伪造的趋势点。", rows, DataCompleteness.FULL);
    }
}
