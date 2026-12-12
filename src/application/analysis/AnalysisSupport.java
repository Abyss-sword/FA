package application.analysis;

import intelligence.DataCompleteness;
import intelligence.ExerciseMeta;
import intelligence.MetricService;
import model.MuscleGroup;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * AN-01 分析视图共享工具：日期、窗口、序列、缺失区间、来源、完整度与轻量统计。
 *
 * <p>包内可见，不对外暴露；所有方法只读模型、不写数据库、不做 UI。</p>
 */
final class AnalysisSupport {

    /** 分析数据层算法版本（结果/序列版本字段）。 */
    static final String ALGORITHM_VERSION = "M3-AN-01 v1";
    /** 体重平滑算法版本（注明方法与版本，便于审计与复现）。 */
    static final String SMOOTHING_VERSION = "AN-01-SMOOTH-7D-MEDIAN v1";
    /** 力量/负荷明细的采样节奏：按训练日而非日历日，不计算日历缺失。 */
    static final int TRAINING_CADENCE = 0;
    /** 自然周聚合节奏。 */
    static final int WEEKLY_CADENCE = 7;
    /** 身体测量（每日一次）节奏。 */
    static final int DAILY_CADENCE = 1;

    private static final DateTimeFormatter SQL_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    private AnalysisSupport() {
    }

    /** 日期区间（含两端）。 */
    record DateRange(LocalDate start, LocalDate end) {
        DateRange {
            if (start == null || end == null || start.isAfter(end)) {
                throw new IllegalArgumentException("非法日期区间：" + start + ".." + end);
            }
        }
    }

    // ------------------------------------------------------------------
    // 数字 / 日期
    // ------------------------------------------------------------------

    /** 统一 2 位小数（与 M2 AlgorithmVersion.ROUNDING_SCALE 一致）。 */
    static double round2(double value) {
        return java.math.BigDecimal.valueOf(value)
                .setScale(intelligence.AlgorithmVersion.ROUNDING_SCALE, java.math.RoundingMode.HALF_UP)
                .doubleValue();
    }

    /** 可空版本的 2 位小数。 */
    static Double round2(Double value) {
        return value == null || !Double.isFinite(value) ? null : round2(value.doubleValue());
    }

    /** 解析 ISO 日期；失败返回 null（不猜日期）。 */
    static LocalDate parseDateOrNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            String trimmed = text.trim();
            if (trimmed.length() > 10) {
                trimmed = trimmed.substring(0, 10);
            }
            return LocalDate.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /**
     * 解析时间戳为 Instant：支持 Instant.toString()、带偏移 ISO、以及 SQLite CURRENT_TIMESTAMP。
     * 失败返回 null（调用方显式告警，不猜时间）。
     */
    static Instant parseInstantOrNull(String text, ZoneId zone) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            // 继续尝试其他格式
        }
        try {
            return java.time.OffsetDateTime.parse(trimmed).toInstant();
        } catch (DateTimeParseException ignored) {
            // 继续尝试其他格式
        }
        try {
            return LocalDateTime.parse(trimmed, SQL_TIMESTAMP)
                    .atZone(zone == null ? ZoneId.systemDefault() : zone).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /** Instant 对应的本地日期。 */
    static LocalDate localDateOf(Instant instant, ZoneId zone) {
        if (instant == null) {
            return null;
        }
        return LocalDate.ofInstant(instant, zone == null ? ZoneId.systemDefault() : zone);
    }

    /** 日期是否在窗口内且（如有计划版本过滤）该日期命中版本。 */
    static boolean inWindow(AnalysisWindow.Resolved window, LocalDate date) {
        return window != null && window.contains(date);
    }

    // ------------------------------------------------------------------
    // 训练数据
    // ------------------------------------------------------------------

    /** 完成且非空的训练会话（按日期、client_id 升序）。 */
    static List<TrainingSession> completedSessions(Collection<TrainingSession> sessions) {
        List<TrainingSession> result = new ArrayList<>();
        if (sessions == null) {
            return result;
        }
        for (TrainingSession session : sessions) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (!TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                continue;
            }
            result.add(session);
        }
        result.sort(Comparator.comparing(TrainingSession::getDate)
                .thenComparing(session -> session.getClientId() == null ? "" : session.getClientId()));
        return result;
    }

    /** 指定日期上的完成会话。 */
    static List<TrainingSession> sessionsOnDate(Collection<TrainingSession> sessions, LocalDate date) {
        List<TrainingSession> result = new ArrayList<>();
        if (sessions == null || date == null) {
            return result;
        }
        for (TrainingSession session : sessions) {
            if (session != null && !session.isEmpty()
                    && TrainingSession.STATUS_COMPLETED.equals(session.getStatus())
                    && date.equals(session.getDate())) {
                result.add(session);
            }
        }
        return result;
    }

    /** 已完成工作组：状态 COMPLETED、非热身、次数 > 0。 */
    static boolean isCompletedWorkingSet(TrainingSet set) {
        return set != null && TrainingSet.STATE_COMPLETED.equals(set.getState())
                && !set.isWarmup() && set.getReps() > 0;
    }

    /** 统计一组会话中的已完成工作组数（可按动作名过滤，null=不过滤）。 */
    static int countWorkingSets(Collection<TrainingSession> sessions, String exerciseName) {
        if (sessions == null) {
            return 0;
        }
        int count = 0;
        for (TrainingSession session : sessions) {
            if (session == null) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || record.getExercise() == null) {
                    continue;
                }
                if (exerciseName != null && !exerciseName.equalsIgnoreCase(record.getExercise().getName())) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (isCompletedWorkingSet(set)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    /** 合计会话中的已完成工作组数（不按动作过滤）。 */
    static int countWorkingSets(Collection<TrainingSession> sessions) {
        return countWorkingSets(sessions, null);
    }

    /** 动作是否命中动作/肌群过滤（使用 M2 元数据端口口径）。 */
    static boolean matchesFilter(AnalysisFilter filter, MetricService metricService,
                                 model.Exercise exercise) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        String name = exercise == null ? null : exercise.getName();
        if (!filter.matchesExercise(name)) {
            return false;
        }
        if (filter.hasMuscleGroup()) {
            ExerciseMeta meta = metricService.metaOf(exercise);
            return filter.matchesMeta(meta);
        }
        return true;
    }

    // ------------------------------------------------------------------
    // 分桶 / 缺失
    // ------------------------------------------------------------------

    /** 按自然周（周一起）分桶，只覆盖 [firstDate,lastDate]，并裁剪到窗口内。 */
    static List<DateRange> weeklyBuckets(AnalysisWindow.Resolved window, LocalDate firstDate,
                                         LocalDate lastDate) {
        List<DateRange> buckets = new ArrayList<>();
        if (window == null || firstDate == null || lastDate == null || firstDate.isAfter(lastDate)) {
            return buckets;
        }
        LocalDate weekStart = firstDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        while (!weekStart.isAfter(lastDate)) {
            LocalDate weekEnd = weekStart.plusDays(6);
            LocalDate clippedStart = window.start() == null || weekStart.isAfter(window.start())
                    ? weekStart : window.start();
            LocalDate clippedEnd = weekEnd.isBefore(window.end()) ? weekEnd : window.end();
            if (!clippedStart.isAfter(clippedEnd) && !clippedEnd.isBefore(firstDate)
                    && !clippedStart.isAfter(lastDate)) {
                buckets.add(new DateRange(clippedStart, clippedEnd));
            }
            weekStart = weekStart.plusDays(7);
        }
        return buckets;
    }

    /**
     * 计算序列缺失区间：相邻两点之间的日历天数超过 cadenceDays 时，视为缺失。
     * cadenceDays<=0 时返回空（训练日序列不按日历日判缺失）。
     */
    static List<AnalysisGap> gaps(List<AnalysisPoint> points, int cadenceDays, String reason) {
        List<AnalysisGap> gaps = new ArrayList<>();
        if (cadenceDays <= 0 || points == null || points.size() < 2) {
            return gaps;
        }
        String text = reason == null || reason.isBlank() ? "数据缺失" : reason.trim();
        for (int i = 1; i < points.size(); i++) {
            LocalDate previous = points.get(i - 1).date();
            LocalDate current = points.get(i).date();
            long between = ChronoUnit.DAYS.between(previous, current);
            if (between > cadenceDays) {
                LocalDate from = previous.plusDays(cadenceDays);
                if (!from.isBefore(current)) {
                    continue;
                }
                LocalDate to = current.minusDays(1);
                int days = (int) ChronoUnit.DAYS.between(from, to) + 1;
                gaps.add(new AnalysisGap(from, to, days, text));
            }
        }
        return gaps;
    }

    // ------------------------------------------------------------------
    // 序列 / 完整度 / 来源
    // ------------------------------------------------------------------

    /** 没有点的空序列（INSUFFICIENT），用于无数据视图的稳定槽位。 */
    static AnalysisSeries emptySeries(String id, String label, String unit, String algorithmVersion,
                                      String metricId, String note, int cadenceDays) {
        return AnalysisSeries.empty(id, label, unit, algorithmVersion, metricId, note, cadenceDays);
    }

    /** 全部序列中最差的完整度；没有序列或全部空 → INSUFFICIENT。 */
    static DataCompleteness overallCompleteness(List<AnalysisSeries> series) {
        DataCompleteness overall = null;
        if (series != null) {
            for (AnalysisSeries item : series) {
                if (item.points().isEmpty()) {
                    continue;
                }
                overall = overall == null ? item.dataCompleteness()
                        : DataCompleteness.worst(overall, item.dataCompleteness());
            }
        }
        return overall == null ? DataCompleteness.INSUFFICIENT : overall;
    }

    /** 去重来源（保持首次出现顺序）。 */
    static List<String> distinctSources(Collection<String> sources) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        if (sources != null) {
            for (String source : sources) {
                if (source != null && !source.isBlank()) {
                    unique.add(source.trim());
                }
            }
        }
        return List.copyOf(new ArrayList<>(unique));
    }

    /** 序列 id 的动作段：保留 Unicode 字母/数字，其余替换为下划线（中文动作名保持可读）。 */
    static String slug(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                builder.append(Character.toLowerCase(ch));
            } else if (builder.length() > 0 && builder.charAt(builder.length() - 1) != '_') {
                builder.append('_');
            }
        }
        String result = builder.toString();
        while (result.endsWith("_")) {
            result = result.substring(0, result.length() - 1);
        }
        return result.isEmpty() ? "unknown" : result;
    }

    /** 中位数；空集合返回 null。 */
    static Double median(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        List<Double> sorted = new ArrayList<>();
        for (Double value : values) {
            if (value != null && Double.isFinite(value)) {
                sorted.add(value);
            }
        }
        if (sorted.isEmpty()) {
            return null;
        }
        sorted.sort(Double::compareTo);
        int size = sorted.size();
        if (size % 2 == 1) {
            return sorted.get(size / 2);
        }
        return (sorted.get(size / 2 - 1) + sorted.get(size / 2)) / 2.0;
    }

    /** 不可为空的列表（防御）。 */
    static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    /** 肌群展示名。 */
    static String muscleLabel(MuscleGroup muscle) {
        return muscle == null ? "" : muscle.getDescription();
    }

    /** 视图构建结果：序列 + 明细 + 来源覆盖（告警由上下文统一收集）。 */
    record ViewBuildResult(List<AnalysisSeries> series, List<AnalysisSection> sections,
                           AnalysisSourceCoverage coverage) {
        ViewBuildResult {
            series = series == null ? List.of() : List.copyOf(series);
            sections = sections == null ? List.of() : List.copyOf(sections);
            coverage = coverage == null ? AnalysisSourceCoverage.empty() : coverage;
        }
    }
    /** 判断集合是否包含任一来源。 */
    static boolean anySource(List<String> sourceIds, Set<String> candidates) {
        if (sourceIds == null || candidates == null) {
            return false;
        }
        for (String sourceId : sourceIds) {
            if (candidates.contains(sourceId)) {
                return true;
            }
        }
        return false;
    }
}
