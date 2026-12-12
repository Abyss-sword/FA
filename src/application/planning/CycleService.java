package application.planning;

import application.DomainError;
import intelligence.ProgressionRule;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import storage.CycleStorage;
import storage.Database;
import storage.PlanVersionStorage;
import storage.PlanVersionStorage.PlanVersion;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 训练周期服务（M2 TR-01）：把计划版本排成多周、具体日期的日程，并支持复制周/移动日/替换动作。
 *
 * <p>核心语义：</p>
 * <ul>
 *   <li>周期关联「计划 uuid + 不可变计划版本 id」，每个 planned_workout 生成时保存
 *       prescription_json 快照（uuid/revision=1/state=PLANNED）；</li>
 *   <li>日期严格按 {@code weeks × weeklyPattern} 生成：第 w 周第 d 天 = startDate + (w-1)*7 + pattern[d]，
 *       pattern 是 0–6 的周内偏移；8 周 × 每周 3 天 = 24 个不重复日期；</li>
 *   <li>所有写操作单事务；复制周深拷贝处方（重新编解码，不共享可变对象）；</li>
 *   <li>移动/替换只作用于未执行（PLANNED）且非历史日期的日程，CAS 校验 revision；
 *       已完成训练与历史日程永不修改。</li>
 * </ul>
 */
public final class CycleService {

    /** 周期没有用户指定名称时的后缀格式：{@code <计划名>-<周数>W}。 */
    private static final String DEFAULT_CYCLE_SUFFIX = "W";

    private final PlanVersionStorage versionStorage;
    private final CycleStorage cycleStorage;
    private final Clock clock;

    public CycleService() {
        this(new PlanVersionStorage(), new CycleStorage(), Clock.systemDefaultZone());
    }

    public CycleService(PlanVersionStorage versionStorage, CycleStorage cycleStorage) {
        this(versionStorage, cycleStorage, Clock.systemDefaultZone());
    }

    public CycleService(PlanVersionStorage versionStorage, CycleStorage cycleStorage, Clock clock) {
        if (versionStorage == null || cycleStorage == null || clock == null) {
            throw new DomainError(DomainError.Code.INVALID, "CycleService 依赖不能为 null");
        }
        this.versionStorage = versionStorage;
        this.cycleStorage = cycleStorage;
        this.clock = clock;
    }

    /** 一个待生成的训练日（草稿阶段尚未写库）。 */
    public record DraftWorkout(int weekIndex, int dayIndex, LocalDate date, String name, String focus,
                               List<PlanSnapshotCodec.ExercisePrescription> exercises) {
        public DraftWorkout {
            if (date == null) {
                throw new DomainError(DomainError.Code.INVALID, "草稿训练日日期不能为空");
            }
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
        }
    }

    /** 周期草稿：纯计算结果，可先预览冲突再决定是否写入。 */
    public record CycleDraft(String planUuid, String planName, String planVersionId, String cycleName,
                             int weeks, LocalDate startDate, List<Integer> weeklyPattern, String focus,
                             ProgressionRule progressionRule, List<DraftWorkout> workouts) {
        public CycleDraft {
            weeklyPattern = weeklyPattern == null ? List.of() : List.copyOf(weeklyPattern);
            workouts = workouts == null ? List.of() : List.copyOf(workouts);
        }
    }

    /** 冲突类型。 */
    public enum ConflictKind {
        /** 区间内该计划已有日程（UNIQUE(plan_name, workout_date) 会拒绝写入）。 */
        EXISTING_SCHEDULE,
        /** 生成的日期重复（pattern 有重复偏移）。 */
        DUPLICATE_DATE,
        /** 日期非法（开始日期为空、周数 < 1、周内偏移越界、日期溢出等）。 */
        INVALID_DATE,
        /** 每周模式非法（为空/超过 7 天/偏移重复）。 */
        INVALID_PATTERN,
        /** 计划没有动作，或动作数少于每周训练天数（不凭空添加未知动作）。 */
        INVALID_PLAN
    }

    /** 一条冲突（预览不写入）。 */
    public record ScheduleConflict(ConflictKind kind, LocalDate date, String message,
                                   String existingWorkoutUuid) {
    }

    /** 默认每周训练日偏移（0 = 与开始日同一周的第 0 天；均匀铺开）。 */
    public static List<Integer> defaultWeeklyPattern(int daysPerWeek) {
        if (daysPerWeek < 1 || daysPerWeek > 7) {
            throw new DomainError(DomainError.Code.INVALID, "每周训练天数必须在 1–7 之间：" + daysPerWeek);
        }
        return switch (daysPerWeek) {
            case 1 -> List.of(0);
            case 2 -> List.of(0, 3);
            case 3 -> List.of(0, 2, 4);
            case 4 -> List.of(0, 1, 3, 4);
            case 5 -> List.of(0, 1, 2, 4, 5);
            case 6 -> List.of(0, 1, 2, 3, 4, 5);
            default -> List.of(0, 1, 2, 3, 4, 5, 6);
        };
    }

    /** 生成周期草稿（默认 weeklyPattern）。会确保计划已有当前版本（没有时先发布 v1）。 */
    public CycleDraft draft(TrainingPlan plan, String name, int weeks, LocalDate startDate, int daysPerWeek,
                            String focus, ProgressionRule progressionRule) {
        return draft(plan, name, weeks, startDate, defaultWeeklyPattern(daysPerWeek), focus,
                progressionRule);
    }

    /** 生成周期草稿（显式 weeklyPattern；0–6 的周内偏移）。 */
    public CycleDraft draft(TrainingPlan plan, String name, int weeks, LocalDate startDate,
                            List<Integer> weeklyPattern, String focus, ProgressionRule progressionRule) {
        if (plan == null) {
            throw new DomainError(DomainError.Code.INVALID, "训练计划不能为空");
        }
        if (plan.getUuid() == null || plan.getUuid().isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "计划尚未持久化（uuid 为空），不能生成周期");
        }
        List<ScheduleConflict> parameterIssues = validateParameters(weeks, startDate, weeklyPattern);
        if (!parameterIssues.isEmpty()) {
            throw new DomainError(DomainError.Code.INVALID, parameterIssues.get(0).message());
        }
        List<ScheduleConflict> planIssues = planContentConflicts(planExercisePrescriptions(plan),
                weeklyPattern.size());
        if (!planIssues.isEmpty()) {
            throw new DomainError(DomainError.Code.INVALID, planIssues.get(0).message());
        }
        ResolvedPlan resolved = resolvePlan(plan);
        validatePlanContent(resolved.snapshot().exercises(), weeklyPattern.size());
        String cycleName = resolveCycleName(name, resolved.planName(), weeks);
        String workoutFocus = resolveFocus(focus);
        List<List<PlanSnapshotCodec.ExercisePrescription>> dayExercises =
                splitIntoDays(resolved.snapshot().exercises(), weeklyPattern.size());
        List<DraftWorkout> workouts = buildWorkouts(cycleName, weeks, startDate, weeklyPattern,
                workoutFocus, dayExercises);
        return new CycleDraft(resolved.planUuid(), resolved.planName(), resolved.versionId(), cycleName,
                weeks, startDate, weeklyPattern, workoutFocus, progressionRule, workouts);
    }

    /**
     * 冲突预览：返回区间内已有日程 / 非法日期 / 重复日期 / 非法模式的冲突列表，绝不写入。
     *
     * <p>该方法不会发布版本，也不会创建 cycle/日程；计划无需已发布版本也可预览（用当前计划名匹配日程）。</p>
     */
    public List<ScheduleConflict> previewConflicts(TrainingPlan plan, String name, int weeks,
                                                   LocalDate startDate, int daysPerWeek, String focus,
                                                   ProgressionRule progressionRule) {
        return previewConflicts(plan, name, weeks, startDate, defaultWeeklyPattern(daysPerWeek), focus,
                progressionRule);
    }

    /** 冲突预览（显式 weeklyPattern）。 */
    public List<ScheduleConflict> previewConflicts(TrainingPlan plan, String name, int weeks,
                                                   LocalDate startDate, List<Integer> weeklyPattern,
                                                   String focus, ProgressionRule progressionRule) {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "训练计划不能为空");
        }
        List<ScheduleConflict> parameterIssues = validateParameters(weeks, startDate, weeklyPattern);
        if (!parameterIssues.isEmpty()) {
            return parameterIssues;
        }
        String planName = resolvePlanNameForPreview(plan);
        List<PlanSnapshotCodec.ExercisePrescription> planExercises = planExercisePrescriptions(plan);
        List<ScheduleConflict> planIssues = planContentConflicts(planExercises, weeklyPattern.size());
        if (!planIssues.isEmpty()) {
            return planIssues;
        }
        List<List<PlanSnapshotCodec.ExercisePrescription>> dayExercises =
                splitIntoDays(planExercises, weeklyPattern.size());
        String cycleName = resolveCycleName(name, planName, weeks);
        List<DraftWorkout> workouts;
        try {
            workouts = buildWorkouts(cycleName, weeks, startDate, weeklyPattern, resolveFocus(focus),
                    dayExercises);
        } catch (DateTimeException e) {
            return List.of(new ScheduleConflict(ConflictKind.INVALID_DATE, startDate,
                    "生成的日期超出可表示范围：" + e.getMessage(), null));
        }
        return previewConflicts(planName, workouts);
    }

    /** 冲突预览（已有草稿）：只检查草稿本身与目标计划名的已有日程。 */
    public List<ScheduleConflict> previewConflicts(CycleDraft draft) {
        if (draft == null) {
            throw new DomainError(DomainError.Code.INVALID, "周期草稿不能为空");
        }
        if (draft.planName() == null || draft.planName().isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "周期草稿缺少计划名称");
        }
        return previewConflicts(draft.planName(), draft.workouts());
    }

    /** 写入周期 + 全部日程（单事务）；存在已有日程时抛 {@link DomainError.Code#CONFLICT}。 */
    public CycleStorage.Cycle applyCycle(CycleDraft draft) {
        if (draft == null) {
            throw new DomainError(DomainError.Code.INVALID, "周期草稿不能为空");
        }
        if (draft.planUuid() == null || draft.planUuid().isBlank()
                || draft.planName() == null || draft.planName().isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "周期草稿缺少计划 uuid/名称");
        }
        if (draft.workouts().isEmpty()) {
            throw new DomainError(DomainError.Code.INVALID, "周期没有任何训练日");
        }
        List<ScheduleConflict> duplicateIssues = duplicateDateConflicts(draft.workouts());
        if (!duplicateIssues.isEmpty()) {
            throw new DomainError(DomainError.Code.INVALID, duplicateIssues.get(0).message());
        }
        return Database.inTransaction(connection -> applyCycle(connection, draft), "创建训练周期失败");
    }

    /** 生成并写入周期（冲突抛 CONFLICT，不部分写入）。 */
    public CycleStorage.Cycle createCycle(TrainingPlan plan, String name, int weeks, LocalDate startDate,
                                          int daysPerWeek) {
        return createCycle(plan, name, weeks, startDate, daysPerWeek, null,
                ProgressionRule.DOUBLE_PROGRESSION);
    }

    /** 生成并写入周期（指定 focus）。 */
    public CycleStorage.Cycle createCycle(TrainingPlan plan, String name, int weeks, LocalDate startDate,
                                          int daysPerWeek, String focus) {
        return createCycle(plan, name, weeks, startDate, daysPerWeek, focus,
                ProgressionRule.DOUBLE_PROGRESSION);
    }

    /** 生成并写入周期（默认 weeklyPattern）。 */
    public CycleStorage.Cycle createCycle(TrainingPlan plan, String name, int weeks, LocalDate startDate,
                                          int daysPerWeek, String focus,
                                          ProgressionRule progressionRule) {
        return applyCycle(draft(plan, name, weeks, startDate, daysPerWeek, focus, progressionRule));
    }

    /** 生成并写入周期（显式 weeklyPattern）。 */
    public CycleStorage.Cycle createCycle(TrainingPlan plan, String name, int weeks, LocalDate startDate,
                                          List<Integer> weeklyPattern, String focus,
                                          ProgressionRule progressionRule) {
        return applyCycle(draft(plan, name, weeks, startDate, weeklyPattern, focus, progressionRule));
    }

    /** 列出某计划的周期（按创建顺序）。 */
    public List<CycleStorage.Cycle> listCycles(String planUuid) {
        return cycleStorage.list(planUuid);
    }

    /** 按 id 取周期。 */
    public Optional<CycleStorage.Cycle> getCycle(String cycleId) {
        return cycleStorage.get(cycleId);
    }

    /** 更新周期状态；周期不存在返回 false。 */
    public boolean updateStatus(String cycleId, String status) {
        return cycleStorage.updateStatus(cycleId, status);
    }

    /** 读取周期覆盖区间内的全部日程（含已完成/跳过，按日期升序；供 UI 与提案层使用）。 */
    public List<PlannedWorkoutStore.ScheduledWorkout> scheduleOf(String cycleId) {
        if (cycleId == null || cycleId.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "周期 id 不能为空");
        }
        try (java.sql.Connection connection = Database.getConnection()) {
            CycleStorage.Cycle cycle = cycleStorage.get(connection, cycleId.trim())
                    .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND,
                            "训练周期不存在：" + cycleId));
            String planName = versionStorage.findPlanName(connection, cycle.planUuid());
            if (planName == null || planName.isBlank()) {
                throw new DomainError(DomainError.Code.NOT_FOUND,
                        "周期关联的计划不存在：" + cycle.planUuid());
            }
            return PlannedWorkoutStore.scheduledBetween(connection, planName, cycle.weekStart(1),
                    cycle.weekEnd(cycle.weeks()));
        } catch (SQLException e) {
            throw new storage.StorageException("读取周期日程失败", e);
        }
    }

    /** 读取周期内 fromDate 起（含）仍为 PLANNED 的日程（供提案预览/应用到未来）。 */
    public List<PlannedWorkoutStore.ScheduledWorkout> futureScheduleOf(String cycleId, LocalDate fromDate) {
        if (fromDate == null) {
            throw new DomainError(DomainError.Code.INVALID, "起始日期不能为空");
        }
        List<PlannedWorkoutStore.ScheduledWorkout> result = new ArrayList<>();
        for (PlannedWorkoutStore.ScheduledWorkout workout : scheduleOf(cycleId)) {
            if (!workout.date().isBefore(fromDate)
                    && PlannedWorkoutStore.STATE_PLANNED.equals(workout.state())) {
                result.add(workout);
            }
        }
        return result;
    }

    /**
     * 复制周：把源周的日程深拷贝到目标周（目标周已有内容时拒绝）。
     *
     * <p>周序号从 1 开始；日期按源日期在周内的偏移落位。处方重新编码后再写库，
     * 与源周不共享任何可变对象。</p>
     *
     * @return 新插入的日程
     */
    public List<PlannedWorkoutStore.ScheduledWorkout> copyWeek(String cycleId, int sourceWeekIndex,
                                                                int targetWeekIndex) {
        return copyWeek(cycleId, sourceWeekIndex, targetWeekIndex, false);
    }

    /**
     * 复制周（可覆盖目标周）。
     *
     * <p>{@code overwrite=false}：目标周已有任何日程即冲突；{@code overwrite=true}：先删除目标周
     * 仍为 PLANNED 的日程再复制，目标周含已完成/已跳过日程时仍拒绝（不覆盖已执行历史）。</p>
     */
    public List<PlannedWorkoutStore.ScheduledWorkout> copyWeek(String cycleId, int sourceWeekIndex,
                                                                int targetWeekIndex, boolean overwrite) {
        if (cycleId == null || cycleId.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "周期 id 不能为空");
        }
        return Database.inTransaction(connection -> copyWeek(connection, cycleId.trim(), sourceWeekIndex,
                targetWeekIndex, overwrite), "复制周期周失败");
    }

    /**
     * 移动训练日：保留 prescription_json 内容不变，只改日期并 revision + 1，CAS 校验 revision。
     *
     * <p>只允许移动 PLANNED 日程；目标日期已有其他日程时抛 CONFLICT；revision 不匹配抛 CONFLICT
     * 且不改数据。新日期与旧日期相同时视为幂等（返回当前记录，revision 不变）。</p>
     */
    public PlannedWorkoutStore.ScheduledWorkout moveWorkout(String workoutUuid, LocalDate newDate,
                                                             int expectedRevision) {
        if (workoutUuid == null || workoutUuid.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "日程 uuid 不能为空");
        }
        if (newDate == null) {
            throw new DomainError(DomainError.Code.INVALID, "新日期不能为空");
        }
        if (expectedRevision < 1) {
            throw new DomainError(DomainError.Code.INVALID, "expectedRevision 必须 >= 1");
        }
        String uuid = workoutUuid.trim();
        return Database.inTransaction(connection -> {
            PlannedWorkoutStore.ScheduledWorkout workout = PlannedWorkoutStore
                    .findByUuid(connection, uuid)
                    .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND,
                            "训练日程不存在：" + uuid));
            if (workout.revision() != expectedRevision) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "训练日程已被修改：期望 revision=" + expectedRevision
                                + "，当前=" + workout.revision());
            }
            if (!PlannedWorkoutStore.STATE_PLANNED.equals(workout.state())) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "已成执行/跳过的日程不可移动：" + workout.state());
            }
            if (newDate.equals(workout.date())) {
                return workout;
            }
            Optional<PlannedWorkoutStore.ScheduledWorkout> occupied = PlannedWorkoutStore
                    .findByPlanNameAndDate(connection, workout.planName(), newDate);
            if (occupied.isPresent() && !uuid.equals(occupied.get().uuid())) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "目标日期已有日程：" + newDate);
            }
            PlannedWorkoutStore.updateDate(connection, uuid, newDate, expectedRevision);
            return PlannedWorkoutStore.findByUuid(connection, uuid).orElseThrow(
                    () -> new DomainError(DomainError.Code.NOT_FOUND, "训练日程不存在：" + uuid));
        }, "移动训练日程失败");
    }

    /**
     * 替换日程里的动作：只改未来（今天及以后）、PLANNED 的日程；保留组数/次数/重量等处方语义。
     *
     * <p>替换只改动作名称，不动该动作的 plannedSets；历史日程与已完成训练不动。
     * CAS 校验 revision，冲突抛 {@link DomainError.Code#CONFLICT}。</p>
     *
     * @return 更新后的 revision
     */
    public int replaceExercise(String workoutUuid, String oldExerciseName, String newExerciseName,
                               int expectedRevision) {
        if (workoutUuid == null || workoutUuid.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "日程 uuid 不能为空");
        }
        if (oldExerciseName == null || oldExerciseName.isBlank()
                || newExerciseName == null || newExerciseName.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "旧/新动作名称不能为空");
        }
        if (oldExerciseName.trim().equals(newExerciseName.trim())) {
            throw new DomainError(DomainError.Code.INVALID, "新旧动作名称相同");
        }
        if (expectedRevision < 1) {
            throw new DomainError(DomainError.Code.INVALID, "expectedRevision 必须 >= 1");
        }
        String uuid = workoutUuid.trim();
        String oldName = oldExerciseName.trim();
        String newName = newExerciseName.trim();
        LocalDate today = today();
        return Database.inTransaction(connection -> {
            PlannedWorkoutStore.ScheduledWorkout workout = PlannedWorkoutStore
                    .findByUuid(connection, uuid)
                    .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND,
                            "训练日程不存在：" + uuid));
            if (!PlannedWorkoutStore.STATE_PLANNED.equals(workout.state())) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "已完成/已跳过日程不可替换动作：" + workout.state());
            }
            if (workout.date().isBefore(today)) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "历史日程不可替换动作：" + workout.date());
            }
            PlanSnapshotCodec.WorkoutPrescription prescription = PrescriptionSupport.of(workout);
            List<PlanSnapshotCodec.ExercisePrescription> replaced = new ArrayList<>();
            boolean found = false;
            for (PlanSnapshotCodec.ExercisePrescription exercise : prescription.exercises()) {
                if (exercise.name().equals(oldName)) {
                    found = true;
                    replaced.add(new PlanSnapshotCodec.ExercisePrescription(newName,
                            exercise.muscleGroup(), exercise.exerciseType(), exercise.plannedSets()));
                } else {
                    replaced.add(exercise);
                }
            }
            if (!found) {
                throw new DomainError(DomainError.Code.NOT_FOUND,
                        "日程里没有动作：" + oldName);
            }
            PlanSnapshotCodec.WorkoutPrescription updated = new PlanSnapshotCodec.WorkoutPrescription(
                    prescription.planVersionId(), prescription.planName(), prescription.name(),
                    prescription.focus(), prescription.progressionRule(), replaced);
            String prescriptionJson = PlanSnapshotCodec.encodeWorkout(updated);
            int newRevision = PlannedWorkoutStore.updatePrescriptionJson(connection, uuid,
                    expectedRevision, prescriptionJson, updated.planVersionId());
            PlannedWorkoutStore.syncLegacyExercises(connection, uuid,
                    PrescriptionSupport.legacyExercises(replaced));
            return newRevision;
        }, "替换训练日程动作失败");
    }

    // ---------------------------------------------------------------------
    // 私有实现
    // ---------------------------------------------------------------------

    private CycleStorage.Cycle applyCycle(Connection connection, CycleDraft draft) throws SQLException {
        List<ScheduleConflict> conflicts = existingScheduleConflicts(connection, draft.planName(),
                draft.workouts());
        if (!conflicts.isEmpty()) {
            throw new DomainError(DomainError.Code.CONFLICT,
                    "周期与已有日程冲突（" + conflicts.size() + " 处）："
                            + conflicts.get(0).date() + " " + conflicts.get(0).message());
        }
        String cycleId = UUID.randomUUID().toString();
        CycleStorage.Cycle cycle = new CycleStorage.Cycle(cycleId, draft.planUuid(),
                draft.planVersionId(), draft.cycleName(), draft.weeks(), draft.startDate(), draft.focus(),
                CycleStorage.STATUS_PLANNED, null);
        cycleStorage.insert(connection, cycle);
        String progressionRule = draft.progressionRule() == null
                ? null : draft.progressionRule().name();
        for (DraftWorkout workout : draft.workouts()) {
            PlanSnapshotCodec.WorkoutPrescription prescription =
                    new PlanSnapshotCodec.WorkoutPrescription(draft.planVersionId(), draft.planName(),
                            workout.name(), workout.focus(), progressionRule, workout.exercises());
            String prescriptionJson = PlanSnapshotCodec.encodeWorkout(prescription);
            PlannedWorkoutStore.insertScheduled(connection,
                    new PlannedWorkoutStore.NewScheduledWorkout(draft.planName(), workout.date(),
                            workout.name(), workout.focus(), draft.planVersionId(), prescriptionJson,
                            PrescriptionSupport.legacyExercises(workout.exercises()),
                            PlannedWorkoutStore.STATE_PLANNED));
        }
        return cycleStorage.get(connection, cycleId)
                .orElseThrow(() -> new DomainError(DomainError.Code.INTERNAL,
                        "周期写入后未能读回：" + cycleId));
    }

    private List<PlannedWorkoutStore.ScheduledWorkout> copyWeek(Connection connection, String cycleId,
                                                                 int sourceWeekIndex, int targetWeekIndex,
                                                                 boolean overwrite) throws SQLException {
        CycleStorage.Cycle cycle = cycleStorage.get(connection, cycleId)
                .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND,
                        "训练周期不存在：" + cycleId));
        if (sourceWeekIndex < 1 || sourceWeekIndex > cycle.weeks()
                || targetWeekIndex < 1 || targetWeekIndex > cycle.weeks()) {
            throw new DomainError(DomainError.Code.INVALID,
                    "周序号必须在 1–" + cycle.weeks() + " 之间");
        }
        String planName = versionStorage.findPlanName(connection, cycle.planUuid());
        if (planName == null || planName.isBlank()) {
            throw new DomainError(DomainError.Code.NOT_FOUND,
                    "周期关联的计划不存在：" + cycle.planUuid());
        }
        LocalDate sourceStart = cycle.weekStart(sourceWeekIndex);
        LocalDate sourceEnd = cycle.weekEnd(sourceWeekIndex);
        LocalDate targetStart = cycle.weekStart(targetWeekIndex);
        LocalDate targetEnd = cycle.weekEnd(targetWeekIndex);
        List<PlannedWorkoutStore.ScheduledWorkout> sourceWorkouts =
                PlannedWorkoutStore.scheduledBetween(connection, planName, sourceStart, sourceEnd);
        if (sourceWorkouts.isEmpty()) {
            throw new DomainError(DomainError.Code.NOT_FOUND,
                    "源周没有日程：第 " + sourceWeekIndex + " 周");
        }
        List<PlannedWorkoutStore.ScheduledWorkout> existing =
                PlannedWorkoutStore.scheduledBetween(connection, planName, targetStart, targetEnd);
        if (!existing.isEmpty()) {
            if (!overwrite) {
                throw new DomainError(DomainError.Code.CONFLICT,
                        "目标周已有日程：第 " + targetWeekIndex + " 周（如需覆盖请传 overwrite=true）");
            }
            for (PlannedWorkoutStore.ScheduledWorkout workout : existing) {
                if (!PlannedWorkoutStore.STATE_PLANNED.equals(workout.state())) {
                    throw new DomainError(DomainError.Code.CONFLICT,
                            "目标周含已执行/已跳过日程，不能覆盖：" + workout.date()
                                    + " (" + workout.state() + ")");
                }
            }
            for (PlannedWorkoutStore.ScheduledWorkout workout : existing) {
                PlannedWorkoutStore.deleteScheduled(connection, workout.uuid());
            }
        }
        List<PlannedWorkoutStore.ScheduledWorkout> copied = new ArrayList<>();
        for (PlannedWorkoutStore.ScheduledWorkout source : sourceWorkouts) {
            long dayOffset = ChronoUnit.DAYS.between(sourceStart, source.date());
            LocalDate newDate = targetStart.plusDays(dayOffset);
            PlanSnapshotCodec.WorkoutPrescription sourcePrescription = PrescriptionSupport.of(source);
            PlanSnapshotCodec.WorkoutPrescription copy = new PlanSnapshotCodec.WorkoutPrescription(
                    sourcePrescription.planVersionId(), planName, sourcePrescription.name(),
                    sourcePrescription.focus(), sourcePrescription.progressionRule(),
                    sourcePrescription.exercises());
            String prescriptionJson = PlanSnapshotCodec.encodeWorkout(copy);
            String uuid = PlannedWorkoutStore.insertScheduled(connection,
                    new PlannedWorkoutStore.NewScheduledWorkout(planName, newDate, copy.name(),
                            copy.focus(), copy.planVersionId(), prescriptionJson,
                            PrescriptionSupport.legacyExercises(copy.exercises()),
                            PlannedWorkoutStore.STATE_PLANNED));
            copied.add(PlannedWorkoutStore.findByUuid(connection, uuid).orElseThrow(
                    () -> new DomainError(DomainError.Code.INTERNAL, "复制日程后未能读回：" + uuid)));
        }
        return copied;
    }

    private List<ScheduleConflict> previewConflicts(String planName,
                                                    List<DraftWorkout> workouts) {
        List<ScheduleConflict> conflicts = duplicateDateConflicts(workouts);
        if (!conflicts.isEmpty() || workouts.isEmpty()) {
            return conflicts;
        }
        LocalDate from = workouts.get(0).date();
        LocalDate to = from;
        for (DraftWorkout workout : workouts) {
            if (workout.date().isBefore(from)) {
                from = workout.date();
            }
            if (workout.date().isAfter(to)) {
                to = workout.date();
            }
        }
        try (Connection connection = Database.getConnection()) {
            conflicts.addAll(existingScheduleConflicts(connection, planName, workouts));
        } catch (SQLException e) {
            throw new storage.StorageException("预览周期冲突失败", e);
        }
        return conflicts;
    }

    private List<ScheduleConflict> existingScheduleConflicts(Connection connection, String planName,
                                                            List<DraftWorkout> workouts)
            throws SQLException {
        if (workouts.isEmpty()) {
            return new ArrayList<>();
        }
        Set<LocalDate> plannedDates = new HashSet<>();
        LocalDate from = workouts.get(0).date();
        LocalDate to = from;
        for (DraftWorkout workout : workouts) {
            plannedDates.add(workout.date());
            if (workout.date().isBefore(from)) {
                from = workout.date();
            }
            if (workout.date().isAfter(to)) {
                to = workout.date();
            }
        }
        List<ScheduleConflict> conflicts = new ArrayList<>();
        for (PlannedWorkoutStore.ScheduledWorkout existing : PlannedWorkoutStore
                .scheduledBetween(connection, planName, from, to)) {
            if (plannedDates.contains(existing.date())) {
                conflicts.add(new ScheduleConflict(ConflictKind.EXISTING_SCHEDULE, existing.date(),
                        "该日期已有日程：" + existing.name(), existing.uuid()));
            }
        }
        return conflicts;
    }

    private List<ScheduleConflict> duplicateDateConflicts(List<DraftWorkout> workouts) {
        List<ScheduleConflict> conflicts = new ArrayList<>();
        Map<LocalDate, Integer> counts = new LinkedHashMap<>();
        for (DraftWorkout workout : workouts) {
            counts.merge(workout.date(), 1, Integer::sum);
        }
        for (Map.Entry<LocalDate, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > 1) {
                conflicts.add(new ScheduleConflict(ConflictKind.DUPLICATE_DATE, entry.getKey(),
                        "同一日期被安排多次：" + entry.getKey(), null));
            }
        }
        return conflicts;
    }

    private List<ScheduleConflict> validateParameters(int weeks, LocalDate startDate,
                                                      List<Integer> weeklyPattern) {
        List<ScheduleConflict> issues = new ArrayList<>();
        if (weeks < 1) {
            issues.add(new ScheduleConflict(ConflictKind.INVALID_DATE, startDate,
                    "周期周数必须 >= 1：" + weeks, null));
        }
        if (startDate == null) {
            issues.add(new ScheduleConflict(ConflictKind.INVALID_DATE, null,
                    "周期开始日期不能为空", null));
        }
        if (weeklyPattern == null || weeklyPattern.isEmpty()) {
            issues.add(new ScheduleConflict(ConflictKind.INVALID_PATTERN, startDate,
                    "每周训练模式不能为空", null));
            return issues;
        }
        if (weeklyPattern.size() > 7) {
            issues.add(new ScheduleConflict(ConflictKind.INVALID_PATTERN, startDate,
                    "每周训练天数不能超过 7：" + weeklyPattern.size(), null));
        }
        Set<Integer> seen = new HashSet<>();
        for (Integer offset : weeklyPattern) {
            if (offset == null || offset < 0 || offset > 6) {
                issues.add(new ScheduleConflict(ConflictKind.INVALID_DATE, startDate,
                        "每周训练日偏移必须在 0–6 之间：" + offset, null));
            } else if (!seen.add(offset)) {
                issues.add(new ScheduleConflict(ConflictKind.INVALID_PATTERN, startDate,
                        "每周训练日偏移重复：" + offset, null));
            }
        }
        return issues;
    }

    private static List<DraftWorkout> buildWorkouts(String cycleName, int weeks, LocalDate startDate,
                                                    List<Integer> weeklyPattern, String focus,
                                                    List<List<PlanSnapshotCodec.ExercisePrescription>> dayExercises) {
        List<DraftWorkout> workouts = new ArrayList<>();
        for (int week = 1; week <= weeks; week++) {
            for (int dayIndex = 0; dayIndex < weeklyPattern.size(); dayIndex++) {
                LocalDate date = startDate.plusDays((long) (week - 1) * 7 + weeklyPattern.get(dayIndex));
                String workoutName = cycleName + " W" + week + "D" + (dayIndex + 1);
                List<PlanSnapshotCodec.ExercisePrescription> exercises = dayIndex < dayExercises.size()
                        ? dayExercises.get(dayIndex) : List.of();
                workouts.add(new DraftWorkout(week, dayIndex + 1, date, workoutName, focus, exercises));
            }
        }
        return workouts;
    }

    private static List<List<PlanSnapshotCodec.ExercisePrescription>> splitIntoDays(
            List<PlanSnapshotCodec.ExercisePrescription> exercises, int dayCount) {
        List<List<PlanSnapshotCodec.ExercisePrescription>> buckets = new ArrayList<>();
        for (int i = 0; i < dayCount; i++) {
            buckets.add(new ArrayList<>());
        }
        if (exercises == null || dayCount < 1) {
            return buckets;
        }
        for (int i = 0; i < exercises.size(); i++) {
            buckets.get(i % dayCount).add(exercises.get(i));
        }
        return buckets;
    }

    private static List<PlanSnapshotCodec.ExercisePrescription> planExercisePrescriptions(
            TrainingPlan plan) {
        List<PlanSnapshotCodec.ExercisePrescription> result = new ArrayList<>();
        for (model.Exercise exercise : plan.getExercises()) {
            PlanSnapshotCodec.ExercisePrescription prescription =
                    PlanSnapshotCodec.exerciseOf(plan, exercise.getName());
            if (prescription != null) {
                result.add(prescription);
            }
        }
        return result;
    }

    private static void validatePlanContent(List<PlanSnapshotCodec.ExercisePrescription> exercises,
                                             int dayCount) {
        List<ScheduleConflict> issues = planContentConflicts(exercises, dayCount);
        if (!issues.isEmpty()) {
            throw new DomainError(DomainError.Code.INVALID, issues.get(0).message());
        }
    }

    private static List<ScheduleConflict> planContentConflicts(
            List<PlanSnapshotCodec.ExercisePrescription> exercises, int dayCount) {
        if (exercises == null || exercises.isEmpty()) {
            return List.of(new ScheduleConflict(ConflictKind.INVALID_PLAN, null,
                    "计划没有动作，无法生成周期", null));
        }
        if (exercises.size() < dayCount) {
            return List.of(new ScheduleConflict(ConflictKind.INVALID_PLAN, null,
                    "计划动作数（" + exercises.size() + "）少于每周训练天数（" + dayCount
                            + "），不能凭空添加未知动作", null));
        }
        return List.of();
    }

    private ResolvedPlan resolvePlan(TrainingPlan plan) {
        String planUuid = plan.getUuid().trim();
        Optional<PlanVersion> latest = versionStorage.latest(planUuid);
        if (latest.isEmpty()) {
            Integer planId = versionStorage.findPlanId(planUuid);
            latest = Optional.of(versionStorage.publish(planId, planUuid,
                    version -> PlanSnapshotCodec.encodePlan(plan, version),
                    PlanVersionService.REASON_INITIAL, null));
        }
        PlanVersion version = latest.get();
        PlanSnapshotCodec.PlanSnapshot snapshot = PlanSnapshotCodec.decodePlan(version.snapshotJson());
        String planName = versionStorage.findPlanName(planUuid);
        if (planName == null || planName.isBlank()) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "计划不存在：" + planUuid);
        }
        return new ResolvedPlan(planUuid, planName, version.id(), snapshot);
    }

    private String resolvePlanNameForPreview(TrainingPlan plan) {
        String planUuid = plan.getUuid();
        if (planUuid != null && !planUuid.isBlank()) {
            String planName = versionStorage.findPlanName(planUuid.trim());
            if (planName != null && !planName.isBlank()) {
                return planName;
            }
        }
        return plan.getName();
    }

    private static String resolveCycleName(String name, String planName, int weeks) {
        if (name != null && !name.isBlank()) {
            return name.trim();
        }
        return planName + "-" + weeks + DEFAULT_CYCLE_SUFFIX;
    }

    private static String resolveFocus(String focus) {
        return focus == null || focus.isBlank() ? "DAY" : focus.trim();
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    /** 已解析的计划版本上下文。 */
    private record ResolvedPlan(String planUuid, String planName, String versionId,
                                PlanSnapshotCodec.PlanSnapshot snapshot) {
    }
}
