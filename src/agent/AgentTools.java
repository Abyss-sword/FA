package agent;

import application.DomainError;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.EvidenceRef;
import application.analysis.core.UnifiedAnalysisService;
import application.ProposalService;
import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import application.planning.PlanSnapshotCodec;
import intelligence.AlgorithmVersion;
import intelligence.DataCompleteness;
import intelligence.FeatureService;
import intelligence.FeatureSnapshot;
import intelligence.JsonText;
import intelligence.Metric;
import intelligence.MetricService;
import intelligence.MetricWindow;
import intelligence.nutrition.DailyIntake;
import intelligence.nutrition.DynamicNutritionService;
import intelligence.nutrition.NutritionAssessment;
import intelligence.nutrition.NutritionProfile;
import intelligence.nutrition.NutritionRequest;
import intelligence.nutrition.PlanSnapshotAdapter;
import intelligence.nutrition.PlannedWorkoutSnapshot;
import intelligence.nutrition.ReviewBasis;
import intelligence.nutrition.ReviewWindow;
import intelligence.nutrition.WeeklyReview;
import intelligence.nutrition.WeeklyReviewRequest;
import intelligence.nutrition.WeeklyReviewService;
import intelligence.nutrition.WeightSample;
import model.BodyMeasurement;
import model.DietEntry;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.PlannedWorkoutStore;
import storage.BodyDataStorage;
import storage.DatabaseTrainingPlanStorage;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import util.AppLog;
import util.SimpleJson;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 只读工具与提案工具的真实实现：从现有 storage/service 聚合数据，绝不直接写业务表。
 *
 * <p>纪律（§6.5、§6.7、§3.6）：</p>
 * <ul>
 *   <li>只读工具：今日摘要、分析查询、周报、营养目标，全部从本地 SQLite/既有服务读取，
 *       不修改任何表；</li>
 *   <li>提案工具：只调用 M2 {@link ProposalService#createScheduleWeightAdjustment} 创建
 *       {@code AWAITING_CONFIRMATION} 提案，不应用、不写日程；</li>
 *   <li>结果信封含 {@code evidenceRefs/algorithmVersion/dataCompleteness/asOf}，缺失数据用
 *       null 表达，不补 0；</li>
 *   <li>不读取 API Key、照片内容/路径或完整健康数据正文。</li>
 * </ul>
 *
 * <p>本类只负责数据装配；权限、取消、预算与审计由 {@link ToolRegistry} 与
 * {@link AgentGateway} 负责。</p>
 */
public class AgentTools {

    /** 今日摘要工具名。 */
    public static final String TOOL_TODAY_SUMMARY = AgentPolicy.TOOL_TODAY_SUMMARY;
    /** 分析查询工具名。 */
    public static final String TOOL_ANALYSIS_QUERY = AgentPolicy.TOOL_ANALYSIS_QUERY;
    /** 周报工具名。 */
    public static final String TOOL_WEEKLY_REVIEW = AgentPolicy.TOOL_WEEKLY_REVIEW;
    /** 营养目标工具名。 */
    public static final String TOOL_NUTRITION_TARGETS = AgentPolicy.TOOL_NUTRITION_TARGETS;
    /** 提案工具名。 */
    public static final String TOOL_PROPOSE_SCHEDULE_WEIGHT = AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT;

    /** 训练历史只读工具名。 */
    public static final String TOOL_TRAINING_HISTORY = AgentPolicy.TOOL_TRAINING_HISTORY;
    /** 肌群剂量只读工具名。 */
    public static final String TOOL_MUSCLE_VOLUME = AgentPolicy.TOOL_MUSCLE_VOLUME;
    /** 饮食汇总只读工具名。 */
    public static final String TOOL_DIET_SUMMARY = AgentPolicy.TOOL_DIET_SUMMARY;
    /** 身体指标只读工具名。 */
    public static final String TOOL_BODY_METRICS = AgentPolicy.TOOL_BODY_METRICS;
    /** 日程查询只读工具名。 */
    public static final String TOOL_SCHEDULE_QUERY = AgentPolicy.TOOL_SCHEDULE_QUERY;
    /** 长期记忆检索工具名。 */
    public static final String TOOL_MEMORY_SEARCH = AgentPolicy.TOOL_MEMORY_SEARCH;
    /** 版本化 Fitness Skill 工具名。 */
    public static final String TOOL_RUN_SKILL = AgentPolicy.TOOL_RUN_SKILL;
    /** Fitness Profile/目标工具名。 */
    public static final String TOOL_PROFILE_SUMMARY = AgentPolicy.TOOL_PROFILE_SUMMARY;

    private static final int MAX_EVIDENCE_REFS = 20;

    private static int grantWindowDays(AgentToolContext context, int requested) {
        if (context == null || context.dataGrant() == null) return requested;
        return Math.max(1, Math.min(requested, context.dataGrant().windowDays()));
    }

    private static LocalDate grantTo(AgentToolContext context, LocalDate requested) {
        if (context == null || context.dataGrant() == null) return requested;
        return requested.isAfter(context.dataGrant().to()) ? context.dataGrant().to() : requested;
    }

    private static LocalDate grantFrom(AgentToolContext context, LocalDate requested) {
        if (context == null || context.dataGrant() == null) return requested;
        return requested.isBefore(context.dataGrant().from()) ? context.dataGrant().from() : requested;
    }

    private final ProposalService proposalService;
    private final DatabaseTrainingPlanStorage planStorage = new DatabaseTrainingPlanStorage();
    private final TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
    private final DietStorage dietStorage = new DietStorage();
    private final BodyDataStorage bodyStorage = new BodyDataStorage();
    private final FeatureService featureService = new FeatureService();
    private final MetricService metricService = new MetricService();
    private final WeeklyReviewService weeklyReviewService = new WeeklyReviewService();
    private final DynamicNutritionService nutritionService = new DynamicNutritionService();
    private final MemoryService memoryService = new MemoryService();
    private final agent.skills.SkillRegistry skillRegistry = new agent.skills.SkillRegistry();

    /** 生产构造。 */
    public AgentTools() {
        this(new ProposalService());
    }

    /** 测试/替换构造：提案服务可注入（仍必须走 M2 提案闭环）。 */
    public AgentTools(ProposalService proposalService) {
        this.proposalService = proposalService == null ? new ProposalService() : proposalService;
    }

    /**
     * 读取训练计划（只读）。没有计划时返回 null，不伪造空计划。
     *
     * @param planName        计划名；空/不存在时使用最近创建的计划
     * @param includeSessions 是否加载全部历史会话（分析/周报需要；今日摘要不需要）
     */
    public TrainingPlan loadPlan(String planName, boolean includeSessions) {
        List<String> names;
        try {
            names = planStorage.getAllPlanNames();
        } catch (RuntimeException e) {
            AppLog.warn("Agent 读取计划列表失败：" + e.getMessage());
            return null;
        }
        String resolved = planName == null || planName.isBlank() ? null : planName.trim();
        if (resolved == null || !names.contains(resolved)) {
            resolved = names.isEmpty() ? null : names.get(0);
        }
        if (resolved == null) {
            return null;
        }
        TrainingPlan plan = planStorage.loadPlanDefinition(resolved);
        if (plan == null) {
            return null;
        }
        if (includeSessions) {
            try {
                sessionStorage.loadAllSessions(plan);
            } catch (RuntimeException e) {
                // 会话加载失败不阻止计划级工具；分析类工具会显式返回数据不足
                AppLog.warn("Agent 读取训练历史失败：" + e.getMessage());
            }
        }
        return plan;
    }

    // ------------------------------------------------------------------
    // 只读工具
    // ------------------------------------------------------------------

    /** 今日摘要：今日日程 + 已完成训练 + 饮食汇总 + 最近体重。 */
    public ToolResult todaySummary(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate date = dateArg(args, "date", LocalDate.now());
        String planNameArg = stringArg(args, "planName", context == null ? null : context.planName());
        TrainingPlan plan = loadPlan(planNameArg, false);
        String planName = plan == null ? planNameArg : plan.getName();

        List<String> evidenceRefs = new ArrayList<>();
        List<String> plannedJson = new ArrayList<>();
        int plannedCount = 0;
        if (planName != null) {
            try {
                for (PlannedWorkoutStore.ScheduledWorkout workout : PlannedWorkoutStore.loadScheduled(planName)) {
                    if (workout == null || !date.equals(workout.date())) {
                        continue;
                    }
                    plannedCount++;
                    plannedJson.add(scheduledWorkoutJson(workout));
                    evidenceRefs.add("planned:" + workout.uuid());
                }
            } catch (RuntimeException e) {
                AppLog.warn("Agent 读取今日日程失败：" + e.getMessage());
            }
        }

        // 今日实际训练聚合全部会话（同日可能并存多条不同来源会话），过滤空会话；
        // completedSession 保留第一条兼容旧消费者，sessions 按加载顺序（id/时间稳定）给出全部。
        List<TrainingSession> sessions = new ArrayList<>();
        if (plan != null) {
            try {
                for (TrainingSession loaded : sessionStorage.loadSessions(plan, date)) {
                    if (loaded != null && !loaded.isEmpty()) {
                        sessions.add(loaded);
                    }
                }
            } catch (RuntimeException e) {
                AppLog.warn("Agent 读取今日训练失败：" + e.getMessage());
            }
        }
        TrainingSession session = sessions.isEmpty() ? null : sessions.get(0);
        String sessionJson = completedSessionJson(session);
        List<String> sessionJsonList = new ArrayList<>();
        for (TrainingSession daySession : sessions) {
            // sessions 数组与 schema evidenceRefs 上限一致，最多 20 条；evidenceRefs 覆盖全部会话。
            if (sessionJsonList.size() < MAX_EVIDENCE_REFS) {
                sessionJsonList.add(completedSessionJson(daySession));
            }
            evidenceRefs.add(sessionRef(daySession));
        }

        List<DietEntry> dietEntries;
        try {
            dietEntries = dietStorage.entriesOn(date);
        } catch (RuntimeException e) {
            AppLog.warn("Agent 读取今日饮食失败：" + e.getMessage());
            dietEntries = List.of();
        }
        boolean dietIncomplete = false;
        String dietJson;
        if (dietEntries.isEmpty()) {
            dietJson = JsonText.object().bool("recorded", false).number("entries", 0).build();
        } else {
            double calories = 0;
            double protein = 0;
            double carbs = 0;
            double fat = 0;
            int completeEntries = 0;
            for (DietEntry entry : dietEntries) {
                calories += entry.calories();
                protein += entry.protein();
                carbs += entry.carbs();
                fat += entry.fat();
                if (DietEntry.COMPLETE.equals(entry.completeness())) {
                    completeEntries++;
                }
            }
            dietIncomplete = completeEntries < dietEntries.size();
            dietJson = JsonText.object()
                    .bool("recorded", true)
                    .number("entries", dietEntries.size())
                    .number("completeEntries", completeEntries)
                    .bool("hasIncompleteEntries", dietIncomplete)
                    .field("caloriesKcal", JsonText.number(calories))
                    .field("proteinG", JsonText.number(protein))
                    .field("carbsG", JsonText.number(carbs))
                    .field("fatG", JsonText.number(fat))
                    .string("note", dietIncomplete
                            ? "含部分缺失/估算记录：汇总是已记录值之和，不代表完整摄入，不补 0"
                            : null)
                    .build();
            evidenceRefs.add("diet:" + date + ":" + dietEntries.size());
        }

        Double latestWeightKg = null;
        String latestWeightDate = null;
        try {
            for (BodyMeasurement measurement : bodyStorage.loadAllBodyData()) {
                if (measurement == null || measurement.getDate() == null
                        || measurement.getDate().isAfter(date) || measurement.getWeight() == null) {
                    continue;
                }
                if (latestWeightDate == null || measurement.getDate().toString().compareTo(latestWeightDate) > 0) {
                    latestWeightDate = measurement.getDate().toString();
                    latestWeightKg = measurement.getWeight();
                }
            }
        } catch (RuntimeException e) {
            AppLog.warn("Agent 读取体重失败：" + e.getMessage());
        }
        if (latestWeightDate != null) {
            evidenceRefs.add("body:" + latestWeightDate);
        }

        boolean hasSession = !sessions.isEmpty();
        int signals = (plannedCount > 0 ? 1 : 0) + (hasSession ? 1 : 0)
                + (dietEntries.isEmpty() ? 0 : 1) + (latestWeightKg != null ? 1 : 0);
        DataCompleteness completeness;
        if (signals == 0) {
            completeness = DataCompleteness.INSUFFICIENT;
        } else if (signals == 4 && !dietIncomplete) {
            completeness = DataCompleteness.FULL;
        } else {
            completeness = DataCompleteness.PARTIAL;
        }

        String data = JsonText.object()
                .string("date", date.toString())
                .string("planName", planName)
                .field("plannedWorkouts", AgentJson.array(plannedJson))
                .field("completedSession", sessionJson)
                .field("sessions", AgentJson.array(sessionJsonList))
                .field("diet", dietJson)
                .field("latestWeightKg", JsonText.number(latestWeightKg))
                .string("latestWeightDate", latestWeightDate)
                .build();
        return success(TOOL_TODAY_SUMMARY, data, capRefs(evidenceRefs),
                AgentVersion.TOOL_CONTRACT, completeness, date.toString());
    }

    /** 分析查询：按动作名查询窗口内可比历史、工作组、训练量、e1RM 与数据质量。 */
    public ToolResult analysisQuery(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        String exerciseName = stringArg(args, "exerciseName", null);
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("analysis_query 需要 exerciseName");
        }
        exerciseName = exerciseName.trim();
        int windowDays = grantWindowDays(context, intArg(args, "windowDays", 28));
        String planNameArg = stringArg(args, "planName", context == null ? null : context.planName());
        LocalDate asOf = grantTo(context, LocalDate.now());
        LocalDate from = grantFrom(context, asOf.minusDays(Math.max(1, windowDays) - 1L));
        MetricWindow window = MetricWindow.range(from, asOf);
        TrainingPlan plan = loadPlan(planNameArg, true);
        if (plan == null) {
            String data = JsonText.object()
                    .bool("available", false)
                    .string("reason", "NO_PLAN")
                    .string("exerciseName", exerciseName)
                    .number("windowDays", windowDays)
                    .build();
            return success(TOOL_ANALYSIS_QUERY, data, List.of(),
                    AlgorithmVersion.ALG_02, DataCompleteness.INSUFFICIENT, asOf.toString());
        }
        String resolvedExercise = agent.understanding.ExerciseEntityExtractor.extract(plan, exerciseName);
        if (resolvedExercise != null) {
            exerciseName = resolvedExercise;
        }
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan).window(from, asOf);
        TrainingPlan analysisPlan = dataset.effectivePlan(plan);
        FeatureSnapshot feature = featureService.features(analysisPlan, exerciseName);
        Metric e1rm = metricService.e1rm(analysisPlan, exerciseName, window);
        Metric volume = metricService.volume(analysisPlan.getSessions(), window);

        int workingSets = 0;
        double exerciseVolume = 0;
        int windowSessionCount = 0;
        List<String> recentJson = new ArrayList<>();
        List<String> evidenceRefs = new ArrayList<>();
        Map<String, AnalysisDataset.SetInfo> topByDate = new LinkedHashMap<>();
        Map<String, Integer> setsByDate = new LinkedHashMap<>();
        for (AnalysisDataset.SetInfo set : dataset.sets()) {
            if (!set.effective() || !exerciseName.equals(set.exerciseName())) {
                continue;
            }
            workingSets++;
            exerciseVolume += set.volumeKg();
            setsByDate.merge(set.sessionId(), 1, Integer::sum);
            AnalysisDataset.SetInfo top = topByDate.get(set.sessionId());
            if (top == null || set.weightKg() > top.weightKg()) {
                topByDate.put(set.sessionId(), set);
            }
            evidenceRefs.add(set.id());
        }
        for (Map.Entry<String, AnalysisDataset.SetInfo> entry : topByDate.entrySet()) {
            AnalysisDataset.SetInfo set = entry.getValue();
            windowSessionCount++;
            recentJson.add(JsonText.object()
                    .string("date", set.date().toString())
                    .number("workingSets", setsByDate.getOrDefault(set.sessionId(), 1))
                    .field("topWeightKg", JsonText.number(set.weightKg()))
                    .field("repsAtTopWeight", String.valueOf(set.reps()))
                    .build());
        }
        evidenceRefs.addAll(e1rm.sourceIds());
        evidenceRefs.addAll(volume.sourceIds());
        DataCompleteness completeness = DataCompleteness.worst(feature.completeness(),
                DataCompleteness.worst(e1rm.dataCompleteness(), volume.dataCompleteness()));
        if (windowSessionCount == 0) {
            completeness = DataCompleteness.INSUFFICIENT;
        }
        String data = JsonText.object()
                .bool("available", true)
                .string("exerciseName", exerciseName)
                .field("window", JsonText.object()
                        .string("from", from.toString())
                        .string("to", asOf.toString())
                        .number("days", windowDays)
                        .string("kind", window.kind())
                        .build())
                .number("comparableSessionCount", feature.comparableSessionCount())
                .number("windowSessionCount", windowSessionCount)
                .number("workingSets", workingSets)
                .field("volumeKg", JsonText.number(exerciseVolume))
                .field("bestE1rmKg", JsonText.number(e1rm.value()))
                .field("baselineWeightKg", JsonText.number(feature.baselineWeightKg().value()))
                .field("trendE1rmKgPerWeek", JsonText.number(feature.trendE1rmKgPerWeek().value()))
                .strings("qualityFlags", feature.qualityFlags())
                .field("recentSessions", AgentJson.array(recentJson))
                .string("note", "仅统计已完成、非热身组；缺失/不可比数据不补 0")
                .build();
        return success(TOOL_ANALYSIS_QUERY, data, capRefs(evidenceRefs),
                AlgorithmVersion.CURRENT, completeness, asOf.toString());
    }

    /** 本周结构化周报（ALG-05，只读）。 */
    public ToolResult weeklyReview(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate referenceDate = dateArg(args, "referenceDate", LocalDate.now());
        String basisText = stringArg(args, "basis", null);
        ReviewBasis basis = basisText == null || basisText.isBlank()
                ? ReviewBasis.NATURAL_WEEK : ReviewBasis.valueOf(basisText.trim());
        String planNameArg = stringArg(args, "planName", context == null ? null : context.planName());
        TrainingPlan plan = loadPlan(planNameArg, true);
        if (plan == null) {
            String data = JsonText.object()
                    .bool("available", false)
                    .string("reason", "NO_PLAN")
                    .string("referenceDate", referenceDate.toString())
                    .string("basis", basis.name())
                    .build();
            return success(TOOL_WEEKLY_REVIEW, data, List.of(),
                    intelligence.nutrition.NutritionAlgorithmVersion.ALG_05,
                    DataCompleteness.INSUFFICIENT, referenceDate.toString());
        }
        ZoneId zone = ZoneId.systemDefault();
        ReviewWindow window = ReviewWindow.resolve(basis, referenceDate, zone);
        List<DietEntry> dietEntries;
        try {
            dietEntries = dietStorage.entriesBetween(window.start(), window.end());
        } catch (RuntimeException e) {
            dietEntries = List.of();
        }
        List<BodyMeasurement> measurements;
        try {
            measurements = bodyStorage.loadAllBodyData();
        } catch (RuntimeException e) {
            measurements = List.of();
        }
        List<PlannedWorkoutSnapshot> planned = new ArrayList<>();
        try {
            for (PlannedWorkoutStore.ScheduledWorkout workout : PlannedWorkoutStore.loadScheduled(plan.getName())) {
                String prescription = workout.prescriptionJson();
                if (prescription == null || prescription.isBlank()) {
                    continue;
                }
                try {
                    planned.add(PlanSnapshotAdapter.fromPrescriptionJson(prescription, workout.date()));
                } catch (DomainError invalid) {
                    // 处方损坏不伪造计划快照；周报会显式给出“无计划”警告
                }
            }
        } catch (RuntimeException e) {
            AppLog.warn("Agent 读取周报计划快照失败：" + e.getMessage());
        }
        application.analysis.core.AnalysisDataset dataset =
                new UnifiedAnalysisService().dataset(plan);
        model.TrainingPlan analysisPlan = dataset.effectivePlan(plan);
        WeeklyReview review = weeklyReviewService.review(new WeeklyReviewRequest(basis, referenceDate, zone,
                analysisPlan.getSessions(), dietEntries, measurements, planned, List.of(), null));
        return success(TOOL_WEEKLY_REVIEW, review.toJson(), capRefs(review.evidenceRefs()),
                review.algorithmVersion(), review.dataCompleteness(), referenceDate.toString());
    }

    /** 动态营养目标（ALG-04，只读；无用户档案时不臆测个人信息）。 */
    public ToolResult nutritionTargets(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate asOf = dateArg(args, "asOfDate", LocalDate.now());
        List<WeightSample> weights = new ArrayList<>();
        try {
            for (BodyMeasurement measurement : bodyStorage.loadAllBodyData()) {
                if (measurement == null || measurement.getDate() == null
                        || measurement.getDate().isAfter(asOf) || measurement.getWeight() == null) {
                    continue;
                }
                weights.add(new WeightSample(measurement.getDate(), measurement.getWeight()));
            }
        } catch (RuntimeException e) {
            AppLog.warn("Agent 读取体重序列失败：" + e.getMessage());
        }
        List<DailyIntake> intakes = dailyIntakes(asOf);
        NutritionRequest request = NutritionRequest.of(FitnessProfileStore.load().nutrition(),
                weights, intakes, asOf);
        NutritionAssessment assessment = nutritionService.assess(request);
        return success(TOOL_NUTRITION_TARGETS, assessment.toJson(),
                capRefs(assessment.evidenceRefs()), assessment.algorithmVersion(),
                assessment.dataCompleteness(), asOf.toString());
    }

    /** 训练历史：窗口内已完成训练摘要（只读；缺失不补 0）。 */
    public ToolResult trainingHistory(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate to = grantTo(context, dateArg(args, "to", LocalDate.now()));
        LocalDate from = grantFrom(context, dateArg(args, "from", to.minusDays(27)));
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from 不能晚于 to");
        }
        int limit = Math.max(1, Math.min(50, intArg(args, "limit", 20)));
        String planNameArg = stringArg(args, "planName", context == null ? null : context.planName());
        TrainingPlan plan = loadPlan(planNameArg, true);
        if (plan == null) {
            String data = JsonText.object()
                    .bool("available", false)
                    .string("reason", "NO_PLAN")
                    .build();
            return success(TOOL_TRAINING_HISTORY, data, List.of(), AlgorithmVersion.CURRENT,
                    DataCompleteness.INSUFFICIENT, to.toString());
        }
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan).window(from, to);
        Map<String, List<AnalysisDataset.SetInfo>> setsBySession = new LinkedHashMap<>();
        for (AnalysisDataset.SetInfo set : dataset.sets()) {
            setsBySession.computeIfAbsent(set.sessionId(), key -> new ArrayList<>()).add(set);
        }
        List<AnalysisDataset.SessionInfo> sessions = new ArrayList<>(dataset.sessions());
        sessions.sort(Comparator.comparing(AnalysisDataset.SessionInfo::date).reversed());
        List<String> rows = new ArrayList<>();
        List<String> evidenceRefs = new ArrayList<>();
        int count = 0;
        for (AnalysisDataset.SessionInfo session : sessions) {
            if (count++ >= limit) {
                break;
            }
            List<AnalysisDataset.SetInfo> sessionSets = setsBySession.getOrDefault(session.id(), List.of());
            int workingSets = 0;
            double volume = 0;
            LinkedHashSet<String> exercises = new LinkedHashSet<>();
            for (AnalysisDataset.SetInfo set : sessionSets) {
                if (set.effective()) {
                    workingSets++;
                    volume += set.volumeKg();
                    exercises.add(set.exerciseName());
                }
            }
            if (workingSets == 0) {
                continue;
            }
            evidenceRefs.add(EvidenceRef.session(session.id(), session.date()).id());
            rows.add(JsonText.object()
                    .string("date", session.date().toString())
                    .string("title", session.title())
                    .string("status", session.status())
                    .number("workingSets", workingSets)
                    .field("volumeKg", JsonText.number(volume))
                    .strings("exercises", new ArrayList<>(exercises))
                    .build());
        }
        String data = JsonText.object()
                .bool("available", true)
                .field("window", JsonText.object()
                        .string("from", from.toString())
                        .string("to", to.toString())
                        .build())
                .number("returned", rows.size())
                .field("sessions", AgentJson.array(rows))
                .string("note", "只统计已有训练记录；缺失日期不补 0")
                .build();
        DataCompleteness completeness = rows.isEmpty()
                ? DataCompleteness.INSUFFICIENT : DataCompleteness.PARTIAL;
        return success(TOOL_TRAINING_HISTORY, data, capRefs(evidenceRefs),
                AlgorithmVersion.CURRENT, completeness, to.toString());
    }

    /** 肌群训练剂量：窗口内完成工作组与训练量按肌群汇总（只读）。 */
    public ToolResult muscleVolume(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate asOf = grantTo(context, dateArg(args, "asOfDate", LocalDate.now()));
        int windowDays = grantWindowDays(context, Math.max(7, Math.min(365, intArg(args, "windowDays", 28))));
        LocalDate from = grantFrom(context, asOf.minusDays(Math.max(1, windowDays) - 1L));
        String planNameArg = stringArg(args, "planName", context == null ? null : context.planName());
        TrainingPlan plan = loadPlan(planNameArg, true);
        if (plan == null) {
            String data = JsonText.object()
                    .bool("available", false)
                    .string("reason", "NO_PLAN")
                    .build();
            return success(TOOL_MUSCLE_VOLUME, data, List.of(), AlgorithmVersion.CURRENT,
                    DataCompleteness.INSUFFICIENT, asOf.toString());
        }
        Map<String, Integer> setsByMuscle = new TreeMap<>();
        Map<String, Double> volumeByMuscle = new TreeMap<>();
        List<String> evidenceRefs = new ArrayList<>();
        int sessionCount = 0;
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty() || session.getDate() == null
                    || session.getDate().isBefore(from) || session.getDate().isAfter(asOf)
                    || !TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                continue;
            }
            sessionCount++;
            evidenceRefs.add(sessionRef(session));
            for (TrainingRecord record : session.getRecords()) {
                if (record.getExercise() == null) {
                    continue;
                }
                String muscle = record.getExercise().getMuscleGroup() == null ? "UNKNOWN"
                        : record.getExercise().getMuscleGroup().name();
                for (TrainingSet set : record.getSets()) {
                    if (set == null || set.isWarmup()
                            || !TrainingSet.STATE_COMPLETED.equals(set.getState())) {
                        continue;
                    }
                    setsByMuscle.merge(muscle, 1, Integer::sum);
                    if (set.getWeight() > 0 && set.getReps() > 0) {
                        volumeByMuscle.merge(muscle, set.getWeight() * set.getReps(), Double::sum);
                    }
                }
            }
        }
        List<String> groups = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : setsByMuscle.entrySet()) {
            groups.add(JsonText.object()
                    .string("muscle", entry.getKey())
                    .number("workingSets", entry.getValue())
                    .field("volumeKg", JsonText.number(volumeByMuscle.get(entry.getKey())))
                    .build());
        }
        String data = JsonText.object()
                .bool("available", true)
                .field("window", JsonText.object()
                        .string("from", from.toString())
                        .string("to", asOf.toString())
                        .number("days", windowDays)
                        .build())
                .number("sessionCount", sessionCount)
                .field("groups", AgentJson.array(groups))
                .string("note", "组数/训练量按动作肌群归类；缺失肌群不补 0，不做恢复或损伤结论")
                .build();
        DataCompleteness completeness = sessionCount == 0
                ? DataCompleteness.INSUFFICIENT : DataCompleteness.PARTIAL;
        return success(TOOL_MUSCLE_VOLUME, data, capRefs(evidenceRefs),
                AlgorithmVersion.CURRENT, completeness, asOf.toString());
    }

    /** 饮食汇总：窗口内按日汇总热量/宏量，区分完整、部分与估算。 */
    public ToolResult dietSummary(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate to = grantTo(context, dateArg(args, "to", LocalDate.now()));
        LocalDate from = grantFrom(context, dateArg(args, "from", to.minusDays(13)));
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from 不能晚于 to");
        }
        List<DietEntry> entries;
        try {
            entries = dietStorage.entriesBetween(from, to);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("读取饮食记录失败");
        }
        Map<LocalDate, List<DietEntry>> byDate = new TreeMap<>();
        for (DietEntry entry : entries) {
            if (entry != null && entry.date() != null
                    && !entry.date().isBefore(from) && !entry.date().isAfter(to)) {
                byDate.computeIfAbsent(entry.date(), key -> new ArrayList<>()).add(entry);
            }
        }
        List<String> days = new ArrayList<>();
        List<String> evidenceRefs = new ArrayList<>();
        int completeDays = 0;
        int partialDays = 0;
        int estimateDays = 0;
        for (Map.Entry<LocalDate, List<DietEntry>> day : byDate.entrySet()) {
            double calories = 0;
            double protein = 0;
            double carbs = 0;
            double fat = 0;
            int complete = 0;
            int partial = 0;
            int estimate = 0;
            for (DietEntry entry : day.getValue()) {
                calories += entry.calories();
                protein += entry.protein();
                carbs += entry.carbs();
                fat += entry.fat();
                if (DietEntry.COMPLETE.equals(entry.completeness())) {
                    complete++;
                } else if (DietEntry.ESTIMATE.equals(entry.completeness())) {
                    estimate++;
                } else {
                    partial++;
                }
            }
            if (complete > 0 && partial == 0 && estimate == 0) {
                completeDays++;
            } else if (estimate > 0) {
                estimateDays++;
            } else {
                partialDays++;
            }
            evidenceRefs.add("diet:" + day.getKey() + ":" + day.getValue().size());
            days.add(JsonText.object()
                    .string("date", day.getKey().toString())
                    .number("entries", day.getValue().size())
                    .number("calories", calories)
                    .number("proteinG", protein)
                    .number("carbsG", carbs)
                    .number("fatG", fat)
                    .number("completeEntries", complete)
                    .number("partialEntries", partial)
                    .number("estimateEntries", estimate)
                    .build());
        }
        String data = JsonText.object()
                .bool("available", true)
                .field("window", JsonText.object()
                        .string("from", from.toString())
                        .string("to", to.toString())
                        .build())
                .number("recordedDays", byDate.size())
                .number("completeDays", completeDays)
                .number("partialDays", partialDays)
                .number("estimateDays", estimateDays)
                .field("days", AgentJson.array(days))
                .string("note", "估算值需用户确认后才可作为事实；缺失日期不补 0，不做医疗建议")
                .build();
        DataCompleteness completeness = byDate.isEmpty()
                ? DataCompleteness.INSUFFICIENT : DataCompleteness.PARTIAL;
        return success(TOOL_DIET_SUMMARY, data, capRefs(evidenceRefs),
                AlgorithmVersion.CURRENT, completeness, to.toString());
    }

    /** 身体指标：窗口内体重/体脂/腰围等原始记录（只读）。 */
    public ToolResult bodyMetrics(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate to = grantTo(context, dateArg(args, "to", LocalDate.now()));
        LocalDate from = grantFrom(context, dateArg(args, "from", to.minusDays(83)));
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from 不能晚于 to");
        }
        List<BodyMeasurement> measurements;
        try {
            measurements = bodyStorage.loadAllBodyData();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("读取身体数据失败");
        }
        List<BodyMeasurement> inWindow = new ArrayList<>();
        for (BodyMeasurement measurement : measurements) {
            if (measurement != null && measurement.getDate() != null
                    && !measurement.getDate().isBefore(from) && !measurement.getDate().isAfter(to)) {
                inWindow.add(measurement);
            }
        }
        inWindow.sort(Comparator.comparing(BodyMeasurement::getDate));
        List<String> rows = new ArrayList<>();
        List<String> evidenceRefs = new ArrayList<>();
        for (BodyMeasurement measurement : inWindow) {
            evidenceRefs.add("body:" + measurement.getDate());
            rows.add(JsonText.object()
                    .string("date", measurement.getDate().toString())
                    .field("weightKg", JsonText.number(measurement.getWeight()))
                    .field("bodyFatPercent", JsonText.number(measurement.getBodyFatPercentage()))
                    .field("waistCm", JsonText.number(measurement.getWaistCircumference()))
                    .build());
        }
        String data = JsonText.object()
                .bool("available", true)
                .field("window", JsonText.object()
                        .string("from", from.toString())
                        .string("to", to.toString())
                        .build())
                .number("count", rows.size())
                .field("measurements", AgentJson.array(rows))
                .string("note", "原始记录；缺失指标为 null，不推断体脂或健康结论")
                .build();
        DataCompleteness completeness = inWindow.isEmpty()
                ? DataCompleteness.INSUFFICIENT : DataCompleteness.PARTIAL;
        return success(TOOL_BODY_METRICS, data, capRefs(evidenceRefs),
                AlgorithmVersion.CURRENT, completeness, to.toString());
    }

    /** 未来日程查询：窗口内日期/状态/版本/动作处方摘要（只读）。 */
    public ToolResult scheduleQuery(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        LocalDate to = grantTo(context, dateArg(args, "to", LocalDate.now().plusDays(27)));
        LocalDate from = grantFrom(context, dateArg(args, "from", LocalDate.now()));
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from 不能晚于 to");
        }
        String planNameArg = stringArg(args, "planName", context == null ? null : context.planName());
        TrainingPlan plan = loadPlan(planNameArg, false);
        String effectivePlan = plan == null ? planNameArg : plan.getName();
        List<PlannedWorkoutStore.ScheduledWorkout> scheduled;
        try {
            scheduled = PlannedWorkoutStore.loadScheduled(effectivePlan);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("读取日程失败");
        }
        List<String> rows = new ArrayList<>();
        List<String> evidenceRefs = new ArrayList<>();
        for (PlannedWorkoutStore.ScheduledWorkout workout : scheduled) {
            if (workout == null || workout.date() == null
                    || workout.date().isBefore(from) || workout.date().isAfter(to)) {
                continue;
            }
            int plannedSets = 0;
            List<String> exercises = new ArrayList<>();
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                plannedSets += Math.max(0, exercise.sets());
                exercises.add(JsonText.object()
                        .string("name", exercise.name())
                        .number("sets", exercise.sets())
                        .number("reps", exercise.reps())
                        .field("weightKg", JsonText.number(exercise.weight()))
                        .build());
            }
            evidenceRefs.add("planned:" + workout.uuid());
            rows.add(JsonText.object()
                    .string("uuid", workout.uuid())
                    .string("date", workout.date().toString())
                    .string("name", workout.name())
                    .string("focus", workout.focus())
                    .string("state", workout.state())
                    .number("revision", workout.revision())
                    .number("plannedSets", plannedSets)
                    .field("exercises", AgentJson.array(exercises))
                    .build());
        }
        String data = JsonText.object()
                .bool("available", plan != null)
                .string("planName", effectivePlan)
                .field("window", JsonText.object()
                        .string("from", from.toString())
                        .string("to", to.toString())
                        .build())
                .number("count", rows.size())
                .field("workouts", AgentJson.array(rows))
                .build();
        DataCompleteness completeness = plan == null ? DataCompleteness.INSUFFICIENT
                : (rows.isEmpty() ? DataCompleteness.INSUFFICIENT : DataCompleteness.PARTIAL);
        return success(TOOL_SCHEDULE_QUERY, data, capRefs(evidenceRefs),
                AlgorithmVersion.CURRENT, completeness, to.toString());
    }

    /** 长期记忆检索：返回 source/confidence/updatedAt，供模型引用；删除/纠错只由用户操作。 */
    public ToolResult memorySearch(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        String query = stringArg(args, "query", null);
        String categoryText = stringArg(args, "category", null);
        MemoryService.Category category = null;
        if (categoryText != null && !categoryText.isBlank()) {
            category = MemoryService.Category.valueOf(categoryText.trim().toUpperCase(java.util.Locale.ROOT));
        }
        int limit = Math.max(1, Math.min(20, intArg(args, "limit", 10)));
        String profileId = context == null ? null : context.profileId();
        List<MemoryService.MemoryEntry> entries;
        try {
            entries = memoryService.search(profileId, query, category, null, limit);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("读取长期记忆失败");
        }
        List<String> rows = new ArrayList<>();
        List<String> evidenceRefs = new ArrayList<>();
        for (MemoryService.MemoryEntry entry : entries) {
            evidenceRefs.add("memory:" + entry.id());
            rows.add(JsonText.object()
                    .string("id", entry.id())
                    .string("category", entry.category().name())
                    .string("key", entry.memoryKey())
                    .string("value", entry.value())
                    .string("source", entry.source())
                    .string("confidence", entry.confidence().name())
                    .string("updatedAt", entry.updatedAt())
                    .build());
        }
        List<String> conflicts = new ArrayList<>();
        try {
            for (MemoryService.MemoryConflict conflict : memoryService.conflicts(profileId)) {
                conflicts.add(conflict.memoryKey());
            }
        } catch (RuntimeException ignored) {
        }
        String data = JsonText.object()
                .bool("available", true)
                .number("count", rows.size())
                .field("memories", AgentJson.array(rows))
                .strings("conflictKeys", conflicts)
                .string("note", "长期记忆仅来自用户明确输入或规则推导；冲突需用户确认，不由模型自动合并")
                .build();
        return success(TOOL_MEMORY_SEARCH, data, capRefs(evidenceRefs),
                AgentVersion.TOOL_CONTRACT, DataCompleteness.PARTIAL,
                LocalDate.now().toString());
    }

    /** 版本化 Fitness Skill：训练规划/渐进超负荷/营养分析/周期复盘（只读）。 */
    public ToolResult runSkill(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        String skillId = stringArg(args, "skillId", null);
        Map<String, Object> payload = Map.of();
        Object rawPayload = args.get("payload");
        if (rawPayload instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            payload = typed;
        }
        agent.skills.SkillResult result = skillRegistry.run(skillId,
                new agent.skills.SkillContext(context == null ? null : context.profileId(),
                        context == null ? null : context.planName()), payload);
        return success(TOOL_RUN_SKILL, result.toEnvelopeJson(), result.evidenceRefs(),
                result.algorithmVersion(),
                DataCompleteness.valueOf(result.dataCompleteness()),
                LocalDate.now().toString());
    }

    /** Fitness Profile/目标摘要：只返回用户主动填写的目标/经验/频率与安全标记，不推断。 */
    public ToolResult profileSummary(AgentToolContext context, String argsJson) {
        FitnessProfile profile = FitnessProfileStore.load(context == null ? null : context.profileId());
        boolean available = profile.anyProvided();
        String data = JsonText.object()
                .bool("available", available)
                .string("goal", profile.nutrition().goal() == null ? null
                        : profile.nutrition().goal().name())
                .string("experience", profile.experience())
                .string("trainingGoal", profile.trainingGoal() == null ? null
                        : profile.trainingGoal().name())
                .field("daysPerWeek", profile.daysPerWeek() == null ? "null"
                        : String.valueOf(profile.daysPerWeek()))
                .string("activityLevel", profile.nutrition().activityLevel() == null ? null
                        : profile.nutrition().activityLevel().name())
                .string("macroPreference", profile.nutrition().macroPreference() == null ? null
                        : profile.nutrition().macroPreference().name())
                .bool("safetySensitive", profile.nutrition().safetySensitive())
                .number("ageYears", profile.nutrition().ageYears() == null ? null
                        : profile.nutrition().ageYears().doubleValue())
                .field("heightCm", JsonText.number(profile.nutrition().heightCm()))
                .string("note", available ? "用户自愿填写；缺失字段保持未知，不推断"
                        : "尚未设置 Fitness Profile/目标；营养估计将使用保守冷启动或提示数据不足")
                .build();
        return success(TOOL_PROFILE_SUMMARY, data, List.of(), AgentVersion.TOOL_CONTRACT,
                available ? DataCompleteness.PARTIAL : DataCompleteness.INSUFFICIENT,
                LocalDate.now().toString());
    }

    // ------------------------------------------------------------------
    /** 自适应目标/策略/最近决策/结果查询（只读，不写计划）。 */
    public ToolResult adaptiveStatus(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        String goalId = stringArg(args, "goalId", null);
        int limit = Math.max(1, Math.min(20, intArg(args, "limit", 5)));
        String profileId = context == null ? storage.Database.DEFAULT_PROFILE_ID : context.profileId();
        storage.AdaptiveDecisionStorage adaptive = new storage.AdaptiveDecisionStorage();
        List<application.adaptive.GoalState> goals = adaptive.goals(profileId, 50);
        if (goalId != null && !goalId.isBlank()) {
            String wanted = goalId.trim();
            goals = goals.stream().filter(goal -> wanted.equals(goal.id())).toList();
        }
        List<String> goalJson = new ArrayList<>();
        List<String> decisionJson = new ArrayList<>();
        List<String> outcomeJson = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        for (application.adaptive.GoalState goal : goals) {
            evidence.add("goal:" + goal.id());
            goalJson.add(JsonText.object()
                    .string("id", goal.id())
                    .string("goalType", goal.goalType())
                    .string("metricId", goal.targetMetricId())
                    .string("direction", goal.targetDirection())
                    .string("scope", goal.targetScope())
                    .number("targetValue", goal.targetValue())
                    .string("unit", goal.targetUnit())
                    .number("rangeLow", goal.targetRangeLow())
                    .number("rangeHigh", goal.targetRangeHigh())
                    .number("minMeaningfulChange", goal.minMeaningfulChange())
                    .number("horizonWeeks", goal.horizonWeeks())
                    .number("revision", goal.revision())
                    .string("state", goal.state())
                    .string("achievementState", goal.achievementState())
                    .string("achievedAt", goal.achievedAt())
                    .build());
            List<application.adaptive.DecisionEvent> decisions =
                    adaptive.decisions(profileId, goal.id(), limit);
            for (application.adaptive.DecisionEvent decision : decisions) {
                evidence.add("decision:" + decision.id());
                evidence.addAll(decision.basis().evidenceRefs());
                decisionJson.add(JsonText.object()
                        .string("id", decision.id())
                        .string("goalId", decision.goalId())
                        .string("action", decision.action())
                        .string("metricId", decision.basis().metricId())
                        .string("scope", decision.basis().metricScope())
                        .number("currentValue", decision.basis().metricValue())
                        .number("baselineValue", decision.basis().baselineValue())
                        .string("confidence", decision.basis().confidence())
                        .string("rationale", decision.basis().rationale())
                        .strings("reasonCodes", decision.reasonCodes())
                        .string("createdAt", decision.createdAt())
                        .field("proposedChange", decision.proposedChangeJson() == null
                                ? "null" : decision.proposedChangeJson())
                        .build());
            }
            for (application.adaptive.OutcomeEvaluation outcome :
                    adaptive.outcomesForGoal(profileId, goal.id(), limit)) {
                evidence.add("outcome:" + outcome.id());
                outcomeJson.add(JsonText.object()
                        .string("id", outcome.id())
                        .string("decisionId", outcome.decisionId())
                        .string("goalId", outcome.goalId())
                        .string("status", outcome.status())
                        .string("metricId", outcome.expectedMetric())
                        .number("observedValue", outcome.observedValue())
                        .number("baselineValue", outcome.plan().baselineValue())
                        .number("interventionDelta", outcome.interventionDelta())
                        .string("goalAchievement", outcome.goalAchievement())
                        .string("conclusion", outcome.conclusion())
                        .string("windowStart", outcome.plan().observedWindowStart())
                        .string("windowEnd", outcome.plan().observedWindowEnd())
                        .string("executionState", outcome.plan().executionState())
                        .build());
            }
        }
        String data = JsonText.object()
                .field("goals", AgentJson.array(goalJson))
                .field("decisions", AgentJson.array(decisionJson))
                .field("outcomes", AgentJson.array(outcomeJson))
                .strings("evidenceRefs", evidence)
                .bool("readOnly", true)
                .build();
        DataCompleteness completeness = goals.isEmpty() ? DataCompleteness.INSUFFICIENT
                : (decisionJson.isEmpty() && outcomeJson.isEmpty()
                ? DataCompleteness.PARTIAL : DataCompleteness.FULL);
        return success(AgentPolicy.TOOL_ADAPTIVE_STATUS, data, evidence,
                application.adaptive.AdaptiveDecisionService.ALGORITHM_VERSION,
                completeness, LocalDate.now().toString());
    }

    // 提案工具
    // ------------------------------------------------------------------

    /** 只创建「未来日程重量调整」提案（AWAITING_CONFIRMATION），绝不应用。 */
    public ToolResult proposeScheduleWeightAdjustment(AgentToolContext context, String argsJson) {
        Map<String, Object> args = objectArgs(argsJson);
        String workoutUuid = stringArg(args, "workoutUuid", null);
        String exerciseName = stringArg(args, "exerciseName", null);
        Double fromWeightKg = doubleArg(args, "fromWeightKg", null);
        Double toWeightKg = doubleArg(args, "toWeightKg", null);
        Long expectedRevision = longArg(args, "expectedRevision", null);
        String recommendationId = stringArg(args, "recommendationId", null);
        if (workoutUuid == null || exerciseName == null || fromWeightKg == null
                || toWeightKg == null || expectedRevision == null) {
            throw new IllegalArgumentException("提案参数不完整");
        }
        if (recommendationId == null || recommendationId.isBlank()) {
            throw new IllegalArgumentException(
                    "提案缺少专业建议依据 recommendationId：不允许凭任意最新事件直接创建调整处方");
        }
        ProposalService.ScheduleAdjustment adjustment;
        try {
            adjustment = new ProposalService.ScheduleAdjustment(workoutUuid.trim(),
                    exerciseName.trim(), fromWeightKg, toWeightKg, expectedRevision,
                    recommendationId == null || recommendationId.isBlank() ? null : recommendationId.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("提案参数非法：" + e.getMessage(), e);
        }
        String proposalId;
        try {
            proposalId = proposalService.createScheduleWeightAdjustment(adjustment);
        } catch (DomainError error) {
            throw error;
        }
        ProposalService.ProposalView view = proposalService.view(proposalId).orElse(null);
        String data = JsonText.object()
                .string("proposalId", proposalId)
                .string("state", view == null ? "AWAITING_CONFIRMATION" : view.state())
                .string("kind", view == null ? ProposalService.KIND_SCHEDULE_WEIGHT : view.kind())
                .string("payloadHash", view == null ? null : view.payloadHash())
                .field("preview", JsonText.object()
                        .string("workoutUuid", adjustment.workoutUuid())
                        .string("exerciseName", adjustment.exerciseName())
                        .field("fromWeightKg", JsonText.number(adjustment.fromWeightKg()))
                        .field("toWeightKg", JsonText.number(adjustment.toWeightKg()))
                        .number("expectedRevision", adjustment.expectedRevision())
                        .string("recommendationId", adjustment.recommendationId())
                        .build())
                .bool("requiresUserConfirmation", true)
                .string("note", "未修改日程；用户确认后由 ProposalService 单事务应用并写审计")
                .build();
        String payload = JsonText.object()
                .bool("ok", true)
                .string("tool", TOOL_PROPOSE_SCHEDULE_WEIGHT)
                .string("asOf", LocalDate.now().toString())
                .string("algorithmVersion", AgentVersion.TOOL_CONTRACT)
                .string("dataCompleteness", "FULL")
                .strings("evidenceRefs", List.of("planned_workout:" + adjustment.workoutUuid(),
                        "recommendation:" + recommendationId))
                .bool("truncated", false)
                .field("data", data)
                .build();
        return ToolResult.confirmation(TOOL_PROPOSE_SCHEDULE_WEIGHT, payload);
    }

    // ------------------------------------------------------------------
    // 内部辅助
    // ------------------------------------------------------------------

    private static ToolResult success(String tool, String dataJson, List<String> evidenceRefs,
                                      String algorithmVersion, DataCompleteness completeness, String asOf) {
        String payload = JsonText.object()
                .bool("ok", true)
                .string("tool", tool)
                .string("asOf", asOf)
                .string("algorithmVersion", algorithmVersion)
                .string("dataCompleteness", completeness == null
                        ? DataCompleteness.INSUFFICIENT.name() : completeness.name())
                .strings("evidenceRefs", evidenceRefs == null ? List.of() : evidenceRefs)
                .bool("truncated", false)
                .field("data", dataJson == null ? "null" : dataJson)
                .build();
        return ToolResult.ok(tool, payload);
    }

    private static String scheduledWorkoutJson(PlannedWorkoutStore.ScheduledWorkout workout) {
        List<String> exercises = new ArrayList<>();
        if (workout.exercises() != null) {
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                exercises.add(JsonText.object()
                        .string("name", exercise.name())
                        .number("sets", exercise.sets())
                        .number("reps", exercise.reps())
                        .field("weightKg", JsonText.number(exercise.weight() > 0 ? exercise.weight() : null))
                        .field("rpe", JsonText.number(exercise.rpe() > 0 ? exercise.rpe() : null))
                        .build());
            }
        }
        if (exercises.isEmpty() && workout.prescriptionJson() != null
                && !workout.prescriptionJson().isBlank()) {
            try {
                PlannedWorkoutSnapshot snapshot = PlanSnapshotAdapter.fromPrescriptionJson(
                        workout.prescriptionJson(), workout.date());
                for (var exercise : snapshot.exercises()) {
                    exercises.add(JsonText.object()
                            .string("name", exercise.exerciseName())
                            .number("sets", exercise.workingSets())
                            .field("reps", AgentJson.number(exercise.reps()))
                            .field("weightKg", JsonText.number(exercise.weightKg()))
                            .build());
                }
            } catch (DomainError invalid) {
                // 处方损坏时保持空列表，不猜测动作
            }
        }
        return JsonText.object()
                .string("uuid", workout.uuid())
                .string("planName", workout.planName())
                .string("name", workout.name())
                .string("focus", workout.focus())
                .string("state", workout.state())
                .number("revision", workout.revision())
                .bool("hasPrescription", workout.prescriptionJson() != null
                        && !workout.prescriptionJson().isBlank())
                .field("exercises", AgentJson.array(exercises))
                .build();
    }

    private static String completedSessionJson(TrainingSession session) {
        if (session == null || session.isEmpty()) {
            return "null";
        }
        int workingSets = 0;
        int records = 0;
        double volume = 0;
        for (TrainingRecord record : session.getRecords()) {
            records++;
            for (TrainingSet set : record.getSets()) {
                if (set != null && !set.isWarmup()
                        && TrainingSet.STATE_COMPLETED.equals(set.getState())) {
                    workingSets++;
                    volume += set.getWeight() * set.getReps();
                }
            }
        }
        return JsonText.object()
                .string("date", session.getDate().toString())
                .string("title", session.getTitle())
                .number("records", records)
                .number("workingSets", workingSets)
                .string("status", session.getStatus())
                .field("volumeKg", JsonText.number(volume))
                .build();
    }

    private List<DailyIntake> dailyIntakes(LocalDate asOf) {
        List<DailyIntake> intakes = new ArrayList<>();
        List<DietEntry> entries;
        try {
            entries = dietStorage.entriesBetween(asOf.minusDays(30), asOf);
        } catch (RuntimeException e) {
            return intakes;
        }
        Map<LocalDate, List<DietEntry>> byDate = new TreeMap<>();
        for (DietEntry entry : entries) {
            if (entry != null && entry.date() != null) {
                byDate.computeIfAbsent(entry.date(), key -> new ArrayList<>()).add(entry);
            }
        }
        for (Map.Entry<LocalDate, List<DietEntry>> day : byDate.entrySet()) {
            boolean allComplete = true;
            boolean anyEstimate = false;
            double calories = 0;
            double protein = 0;
            double fat = 0;
            double carbs = 0;
            for (DietEntry entry : day.getValue()) {
                calories += entry.calories();
                protein += entry.protein();
                fat += entry.fat();
                carbs += entry.carbs();
                if (!DietEntry.COMPLETE.equals(entry.completeness())) {
                    allComplete = false;
                }
                if (DietEntry.ESTIMATE.equals(entry.completeness())) {
                    anyEstimate = true;
                }
            }
            if (allComplete && calories > 0) {
                intakes.add(DailyIntake.complete(day.getKey(), calories, protein, fat, carbs));
            } else if (anyEstimate) {
                intakes.add(DailyIntake.estimate(day.getKey(), calories > 0 ? calories : null));
            } else {
                intakes.add(DailyIntake.partial(day.getKey(), calories > 0 ? calories : null));
            }
        }
        return intakes;
    }

    private static String sessionRef(TrainingSession session) {
        String clientId = session.getClientId();
        return "session:" + (clientId == null || clientId.isBlank()
                ? session.getDate().toString() : clientId);
    }

    private static List<String> capRefs(List<String> refs) {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> distinct = new LinkedHashSet<>(refs);
        if (distinct.size() <= MAX_EVIDENCE_REFS) {
            return List.copyOf(distinct);
        }
        List<String> limited = new ArrayList<>(distinct);
        return List.copyOf(limited.subList(0, MAX_EVIDENCE_REFS));
    }

    // ---- 参数解析（严格：非法 JSON/类型直接抛，由注册表映射为 INVALID_ARGUMENT） ----

    static Map<String, Object> objectArgs(String argsJson) {
        String text = argsJson == null ? "" : argsJson.trim();
        if (text.isEmpty()) {
            return Map.of();
        }
        Object parsed = SimpleJson.parse(text);
        if (!(parsed instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("参数必须是 JSON 对象");
        }
        return SimpleJson.asObject(parsed);
    }

    static String stringArg(Map<String, Object> args, String key, String fallback) {
        Object value = args.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    static int intArg(Map<String, Object> args, String key, int fallback) {
        Object value = args.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                double parsed = Double.parseDouble(text.trim());
                if (parsed == Math.rint(parsed) && parsed >= Integer.MIN_VALUE
                        && parsed <= Integer.MAX_VALUE) {
                    return (int) parsed;
                }
            } catch (NumberFormatException ignored) {
                // fall through
            }
            throw new IllegalArgumentException(key + " 必须是整数");
        }
        return fallback;
    }

    static Double doubleArg(Map<String, Object> args, String key, Double fallback) {
        Object value = args.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                throw new IllegalArgumentException(key + " 必须是数值");
            }
        }
        throw new IllegalArgumentException(key + " 必须是数值");
    }

    static Long longArg(Map<String, Object> args, String key, Long fallback) {
        Object value = args.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                throw new IllegalArgumentException(key + " 必须是整数");
            }
        }
        throw new IllegalArgumentException(key + " 必须是整数");
    }

    static LocalDate dateArg(Map<String, Object> args, String key, LocalDate fallback) {
        String text = stringArg(args, key, null);
        if (text == null) {
            return fallback;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(key + " 必须是 YYYY-MM-DD");
        }
    }
}
