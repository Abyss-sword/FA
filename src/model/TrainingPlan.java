package model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 训练计划类
 * 包含训练动作列表和训练会话记录
 */
public class TrainingPlan {
    private String name;
    /** 计划持久稳定 ID（schema v8）；旧对象/旧数据为 null，由存储层生成并回写。 */
    private String uuid;
    private final List<Exercise> exercises = new ArrayList<>();
    private final List<TrainingSession> sessions = new ArrayList<>();
    private final BodyDataManager bodyDataManager = new BodyDataManager();
    /** 计划动作的默认组数据（新建计划时从录入窗口保存）。 */
    private final Map<String, List<TrainingSet>> plannedSets = new LinkedHashMap<>();

    /**
     * 构造函数
     * @param name 训练计划名称
     */
    public TrainingPlan(String name) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("训练计划名称不能为空");
        }
        this.name = name;
    }

    public void rename(String newName) {
        if (newName == null || newName.trim().isEmpty()) {
            throw new IllegalArgumentException("训练计划名称不能为空");
        }
        this.name = newName.trim();
    }

    /**
     * 添加训练动作
     */
    public void addExercise(Exercise e) {
        if (e == null) {
            throw new IllegalArgumentException("训练动作不能为null");
        }
        exercises.add(e);
    }

    public void setPlannedSets(String exerciseName, List<TrainingSet> sets) {
        if (exerciseName == null || exerciseName.isBlank()) {
            return;
        }
        plannedSets.put(exerciseName, sets == null ? new ArrayList<>() : new ArrayList<>(sets));
    }

    public List<TrainingSet> getPlannedSets(String exerciseName) {
        List<TrainingSet> sets = plannedSets.get(exerciseName);
        return sets == null ? new ArrayList<>() : new ArrayList<>(sets);
    }

    public void clearPlannedSets() {
        plannedSets.clear();
    }

    public Map<String, List<TrainingSet>> getAllPlannedSets() {
        Map<String, List<TrainingSet>> copy = new LinkedHashMap<>();
        plannedSets.forEach((name, sets) -> copy.put(name, new ArrayList<>(sets)));
        return copy;
    }

    /**
     * 获取所有训练动作
     */
    public List<Exercise> getExercises() {
        return new ArrayList<>(exercises);
    }

    /**
     * 添加训练会话
     */
    public void addSession(TrainingSession s) {
        if (s == null) {
            throw new IllegalArgumentException("训练会话不能为null");
        }
        sessions.add(s);
    }

    /**
     * 获取所有训练会话
     */
    public List<TrainingSession> getSessions() {
        return new ArrayList<>(sessions);
    }

    /**
     * 根据日期获取训练会话
     * @param date 日期
     * @return 该日期的训练会话，如果不存在则返回null
     */
    public TrainingSession getSessionByDate(LocalDate date) {
        if (date == null) {
            return null;
        }
        return sessions.stream()
                .filter(s -> s.getDate().equals(date))
                .findFirst()
                .orElse(null);
    }

    /** 同一天的全部训练会话（按加入顺序）；同日不同来源必须独立保留，不得只取第一条。 */
    public List<TrainingSession> getSessionsByDate(LocalDate date) {
        if (date == null) {
            return new ArrayList<>();
        }
        List<TrainingSession> result = new ArrayList<>();
        for (TrainingSession session : sessions) {
            if (session != null && date.equals(session.getDate())) {
                result.add(session);
            }
        }
        return result;
    }

    /** 按稳定 clientId 查找会话；用于重复保存幂等与草稿恢复，不按日期猜测。 */
    public TrainingSession findSessionByClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return null;
        }
        String target = clientId.trim();
        for (TrainingSession session : sessions) {
            if (session != null && target.equals(session.getClientId())) {
                return session;
            }
        }
        return null;
    }

    /**
     * 按「来源日程 UUID + 处方 revision」查找会话；只匹配同一稳定来源，
     * 不把同日其他日程或不同 revision 当成同一次训练。
     */
    public TrainingSession findSessionBySource(String sourceWorkoutUuid, int sourcePrescriptionRevision) {
        if (sourceWorkoutUuid == null || sourceWorkoutUuid.isBlank()) {
            return null;
        }
        String target = sourceWorkoutUuid.trim();
        for (TrainingSession session : sessions) {
            if (session != null && target.equals(session.getSourceWorkoutUuid())
                    && session.getSourcePrescriptionRevision() == sourcePrescriptionRevision) {
                return session;
            }
        }
        return null;
    }

    /** 按持久稳定 uuid 查找会话（编辑/恢复等身份定位用），找不到返回 null。 */
    public TrainingSession findSessionByUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return null;
        }
        String target = uuid.trim();
        for (TrainingSession session : sessions) {
            if (session != null && target.equals(session.getUuid())) {
                return session;
            }
        }
        return null;
    }

    /**
     * 根据名称获取训练动作
     * @param name 动作名称
     * @return 该名称的训练动作，如果不存在则返回null
     */
    public Exercise getExerciseByName(String name) {
        if (name == null) {
            return null;
        }
        return exercises.stream()
                .filter(e -> e.getName().equals(name))
                .findFirst()
                .orElse(null);
    }

    /**
     * 删除空会话（没有任何训练记录的会话）
     */
    public void removeEmptySessions() {
        sessions.removeIf(TrainingSession::isEmpty);
    }

    /**
     * 删除训练会话
     * @param session 要删除的会话
     * @return 如果成功删除返回true，如果会话不存在返回false
     */
    public boolean removeSession(TrainingSession session) {
        if (session == null) {
            return false;
        }
        return sessions.remove(session);
    }

    /**
     * 清空所有训练会话（保留动作列表）
     */
    public void clearSessions() {
        sessions.clear();
    }

    /**
     * 清空所有动作（保留训练会话）
     */
    public void clearExercises() {
        exercises.clear();
    }
    
    /**
     * 删除训练动作
     * 
     * @param exercise 要删除的动作
     * @return 如果成功删除返回true，如果动作不存在返回false
     */
    public boolean removeExercise(Exercise exercise) {
        if (exercise == null) {
            return false;
        }
        return exercises.remove(exercise);
    }
    
    /**
     * 检查动作是否被训练记录使用
     * 
     * @param exercise 要检查的动作
     * @return 如果动作被使用返回true，否则返回false
     */
    public boolean isExerciseUsed(Exercise exercise) {
        if (exercise == null) {
            return false;
        }
        return sessions.stream()
                .flatMap(session -> session.getRecords().stream())
                .anyMatch(record -> record.getExercise().equals(exercise));
    }
    
    /**
     * 获取使用指定动作的训练记录数量
     * 
     * @param exercise 要检查的动作
     * @return 使用该动作的训练记录数量
     */
    public int getExerciseUsageCount(Exercise exercise) {
        if (exercise == null) {
            return 0;
        }
        return (int) sessions.stream()
                .flatMap(session -> session.getRecords().stream())
                .filter(record -> record.getExercise().equals(exercise))
                .count();
    }
    
    /**
     * 更新动作（由于Exercise是不可变的，实际上是删除旧动作并添加新动作）
     * 注意：此方法不会更新已存在的训练记录中的动作引用
     * 
     * @param oldExercise 旧动作
     * @param newExercise 新动作
     * @return 如果成功更新返回true，如果旧动作不存在返回false
     */
    public boolean updateExercise(Exercise oldExercise, Exercise newExercise) {
        if (oldExercise == null || newExercise == null) {
            return false;
        }
        if (!exercises.contains(oldExercise)) {
            return false;
        }
        // 删除旧动作
        exercises.remove(oldExercise);
        // 添加新动作（如果名称不同且不存在同名动作）
        Exercise existing = getExerciseByName(newExercise.getName());
        if (existing == null || existing.equals(oldExercise)) {
            exercises.add(newExercise);
            return true;
        }
        // 如果新名称已存在，恢复旧动作
        exercises.add(oldExercise);
        return false;
    }

    /**
     * 获取计划名称
     */
    public String getName() {
        return name;
    }
    
    /**
     * 获取身体数据管理器
     * @return 身体数据管理器
     */
    public BodyDataManager getBodyDataManager() {
        return bodyDataManager;
    }

    /** 计划持久稳定 ID（schema v8）；旧对象为 null。 */
    public String getUuid() {
        return uuid;
    }

    public void setUuid(String uuid) {
        if (uuid == null) {
            this.uuid = null;
            return;
        }
        String trimmed = uuid.trim();
        this.uuid = trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public String toString() {
        return name;
    }
}