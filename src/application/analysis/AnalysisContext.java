package application.analysis;

import application.analysis.core.AnalysisDataset;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.ExerciseMetaPort;
import intelligence.FeatureService;
import intelligence.LoadRecoveryService;
import intelligence.MetricService;
import model.BodyMeasurement;
import model.TrainingPlan;
import model.TrainingSession;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单次查询上下文：懒加载各视图需要的只读数据，统一存放告警与 M2 服务实例。
 *
 * <p>数据延迟加载：BODY 不读训练数据；CYCLE_REVIEW 才读日程/版本/周期/建议/提案，避免无关查询。</p>
 */
final class AnalysisContext {

    private final AnalysisDataSource source;
    private final TrainingPlan requestedPlan;
    private final AnalysisWindow.Resolved window;
    private final AnalysisFilter filter;
    private final AnalysisOptions options;
    private final ExerciseMetaPort metaPort;
    private final MetricService metricService;
    private final FeatureService featureService;
    private final LoadRecoveryService loadRecoveryService;
    private final AnalysisFingerprint fingerprint;
    private final LocalDate today;
    private final Instant now;
    private final ZoneId zone;
    private final List<String> warnings = new ArrayList<>();

    private TrainingPlan loadedPlan;
    private TrainingPlan metricPlan;
    private String datasetVersion;
    private List<BodyMeasurement> bodyMeasurements;
    private List<AnalysisDataSource.PlannedWorkoutRecord> plannedWorkouts;
    private List<AnalysisDataSource.PlanVersionRecord> planVersions;
    private List<AnalysisDataSource.CycleRecord> cycles;
    private List<AnalysisDataSource.RecommendationRecord> recommendations;
    private List<AnalysisDataSource.ProposalRecord> proposals;
    private Map<String, AnalysisDataSource.ProposalRecord> proposalsById;

    AnalysisContext(AnalysisDataSource source, TrainingPlan requestedPlan, AnalysisWindow.Resolved window,
                    AnalysisFilter filter, AnalysisOptions options, ExerciseMetaPort metaPort,
                    AnalysisFingerprint fingerprint, LocalDate today, Instant now, ZoneId zone) {
        this.source = source;
        this.requestedPlan = requestedPlan;
        this.window = window;
        this.filter = filter == null ? AnalysisFilter.none() : filter;
        this.options = options == null ? AnalysisOptions.defaults() : options;
        this.metaPort = metaPort;
        this.metricService = new MetricService(metaPort);
        this.featureService = FeatureService.of(metricService);
        this.loadRecoveryService = new LoadRecoveryService(metricService);
        this.fingerprint = fingerprint;
        this.today = today;
        this.now = now;
        this.zone = zone == null ? ZoneId.systemDefault() : zone;
    }

    AnalysisDataSource source() {
        return source;
    }

    /** 请求的计划（UI 当前计划对象；仅取名称/uuid，训练数据从数据源重新读取）。 */
    TrainingPlan requestedPlan() {
        return requestedPlan;
    }

    AnalysisWindow.Resolved window() {
        return window;
    }

    AnalysisFilter filter() {
        return filter;
    }

    AnalysisOptions options() {
        return options;
    }

    ExerciseMetaPort metaPort() {
        return metaPort;
    }

    MetricService metricService() {
        return metricService;
    }

    FeatureService featureService() {
        return featureService;
    }

    LoadRecoveryService loadRecoveryService() {
        return loadRecoveryService;
    }

    AnalysisFingerprint fingerprint() {
        return fingerprint;
    }

    LocalDate today() {
        return today;
    }

    Instant now() {
        return now;
    }

    ZoneId zone() {
        return zone;
    }

    /** 计划名（非空）。 */
    String planName() {
        return requestedPlan.getName();
    }

    /** 计划 uuid（可能为空：旧数据未接线）。 */
    String planUuid() {
        return requestedPlan.getUuid();
    }

    // ------------------------------------------------------------------
    // 训练数据
    // ------------------------------------------------------------------

    /** 从数据库重新加载计划（含全部会话）；DB 无会话但传入计划有会话时回退内存并告警。 */
    TrainingPlan plan() {
        if (loadedPlan != null) {
            return loadedPlan;
        }
        TrainingPlan fromDb = source.loadTrainingPlan(planName());
        if (fromDb.getSessions().isEmpty() && !requestedPlan.getSessions().isEmpty()) {
            warn("数据库中没有该计划的训练会话，已回退使用当前内存计划；来源仍按会话日期/clientId 追踪，保存后请重新查询。");
            fromDb = requestedPlan;
        }
        if (fromDb.getUuid() == null || fromDb.getUuid().isBlank()) {
            fromDb.setUuid(planUuid());
        }
        loadedPlan = fromDb;
        return loadedPlan;
    }

    /** 参与计算的计划：有计划版本过滤时只保留命中版本的日期会话；否则原计划。 */
    TrainingPlan metricPlan() {
        if (metricPlan != null) {
            return metricPlan;
        }
        TrainingPlan base = plan();
        if (!filter.hasPlanVersion()) {
            AnalysisDataset dataset = new UnifiedAnalysisService().dataset(base);
            datasetVersion = dataset.datasetVersion();
            metricPlan = dataset.effectivePlan();
            return metricPlan;
        }
        TrainingPlan filtered = new TrainingPlan(planName());
        filtered.setUuid(planUuid());
        for (model.Exercise exercise : base.getExercises()) {
            filtered.addExercise(exercise);
        }
        for (TrainingSession session : base.getSessions()) {
            if (planVersionAllows(session.getDate())) {
                filtered.addSession(session);
            }
        }
        if (filtered.getSessions().isEmpty()) {
            warn("计划版本过滤 " + filter.planVersionId() + " 没有匹配到任何日程日期：训练类视图将为空（训练会话本身不保存 plan_version_id，只能按同日日程快照匹配）。");
        }
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(filtered);
        datasetVersion = dataset.datasetVersion();
        metricPlan = dataset.effectivePlan();
        return metricPlan;
    }

    /** 全部完成会话（按日期升序）。 */
    List<TrainingSession> completedSessions() {
        return AnalysisSupport.completedSessions(metricPlan().getSessions());
    }

    /** 落在时间窗内的完成会话（含计划版本过滤）。 */
    List<TrainingSession> sessionsInWindow() {
        List<TrainingSession> result = new ArrayList<>();
        for (TrainingSession session : completedSessions()) {
            if (window.contains(session.getDate()) && planVersionAllows(session.getDate())) {
                result.add(session);
            }
        }
        return result;
    }

    /** 计划版本过滤是否允许该日期：无过滤恒 true；否则要求同日存在命中版本的日程快照。 */
    boolean planVersionAllows(LocalDate date) {
        if (!filter.hasPlanVersion()) {
            return true;
        }
        for (AnalysisDataSource.PlannedWorkoutRecord record : plannedWorkouts()) {
            if (date.equals(record.date()) && filter.matchesPlanVersion(record.planVersionId())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 身体数据
    // ------------------------------------------------------------------

    /** 全部身体测量（按日期升序）。 */
    List<BodyMeasurement> measurements() {
        if (bodyMeasurements == null) {
            List<BodyMeasurement> loaded = new ArrayList<>(AnalysisSupport.safe(source.loadBodyMeasurements()));
            loaded.removeIf(item -> item == null || item.getDate() == null);
            loaded.sort(java.util.Comparator.comparing(BodyMeasurement::getDate));
            bodyMeasurements = loaded;
        }
        return bodyMeasurements;
    }

    /** 本次深度分析使用的统一数据集版本。 */
    String datasetVersion() {
        if (datasetVersion == null) {
            metricPlan();
        }
        return datasetVersion == null ? "unknown" : datasetVersion;
    }

    /** 窗口内的身体测量。 */
    List<BodyMeasurement> measurementsInWindow() {
        List<BodyMeasurement> result = new ArrayList<>();
        for (BodyMeasurement measurement : measurements()) {
            if (window.contains(measurement.getDate())) {
                result.add(measurement);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------
    // 计划 / 周期 / 建议 / 提案
    // ------------------------------------------------------------------

    /** 计划日程（全部；按日期升序）。 */
    List<AnalysisDataSource.PlannedWorkoutRecord> plannedWorkouts() {
        if (plannedWorkouts == null) {
            List<AnalysisDataSource.PlannedWorkoutRecord> loaded = new ArrayList<>(AnalysisSupport.safe(source.loadPlannedWorkouts(planName())));
            loaded.removeIf(record -> record == null || record.date() == null);
            loaded.sort(java.util.Comparator.comparing(AnalysisDataSource.PlannedWorkoutRecord::date).thenComparing(AnalysisDataSource.PlannedWorkoutRecord::uuid));
            plannedWorkouts = loaded;
        }
        return plannedWorkouts;
    }

    /** 窗口内计划日程（含计划版本过滤）。 */
    List<AnalysisDataSource.PlannedWorkoutRecord> plannedInWindow() {
        List<AnalysisDataSource.PlannedWorkoutRecord> result = new ArrayList<>();
        for (AnalysisDataSource.PlannedWorkoutRecord record : plannedWorkouts()) {
            if (window.contains(record.date()) && filter.matchesPlanVersion(record.planVersionId())) {
                result.add(record);
            }
        }
        return result;
    }

    /** 计划版本；无 uuid 时返回空列表。 */
    List<AnalysisDataSource.PlanVersionRecord> planVersions() {
        if (planVersions == null) {
            planVersions = List.copyOf(AnalysisSupport.safe(source.loadPlanVersions(planUuid())));
        }
        return planVersions;
    }

    /** 训练周期；无 uuid 时返回空列表。 */
    List<AnalysisDataSource.CycleRecord> cycles() {
        if (cycles == null) {
            cycles = List.copyOf(AnalysisSupport.safe(source.loadCycles(planUuid())));
        }
        return cycles;
    }

    /** 全部建议（按创建时间升序；解析失败的行会被过滤并告警）。 */
    List<AnalysisDataSource.RecommendationRecord> recommendations() {
        if (recommendations == null) {
            recommendations = List.copyOf(AnalysisSupport.safe(source.loadRecommendations()));
        }
        return recommendations;
    }

    /** 窗口内的建议（按创建时间的本地日期判定）。 */
    List<AnalysisDataSource.RecommendationRecord> recommendationsInWindow() {
        List<AnalysisDataSource.RecommendationRecord> result = new ArrayList<>();
        int unparsed = 0;
        for (AnalysisDataSource.RecommendationRecord record : recommendations()) {
            Instant created = AnalysisSupport.parseInstantOrNull(record.createdAt(), zone);
            if (created == null) {
                unparsed++;
                continue;
            }
            LocalDate date = AnalysisSupport.localDateOf(created, zone);
            if (window.contains(date)) {
                result.add(record);
            }
        }
        if (unparsed > 0) {
            warn("有 " + unparsed + " 条建议的创建时间无法解析（既不是 ISO instant 也不是本地时间戳），未纳入周期复盘，也不推断其状态。");
        }
        return result;
    }

    /** 全部提案。 */
    List<AnalysisDataSource.ProposalRecord> proposals() {
        if (proposals == null) {
            proposals = List.copyOf(AnalysisSupport.safe(source.loadProposals()));
        }
        return proposals;
    }

    /** 按 id 查提案。 */
    AnalysisDataSource.ProposalRecord proposalById(String proposalId) {
        if (proposalId == null || proposalId.isBlank()) {
            return null;
        }
        if (proposalsById == null) {
            Map<String, AnalysisDataSource.ProposalRecord> map = new LinkedHashMap<>();
            for (AnalysisDataSource.ProposalRecord record : proposals()) {
                if (record != null) {
                    map.put(record.id(), record);
                }
            }
            proposalsById = map;
        }
        return proposalsById.get(proposalId.trim());
    }

    // ------------------------------------------------------------------
    // 告警
    // ------------------------------------------------------------------

    /** 追加一条告警（去重、保持顺序）。 */
    void warn(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        String text = message.trim();
        if (!warnings.contains(text)) {
            warnings.add(text);
        }
    }

    /** 当前告警快照。 */
    List<String> warnings() {
        return List.copyOf(warnings);
    }
}
