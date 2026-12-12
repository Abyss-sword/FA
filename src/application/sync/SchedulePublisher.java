package application.sync;

import application.planning.PlanSnapshotCodec;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import service.PlannedWorkoutStore;
import storage.Database;
import storage.ExerciseStorage;
import storage.StorageException;

/**
 * 从 {@link PlannedWorkoutStore} 读取可发布日程，生成严格确定性的 SCHEDULE 记录。
 *
 * <p>确定性保证：</p>
 * <ul>
 *   <li>只读取日程行自身字段与处方 JSON，不包含“本次发布时刻/设备/随机数”；</li>
 *   <li>动作顺序、组顺序、字段顺序固定；</li>
 *   <li>{@code publishedAt} 只在计划版本有稳定 createdAt 时输出，否则为 {@code null}；</li>
 *   <li>同一 workoutUuid + revision 重复构建得到完全相同的明文与 payload 哈希。</li>
 * </ul>
 *
 * <p>窗口默认 today-7 .. today+28（契约 §7）。动作 ID 使用桌面动作库稳定字符串 ID；
 * 无法解析时为 {@code null}，PWA 仍可按名称展示。</p>
 */
public final class SchedulePublisher {

    public static final int DEFAULT_WINDOW_BEFORE_DAYS = 7;
    public static final int DEFAULT_WINDOW_AFTER_DAYS = 28;
    public static final String ENTITY_TYPE = "SCHEDULE";

    /** 一条待上传记录。 */
    public record PublishRecord(String entityId, int revision, String plaintext, String payload,
                                String payloadSha256) {
    }

    /** 构建结果：按日期+UUID 稳定排序。 */
    public record PublishBatch(List<PublishRecord> records) {
        public PublishBatch {
            records = records == null ? List.of() : List.copyOf(records);
        }

        public int size() {
            return records.size();
        }
    }

    private SchedulePublisher() {
    }

    /** 默认窗口构建。 */
    public static PublishBatch build(String workspaceId, byte[] syncKey, int keyVersion,
                                     LocalDate today) {
        return build(workspaceId, syncKey, keyVersion, today,
                DEFAULT_WINDOW_BEFORE_DAYS, DEFAULT_WINDOW_AFTER_DAYS);
    }

    /**
     * 构建窗口内全部 SCHEDULE 记录。
     *
     * @param today  窗口基准日（测试可注入固定日期）
     * @param before 向前天数（&gt;=0）
     * @param after  向后天数（&gt;=0）
     */
    public static PublishBatch build(String workspaceId, byte[] syncKey, int keyVersion,
                                     LocalDate today, int before, int after) {
        if (today == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "基准日期不能为空");
        }
        if (syncKey == null || syncKey.length != 32) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "同步密钥无效");
        }
        if (workspaceId == null || workspaceId.isBlank() || keyVersion < 1) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "工作区/密钥版本无效");
        }
        LocalDate from = today.minusDays(Math.max(0, before));
        LocalDate to = today.plusDays(Math.max(0, after));
        List<SyncScheduleRecord> schedules = new ArrayList<>();
        Map<String, String> publishedAtCache = new HashMap<>();
        try (Connection connection = Database.getConnection()) {
            for (String planName : planNames(connection)) {
                for (PlannedWorkoutStore.ScheduledWorkout workout
                        : PlannedWorkoutStore.scheduledBetween(connection, planName, from, to)) {
                    schedules.add(toRecord(connection, workout, publishedAtCache));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取同步日程失败", e);
        }
        schedules.sort(Comparator.comparing(SyncScheduleRecord::scheduledDate)
                .thenComparing(SyncScheduleRecord::workoutId));
        List<PublishRecord> records = new ArrayList<>();
        for (SyncScheduleRecord schedule : schedules) {
            String plaintext = schedule.toPlaintextJson();
            // 确定性 nonce：同一 (workoutId, revision, plaintext) 重复发布得到相同 payload 哈希，
            // 服务端按 (workspace,type,entity,revision,sha256) 幂等去重，不产生冲突噪音。
            String payload = SyncEnvelopeCodec.sealRecordDeterministic(syncKey, workspaceId,
                    ENTITY_TYPE, schedule.workoutId(), schedule.revision(), keyVersion,
                    SyncJson.utf8(plaintext));
            records.add(new PublishRecord(schedule.workoutId(), schedule.revision(), plaintext,
                    payload, SyncEnvelopeCodec.sha256Hex(payload)));
        }
        return new PublishBatch(records);
    }

    private static List<String> planNames(Connection connection) throws SQLException {
        List<String> names = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT DISTINCT plan_name FROM planned_workout ORDER BY plan_name");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                String name = rs.getString(1);
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private static SyncScheduleRecord toRecord(Connection connection,
                                               PlannedWorkoutStore.ScheduledWorkout workout,
                                               Map<String, String> publishedAtCache) {
        List<SyncScheduleRecord.Exercise> exercises;
        if (workout.prescriptionJson() != null && !workout.prescriptionJson().isBlank()) {
            try {
                exercises = fromPrescription(PlanSnapshotCodec.decodeWorkout(
                        workout.prescriptionJson()));
            } catch (RuntimeException e) {
                exercises = fromLegacy(workout.exercises());
            }
        } else {
            exercises = fromLegacy(workout.exercises());
        }
        return new SyncScheduleRecord(
                workout.uuid(),
                workout.planName(),
                workout.planVersionId(),
                workout.revision(),
                workout.date().toString(),
                workout.name(),
                workout.focus(),
                workout.state(),
                publishedAt(connection, workout.planVersionId(), publishedAtCache),
                false,
                exercises,
                null);
    }

    private static List<SyncScheduleRecord.Exercise> fromPrescription(
            PlanSnapshotCodec.WorkoutPrescription prescription) {
        List<SyncScheduleRecord.Exercise> result = new ArrayList<>();
        for (PlanSnapshotCodec.ExercisePrescription exercise : prescription.exercises()) {
            List<SyncScheduleRecord.Set> sets = new ArrayList<>();
            Integer repsMin = null;
            Integer repsMax = null;
            int index = 1;
            for (PlanSnapshotCodec.SetPrescription set : exercise.plannedSets()) {
                sets.add(new SyncScheduleRecord.Set(index++, set.weightKg(), set.reps(),
                        set.warmup(), set.restSeconds()));
                if (Boolean.TRUE.equals(set.warmup()) || set.reps() == null || set.reps() <= 0) {
                    continue;
                }
                repsMin = repsMin == null ? set.reps() : Math.min(repsMin, set.reps());
                repsMax = repsMax == null ? set.reps() : Math.max(repsMax, set.reps());
            }
            result.add(new SyncScheduleRecord.Exercise(catalogId(exercise.name()),
                    exercise.name(), sets.size(), repsMin, repsMax, sets));
        }
        return result;
    }

    private static List<SyncScheduleRecord.Exercise> fromLegacy(
            List<PlannedWorkoutStore.PlannedExercise> legacy) {
        List<SyncScheduleRecord.Exercise> result = new ArrayList<>();
        for (PlannedWorkoutStore.PlannedExercise exercise : legacy) {
            if (exercise == null || exercise.name() == null || exercise.name().isBlank()) {
                continue;
            }
            int count = Math.max(0, exercise.sets());
            List<SyncScheduleRecord.Set> sets = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                sets.add(new SyncScheduleRecord.Set(index + 1,
                        exercise.weight() > 0 ? exercise.weight() : 0.0,
                        exercise.reps() > 0 ? exercise.reps() : null, Boolean.FALSE, null));
            }
            Integer reps = exercise.reps() > 0 ? exercise.reps() : null;
            result.add(new SyncScheduleRecord.Exercise(catalogId(exercise.name()),
                    exercise.name(), count, reps, reps, sets));
        }
        return result;
    }

    private static String catalogId(String name) {
        try {
            return new ExerciseStorage().findByName(name).map(record -> record.exerciseId())
                    .orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 计划版本的稳定创建时间；不可用时返回 null（绝不使用当前发布时刻）。 */
    private static String publishedAt(Connection connection, String planVersionId,
                                      Map<String, String> cache) {
        if (planVersionId == null || planVersionId.isBlank()) {
            return null;
        }
        if (cache.containsKey(planVersionId)) {
            return cache.get(planVersionId);
        }
        String value = null;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT created_at FROM plan_version WHERE id = ?")) {
            statement.setString(1, planVersionId);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    value = normalizeTimestamp(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            // 旧库/无版本表时 publishedAt 保持 null，不影响日程发布。
            value = null;
        }
        cache.put(planVersionId, value);
        return value;
    }

    private static String normalizeTimestamp(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) {
            return trimmed.replace(' ', 'T') + "Z";
        }
        return trimmed;
    }

    /** 已发布摘要（状态文件用）。 */
    static Map<String, SyncStateStore.PublishedSchedule> summarize(PublishBatch batch) {
        Map<String, SyncStateStore.PublishedSchedule> result = new LinkedHashMap<>();
        for (PublishRecord record : batch.records()) {
            result.put(record.entityId(),
                    new SyncStateStore.PublishedSchedule(record.revision(),
                            record.payloadSha256()));
        }
        return result;
    }
}
