package intelligence;

import model.Exercise;
import model.InjuryRiskLevel;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 训练负荷与恢复（ALG-03）：把“距上次训练 / 负荷趋势 / 恢复提示 / 旧风险标签”做成透明、可追溯的描述。
 *
 * <p>诚实化规则：
 * <ul>
 *   <li>有 endedAt 才按真实小时计算“距上次训练”；旧数据只有日期时只给“约 X 天前/时间范围”，
 *       不输出精确恢复百分比；</li>
 *   <li>ACWR 只作 7 日/28 日描述性比值，慢性负荷为 0 或历史不足 28 个日历日时返回 INSUFFICIENT，
 *       不把 0 当作“低风险”，也不用于个人伤害预测或安全区间；</li>
 *   <li>恢复提示 = 最近训练时间 + 训练剂量 + 可选主观输入；缺失项显式列出，未训练不等于已恢复；</li>
 *   <li>旧 {@code InjuryRiskAnalyzer} 标签只迁移为“训练负荷/恢复关注”，保留解释，不保留伤害概率口径。</li>
 * </ul>
 */
public final class LoadRecoveryService {

    /** ACWR 描述性比值（无量纲）。 */
    public static final String METRIC_ACWR = "alg03.acwr.ratio_descriptive";
    /** 急性 7 日可比负重吨位（kg）。 */
    public static final String METRIC_ACUTE_LOAD = "alg03.load.acute7d_kg";
    /** 慢性周均可比负重吨位（kg/周，28 日总/4）。 */
    public static final String METRIC_CHRONIC_LOAD = "alg03.load.chronic_weekly_kg";

    private final MetricService metricService;

    public LoadRecoveryService() {
        this(new MetricService());
    }

    public LoadRecoveryService(MetricService metricService) {
        this.metricService = metricService == null ? new MetricService() : metricService;
    }

    // ------------------------------------------------------------------
    // 距上次训练
    // ------------------------------------------------------------------

    /** “距上次训练”信息：精确时间 / 仅日期 / 无记录三档，精度随数据而生。 */
    public record LastTrainingInfo(String precision, LocalDate date, LocalDateTime endedAt,
                                   Double hoursSince, long daysSince, String displayText,
                                   String rangeText, List<String> evidenceRefs) {

        public static final String PRECISION_EXACT = "EXACT";
        public static final String PRECISION_DATE_ONLY = "DATE_ONLY";
        public static final String PRECISION_UNKNOWN = "UNKNOWN";

        public LastTrainingInfo {
            precision = precision == null ? PRECISION_UNKNOWN : precision;
            displayText = displayText == null ? "" : displayText;
            rangeText = rangeText == null ? "" : rangeText;
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        }

        public boolean hasTraining() {
            return date != null;
        }

        public boolean exactTimeKnown() {
            return PRECISION_EXACT.equals(precision);
        }
    }

    /** 最近一次训练（只看 COMPLETED 会话）；存在 endedAt 时按真实小时，旧数据只有日期时给约数/时间范围。 */
    public LastTrainingInfo lastTraining(TrainingPlan plan, LocalDateTime now) {
        LocalDateTime reference = now == null ? LocalDateTime.now() : now;
        List<TrainingSession> sessions = completedSessions(plan);
        LocalDate latestDate = null;
        for (TrainingSession session : sessions) {
            if (latestDate == null || session.getDate().isAfter(latestDate)) {
                latestDate = session.getDate();
            }
        }
        if (latestDate == null) {
            return new LastTrainingInfo(LastTrainingInfo.PRECISION_UNKNOWN, null, null, null, 0,
                    "暂无训练记录（未记录训练不等于已恢复）", "", List.of());
        }
        TrainingSession latestSession = null;
        LocalDateTime endedAt = null;
        List<String> sources = new ArrayList<>();
        for (TrainingSession session : sessions) {
            if (!session.getDate().equals(latestDate)) {
                continue;
            }
            sources.add(MetricService.sessionSourceId(session));
            var ended = SessionTime.endedAt(session);
            if (ended.isPresent() && (endedAt == null || ended.get().isAfter(endedAt))) {
                endedAt = ended.get();
                latestSession = session;
            }
        }
        if (endedAt != null) {
            double hours = Duration.between(endedAt, reference).toMinutes() / 60.0;
            if (hours < 0) {
                return new LastTrainingInfo(LastTrainingInfo.PRECISION_EXACT, latestDate, endedAt, null,
                        0, "记录结束时间晚于当前时间（时间异常），无法计算距上次训练",
                        "结束时间：" + endedAt + "（异常）", sources);
            }
            return new LastTrainingInfo(LastTrainingInfo.PRECISION_EXACT, latestDate, endedAt,
                    MetricService.round(hours), 0,
                    "距上次训练约 " + formatHours(hours) + "（" + endedAt + " 结束）",
                    "精确到结束时间 " + endedAt, sources);
        }
        long days = ChronoUnit.DAYS.between(latestDate, reference.toLocalDate());
        if (days < 0) {
            return new LastTrainingInfo(LastTrainingInfo.PRECISION_DATE_ONLY, latestDate, null, null, days,
                    "最近一次训练记录日期晚于今天（时间异常），无法判断距上次训练",
                    "记录日期：" + latestDate + "（异常）", sources);
        }
        return new LastTrainingInfo(LastTrainingInfo.PRECISION_DATE_ONLY, latestDate, null, null, days,
                "最近一次训练：" + latestDate + "（约 " + days + " 天前；具体时间未记录，无法精确到小时）",
                "时间范围： " + latestDate + " 当天 00:00–24:00（未记录起止时间）", sources);
    }

    private static String formatHours(double hours) {
        if (hours < 1) {
            return Math.round(hours * 60) + " 分钟";
        }
        if (hours < 48) {
            return MetricService.round(hours) + " 小时";
        }
        return MetricService.round(hours / 24) + " 天";
    }

    // ------------------------------------------------------------------
    // ACWR（仅描述性）
    // ------------------------------------------------------------------

    /** ACWR 描述结果：数值、口径、解释与限制；不可计算时 metric.value()==null。 */
    public record AcwrDescription(Metric metric, double acuteLoadKg, double chronicWeeklyLoadKg,
                                  int historySpanDays, boolean denominatorIncludesAcuteWindow,
                                  String interpretation, List<String> limitations) {

        public AcwrDescription {
            interpretation = interpretation == null ? "" : interpretation;
            limitations = limitations == null ? List.of() : List.copyOf(limitations);
        }

        public boolean isAvailable() {
            return metric != null && metric.value() != null;
        }
    }

    /**
     * 描述性 ACWR = 7 日负荷 /（28 日负荷/4）。
     *
     * <p>慢性负荷为 0 或历史不足 28 个日历日时返回 INSUFFICIENT（value=null），
     * 绝不把 0 当作低风险；比值不用于个人伤害预测，也没有固定安全区间。
     */
    public AcwrDescription acwr(TrainingPlan plan, LocalDate end) {
        LocalDate reference = end == null ? LocalDate.now() : end;
        Map<LocalDate, Double> daily = dailyComparableTonnage(plan);
        double acute = windowSum(daily, reference, AlgorithmVersion.ACWR_ACUTE_DAYS);
        double chronicTotal = windowSum(daily, reference, AlgorithmVersion.ACWR_CHRONIC_DAYS);
        double chronicWeekly = chronicTotal / 4.0;
        int historySpan = historySpanDays(plan, reference);
        int sessionCount = windowSessionCount(plan, reference, AlgorithmVersion.ACWR_CHRONIC_DAYS);
        List<String> sources = windowSessionSources(plan, reference, AlgorithmVersion.ACWR_CHRONIC_DAYS);
        Set<String> flags = new TreeSet<>();
        List<String> limitations = new ArrayList<>();
        limitations.add("描述性比值：仅用于回顾负荷变化，不用于个人伤害预测，也不代表安全区间。");
        limitations.add("分母包含急性 7 日窗口，急性负荷同时出现在分子与分母。");
        limitations.add("不同动作/器械/自重/辅助负重不能简单横比，本比值只汇总可比负重吨位。");
        limitations.add("慢性负荷为 0 或历史不足 28 个日历日时不可计算（N/A），不视为低负荷或恢复充分。");
        if (historySpan < AlgorithmVersion.ACWR_MIN_HISTORY_DAYS) {
            flags.add(QualityFlags.INSUFFICIENT_HISTORY);
        }
        if (chronicWeekly <= 0) {
            flags.add(QualityFlags.CHRONIC_LOAD_ZERO);
        }
        if (historySpan < AlgorithmVersion.ACWR_MIN_HISTORY_DAYS || chronicWeekly <= 0) {
            String interpretation;
            if (chronicWeekly <= 0) {
                interpretation = "28 日窗口内没有可比负重吨位（慢性负荷为 0）：ACWR 不可计算（N/A），"
                        + "不能据此认为负荷低或恢复充分。";
            } else {
                interpretation = "历史仅覆盖 " + historySpan + " 个日历日（不足 28 日）：ACWR 不可计算（N/A），"
                        + "请先积累至少 28 天记录。";
            }
            Metric metric = new Metric(METRIC_ACWR, null, "ratio",
                    MetricWindow.rollingDays(reference, AlgorithmVersion.ACWR_CHRONIC_DAYS),
                    sessionCount, DataCompleteness.INSUFFICIENT, flags, AlgorithmVersion.ALG_03, sources);
            return new AcwrDescription(metric, MetricService.round(acute), MetricService.round(chronicWeekly),
                    historySpan, true, interpretation, limitations);
        }
        double ratio = acute / chronicWeekly;
        MetricWindow window = MetricWindow.rollingDays(reference, AlgorithmVersion.ACWR_CHRONIC_DAYS);
        Metric metric = new Metric(METRIC_ACWR, MetricService.round(ratio), "ratio", window, sessionCount,
                DataCompleteness.FULL, flags, AlgorithmVersion.ALG_03, sources);
        String interpretation = "过去 7 天可比负重吨位是 28 天周均的 " + MetricService.round(ratio)
                + " 倍（描述性）。分母包含急性窗口；该比值不用于伤害预测，也不代表安全区间。";
        return new AcwrDescription(metric, MetricService.round(acute), MetricService.round(chronicWeekly),
                historySpan, true, interpretation, limitations);
    }

    private Map<LocalDate, Double> dailyComparableTonnage(TrainingPlan plan) {
        Map<LocalDate, Double> daily = new TreeMap<>();
        if (plan == null) {
            return daily;
        }
        for (TrainingSession session : completedSessions(plan)) {
            double tonnage = 0;
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null) {
                    continue;
                }
                ExerciseMeta meta = metricService.metaOf(exercise);
                if (meta.trackingType() != TrackingType.WEIGHT_REPS) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (MetricService.isCompletedSet(set) && !set.isWarmup() && set.getWeight() > 0
                            && set.getReps() > 0) {
                        tonnage += set.getWeight() * set.getReps();
                    }
                }
            }
            if (tonnage > 0) {
                daily.merge(session.getDate(), tonnage, Double::sum);
            }
        }
        return daily;
    }

    private static double windowSum(Map<LocalDate, Double> daily, LocalDate end, int days) {
        double sum = 0;
        for (int i = 0; i < days; i++) {
            sum += daily.getOrDefault(end.minusDays(i), 0.0);
        }
        return sum;
    }

    private static int historySpanDays(TrainingPlan plan, LocalDate reference) {
        LocalDate earliest = null;
        for (TrainingSession session : completedSessions(plan)) {
            if (!session.getDate().isAfter(reference)
                    && (earliest == null || session.getDate().isBefore(earliest))) {
                earliest = session.getDate();
            }
        }
        return earliest == null ? 0 : (int) ChronoUnit.DAYS.between(earliest, reference) + 1;
    }

    private static int windowSessionCount(TrainingPlan plan, LocalDate end, int days) {
        int count = 0;
        for (TrainingSession session : completedSessions(plan)) {
            if (!session.getDate().isAfter(end) && !session.getDate().isBefore(end.minusDays(days - 1L))) {
                count++;
            }
        }
        return count;
    }

    private static List<String> windowSessionSources(TrainingPlan plan, LocalDate end, int days) {
        List<String> sources = new ArrayList<>();
        for (TrainingSession session : completedSessions(plan)) {
            if (!session.getDate().isAfter(end) && !session.getDate().isBefore(end.minusDays(days - 1L))) {
                sources.add(MetricService.sessionSourceId(session));
            }
        }
        return sources;
    }

    // ------------------------------------------------------------------
    // 恢复提示（含可选主观输入）
    // ------------------------------------------------------------------

    /** 主观输入（全部可空；缺失会显式列出，不推断）。 */
    public record SubjectiveState(Double sleepHours, Integer sleepQuality, Integer soreness, Integer readiness) {

        public SubjectiveState {
            if (sleepHours != null && (!Double.isFinite(sleepHours) || sleepHours < 0 || sleepHours > 24)) {
                throw new IllegalArgumentException("sleepHours 必须在 0–24");
            }
            if (sleepQuality != null && (sleepQuality < 1 || sleepQuality > 5)) {
                throw new IllegalArgumentException("sleepQuality 必须在 1–5");
            }
            if (soreness != null && (soreness < 0 || soreness > 10)) {
                throw new IllegalArgumentException("soreness 必须在 0–10");
            }
            if (readiness != null && (readiness < 0 || readiness > 10)) {
                throw new IllegalArgumentException("readiness 必须在 0–10");
            }
        }

        public static SubjectiveState empty() {
            return new SubjectiveState(null, null, null, null);
        }

        public boolean hasAny() {
            return sleepHours != null || sleepQuality != null || soreness != null || readiness != null;
        }

        /** 缺失字段的中文名（显式展示，不填充默认值）。 */
        public List<String> missingFields() {
            List<String> missing = new ArrayList<>();
            if (sleepHours == null) {
                missing.add("睡眠时长");
            }
            if (sleepQuality == null) {
                missing.add("睡眠质量");
            }
            if (soreness == null) {
                missing.add("肌肉酸痛");
            }
            if (readiness == null) {
                missing.add("主观准备度");
            }
            return missing;
        }
    }

    /** 单条恢复提示（kind + 文案 + 证据 id）。 */
    public record RecoveryHint(String kind, String message, List<String> evidenceRefs) {
        public static final String KIND_LAST_TRAINING = "LAST_TRAINING";
        public static final String KIND_RECENT_DOSAGE = "RECENT_DOSAGE";
        public static final String KIND_ACWR = "ACWR";
        public static final String KIND_SUBJECTIVE = "SUBJECTIVE";
        public static final String KIND_DISCLAIMER = "DISCLAIMER";

        public RecoveryHint {
            kind = kind == null ? "UNKNOWN" : kind;
            message = message == null ? "" : message;
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        }
    }

    /** 恢复提示汇总：标题、逐条提示、缺失输入、免责声明与完整度。 */
    public record RecoveryHints(String headline, List<RecoveryHint> hints, List<String> missingInputs,
                                List<String> disclaimers, DataCompleteness completeness,
                                String algorithmVersion) {

        public RecoveryHints {
            headline = headline == null ? "" : headline;
            hints = hints == null ? List.of() : List.copyOf(hints);
            missingInputs = missingInputs == null ? List.of() : List.copyOf(missingInputs);
            disclaimers = disclaimers == null ? List.of() : List.copyOf(disclaimers);
            completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
            algorithmVersion = algorithmVersion == null ? AlgorithmVersion.ALG_03 : algorithmVersion;
        }
    }

    /** 生成恢复提示：最近训练时间 + 训练剂量 + 可选主观输入；缺失项显式标记，未训练不等于已恢复。 */
    public RecoveryHints recoveryHints(TrainingPlan plan, LocalDateTime now, SubjectiveState subjective) {
        LocalDateTime reference = now == null ? LocalDateTime.now() : now;
        SubjectiveState state = subjective == null ? SubjectiveState.empty() : subjective;
        LastTrainingInfo last = lastTraining(plan, reference);
        AcwrDescription acwr = acwr(plan, reference.toLocalDate());
        WeeklyDosage dosage = weeklyDosage(plan, reference.toLocalDate());
        List<RecoveryHint> hints = new ArrayList<>();
        hints.add(new RecoveryHint(RecoveryHint.KIND_LAST_TRAINING, last.displayText(), last.evidenceRefs()));
        String dosageMessage;
        if (dosage.workingSets == 0) {
            dosageMessage = "过去 7 天没有可比负重工作组记录（这不等于没有训练，也不等于已恢复）。";
        } else {
            dosageMessage = "过去 7 天可比负重吨位 " + MetricService.round(dosage.tonnageKg) + " kg（"
                    + dosage.workingSets + " 个工作组，含自重/辅助动作时吨位会低估）。";
        }
        hints.add(new RecoveryHint(RecoveryHint.KIND_RECENT_DOSAGE, dosageMessage, dosage.evidenceRefs));
        hints.add(new RecoveryHint(RecoveryHint.KIND_ACWR, acwr.interpretation(), acwr.metric().sourceIds()));
        if (state.hasAny()) {
            hints.add(new RecoveryHint(RecoveryHint.KIND_SUBJECTIVE, subjectiveMessage(state),
                    last.evidenceRefs()));
        } else {
            hints.add(new RecoveryHint(RecoveryHint.KIND_SUBJECTIVE,
                    "未提供主观状态（睡眠/酸痛/准备度）：恢复提示只基于训练记录，缺失项不推断。", List.of()));
        }
        List<String> disclaimers = new ArrayList<>();
        disclaimers.add("仅依据本地训练记录与可选主观输入给出训练安排提示，不是医学建议，也不预测伤害或恢复完成度。");
        disclaimers.add("没有训练记录只表示未记录训练，不代表肌肉已恢复或身体已准备好。");
        disclaimers.add("旧数据只有日期时只能给出约数/时间范围，不输出精确恢复百分比。");
        disclaimers.add("ACWR 仅为描述性负荷比值，不用于个人伤害预测，也不提供安全区间。");
        hints.add(new RecoveryHint(RecoveryHint.KIND_DISCLAIMER, disclaimers.get(1), List.of()));
        List<String> missingInputs = new ArrayList<>(state.missingFields());
        List<String> headlineParts = new ArrayList<>();
        headlineParts.add(last.hasTraining() ? "最近训练：" + last.date() : "最近训练：无记录");
        headlineParts.add("过去 7 天工作组：" + dosage.workingSets);
        headlineParts.add(state.hasAny() ? "主观状态：部分已提供" : "主观状态：缺失");
        headlineParts.add(acwr.isAvailable() ? "ACWR：可计算（仅描述性）" : "ACWR：不可计算（数据不足）");
        DataCompleteness completeness = DataCompleteness.FULL;
        if (!last.hasTraining()) {
            completeness = DataCompleteness.INSUFFICIENT;
        } else if (!last.exactTimeKnown() || !acwr.isAvailable() || !state.missingFields().isEmpty()) {
            completeness = DataCompleteness.PARTIAL;
        }
        return new RecoveryHints(String.join("；", headlineParts), hints, missingInputs, disclaimers,
                completeness, AlgorithmVersion.ALG_03);
    }

    private static String subjectiveMessage(SubjectiveState state) {
        List<String> parts = new ArrayList<>();
        if (state.sleepHours() != null) {
            parts.add("睡眠 " + MetricService.round(state.sleepHours()) + " 小时");
        }
        if (state.sleepQuality() != null) {
            parts.add("睡眠质量 " + state.sleepQuality() + "/5");
        }
        if (state.soreness() != null) {
            parts.add("酸痛 " + state.soreness() + "/10");
        }
        if (state.readiness() != null) {
            parts.add("准备度 " + state.readiness() + "/10");
        }
        String missing = state.missingFields().isEmpty() ? "无" : String.join("、", state.missingFields());
        return "主观状态：" + String.join("，", parts) + "（缺失：" + missing + "，缺失项不推断）。";
    }

    private record WeeklyDosage(int workingSets, double tonnageKg, List<String> evidenceRefs) {
    }

    private WeeklyDosage weeklyDosage(TrainingPlan plan, LocalDate reference) {
        MetricWindow window = MetricWindow.rolling7d(reference);
        int workingSets = 0;
        double tonnage = 0;
        List<String> sources = new ArrayList<>();
        for (TrainingSession session : completedSessions(plan)) {
            if (!window.contains(session.getDate())) {
                continue;
            }
            boolean contributed = false;
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null) {
                    continue;
                }
                ExerciseMeta meta = metricService.metaOf(exercise);
                for (TrainingSet set : record.getSets()) {
                    if (!MetricService.isCompletedSet(set) || set.isWarmup() || set.getReps() <= 0) {
                        continue;
                    }
                    workingSets++;
                    contributed = true;
                    if (meta.trackingType() == TrackingType.WEIGHT_REPS && set.getWeight() > 0) {
                        tonnage += set.getWeight() * set.getReps();
                    }
                }
            }
            if (contributed) {
                sources.add(MetricService.sessionSourceId(session));
            }
        }
        return new WeeklyDosage(workingSets, tonnage, List.copyOf(sources));
    }

    // ------------------------------------------------------------------
    // 旧 InjuryRiskAnalyzer 输出迁移
    // ------------------------------------------------------------------

    /** 新口径：训练负荷/恢复关注等级（不再使用伤害风险/概率表述）。 */
    public enum LoadRecoveryFocus {
        /** 数据不足，无法判断。 */
        INSUFFICIENT_DATA("数据不足，无法判断"),
        /** 历史规则下未观察到负荷突增信号。 */
        NO_ELEVATED_TRAINING_LOAD_SIGNAL("未观察到训练负荷突增信号"),
        /** 存在训练负荷/恢复关注信号。 */
        ELEVATED_TRAINING_LOAD_OR_RECOVERY_SIGNAL("存在训练负荷/恢复关注信号"),
        /** 训练负荷/恢复关注较高。 */
        HIGH_TRAINING_LOAD_OR_RECOVERY_SIGNAL("训练负荷/恢复关注较高");

        private final String description;

        LoadRecoveryFocus(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    /** 旧标签迁移结果：保留原标签与解释，但改用“训练负荷/恢复关注”口径。 */
    public record LegacyRiskMigration(InjuryRiskLevel legacyLabel, LoadRecoveryFocus focus, String title,
                                      String explanation, List<String> notes) {

        public LegacyRiskMigration {
            focus = focus == null ? LoadRecoveryFocus.INSUFFICIENT_DATA : focus;
            title = title == null ? "" : title;
            explanation = explanation == null ? "" : explanation;
            notes = notes == null ? List.of() : List.copyOf(notes);
        }
    }

    /**
     * 把旧 InjuryRiskAnalyzer 的标签迁移为「训练负荷/恢复关注」。
     *
     * @param completeness 旧分析的数据完整度：INSUFFICIENT 时一律返回 INSUFFICIENT_DATA，
     *                     不把“低风险”标签当作安全结论
     */
    public LegacyRiskMigration migrateLegacyRisk(InjuryRiskLevel legacyLabel, DataCompleteness completeness,
                                                 String legacyNote) {
        LoadRecoveryFocus focus;
        if (legacyLabel == null || completeness == null || completeness == DataCompleteness.INSUFFICIENT) {
            focus = LoadRecoveryFocus.INSUFFICIENT_DATA;
        } else {
            focus = switch (legacyLabel) {
                case LOW -> LoadRecoveryFocus.NO_ELEVATED_TRAINING_LOAD_SIGNAL;
                case MEDIUM -> LoadRecoveryFocus.ELEVATED_TRAINING_LOAD_OR_RECOVERY_SIGNAL;
                case HIGH -> LoadRecoveryFocus.HIGH_TRAINING_LOAD_OR_RECOVERY_SIGNAL;
            };
        }
        String title = "训练负荷/恢复关注：" + focus.getDescription();
        String explanation = switch (focus) {
            case INSUFFICIENT_DATA ->
                    "旧标签在新的数据完整度口径下不足以支撑结论：仅保留为历史记录，不能据此判断恢复充分或可以加大负荷。";
            case NO_ELEVATED_TRAINING_LOAD_SIGNAL ->
                    "旧规则在历史记录里没有观察到负荷突增模式；这只表示“未发现信号”，不代表已确认恢复充分，也不预测伤害。";
            case ELEVATED_TRAINING_LOAD_OR_RECOVERY_SIGNAL ->
                    "旧规则在历史记录里观察到部分负荷/恢复关注信号；建议结合最近训练时间与主观状态复查训练安排。";
            case HIGH_TRAINING_LOAD_OR_RECOVERY_SIGNAL ->
                    "旧规则记录到较多负荷/恢复关注信号；建议优先安排恢复并复查训练剂量，而不是据此推断伤害概率。";
        };
        List<String> notes = new ArrayList<>();
        notes.add("旧版 InjuryRiskAnalyzer 输出的是规则风险点数，不是个人伤害概率；新口径改称「训练负荷/恢复关注」。");
        notes.add("原口径标签：" + (legacyLabel == null ? "无" : legacyLabel.name())
                + (legacyNote == null || legacyNote.isBlank() ? "" : "（" + legacyNote.trim() + "）"));
        notes.add("本提示只用于训练安排回顾，不用于伤害预测，也不提供安全区间。");
        notes.add("数据不足时返回 INSUFFICIENT_DATA，而不是“未发现信号”。");
        return new LegacyRiskMigration(legacyLabel, focus, title, explanation, notes);
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private static List<TrainingSession> completedSessions(TrainingPlan plan) {
        if (plan == null) {
            return List.of();
        }
        return MetricService.sortedCompletedSessions(plan.getSessions());
    }
}
