package storage;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import util.AppLog;

/**
 * SQLite数据库训练计划存储类
 * 使用SQLite数据库保存和加载训练计划
 */
public class DatabaseTrainingPlanStorage {
    
    // 静态初始化块：加载 SQLite JDBC 驱动
    static {
        try {
            Class.forName("org.sqlite.JDBC");
            AppLog.info("SQLite JDBC 驱动加载成功");
        } catch (ClassNotFoundException e) {
            AppLog.warn("错误：无法加载 SQLite JDBC 驱动！");
            AppLog.warn("请确保 sqlite-jdbc-3.x.x.jar 文件已添加到项目的 classpath 中。");
            AppLog.warn("详细错误: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
    }
    
    /**
     * 初始化数据库，创建表结构
     */
    public DatabaseTrainingPlanStorage() {
        Database.initialize();
    }
    
    /**
     * 获取数据库连接
     */
    private Connection getConnection() throws SQLException {
        return Database.getConnection();
    }
    
    /**
     * 保存训练计划到数据库
     * @param planName 计划名称
     * @param description 计划描述（可为null）
     * @return 保存的计划ID，如果失败返回-1
     */
    public int savePlan(String planName, String description) {
        if (planName == null || planName.trim().isEmpty()) {
            throw new IllegalArgumentException("计划名称不能为空");
        }
        
        String insertSQL = "INSERT INTO training_plan (name, description, uuid, profile_id)"
                + " VALUES (?, ?, ?, ?)";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(insertSQL, Statement.RETURN_GENERATED_KEYS)) {
            
            pstmt.setString(1, planName.trim());
            pstmt.setString(2, description != null ? description.trim() : null);
            pstmt.setString(3, UUID.randomUUID().toString());
            pstmt.setString(4, Database.DEFAULT_PROFILE_ID);
            
            int affectedRows = pstmt.executeUpdate();
            if (affectedRows == 0) {
                throw new StorageException("保存训练计划失败：没有写入任何行");
            }

            try (ResultSet generatedKeys = pstmt.getGeneratedKeys()) {
                if (generatedKeys.next()) {
                    return generatedKeys.getInt(1);
                }
            }
            throw new StorageException("保存训练计划失败：未获得生成的计划ID");
        } catch (SQLException e) {
            AppLog.error("保存训练计划失败", e);
            throw new StorageException("保存训练计划失败", e);
        }
    }
    
    /** 保存计划定义（动作顺序/肌群/动作类型）到 SQLite；计划行不存在时自动创建。 */
    public void savePlanDefinition(TrainingPlan plan) {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            throw new IllegalArgumentException("计划不能为空");
        }
        Database.inTransaction(connection -> {
            int planId;
            String planUuid;
            // v8：计划行带稳定 uuid 与默认档案；旧库/外部写入缺 uuid 时生成并回写一次。
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id, uuid FROM training_plan WHERE name = ?")) {
                select.setString(1, plan.getName());
                try (ResultSet rs = select.executeQuery()) {
                    if (rs.next()) {
                        planId = rs.getInt("id");
                        planUuid = rs.getString("uuid");
                    } else {
                        planUuid = newUuid(plan.getUuid());
                        try (PreparedStatement insert = connection.prepareStatement(
                                "INSERT INTO training_plan (name, description, uuid, profile_id)"
                                        + " VALUES (?, ?, ?, ?)",
                                Statement.RETURN_GENERATED_KEYS)) {
                            insert.setString(1, plan.getName());
                            insert.setString(2, "");
                            insert.setString(3, planUuid);
                            insert.setString(4, Database.DEFAULT_PROFILE_ID);
                            insert.executeUpdate();
                            try (ResultSet keys = insert.getGeneratedKeys()) {
                                if (!keys.next()) {
                                    throw new SQLException("保存计划失败：未获得计划ID");
                                }
                                planId = keys.getInt(1);
                            }
                        }
                    }
                }
            }
            if (planUuid == null || planUuid.isBlank()) {
                planUuid = UUID.randomUUID().toString();
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE training_plan SET uuid = ? WHERE id = ?")) {
                    update.setString(1, planUuid);
                    update.setInt(2, planId);
                    update.executeUpdate();
                }
            }
            plan.setUuid(planUuid);
            try (PreparedStatement deleteSets = connection.prepareStatement(
                    "DELETE FROM plan_set WHERE plan_id = ?");
                 PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM plan_exercise WHERE plan_id = ?")) {
                deleteSets.setInt(1, planId);
                deleteSets.executeUpdate();
                delete.setInt(1, planId);
                delete.executeUpdate();
            }
            // M2：新写入同时解析稳定 exercise_id；未知名称注册确定性 USER 动作，历史名称列继续保留。
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group, exercise_type, exercise_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?)")) {
                int order = 1;
                for (Exercise exercise : plan.getExercises()) {
                    insert.setInt(1, planId);
                    insert.setInt(2, order++);
                    insert.setString(3, exercise.getName());
                    insert.setString(4, exercise.getMuscleGroup().name());
                    insert.setString(5, exercise.getExerciseType().name());
                    insert.setString(6, ExerciseIdLookup.resolveOrCreate(connection, exercise));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement insertSet = connection.prepareStatement(
                    "INSERT INTO plan_set (plan_id, exercise_name, set_order, weight, reps, warmup, rpe, rir, rest_seconds, failed) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                for (Exercise exercise : plan.getExercises()) {
                    java.util.List<model.TrainingSet> sets = plan.getPlannedSets(exercise.getName());
                    int order = 1;
                    for (model.TrainingSet set : sets) {
                        insertSet.setInt(1, planId);
                        insertSet.setString(2, exercise.getName());
                        insertSet.setInt(3, order++);
                        insertSet.setDouble(4, set.getWeight());
                        insertSet.setInt(5, set.getReps());
                        insertSet.setInt(6, set.isWarmup() ? 1 : 0);
                        if (set.getRpe() == null) {
                            insertSet.setNull(7, Types.REAL);
                        } else {
                            insertSet.setDouble(7, set.getRpe());
                        }
                        if (set.getRir() == null) {
                            insertSet.setNull(8, Types.REAL);
                        } else {
                            insertSet.setDouble(8, set.getRir());
                        }
                        insertSet.setInt(9, set.getRestSeconds());
                        insertSet.setInt(10, set.isFailed() ? 1 : 0);
                        insertSet.addBatch();
                    }
                }
                insertSet.executeBatch();
            }
            return null;
        }, "保存计划定义失败");
    }

    /** 读取计划定义；不存在或无动作时返回 null，让调用方回退旧文件。 */
    public TrainingPlan loadPlanDefinition(String planName) {
        if (planName == null || planName.isBlank() || !planExists(planName)) {
            return null;
        }
        String sql = "SELECT e.name, e.muscle_group, e.exercise_type FROM plan_exercise e "
                + "JOIN training_plan p ON p.id = e.plan_id WHERE p.name = ? ORDER BY e.sort_order";
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, planName);
            TrainingPlan plan = new TrainingPlan(planName);
            plan.setUuid(loadOrCreatePlanUuid(conn, planName));
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    MuscleGroup group = parseEnum(MuscleGroup.class, rs.getString("muscle_group"), MuscleGroup.OTHERS);
                    ExerciseType type = parseEnum(ExerciseType.class, rs.getString("exercise_type"),
                            ExerciseType.BODYWEIGHT);
                    plan.addExercise(new Exercise(rs.getString("name"), group, type));
                }
            }
            if (plan.getExercises().isEmpty()) {
                return null;
            }
            loadPlannedSets(conn, planName, plan);
            return plan;
        } catch (SQLException e) {
            AppLog.error("读取计划定义失败", e);
            return null;
        }
    }

    /**
     * 读取计划的稳定 uuid；旧数据为空时生成并回写一次（不每次读都生成不同值）。
     *
     * <p>迁移已为所有旧计划回填 uuid，本方法只兜住「迁移后由外部 SQL 写入的空 uuid」等边界。</p>
     */
    private String loadOrCreatePlanUuid(Connection conn, String planName) throws SQLException {
        String uuid = null;
        try (PreparedStatement select = conn.prepareStatement(
                "SELECT uuid FROM training_plan WHERE name = ?")) {
            select.setString(1, planName);
            try (ResultSet rs = select.executeQuery()) {
                if (rs.next()) {
                    uuid = rs.getString("uuid");
                }
            }
        }
        if (uuid != null && !uuid.isBlank()) {
            return uuid.trim();
        }
        String generated = UUID.randomUUID().toString();
        try (PreparedStatement update = conn.prepareStatement(
                "UPDATE training_plan SET uuid = ? WHERE name = ? AND (uuid IS NULL OR trim(uuid) = ?)")) {
            update.setString(1, generated);
            update.setString(2, planName);
            update.setString(3, "");
            update.executeUpdate();
        }
        return generated;
    }

    /** 计划 uuid：已有值沿用，空值生成新 UUID。 */
    private static String newUuid(String candidate) {
        return candidate == null || candidate.isBlank() ? UUID.randomUUID().toString() : candidate.trim();
    }

    private void loadPlannedSets(Connection conn, String planName, TrainingPlan plan) throws SQLException {
        String sql = "SELECT s.exercise_name, s.weight, s.reps, s.warmup, s.rpe, s.rir, s.rest_seconds, s.failed "
                + "FROM plan_set s JOIN training_plan p ON p.id = s.plan_id "
                + "WHERE p.name = ? ORDER BY s.exercise_name, s.set_order";
        java.util.Map<String, java.util.List<model.TrainingSet>> grouped = new java.util.LinkedHashMap<>();
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, planName);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    model.TrainingSet set = new model.TrainingSet(rs.getDouble("weight"), rs.getInt("reps"));
                    set.setWarmup(rs.getInt("warmup") != 0);
                    double rpe = rs.getDouble("rpe");
                    if (!rs.wasNull()) {
                        set.setRpe(rpe);
                    }
                    double rir = rs.getDouble("rir");
                    if (!rs.wasNull()) {
                        set.setRir(rir);
                    }
                    set.setRestSeconds(rs.getInt("rest_seconds"));
                    set.setFailed(rs.getInt("failed") != 0);
                    grouped.computeIfAbsent(rs.getString("exercise_name"), key -> new ArrayList<>()).add(set);
                }
            }
        }
        grouped.forEach(plan::setPlannedSets);
    }

    /** 计划名 → 已保存动作数。界面列表用它，不再依赖 training_plans.dat。 */
    public java.util.Map<String, Integer> getExerciseCountsByPlanName() {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        String sql = """
                SELECT p.name AS plan_name, COUNT(e.id) AS exercise_count
                FROM training_plan p
                LEFT JOIN plan_exercise e ON e.plan_id = p.id
                GROUP BY p.id, p.name
                """;
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                counts.put(rs.getString("plan_name"), rs.getInt("exercise_count"));
            }
        } catch (SQLException e) {
            AppLog.error("统计计划动作数失败", e);
        }
        return counts;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, E fallback) {
        try {
            return value == null ? fallback : Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    /**
     * 更新训练计划
     * @param id 计划ID
     * @param planName 计划名称
     * @param description 计划描述
     * @return 如果更新成功返回true
     */
    public boolean updatePlan(int id, String planName, String description) {
        if (planName == null || planName.trim().isEmpty()) {
            throw new IllegalArgumentException("计划名称不能为空");
        }
        
        String updateSQL = "UPDATE training_plan SET name = ?, description = ? WHERE id = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(updateSQL)) {
            
            pstmt.setString(1, planName.trim());
            pstmt.setString(2, description != null ? description.trim() : null);
            pstmt.setInt(3, id);
            
            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;
        } catch (SQLException e) {
            AppLog.error("更新训练计划失败", e);
            throw new StorageException("更新训练计划失败", e);
        }
    }
    
    /**
     * 根据ID删除训练计划
     * @param id 计划ID
     * @return 如果删除成功返回true
     */
    public boolean renamePlan(String oldName, String newName) {
        if (oldName == null || oldName.isBlank() || newName == null || newName.isBlank()) {
            return false;
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "UPDATE training_plan SET name = ? WHERE name = ?")) {
                stmt.setString(1, newName.trim());
                stmt.setString(2, oldName);
                return stmt.executeUpdate() > 0;
            }
        }, "重命名训练计划失败");
    }

    public boolean deletePlan(int id) {
        return Database.inTransaction(conn -> deletePlanCascade(conn, id), "删除训练计划失败");
    }

    /**
     * 删除计划及其所有训练会话/记录/组（单事务，避免留下孤儿数据）。
     */
    private boolean deletePlanCascade(Connection conn, int planId) throws SQLException {
        String deletePlanSets = "DELETE FROM plan_set WHERE plan_id = ?";
        String deletePlanExercises = "DELETE FROM plan_exercise WHERE plan_id = ?";
        String deleteSets = """
            DELETE FROM training_set
            WHERE record_id IN (
                SELECT id FROM training_record
                WHERE session_id IN (SELECT id FROM training_session WHERE plan_id = ?))
            """;
        String deleteRecords = """
            DELETE FROM training_record
            WHERE session_id IN (SELECT id FROM training_session WHERE plan_id = ?)
            """;
        String deleteSessions = "DELETE FROM training_session WHERE plan_id = ?";
        String deletePlan = "DELETE FROM training_plan WHERE id = ?";
        try (PreparedStatement planSetStmt = conn.prepareStatement(deletePlanSets);
             PreparedStatement planExerciseStmt = conn.prepareStatement(deletePlanExercises);
             PreparedStatement setStmt = conn.prepareStatement(deleteSets);
             PreparedStatement recordStmt = conn.prepareStatement(deleteRecords);
             PreparedStatement sessionStmt = conn.prepareStatement(deleteSessions);
             PreparedStatement planStmt = conn.prepareStatement(deletePlan)) {
            planSetStmt.setInt(1, planId);
            planSetStmt.executeUpdate();
            planExerciseStmt.setInt(1, planId);
            planExerciseStmt.executeUpdate();
            setStmt.setInt(1, planId);
            setStmt.executeUpdate();
            recordStmt.setInt(1, planId);
            recordStmt.executeUpdate();
            sessionStmt.setInt(1, planId);
            sessionStmt.executeUpdate();
            planStmt.setInt(1, planId);
            return planStmt.executeUpdate() > 0;
        }
    }

    /**
     * 根据名称删除训练计划
     * @param planName 计划名称
     * @return 如果删除成功返回true
     */
    public boolean deletePlanByName(String planName) {
        if (planName == null || planName.trim().isEmpty()) {
            return false;
        }
        return Database.inTransaction(conn -> {
            int planId;
            try (PreparedStatement select = conn.prepareStatement("SELECT id FROM training_plan WHERE name = ?")) {
                select.setString(1, planName.trim());
                try (ResultSet rs = select.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    planId = rs.getInt("id");
                }
            }
            return deletePlanCascade(conn, planId);
        }, "删除训练计划失败");
    }

    /**
     * 根据ID获取训练计划
     * @param id 计划ID
     * @return 训练计划信息，如果不存在返回null
     */
    public TrainingPlanInfo getPlanById(int id) {
        String selectSQL = "SELECT id, name, description, created_at FROM training_plan WHERE id = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setInt(1, id);
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new TrainingPlanInfo(
                        rs.getInt("id"),
                        rs.getString("name"),
                        rs.getString("description"),
                        rs.getString("created_at")
                    );
                }
            }
        } catch (SQLException e) {
            AppLog.warn("获取训练计划失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        return null;
    }
    
    /**
     * 根据名称获取训练计划
     * @param planName 计划名称
     * @return 训练计划信息，如果不存在返回null
     */
    public TrainingPlanInfo getPlanByName(String planName) {
        if (planName == null || planName.trim().isEmpty()) {
            return null;
        }
        
        String selectSQL = "SELECT id, name, description, created_at FROM training_plan WHERE name = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setString(1, planName.trim());
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new TrainingPlanInfo(
                        rs.getInt("id"),
                        rs.getString("name"),
                        rs.getString("description"),
                        rs.getString("created_at")
                    );
                }
            }
        } catch (SQLException e) {
            AppLog.warn("获取训练计划失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        return null;
    }
    
    /**
     * 获取所有训练计划
     * @return 所有训练计划信息列表
     */
    public List<TrainingPlanInfo> getAllPlans() {
        List<TrainingPlanInfo> plans = new ArrayList<>();
        String selectSQL = "SELECT id, name, description, created_at FROM training_plan ORDER BY created_at DESC";
        
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(selectSQL)) {
            
            while (rs.next()) {
                plans.add(new TrainingPlanInfo(
                    rs.getInt("id"),
                    rs.getString("name"),
                    rs.getString("description"),
                    rs.getString("created_at")
                ));
            }
        } catch (SQLException e) {
            AppLog.warn("获取所有训练计划失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return plans;
    }
    
    /**
     * 获取所有计划名称列表
     * @return 所有计划名称的列表
     */
    public List<String> getAllPlanNames() {
        List<String> planNames = new ArrayList<>();
        String selectSQL = "SELECT name FROM training_plan ORDER BY created_at DESC";
        
        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(selectSQL)) {
            
            while (rs.next()) {
                planNames.add(rs.getString("name"));
            }
        } catch (SQLException e) {
            AppLog.warn("获取所有计划名称失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return planNames;
    }
    
    /**
     * 检查计划是否存在
     * @param planName 计划名称
     * @return 如果存在返回true
     */
    public boolean planExists(String planName) {
        if (planName == null || planName.trim().isEmpty()) {
            return false;
        }
        
        String selectSQL = "SELECT COUNT(*) FROM training_plan WHERE name = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setString(1, planName.trim());
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1) > 0;
                }
            }
        } catch (SQLException e) {
            AppLog.warn("检查计划是否存在失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return false;
    }
    
    /**
     * 训练计划信息类
     */
    public static class TrainingPlanInfo {
        private final int id;
        private final String name;
        private final String description;
        private final String createdAt;
        
        public TrainingPlanInfo(int id, String name, String description, String createdAt) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.createdAt = createdAt;
        }
        
        public int getId() {
            return id;
        }
        
        public String getName() {
            return name;
        }
        
        public String getDescription() {
            return description;
        }
        
        public String getCreatedAt() {
            return createdAt;
        }
    }
}

