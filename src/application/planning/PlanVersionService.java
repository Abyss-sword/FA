package application.planning;

import application.DomainError;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import storage.Database;
import storage.PlanVersionStorage;
import storage.PlanVersionStorage.PlanVersion;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 计划版本服务（M2 TR-01）：把训练计划发布为不可变快照，并只对「未来未执行」的日程应用新版本。
 *
 * <p>契约：</p>
 * <ul>
 *   <li>{@link #publishCurrent(TrainingPlan, String)}：为当前计划内容追加一个新版本（vN+1），
 *       旧版本永不被改写；</li>
 *   <li>{@link #currentVersion(TrainingPlan)} / {@link #currentVersion(String)}：当前最新版本；</li>
 *   <li>{@link #applyFutureOnly(String, String, LocalDate)}：把 fromDate 起、仍为 PLANNED 的日程
 *       处方更新到新版本；历史日期、已完成/已跳过日程、以及当天已有 COMPLETED 训练的日程都不动。</li>
 * </ul>
 *
 * <p>「计划快照」与「训练记录」互不覆盖：已完成训练继续引用它当时的处方语义，
 * 新版本只影响尚未执行的训练日。</p>
 */
public final class PlanVersionService {

    /** 首次为尚无版本的计划发布快照时的原因。 */
    public static final String REASON_INITIAL = "INITIAL_PUBLISH";

    private final PlanVersionStorage versionStorage;

    public PlanVersionService() {
        this(new PlanVersionStorage());
    }

    public PlanVersionService(PlanVersionStorage versionStorage) {
        if (versionStorage == null) {
            throw new DomainError(DomainError.Code.INVALID, "versionStorage 不能为 null");
        }
        this.versionStorage = versionStorage;
    }

    /**
     * 发布当前计划内容为新版本。
     *
     * <p>计划必须已经持久化（{@code plan.getUuid()} 非空），否则无法把版本关联到计划；
     * 版本号与快照 JSON 的 version 字段由存储层在同一事务里确定。</p>
     *
     * @param plan   训练计划（uuid 必须已由存储层回写）
     * @param reason 发布原因（可空，空时用 {@link PlanVersionStorage#REASON_MANUAL}）
     * @return 新发布的不可变版本
     */
    public PlanVersion publishCurrent(TrainingPlan plan, String reason) {
        if (plan == null) {
            throw new DomainError(DomainError.Code.INVALID, "训练计划不能为空");
        }
        String planUuid = plan.getUuid();
        if (planUuid == null || planUuid.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID,
                    "计划尚未持久化（uuid 为空），不能发布版本；请先保存计划");
        }
        Integer planId = versionStorage.findPlanId(planUuid);
        String normalizedReason = reason == null || reason.isBlank()
                ? PlanVersionStorage.REASON_MANUAL : reason.trim();
        return versionStorage.publish(planId, planUuid.trim(),
                version -> PlanSnapshotCodec.encodePlan(plan, version), normalizedReason, null);
    }

    /** 当前最新版本；计划为空或未持久化时返回 empty。 */
    public Optional<PlanVersion> currentVersion(TrainingPlan plan) {
        if (plan == null) {
            return Optional.empty();
        }
        return currentVersion(plan.getUuid());
    }

    /** 按计划 uuid 取当前最新版本；不存在返回 empty。 */
    public Optional<PlanVersion> currentVersion(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            return Optional.empty();
        }
        return versionStorage.latest(planUuid.trim());
    }

    /** 列出计划的全部版本（v1 起，按版本号升序）。 */
    public List<PlanVersion> listVersions(String planUuid) {
        return versionStorage.listVersions(planUuid);
    }

    /**
     * 把指定版本应用到 fromDate 起、尚未执行的日程。
     *
     * <p>只更新同时满足以下条件的 planned_workout：</p>
     * <ul>
     *   <li>属于该计划（plan_name 由 plan_uuid 解析）；</li>
     *   <li>{@code workout_date >= fromDate}（含 fromDate）；</li>
     *   <li>{@code state = PLANNED}；</li>
     *   <li>当天没有已完成的训练会话（training_session.status = COMPLETED）。</li>
     * </ul>
     *
     * <p>更新方式：用新版本快照里同名动作的处方替换日程处方（新版本已删掉的动作不再出现在日程里），
     * 并把 plan_version_id 指向新版本、revision + 1。历史日程（早于 fromDate）与已完成训练不会被修改。</p>
     *
     * @param planUuid  计划稳定 uuid
     * @param versionId 要应用的版本 id
     * @param fromDate  应用起点（含）；来自今天/未来
     * @return 实际更新的日程数量
     */
    public int applyFutureOnly(String planUuid, String versionId, LocalDate fromDate) {
        if (planUuid == null || planUuid.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "计划 uuid 不能为空");
        }
        if (versionId == null || versionId.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "计划版本 id 不能为空");
        }
        if (fromDate == null) {
            throw new DomainError(DomainError.Code.INVALID, "应用起始日期不能为空");
        }
        PlanVersion version = versionStorage.getVersion(versionId.trim())
                .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND,
                        "计划版本不存在：" + versionId));
        String trimmedPlanUuid = planUuid.trim();
        if (!trimmedPlanUuid.equals(version.planUuid())) {
            throw new DomainError(DomainError.Code.INVALID, "计划版本不属于该计划：" + versionId);
        }
        PlanSnapshotCodec.PlanSnapshot snapshot = PlanSnapshotCodec.decodePlan(version.snapshotJson());
        return Database.inTransaction(connection -> applyFutureOnly(connection, trimmedPlanUuid, version,
                snapshot, fromDate), "应用计划版本到未来日程失败");
    }

    private int applyFutureOnly(Connection connection, String planUuid, PlanVersion version,
                                PlanSnapshotCodec.PlanSnapshot snapshot, LocalDate fromDate)
            throws SQLException {
        String planName = versionStorage.findPlanName(connection, planUuid);
        if (planName == null) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "计划不存在：" + planUuid);
        }
        List<PlannedWorkoutStore.ScheduledWorkout> targets =
                PlannedWorkoutStore.futureOnOrAfter(connection, planName, fromDate);
        int affected = 0;
        for (PlannedWorkoutStore.ScheduledWorkout workout : targets) {
            if (workout.uuid() == null || workout.uuid().isBlank()) {
                // 旧行未回填 uuid 时无法做 revision CAS；跳过而不是误改（v8 迁移/触发器保证常态不为空）
                continue;
            }
            if (hasCompletedSession(connection, planName, workout.date())) {
                continue;
            }
            PlanSnapshotCodec.WorkoutPrescription current = PrescriptionSupport.of(workout);
            List<PlanSnapshotCodec.ExercisePrescription> updatedExercises = new ArrayList<>();
            for (PlanSnapshotCodec.ExercisePrescription existing : current.exercises()) {
                PlanSnapshotCodec.ExercisePrescription fromNewVersion =
                        PlanSnapshotCodec.findExercise(snapshot, existing.name());
                if (fromNewVersion != null) {
                    updatedExercises.add(fromNewVersion);
                }
            }
            PlanSnapshotCodec.WorkoutPrescription updated = new PlanSnapshotCodec.WorkoutPrescription(
                    version.id(), planName, current.name(), current.focus(), current.progressionRule(),
                    updatedExercises);
            String prescriptionJson = PlanSnapshotCodec.encodeWorkout(updated);
            PlannedWorkoutStore.updatePrescriptionJson(connection, workout.uuid(), workout.revision(),
                    prescriptionJson, version.id());
            PlannedWorkoutStore.syncLegacyExercises(connection, workout.uuid(),
                    PrescriptionSupport.legacyExercises(updatedExercises));
            affected++;
        }
        return affected;
    }

    /** 该计划当天是否已有完成的训练会话（已完成训练不可被新处方覆盖）。 */
    private static boolean hasCompletedSession(Connection connection, String planName, LocalDate date)
            throws SQLException {
        String sql = "SELECT COUNT(*) FROM training_session s "
                + "JOIN training_plan p ON p.id = s.plan_id "
                + "WHERE p.name = ? AND s.training_date = ? AND s.status = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, planName);
            statement.setDate(2, java.sql.Date.valueOf(date));
            statement.setString(3, model.TrainingSession.STATUS_COMPLETED);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }
}
