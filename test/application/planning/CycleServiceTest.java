package application.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import application.DomainError;
import intelligence.ProgressionRule;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import service.PlannedWorkoutStore.PlannedWorkout;
import service.PlannedWorkoutStore.ScheduledWorkout;
import storage.CycleStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.PlanVersionStorage;
import storage.PlanVersionStorage.PlanVersion;
import util.StoragePaths;

/**
 * {@link CycleService} 集成测试（M2 TR-01）：8 周日历、冲突预览、复制周、移动日、替换动作、版本关联。
 */
class CycleServiceTest {

    private static final ProgressionRule RULE = ProgressionRule.DOUBLE_PROGRESSION;

    @TempDir
    Path tempDir;

    private DatabaseTrainingPlanStorage planStorage;
    private CycleService cycleService;
    private PlanVersionStorage versionStorage;
    private LocalDate today;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        planStorage = new DatabaseTrainingPlanStorage();
        cycleService = new CycleService();
        versionStorage = new PlanVersionStorage();
        today = LocalDate.now();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static TrainingSet set(double weight, int reps, Double rpe, Double rir) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setRestSeconds(90);
        if (rpe != null) {
            set.setRpe(rpe);
        }
        if (rir != null) {
            set.setRir(rir);
        }
        return set;
    }

    /** 三个动作的计划：卧推(3 组)/深蹲(1 组)/划船(1 组)，3 天/周时恰好每天一个动作。 */
    private TrainingPlan createThreeExercisePlan(String name) {
        TrainingPlan plan = new TrainingPlan(name);
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("划船", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        plan.setPlannedSets("卧推", List.of(set(60.5, 8, 8.0, 2.0), set(60.5, 8, 8.0, 2.0),
                set(60.5, 8, null, null)));
        plan.setPlannedSets("深蹲", List.of(set(100.0, 5, 8.5, 1.0)));
        plan.setPlannedSets("划船", List.of(set(50.0, 10, null, null)));
        planStorage.savePlanDefinition(plan);
        return plan;
    }

    private static PlanSnapshotCodec.WorkoutPrescription decode(ScheduledWorkout workout) {
        return PlanSnapshotCodec.decodeWorkout(workout.prescriptionJson());
    }

    private static ScheduledWorkout find(String uuid) {
        return PlannedWorkoutStore.findByUuid(uuid).orElseThrow();
    }

    @Test
    @DisplayName("8 周 × 每周 3 天 = 24 个具体日期，无重复/跳过，处方保留组次重量 RPE/RIR")
    void createsEightWeekCycleWithExactDatesAndPrescriptions() {
        TrainingPlan plan = createThreeExercisePlan("八周计划");
        LocalDate start = LocalDate.of(2026, 12, 1);
        CycleStorage.Cycle cycle = cycleService.createCycle(plan, "8周增肌", 8, start, 3, "增肌", RULE);

        assertEquals(8, cycle.weeks());
        assertEquals(plan.getUuid(), cycle.planUuid());
        assertEquals(CycleStorage.STATUS_PLANNED, cycle.status());
        PlanVersion currentVersion = new PlanVersionService().currentVersion(plan).orElseThrow();
        assertEquals(currentVersion.id(), cycle.planVersionId());

        List<ScheduledWorkout> workouts = PlannedWorkoutStore.loadScheduled(plan.getName());
        assertEquals(24, workouts.size());
        List<LocalDate> expectedDates = new ArrayList<>();
        for (int week = 1; week <= 8; week++) {
            for (int offset : List.of(0, 2, 4)) {
                expectedDates.add(start.plusDays((long) (week - 1) * 7 + offset));
            }
        }
        assertEquals(expectedDates, workouts.stream().map(ScheduledWorkout::date).toList());
        assertEquals(24, new HashSet<>(workouts.stream().map(ScheduledWorkout::date).toList()).size(),
                "24 个日期不能重复");
        Set<String> uuids = new HashSet<>();
        for (ScheduledWorkout workout : workouts) {
            assertNotNull(workout.uuid());
            assertTrue(uuids.add(workout.uuid()), "uuid 必须唯一");
            assertEquals(PlannedWorkoutStore.STATE_PLANNED, workout.state());
            assertEquals(1, workout.revision());
            assertEquals(cycle.planVersionId(), workout.planVersionId());
            assertNotNull(workout.prescriptionJson());
        }

        PlanSnapshotCodec.WorkoutPrescription week1Day1 = decode(workouts.get(0));
        assertEquals("8周增肌 W1D1", week1Day1.name());
        assertEquals(RULE.name(), week1Day1.progressionRule());
        assertEquals(1, week1Day1.exercises().size(), "3 个动作按 3 天轮转，每天 1 个");
        PlanSnapshotCodec.ExercisePrescription bench = week1Day1.exercises().get(0);
        assertEquals("卧推", bench.name());
        assertEquals("CHEST", bench.muscleGroup());
        assertEquals("WEIGHTED", bench.exerciseType());
        assertEquals(3, bench.plannedSets().size());
        assertEquals(60.5, bench.plannedSets().get(0).weightKg(), 1e-9);
        assertEquals(8, bench.plannedSets().get(0).reps().intValue());
        assertEquals(8.0, bench.plannedSets().get(0).rpe(), 1e-9);
        assertEquals(2.0, bench.plannedSets().get(0).rir(), 1e-9);
        assertEquals(90, bench.plannedSets().get(0).restSeconds().intValue());
        assertNull(bench.plannedSets().get(2).rpe(), "未记录 RPE 必须保真为 null");
        assertEquals("深蹲", decode(workouts.get(1)).exercises().get(0).name());
        assertEquals("划船", decode(workouts.get(2)).exercises().get(0).name());
        assertEquals("8周增肌 W2D1", workouts.get(3).name());

        assertEquals(24, PlannedWorkoutStore.load(plan.getName()).size(),
                "旧页面读取路径应能看到全部新日程");
    }

    @Test
    @DisplayName("周期与已有日程冲突时拒绝创建，不部分写入")
    void rejectsOverlappingCycleWithoutPartialWrite() {
        TrainingPlan plan = createThreeExercisePlan("冲突计划");
        LocalDate start = today.plusDays(1);
        cycleService.createCycle(plan, "第一周期", 2, start, 3, "增肌", RULE);

        DomainError conflict = assertThrows(DomainError.class,
                () -> cycleService.createCycle(plan, "重复周期", 2, start, 3, "增肌", RULE));
        assertEquals(DomainError.Code.CONFLICT, conflict.getCode());
        assertEquals(1, new CycleStorage().list(plan.getUuid()).size(), "冲突时不能写入第二个周期");
        assertEquals(6, PlannedWorkoutStore.loadScheduled(plan.getName()).size());
    }

    @Test
    @DisplayName("冲突预览：区间内已有日程/非法日期返回冲突列表且不写入")
    void previewsConflictsWithoutWriting() {
        TrainingPlan plan = createThreeExercisePlan("预览计划");
        LocalDate start = today.plusDays(1);
        cycleService.createCycle(plan, "预览周期", 2, start, 3, "增肌", RULE);

        List<CycleService.ScheduleConflict> conflicts = cycleService.previewConflicts(plan, "预览周期", 2,
                start, 3, "增肌", RULE);
        assertEquals(6, conflicts.size());
        for (CycleService.ScheduleConflict conflict : conflicts) {
            assertEquals(CycleService.ConflictKind.EXISTING_SCHEDULE, conflict.kind());
            assertNotNull(conflict.existingWorkoutUuid());
        }

        List<CycleService.ScheduleConflict> nullStart = cycleService.previewConflicts(plan, "预览周期", 2,
                null, 3, "增肌", RULE);
        assertEquals(CycleService.ConflictKind.INVALID_DATE, nullStart.get(0).kind());
        List<CycleService.ScheduleConflict> zeroWeeks = cycleService.previewConflicts(plan, "预览周期", 0,
                start, 3, "增肌", RULE);
        assertEquals(CycleService.ConflictKind.INVALID_DATE, zeroWeeks.get(0).kind());
        List<CycleService.ScheduleConflict> emptyPattern = cycleService.previewConflicts(plan, "预览周期", 2,
                start, List.of(), "增肌", RULE);
        assertEquals(CycleService.ConflictKind.INVALID_PATTERN, emptyPattern.get(0).kind());
        List<CycleService.ScheduleConflict> duplicatePattern = cycleService.previewConflicts(plan, "预览周期",
                2, start, List.of(0, 0), "增肌", RULE);
        assertEquals(CycleService.ConflictKind.INVALID_PATTERN, duplicatePattern.get(0).kind());
        List<CycleService.ScheduleConflict> outOfRange = cycleService.previewConflicts(plan, "预览周期", 2,
                start, List.of(0, 7), "增肌", RULE);
        assertEquals(CycleService.ConflictKind.INVALID_DATE, outOfRange.get(0).kind());

        // 预览不产生任何写入
        assertEquals(1, new CycleStorage().list(plan.getUuid()).size());
        assertEquals(6, PlannedWorkoutStore.loadScheduled(plan.getName()).size());

        // 空白区间预览返回空冲突列表
        List<CycleService.ScheduleConflict> free = cycleService.previewConflicts(plan, "预览周期", 2,
                today.plusDays(100), 3, "增肌", RULE);
        assertTrue(free.isEmpty());
    }

    @Test
    @DisplayName("复制周：深拷贝处方，源周/目标周互不影响；目标周已有内容默认拒绝")
    void copiesWeekAsDeepCopy() {
        TrainingPlan plan = createThreeExercisePlan("复制计划");
        LocalDate start = today.plusDays(1);
        CycleStorage.Cycle cycle = cycleService.createCycle(plan, "复制周期", 4, start, 3, "增肌", RULE);
        List<ScheduledWorkout> before = PlannedWorkoutStore.loadScheduled(plan.getName());
        assertEquals(12, before.size());
        ScheduledWorkout week1Day1 = before.get(0);
        ScheduledWorkout week1Day2 = before.get(1);
        List<LocalDate> week4Dates = before.subList(9, 12).stream().map(ScheduledWorkout::date).toList();

        DomainError conflict = assertThrows(DomainError.class,
                () -> cycleService.copyWeek(cycle.id(), 1, 4));
        assertEquals(DomainError.Code.CONFLICT, conflict.getCode());
        assertEquals(12, PlannedWorkoutStore.loadScheduled(plan.getName()).size());

        List<ScheduledWorkout> copied = cycleService.copyWeek(cycle.id(), 1, 4, true);
        assertEquals(3, copied.size());
        assertEquals(12, PlannedWorkoutStore.loadScheduled(plan.getName()).size());
        assertEquals(week4Dates, copied.stream().map(ScheduledWorkout::date).toList());
        assertEquals(PlannedWorkoutStore.STATE_PLANNED, copied.get(0).state());
        assertEquals(1, copied.get(0).revision());
        assertNotEquals(week1Day1.uuid(), copied.get(0).uuid(), "复制必须生成新 uuid");
        assertEquals("卧推", decode(copied.get(0)).exercises().get(0).name());
        assertEquals("深蹲", decode(copied.get(1)).exercises().get(0).name());

        // 改源周：目标周不受影响
        assertEquals(2, cycleService.replaceExercise(week1Day1.uuid(), "卧推", "上斜卧推", 1));
        assertEquals("上斜卧推", decode(find(week1Day1.uuid())).exercises().get(0).name());
        assertEquals("卧推", decode(find(copied.get(0).uuid())).exercises().get(0).name(),
                "修改源周处方的动作不得影响复制出的目标周");

        // 改目标周：源周不受影响
        assertEquals(2, cycleService.replaceExercise(copied.get(1).uuid(), "深蹲", "腿举", 1));
        assertEquals("腿举", decode(find(copied.get(1).uuid())).exercises().get(0).name());
        assertEquals("深蹲", decode(find(week1Day2.uuid())).exercises().get(0).name(),
                "修改目标周处方不得影响源周");
    }

    @Test
    @DisplayName("移动训练日：处方内容不变、日期变、revision+1；旧 revision 抛 CONFLICT 且不改数据")
    void movesWorkoutPreservingPrescription() {
        TrainingPlan plan = createThreeExercisePlan("移动计划");
        LocalDate start = today.plusDays(7);
        cycleService.createCycle(plan, "移动周期", 2, start, 1, "增肌", RULE);
        List<ScheduledWorkout> workouts = PlannedWorkoutStore.loadScheduled(plan.getName());
        assertEquals(2, workouts.size());
        ScheduledWorkout first = workouts.get(0);
        ScheduledWorkout second = workouts.get(1);
        String originalPrescription = first.prescriptionJson();
        LocalDate newDate = today.plusDays(2);

        ScheduledWorkout moved = cycleService.moveWorkout(first.uuid(), newDate, 1);
        assertEquals(newDate, moved.date());
        assertEquals(2, moved.revision());
        assertEquals(originalPrescription, moved.prescriptionJson(), "移动只改日期，处方内容必须原样保留");
        assertEquals(PlannedWorkoutStore.STATE_PLANNED, moved.state());

        DomainError stale = assertThrows(DomainError.class,
                () -> cycleService.moveWorkout(first.uuid(), today.plusDays(3), 1));
        assertEquals(DomainError.Code.CONFLICT, stale.getCode());
        ScheduledWorkout unchanged = find(first.uuid());
        assertEquals(newDate, unchanged.date(), "CAS 冲突不得改日期");
        assertEquals(2, unchanged.revision());
        assertEquals(originalPrescription, unchanged.prescriptionJson());

        DomainError occupied = assertThrows(DomainError.class,
                () -> cycleService.moveWorkout(first.uuid(), second.date(), 2));
        assertEquals(DomainError.Code.CONFLICT, occupied.getCode());

        PlannedWorkoutStore.updateState(second.uuid(), PlannedWorkoutStore.STATE_PLANNED,
                PlannedWorkoutStore.STATE_COMPLETED, 1);
        DomainError completed = assertThrows(DomainError.class,
                () -> cycleService.moveWorkout(second.uuid(), today.plusDays(20), 2));
        assertEquals(DomainError.Code.CONFLICT, completed.getCode());

        assertEquals(2, cycleService.moveWorkout(first.uuid(), newDate, 2).revision(),
                "移动到同一日期应幂等，不递增 revision");
        DomainError notFound = assertThrows(DomainError.class,
                () -> cycleService.moveWorkout("missing-uuid", today.plusDays(5), 1));
        assertEquals(DomainError.Code.NOT_FOUND, notFound.getCode());
    }

    @Test
    @DisplayName("替换动作：只改未来日程、保留组数/次数/重量/RPE/RIR；历史与已完成不动")
    void replacesExerciseOnlyInFutureSchedules() {
        TrainingPlan plan = new TrainingPlan("替换计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.setPlannedSets("卧推", List.of(set(60.5, 8, 8.0, 2.0), set(60.5, 8, null, null)));
        planStorage.savePlanDefinition(plan);
        LocalDate start = today.minusDays(14);
        cycleService.createCycle(plan, "替换周期", 4, start, List.of(0), "增肌", RULE);
        List<ScheduledWorkout> workouts = PlannedWorkoutStore.loadScheduled(plan.getName());
        assertEquals(List.of(today.minusDays(14), today.minusDays(7), today, today.plusDays(7)),
                workouts.stream().map(ScheduledWorkout::date).toList());
        ScheduledWorkout past = workouts.get(0);
        ScheduledWorkout currentDay = workouts.get(2);
        ScheduledWorkout future = workouts.get(3);

        int newRevision = cycleService.replaceExercise(future.uuid(), "卧推", "上斜卧推", 1);
        assertEquals(2, newRevision);
        ScheduledWorkout updated = find(future.uuid());
        PlanSnapshotCodec.WorkoutPrescription prescription = decode(updated);
        assertEquals(1, prescription.exercises().size());
        PlanSnapshotCodec.ExercisePrescription replaced = prescription.exercises().get(0);
        assertEquals("上斜卧推", replaced.name());
        assertEquals("CHEST", replaced.muscleGroup());
        assertEquals(2, replaced.plannedSets().size(), "替换动作不得改变组数");
        assertEquals(60.5, replaced.plannedSets().get(0).weightKg(), 1e-9);
        assertEquals(8, replaced.plannedSets().get(0).reps().intValue());
        assertEquals(8.0, replaced.plannedSets().get(0).rpe(), 1e-9);
        assertEquals(2.0, replaced.plannedSets().get(0).rir(), 1e-9);
        assertNull(replaced.plannedSets().get(1).rpe(), "第二组 RPE null 必须保真");
        assertEquals(2, updated.revision());

        List<PlannedWorkout> legacy = PlannedWorkoutStore.load(plan.getName());
        assertTrue(legacy.stream().anyMatch(workout -> workout.date().equals(future.date())
                && workout.exercises().get(0).name().equals("上斜卧推")),
                "旧动作表镜像也要同步新动作名");

        // 历史日程：内容不变且拒绝替换
        assertEquals("卧推", decode(find(past.uuid())).exercises().get(0).name());
        DomainError history = assertThrows(DomainError.class,
                () -> cycleService.replaceExercise(past.uuid(), "卧推", "x", 1));
        assertEquals(DomainError.Code.CONFLICT, history.getCode());

        // 旧 revision 冲突
        DomainError stale = assertThrows(DomainError.class,
                () -> cycleService.replaceExercise(future.uuid(), "上斜卧推", "x", 1));
        assertEquals(DomainError.Code.CONFLICT, stale.getCode());
        assertEquals("上斜卧推", decode(find(future.uuid())).exercises().get(0).name(),
                "CAS 冲突不得改动数据");

        DomainError missing = assertThrows(DomainError.class,
                () -> cycleService.replaceExercise(future.uuid(), "不存在的动作", "x", 2));
        assertEquals(DomainError.Code.NOT_FOUND, missing.getCode());
        DomainError sameName = assertThrows(DomainError.class,
                () -> cycleService.replaceExercise(future.uuid(), "上斜卧推", "上斜卧推", 2));
        assertEquals(DomainError.Code.INVALID, sameName.getCode());
        DomainError notFound = assertThrows(DomainError.class,
                () -> cycleService.replaceExercise("missing-uuid", "a", "b", 1));
        assertEquals(DomainError.Code.NOT_FOUND, notFound.getCode());

        // 已完成日程即使日期是今天也不可替换
        PlannedWorkoutStore.updateState(currentDay.uuid(), PlannedWorkoutStore.STATE_PLANNED,
                PlannedWorkoutStore.STATE_COMPLETED, 1);
        DomainError completed = assertThrows(DomainError.class,
                () -> cycleService.replaceExercise(currentDay.uuid(), "卧推", "x", 2));
        assertEquals(DomainError.Code.CONFLICT, completed.getCode());
    }

    @Test
    @DisplayName("首次创建周期自动发布 v1；draft 只发布版本、不写周期/日程")
    void publishesInitialVersionWhenMissing() {
        TrainingPlan plan = createThreeExercisePlan("新计划");
        PlanVersionService versionService = new PlanVersionService();
        assertEquals(Optional.empty(), versionService.currentVersion(plan));

        LocalDate start = today.plusDays(1);
        CycleService.CycleDraft draft = cycleService.draft(plan, "草稿周期", 2, start, 3, "增肌", RULE);
        PlanVersion v1 = versionService.currentVersion(plan).orElseThrow();
        assertEquals(1, v1.version());
        assertEquals("INITIAL_PUBLISH", versionStorage.getVersion(v1.id()).orElseThrow().reason());
        assertEquals(v1.id(), draft.planVersionId());
        assertEquals(6, draft.workouts().size());
        assertEquals(1, draft.workouts().get(0).weekIndex());
        assertEquals(1, draft.workouts().get(0).dayIndex());
        assertEquals(start, draft.workouts().get(0).date());
        assertTrue(new CycleStorage().list(plan.getUuid()).isEmpty(), "draft 不得写周期");
        assertTrue(PlannedWorkoutStore.loadScheduled(plan.getName()).isEmpty(), "draft 不得写日程");

        CycleStorage.Cycle cycle = cycleService.applyCycle(draft);
        assertEquals(v1.id(), cycle.planVersionId());
        assertEquals(6, PlannedWorkoutStore.loadScheduled(plan.getName()).size());
        List<ScheduledWorkout> cycleSchedule = cycleService.scheduleOf(cycle.id());
        assertEquals(6, cycleSchedule.size());
        assertEquals(6, cycleService.futureScheduleOf(cycle.id(), today.plusDays(1)).size());
        PlannedWorkoutStore.updateState(cycleSchedule.get(0).uuid(), PlannedWorkoutStore.STATE_PLANNED,
                PlannedWorkoutStore.STATE_COMPLETED, 1);
        assertEquals(6, cycleService.scheduleOf(cycle.id()).size(), "周期日程视图包含已完成日程");
        assertEquals(5, cycleService.futureScheduleOf(cycle.id(), today.plusDays(1)).size(),
                "未来日程视图不包含已完成日程");
        DomainError missingCycle = assertThrows(DomainError.class,
                () -> cycleService.scheduleOf("missing-cycle"));
        assertEquals(DomainError.Code.NOT_FOUND, missingCycle.getCode());
    }

    @Test
    @DisplayName("计划无动作或动作少于每周天数：draft 抛 INVALID，preview 返回 INVALID_PLAN 且不写入")
    void rejectsPlansWithoutEnoughExercises() {
        TrainingPlan emptyPlan = new TrainingPlan("空计划");
        planStorage.savePlanDefinition(emptyPlan);
        DomainError invalid = assertThrows(DomainError.class,
                () -> cycleService.draft(emptyPlan, "空周期", 2, today.plusDays(1), 3, "增肌", RULE));
        assertEquals(DomainError.Code.INVALID, invalid.getCode());
        List<CycleService.ScheduleConflict> emptyConflicts = cycleService.previewConflicts(emptyPlan,
                "空周期", 2, today.plusDays(1), 3, "增肌", RULE);
        assertEquals(1, emptyConflicts.size());
        assertEquals(CycleService.ConflictKind.INVALID_PLAN, emptyConflicts.get(0).kind());
        assertTrue(new PlanVersionService().currentVersion(emptyPlan).isEmpty(),
                "无效计划不应因为生成失败而被发布版本");

        TrainingPlan singleExercise = new TrainingPlan("单动作计划");
        singleExercise.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        singleExercise.setPlannedSets("卧推", List.of(set(60.0, 8, 8.0, 2.0)));
        planStorage.savePlanDefinition(singleExercise);
        List<CycleService.ScheduleConflict> tooFew = cycleService.previewConflicts(singleExercise,
                "单动作周期", 2, today.plusDays(1), 3, "增肌", RULE);
        assertEquals(1, tooFew.size());
        assertEquals(CycleService.ConflictKind.INVALID_PLAN, tooFew.get(0).kind());
        assertTrue(new CycleStorage().list(emptyPlan.getUuid()).isEmpty(), "无效计划不得写周期");
        assertTrue(PlannedWorkoutStore.loadScheduled(emptyPlan.getName()).isEmpty(),
                "无效计划不得写日程");
    }

    @Test
    @DisplayName("weeklyPattern 默认值：1/3/7 天的偏移合法且不重复")
    void defaultWeeklyPatternsAreValid() {
        assertEquals(List.of(0), CycleService.defaultWeeklyPattern(1));
        assertEquals(List.of(0, 2, 4), CycleService.defaultWeeklyPattern(3));
        assertEquals(7, CycleService.defaultWeeklyPattern(7).size());
        assertEquals(7, new HashSet<>(CycleService.defaultWeeklyPattern(7)).size());
        DomainError invalid = assertThrows(DomainError.class, () -> CycleService.defaultWeeklyPattern(0));
        assertEquals(DomainError.Code.INVALID, invalid.getCode());
        assertThrows(DomainError.class, () -> CycleService.defaultWeeklyPattern(8));
    }
}
