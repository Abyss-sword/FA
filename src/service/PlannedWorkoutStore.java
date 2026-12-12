package service;

import application.DomainError;
import model.TrainingPlan;
import storage.Database;
import util.StoragePaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 训练计划日程：把 PlanGenerator 生成的一周安排绑定到具体日期。
 * 结构化数据存 SQLite（planned_workout / planned_workout_exercise），
 * 旧版 planned_workouts/*.tsv 首次读取时自动迁移。
 *
 * <p>M2 TR-01 起，planned_workout 有 uuid/plan_version_id/prescription_json/state/revision；
 * 本类保留旧的 {@link #load(String)} / {@link #save(String, List)} / {@link #onDate(String, LocalDate)}
 * 行为（读旧列 name/focus/planned_workout_exercise），并新增 uuid/revision 感知的读写：</p>
 * <ul>
 *   <li>{@link #loadScheduled(String)} / {@link #findByUuid(String)} / {@link #futureOnOrAfter};</li>
 *   <li>{@link #updatePrescriptionJson(String, int, String)}（CAS revision，冲突抛
 *       {@link DomainError.Code#CONFLICT}）；</li>
 *   <li>{@link #updateState}（CAS 期望状态 + revision）；</li>
 *   <li>供 CycleService / 后续 ProposalService 在同一事务内使用的方法接收 {@link Connection}。</li>
 * </ul>
 *
 * <p>新写入同时维护旧列/旧表，保证既有页面（{@code load(planName)}）继续可用；
 * prescription_json 是完整处方（含每组 RPE/RIR/休息），旧表只是单组样本镜像。</p>
 */
public final class PlannedWorkoutStore {

    /** 日程已排期、尚未执行（v8 planned_workout.state 默认值）。 */
    public static final String STATE_PLANNED = "PLANNED";
    /** 日程已执行完成。 */
    public static final String STATE_COMPLETED = "COMPLETED";
    /** 日程被用户跳过。 */
    public static final String STATE_SKIPPED = "SKIPPED";
    /** 日程被取消（不再执行，历史保留）。 */
    public static final String STATE_CANCELED = "CANCELED";

    /** 旧接口的日程动作（单组样本，供旧页面/旧调用兼容）。 */
    public record PlannedExercise(String name, int sets, int reps, double rpe, double weight) {
    }

    /** 旧接口的日程（无 uuid/revision/处方快照）；{@link #load(String)} 返回该类型。 */
    public record PlannedWorkout(LocalDate date, String name, String focus, List<PlannedExercise> exercises) {
        /** 兼容旧调用：无自定义日程名称。 */
        public PlannedWorkout(LocalDate date, String focus, List<PlannedExercise> exercises) {
            this(date, "", focus, exercises);
        }
    }

    /**
     * uuid/revision 感知的日程记录（v8 planned_workout）。
     *
     * <p>prescriptionJson 为空表示旧行（只有 name/focus/旧动作表），调用方可回退读 exercises；
     * exercises 始终返回旧表镜像，用于兼容展示与旧数据迁移。</p>
     */
    public record ScheduledWorkout(String uuid, String planName, LocalDate date, String name, String focus,
                                   String planVersionId, String prescriptionJson, String state, int revision,
                                   List<PlannedExercise> exercises) {
        public ScheduledWorkout {
            if (planName == null || planName.isBlank()) {
                throw new IllegalArgumentException("日程计划名称不能为空");
            }
            if (date == null) {
                throw new IllegalArgumentException("日程日期不能为空");
            }
            name = name == null ? "" : name;
            focus = focus == null ? "" : focus;
            state = state == null || state.isBlank() ? STATE_PLANNED : state.trim();
            revision = revision < 1 ? 1 : revision;
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
        }
    }

    /** 新建日程的入参（uuid 由 {@link #insertScheduled} 生成）。 */
    public record NewScheduledWorkout(String planName, LocalDate date, String name, String focus,
                                      String planVersionId, String prescriptionJson,
                                      List<PlannedExercise> exercises, String state) {
        public NewScheduledWorkout {
            if (planName == null || planName.isBlank()) {
                throw new IllegalArgumentException("日程计划名称不能为空");
            }
            if (date == null) {
                throw new IllegalArgumentException("日程日期不能为空");
            }
            name = name == null ? "" : name;
            focus = focus == null ? "" : focus;
            state = state == null || state.isBlank() ? STATE_PLANNED : state.trim();
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
        }
    }

    private static final String SCHEDULED_SELECT = """
            SELECT w.id AS workout_id, w.uuid, w.plan_name, w.workout_date, w.name AS workout_name,
                   w.focus, w.plan_version_id, w.prescription_json, w.state, w.revision,
                   e.name AS exercise_name, e.sets AS exercise_sets, e.reps AS exercise_reps,
                   e.rpe AS exercise_rpe, e.weight AS exercise_weight
            FROM planned_workout w
            LEFT JOIN planned_workout_exercise e ON e.workout_id = w.id
            """;

    private static final String SCHEDULED_ORDER = " ORDER BY w.workout_date, w.id, e.sort_order";

    private PlannedWorkoutStore() {
    }

    private static String safePlan(String planName) {
        String safe = planName == null || planName.isBlank() ? "default" : planName.trim();
        return safe.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    private static Path legacyFile(String planName) {
        return StoragePaths.dataDir().resolve("planned_workouts").resolve(safePlan(planName) + ".tsv");
    }

    /** 根据周计划与开始日期生成日程：第 1/2/3... 天按连续日期落位。 */
    public static List<PlannedWorkout> fromWeek(PlanGenerator.Week week, LocalDate startDate) {
        List<PlannedWorkout> workouts = new ArrayList<>();
        if (week == null || week.days() == null) {
            return workouts;
        }
        LocalDate start = startDate == null ? LocalDate.now() : startDate;
        int index = 0;
        for (PlanGenerator.Day day : week.days()) {
            List<PlannedExercise> exercises = new ArrayList<>();
            for (PlanGenerator.PlanExercise exercise : day.exercises()) {
                exercises.add(new PlannedExercise(exercise.name(), exercise.sets(),
                        exercise.reps(), exercise.rpe(), 0));
            }
            workouts.add(new PlannedWorkout(start.plusDays(index++), day.focus(), exercises));
        }
        return workouts;
    }

    public static void save(String planName, PlanGenerator.Week week, LocalDate startDate) {
        save(planName, fromWeek(week, startDate));
    }

    public static void save(String planName, List<PlannedWorkout> workouts) {
        Database.inTransaction(connection -> {
            try (PreparedStatement deleteExercises = connection.prepareStatement(
                    "DELETE FROM planned_workout_exercise WHERE workout_id IN "
                            + "(SELECT id FROM planned_workout WHERE plan_name = ?)");
                 PreparedStatement deleteWorkouts = connection.prepareStatement(
                         "DELETE FROM planned_workout WHERE plan_name = ?")) {
                deleteExercises.setString(1, planName);
                deleteExercises.executeUpdate();
                deleteWorkouts.setString(1, planName);
                deleteWorkouts.executeUpdate();
            }
            if (workouts == null) {
                return null;
            }
            String insertWorkout = "INSERT INTO planned_workout (plan_name, workout_date, name, focus) VALUES (?, ?, ?, ?)";
            String insertExercise = "INSERT INTO planned_workout_exercise "
                    + "(workout_id, sort_order, name, sets, reps, rpe, weight) VALUES (?, ?, ?, ?, ?, ?, ?)";
            try (PreparedStatement workoutStmt = connection.prepareStatement(insertWorkout,
                    Statement.RETURN_GENERATED_KEYS);
                 PreparedStatement exerciseStmt = connection.prepareStatement(insertExercise)) {
                for (PlannedWorkout workout : workouts) {
                    workoutStmt.setString(1, planName);
                    workoutStmt.setDate(2, java.sql.Date.valueOf(workout.date()));
                    workoutStmt.setString(3, workout.name() == null ? "" : workout.name());
                    workoutStmt.setString(4, workout.focus());
                    workoutStmt.executeUpdate();
                    int workoutId;
                    try (ResultSet keys = workoutStmt.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new java.sql.SQLException("保存训练日程失败：未获得ID");
                        }
                        workoutId = keys.getInt(1);
                    }
                    int order = 1;
                    for (PlannedExercise exercise : workout.exercises()) {
                        exerciseStmt.setInt(1, workoutId);
                        exerciseStmt.setInt(2, order++);
                        exerciseStmt.setString(3, exercise.name());
                        exerciseStmt.setInt(4, exercise.sets());
                        exerciseStmt.setInt(5, exercise.reps());
                        exerciseStmt.setDouble(6, exercise.rpe());
                        exerciseStmt.setDouble(7, exercise.weight());
                        exerciseStmt.addBatch();
                    }
                    exerciseStmt.executeBatch();
                }
            }
            return null;
        }, "保存训练日程失败");
    }

    /** 读取全部日程（按日期、动作顺序）。保留旧列/旧表语义。 */
    public static List<PlannedWorkout> load(String planName) {
        migrateLegacyIfNeeded(planName);
        Map<LocalDate, List<PlannedExercise>> byDate = new LinkedHashMap<>();
        Map<LocalDate, String> focusByDate = new LinkedHashMap<>();
        Map<LocalDate, String> nameByDate = new LinkedHashMap<>();
        String sql = "SELECT w.workout_date, w.name AS workout_name, w.focus, e.name, e.sets, e.reps, e.rpe, e.weight "
                + "FROM planned_workout w LEFT JOIN planned_workout_exercise e ON e.workout_id = w.id "
                + "WHERE w.plan_name = ? ORDER BY w.workout_date, e.sort_order";
        try (java.sql.Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, planName);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    LocalDate date = rs.getDate("workout_date").toLocalDate();
                    focusByDate.putIfAbsent(date, rs.getString("focus"));
                    nameByDate.putIfAbsent(date, rs.getString("workout_name"));
                    String name = rs.getString("name");
                    if (name != null) {
                        byDate.computeIfAbsent(date, k -> new ArrayList<>())
                                .add(new PlannedExercise(name, rs.getInt("sets"), rs.getInt("reps"),
                                        rs.getDouble("rpe"), rs.getDouble("weight")));
                    }
                }
            }
        } catch (java.sql.SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("no such table")) {
                return new ArrayList<>();
            }
            throw new storage.StorageException("读取训练日程失败", e);
        }
        List<PlannedWorkout> workouts = new ArrayList<>();
        for (Map.Entry<LocalDate, List<PlannedExercise>> entry : byDate.entrySet()) {
            workouts.add(new PlannedWorkout(entry.getKey(),
                    nameByDate.getOrDefault(entry.getKey(), ""),
                    focusByDate.getOrDefault(entry.getKey(), ""), entry.getValue()));
        }
        return workouts;
    }

    public static Optional<PlannedWorkout> onDate(String planName, LocalDate date) {
        if (date == null) {
            return Optional.empty();
        }
        for (PlannedWorkout workout : load(planName)) {
            if (date.equals(workout.date())) {
                return Optional.of(workout);
            }
        }
        return Optional.empty();
    }

    /** 以当前计划（plan.getName()）读取。 */
    public static List<PlannedWorkout> load(TrainingPlan plan) {
        return plan == null ? new ArrayList<>() : load(plan.getName());
    }

    // ---------------------------------------------------------------------
    // M2 TR-01：uuid / revision / prescription_json 感知的读写
    // ---------------------------------------------------------------------

    /** 读取某计划的全部 v8 日程（含 uuid/revision/处方快照），按日期升序。 */
    public static List<ScheduledWorkout> loadScheduled(String planName) {
        try (Connection connection = Database.getConnection()) {
            return loadScheduled(connection, planName);
        } catch (SQLException e) {
            throw new storage.StorageException("读取训练日程失败", e);
        }
    }

    /** 读取某计划的全部 v8 日程（事务内版本）。 */
    public static List<ScheduledWorkout> loadScheduled(Connection connection, String planName)
            throws SQLException {
        requirePlanName(planName);
        try (PreparedStatement statement = connection.prepareStatement(
                SCHEDULED_SELECT + " WHERE w.plan_name = ?" + SCHEDULED_ORDER)) {
            statement.setString(1, planName);
            try (ResultSet rs = statement.executeQuery()) {
                return readScheduled(rs);
            }
        }
    }

    /** 读取日期区间 [from, to]（含端点）内的日程（事务内版本）。 */
    public static List<ScheduledWorkout> scheduledBetween(Connection connection, String planName,
                                                          LocalDate from, LocalDate to) throws SQLException {
        requirePlanName(planName);
        if (from == null || to == null) {
            throw new DomainError(DomainError.Code.INVALID, "日程区间不能为空");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                SCHEDULED_SELECT + " WHERE w.plan_name = ? AND w.workout_date BETWEEN ? AND ?"
                        + SCHEDULED_ORDER)) {
            statement.setString(1, planName);
            statement.setDate(2, java.sql.Date.valueOf(from));
            statement.setDate(3, java.sql.Date.valueOf(to));
            try (ResultSet rs = statement.executeQuery()) {
                return readScheduled(rs);
            }
        }
    }

    /** 读取 fromDate 起（含）且仍为 PLANNED 的日程（事务内版本）。 */
    public static List<ScheduledWorkout> futureOnOrAfter(Connection connection, String planName,
                                                         LocalDate fromDate) throws SQLException {
        requirePlanName(planName);
        if (fromDate == null) {
            throw new DomainError(DomainError.Code.INVALID, "起始日期不能为空");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                SCHEDULED_SELECT + " WHERE w.plan_name = ? AND w.workout_date >= ? AND w.state = ?"
                        + SCHEDULED_ORDER)) {
            statement.setString(1, planName);
            statement.setDate(2, java.sql.Date.valueOf(fromDate));
            statement.setString(3, STATE_PLANNED);
            try (ResultSet rs = statement.executeQuery()) {
                return readScheduled(rs);
            }
        }
    }

    /** 读取 fromDate 起（含）且仍为 PLANNED 的日程。 */
    public static List<ScheduledWorkout> futureOnOrAfter(String planName, LocalDate fromDate) {
        try (Connection connection = Database.getConnection()) {
            return futureOnOrAfter(connection, planName, fromDate);
        } catch (SQLException e) {
            throw new storage.StorageException("读取未来训练日程失败", e);
        }
    }

    /** 按稳定 uuid 读取日程；不存在返回 empty。 */
    public static Optional<ScheduledWorkout> findByUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection()) {
            return findByUuid(connection, uuid);
        } catch (SQLException e) {
            throw new storage.StorageException("读取训练日程失败", e);
        }
    }

    /** 按稳定 uuid 读取日程（事务内版本）。 */
    public static Optional<ScheduledWorkout> findByUuid(Connection connection, String uuid)
            throws SQLException {
        if (connection == null || uuid == null || uuid.isBlank()) {
            return Optional.empty();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                SCHEDULED_SELECT + " WHERE w.uuid = ?")) {
            statement.setString(1, uuid.trim());
            try (ResultSet rs = statement.executeQuery()) {
                return readScheduled(rs).stream().findFirst();
            }
        }
    }

    /** 按「计划名 + 日期」读取日程（事务内版本）；没有返回 empty。 */
    public static Optional<ScheduledWorkout> findByPlanNameAndDate(Connection connection, String planName,
                                                                    LocalDate date) throws SQLException {
        requirePlanName(planName);
        if (date == null) {
            throw new DomainError(DomainError.Code.INVALID, "日程日期不能为空");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                SCHEDULED_SELECT + " WHERE w.plan_name = ? AND w.workout_date = ?")) {
            statement.setString(1, planName);
            statement.setDate(2, java.sql.Date.valueOf(date));
            try (ResultSet rs = statement.executeQuery()) {
                return readScheduled(rs).stream().findFirst();
            }
        }
    }

    /**
     * CAS 更新日程处方 JSON。
     *
     * @param uuid              日程稳定 uuid
     * @param expectedRevision  调用方看到的 revision
     * @param newPrescriptionJson 新处方快照（完整 JSON，不允许空）
     * @return 更新后的 revision（已 +1）
     * @throws DomainError {@code NOT_FOUND} 日程不存在；{@code CONFLICT} revision 不匹配；
     *                     {@code INVALID} 参数非法
     */
    public static int updatePrescriptionJson(String uuid, int expectedRevision, String newPrescriptionJson) {
        return updatePrescriptionJson(uuid, expectedRevision, newPrescriptionJson, null);
    }

    /**
     * CAS 更新处方 JSON，并（可选）把日程的 plan_version_id 指向新版本。
     *
     * <p>planVersionId 为 null/空时保留原值（{@code COALESCE}），传值则覆盖。</p>
     */
    public static int updatePrescriptionJson(String uuid, int expectedRevision, String newPrescriptionJson,
                                             String planVersionId) {
        requireUuid(uuid);
        requireRevision(expectedRevision);
        if (newPrescriptionJson == null || newPrescriptionJson.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "处方 JSON 不能为空");
        }
        return Database.inTransaction(connection -> updatePrescriptionJson(connection, uuid.trim(),
                expectedRevision, newPrescriptionJson, planVersionId), "更新训练日程处方失败");
    }

    /** CAS 更新处方 JSON（事务内版本，供 CycleService/ProposalService 组合事务）。 */
    public static int updatePrescriptionJson(Connection connection, String uuid, int expectedRevision,
                                             String newPrescriptionJson, String planVersionId)
            throws SQLException {
        requireUuid(uuid);
        requireRevision(expectedRevision);
        if (newPrescriptionJson == null || newPrescriptionJson.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "处方 JSON 不能为空");
        }
        int updated;
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE planned_workout SET prescription_json = ?, "
                        + "plan_version_id = COALESCE(?, plan_version_id), revision = revision + 1 "
                        + "WHERE uuid = ? AND revision = ?")) {
            update.setString(1, newPrescriptionJson);
            if (planVersionId == null || planVersionId.isBlank()) {
                update.setNull(2, Types.VARCHAR);
            } else {
                update.setString(2, planVersionId);
            }
            update.setString(3, uuid.trim());
            update.setInt(4, expectedRevision);
            updated = update.executeUpdate();
        }
        if (updated == 0) {
            throw conflictOrNotFound(connection, uuid.trim(), expectedRevision);
        }
        return revisionOf(connection, uuid.trim());
    }

    /**
     * CAS 更新日程状态：期望状态与 revision 都匹配才写入，写入后 revision +1。
     *
     * @return 更新后的 revision
     * @throws DomainError {@code NOT_FOUND}/{@code CONFLICT}/{@code INVALID}
     */
    public static int updateState(String uuid, String expectedState, String newState, int expectedRevision) {
        requireUuid(uuid);
        requireRevision(expectedRevision);
        requireState(expectedState, "期望状态");
        requireState(newState, "新状态");
        return Database.inTransaction(connection -> updateState(connection, uuid.trim(), expectedState.trim(),
                newState.trim(), expectedRevision), "更新训练日程状态失败");
    }

    /** CAS 更新日程状态（事务内版本）。 */
    public static int updateState(Connection connection, String uuid, String expectedState, String newState,
                                  int expectedRevision) throws SQLException {
        requireUuid(uuid);
        requireRevision(expectedRevision);
        requireState(expectedState, "期望状态");
        requireState(newState, "新状态");
        int updated;
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE planned_workout SET state = ?, revision = revision + 1 "
                        + "WHERE uuid = ? AND revision = ? AND state = ?")) {
            update.setString(1, newState.trim());
            update.setString(2, uuid.trim());
            update.setInt(3, expectedRevision);
            update.setString(4, expectedState.trim());
            updated = update.executeUpdate();
        }
        if (updated == 0) {
            throw stateConflictOrNotFound(connection, uuid.trim(), expectedState.trim(), expectedRevision);
        }
        return revisionOf(connection, uuid.trim());
    }

    /**
     * CAS 移动日程日期（处方内容与处方版本保持不变），revision +1。
     *
     * @return 更新后的 revision
     * @throws DomainError {@code NOT_FOUND}/{@code CONFLICT}/{@code INVALID}
     */
    public static int updateDate(Connection connection, String uuid, LocalDate newDate, int expectedRevision)
            throws SQLException {
        requireUuid(uuid);
        requireRevision(expectedRevision);
        if (newDate == null) {
            throw new DomainError(DomainError.Code.INVALID, "新日期不能为空");
        }
        int updated;
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE planned_workout SET workout_date = ?, revision = revision + 1 "
                        + "WHERE uuid = ? AND revision = ?")) {
            update.setDate(1, java.sql.Date.valueOf(newDate));
            update.setString(2, uuid.trim());
            update.setInt(3, expectedRevision);
            updated = update.executeUpdate();
        }
        if (updated == 0) {
            throw conflictOrNotFound(connection, uuid.trim(), expectedRevision);
        }
        return revisionOf(connection, uuid.trim());
    }

    /**
     * 在已有事务里插入一条新日程（uuid 自动生成），并同步旧动作表镜像。
     *
     * @return 新日程 uuid
     */
    public static String insertScheduled(Connection connection, NewScheduledWorkout workout)
            throws SQLException {
        if (connection == null || workout == null) {
            throw new DomainError(DomainError.Code.INVALID, "连接与日程不能为空");
        }
        String uuid = UUID.randomUUID().toString();
        int workoutId;
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO planned_workout (plan_name, workout_date, name, focus, uuid, profile_id, "
                        + "plan_version_id, prescription_json, state, revision) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1)",
                Statement.RETURN_GENERATED_KEYS)) {
            insert.setString(1, workout.planName());
            insert.setDate(2, java.sql.Date.valueOf(workout.date()));
            insert.setString(3, workout.name() == null ? "" : workout.name());
            insert.setString(4, workout.focus());
            insert.setString(5, uuid);
            insert.setString(6, Database.DEFAULT_PROFILE_ID);
            if (workout.planVersionId() == null || workout.planVersionId().isBlank()) {
                insert.setNull(7, Types.VARCHAR);
            } else {
                insert.setString(7, workout.planVersionId());
            }
            if (workout.prescriptionJson() == null || workout.prescriptionJson().isBlank()) {
                insert.setNull(8, Types.VARCHAR);
            } else {
                insert.setString(8, workout.prescriptionJson());
            }
            insert.setString(9, workout.state());
            insert.executeUpdate();
            try (ResultSet keys = insert.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("插入训练日程失败：未获得ID");
                }
                workoutId = keys.getInt(1);
            }
        }
        insertLegacyExercises(connection, workoutId, workout.exercises());
        return uuid;
    }

    /** 用旧动作表镜像覆盖某日程的动作（完整处方仍以 prescription_json 为准）。 */
    public static void syncLegacyExercises(Connection connection, String workoutUuid,
                                           List<PlannedExercise> exercises) throws SQLException {
        Long workoutId = findWorkoutId(connection, workoutUuid);
        if (workoutId == null) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "训练日程不存在：" + workoutUuid);
        }
        deleteLegacyExercises(connection, workoutId);
        insertLegacyExercises(connection, workoutId, exercises);
    }

    /** 删除一条日程及其旧动作表镜像；不存在返回 false。 */
    public static boolean deleteScheduled(Connection connection, String workoutUuid) throws SQLException {
        Long workoutId = findWorkoutId(connection, workoutUuid);
        if (workoutId == null) {
            return false;
        }
        deleteLegacyExercises(connection, workoutId);
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM planned_workout WHERE id = ?")) {
            delete.setLong(1, workoutId);
            return delete.executeUpdate() > 0;
        }
    }

    /**
     * 编辑一条已存在日程的名称/焦点/动作组，保留稳定 UUID、plan_version_id 与同日其他日程。
     *
     * <p>旧编辑入口按日期整批重写会删掉所有日程并重新生成 UUID，已有训练会话的来源关联
     * 会因此失效；Beta 起改为单条 CAS 更新。返回更新后的 revision。</p>
     */
    public static int updateScheduledWorkout(String uuid, int expectedRevision, String name, String focus,
                                             List<PlannedExercise> exercises) {
        requireUuid(uuid);
        requireRevision(expectedRevision);
        return Database.inTransaction(connection -> {
            String existingJson;
            String planVersionId;
            String planName;
            try (PreparedStatement read = connection.prepareStatement(
                    "SELECT prescription_json, plan_version_id, plan_name FROM planned_workout WHERE uuid = ?")) {
                read.setString(1, uuid.trim());
                try (ResultSet rs = read.executeQuery()) {
                    if (!rs.next()) {
                        throw new DomainError(DomainError.Code.NOT_FOUND, "训练日程不存在：" + uuid);
                    }
                    existingJson = rs.getString("prescription_json");
                    planVersionId = rs.getString("plan_version_id");
                    planName = rs.getString("plan_name");
                }
            }
            List<application.planning.PlanSnapshotCodec.ExercisePrescription> updated = new ArrayList<>();
            for (PlannedExercise exercise : exercises == null ? List.<PlannedExercise>of() : exercises) {
                if (exercise == null || exercise.name() == null || exercise.name().isBlank()) {
                    continue;
                }
                List<application.planning.PlanSnapshotCodec.SetPrescription> sets = new ArrayList<>();
                int count = Math.max(0, exercise.sets());
                for (int i = 0; i < count; i++) {
                    sets.add(new application.planning.PlanSnapshotCodec.SetPrescription(
                            exercise.weight() > 0 ? exercise.weight() : null,
                            exercise.reps() > 0 ? exercise.reps() : null,
                            exercise.rpe() > 0 ? exercise.rpe() : null, null, null, null, null));
                }
                updated.add(new application.planning.PlanSnapshotCodec.ExercisePrescription(
                        exercise.name(), null, null, sets));
            }
            if (updated.isEmpty()) {
                throw new DomainError(DomainError.Code.INVALID, "日程至少需要一个动作");
            }
            String progressionRule = null;
            if (existingJson != null && !existingJson.isBlank()) {
                try {
                    progressionRule = application.planning.PlanSnapshotCodec.decodeWorkout(existingJson)
                            .progressionRule();
                } catch (RuntimeException ignored) {
                    // 旧处方损坏时用最小处方覆盖，仍不伪造其他字段。
                }
            }
            String prescriptionJson = application.planning.PlanSnapshotCodec.encodeWorkout(
                    new application.planning.PlanSnapshotCodec.WorkoutPrescription(
                            planVersionId, planName, name == null ? "" : name, focus == null ? "" : focus,
                            progressionRule, updated));
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE planned_workout SET name = ?, focus = ?, prescription_json = ?, "
                            + "revision = revision + 1 WHERE uuid = ? AND revision = ?")) {
                update.setString(1, name == null ? "" : name);
                update.setString(2, focus == null ? "" : focus);
                update.setString(3, prescriptionJson);
                update.setString(4, uuid.trim());
                update.setInt(5, expectedRevision);
                if (update.executeUpdate() == 0) {
                    throw conflictOrNotFound(connection, uuid.trim(), expectedRevision);
                }
            }
            syncLegacyExercises(connection, uuid.trim(), legacyMirror(updated));
            return revisionOf(connection, uuid.trim());
        }, "编辑训练日程失败：" + uuid);
    }

    /** 把完整处方压回旧表镜像（一组样本），供旧页面/旧接口继续展示。 */
    private static List<PlannedExercise> legacyMirror(
            List<application.planning.PlanSnapshotCodec.ExercisePrescription> exercises) {
        List<PlannedExercise> result = new ArrayList<>();
        for (application.planning.PlanSnapshotCodec.ExercisePrescription exercise : exercises) {
            application.planning.PlanSnapshotCodec.SetPrescription sample = null;
            for (application.planning.PlanSnapshotCodec.SetPrescription set : exercise.plannedSets()) {
                if (sample == null) {
                    sample = set;
                }
                if (Boolean.TRUE.equals(set.warmup())) {
                    continue;
                }
                if (set.reps() != null && set.reps() > 0) {
                    sample = set;
                    break;
                }
            }
            result.add(new PlannedExercise(exercise.name(), exercise.plannedSets().size(),
                    sample != null && sample.reps() != null ? sample.reps() : 0,
                    sample != null && sample.rpe() != null ? sample.rpe() : 0,
                    sample != null && sample.weightKg() != null ? sample.weightKg() : 0));
        }
        return result;
    }

    /** 按稳定 UUID 删除一条日程（不动同日其他日程）；不存在返回 false。 */
    public static boolean deleteScheduled(String workoutUuid) {
        if (workoutUuid == null || workoutUuid.isBlank()) {
            return false;
        }
        return Database.inTransaction(connection -> deleteScheduled(connection, workoutUuid.trim()),
                "删除训练日程失败：" + workoutUuid);
    }

    /** 生成周计划视图用的 Markdown（按具体日期）。 */
    public static String toMarkdown(List<PlannedWorkout> workouts) {
        util.LanguageManager language = util.LanguageManager.getInstance();
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(language.getString("plan.schedule.title")).append("\n\n");
        for (PlannedWorkout workout : workouts) {
            sb.append("### ").append(workout.date()).append("  ").append(workout.focus()).append("\n");
            for (PlannedExercise exercise : workout.exercises()) {
                sb.append("- ").append(exercise.name()).append("  ")
                        .append(exercise.sets()).append("×").append(exercise.reps());
                if (exercise.weight() > 0) {
                    sb.append(" @ ").append(String.format(java.util.Locale.ROOT, "%.1f", exercise.weight()))
                            .append(" kg");
                }
                sb.append(" @ RPE ").append(String.format(java.util.Locale.ROOT, "%.1f", exercise.rpe()))
                        .append("\n");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    // 私有实现
    // ---------------------------------------------------------------------

    private static List<ScheduledWorkout> readScheduled(ResultSet rs) throws SQLException {
        Map<Long, ScheduledWorkoutBuilder> builders = new LinkedHashMap<>();
        while (rs.next()) {
            long workoutId = rs.getLong("workout_id");
            ScheduledWorkoutBuilder builder = builders.get(workoutId);
            if (builder == null) {
                java.sql.Date day = rs.getDate("workout_date");
                if (day == null) {
                    throw new storage.StorageException("训练日程日期为空（id=" + workoutId + "）");
                }
                builder = new ScheduledWorkoutBuilder(rs.getString("uuid"), rs.getString("plan_name"),
                        day.toLocalDate(), rs.getString("workout_name"), rs.getString("focus"),
                        rs.getString("plan_version_id"), rs.getString("prescription_json"),
                        rs.getString("state"), rs.getInt("revision"));
                builders.put(workoutId, builder);
            }
            String exerciseName = rs.getString("exercise_name");
            if (exerciseName != null) {
                builder.exercises.add(new PlannedExercise(exerciseName, rs.getInt("exercise_sets"),
                        rs.getInt("exercise_reps"), rs.getDouble("exercise_rpe"),
                        rs.getDouble("exercise_weight")));
            }
        }
        List<ScheduledWorkout> result = new ArrayList<>();
        for (ScheduledWorkoutBuilder builder : builders.values()) {
            result.add(builder.build());
        }
        return result;
    }

    private static void insertLegacyExercises(Connection connection, long workoutId,
                                              List<PlannedExercise> exercises) throws SQLException {
        if (exercises == null || exercises.isEmpty()) {
            return;
        }
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO planned_workout_exercise "
                        + "(workout_id, sort_order, name, sets, reps, rpe, weight) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            int order = 1;
            for (PlannedExercise exercise : exercises) {
                insert.setLong(1, workoutId);
                insert.setInt(2, order++);
                insert.setString(3, exercise.name());
                insert.setInt(4, exercise.sets());
                insert.setInt(5, exercise.reps());
                insert.setDouble(6, exercise.rpe());
                insert.setDouble(7, exercise.weight());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private static void deleteLegacyExercises(Connection connection, long workoutId) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM planned_workout_exercise WHERE workout_id = ?")) {
            delete.setLong(1, workoutId);
            delete.executeUpdate();
        }
    }

    private static Long findWorkoutId(Connection connection, String workoutUuid) throws SQLException {
        if (connection == null || workoutUuid == null || workoutUuid.isBlank()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id FROM planned_workout WHERE uuid = ?")) {
            statement.setString(1, workoutUuid.trim());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static int revisionOf(Connection connection, String workoutUuid) throws SQLException {
        Integer revision = readRevision(connection, workoutUuid);
        if (revision == null) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "训练日程不存在：" + workoutUuid);
        }
        return revision;
    }

    private static Integer readRevision(Connection connection, String workoutUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT revision FROM planned_workout WHERE uuid = ?")) {
            statement.setString(1, workoutUuid);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : null;
            }
        }
    }

    private static DomainError conflictOrNotFound(Connection connection, String workoutUuid,
                                                  int expectedRevision) throws SQLException {
        Integer current = readRevision(connection, workoutUuid);
        if (current == null) {
            return new DomainError(DomainError.Code.NOT_FOUND, "训练日程不存在：" + workoutUuid);
        }
        return new DomainError(DomainError.Code.CONFLICT,
                "训练日程已被修改：期望 revision=" + expectedRevision + "，当前=" + current);
    }

    private static DomainError stateConflictOrNotFound(Connection connection, String workoutUuid,
                                                       String expectedState, int expectedRevision)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT state, revision FROM planned_workout WHERE uuid = ?")) {
            statement.setString(1, workoutUuid);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return new DomainError(DomainError.Code.NOT_FOUND, "训练日程不存在：" + workoutUuid);
                }
                int currentRevision = rs.getInt("revision");
                String currentState = rs.getString("state");
                if (currentRevision != expectedRevision) {
                    return new DomainError(DomainError.Code.CONFLICT,
                            "训练日程已被修改：期望 revision=" + expectedRevision
                                    + "，当前=" + currentRevision);
                }
                return new DomainError(DomainError.Code.CONFLICT,
                        "训练日程状态已变化：期望 " + expectedState + "，当前 "
                                + (currentState == null ? "null" : currentState));
            }
        }
    }

    private static void requirePlanName(String planName) {
        if (planName == null || planName.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "计划名称不能为空");
        }
    }

    private static void requireUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "日程 uuid 不能为空");
        }
    }

    private static void requireRevision(int expectedRevision) {
        if (expectedRevision < 1) {
            throw new DomainError(DomainError.Code.INVALID, "expectedRevision 必须 >= 1");
        }
    }

    private static void requireState(String state, String label) {
        if (state == null || state.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, label + "不能为空");
        }
    }

    /** 日程读取的 Builder：LEFT JOIN 时同一条日程会产生多行。 */
    private static final class ScheduledWorkoutBuilder {
        private final String uuid;
        private final String planName;
        private final LocalDate date;
        private final String name;
        private final String focus;
        private final String planVersionId;
        private final String prescriptionJson;
        private final String state;
        private final int revision;
        private final List<PlannedExercise> exercises = new ArrayList<>();

        private ScheduledWorkoutBuilder(String uuid, String planName, LocalDate date, String name,
                                        String focus, String planVersionId, String prescriptionJson,
                                        String state, int revision) {
            this.uuid = uuid;
            this.planName = planName;
            this.date = date;
            this.name = name;
            this.focus = focus;
            this.planVersionId = planVersionId;
            this.prescriptionJson = prescriptionJson;
            this.state = state;
            this.revision = revision;
        }

        private ScheduledWorkout build() {
            return new ScheduledWorkout(uuid, planName, date, name, focus, planVersionId,
                    prescriptionJson, state, revision, exercises);
        }
    }

    /** 旧版 TSV 自动迁移：仅当数据库无日程且文件存在时执行一次。 */
    private static void migrateLegacyIfNeeded(String planName) {
        Path file = legacyFile(planName);
        if (!Files.isRegularFile(file)) {
            return;
        }
        int count = 0;
        try (java.sql.Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT COUNT(*) FROM planned_workout WHERE plan_name = ?")) {
            stmt.setString(1, planName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    count = rs.getInt(1);
                }
            }
        } catch (java.sql.SQLException e) {
            util.AppLog.warn("检查旧训练日程失败：" + e.getMessage());
            return;
        }
        if (count > 0) {
            return;
        }
        List<PlannedWorkout> workouts = readLegacy(file);
        if (!workouts.isEmpty()) {
            save(planName, workouts);
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".migrated"));
            } catch (Exception e) {
                util.AppLog.warn("迁移旧训练日程文件失败：" + e.getMessage());
            }
        }
    }

    private static List<PlannedWorkout> readLegacy(Path file) {
        Map<LocalDate, List<PlannedExercise>> byDate = new LinkedHashMap<>();
        Map<LocalDate, String> focusByDate = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", -1);
                if (parts.length < 6) {
                    continue;
                }
                LocalDate date = LocalDate.parse(parts[0]);
                String focus = unescape(parts[1]);
                PlannedExercise exercise = new PlannedExercise(unescape(parts[2]),
                        parseInt(parts[3]), parseInt(parts[4]), parseDouble(parts[5]),
                        parts.length >= 7 ? parseDouble(parts[6]) : 0);
                byDate.computeIfAbsent(date, k -> new ArrayList<>()).add(exercise);
                focusByDate.putIfAbsent(date, focus);
            }
        } catch (Exception e) {
            util.AppLog.warn("读取旧训练日程失败：" + e.getMessage());
            return new ArrayList<>();
        }
        List<PlannedWorkout> workouts = new ArrayList<>();
        for (Map.Entry<LocalDate, List<PlannedExercise>> entry : byDate.entrySet()) {
            workouts.add(new PlannedWorkout(entry.getKey(),
                    focusByDate.getOrDefault(entry.getKey(), ""), entry.getValue()));
        }
        return workouts;
    }

    private static String unescape(String value) {
        return value == null ? "" : value.replace("\\\\", "\\");
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double parseDouble(String value) {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
