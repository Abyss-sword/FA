package application.workout;

import service.PlannedWorkoutStore;

import java.time.LocalDate;

/**
 * 一次训练启动所需的完整来源上下文。
 *
 * <p>生产入口必须把「用户实际选中的日程对象」原样带进训练工作区，而不是只传 UUID 再按
 * 日期/名称回查：日程 UUID、revision、处方与计划日期必须来自同一个对象，实际训练日期
 * 单独传入。自由训练没有日程对象，来源字段保持为空。</p>
 *
 * <p>草稿键由来源决定：同一计划下不同日程（含同日多条日程）以及自由训练互不串草稿；
 * revision 参与键，日程被修改后不会把旧处方草稿恢复到新 revision 上。</p>
 *
 * @param planName          计划名称
 * @param scheduledWorkout  用户实际选中的日程；自由训练为 null
 * @param trainingDate      实际训练日期（保存到 training_session.training_date）
 */
public record WorkoutLaunchContext(String planName,
                                   PlannedWorkoutStore.ScheduledWorkout scheduledWorkout,
                                   LocalDate trainingDate) {

    public WorkoutLaunchContext {
        if (planName == null || planName.isBlank()) {
            throw new IllegalArgumentException("计划名称不能为空");
        }
        planName = planName.trim();
        trainingDate = trainingDate == null ? LocalDate.now() : trainingDate;
        if (scheduledWorkout != null) {
            if (scheduledWorkout.uuid() == null || scheduledWorkout.uuid().isBlank()) {
                throw new IllegalArgumentException("日程 UUID 不能为空");
            }
            if (scheduledWorkout.date() == null) {
                throw new IllegalArgumentException("日程计划日期不能为空");
            }
            if (!planName.equals(scheduledWorkout.planName())) {
                throw new IllegalArgumentException("日程不属于当前计划：" + scheduledWorkout.planName());
            }
        }
    }

    /** 自由训练：没有日程来源，不读取任何当日/未来处方。 */
    public static WorkoutLaunchContext free(String planName, LocalDate trainingDate) {
        return new WorkoutLaunchContext(planName, null, trainingDate);
    }

    /** 从用户实际选中的日程开始训练；计划日期取自该对象，实际日期单独给出。 */
    public static WorkoutLaunchContext scheduled(PlannedWorkoutStore.ScheduledWorkout workout,
                                                 LocalDate trainingDate) {
        if (workout == null) {
            throw new IllegalArgumentException("日程不能为空");
        }
        return new WorkoutLaunchContext(workout.planName(), workout, trainingDate);
    }

    /** 是否为日程训练。 */
    public boolean fromSchedule() {
        return scheduledWorkout != null;
    }

    /** 计划日期（日程日期）；自由训练为 null。 */
    public LocalDate plannedDate() {
        return scheduledWorkout == null ? null : scheduledWorkout.date();
    }

    /** 来源日程 UUID；自由训练为 null。 */
    public String sourceWorkoutUuid() {
        return scheduledWorkout == null ? null : scheduledWorkout.uuid();
    }

    /** 来源日程处方 revision；自由训练为 0。 */
    public int sourcePrescriptionRevision() {
        return scheduledWorkout == null ? 0 : scheduledWorkout.revision();
    }

    /** 训练来源类型：SCHEDULED / FREE。 */
    public String sourceKind() {
        return fromSchedule() ? "SCHEDULED" : "FREE";
    }

    /** 草案键：来源 + 实际训练日期；不同日程/不同 revision/自由训练互不覆盖。 */
    public String draftKey() {
        return draftKey(planName, scheduledWorkout, trainingDate);
    }

    /** 旧版（3.3 之前）按「计划 + 日期」的草稿键；只用于兼容读取旧草稿。 */
    public static String legacyDraftKey(String planName, LocalDate date) {
        String safe = safePlan(planName);
        LocalDate day = date == null ? LocalDate.now() : date;
        return "focus:" + safe + ":" + day;
    }

    /** 当前来源的草稿键。 */
    public static String draftKey(String planName, PlannedWorkoutStore.ScheduledWorkout workout,
                                  LocalDate trainingDate) {
        String safe = safePlan(planName);
        LocalDate day = trainingDate == null ? LocalDate.now() : trainingDate;
        if (workout == null) {
            return "focus:" + safe + ":free:" + day;
        }
        return "focus:" + safe + ":scheduled:" + workout.uuid().trim()
                + ":r" + workout.revision() + ":" + day;
    }

    private static String safePlan(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        return safe.replaceAll("[\\\\/:*?\"<>|]", "_");
    }
}