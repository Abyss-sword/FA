package storage;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.sql.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import util.AppLog;

/**
 * 训练记录数据库存储类
 * 管理训练记录的自动保存、加载和删除
 */
public class TrainingSessionStorage {
    private static final int DEFAULT_USER_ID = 1; // 默认用户ID，因为目前没有用户管理系统
    
    // 静态初始化块：加载 SQLite JDBC 驱动
    static {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            AppLog.warn("错误：无法加载 SQLite JDBC 驱动！");
            AppLog.error(e.getMessage(), e);
        }
    }
    
    /**
     * 构造函数：初始化数据库表
     */
    public TrainingSessionStorage() {
        Database.initialize();
    }

    /**
     * 获取数据库连接
     */
    private Connection getConnection() throws SQLException {
        return Database.getConnection();
    }
    
    /**
     * 根据计划名称获取计划ID
     * @param planName 计划名称
     * @return 计划ID，如果不存在返回-1
     */
    private int getPlanIdByName(String planName) {
        if (planName == null || planName.trim().isEmpty()) {
            return -1;
        }
        
        String selectSQL = "SELECT id FROM training_plan WHERE name = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setString(1, planName.trim());
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("id");
                }
            }
        } catch (SQLException e) {
            AppLog.warn("获取计划ID失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        return -1;
    }
    
    /**
     * 保存训练记录（自动保存）
     * 当创建新的训练会话时，自动保存到数据库
     * 
     * @param plan 训练计划
     * @param session 训练会话
     * @return 保存的会话ID，如果失败返回-1
     */
    public int saveSession(TrainingPlan plan, TrainingSession session) {
        if (plan == null || session == null || session.isEmpty()) {
            return -1;
        }
        return Database.inTransaction(conn -> {
            int planId = findPlanId(conn, plan.getName());
            if (planId == -1) {
                planId = insertPlan(conn, plan.getName());
            }
            // 只更新同一来源（UUID + revision，或都为空的自由/历史会话）；
            // 同日不同来源必须新增独立会话，不能按日期覆盖。
            int existingId = findSessionId(conn, planId, session.getDate(),
                    session.getSourceWorkoutUuid(), session.getSourcePrescriptionRevision());
            if (existingId != -1) {
                updateSession(conn, existingId, session);
                return existingId;
            }
            return insertSession(conn, planId, session);
        }, "保存训练记录失败");
    }

    /** 持久化同步收据：一次成功请求的幂等凭据。 */
    public record SyncReceipt(String clientId, int revision, String payloadHash, int sessionId,
                              String planName, String receivedAt) {
    }

    /** 原子写入结果：receipt 非空表示命中已成功收据；existingClientId 非空表示日期/客户端冲突。 */
    public record StrictWriteResult(int sessionId, boolean created, String existingClientId,
                                    int existingRevision, SyncReceipt receipt) {
    }

    /**
     * M5.5/M6 移动端原子写入：在**单个事务**内先查持久化收据，再检查日期/clientId 冲突并插入；
     * 不调用 updateSession，绝不隐式覆盖同日已有记录。
     */
    public StrictWriteResult saveSessionStrict(TrainingPlan plan, TrainingSession session) {
        return saveSessionStrict(plan, session, null, null);
    }

    /**
     * 原子写入 + 同步收据。收据与训练会话在同一事务提交；收据已存在时直接返回，不修改业务数据。
     */
    public StrictWriteResult saveSessionStrict(TrainingPlan plan, TrainingSession session,
                                               String payloadHash, String receivedAt) {
        if (plan == null || session == null || session.isEmpty()) {
            throw new StorageException("训练计划/会话不能为空");
        }
        boolean withReceipt = payloadHash != null && !payloadHash.isBlank();
        // SQLite 并发写可能返回 BUSY；事务已回滚，可安全重试。
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return saveSessionStrictOnce(plan, session, payloadHash, withReceipt, receivedAt);
            } catch (StorageException failure) {
                if (attempt >= 2 || !isDatabaseBusy(failure)) throw failure;
                try { Thread.sleep(25L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw failure;
                }
            }
        }
        throw new StorageException("原子保存训练记录失败");
    }

    private StrictWriteResult saveSessionStrictOnce(TrainingPlan plan, TrainingSession session,
                                                     String payloadHash, boolean withReceipt,
                                                     String receivedAt) {
        return Database.inTransaction(conn -> {
            if (withReceipt) {
                SyncReceipt receipt = findSyncReceipt(conn, session.getClientId(), session.getRevision());
                if (receipt != null) {
                    return new StrictWriteResult(receipt.sessionId(), false, receipt.clientId(),
                            receipt.revision(), receipt);
                }
            }
            int planId = findPlanId(conn, plan.getName());
            if (planId == -1) {
                planId = insertPlan(conn, plan.getName());
            }
            // 会话身份只由 clientId 决定：同一 clientId 的重放幂等返回，不能被同日其他会话干扰。
            int existingByClient = findSessionIdByClientId(conn, planId, session.getClientId());
            if (existingByClient != -1) {
                return sessionMeta(conn, existingByClient, false);
            }
            // 同日不同 clientId 是两次独立训练（例如同日两个处方/自由训练），
            // 必须各自新增；日期不是会话身份，不能作为冲突或覆盖依据。
            int sessionId = insertSession(conn, planId, session);
            if (withReceipt) {
                insertSyncReceipt(conn, new SyncReceipt(session.getClientId(), session.getRevision(),
                        payloadHash, sessionId, plan.getName(),
                        receivedAt == null ? java.time.Instant.now().toString() : receivedAt));
            }
            return new StrictWriteResult(sessionId, true, null, 0, null);
        }, "原子保存训练记录失败");
    }

    /** 查询持久化收据；不存在返回 null。 */
    public SyncReceipt findSyncReceipt(String clientId, int revision) {
        if (clientId == null || clientId.isBlank()) return null;
        try (Connection conn = getConnection()) {
            return findSyncReceipt(conn, clientId, revision);
        } catch (SQLException e) {
            throw new StorageException("读取同步收据失败", e);
        }
    }

    private SyncReceipt findSyncReceipt(Connection conn, String clientId, int revision) throws SQLException {
        if (clientId == null || clientId.isBlank()) return null;
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT client_id, revision, payload_hash, session_id, plan_name, received_at "
                        + "FROM sync_receipt WHERE client_id = ? AND revision = ?")) {
            pstmt.setString(1, clientId.trim());
            pstmt.setInt(2, revision);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (!rs.next()) return null;
                return new SyncReceipt(rs.getString("client_id"), rs.getInt("revision"),
                        rs.getString("payload_hash"), rs.getInt("session_id"),
                        rs.getString("plan_name"), rs.getString("received_at"));
            }
        }
    }

    /**
     * 为已存在但尚无收据的旧会话补收据（只有内容校验通过后调用）；并发下 INSERT OR IGNORE，
     * 以先写入的收据为准。
     */
    public SyncReceipt saveReceiptIfAbsent(SyncReceipt receipt) {
        if (receipt == null) return null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return Database.inTransaction(conn -> {
                    SyncReceipt existing = findSyncReceipt(conn, receipt.clientId(), receipt.revision());
                    if (existing != null) return existing;
                    insertSyncReceipt(conn, receipt);
                    return receipt;
                }, "写入同步收据失败");
            } catch (StorageException failure) {
                if (attempt >= 2 || !isDatabaseBusy(failure)) throw failure;
                try { Thread.sleep(25L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw failure;
                }
            }
        }
        throw new StorageException("写入同步收据失败");
    }

    private void insertSyncReceipt(Connection conn, SyncReceipt receipt) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
                "INSERT OR IGNORE INTO sync_receipt "
                        + "(client_id, revision, payload_hash, session_id, plan_name, received_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")) {
            pstmt.setString(1, receipt.clientId().trim());
            pstmt.setInt(2, receipt.revision());
            pstmt.setString(3, receipt.payloadHash());
            pstmt.setInt(4, receipt.sessionId());
            pstmt.setString(5, receipt.planName());
            pstmt.setString(6, receipt.receivedAt());
            pstmt.executeUpdate();
        }
    }

    private static boolean isDatabaseBusy(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && (message.contains("SQLITE_BUSY") || message.contains("SQLITE_LOCKED")
                    || message.toLowerCase().contains("database is locked"))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private StrictWriteResult sessionMeta(Connection conn, int sessionId, boolean created) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT client_id, revision FROM training_session WHERE id = ?")) {
            pstmt.setInt(1, sessionId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new StrictWriteResult(sessionId, created, rs.getString("client_id"),
                            Math.max(1, rs.getInt("revision")), null);
                }
            }
        }
        throw new SQLException("会话不存在：" + sessionId);
    }

    private int findSessionIdByClientId(Connection conn, int planId, String clientId) throws SQLException {
        if (clientId == null || clientId.isBlank()) {
            return -1;
        }
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT id FROM training_session WHERE plan_id = ? AND client_id = ?")) {
            pstmt.setInt(1, planId);
            pstmt.setString(2, clientId.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    /**
     * 按「计划名 + client_id」查询会话 ID（M1 幂等保存用）。
     *
     * @param planName 计划名称
     * @param clientId 客户端生成的稳定会话 ID
     * @return 已存在的会话 ID；不存在或参数/查询失败返回 -1
     */
    public int findSessionIdByClientId(String planName, String clientId) {
        if (planName == null || planName.isBlank() || clientId == null || clientId.isBlank()) {
            return -1;
        }
        String selectSQL = """
            SELECT s.id
            FROM training_session s
            JOIN training_plan p ON p.id = s.plan_id
            WHERE p.name = ? AND s.client_id = ?
            """;
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            pstmt.setString(1, planName.trim());
            pstmt.setString(2, clientId.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt("id") : -1;
            }
        } catch (SQLException e) {
            AppLog.warn("按 client_id 查询会话 ID 失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
            return -1;
        }
    }

    /**
     * 按稳定 uuid 查询会话 ID（跨计划，3.5-B 同步导入幂等/冲突判定用）。
     *
     * @param uuid 会话持久稳定 ID（training_session.uuid）
     * @return 已存在的会话 ID；不存在或参数非法返回 -1
     */
    public int findSessionIdByUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return -1;
        }
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(
                     "SELECT id FROM training_session WHERE uuid = ? LIMIT 1")) {
            pstmt.setString(1, uuid.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        } catch (SQLException e) {
            throw new StorageException("按 uuid 查询训练会话失败", e);
        }
    }

    /**
     * 幂等保存：同一计划下 client_id 已存在时直接返回已有会话 ID，不重复插入、也不覆盖已有会话。
     *
     * <p>M1 的 finishSession 用它兜住「用户重复点完成」和「崩溃后恢复再完成」：
     * 会话只会落库一次。client_id 为空时退化为
     * {@link #saveSession(TrainingPlan, TrainingSession)}，保持旧调用路径行为不变。
     *
     * @return 会话 ID；空会话返回 -1，写库失败抛 {@link StorageException}
     */
    public int saveSessionIdempotent(TrainingPlan plan, TrainingSession session) {
        if (plan == null || session == null || session.isEmpty()) {
            return -1;
        }
        String clientId = session.getClientId();
        if (clientId == null || clientId.isBlank()) {
            return saveSession(plan, session);
        }
        int existingId = findSessionIdByClientId(plan.getName(), clientId);
        if (existingId != -1) {
            return existingId;
        }
        try {
            // 新 clientId = 新训练：只插入，不按日期更新任何既有会话（含同日其他来源）。
            return Database.inTransaction(conn -> {
                int planId = findPlanId(conn, plan.getName());
                if (planId == -1) {
                    planId = insertPlan(conn, plan.getName());
                }
                int raced = findSessionIdByClientId(conn, planId, clientId);
                if (raced != -1) {
                    return raced;
                }
                return insertSession(conn, planId, session);
            }, "保存训练记录失败");
        } catch (StorageException e) {
            // 并发下可能被另一路径抢先插入；唯一索引冲突时回查，确认已存在则视为幂等成功。
            int racedId = findSessionIdByClientId(plan.getName(), clientId);
            if (racedId != -1) {
                return racedId;
            }
            throw e;
        }
    }

    private int findPlanId(Connection conn, String planName) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement("SELECT id FROM training_plan WHERE name = ?")) {
            pstmt.setString(1, planName);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt("id") : -1;
            }
        }
    }

    private int insertPlan(Connection conn, String planName) throws SQLException {
        // v8：自建计划同样带稳定 uuid 与默认档案，避免新行 uuid 为空。
        try (PreparedStatement pstmt = conn.prepareStatement(
                "INSERT INTO training_plan (name, uuid, profile_id) VALUES (?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setString(1, planName);
            pstmt.setString(2, UUID.randomUUID().toString());
            pstmt.setString(3, Database.DEFAULT_PROFILE_ID);
            pstmt.executeUpdate();
            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getInt(1);
                }
            }
        }
        throw new SQLException("创建训练计划失败：未获得计划ID");
    }

    private int findSessionId(Connection conn, int planId, LocalDate date) throws SQLException {
        String selectSQL = "SELECT id FROM training_session WHERE plan_id = ? AND training_date = ?"
                + " ORDER BY id LIMIT 1";
        try (PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            pstmt.setInt(1, planId);
            pstmt.setDate(2, Date.valueOf(date));
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt("id") : -1;
            }
        }
    }

    /** 同一日期 + 同一稳定来源（UUID/revision；空来源只匹配空来源）的会话 ID。 */
    private int findSessionId(Connection conn, int planId, LocalDate date,
                              String sourceWorkoutUuid, int sourceRevision) throws SQLException {
        boolean hasSource = sourceWorkoutUuid != null && !sourceWorkoutUuid.isBlank();
        String selectSQL = "SELECT id FROM training_session WHERE plan_id = ? AND training_date = ?"
                + (hasSource
                ? " AND source_workout_uuid = ? AND source_prescription_revision = ?"
                : " AND (source_workout_uuid IS NULL OR source_workout_uuid = '') AND source_prescription_revision = 0")
                + " ORDER BY id LIMIT 1";
        try (PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            pstmt.setInt(1, planId);
            pstmt.setDate(2, Date.valueOf(date));
            if (hasSource) {
                pstmt.setString(3, sourceWorkoutUuid.trim());
                pstmt.setInt(4, Math.max(0, sourceRevision));
            }
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt("id") : -1;
            }
        }
    }

    private int insertSession(Connection conn, int planId, TrainingSession session) throws SQLException {
        String insertSQL = """
            INSERT INTO training_session
                (user_id, plan_id, training_date, title, duration, total_volume,
                 client_id, status, local_started_at, ended_at, zone_id, revision, uuid, profile_id,
                 source_workout_uuid, source_prescription_revision, source_planned_date)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
        try (PreparedStatement pstmt = conn.prepareStatement(insertSQL, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setInt(1, DEFAULT_USER_ID);
            pstmt.setInt(2, planId);
            pstmt.setDate(3, Date.valueOf(session.getDate()));
            pstmt.setString(4, session.getTitle() == null ? "" : session.getTitle());
            pstmt.setInt(5, calculateDuration(session));
            pstmt.setDouble(6, session.getTotalVolume());
            // v7：稳定 client_id、状态、本地时间线与乐观锁版本；旧对象的新字段为 null/默认值也能安全写入。
            setNullableString(pstmt, 7, session.getClientId());
            pstmt.setString(8, session.getStatus());
            setNullableString(pstmt, 9, session.getLocalStartedAt());
            setNullableString(pstmt, 10, session.getEndedAt());
            setNullableString(pstmt, 11, session.getZoneId());
            pstmt.setInt(12, session.getRevision());
            // v8：持久稳定 uuid 与档案归属；旧对象没有值时补生成，不写 NULL。
            if (session.getUuid() == null || session.getUuid().isBlank()) {
                session.setUuid(UUID.randomUUID().toString());
            }
            pstmt.setString(13, session.getUuid());
            pstmt.setString(14, session.getProfileId() == null
                    ? Database.DEFAULT_PROFILE_ID : session.getProfileId());
            setNullableString(pstmt, 15, session.getSourceWorkoutUuid());
            pstmt.setInt(16, Math.max(0, session.getSourcePrescriptionRevision()));
            setNullableDate(pstmt, 17, session.getSourcePlannedDate());
            pstmt.executeUpdate();
            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                if (keys.next()) {
                    int sessionId = keys.getInt(1);
                    saveTrainingRecords(conn, sessionId, session);
                    return sessionId;
                }
            }
        }
        throw new SQLException("保存训练会话失败：未获得会话ID");
    }

    /** 3.3-C：为旧 training_record 回填缺失 UUID，只更新 NULL/空值，返回更新行数。 */
    public int backfillMissingRecordUuids() {
        return Database.inTransaction(connection -> {
            java.util.List<Integer> ids = new java.util.ArrayList<>();
            try (java.sql.Statement statement = connection.createStatement();
                 java.sql.ResultSet rs = statement.executeQuery(
                         "SELECT id FROM training_record WHERE uuid IS NULL OR uuid=''")) {
                while (rs.next()) ids.add(rs.getInt(1));
            }
            if (ids.isEmpty()) return 0;
            try (java.sql.PreparedStatement ps = connection.prepareStatement(
                    "UPDATE training_record SET uuid=? WHERE id=?")) {
                int updated = 0;
                for (int id : ids) {
                    ps.setString(1, UUID.randomUUID().toString());
                    ps.setInt(2, id);
                    updated += ps.executeUpdate();
                }
                return updated;
            }
        }, "回填训练记录 UUID 失败");
    }

    /**
     * 保存训练记录详情（动作、组等）
     */
    private void saveTrainingRecords(Connection conn, int sessionId, TrainingSession session) throws SQLException {
        // 先删除该会话的所有旧记录
        deleteTrainingRecords(conn, sessionId);
        
        // 保存新的训练记录
        String insertRecordSQL = """
            INSERT INTO training_record (session_id, exercise_name, rpe, velocity, rest_seconds, exercise_id, uuid)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;
        
        String insertSetSQL = """
            INSERT INTO training_set
                (record_id, set_order, weight, reps, warmup, rpe, rir, rest_seconds, failed,
                 client_id, state, revision, completed_at, uuid)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
        
        try (PreparedStatement recordStmt = conn.prepareStatement(insertRecordSQL, Statement.RETURN_GENERATED_KEYS);
             PreparedStatement setStmt = conn.prepareStatement(insertSetSQL)) {
            
            for (TrainingRecord record : session.getRecords()) {
                // 保存训练记录
                recordStmt.setInt(1, sessionId);
                recordStmt.setString(2, record.getExercise().getName());
                recordStmt.setDouble(3, record.getRpe());
                recordStmt.setDouble(4, record.getVelocity());
                recordStmt.setInt(5, record.getRestSeconds());
                // M2：解析稳定 exercise_id（未知名称注册 USER 动作；失败保留名称、id=NULL，不阻塞记录）。
                recordStmt.setString(6, ExerciseIdLookup.resolveOrCreate(conn, record.getExercise()));
                if (record.getUuid() == null || record.getUuid().isBlank()) {
                    record.setUuid(UUID.randomUUID().toString());
                }
                recordStmt.setString(7, record.getUuid());
                recordStmt.executeUpdate();
                
                // 获取生成的记录ID
                try (ResultSet generatedKeys = recordStmt.getGeneratedKeys()) {
                    if (generatedKeys.next()) {
                        int recordId = generatedKeys.getInt(1);
                        
                        // 保存训练组
                        List<TrainingSet> sets = record.getSets();
                        for (int i = 0; i < sets.size(); i++) {
                            TrainingSet set = sets.get(i);
                            setStmt.setInt(1, recordId);
                            setStmt.setInt(2, i + 1); // set_order 从1开始
                            setStmt.setDouble(3, set.getWeight());
                            setStmt.setInt(4, set.getReps());
                            setStmt.setInt(5, set.isWarmup() ? 1 : 0);
                            if (set.getRpe() == null) {
                                setStmt.setNull(6, java.sql.Types.REAL);
                            } else {
                                setStmt.setDouble(6, set.getRpe());
                            }
                            if (set.getRir() == null) {
                                setStmt.setNull(7, java.sql.Types.REAL);
                            } else {
                                setStmt.setDouble(7, set.getRir());
                            }
                            setStmt.setInt(8, set.getRestSeconds());
                            setStmt.setInt(9, set.isFailed() ? 1 : 0);
                            // v7：组级稳定 ID、状态、版本与完成时间（旧对象按默认值写入）。
                            setNullableString(setStmt, 10, set.getClientId());
                            setStmt.setString(11, set.getState());
                            setStmt.setInt(12, set.getRevision());
                            setNullableString(setStmt, 13, set.getCompletedAt());
                            // v8：组持久稳定 uuid（与仅用于幂等的 client_id 分开）。
                            if (set.getUuid() == null || set.getUuid().isBlank()) {
                                set.setUuid(UUID.randomUUID().toString());
                            }
                            setStmt.setString(14, set.getUuid());
                            setStmt.executeUpdate();
                        }
                    }
                }
            }
        }
    }
    
    /**
     * 删除训练记录详情
     */
    private void deleteTrainingRecords(Connection conn, int sessionId) throws SQLException {
        // 先删除训练组（由于外键约束，会自动级联删除）
        String deleteSetsSQL = """
            DELETE FROM training_set 
            WHERE record_id IN (SELECT id FROM training_record WHERE session_id = ?)
            """;
        
        // 再删除训练记录
        String deleteRecordsSQL = "DELETE FROM training_record WHERE session_id = ?";
        
        try (PreparedStatement setStmt = conn.prepareStatement(deleteSetsSQL);
             PreparedStatement recordStmt = conn.prepareStatement(deleteRecordsSQL)) {
            
            setStmt.setInt(1, sessionId);
            setStmt.executeUpdate();
            
            recordStmt.setInt(1, sessionId);
            recordStmt.executeUpdate();
        }
    }
    
    /**
     * 更新训练会话
     */
    private void updateSession(Connection conn, int sessionId, TrainingSession session) throws SQLException {
        String updateSQL = """
            UPDATE training_session
            SET title = ?, duration = ?, total_volume = ?,
                client_id = COALESCE(?, client_id),
                status = ?,
                local_started_at = COALESCE(?, local_started_at),
                ended_at = COALESCE(?, ended_at),
                zone_id = COALESCE(?, zone_id),
                revision = ?,
                uuid = COALESCE(?, uuid),
                profile_id = COALESCE(?, profile_id),
                source_workout_uuid = COALESCE(?, source_workout_uuid),
                source_prescription_revision = CASE WHEN ? > 0 THEN ? ELSE source_prescription_revision END,
                source_planned_date = COALESCE(?, source_planned_date)
            WHERE id = ?
            """;
        try (PreparedStatement pstmt = conn.prepareStatement(updateSQL)) {
            pstmt.setString(1, session.getTitle() == null ? "" : session.getTitle());
            pstmt.setInt(2, calculateDuration(session));
            pstmt.setDouble(3, session.getTotalVolume());
            // v7 字段对旧调用方是未知字段：传 null 时用 COALESCE 保留库里已有值，避免旧 UI 保存把 M1 数据抹掉。
            setNullableString(pstmt, 4, session.getClientId());
            pstmt.setString(5, session.getStatus());
            setNullableString(pstmt, 6, session.getLocalStartedAt());
            setNullableString(pstmt, 7, session.getEndedAt());
            setNullableString(pstmt, 8, session.getZoneId());
            pstmt.setInt(9, session.getRevision());
            // v8 字段：旧调用方为 null 时用 COALESCE 保留库里已有值，避免更新把稳定 ID 抹掉。
            setNullableString(pstmt, 10, session.getUuid());
            setNullableString(pstmt, 11, session.getProfileId());
            setNullableString(pstmt, 12, session.getSourceWorkoutUuid());
            int sourceRevision = Math.max(0, session.getSourcePrescriptionRevision());
            pstmt.setInt(13, sourceRevision);
            pstmt.setInt(14, sourceRevision);
            setNullableDate(pstmt, 15, session.getSourcePlannedDate());
            pstmt.setInt(16, sessionId);
            pstmt.executeUpdate();
        }
        saveTrainingRecords(conn, sessionId, session);
    }

    /**
     * 获取会话ID
     */
    private int getSessionId(int planId, LocalDate date) {
        String selectSQL = "SELECT id FROM training_session WHERE plan_id = ? AND training_date = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setInt(1, planId);
            pstmt.setDate(2, Date.valueOf(date));
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("id");
                }
            }
        } catch (SQLException e) {
            AppLog.warn("获取会话ID失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        return -1;
    }
    
    private static void setNullableDate(PreparedStatement pstmt, int index, LocalDate value)
            throws SQLException {
        if (value == null) {
            pstmt.setNull(index, Types.VARCHAR);
        } else {
            pstmt.setString(index, value.toString());
        }
    }

    /** 统一表达可空文本参数：null 写成 SQL NULL，而不是空串或 "null"。 */
    private static void setNullableString(PreparedStatement pstmt, int index, String value) throws SQLException {
        if (value == null) {
            pstmt.setNull(index, Types.VARCHAR);
        } else {
            pstmt.setString(index, value);
        }
    }

    /**
     * 计算训练时长（分钟）
     * 这里使用简单的估算：每个记录约5分钟，可以根据实际情况调整
     */
    private int calculateDuration(TrainingSession session) {
        if (session == null || session.isEmpty()) {
            return 0;
        }
        // 简单估算：每个记录约5分钟
        return session.getRecords().size() * 5;
    }
    
    /**
     * 一次 SQL 查询返回“计划名 → 会话数”，避免刷新计划列表时逐计划查询。
     *
     * @return 计划名到会话数的映射
     */
    public Map<String, Integer> getSessionCountsByPlanName() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        String sql = """
            SELECT p.name AS plan_name, COUNT(s.id) AS session_count
            FROM training_plan p
            LEFT JOIN training_session s ON s.plan_id = p.id
            GROUP BY p.id, p.name
            """;
        try (Connection conn = Database.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                counts.put(rs.getString("plan_name"), rs.getInt("session_count"));
            }
        } catch (SQLException e) {
            AppLog.error("统计计划会话数失败", e);
        }
        return counts;
    }

    /**
     * 根据计划名称加载所有训练记录
     * 注意：此方法只加载会话级别的信息，具体的训练记录需要从内存中的 TrainingPlan 获取
     * 
     * @param planName 计划名称
     * @return 训练会话日期列表
     */
    public List<LocalDate> loadSessionDates(String planName) {
        List<LocalDate> dates = new ArrayList<>();
        
        int planId = getPlanIdByName(planName);
        if (planId == -1) {
            return dates;
        }
        
        String selectSQL = "SELECT training_date FROM training_session WHERE plan_id = ? ORDER BY training_date DESC";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setInt(1, planId);
            
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Date date = rs.getDate("training_date");
                    if (date != null) {
                        dates.add(date.toLocalDate());
                    }
                }
            }
        } catch (SQLException e) {
            AppLog.warn("加载训练记录失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return dates;
    }
    
    /**
     * 删除训练记录
     * 
     * @param plan 训练计划
     * @param session 要删除的训练会话
     * @return 如果删除成功返回true
     */
    public boolean deleteSession(TrainingPlan plan, TrainingSession session) {
        if (plan == null || session == null) {
            return false;
        }
        return Database.inTransaction(conn -> {
            int planId = findPlanId(conn, plan.getName());
            if (planId == -1) {
                return false;
            }
            // 优先按稳定身份删除，避免同一天有多条不同来源会话时误删整日记录。
            if (session.getClientId() != null && !session.getClientId().isBlank()) {
                try (PreparedStatement pstmt = conn.prepareStatement(
                        "DELETE FROM training_session WHERE plan_id = ? AND client_id = ?")) {
                    pstmt.setInt(1, planId);
                    pstmt.setString(2, session.getClientId());
                    return pstmt.executeUpdate() > 0;
                }
            }
            if (session.getUuid() != null && !session.getUuid().isBlank()) {
                try (PreparedStatement pstmt = conn.prepareStatement(
                        "DELETE FROM training_session WHERE plan_id = ? AND uuid = ?")) {
                    pstmt.setInt(1, planId);
                    pstmt.setString(2, session.getUuid());
                    return pstmt.executeUpdate() > 0;
                }
            }
            if (session.getSourceWorkoutUuid() != null
                    && !session.getSourceWorkoutUuid().isBlank()) {
                try (PreparedStatement pstmt = conn.prepareStatement(
                        "DELETE FROM training_session WHERE plan_id = ? AND training_date = ?"
                                + " AND source_workout_uuid = ? AND source_prescription_revision = ?")) {
                    pstmt.setInt(1, planId);
                    pstmt.setDate(2, Date.valueOf(session.getDate()));
                    pstmt.setString(3, session.getSourceWorkoutUuid());
                    pstmt.setInt(4, session.getSourcePrescriptionRevision());
                    return pstmt.executeUpdate() > 0;
                }
            }
            try (PreparedStatement pstmt = conn.prepareStatement(
                    "DELETE FROM training_session WHERE id = (SELECT id FROM training_session"
                            + " WHERE plan_id = ? AND training_date = ? ORDER BY id LIMIT 1)")) {
                pstmt.setInt(1, planId);
                pstmt.setDate(2, Date.valueOf(session.getDate()));
                return pstmt.executeUpdate() > 0;
            }
        }, "删除训练记录失败");
    }

    /**
     * 加载训练会话的完整数据（包括训练记录和训练组）
     * 
     * @param plan 训练计划
     * @param sessionDate 会话日期
     * @return 加载的训练会话，如果不存在或加载失败返回null
     */
    /**
     * 编辑已有会话：按会话自身身份定位并**原地更新**（允许修改训练日期），
     * 会话行与记录/组在**同一个事务**里提交，避免「先新增后删除」产生重复记录。
     *
     * <p>身份定位顺序：持久 uuid → clientId → 来源日程 UUID + 处方 revision + 原日期。
     * 三者都缺失或都查不到时抛 {@link StorageException}，绝不退化为「按日期找一条覆盖」。
     * 修改日期时保留原始来源、计划日期、实际时间线与组级证据（由调用方在对象上携带）。</p>
     *
     * @param plan     训练计划
     * @param original 内存中的原会话（提供身份，不修改）
     * @param updated  编辑后的会话（新日期/标题/记录；身份字段应与 original 一致）
     * @return 被更新的数据库会话 ID
     */
    public int updateSessionByIdentity(TrainingPlan plan, TrainingSession original, TrainingSession updated) {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            throw new StorageException("训练计划不能为空");
        }
        if (original == null || updated == null) {
            throw new StorageException("训练会话不能为空");
        }
        if (updated.getDate() == null) {
            throw new StorageException("训练日期不能为空");
        }
        if (updated.isEmpty()) {
            throw new StorageException("训练会话不能为空");
        }
        return Database.inTransaction(conn -> {
            int planId = findPlanId(conn, plan.getName());
            if (planId == -1) {
                throw new StorageException("训练计划不存在：" + plan.getName());
            }
            int sessionId = findSessionIdByIdentity(conn, planId, original);
            if (sessionId == -1) {
                throw new StorageException("无法按会话身份定位训练记录，拒绝按日期覆盖");
            }
            // 旧调用方内存对象可能缺 uuid/clientId：从库里回读，保证编辑后身份不丢。
            hydrateSessionIdentity(conn, sessionId, updated);
            updateSessionInPlace(conn, sessionId, updated);
            return sessionId;
        }, "编辑训练记录失败");
    }

    /**
     * 回收站恢复：按快照携带的原始身份重新插入会话，保留 uuid/clientId/来源日程/计划日期/
     * 实际时间线/组级证据；同 uuid 或 clientId 已存在时幂等返回既有会话 ID，不合并、不重复。
     *
     * @param plan     训练计划
     * @param snapshot 删除前的会话快照
     * @return 恢复后的会话 ID（幂等命中时为既有 ID）
     */
    public int restoreSession(TrainingPlan plan, TrainingSession snapshot) {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            throw new StorageException("训练计划不能为空");
        }
        if (snapshot == null || snapshot.isEmpty()) {
            throw new StorageException("恢复的训练记录不能为空");
        }
        return Database.inTransaction(conn -> {
            int planId = findPlanId(conn, plan.getName());
            if (planId == -1) {
                planId = insertPlan(conn, plan.getName());
            }
            int existing = findSessionIdByIdentity(conn, planId, snapshot);
            if (existing != -1) {
                return existing;
            }
            return insertSession(conn, planId, snapshot);
        }, "恢复训练记录失败");
    }

    /** 身份定位：uuid → clientId → 来源(UUID+revision)+原日期；都不匹配返回 -1。 */
    private int findSessionIdByIdentity(Connection conn, int planId, TrainingSession session)
            throws SQLException {
        String uuid = session.getUuid();
        if (uuid != null && !uuid.isBlank()) {
            try (PreparedStatement pstmt = conn.prepareStatement(
                    "SELECT id FROM training_session WHERE plan_id = ? AND uuid = ?")) {
                pstmt.setInt(1, planId);
                pstmt.setString(2, uuid.trim());
                try (ResultSet rs = pstmt.executeQuery()) {
                    if (rs.next()) {
                        return rs.getInt(1);
                    }
                }
            }
        }
        String clientId = session.getClientId();
        if (clientId != null && !clientId.isBlank()) {
            int byClient = findSessionIdByClientId(conn, planId, clientId);
            if (byClient != -1) {
                return byClient;
            }
        }
        String sourceUuid = session.getSourceWorkoutUuid();
        if (sourceUuid != null && !sourceUuid.isBlank() && session.getDate() != null) {
            return findSessionId(conn, planId, session.getDate(), sourceUuid,
                    session.getSourcePrescriptionRevision());
        }
        return -1;
    }

    /** 回读稳定身份并补到内存对象上；已有值不覆盖。 */
    private void hydrateSessionIdentity(Connection conn, int sessionId, TrainingSession session)
            throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT uuid, client_id, profile_id, source_workout_uuid, source_prescription_revision, "
                        + "source_planned_date, local_started_at, ended_at, zone_id "
                        + "FROM training_session WHERE id = ?")) {
            pstmt.setInt(1, sessionId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                if (session.getUuid() == null || session.getUuid().isBlank()) {
                    session.setUuid(rs.getString("uuid"));
                }
                if (session.getClientId() == null || session.getClientId().isBlank()) {
                    session.setClientId(rs.getString("client_id"));
                }
                if (session.getProfileId() == null || session.getProfileId().isBlank()) {
                    session.setProfileId(rs.getString("profile_id"));
                }
                if (session.getSourceWorkoutUuid() == null || session.getSourceWorkoutUuid().isBlank()) {
                    session.setSourceWorkoutUuid(rs.getString("source_workout_uuid"));
                }
                if (session.getSourcePrescriptionRevision() <= 0) {
                    session.setSourcePrescriptionRevision(rs.getInt("source_prescription_revision"));
                }
                if (session.getSourcePlannedDate() == null) {
                    session.setSourcePlannedDate(readDate(rs.getString("source_planned_date")));
                }
                if (session.getLocalStartedAt() == null || session.getLocalStartedAt().isBlank()) {
                    session.setLocalStartedAt(rs.getString("local_started_at"));
                }
                if (session.getEndedAt() == null || session.getEndedAt().isBlank()) {
                    session.setEndedAt(rs.getString("ended_at"));
                }
                if (session.getZoneId() == null || session.getZoneId().isBlank()) {
                    session.setZoneId(rs.getString("zone_id"));
                }
            }
        }
    }

    /** 原地更新会话行（含 training_date），保留调用方未提供的历史来源/时间字段。 */
    private void updateSessionInPlace(Connection conn, int sessionId, TrainingSession session)
            throws SQLException {
        String updateSQL = """
            UPDATE training_session
            SET training_date = ?, title = ?, duration = ?, total_volume = ?,
                client_id = COALESCE(?, client_id),
                status = ?,
                local_started_at = COALESCE(?, local_started_at),
                ended_at = COALESCE(?, ended_at),
                zone_id = COALESCE(?, zone_id),
                revision = ?,
                uuid = COALESCE(?, uuid),
                profile_id = COALESCE(?, profile_id),
                source_workout_uuid = COALESCE(?, source_workout_uuid),
                source_prescription_revision = CASE WHEN ? > 0 THEN ? ELSE source_prescription_revision END,
                source_planned_date = COALESCE(?, source_planned_date)
            WHERE id = ?
            """;
        try (PreparedStatement pstmt = conn.prepareStatement(updateSQL)) {
            pstmt.setDate(1, Date.valueOf(session.getDate()));
            pstmt.setString(2, session.getTitle() == null ? "" : session.getTitle());
            pstmt.setInt(3, calculateDuration(session));
            pstmt.setDouble(4, session.getTotalVolume());
            setNullableString(pstmt, 5, session.getClientId());
            pstmt.setString(6, session.getStatus());
            setNullableString(pstmt, 7, session.getLocalStartedAt());
            setNullableString(pstmt, 8, session.getEndedAt());
            setNullableString(pstmt, 9, session.getZoneId());
            pstmt.setInt(10, session.getRevision());
            setNullableString(pstmt, 11, session.getUuid());
            setNullableString(pstmt, 12, session.getProfileId());
            setNullableString(pstmt, 13, session.getSourceWorkoutUuid());
            int sourceRevision = Math.max(0, session.getSourcePrescriptionRevision());
            pstmt.setInt(14, sourceRevision);
            pstmt.setInt(15, sourceRevision);
            setNullableDate(pstmt, 16, session.getSourcePlannedDate());
            pstmt.setInt(17, sessionId);
            pstmt.executeUpdate();
        }
        saveTrainingRecords(conn, sessionId, session);
    }

    private static LocalDate readDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.substring(0, Math.min(10, text.length())));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

        public TrainingSession loadSession(TrainingPlan plan, LocalDate sessionDate) {
        if (plan == null || sessionDate == null) {
            return null;
        }
        
        int planId = getPlanIdByName(plan.getName());
        if (planId == -1) {
            return null;
        }
        
        String selectSessionSQL = """
            SELECT id, title, client_id, status, local_started_at, ended_at, zone_id, revision,
                   uuid, profile_id, source_workout_uuid, source_prescription_revision,
                   source_planned_date
            FROM training_session
            WHERE plan_id = ? AND training_date = ?
            ORDER BY id
            """;
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSessionSQL)) {
            
            pstmt.setInt(1, planId);
            pstmt.setDate(2, Date.valueOf(sessionDate));
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    int sessionId = rs.getInt("id");
                    TrainingSession session = new TrainingSession(sessionDate, rs.getString("title"));
                    session.setClientId(rs.getString("client_id"));
                    session.setStatus(rs.getString("status"));
                    session.setLocalStartedAt(rs.getString("local_started_at"));
                    session.setEndedAt(rs.getString("ended_at"));
                    session.setZoneId(rs.getString("zone_id"));
                    session.setRevision(rs.getInt("revision"));
                    session.setUuid(rs.getString("uuid"));
                    session.setProfileId(rs.getString("profile_id"));
                    session.setSourceWorkoutUuid(rs.getString("source_workout_uuid"));
                    session.setSourcePrescriptionRevision(rs.getInt("source_prescription_revision"));
                    String plannedDate = rs.getString("source_planned_date");
                    if (plannedDate != null && !plannedDate.isBlank()) {
                        try {
                            session.setSourcePlannedDate(LocalDate.parse(plannedDate.substring(0,
                                    Math.min(10, plannedDate.length()))));
                        } catch (RuntimeException ignored) {
                            session.setSourcePlannedDate(null);
                        }
                    }
                    
                    // 加载训练记录
                    loadTrainingRecords(conn, sessionId, session, plan);
                    
                    return session;
                }
            }
        } catch (SQLException e) {
            AppLog.warn("加载训练会话失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return null;
    }
    
    /** 同一天的全部训练会话（不同来源必须独立保留，不能只返回第一条）。 */
    public List<TrainingSession> loadSessions(TrainingPlan plan, LocalDate sessionDate) {
        List<TrainingSession> result = new ArrayList<>();
        if (plan == null || sessionDate == null) {
            return result;
        }
        int planId = getPlanIdByName(plan.getName());
        if (planId == -1) {
            return result;
        }
        String sql = """
            SELECT id, title, client_id, status, local_started_at, ended_at, zone_id, revision,
                   uuid, profile_id, source_workout_uuid, source_prescription_revision,
                   source_planned_date
            FROM training_session
            WHERE plan_id = ? AND training_date = ?
            ORDER BY id
            """;
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, planId);
            pstmt.setDate(2, Date.valueOf(sessionDate));
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    result.add(sessionFromRow(conn, plan, rs, sessionDate));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("加载训练会话失败", e);
        }
        return result;
    }

    /** 按稳定 clientId 加载会话（重复保存/同步幂等使用），不存在返回 null。 */
    public TrainingSession loadSessionByClientId(TrainingPlan plan, String clientId) {
        if (plan == null || clientId == null || clientId.isBlank()) {
            return null;
        }
        String planName = plan.getName();
        if (planName == null || planName.isBlank()) {
            return null;
        }
        String sql = """
            SELECT s.id, s.training_date, s.title, s.client_id, s.status, s.local_started_at,
                   s.ended_at, s.zone_id, s.revision, s.uuid, s.profile_id,
                   s.source_workout_uuid, s.source_prescription_revision, s.source_planned_date
            FROM training_session s
            JOIN training_plan p ON p.id = s.plan_id
            WHERE p.name = ? AND s.client_id = ?
            """;
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, planName.trim());
            pstmt.setString(2, clientId.trim());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Date date = rs.getDate("training_date");
                return sessionFromRow(conn, plan, rs, date == null ? null : date.toLocalDate());
            }
        } catch (SQLException e) {
            throw new StorageException("按 clientId 加载训练会话失败", e);
        }
    }

    /** 兼容按计划名调用的旧签名。 */
    public TrainingSession loadSessionByClientId(String planName, String clientId) {
        if (planName == null || planName.isBlank()) {
            return null;
        }
        return loadSessionByClientId(new TrainingPlan(planName.trim()), clientId);
    }

    /** 共享行映射：字段与 loadSession 保持一致，来源/计划日期一起恢复。 */
    private TrainingSession sessionFromRow(Connection conn, TrainingPlan plan, ResultSet rs,
                                           LocalDate date) throws SQLException {
        int sessionId = rs.getInt("id");
        TrainingSession session = new TrainingSession(date, rs.getString("title"));
        session.setClientId(rs.getString("client_id"));
        session.setStatus(rs.getString("status"));
        session.setLocalStartedAt(rs.getString("local_started_at"));
        session.setEndedAt(rs.getString("ended_at"));
        session.setZoneId(rs.getString("zone_id"));
        session.setRevision(rs.getInt("revision"));
        session.setUuid(rs.getString("uuid"));
        session.setProfileId(rs.getString("profile_id"));
        session.setSourceWorkoutUuid(rs.getString("source_workout_uuid"));
        session.setSourcePrescriptionRevision(rs.getInt("source_prescription_revision"));
        String plannedDate = rs.getString("source_planned_date");
        if (plannedDate != null && !plannedDate.isBlank()) {
            try {
                session.setSourcePlannedDate(LocalDate.parse(plannedDate.substring(0,
                        Math.min(10, plannedDate.length()))));
            } catch (RuntimeException ignored) {
                session.setSourcePlannedDate(null);
            }
        }
        loadTrainingRecords(conn, sessionId, session, plan);
        return session;
    }

    /**
     * 加载训练记录详情
     */
    private void loadTrainingRecords(Connection conn, int sessionId, TrainingSession session, TrainingPlan plan) throws SQLException {
        String selectRecordsSQL = """
            SELECT id, exercise_name, rpe, velocity, rest_seconds, uuid
            FROM training_record
            WHERE session_id = ?
            ORDER BY id
            """;
        
        String selectSetsSQL = """
            SELECT set_order, weight, reps, warmup, rpe, rir, rest_seconds, failed,
                   client_id, state, revision, completed_at, uuid
            FROM training_set
            WHERE record_id = ?
            ORDER BY set_order
            """;
        
        try (PreparedStatement recordStmt = conn.prepareStatement(selectRecordsSQL);
             PreparedStatement setStmt = conn.prepareStatement(selectSetsSQL)) {
            
            recordStmt.setInt(1, sessionId);
            
            try (ResultSet recordRs = recordStmt.executeQuery()) {
                while (recordRs.next()) {
                    int recordId = recordRs.getInt("id");
                    String exerciseName = recordRs.getString("exercise_name");
                    double rpe = recordRs.getDouble("rpe");
                    double velocity = recordRs.getDouble("velocity");
                    int restSeconds = recordRs.getInt("rest_seconds");
                    String recordUuid = recordRs.getString("uuid");
                    
                    // 从计划中查找动作；动作库缺失时创建占位动作，绝不丢弃历史记录
                    Exercise exercise = plan.getExerciseByName(exerciseName);
                    if (exercise == null) {
                        exercise = new Exercise(exerciseName, MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT);
                        plan.addExercise(exercise);
                        AppLog.warn("动作库缺少动作 \"" + exerciseName + "\"，已创建占位动作并保留训练记录");
                    }
                    
                    // 加载训练组
                    List<TrainingSet> sets = new ArrayList<>();
                    setStmt.setInt(1, recordId);
                    
                    try (ResultSet setRs = setStmt.executeQuery()) {
                        while (setRs.next()) {
                            double weight = setRs.getDouble("weight");
                            int reps = setRs.getInt("reps");
                            TrainingSet set = new TrainingSet(weight, reps);
                            set.setWarmup(setRs.getInt("warmup") != 0);
                            double setRpe = setRs.getDouble("rpe");
                            if (!setRs.wasNull()) {
                                set.setRpe(setRpe);
                            }
                            double setRir = setRs.getDouble("rir");
                            if (!setRs.wasNull()) {
                                set.setRir(setRir);
                            }
                            set.setRestSeconds(setRs.getInt("rest_seconds"));
                            set.setFailed(setRs.getInt("failed") != 0);
                            set.setClientId(setRs.getString("client_id"));
                            set.setState(setRs.getString("state"));
                            set.setRevision(setRs.getInt("revision"));
                            set.setCompletedAt(setRs.getString("completed_at"));
                            set.setUuid(setRs.getString("uuid"));
                            sets.add(set);
                        }
                    }
                    
                    if (!sets.isEmpty()) {
                        TrainingRecord record = new TrainingRecord(exercise, sets, rpe, velocity);
                        record.setRestSeconds(restSeconds);
                        record.setUuid(recordUuid);
                        session.addRecord(record);
                    }
                }
            }
        }
    }
    
    /**
     * 加载计划的所有训练会话
     * 
     * @param plan 训练计划
     */
    public void loadAllSessions(TrainingPlan plan) {
        List<TrainingSession> loaded = loadAllSessionsList(plan);
        if (loaded == null || plan == null) {
            return;
        }
        plan.clearSessions();
        for (TrainingSession session : loaded) {
            plan.addSession(session);
        }
    }

    /** 加载全部会话但由调用方决定何时替换内存模型（启动后台线程安全使用）。 */
    public List<TrainingSession> loadAllSessionsList(TrainingPlan plan) {
        List<TrainingSession> loaded = new ArrayList<>();
        if (plan == null) {
            return loaded;
        }
        int planId = getPlanIdByName(plan.getName());
        if (planId == -1) {
            return loaded;
        }
        String sql = """
            SELECT id, training_date, title, client_id, status, local_started_at, ended_at,
                   zone_id, revision, uuid, profile_id, source_workout_uuid,
                   source_prescription_revision, source_planned_date
            FROM training_session
            WHERE plan_id = ?
            ORDER BY training_date, id
            """;
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, planId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Date date = rs.getDate("training_date");
                    if (date == null) {
                        continue;
                    }
                    loaded.add(sessionFromRow(conn, plan, rs, date.toLocalDate()));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("加载训练会话失败", e);
        }
        return loaded;
    }
    
    /**
     * 检查训练会话是否已存在于数据库
     * 
     * @param plan 训练计划
     * @param session 训练会话
     * @return 如果存在返回true
     */
    public boolean sessionExists(TrainingPlan plan, TrainingSession session) {
        if (plan == null || session == null) {
            return false;
        }
        
        int planId = getPlanIdByName(plan.getName());
        if (planId == -1) {
            return false;
        }
        
        return getSessionId(planId, session.getDate()) != -1;
    }
}

