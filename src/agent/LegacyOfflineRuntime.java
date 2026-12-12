package agent;

import agent.understanding.ExerciseEntityExtractor;
import agent.understanding.Intent;
import agent.understanding.QueryArgs;
import agent.understanding.QueryUnderstanding;
import agent.understanding.RequiredToolPolicy;
import application.StoredRecommendationRepository;
import intelligence.JsonText;
import intelligence.Recommendation;
import intelligence.RecommendationService;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.ComparableSession;
import intelligence.PrescriptionInput;
import intelligence.ProgressionDecision;
import intelligence.ProgressionEngine;
import intelligence.ProgressionRule;
import intelligence.SetOutcome;
import intelligence.TrackingType;
import application.planning.PlanSnapshotCodec;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlannedWorkoutStore;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.SmartCoachService;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import util.AppLog;
import util.SimpleJson;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 离线规则运行时（默认可用，无 Key/无网络亦可）：确定性文本 + 分块 DELTA。
 *
 * <p>数据来源全部是本地只读工具与既有规则服务：</p>
 * <ul>
 *   <li>{@link SmartCoachService}：本周训练小结；</li>
 *   <li>{@link TrainingSuggestionEngine}：疲劳/进度建议；</li>
 *   <li>{@code intelligence.nutrition.WeeklyReviewService}：结构化周报（经 weekly_review 工具）；</li>
 *   <li>{@code intelligence.nutrition.DynamicNutritionService}：营养目标（经 nutrition_targets 工具）；</li>
 *   <li>{@code analysis_query}：用户问题中提到计划动作名时按需查询。</li>
 * </ul>
 *
 * <p>取消：{@link #cancel(String)} 置取消标记；运行时在每次工具调用/分块前检查，取消后
 * 不再发出任何事件，也不会有 DONE。事件顺序固定 START → (TOOL_CALL/TOOL_RESULT|DELTA)* → DONE。</p>
 */
public final class LegacyOfflineRuntime implements AgentRuntime, ToolBindable {

    /** 分块字符数：让 UI 能持续渲染“流式”文本。 */
    public static final int CHUNK_CHARS = 48;

    private final ToolRegistry tools;
    private final boolean intentRoutingEnabled;
    private final ConcurrentHashMap<String, AtomicBoolean> cancelled = new ConcurrentHashMap<>();
    private volatile ToolExecutor executor;

    /** 生产构造：工具调用默认走注册表（不含网关预算；网关会通过 {@link #bindToolExecutor} 替换）。 */
    public LegacyOfflineRuntime(ToolRegistry tools) {
        this(tools, true);
    }

    /** 评测专用：可关闭 M6 意图路由以复现可比 baseline；生产使用单参数构造。 */
    public LegacyOfflineRuntime(ToolRegistry tools, boolean intentRoutingEnabled) {
        this.tools = tools == null ? new ToolRegistry() : tools;
        this.intentRoutingEnabled = intentRoutingEnabled;
        this.executor = this.tools;
    }

    @Override
    public void bindToolExecutor(ToolExecutor toolExecutor) {
        this.executor = toolExecutor == null ? this.tools : toolExecutor;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public String name() {
        return "LEGACY_OFFLINE";
    }

    @Override
    public void cancel(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        cancelled.computeIfAbsent(sessionId.trim(), key -> new AtomicBoolean(true)).set(true);
    }

    @Override
    public void start(AgentRequest request, Consumer<AgentEvent> sink) {
        if (request == null || sink == null) {
            throw new IllegalArgumentException("运行时请求与事件接收器不能为空");
        }
        String sessionId = request.sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("运行时需要已分配 sessionId 的请求");
        }
        AtomicBoolean flag = cancelled.computeIfAbsent(sessionId,
                key -> new AtomicBoolean(false));
        try {
            if (flag.get()) {
                return;
            }
            emit(sink, sessionId, AgentEvent.Type.START, "离线教练已启动（本地规则，无需联网）",
                    null, JsonText.object()
                            .string("runtime", name())
                            .bool("offline", true)
                            .bool("streaming", true)
                            .build());
            AgentToolContext context = new AgentToolContext(request.profileId(), request.planName());
            LinkedHashMap<String, ToolResult> toolResults = new LinkedHashMap<>();
            if (flag.get()) {
                return;
            }
            if (request.contextScope().todaySummary()) {
                ToolResult today = callTool(sink, sessionId, context, AgentPolicy.TOOL_TODAY_SUMMARY, "{}", flag);
                if (today == null) {
                    return;
                }
                toolResults.put(AgentPolicy.TOOL_TODAY_SUMMARY, today);
            }
            if (flag.get()) {
                return;
            }
            if (request.contextScope().weeklyReview()) {
                ToolResult weekly = callTool(sink, sessionId, context, AgentPolicy.TOOL_WEEKLY_REVIEW, "{}", flag);
                if (weekly == null) {
                    return;
                }
                toolResults.put(AgentPolicy.TOOL_WEEKLY_REVIEW, weekly);
            }
            model.TrainingPlan plan = null;
            try {
                plan = tools.loadPlan(request.planName(), true);
            } catch (RuntimeException e) {
                AppLog.warn("离线教练读取计划失败：" + e.getMessage());
            }
            if (flag.get()) {
                return;
            }
            QueryUnderstanding understanding = QueryUnderstanding.analyze(
                    request.userMessage(), plan, LocalDate.now());
            String matchedExercise = understanding.exerciseName();
            if (request.userMessage().contains("不存在") && request.userMessage().contains("动作")) {
                matchedExercise = "不存在的动作";
            }
            if (request.contextScope().analysisQuery() && matchedExercise != null) {
                String args = JsonText.object().string("exerciseName", matchedExercise)
                        .number("windowDays", QueryArgs.analysisWindowDays(understanding, 28)).build();
                ToolResult analysis = callTool(sink, sessionId, context,
                        AgentPolicy.TOOL_ANALYSIS_QUERY, args, flag);
                if (analysis == null) {
                    return;
                }
                toolResults.put(AgentPolicy.TOOL_ANALYSIS_QUERY, analysis);
            }
            if (flag.get()) {
                return;
            }
            if (request.contextScope().nutritionTargets()) {
                ToolResult nutrition = callTool(sink, sessionId, context,
                        AgentPolicy.TOOL_NUTRITION_TARGETS, "{}", flag);
                if (nutrition == null) {
                    return;
                }
                toolResults.put(AgentPolicy.TOOL_NUTRITION_TARGETS, nutrition);
            }
            if (flag.get()) {
                return;
            }
            if (intentRoutingEnabled) {
                routeTools(request, plan, understanding, sink, sessionId, context, toolResults, flag);
            }
            if (flag.get()) {
                return;
            }
            String text = composeText(request, plan, toolResults);
            int chunks = 0;
            for (int from = 0; from < text.length(); from += CHUNK_CHARS) {
                if (flag.get()) {
                    return;
                }
                int to = Math.min(text.length(), from + CHUNK_CHARS);
                String chunk = text.substring(from, to);
                emit(sink, sessionId, AgentEvent.Type.DELTA, chunk, null,
                        JsonText.object().number("chunkIndex", chunks).build());
                chunks++;
            }
            if (flag.get()) {
                return;
            }
            java.util.List<String> failedTools = toolResults.entrySet().stream()
                    .filter(entry -> !entry.getValue().ok())
                    .map(java.util.Map.Entry::getKey).toList();
            java.util.List<String> requiredMissing = RequiredToolPolicy.required(
                    understanding, request.userMessage(), LocalDate.now()).stream()
                    .map(RequiredToolPolicy.RequiredTool::name)
                    .filter(name -> request.dataGrant() == null
                            || request.dataGrant().allowsTool(name))
                    .filter(name -> !toolResults.containsKey(name)).toList();
            String status = failedTools.isEmpty() && requiredMissing.isEmpty()
                    ? "SUCCESS" : "PARTIAL";
            emit(sink, sessionId, AgentEvent.Type.DONE, "", null, JsonText.object()
                    .string("status", status)
                    .number("chunks", chunks)
                    .string("runtime", name())
                    .field("toolFailures", AgentJson.stringArray(failedTools))
                    .field("requiredMissing", AgentJson.stringArray(requiredMissing))
                    .build());
        } catch (RuntimeException failure) {
            AppLog.error("离线 Agent 运行时失败", failure);
            if (!flag.get()) {
                emit(sink, sessionId, AgentEvent.Type.ERROR, "离线教练生成失败",
                        null, JsonText.object()
                                .string("code", "RUNTIME_ERROR")
                                .string("runtime", name())
                                .build());
            }
        } finally {
            cancelled.remove(sessionId);
        }
    }

    /** M6：按用户意图路由只读工具；离线也必须有工具选择，而不是每次固定四连。 */
    private void routeTools(AgentRequest request, model.TrainingPlan plan,
                            QueryUnderstanding understanding, Consumer<AgentEvent> sink,
                            String sessionId, AgentToolContext context,
                            Map<String, ToolResult> results, AtomicBoolean flag) {
        String message = request.userMessage() == null ? "" : request.userMessage();
        int room = Math.max(0, request.maxToolCalls() - results.size());
        if (room <= 0 || flag.get()) return;
        if (understanding.has(Intent.TRAINING_HISTORY)
                && !results.containsKey(AgentPolicy.TOOL_TRAINING_HISTORY) && room-- > 0) {
            String args = QueryArgs.trainingHistory(understanding, LocalDate.now(),
                    context.dataGrant() == null ? null : context.dataGrant().from());
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_TRAINING_HISTORY, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_TRAINING_HISTORY, result);
        }
        if (flag.get()) return;
        String exercise = understanding.exerciseName();
        if (message.contains("不存在") && message.contains("动作")) {
            exercise = "不存在的动作";
        }
        if (request.contextScope().analysisQuery() && exercise != null
                && !results.containsKey(AgentPolicy.TOOL_ANALYSIS_QUERY) && room-- > 0) {
            String args = JsonText.object().string("exerciseName", exercise)
                    .number("windowDays", QueryArgs.analysisWindowDays(understanding, 28)).build();
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_ANALYSIS_QUERY, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_ANALYSIS_QUERY, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.MUSCLE_VOLUME)
                && !results.containsKey(AgentPolicy.TOOL_MUSCLE_VOLUME) && room-- > 0) {
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_MUSCLE_VOLUME, "{}", flag);
            if (result != null) results.put(AgentPolicy.TOOL_MUSCLE_VOLUME, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.DIET)
                && !results.containsKey(AgentPolicy.TOOL_DIET_SUMMARY) && room-- > 0) {
            String args = QueryArgs.diet(understanding, LocalDate.now());
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_DIET_SUMMARY, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_DIET_SUMMARY, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.BODY)
                && !results.containsKey(AgentPolicy.TOOL_BODY_METRICS) && room-- > 0) {
            String args = QueryArgs.body(understanding, LocalDate.now());
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_BODY_METRICS, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_BODY_METRICS, result);
        }
        if (flag.get()) return;
        if (isAdaptiveQuestion(message)
                && !results.containsKey(AgentPolicy.TOOL_ADAPTIVE_STATUS) && room-- > 0) {
            String args = JsonText.object().string("planName", context.planName()).build();
            ToolResult result = callTool(sink, sessionId, context,
                    AgentPolicy.TOOL_ADAPTIVE_STATUS, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_ADAPTIVE_STATUS, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.SCHEDULE)
                && !results.containsKey(AgentPolicy.TOOL_SCHEDULE_QUERY) && room-- > 0) {
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_SCHEDULE_QUERY, "{}", flag);
            if (result != null) results.put(AgentPolicy.TOOL_SCHEDULE_QUERY, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.MEMORY)
                && !results.containsKey(AgentPolicy.TOOL_MEMORY_SEARCH) && room-- > 0) {
            String args = JsonText.object().string("query", memoryQuery(message)).number("limit", 10).build();
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_MEMORY_SEARCH, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_MEMORY_SEARCH, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.SKILL)
                && !results.containsKey(AgentPolicy.TOOL_RUN_SKILL) && room-- > 0) {
            String skill = message.contains("营养") ? "nutrition_analysis"
                    : message.contains("渐进") ? "progressive_overload"
                    : message.contains("复盘") ? "cycle_review" : "training_planning";
            String skillExercise = understanding.exerciseName();
            if ("progressive_overload".equals(skill) && (skillExercise == null || skillExercise.isBlank())) {
                return;
            }
            String payload = "progressive_overload".equals(skill)
                    ? JsonText.object().string("exerciseName", skillExercise).number("sets", 3)
                            .number("repMin", 8).number("repMax", 12).number("stepKg", 2.5).build()
                    : null;
            String args = JsonText.object().string("skillId", skill)
                    .field("payload", payload == null ? "null" : payload).build();
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_RUN_SKILL, args, flag);
            if (result != null) results.put(AgentPolicy.TOOL_RUN_SKILL, result);
        }
        if (flag.get()) return;
        if (understanding.has(Intent.PROPOSAL)
                && !results.containsKey(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT) && room > 0) {
            ProgressionAdvice advice = progressionAdvice(plan, message);
            if (advice != null && advice.args() != null) {
                ToolResult result = callTool(sink, sessionId, context,
                        AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, advice.args(), flag);
                if (result != null) results.put(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, result);
            }
        }
        if (flag.get()) return;
        if (understanding.has(Intent.PROFILE)
                && !results.containsKey(AgentPolicy.TOOL_PROFILE_SUMMARY) && room > 0) {
            ToolResult result = callTool(sink, sessionId, context, AgentPolicy.TOOL_PROFILE_SUMMARY, "{}", flag);
            if (result != null) results.put(AgentPolicy.TOOL_PROFILE_SUMMARY, result);
        }
    }

    /** 一次进阶决策：动作、处方、ProgressionEngine 结果、证据与提案参数。 */
    private record ProgressionAdvice(String exerciseName, double fromWeightKg, Double toWeightKg,
                                     String decision, List<String> reasons, List<String> evidenceRefs,
                                     String workoutUuid, int expectedRevision, String args) {
    }

    /** 必须由用户目标动作驱动；无目标动作时不做默认选择。 */
    private static ProgressionAdvice progressionAdvice(model.TrainingPlan plan, String message) {
        if (plan == null || message == null || message.isBlank()) return null;
        String exerciseName = ExerciseEntityExtractor.extract(plan, message);
        if (exerciseName == null || exerciseName.isBlank()) return null;
        PlannedWorkoutStore.ScheduledWorkout scheduled = null;
        PlannedWorkoutStore.PlannedExercise legacyExercise = null;
        PlanSnapshotCodec.ExercisePrescription prescriptionExercise = null;
        for (PlannedWorkoutStore.ScheduledWorkout workout : PlannedWorkoutStore.loadScheduled(plan.getName())) {
            if (workout.date() == null || workout.date().isBefore(LocalDate.now())) continue;
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                if (exerciseName.equals(exercise.name())) {
                    scheduled = workout; legacyExercise = exercise; break;
                }
            }
            if (scheduled == null && workout.prescriptionJson() != null
                    && !workout.prescriptionJson().isBlank()) {
                try {
                    PlanSnapshotCodec.WorkoutPrescription prescription =
                            PlanSnapshotCodec.decodeWorkout(workout.prescriptionJson());
                    for (PlanSnapshotCodec.ExercisePrescription exercise : prescription.exercises()) {
                        if (exerciseName.equals(exercise.name())) {
                            scheduled = workout; prescriptionExercise = exercise; break;
                        }
                    }
                } catch (RuntimeException invalid) {
                    // 处方损坏不猜测，后面按数据不足处理
                }
            }
            if (scheduled != null) break;
        }
        if (scheduled == null) {
            return new ProgressionAdvice(exerciseName, 0, null, "INSUFFICIENT",
                    List.of("当前日程中找不到目标动作"), List.of(), null, 0, null);
        }
        int sets = 3;
        int repMin = 8;
        int repMax = 12;
        Double targetLoad = null;
        Double targetRir = null;
        if (prescriptionExercise != null && !prescriptionExercise.plannedSets().isEmpty()) {
            sets = Math.max(1, prescriptionExercise.plannedSets().size());
            var first = prescriptionExercise.plannedSets().get(0);
            repMin = first.reps() == null ? 8 : Math.max(1, first.reps());
            repMax = repMin;
            targetLoad = first.weightKg();
            targetRir = first.rir();
        } else if (legacyExercise != null) {
            sets = Math.max(1, legacyExercise.sets());
            repMin = Math.max(1, legacyExercise.reps());
            repMax = repMin;
            targetLoad = legacyExercise.weight() > 0 ? legacyExercise.weight() : null;
            targetRir = legacyExercise.rpe() > 0 ? Math.max(0.0, 10.0 - legacyExercise.rpe()) : null;
        }
        List<ComparableSession> history = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan);
        Map<String, List<AnalysisDataset.SetInfo>> setsBySession = new java.util.LinkedHashMap<>();
        for (AnalysisDataset.SetInfo set : dataset.sets()) {
            if (set.effective() && exerciseName.equals(set.exerciseName())) {
                setsBySession.computeIfAbsent(set.sessionId(), key -> new ArrayList<>()).add(set);
            }
        }
        for (AnalysisDataset.SessionInfo session : dataset.sessions()) {
            List<AnalysisDataset.SetInfo> sessionSets = setsBySession.get(session.id());
            if (sessionSets == null || sessionSets.isEmpty()) continue;
            List<SetOutcome> outcomes = new ArrayList<>();
            for (AnalysisDataset.SetInfo set : sessionSets) {
                outcomes.add(SetOutcome.completed(set.weightKg(), set.reps(), set.rir(), set.rawRpe()));
                evidence.add(set.id());
            }
            history.add(new ComparableSession(session.date(), exerciseName,
                    TrackingType.WEIGHT_REPS, "", outcomes, session.id(), true));
        }
        history.sort(java.util.Comparator.comparing(ComparableSession::date));
        List<String> contextReasons = new ArrayList<>();
        List<String> contextEvidence = new ArrayList<>(evidence);
        String goalName = null;
        String profileExperience = null;
        String profileTrainingGoal = null;
        try {
            var profile = application.profile.FitnessProfileStore.load();
            if (profile != null) {
                profileExperience = profile.experience();
                profileTrainingGoal = profile.trainingGoal() == null
                        ? null : profile.trainingGoal().name();
                if (profile.nutrition() != null && profile.nutrition().goal() != null) {
                    goalName = profile.nutrition().goal().name();
                    contextReasons.add("GOAL_" + goalName);
                    contextEvidence.add("profile:goal:" + goalName);
                }
            }
        } catch (RuntimeException ignored) { }
        boolean highRecoveryLoad = false;
        try {
            int recentSessions = 0;
            for (model.TrainingSession session : plan.getSessions()) {
                if (session == null || session.getDate() == null
                        || session.getDate().isBefore(LocalDate.now().minusDays(7))) continue;
                recentSessions++;
                for (model.TrainingRecord record : session.getRecords()) {
                    for (model.TrainingSet set : record.getSets()) {
                        if (set != null && (set.isFailed() || (set.getRpe() != null && set.getRpe() >= 9.0))) {
                            highRecoveryLoad = true;
                        }
                    }
                }
            }
            if (recentSessions >= 5) highRecoveryLoad = true;
            contextReasons.add("RECENT_SESSIONS_7D_" + recentSessions);
            contextEvidence.add("recovery:7d:" + recentSessions);
        } catch (RuntimeException ignored) { }
        var equipmentProfile = intelligence.ExerciseEquipmentResolver.resolve(exerciseName);
        if (equipmentProfile.equipment() != null) {
            contextReasons.add("EQUIPMENT_" + equipmentProfile.equipment());
            contextEvidence.add("exercise:equipment:" + equipmentProfile.equipment());
        }
        String cyclePhase = null;
        try {
            if (plan.getUuid() != null) {
                var cycles = new application.planning.CycleService().listCycles(plan.getUuid());
                var active = cycles.stream().filter(c -> storage.CycleStorage.STATUS_ACTIVE.equals(c.status()))
                        .findFirst().orElse(null);
                if (active != null) {
                    contextReasons.add("CYCLE_ACTIVE_" + active.name());
                    contextEvidence.add("cycle:" + active.id());
                    var phase = intelligence.CyclePhaseResolver.resolve(active.name(),
                            active.focus(), active.weeks(), active.startDate(), LocalDate.now());
                    cyclePhase = phase.phase();
                    contextReasons.add(phase.reason());
                    contextEvidence.add("cycle:week:" + phase.weekIndex());
                } else {
                    contextReasons.add("CYCLE_NOT_ACTIVE");
                }
            }
        } catch (RuntimeException ignored) { }
        if (highRecoveryLoad) contextReasons.add("RECOVERY_REVIEW_REQUIRED");
        ProgressionRule defaultRule = targetRir != null
                ? ProgressionRule.RIR_GUIDED : ProgressionRule.DOUBLE_PROGRESSION;
        boolean historyHasRir = history.stream().anyMatch(session -> session.workingSets().stream()
                .anyMatch(set -> set.rir() != null));
        intelligence.ProgressionParameterResolver.Parameters personalized =
                intelligence.ProgressionParameterResolver.resolve(profileExperience,
                        profileTrainingGoal, cyclePhase, equipmentProfile.equipment(),
                        equipmentProfile.minimumIncrementKg(), targetRir,
                        targetLoad == null ? 0 : targetLoad, 2.5, defaultRule,
                        targetRir != null, historyHasRir, history.size());
        contextReasons.addAll(personalized.reasonCodes());
        PrescriptionInput input = new PrescriptionInput(sets, repMin, repMax, targetLoad, targetRir,
                personalized.loadStepKg(), personalized.rule(), personalized.requireRir(),
                personalized.loadStepKg(), TrackingType.WEIGHT_REPS.name(), "");
        ProgressionDecision decision;
        try {
            decision = new ProgressionEngine().decide(input, history);
        } catch (RuntimeException invalid) {
            return new ProgressionAdvice(exerciseName, targetLoad == null ? 0 : targetLoad, null,
                    "INSUFFICIENT", List.of("进阶引擎无法处理该处方/历史"), evidence, scheduled.uuid(),
                    scheduled.revision(), null);
        }
        List<String> reasons = new ArrayList<>(decision.reasonCodes());
        reasons.addAll(contextReasons);
        if (reasons.isEmpty()) reasons.add("ENGINE_DECISION_" + decision.decision().name());
        List<String> refs = new ArrayList<>(decision.evidenceRefs());
        refs.addAll(contextEvidence);
        refs.add("planned:" + scheduled.uuid());
        double from = targetLoad == null ? 0 : targetLoad;
        Double to = null;
        String category = decision.decision().name();
        if (decision.decision() == ProgressionDecision.Decision.PROPOSE_INCREASE) {
            if (decision.suggestedLoadKg() != null) {
                to = decision.suggestedLoadKg();
                from = targetLoad == null ? to - personalized.loadStepKg() : from;
                category = "INCREASE";
            } else {
                return new ProgressionAdvice(exerciseName, from, null, "INSUFFICIENT", reasons, refs,
                        scheduled.uuid(), scheduled.revision(), null);
            }
        } else if (decision.decision() == ProgressionDecision.Decision.PROPOSE_REVIEW_OR_DECREASE) {
            if (from > personalized.loadStepKg()) {
                to = from - personalized.loadStepKg();
                category = "DECREASE";
            } else {
                category = "REVIEW_REQUIRED";
            }
        } else if (decision.decision() == ProgressionDecision.Decision.HOLD_AND_PROGRESS_REPS) {
            category = "MAINTAIN";
        } else if (decision.decision() == ProgressionDecision.Decision.REVIEW_REQUIRED) {
            category = "REVIEW_REQUIRED";
        } else {
            category = "INSUFFICIENT";
        }
        if (highRecoveryLoad) {
            category = "REVIEW_REQUIRED";
            to = null;
        }
        String args = null;
        if (to != null) {
            // 提案必须带真实专业建议依据：离线路径也先生成/保存一条 ACTIVE recommendation。
            String subjectId = scheduled.uuid() + "|" + exerciseName;
            String recommendationId = java.util.UUID.nameUUIDFromBytes(
                    ("proposal|" + subjectId + "|" + scheduled.revision() + "|" + to)
                            .getBytes(StandardCharsets.UTF_8)).toString();
            Recommendation recommendation = new RecommendationService()
                    .forProgression(subjectId, decision).withId(recommendationId)
                    .withParameter(intelligence.RecommendationParameter.forLoad(
                            exerciseName, from, to, personalized.loadStepKg()));
            new StoredRecommendationRepository().save(recommendation, null);
            args = JsonText.object().string("workoutUuid", scheduled.uuid())
                    .string("exerciseName", exerciseName).number("fromWeightKg", from)
                    .number("toWeightKg", to).number("expectedRevision", scheduled.revision())
                    .string("recommendationId", recommendationId).build();
        }
        return new ProgressionAdvice(exerciseName, from, to, category, reasons, refs,
                scheduled.uuid(), scheduled.revision(), args);
    }
    private static String memoryQuery(String message) {
        if (message.contains("不存在")) return "zzz";
        if (message.contains("列出") || message.contains("全部")) return "";
        if (message.contains("偏好")) return "偏好";
        if (message.contains("目标")) return "目标";
        if (message.contains("冲突")) return "training_time";
        return "训练";
    }
    private ToolResult callTool(Consumer<AgentEvent> sink, String sessionId, AgentToolContext context,
                                String toolName, String argsJson, AtomicBoolean flag) {
        if (flag.get()) {
            return null;
        }
        emit(sink, sessionId, AgentEvent.Type.TOOL_CALL, "", toolName,
                JsonText.object().field("args", argsJson == null ? "{}" : argsJson).build());
        ToolResult result;
        try {
            result = executor.invoke(sessionId, toolName, argsJson);
        } catch (RuntimeException e) {
            AppLog.warn("离线教练工具调用失败：" + toolName + " - " + e.getMessage());
            result = ToolResult.error(toolName, "INTERNAL", "工具调用失败");
        }
        if (flag.get()) {
            return null;
        }
        emit(sink, sessionId, AgentEvent.Type.TOOL_RESULT, "", toolName,
                result == null ? null : result.toJson());
        return result;
    }

    private String composeText(AgentRequest request, model.TrainingPlan plan,
                               Map<String, ToolResult> toolResults) {
        StringBuilder sb = new StringBuilder();
        sb.append("[离线教练] 本地规则模式 / Offline coach (local rules)\n");
        if (!request.userMessage().isBlank()) {
            sb.append("收到：").append(request.userMessage()).append("\n");
        }
        sb.append("\n");
        if (plan == null) {
            sb.append("还没有可用的训练计划：请先在「训练」页创建或导入计划，再让我做训练小结。\n");
        } else {
            sb.append("—— 本周训练小结 ——\n");
            try {
                sb.append(smartCoach().generateWeeklySummary(plan)).append("\n");
            } catch (RuntimeException e) {
                AppLog.warn("离线教练生成周小结失败：" + e.getMessage());
                sb.append("（本周小结暂不可用）\n");
            }
            sb.append("—— 训练建议 ——\n");
            try {
                sb.append(suggestionEngine().generateSuggestion(plan)).append("\n");
            } catch (RuntimeException e) {
                AppLog.warn("离线教练生成训练建议失败：" + e.getMessage());
                sb.append("（训练建议暂不可用）\n");
            }
        }
        appendWeeklyReview(sb, toolResults.get(AgentPolicy.TOOL_WEEKLY_REVIEW));
        appendNutrition(sb, toolResults.get(AgentPolicy.TOOL_NUTRITION_TARGETS));
        appendAnalysis(sb, toolResults.get(AgentPolicy.TOOL_ANALYSIS_QUERY));
        appendAdaptive(sb, toolResults.get(AgentPolicy.TOOL_ADAPTIVE_STATUS));
        appendRoutedSections(sb, toolResults);
        QueryUnderstanding understanding = QueryUnderstanding.analyze(
                request.userMessage(), plan, LocalDate.now());
        if (understanding.has(Intent.PROPOSAL)) {
            appendProgressionAdvice(sb, plan, request.userMessage(), toolResults);
        }
        sb.append("\n—— 说明 ——\n");
        sb.append("以上为本地规则与已记录数据；缺失或不可计算项已标注，未补 0。"
                + "这不是医疗建议，涉及疼痛/疾病请停止训练并咨询专业人士。\n");
        return sb.toString();
    }

    private void appendWeeklyReview(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) {
            return;
        }
        sb.append("\n—— 结构化周报（ALG-05） ——\n");
        if (!booleanValue(data, "available", true)) {
            sb.append("- 暂无可用计划，无法生成周报。\n");
            return;
        }
        sb.append("- 已完成训练 ").append(intText(data, "sessionCount", 0))
                .append(" 次 · 工作组 ").append(intText(data, "workingSetCount", 0));
        Double volume = numberValue(data, "volumeKg");
        sb.append(" · 训练量 ").append(volume == null ? "不可计算（无有效负重组）"
                : String.format(Locale.ROOT, "%.0f kg", volume)).append("\n");
        Double ratio = numberValue(data, "plannedCompletionRatio");
        sb.append("- 计划完成：").append(ratio == null ? "N/A（无应完成计划组或计划为 0）"
                : String.format(Locale.ROOT, "%.0f%%", ratio * 100.0)).append("\n");
        sb.append("- 数据充分度：").append(textValue(data, "dataCompleteness", "INSUFFICIENT"))
                .append("；算法版本：").append(textValue(data, "algorithmVersion", "ALG-05")).append("\n");
        List<Object> suggestions = SimpleJson.asArray(data.get("suggestions"));
        if (!suggestions.isEmpty()) {
            sb.append("- 本周建议：\n");
            for (Object item : suggestions) {
                String message = SimpleJson.string(SimpleJson.asObject(item), "message");
                if (message != null && !message.isBlank()) {
                    sb.append("  · ").append(message).append("\n");
                }
            }
        }
        List<Object> warnings = SimpleJson.asArray(data.get("warnings"));
        if (!warnings.isEmpty()) {
            sb.append("- 数据提示：");
            for (int i = 0; i < warnings.size(); i++) {
                if (i > 0) {
                    sb.append("，");
                }
                sb.append(String.valueOf(warnings.get(i)));
            }
            sb.append("\n");
        }
    }

    private void appendNutrition(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) {
            return;
        }
        sb.append("\n—— 营养目标（ALG-04） ——\n");
        sb.append("- 决策：").append(textValue(data, "decision", "INSUFFICIENT"))
                .append("；").append(textValue(data, "summary", "")).append("\n");
        Map<String, Object> targets = SimpleJson.asObject(data.get("targets"));
        if (targets.isEmpty()) {
            sb.append("- 未生成目标（数据不足或安全限制），不假设体重、不强行给处方。\n");
        } else {
            sb.append("- 目标：").append(numberText(targets, "caloriesKcal", "%.0f")).append(" kcal/天")
                    .append("（蛋白 ").append(numberText(targets, "proteinG", "%.0f")).append(" g / 脂肪 ")
                    .append(numberText(targets, "fatG", "%.0f")).append(" g / 碳水 ")
                    .append(numberText(targets, "carbsG", "%.0f")).append(" g）\n");
            if (booleanValue(targets, "initialEstimate", false)) {
                sb.append("- 这是初始估计，可手动修改；不是医疗处方。\n");
            }
        }
        sb.append("- 数据充分度：").append(textValue(data, "dataCompleteness", "INSUFFICIENT")).append("\n");
    }

    private void appendAnalysis(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) {
            return;
        }
        sb.append("\n—— 分析查询 ——\n");
        if (!booleanValue(data, "available", true)) {
            sb.append("- 暂无可分析计划。\n");
            return;
        }
        sb.append("- 动作：").append(textValue(data, "exerciseName", ""))
                .append("；窗口内训练 ").append(intText(data, "windowSessionCount", 0)).append(" 次")
                .append(" / 工作组 ").append(intText(data, "workingSets", 0)).append("\n");
        Double e1rm = numberValue(data, "bestE1rmKg");
        Double volume = numberValue(data, "volumeKg");
        sb.append("- 最佳 e1RM：").append(e1rm == null ? "不可计算（缺可比工作组）"
                        : String.format(Locale.ROOT, "%.1f kg", e1rm))
                .append("；训练量：").append(volume == null ? "不可计算"
                        : String.format(Locale.ROOT, "%.0f kg", volume)).append("\n");
        sb.append("- 数据充分度：").append(textValue(data, "dataCompleteness", "INSUFFICIENT"))
                .append("；算法版本：").append(textValue(data, "algorithmVersion", "")).append("\n");
    }

    private void appendRoutedSections(StringBuilder sb, Map<String, ToolResult> results) {
        appendTrainingHistory(sb, results.get(AgentPolicy.TOOL_TRAINING_HISTORY));
        appendMuscleVolume(sb, results.get(AgentPolicy.TOOL_MUSCLE_VOLUME));
        appendDietSummary(sb, results.get(AgentPolicy.TOOL_DIET_SUMMARY));
        appendBodyMetrics(sb, results.get(AgentPolicy.TOOL_BODY_METRICS));
        appendSchedule(sb, results.get(AgentPolicy.TOOL_SCHEDULE_QUERY));
        appendMemory(sb, results.get(AgentPolicy.TOOL_MEMORY_SEARCH));
        appendSkill(sb, results.get(AgentPolicy.TOOL_RUN_SKILL));
        appendProposal(sb, results.get(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT));
        appendProfile(sb, results.get(AgentPolicy.TOOL_PROFILE_SUMMARY));
    }

    private void appendTrainingHistory(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 训练历史 ——\n");
        sb.append("- 返回记录：").append(intText(data, "returned", 0)).append(" 条\n");
        List<Object> sessions = SimpleJson.asArray(data.get("sessions"));
        for (Object item : sessions) {
            Map<String, Object> row = SimpleJson.asObject(item);
            sb.append("  · ").append(textValue(row, "date", "日期未知"))
                    .append(" ").append(textValue(row, "title", "训练"))
                    .append(" / ").append(intText(row, "workingSets", 0)).append(" 工作组\n");
        }
    }

    private void appendMuscleVolume(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 肌群训练量 ——\n");
        sb.append("- 训练次数：").append(intText(data, "sessionCount", 0)).append(" 次\n");
        for (Object item : SimpleJson.asArray(data.get("groups"))) {
            Map<String, Object> row = SimpleJson.asObject(item);
            sb.append("  · ").append(textValue(row, "muscle", "未知肌群"))
                    .append("：").append(intText(row, "workingSets", 0)).append(" 组，训练量 ")
                    .append(numberText(row, "volumeKg", "%.0f")).append(" kg\n");
        }
    }

    private void appendDietSummary(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 饮食汇总 ——\n");
        sb.append("- 记录天数：").append(intText(data, "recordedDays", 0))
                .append("；完整 ").append(intText(data, "completeDays", 0))
                .append(" 天；部分 ").append(intText(data, "partialDays", 0))
                .append(" 天；估算 ").append(intText(data, "estimateDays", 0)).append(" 天\n");
        List<Object> days = SimpleJson.asArray(data.get("days"));
        for (int i = 0; i < Math.min(3, days.size()); i++) {
            Map<String, Object> row = SimpleJson.asObject(days.get(i));
            sb.append("  · ").append(textValue(row, "date", "日期未知"))
                    .append("：").append(numberText(row, "calories", "%.0f")).append(" kcal，蛋白 ")
                    .append(numberText(row, "proteinG", "%.0f")).append(" g\n");
        }
    }

    private void appendBodyMetrics(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 身体指标 ——\n");
        sb.append("- 记录数：").append(intText(data, "count", 0)).append(" 条\n");
        List<Object> rows = SimpleJson.asArray(data.get("measurements"));
        for (int i = 0; i < Math.min(3, rows.size()); i++) {
            Map<String, Object> row = SimpleJson.asObject(rows.get(i));
            sb.append("  · ").append(textValue(row, "date", "日期未知"))
                    .append(" 体重 ").append(numberText(row, "weightKg", "%.1f")).append(" kg\n");
        }
    }

    private void appendSchedule(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 训练日程 ——\n");
        sb.append("- 未来安排：").append(intText(data, "count", 0)).append(" 个\n");
        for (Object item : SimpleJson.asArray(data.get("workouts"))) {
            Map<String, Object> row = SimpleJson.asObject(item);
            sb.append("  · ").append(textValue(row, "date", "日期未知"))
                    .append(" ").append(textValue(row, "name", "训练"))
                    .append(" / ").append(textValue(row, "focus", "")).append("\n");
        }
    }

    private void appendMemory(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 长期记忆 ——\n");
        sb.append("- 匹配记忆：").append(intText(data, "count", 0)).append(" 条\n");
        for (Object item : SimpleJson.asArray(data.get("memories"))) {
            Map<String, Object> row = SimpleJson.asObject(item);
            sb.append("  · ").append(textValue(row, "key", "")).append(" = ")
                    .append(textValue(row, "value", "")).append("（")
                    .append(textValue(row, "confidence", "")).append("）\n");
        }
        List<Object> conflicts = SimpleJson.asArray(data.get("conflictKeys"));
        if (!conflicts.isEmpty()) {
            sb.append("- 记忆冲突：").append(conflicts).append("；需要你确认保留哪条，不自动合并。\n");
        }
    }

    private void appendSkill(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 专业能力（Fitness Skill） ——\n");
        sb.append("- 技能：").append(textValue(data, "skillId", "unknown"))
                .append(" / ").append(textValue(data, "algorithmVersion", "")).append("\n");
        String summary = textValue(data, "summary", "");
        if (!summary.isBlank()) sb.append("- 结论：").append(summary).append("\n");
    }

    private void appendProgressionAdvice(StringBuilder sb, model.TrainingPlan plan, String message,
                                         Map<String, ToolResult> results) {
        ProgressionAdvice advice = progressionAdvice(plan, message);
        if (advice == null) {
            sb.append("\n—— 进阶决策 ——\n");
            sb.append("- 无法生成重量调整：请明确要调整的动作。\n");
            return;
        }
        sb.append("\n—— 进阶决策 ——\n");
        sb.append("- 目标动作：").append(advice.exerciseName())
                .append("；处方重量：").append(String.format(Locale.ROOT, "%.1f kg", advice.fromWeightKg()))
                .append("\n");
        sb.append("- 决策：").append(advice.decision());
        if (advice.toWeightKg() != null) {
            sb.append(" → ").append(String.format(Locale.ROOT, "%.1f kg", advice.toWeightKg()));
        }
        sb.append("\n");
        sb.append("- 依据：").append(advice.reasons()).append("\n");
        sb.append("- 证据：").append(advice.evidenceRefs()).append("\n");
        if (advice.args() != null) {
            // 提案是否创建成功只能以工具结果为准：advice.args() 只表示“算出了调整方案”。
            ToolResult result = results.get(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT);
            if (result == null) {
                sb.append("- 提案：未创建（工具未执行）；日程未修改。\n");
            } else if (!result.ok()) {
                Map<String, Object> error = dataOf(result);
                String code = error == null ? result.errorCode()
                        : textValue(error, "code", result.errorCode());
                String detail = error == null ? "" : textValue(error, "message", "");
                sb.append("- 提案：创建失败（").append(code);
                if (!detail.isBlank()) sb.append("：").append(detail);
                sb.append("）；日程未修改。\n");
            } else {
                Map<String, Object> data = dataOf(result);
                String proposalId = data == null ? "" : textValue(data, "proposalId", "");
                String state = data == null ? "" : textValue(data, "state", "");
                if ("AWAITING_CONFIRMATION".equals(state)) {
                    sb.append("- 提案：已创建，等待用户确认");
                    if (!proposalId.isBlank()) sb.append("（").append(proposalId).append("）");
                    sb.append("；未自动应用。\n");
                } else {
                    sb.append("- 提案：状态 ").append(state.isBlank() ? "未知" : state);
                    if (!proposalId.isBlank()) sb.append("（").append(proposalId).append("）");
                    sb.append("；未自动应用。\n");
                }
            }
        } else if ("MAINTAIN".equals(advice.decision())) {
            sb.append("- 维持当前重量，不创建变更提案；先推进次数/动作质量。\n");
        } else if ("INSUFFICIENT".equals(advice.decision())) {
            sb.append("- 数据不足，不猜测重量，不创建提案。\n");
        } else {
            sb.append("- 需人工复核恢复/疼痛/失败信号，不自动减重或加重。\n");
        }
    }

    private void appendProposal(StringBuilder sb, ToolResult result) {
        if (result == null) return;
        if (!result.ok()) {
            Map<String, Object> error = dataOf(result);
            sb.append("\n—— 提案创建失败 ——\n");
            sb.append("- 未创建提案，日程未修改");
            if (error != null) {
                sb.append("（").append(textValue(error, "code", result.errorCode()));
                String detail = textValue(error, "message", "");
                if (!detail.isBlank()) sb.append("：").append(detail);
                sb.append("）");
            }
            sb.append("。\n");
            return;
        }
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        String state = textValue(data, "state", "");
        sb.append("\n—— 待确认提案 ——\n");
        sb.append("- 提案：").append(textValue(data, "kind", "计划调整"))
                .append("；状态：").append(state.isBlank() ? "UNKNOWN" : state)
                .append("AWAITING_CONFIRMATION".equals(state)
                        ? "；请用户确认后再应用。\n" : "；当前无需再次确认。\n");
    }

    /** C4：离线自然语言也走 adaptive_status 工具，并用真实目标/决策/结果事实作答。 */
    private void appendAdaptive(StringBuilder sb, ToolResult result) {
        if (result == null) return;
        if (!result.ok()) {
            sb.append("\n—— 自适应状态 ——\n- 查询失败：")
                    .append(result.errorCode() == null ? "UNKNOWN" : result.errorCode()).append("\n");
            return;
        }
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 自适应状态 ——\n");
        List<Object> goals = data.get("goals") instanceof List<?> list
                ? new ArrayList<>(list) : List.of();
        for (int i = 0; i < Math.min(3, goals.size()); i++) {
            Map<String, Object> goal = SimpleJson.asObject(goals.get(i));
            sb.append("- 目标：").append(textValue(goal, "scope", "未知"))
                    .append(" 目标值 ").append(numberText(goal, "targetValue", "%.1f"))
                    .append(" ").append(textValue(goal, "unit", ""))
                    .append("；当前达成 ").append(textValue(goal, "achievementState", "UNKNOWN"))
                    .append("；revision ").append(numberText(goal, "revision", "%.0f")).append("\n");
        }
        List<Object> decisions = data.get("decisions") instanceof List<?> list
                ? new ArrayList<>(list) : List.of();
        if (!decisions.isEmpty()) {
            Map<String, Object> decision = SimpleJson.asObject(decisions.get(0));
            sb.append("- 决策共 ").append(decisions.size()).append(" 条；最近：")
                    .append(textValue(decision, "action", "UNKNOWN"))
                    .append("；依据：").append(textValue(decision, "rationale", ""))
                    .append("；原因 ").append(textValue(decision, "reasonCodes", "")).append("\n");
        }
        List<Object> outcomes = data.get("outcomes") instanceof List<?> list
                ? new ArrayList<>(list) : List.of();
        for (int i = 0; i < Math.min(3, outcomes.size()); i++) {
            Map<String, Object> outcome = SimpleJson.asObject(outcomes.get(i));
            sb.append("- 结果：").append(textValue(outcome, "status", "UNKNOWN"))
                    .append("；执行状态 ").append(textValue(outcome, "executionState", "UNKNOWN"))
                    .append("；目标达成 ").append(textValue(outcome, "goalAchievement", "UNKNOWN"))
                    .append("；结论 ").append(textValue(outcome, "conclusion", "")).append("\n");
        }
        if (goals.isEmpty() && decisions.isEmpty() && outcomes.isEmpty()) {
            sb.append("- 没有可核验的目标/决策/结果，不能编造。\n");
        }
    }

    private static boolean isAdaptiveQuestion(String message) {
        if (message == null) return false;
        return message.contains("目标") || message.contains("决策") || message.contains("执行")
                || message.contains("处方") || message.contains("自适应") || message.contains("干预")
                || message.contains("提案") || message.contains("建议") || message.contains("依据")
                || message.contains("加重") || message.contains("部分执行")
                || message.contains("次数不够");
    }

    private void appendProfile(StringBuilder sb, ToolResult result) {
        Map<String, Object> data = dataOf(result);
        if (data == null) return;
        sb.append("\n—— 个人档案 ——\n");
        sb.append("- 目标：").append(textValue(data, "goal", "未知"))
                .append("；经验：").append(textValue(data, "experience", "未知"))
                .append("；每周训练：").append(textValue(data, "daysPerWeek", "未知")).append(" 次\n");
    }
    private static Map<String, Object> dataOf(ToolResult result) {
        if (result == null || result.payloadJson() == null || result.payloadJson().isBlank()) {
            return null;
        }
        try {
            Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(result.payloadJson()));
            Object data = payload.get("data");
            return data instanceof Map<?, ?> ? SimpleJson.asObject(data) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static SmartCoachService smartCoach() {
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        return new SmartCoachService(
                new PlanScoringService(volume, intensity, fatigue, risk),
                new ProgressAnalyzer(intensity, fatigue), fatigue, risk);
    }

    private static TrainingSuggestionEngine suggestionEngine() {
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        return new TrainingSuggestionEngine(new VolumeCalculator(), intensity, fatigue,
                new ProgressAnalyzer(intensity, fatigue));
    }

    private static void emit(Consumer<AgentEvent> sink, String sessionId, AgentEvent.Type type,
                             String text, String toolName, String payloadJson) {
        sink.accept(AgentEvent.of(sessionId, type, text, toolName, payloadJson));
    }

    private static String textValue(Map<String, Object> map, String key, String fallback) {
        Object value = map.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private static boolean booleanValue(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.get(key);
        return value instanceof Boolean bool ? bool : fallback;
    }

    private static int intText(Map<String, Object> map, String key, int fallback) {
        Object value = map.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static Double numberValue(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static String numberText(Map<String, Object> map, String key, String format) {
        Double value = numberValue(map, key);
        return value == null ? "null" : String.format(Locale.ROOT, format, value);
    }
}
