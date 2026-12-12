package application.workout;

import application.planning.PlanSnapshotCodec;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.PlannedWorkoutStore;
import util.SimpleJson;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 专注训练纯模型（M1-05 / TR-02a）。
 *
 * <p>本类不依赖 JavaFX、不读写文件、不访问数据库，所有副作用都由调用方注入
 * （当前时间、休息结束时刻、草稿读写由 UI 层 {@code ui.workout.DraftStore} 负责）。
 * 这样可以像 {@code LiveWorkoutLog} 一样直接写 JUnit 回归测试。
 *
 * <h2>组状态机</h2>
 * <pre>
 * PLANNED ──edit──▶ DRAFT ──complete──▶ COMPLETED
 *    │                  │                  │
 *    ├──skip────────────┴────skip──────────┴──▶ SKIPPED
 *    └────────────────undo──────────────────┘
 * </pre>
 * 约定：{@code completeSet} 从任意状态进入 COMPLETED；{@code editSet} 对 COMPLETED
 * 保持 COMPLETED（并覆盖实际值），对其余状态进入 DRAFT；{@code skipSet} 进入 SKIPPED
 * 并清空实际值；{@code undoSet} 让该组退回 PLANNED 并清空实际值。
 *
 * <h2>稳定身份与撤销语义（FIX-01 / E2E-03）</h2>
 * 每一组在本次训练内拥有稳定 {@code long id}，撤销严格按 setId 定位。
 * 交替动作 A1 → B1 → A2 时撤销 B1 只影响 B1，A1/A2 的状态、实际值与顺序都不变。
 *
 * <h2>未知值诚实性（M1-07）</h2>
 * 组级 RPE/RIR 未填写时为 null，保存到 {@link TrainingSet} 时保持 null；会话级 RPE 由
 * 调用方经 {@code service.RpeRules} 解析，未填写传 0（既有哨兵），绝不回落到 8。
 * 计划目标未知同样保持 null，不会写 0 冒充。
 *
 * <h2>休息计时（TR-02 规则 3）</h2>
 * 只保存墙钟结束时刻 {@code restEndsAtEpochMs}，剩余秒由调用方传入的 {@code nowMillis}
 * 计算。切后台、睡眠、重启恢复后不会像「每秒减一」那样累积误差。
 *
 * <h2>草稿</h2>
 * {@link #toDraftPayload()} / {@link #fromDraftPayload(TrainingPlan, String)} 使用带版本号的
 * JSON；动作名等自由文本按 {@code WorkoutDraftStore} 的既有做法用 Base64 编码。
 * 坏数据（非法 JSON、缺字段、越界数值、未知状态）一律安全降级：跳过坏行，
 * 或整体退回「按计划重新开始」，不向 UI 抛异常。
 */
public final class WorkoutSessionModel {

    /** 草稿格式版本；不兼容改动必须递增并在读取端降级。 */
    public static final int DRAFT_VERSION = 1;

    /** 组状态：PLANNED → DRAFT → COMPLETED / SKIPPED。 */
    public enum SetState {
        /** 计划中的待完成组。 */
        PLANNED,
        /** 已录入部分实际值但还没点完成。 */
        DRAFT,
        /** 已完成并计入统计。 */
        COMPLETED,
        /** 用户主动跳过，不计入完成数与训练量。 */
        SKIPPED
    }

    /**
     * 动作队列中的一项。
     *
     * @param index        在队列中的下标（0 起，界面显示时 +1）
     * @param exerciseName 动作名称
     * @param plannedSets  该动作本次的组数（含已完成、跳过、待完成）
     * @param completedSets 已完成组数
     * @param skippedSets  已跳过组数
     * @param current      是否为当前动作
     */
    public record Action(int index, String exerciseName, int plannedSets, int completedSets,
                         int skippedSets, boolean current) {
    }

    /**
     * 训练进度。
     *
     * @param completedSets 已完成组数
     * @param plannedSets   本次总组数（含已完成、跳过、待完成）
     * @param skippedSets   已跳过组数
     * @param percent       完成百分比（0–100）
     */
    public record Progress(int completedSets, int plannedSets, int skippedSets, int percent) {
    }

    /**
     * 某动作最近一次的历史成绩。
     *
     * @param date 那次训练的日期
     * @param sets 当时该动作的组列表（副本）
     */
    public record LastPerformance(LocalDate date, List<TrainingSet> sets) {
        public LastPerformance {
            date = date == null ? LocalDate.now() : date;
            sets = sets == null ? List.of() : List.copyOf(sets);
        }
    }

    private final TrainingPlan plan;
    private final LocalDate date;
    /** 本次会话的稳定 clientId（幂等保存用；恢复草稿时保持同一 id）。 */
    private String clientId;
    private String title = "";
    /** 本次训练绑定的日程稳定 UUID；自由训练为空。 */
    private String sourceWorkoutUuid;
    /** 本次训练绑定的应用后处方 revision；0 表示未绑定。 */
    private int sourcePrescriptionRevision;
    /** 来源日程的计划日期；与实际训练日期分开，自由训练为 null。 */
    private LocalDate sourcePlannedDate;
    /** 会话 RPE 的用户输入原文（未填写为空串），随草稿保存。 */
    private String sessionRpeText = "";
    /** 会话开始时刻（epoch ms），用于保存 localStartedAt。 */
    private long startedAtEpochMs;
    /** 休息结束时刻（墙钟 epoch ms）；null 表示没有进行中的休息。 */
    private Long restEndsAtEpochMs;
    /** 本次休息总秒数（0 表示未休息）。 */
    private int restDurationSeconds;
    /** 最近一次选择的休息秒数，保存时写入 record/set 的 restSeconds。 */
    private int lastRestSeconds;
    private int currentExerciseIndex = -1;
    private final List<Exercise> exercises = new ArrayList<>();
    private final List<SetEntry> entries = new ArrayList<>();
    private final Map<String, LastPerformance> lastPerformances = new LinkedHashMap<>();
    /** 已完成组的完成顺序（只记 COMPLETED 的 id，用于 E2E-03「发生顺序一致」与全局撤销）。 */
    private final List<Long> completedOrder = new ArrayList<>();
    private long nextId = 1L;

    private WorkoutSessionModel(TrainingPlan plan, LocalDate date) {
        this.plan = plan;
        this.date = date;
        this.clientId = UUID.randomUUID().toString();
    }

    // ------------------------------------------------------------------
    // 构建
    // ------------------------------------------------------------------

    /**
     * 按计划（和当日日程）创建一次专注训练。
     *
     * <p>动作队列顺序：当日日程动作优先，随后追加计划里其余动作；当天没有日程时直接按
     * 计划动作顺序。每组目标重量/次数优先取当日日程的建议，其次取计划定义里的组数据；
     * 两者都没有时目标保持 null（未知不写 0），并先给该动作一个空的待完成组方便直接录入。
     *
     * @param plan          训练计划，不能为空
     * @param plannedToday  当日日程，可为 null（自由训练/无日程）
     * @param date          训练日期，null 时取今天
     * @return 新的专注训练模型
     */
    public static WorkoutSessionModel fromPlan(TrainingPlan plan,
                                               PlannedWorkoutStore.PlannedWorkout plannedToday,
                                               LocalDate date) {
        return fromPlan(plan, plannedToday, date, null, 0);
    }

    /**
     * 生产入口：从已选中日程开始训练时冻结来源 UUID/revision；自由训练传空/null/0。
     */
    public static WorkoutSessionModel fromPlan(TrainingPlan plan,
                                               PlannedWorkoutStore.PlannedWorkout plannedToday,
                                               LocalDate date, String sourceWorkoutUuid,
                                               int sourcePrescriptionRevision) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        LocalDate trainingDate = date == null ? LocalDate.now() : date;
        WorkoutSessionModel model = new WorkoutSessionModel(plan, trainingDate);
        model.sourceWorkoutUuid = normalizeSource(sourceWorkoutUuid);
        model.sourcePrescriptionRevision = Math.max(0, sourcePrescriptionRevision);
        if (model.sourceWorkoutUuid != null && plannedToday != null) {
            model.sourcePlannedDate = plannedToday.date();
        }
        model.startedAtEpochMs = System.currentTimeMillis();
        model.title = resolveTitle(plan, plannedToday);
        model.buildQueue(plan, plannedToday);
        model.loadLastPerformances();
        model.currentExerciseIndex = model.exercises.isEmpty() ? -1 : 0;
        return model;
    }

    /**
     * 生产入口（Beta）：完整来源上下文。
     *
     * <p>日程训练直接使用上下文里用户选中的那个 {@link PlannedWorkoutStore.ScheduledWorkout}
     * 的 UUID/revision/计划日期/处方 JSON；自由训练不读取任何当日日程，来源保持为空。
     * 实际训练日期取 {@link WorkoutLaunchContext#trainingDate()}，与计划日期分开保存。</p>
     */
    public static WorkoutSessionModel fromContext(TrainingPlan plan, WorkoutLaunchContext context) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        if (context == null) {
            throw new IllegalArgumentException("训练启动上下文不能为 null");
        }
        if (!plan.getName().equals(context.planName())) {
            throw new IllegalArgumentException("训练上下文属于其他计划：" + context.planName());
        }
        if (!context.fromSchedule()) {
            return fromPlan(plan, null, context.trainingDate(), null, 0);
        }
        return fromScheduled(plan, context.scheduledWorkout(), context.trainingDate());
    }

    /** 从实际选中的日程对象开始训练：UUID/revision/计划日期/处方全部来自同一个对象。 */
    public static WorkoutSessionModel fromScheduled(TrainingPlan plan,
                                                    PlannedWorkoutStore.ScheduledWorkout workout,
                                                    LocalDate trainingDate) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        if (workout == null) {
            throw new IllegalArgumentException("日程不能为空");
        }
        if (!plan.getName().equals(workout.planName())) {
            throw new IllegalArgumentException("日程不属于当前计划：" + workout.planName());
        }
        LocalDate actualDate = trainingDate == null ? LocalDate.now() : trainingDate;
        WorkoutSessionModel model = new WorkoutSessionModel(plan, actualDate);
        model.sourceWorkoutUuid = normalizeSource(workout.uuid());
        model.sourcePrescriptionRevision = Math.max(0, workout.revision());
        model.sourcePlannedDate = workout.date();
        model.startedAtEpochMs = System.currentTimeMillis();
        model.title = workout.name() == null || workout.name().isBlank()
                ? plan.getName() : workout.name().trim();
        model.buildScheduledQueue(plan, workout);
        model.loadLastPerformances();
        model.currentExerciseIndex = model.exercises.isEmpty() ? -1 : 0;
        return model;
    }

    /**
     * 从草稿 JSON 恢复训练；坏数据/缺字段安全降级，不抛异常。
     *
     * <p>降级策略：JSON 无法解析、版本不认识、必要字段不可用时，退回
     * {@link #fromPlan(TrainingPlan, PlannedWorkoutStore.PlannedWorkout, LocalDate)}
     * 的「按计划重新开始」模型；单个组损坏时只跳过该组，其余已确认组照常恢复。
     *
     * @param plan    训练计划，不能为空
     * @param payload 草稿 JSON，可为 null/空
     * @return 恢复后的模型（永不返回 null）
     */
    public static WorkoutSessionModel fromDraftPayload(TrainingPlan plan, String payload) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        if (payload == null || payload.isBlank()) {
            return fromPlan(plan, null, LocalDate.now());
        }
        try {
            return restore(plan, payload);
        } catch (RuntimeException broken) {
            return fromPlan(plan, null, LocalDate.now());
        }
    }

    private static WorkoutSessionModel restore(TrainingPlan plan, String payload) {
        Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(payload));
        if (readInt(root.get("version"), -1) != DRAFT_VERSION) {
            return fromPlan(plan, null, LocalDate.now());
        }
        LocalDate trainingDate = readDate(root.get("date"), LocalDate.now());
        WorkoutSessionModel model = new WorkoutSessionModel(plan, trainingDate);
        String restoredClientId = decodeText(root.get("clientId"));
        if (!restoredClientId.isBlank()) {
            model.clientId = restoredClientId;
        }
        model.title = decodeText(root.get("title"));
        model.sourceWorkoutUuid = normalizeSource(decodeText(root.get("sourceWorkoutUuid")));
        model.sourcePrescriptionRevision = Math.max(0,
                readInt(root.get("sourcePrescriptionRevision"), 0));
        String plannedDateText = decodeText(root.get("sourcePlannedDate"));
        if (!plannedDateText.isBlank()) {
            try {
                model.sourcePlannedDate = LocalDate.parse(plannedDateText.trim());
            } catch (RuntimeException invalidDate) {
                model.sourcePlannedDate = null;
            }
        }
        model.sessionRpeText = decodeText(root.get("sessionRpeText"));
        model.startedAtEpochMs = readLong(root.get("startedAtEpochMs"), System.currentTimeMillis());
        model.restEndsAtEpochMs = readNullableLong(root.get("restEndsAtEpochMs"));
        model.restDurationSeconds = Math.max(0, readInt(root.get("restDurationSeconds"), 0));
        model.lastRestSeconds = Math.max(0, readInt(root.get("lastRestSeconds"), 0));
        model.loadLastPerformances();

        Map<String, Exercise> byName = new LinkedHashMap<>();
        for (Object item : SimpleJson.asArray(root.get("exercises"))) {
            Map<String, Object> map = SimpleJson.asObject(item);
            String name = decodeText(map.get("name")).trim();
            if (name.isBlank() || findExercise(byName, name) != null) {
                continue;
            }
            Exercise exercise = findPlanExercise(plan, name);
            if (exercise == null) {
                exercise = new Exercise(name, readMuscleGroup(map.get("muscleGroup")),
                        readExerciseType(map.get("exerciseType")));
            }
            byName.put(name.toLowerCase(Locale.ROOT), exercise);
            model.exercises.add(exercise);
        }

        Set<Long> seenIds = new HashSet<>();
        long maxId = 0L;
        for (Object item : SimpleJson.asArray(root.get("sets"))) {
            Map<String, Object> map = SimpleJson.asObject(item);
            long id = readLong(map.get("id"), -1L);
            if (id <= 0L || !seenIds.add(id)) {
                continue;
            }
            String exerciseName = decodeText(map.get("exercise")).trim();
            Exercise exercise = findExercise(byName, exerciseName);
            if (exercise == null) {
                if (exerciseName.isBlank()) {
                    continue;
                }
                exercise = findPlanExercise(plan, exerciseName);
                if (exercise == null) {
                    exercise = new Exercise(exerciseName, MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT);
                }
                byName.put(exerciseName.toLowerCase(Locale.ROOT), exercise);
                model.exercises.add(exercise);
            }
            SetState state = parseState(map.get("state"));
            if (state == null) {
                continue;
            }
            SetEntry entry = new SetEntry(id, exercise, 0);
            entry.targetWeightKg = sanitizeTargetWeight(readNullableDouble(map.get("targetWeightKg")));
            entry.targetReps = sanitizeTargetReps(readNullableInt(map.get("targetReps")));
            entry.weightKg = readNullableDouble(map.get("weightKg"));
            entry.reps = readNullableInt(map.get("reps"));
            entry.rir = sanitizeRir(readNullableDouble(map.get("rir")));
            entry.rpe = sanitizeRpe(readNullableDouble(map.get("rpe")));
            entry.warmup = readBoolean(map.get("warmup"));
            entry.failed = state == SetState.COMPLETED && readBoolean(map.get("failed"));
            entry.completedAtEpochMs = readNullableLong(map.get("completedAtEpochMs"));
            String restoredSetClientId = decodeText(map.get("clientId"));
            entry.clientId = restoredSetClientId.isBlank() ? null : restoredSetClientId;
            if (state == SetState.COMPLETED
                    && (entry.weightKg == null || entry.reps == null
                    || entry.reps <= 0 || entry.weightKg < 0)) {
                // 已完成组缺实际值属于坏数据：退回待完成，不伪造 0
                state = SetState.PLANNED;
                entry.weightKg = null;
                entry.reps = null;
                entry.rir = null;
                entry.rpe = null;
                entry.failed = false;
                entry.completedAtEpochMs = null;
                entry.clientId = null;
            }
            entry.state = state;
            model.entries.add(entry);
            maxId = Math.max(maxId, id);
        }
        model.nextId = maxId + 1L;
        model.renumberAll();
        model.restoreCompletedOrder(root.get("completedOrder"));
        if (model.exercises.isEmpty()) {
            model.currentExerciseIndex = -1;
        } else {
            int index = readInt(root.get("currentExerciseIndex"), 0);
            model.currentExerciseIndex = Math.max(0, Math.min(index, model.exercises.size() - 1));
        }
        return model;
    }

    private void buildQueue(TrainingPlan plan, PlannedWorkoutStore.PlannedWorkout plannedToday) {
        Map<String, Exercise> queue = new LinkedHashMap<>();
        List<PlannedWorkoutStore.PlannedExercise> plannedExercises =
                plannedToday == null || plannedToday.exercises() == null
                        ? List.of() : plannedToday.exercises();
        for (PlannedWorkoutStore.PlannedExercise planned : plannedExercises) {
            if (planned == null || planned.name() == null || planned.name().isBlank()) {
                continue;
            }
            String name = planned.name().trim();
            queue.putIfAbsent(name.toLowerCase(Locale.ROOT), resolveExercise(plan, name));
        }
        for (Exercise exercise : plan.getExercises()) {
            if (exercise != null && exercise.getName() != null && !exercise.getName().isBlank()) {
                queue.putIfAbsent(exercise.getName().toLowerCase(Locale.ROOT), exercise);
            }
        }
        if (queue.isEmpty()) {
            for (String name : plan.getAllPlannedSets().keySet()) {
                if (name != null && !name.isBlank()) {
                    queue.putIfAbsent(name.toLowerCase(Locale.ROOT), resolveExercise(plan, name.trim()));
                }
            }
        }
        for (Exercise exercise : queue.values()) {
            exercises.add(exercise);
            for (PlannedSpec spec : plannedSpecs(plan, plannedToday, exercise.getName())) {
                SetEntry entry = new SetEntry(nextId++, exercise, 0);
                entry.targetWeightKg = spec.weightKg();
                entry.targetReps = spec.reps();
                entry.warmup = spec.warmup();
                entries.add(entry);
            }
            renumberOrdinals(exercise);
        }
    }

    private record PlannedSpec(Integer reps, Double weightKg, boolean warmup) {
    }

    /**
     * 按选中日程的完整处方构建动作队列。
     *
     * <p>优先使用 {@code prescription_json}（逐组重量/次数/热身）；没有快照的旧日程才退回
     * 旧表镜像（单组样本复制 N 组）。计划里额外的动作仍追加在队列末尾，保持既有可操作范围。</p>
     */
    private void buildScheduledQueue(TrainingPlan plan, PlannedWorkoutStore.ScheduledWorkout workout) {
        java.util.Set<String> added = new HashSet<>();
        PlanSnapshotCodec.WorkoutPrescription prescription = decodePrescriptionQuietly(workout);
        if (prescription != null) {
            for (PlanSnapshotCodec.ExercisePrescription planned : prescription.exercises()) {
                if (planned == null || planned.name() == null || planned.name().isBlank()) {
                    continue;
                }
                Exercise exercise = resolveExercise(plan, planned.name());
                exercises.add(exercise);
                added.add(exercise.getName().toLowerCase(Locale.ROOT));
                if (planned.plannedSets().isEmpty()) {
                    entries.add(new SetEntry(nextId++, exercise, 0));
                } else {
                    for (PlanSnapshotCodec.SetPrescription set : planned.plannedSets()) {
                        SetEntry entry = new SetEntry(nextId++, exercise, 0);
                        entry.targetWeightKg = sanitizeTargetWeight(set == null ? null : set.weightKg());
                        entry.targetReps = sanitizeTargetReps(set == null ? null : set.reps());
                        entry.warmup = set != null && Boolean.TRUE.equals(set.warmup());
                        entries.add(entry);
                    }
                }
                renumberOrdinals(exercise);
            }
        } else {
            for (PlannedWorkoutStore.PlannedExercise planned : workout.exercises()) {
                if (planned == null || planned.name() == null || planned.name().isBlank()) {
                    continue;
                }
                Exercise exercise = resolveExercise(plan, planned.name());
                exercises.add(exercise);
                added.add(exercise.getName().toLowerCase(Locale.ROOT));
                int count = Math.max(1, planned.sets());
                for (int i = 0; i < count; i++) {
                    SetEntry entry = new SetEntry(nextId++, exercise, 0);
                    entry.targetWeightKg = planned.weight() > 0 ? planned.weight() : null;
                    entry.targetReps = planned.reps() > 0 ? planned.reps() : null;
                    entries.add(entry);
                }
                renumberOrdinals(exercise);
            }
        }
        for (Exercise exercise : plan.getExercises()) {
            if (exercise == null || exercise.getName() == null || exercise.getName().isBlank()
                    || added.contains(exercise.getName().toLowerCase(Locale.ROOT))) {
                continue;
            }
            added.add(exercise.getName().toLowerCase(Locale.ROOT));
            exercises.add(exercise);
            for (PlannedSpec spec : plannedSpecs(plan, null, exercise.getName())) {
                SetEntry entry = new SetEntry(nextId++, exercise, 0);
                entry.targetWeightKg = spec.weightKg();
                entry.targetReps = spec.reps();
                entry.warmup = spec.warmup();
                entries.add(entry);
            }
            renumberOrdinals(exercise);
        }
        if (exercises.isEmpty()) {
            buildQueue(plan, null);
        }
    }

    private static PlanSnapshotCodec.WorkoutPrescription decodePrescriptionQuietly(
            PlannedWorkoutStore.ScheduledWorkout workout) {
        if (workout == null || workout.prescriptionJson() == null
                || workout.prescriptionJson().isBlank()) {
            return null;
        }
        try {
            return PlanSnapshotCodec.decodeWorkout(workout.prescriptionJson());
        } catch (RuntimeException broken) {
            return null;
        }
    }

    private List<PlannedSpec> plannedSpecs(TrainingPlan plan,
                                           PlannedWorkoutStore.PlannedWorkout plannedToday,
                                           String exerciseName) {
        PlannedWorkoutStore.PlannedExercise planned = findPlanned(plannedToday, exerciseName);
        List<TrainingSet> planSets = plan.getPlannedSets(exerciseName);
        int count;
        if (planned != null && planned.sets() > 0) {
            count = planned.sets();
        } else if (!planSets.isEmpty()) {
            count = planSets.size();
        } else {
            count = 1;
        }
        List<PlannedSpec> specs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            TrainingSet planSet = i < planSets.size() ? planSets.get(i) : null;
            Integer reps = null;
            Double weight = null;
            if (planned != null && planned.reps() > 0) {
                reps = planned.reps();
            } else if (planSet != null) {
                reps = planSet.getReps();
            }
            if (planned != null && planned.weight() > 0) {
                weight = planned.weight();
            } else if (planSet != null && planSet.getWeight() > 0) {
                weight = planSet.getWeight();
            }
            specs.add(new PlannedSpec(reps, weight, planSet != null && planSet.isWarmup()));
        }
        return specs;
    }

    private static PlannedWorkoutStore.PlannedExercise findPlanned(
            PlannedWorkoutStore.PlannedWorkout plannedToday, String exerciseName) {
        if (plannedToday == null || plannedToday.exercises() == null || exerciseName == null) {
            return null;
        }
        for (PlannedWorkoutStore.PlannedExercise planned : plannedToday.exercises()) {
            if (planned != null && planned.name() != null
                    && planned.name().equalsIgnoreCase(exerciseName)) {
                return planned;
            }
        }
        return null;
    }

    private static String resolveTitle(TrainingPlan plan, PlannedWorkoutStore.PlannedWorkout plannedToday) {
        if (plannedToday != null && plannedToday.name() != null && !plannedToday.name().isBlank()) {
            return plannedToday.name().trim();
        }
        return plan.getName() == null ? "" : plan.getName();
    }

    private static Exercise resolveExercise(TrainingPlan plan, String name) {
        Exercise existing = findPlanExercise(plan, name);
        return existing != null ? existing
                : new Exercise(name, MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT);
    }

    private static Exercise findPlanExercise(TrainingPlan plan, String name) {
        if (plan == null || name == null) {
            return null;
        }
        for (Exercise exercise : plan.getExercises()) {
            if (exercise != null && exercise.getName().equalsIgnoreCase(name.trim())) {
                return exercise;
            }
        }
        return null;
    }

    private void loadLastPerformances() {
        lastPerformances.clear();
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.getDate() == null) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || record.getExercise() == null
                        || record.getExercise().getName() == null) {
                    continue;
                }
                String key = record.getExercise().getName().toLowerCase(Locale.ROOT);
                LastPerformance existing = lastPerformances.get(key);
                if (existing == null || !existing.date().isAfter(session.getDate())) {
                    lastPerformances.put(key, new LastPerformance(session.getDate(), record.getSets()));
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    /**
     * 完成一组：写入实际重量/次数/RIR/RPE 并标记 COMPLETED。
     *
     * @param id       组 id
     * @param weightKg 实际重量（kg，>= 0）
     * @param reps     实际次数（> 0）
     * @param rir      实际 RIR，未知传 null
     * @param rpe      实际 RPE，未知传 null
     */
    public void completeSet(long id, double weightKg, int reps, Double rir, Double rpe) {
        completeSet(id, weightKg, reps, rir, rpe, System.currentTimeMillis());
    }

    /**
     * 完成一组（可注入完成时刻，便于测试/审计）。
     *
     * @param nowMillis 完成时刻（墙钟 epoch ms）
     */
    public void completeSet(long id, double weightKg, int reps, Double rir, Double rpe, long nowMillis) {
        SetEntry entry = requireEntry(id);
        validateActual(weightKg, reps, rir, rpe);
        entry.weightKg = weightKg;
        entry.reps = reps;
        entry.rir = rir;
        entry.rpe = rpe;
        entry.state = SetState.COMPLETED;
        entry.completedAtEpochMs = nowMillis;
        if (entry.clientId == null || entry.clientId.isBlank()) {
            entry.clientId = UUID.randomUUID().toString();
        }
        forgetCompletion(id);
        completedOrder.add(id);
    }

    /**
     * 编辑一组的实际值：已完成的组保持 COMPLETED，其余状态进入 DRAFT（草稿态）。
     *
     * <p>编辑不会改变组 id、动作归属或组序号，只覆盖该组的实际表现。
     */
    public void editSet(long id, double weightKg, int reps, Double rir, Double rpe) {
        SetEntry entry = requireEntry(id);
        validateActual(weightKg, reps, rir, rpe);
        entry.weightKg = weightKg;
        entry.reps = reps;
        entry.rir = rir;
        entry.rpe = rpe;
        if (entry.state != SetState.COMPLETED) {
            entry.state = SetState.DRAFT;
            entry.completedAtEpochMs = null;
            entry.clientId = null;
            forgetCompletion(id);
        }
    }

    /**
     * 跳过一组：标记 SKIPPED 并清空实际值；计划组数不变（仍显示在队列里）。
     */
    public void skipSet(long id) {
        SetEntry entry = requireEntry(id);
        forgetCompletion(id);
        entry.state = SetState.SKIPPED;
        entry.weightKg = null;
        entry.reps = null;
        entry.rir = null;
        entry.rpe = null;
        entry.failed = false;
        entry.completedAtEpochMs = null;
        entry.clientId = null;
    }

    /**
     * 撤销一组：只把该组退回 PLANNED 并清空实际值，绝不影响其他组。
     *
     * <p>FIX-01 / E2E-03：A1 → B1 → A2 时撤销 B1，A1/A2 仍保持已完成。
     */
    public void undoSet(long id) {
        SetEntry entry = requireEntry(id);
        forgetCompletion(id);
        entry.state = SetState.PLANNED;
        entry.weightKg = null;
        entry.reps = null;
        entry.rir = null;
        entry.rpe = null;
        entry.failed = false;
        entry.completedAtEpochMs = null;
        entry.clientId = null;
    }

    /**
     * 给动作添加一组待完成组，追加在该动作现有组之后。
     *
     * @param exerciseName 动作名（必须在队列里）
     * @return 新组的稳定 id
     */
    public long addSet(String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        Exercise exercise = findExercise(exerciseName)
                .orElseThrow(() -> new IllegalArgumentException("动作不在本次训练队列中：" + exerciseName));
        SetEntry entry = new SetEntry(nextId++, exercise, 0);
        int insertAt = entries.size();
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (sameExercise(entries.get(i).exercise, exercise)) {
                insertAt = i + 1;
                break;
            }
        }
        entries.add(insertAt, entry);
        renumberOrdinals(exercise);
        return entry.id;
    }

    /**
     * 删除一组（计划与实际都移除）；未知 id 抛 {@link IllegalArgumentException}。
     */
    public void removeSet(long id) {
        SetEntry entry = requireEntry(id);
        entries.remove(entry);
        forgetCompletion(id);
        renumberOrdinals(entry.exercise);
        if (exercises.isEmpty()) {
            currentExerciseIndex = -1;
        } else if (currentExerciseIndex < 0) {
            currentExerciseIndex = 0;
        } else if (currentExerciseIndex >= exercises.size()) {
            currentExerciseIndex = exercises.size() - 1;
        }
    }

    /** 切换组的类型（热身/正常），不改变状态与实际值。 */
    public void setWarmup(long id, boolean warmup) {
        requireEntry(id).warmup = warmup;
    }

    /** 标记/取消该组是否力竭（failed），保存时沿用既有模型语义。 */
    public void setFailed(long id, boolean failed) {
        requireEntry(id).failed = failed;
    }

    /** 选择当前动作；名称不存在返回 false，不抛异常。 */
    public boolean selectExercise(String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            return false;
        }
        for (int i = 0; i < exercises.size(); i++) {
            if (exercises.get(i).getName().equalsIgnoreCase(exerciseName.trim())) {
                currentExerciseIndex = i;
                return true;
            }
        }
        return false;
    }

    /** 按队列下标选择当前动作；越界返回 false。 */
    public boolean selectExercise(int index) {
        if (index < 0 || index >= exercises.size()) {
            return false;
        }
        currentExerciseIndex = index;
        return true;
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /** 训练日期。 */
    public LocalDate date() {
        return date;
    }

    /** 会话标题（优先当日日程名称，其次计划名称）。 */
    public String title() {
        return title;
    }

    /** 本次会话稳定 clientId（恢复草稿时保持不变，供幂等保存）。 */
    public String clientId() {
        return clientId;
    }

    /** 会话 RPE 输入原文（可为空串，保存时由 {@code RpeRules} 解析）。 */
    public String sessionRpeText() {
        return sessionRpeText;
    }

    /** 更新会话 RPE 输入原文；null 视为空串。 */
    public void setSessionRpeText(String text) {
        this.sessionRpeText = text == null ? "" : text.trim();
    }

    /** 会话开始时刻（epoch ms）。 */
    public long startedAtEpochMs() {
        return startedAtEpochMs;
    }

    /** 动作队列快照（按计划/日程顺序）。 */
    public List<Action> actions() {
        List<Action> actions = new ArrayList<>(exercises.size());
        for (int i = 0; i < exercises.size(); i++) {
            Exercise exercise = exercises.get(i);
            int completed = 0;
            int skipped = 0;
            int planned = 0;
            for (SetEntry entry : entries) {
                if (!sameExercise(entry.exercise, exercise)) {
                    continue;
                }
                planned++;
                if (entry.state == SetState.COMPLETED) {
                    completed++;
                } else if (entry.state == SetState.SKIPPED) {
                    skipped++;
                }
            }
            actions.add(new Action(i, exercise.getName(), planned, completed, skipped,
                    i == currentExerciseIndex));
        }
        return Collections.unmodifiableList(actions);
    }

    /** 当前动作；没有动作时返回空（{@link #currentAction()} 的语义别名）。 */
    public Optional<Action> currentExercise() {
        return currentAction();
    }

    /** 当前动作；没有动作时返回空。 */
    public Optional<Action> currentAction() {
        if (currentExerciseIndex < 0 || currentExerciseIndex >= exercises.size()) {
            return Optional.empty();
        }
        return Optional.of(actions().get(currentExerciseIndex));
    }

    /** 当前动作名称；没有动作时返回空串。 */
    public String currentExerciseName() {
        if (currentExerciseIndex < 0 || currentExerciseIndex >= exercises.size()) {
            return "";
        }
        return exercises.get(currentExerciseIndex).getName();
    }

    /** 当前动作在队列中的下标（0 起）；没有动作时为 -1。 */
    public int currentExerciseIndex() {
        return currentExerciseIndex;
    }

    /** 本次训练冻结的来源日程 UUID；自由训练为 null。 */
    public String sourceWorkoutUuid() {
        return sourceWorkoutUuid;
    }

    /** 本次训练冻结的来源日程 revision；自由训练为 0。 */
    public int sourcePrescriptionRevision() {
        return sourcePrescriptionRevision;
    }

    /** 来源日程的计划日期；与实际训练日期分开，自由训练为 null。 */
    public LocalDate sourcePlannedDate() {
        return sourcePlannedDate;
    }

    /** 草稿/会话是否属于同一来源（UUID + revision；自由训练以两者都为空匹配）。 */
    public boolean matchesSource(String workoutUuid, int prescriptionRevision) {
        String normalized = normalizeSource(workoutUuid);
        if (normalized == null) {
            return sourceWorkoutUuid == null && sourcePrescriptionRevision == 0;
        }
        return normalized.equals(sourceWorkoutUuid)
                && sourcePrescriptionRevision == Math.max(0, prescriptionRevision);
    }

    /** 全部组快照（按动作顺序 + 组序号）。 */
    public List<SetEntry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    /** 指定动作的组快照（按组序号）；动作不在队列中返回空列表。 */
    public List<SetEntry> entriesFor(String exerciseName) {
        List<SetEntry> result = new ArrayList<>();
        if (exerciseName == null || exerciseName.isBlank()) {
            return result;
        }
        for (SetEntry entry : entries) {
            if (entry.exercise.getName().equalsIgnoreCase(exerciseName.trim())) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** 按 id 查组。 */
    public Optional<SetEntry> entry(long id) {
        for (SetEntry entry : entries) {
            if (entry.id == id) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /**
     * 已完成组的完成顺序（只含当前仍为 COMPLETED 的组）。
     *
     * <p>E2E-03 语义：A1 → B1 → A2 后撤销 B1，这里应为 [A1, A2]；
     * 组行本身仍按动作/序号排列，不会因撤销重排。
     */
    public List<SetEntry> completedSequence() {
        List<SetEntry> result = new ArrayList<>();
        for (Long id : completedOrder) {
            Optional<SetEntry> entry = entry(id);
            if (entry.isPresent() && entry.get().state == SetState.COMPLETED) {
                result.add(entry.get());
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** 训练进度（完成组 / 计划组）。 */
    public Progress progress() {
        int planned = entries.size();
        int completed = 0;
        int skipped = 0;
        for (SetEntry entry : entries) {
            if (entry.state == SetState.COMPLETED) {
                completed++;
            } else if (entry.state == SetState.SKIPPED) {
                skipped++;
            }
        }
        int percent = planned <= 0 ? 0 : (int) Math.min(100L, Math.round(completed * 100.0 / planned));
        return new Progress(completed, planned, skipped, percent);
    }

    /** 已完成组数。 */
    public int completedSetCount() {
        int count = 0;
        for (SetEntry entry : entries) {
            if (entry.state == SetState.COMPLETED) {
                count++;
            }
        }
        return count;
    }

    /** 已完成组的训练量合计（kg × 次）；跳过/待完成不计。 */
    public double totalVolume() {
        double volume = 0.0;
        for (SetEntry entry : entries) {
            if (entry.state == SetState.COMPLETED && entry.weightKg != null && entry.reps != null) {
                volume += entry.weightKg * entry.reps;
            }
        }
        return volume;
    }

    /** 指定动作最近一次历史成绩；没有历史时返回空。 */
    public Optional<LastPerformance> lastPerformance(String exerciseName) {
        if (exerciseName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(lastPerformances.get(exerciseName.trim().toLowerCase(Locale.ROOT)));
    }

    // ------------------------------------------------------------------
    // 休息计时
    // ------------------------------------------------------------------

    /**
     * 开始休息：记录墙钟结束时刻，剩余秒由 {@link #restSecondsRemaining(long)} 计算。
     *
     * @param seconds   休息秒数（> 0）
     * @param nowMillis 当前墙钟时刻（epoch ms）
     */
    public void startRest(int seconds, long nowMillis) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("休息秒数必须大于 0");
        }
        restDurationSeconds = seconds;
        lastRestSeconds = seconds;
        long delta = seconds * 1000L;
        long endsAt;
        if (nowMillis > 0 && delta > Long.MAX_VALUE - nowMillis) {
            endsAt = Long.MAX_VALUE;
        } else {
            endsAt = nowMillis + delta;
        }
        restEndsAtEpochMs = endsAt;
    }

    /** 停止休息（不改变最近一次选择的休息秒数）。 */
    public void stopRest() {
        restEndsAtEpochMs = null;
        restDurationSeconds = 0;
    }

    /** 休息结束时刻（epoch ms）；没有休息时为 null。 */
    public Long restEndsAtEpochMs() {
        return restEndsAtEpochMs;
    }

    /** 当前休息总秒数；0 表示未在休息。 */
    public int restDurationSeconds() {
        return restDurationSeconds;
    }

    /** 最近一次选择的休息秒数（用于保存到 record/set 与界面默认值）。 */
    public int lastRestSeconds() {
        return lastRestSeconds;
    }

    /** 设置最近一次选择的休息秒数（不启动休息）。 */
    public void setLastRestSeconds(int seconds) {
        if (seconds < 0) {
            throw new IllegalArgumentException("休息秒数不能小于 0");
        }
        this.lastRestSeconds = seconds;
    }

    /**
     * 按注入的当前时刻计算剩余休息秒数（向上取整）。
     *
     * <p>60 秒休息在 t 开始：t+59_000 剩 1 秒，t+60_000 剩 0 秒；系统休眠/时间跳变后
     * 也以结束时刻为准，不做「每秒减一」。
     *
     * @return 剩余秒数（>= 0）；没有休息时为 0
     */
    public int restSecondsRemaining(long nowMillis) {
        if (restEndsAtEpochMs == null) {
            return 0;
        }
        long remainingMs = restEndsAtEpochMs - nowMillis;
        if (remainingMs <= 0L) {
            return 0;
        }
        long seconds = (remainingMs + 999L) / 1000L;
        if (restDurationSeconds > 0) {
            seconds = Math.min(seconds, restDurationSeconds);
        }
        return (int) Math.min(Integer.MAX_VALUE, seconds);
    }

    /** 当前是否仍在休息。 */
    public boolean isResting(long nowMillis) {
        return restEndsAtEpochMs != null && nowMillis < restEndsAtEpochMs;
    }

    // ------------------------------------------------------------------
    // 保存映射
    // ------------------------------------------------------------------

    /**
     * 结束训练：只为 COMPLETED 组生成 {@link TrainingRecord}/{@link TrainingSet}；
     * SKIPPED / PLANNED 不落库。
     *
     * <p>组级 RPE/RIR 未填写保持 null；warmup/failed、组状态、clientId、完成时刻沿用模型
     * 语义写入新字段。会话 RPE 由调用方用 {@code RpeRules.parseSessionOrUnrecorded} 解析后
     * 传入（未填写为 0 哨兵，绝不默认 8）。
     *
     * @param sessionRpe 会话 RPE：0 表示未记录，或 1–10 的有效值
     * @return 只含已完成组的训练会话（空会话返回无记录的空 TrainingSession）
     */
    public TrainingSession toTrainingSession(double sessionRpe) {
        return toTrainingSession(sessionRpe, System.currentTimeMillis());
    }

    /**
     * 结束训练（可注入结束时刻，便于测试/审计）。
     *
     * @param sessionRpe   会话 RPE
     * @param endedAtEpochMs 结束时刻（墙钟 epoch ms）
     */
    public TrainingSession toTrainingSession(double sessionRpe, long endedAtEpochMs) {
        validateSessionRpe(sessionRpe);
        TrainingSession session = new TrainingSession(date, title);
        session.setClientId(clientId);
        session.setSourceWorkoutUuid(sourceWorkoutUuid);
        session.setSourcePrescriptionRevision(sourcePrescriptionRevision);
        session.setSourcePlannedDate(sourcePlannedDate);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        if (startedAtEpochMs > 0L) {
            session.setLocalStartedAt(toIso(startedAtEpochMs));
        }
        session.setEndedAt(toIso(endedAtEpochMs));
        session.setZoneId(ZoneId.systemDefault().getId());
        for (Exercise exercise : exercises) {
            List<TrainingSet> completedSets = new ArrayList<>();
            for (SetEntry entry : entries) {
                if (!sameExercise(entry.exercise, exercise) || entry.state != SetState.COMPLETED) {
                    continue;
                }
                TrainingSet set = new TrainingSet(entry.weightKg, entry.reps);
                set.setRpe(entry.rpe);
                set.setRir(entry.rir);
                set.setWarmup(entry.warmup);
                set.setFailed(entry.failed);
                if (lastRestSeconds > 0) {
                    set.setRestSeconds(lastRestSeconds);
                }
                set.setClientId(entry.clientId);
                set.setState(TrainingSet.STATE_COMPLETED);
                if (entry.completedAtEpochMs != null) {
                    set.setCompletedAt(toIso(entry.completedAtEpochMs));
                }
                completedSets.add(set);
            }
            if (completedSets.isEmpty()) {
                continue;
            }
            TrainingRecord record = new TrainingRecord(exercise, completedSets, sessionRpe, 0.0);
            if (lastRestSeconds > 0) {
                record.setRestSeconds(lastRestSeconds);
            }
            session.addRecord(record);
        }
        return session;
    }

    private static void validateSessionRpe(double sessionRpe) {
        if (!Double.isFinite(sessionRpe) || sessionRpe < 0 || sessionRpe > 10
                || (sessionRpe > 0 && sessionRpe < 1)) {
            throw new IllegalArgumentException("会话 RPE 必须是 0（未记录）或 1–10");
        }
    }

    // ------------------------------------------------------------------
    // 草稿
    // ------------------------------------------------------------------

    /**
     * 序列化为带版本号的草稿 JSON（自由文本用 Base64，沿用 WorkoutDraftStore 做法）。
     *
     * <p>保存内容：版本、clientId、日期、标题、会话 RPE 原文、开始时刻、休息结束时刻
     * （epoch ms）、休息秒数、当前动作下标、动作列表、每组状态/目标/实际值/完成时刻。
     */
    public String toDraftPayload() {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"version\":").append(DRAFT_VERSION);
        sb.append(",\"clientId\":").append(quote(clientId));
        sb.append(",\"date\":\"").append(date).append('"');
        sb.append(",\"title\":").append(quote(title));
        sb.append(",\"sourceWorkoutUuid\":").append(quote(sourceWorkoutUuid));
        sb.append(",\"sourcePrescriptionRevision\":").append(sourcePrescriptionRevision);
        sb.append(",\"sourcePlannedDate\":")
                .append(quote(sourcePlannedDate == null ? "" : sourcePlannedDate.toString()));
        sb.append(",\"sessionRpeText\":").append(quote(sessionRpeText));
        sb.append(",\"startedAtEpochMs\":").append(startedAtEpochMs);
        sb.append(",\"restEndsAtEpochMs\":")
                .append(restEndsAtEpochMs == null ? "null" : restEndsAtEpochMs.toString());
        sb.append(",\"restDurationSeconds\":").append(restDurationSeconds);
        sb.append(",\"lastRestSeconds\":").append(lastRestSeconds);
        sb.append(",\"currentExerciseIndex\":").append(currentExerciseIndex);
        sb.append(",\"completedOrder\":[");
        for (int i = 0; i < completedOrder.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(completedOrder.get(i));
        }
        sb.append("],\"exercises\":[");
        for (int i = 0; i < exercises.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Exercise exercise = exercises.get(i);
            sb.append("{\"name\":").append(quote(exercise.getName()))
                    .append(",\"muscleGroup\":\"")
                    .append(exercise.getMuscleGroup() == null ? MuscleGroup.OTHERS.name()
                            : exercise.getMuscleGroup().name())
                    .append("\",\"exerciseType\":\"")
                    .append(exercise.getExerciseType() == null ? ExerciseType.BODYWEIGHT.name()
                            : exercise.getExerciseType().name())
                    .append("\"}");
        }
        sb.append("],\"sets\":[");
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            SetEntry entry = entries.get(i);
            sb.append("{\"id\":").append(entry.id)
                    .append(",\"exercise\":").append(quote(entry.exercise.getName()))
                    .append(",\"state\":\"").append(entry.state.name()).append('"')
                    .append(",\"targetWeightKg\":").append(number(entry.targetWeightKg))
                    .append(",\"targetReps\":").append(number(entry.targetReps))
                    .append(",\"weightKg\":").append(number(entry.weightKg))
                    .append(",\"reps\":").append(number(entry.reps))
                    .append(",\"rir\":").append(number(entry.rir))
                    .append(",\"rpe\":").append(number(entry.rpe))
                    .append(",\"warmup\":").append(entry.warmup)
                    .append(",\"failed\":").append(entry.failed)
                    .append(",\"completedAtEpochMs\":")
                    .append(entry.completedAtEpochMs == null ? "null" : entry.completedAtEpochMs.toString())
                    .append(",\"clientId\":").append(quote(entry.clientId))
                    .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String quote(String raw) {
        return '"' + Base64.getEncoder().encodeToString(
                (raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8)) + '"';
    }

    private static String normalizeSource(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String decodeText(Object value) {
        if (value == null) {
            return "";
        }
        String raw = String.valueOf(value);
        if (raw.isEmpty()) {
            return "";
        }
        try {
            return new String(Base64.getDecoder().decode(raw), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException badBase64) {
            return "";
        }
    }

    private static String number(Number value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Double || value instanceof Float) {
            double d = value.doubleValue();
            return Double.isFinite(d) ? Double.toString(d) : "null";
        }
        return value.toString();
    }

    private static LocalDate readDate(Object value, LocalDate fallback) {
        if (value instanceof String text) {
            try {
                return LocalDate.parse(text.trim());
            } catch (RuntimeException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static int readInt(Object value, int fallback) {
        Long parsed = readNullableLong(value);
        if (parsed == null) {
            return fallback;
        }
        if (parsed > Integer.MAX_VALUE || parsed < Integer.MIN_VALUE) {
            return fallback;
        }
        return parsed.intValue();
    }

    private static Integer readNullableInt(Object value) {
        Long parsed = readNullableLong(value);
        if (parsed == null || parsed > Integer.MAX_VALUE || parsed < Integer.MIN_VALUE) {
            return null;
        }
        return parsed.intValue();
    }

    private static Long readNullableLong(Object value) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isFinite(d)) {
                return null;
            }
            return (long) d;
        }
        if (value instanceof String text) {
            try {
                return (long) Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static long readLong(Object value, long fallback) {
        Long parsed = readNullableLong(value);
        return parsed == null ? fallback : parsed;
    }

    private static Double readNullableDouble(Object value) {
        if (value instanceof Number number) {
            double d = number.doubleValue();
            return Double.isFinite(d) ? d : null;
        }
        if (value instanceof String text) {
            try {
                double d = Double.parseDouble(text.trim());
                return Double.isFinite(d) ? d : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean readBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text.trim());
        }
        return false;
    }

    private static SetState parseState(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return SetState.valueOf(String.valueOf(value).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private static MuscleGroup readMuscleGroup(Object value) {
        try {
            return MuscleGroup.valueOf(String.valueOf(value).trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException unknown) {
            return MuscleGroup.OTHERS;
        }
    }

    private static ExerciseType readExerciseType(Object value) {
        try {
            return ExerciseType.valueOf(String.valueOf(value).trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException unknown) {
            return ExerciseType.BODYWEIGHT;
        }
    }

    private static Double sanitizeTargetWeight(Double value) {
        if (value == null || !Double.isFinite(value) || value < 0) {
            return null;
        }
        return value;
    }

    private static Integer sanitizeTargetReps(Integer value) {
        if (value == null || value <= 0) {
            return null;
        }
        return value;
    }

    private static Double sanitizeRir(Double value) {
        if (value == null || !Double.isFinite(value) || value < 0 || value > 10) {
            return null;
        }
        return value;
    }

    private static Double sanitizeRpe(Double value) {
        if (value == null || !Double.isFinite(value) || value < 0 || value > 10) {
            return null;
        }
        return value;
    }

    private static String toIso(long epochMillis) {
        // 生产时间戳必须是可被 Instant.parse / API 消费的 ISO-8601 Instant；
        // 不能写 ZoneId 后缀的 ZonedDateTime 文本。
        return Instant.ofEpochMilli(epochMillis).toString();
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private void forgetCompletion(long id) {
        completedOrder.removeIf(candidate -> candidate == id);
    }

    private void restoreCompletedOrder(Object raw) {
        completedOrder.clear();
        Set<Long> known = new HashSet<>();
        for (Object item : SimpleJson.asArray(raw)) {
            Long id = readNullableLong(item);
            if (id == null || id <= 0L || !known.add(id)) {
                continue;
            }
            Optional<SetEntry> entry = entry(id);
            if (entry.isPresent() && entry.get().state == SetState.COMPLETED) {
                completedOrder.add(id);
            }
        }
        for (SetEntry entry : entries) {
            if (entry.state == SetState.COMPLETED && !completedOrder.contains(entry.id)) {
                completedOrder.add(entry.id);
            }
        }
    }

    private SetEntry requireEntry(long id) {
        for (SetEntry entry : entries) {
            if (entry.id == id) {
                return entry;
            }
        }
        throw new IllegalArgumentException("未知的训练组 id：" + id);
    }

    private Optional<Exercise> findExercise(String exerciseName) {
        if (exerciseName == null) {
            return Optional.empty();
        }
        for (Exercise exercise : exercises) {
            if (exercise.getName().equalsIgnoreCase(exerciseName.trim())) {
                return Optional.of(exercise);
            }
        }
        return Optional.empty();
    }

    private static Exercise findExercise(Map<String, Exercise> byName, String exerciseName) {
        if (exerciseName == null || byName.isEmpty()) {
            return null;
        }
        return byName.get(exerciseName.trim().toLowerCase(Locale.ROOT));
    }

    private static boolean sameExercise(Exercise left, Exercise right) {
        if (left == null || right == null || left.getName() == null || right.getName() == null) {
            return false;
        }
        return left.getName().equalsIgnoreCase(right.getName());
    }

    private void renumberAll() {
        for (Exercise exercise : exercises) {
            renumberOrdinals(exercise);
        }
    }

    private void renumberOrdinals(Exercise exercise) {
        int ordinal = 1;
        for (SetEntry entry : entries) {
            if (sameExercise(entry.exercise, exercise)) {
                entry.ordinal = ordinal++;
            }
        }
    }

    private static void validateActual(double weightKg, int reps, Double rir, Double rpe) {
        if (!Double.isFinite(weightKg) || weightKg < 0) {
            throw new IllegalArgumentException("实际重量必须是 >= 0 的有限数值");
        }
        if (reps <= 0) {
            throw new IllegalArgumentException("实际次数必须大于 0");
        }
        if (rir != null && (!Double.isFinite(rir) || rir < 0 || rir > 10)) {
            throw new IllegalArgumentException("RIR 必须在 0–10 之间或为 null");
        }
        if (rpe != null && (!Double.isFinite(rpe) || rpe < 0 || rpe > 10)) {
            throw new IllegalArgumentException("RPE 必须在 0–10 之间或为 null");
        }
    }

    /**
     * 一组训练：本次训练内稳定 id、所属动作与组序号、计划目标、状态与实际值。
     *
     * <p>对象只由 {@link WorkoutSessionModel} 修改；外部拿到的是只读视图（getter），
     * 不要缓存快照跨操作使用。
     */
    public static final class SetEntry {

        private final long id;
        private final Exercise exercise;
        private int ordinal;
        private Integer targetReps;
        private Double targetWeightKg;
        private SetState state = SetState.PLANNED;
        private Double weightKg;
        private Integer reps;
        private Double rir;
        private Double rpe;
        private boolean warmup;
        private boolean failed;
        private Long completedAtEpochMs;
        private String clientId;

        private SetEntry(long id, Exercise exercise, int ordinal) {
            this.id = id;
            this.exercise = exercise;
            this.ordinal = ordinal;
        }

        /** 组 id（本次训练内唯一、稳定）。 */
        public long id() {
            return id;
        }

        /** 所属动作。 */
        public Exercise exercise() {
            return exercise;
        }

        /** 所属动作名称。 */
        public String exerciseName() {
            return exercise == null ? "" : exercise.getName();
        }

        /** 组序号（同一动作内 1 起）。 */
        public int ordinal() {
            return ordinal;
        }

        /** 计划目标次数；未知为 null。 */
        public Integer targetReps() {
            return targetReps;
        }

        /** 计划目标重量（kg）；未知为 null。 */
        public Double targetWeightKg() {
            return targetWeightKg;
        }

        /** 当前状态。 */
        public SetState state() {
            return state;
        }

        /** 是否已完成。 */
        public boolean isCompleted() {
            return state == SetState.COMPLETED;
        }

        /** 是否已跳过。 */
        public boolean isSkipped() {
            return state == SetState.SKIPPED;
        }

        /** 是否仍是待完成。 */
        public boolean isPlanned() {
            return state == SetState.PLANNED;
        }

        /** 实际重量（kg）；未录入为 null。 */
        public Double weightKg() {
            return weightKg;
        }

        /** 实际次数；未录入为 null。 */
        public Integer reps() {
            return reps;
        }

        /** 实际 RIR；未录入为 null。 */
        public Double rir() {
            return rir;
        }

        /** 实际 RPE；未录入为 null。 */
        public Double rpe() {
            return rpe;
        }

        /** 是否热身组（计划类型）。 */
        public boolean isWarmup() {
            return warmup;
        }

        /** 是否力竭组（保存时沿用既有模型的 failed 语义）。 */
        public boolean isFailed() {
            return failed;
        }

        /** 完成时刻（epoch ms）；未完成/已撤销为 null。 */
        public Long completedAtEpochMs() {
            return completedAtEpochMs;
        }

        /** 组级稳定 clientId（完成时生成，供幂等保存）；未完成为 null。 */
        public String clientId() {
            return clientId;
        }

        @Override
        public String toString() {
            return "SetEntry{id=" + id + ", exercise=" + exerciseName() + ", ordinal=" + ordinal
                    + ", state=" + state + '}';
        }
    }
}
