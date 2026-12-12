package storage;

import model.*;
import util.AppLog;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 旧版文件训练计划存储（Java 序列化）。
 *
 * <p><b>已不再作为运行时存储</b>：计划定义只写 SQLite（{@link DatabaseTrainingPlanStorage}）。
 * 该类只剩两个用途：{@link LegacyPlanFileImporter} 读取旧文件，以及历史测试回归。</p>
 *
 * @deprecated 使用 {@link DatabaseTrainingPlanStorage}，新代码不要再调用
 */
@Deprecated
public class FileTrainingPlanStorage {
    private final String filePath;

    public FileTrainingPlanStorage() {
        // 构造时解析数据目录，避免静态缓存导致跨测试/切换数据目录后指向旧路径
        this(util.StoragePaths.planFile().toString());
    }

    public FileTrainingPlanStorage(String filePath) {
        this.filePath = filePath;
    }

    /**
     * 保存训练计划到文件（支持多个命名计划）
     * @param planName 计划名称
     * @param plan 训练计划对象
     */
    public void savePlan(String planName, TrainingPlan plan) throws IOException, ClassNotFoundException {
        // 加载现有的所有计划
        Map<String, PlanData> allPlans = loadAllPlans();
        
        // 转换为PlanData
        PlanData data = convertToPlanData(plan);
        data.planName = planName;
        
        // 保存或更新该计划
        allPlans.put(planName, data);
        
        // 保存所有计划到文件
        saveAllPlans(allPlans);
    }

    /**
     * 保存训练计划（使用计划自己的名称）
     */
    public void savePlan(TrainingPlan plan) throws IOException, ClassNotFoundException {
        savePlan(plan.getName(), plan);
    }

    /**
     * 根据名称加载训练计划
     * @param planName 计划名称
     * @return 训练计划，如果不存在则返回null
     */
    public TrainingPlan loadPlan(String planName) throws IOException, ClassNotFoundException {
        Map<String, PlanData> allPlans = loadAllPlans();
        PlanData data = allPlans.get(planName);
        if (data == null) {
            return null;
        }
        return convertFromPlanData(data);
    }

    /**
     * 加载所有计划名称列表
     * @return 所有计划名称的列表
     */
    public List<String> getAllPlanNames() throws IOException, ClassNotFoundException {
        Map<String, PlanData> allPlans = loadAllPlans();
        return new ArrayList<>(allPlans.keySet());
    }

    /**
     * 删除指定的计划
     * @param planName 计划名称
     * @return 如果删除成功返回true，如果计划不存在返回false
     */
    public boolean deletePlan(String planName) throws IOException, ClassNotFoundException {
        Map<String, PlanData> allPlans = loadAllPlans();
        if (allPlans.remove(planName) != null) {
            saveAllPlans(allPlans);
            return true;
        }
        return false;
    }

    /**
     * 检查计划是否存在
     * @param planName 计划名称
     * @return 如果存在返回true
     */
    public boolean planExists(String planName) throws IOException, ClassNotFoundException {
        Map<String, PlanData> allPlans = loadAllPlans();
        return allPlans.containsKey(planName);
    }

    /**
     * 检查文件是否存在
     */
    /**
     * 一次性读取计划文件，返回“计划名 → 动作数量”。
     * 避免刷新计划列表时逐个计划重复读取同一个文件。
     *
     * @return 计划名到动作数的映射
     */
    public Map<String, Integer> getAllPlanExerciseCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        try {
            Map<String, PlanData> plans = loadAllPlans();
            for (Map.Entry<String, PlanData> entry : plans.entrySet()) {
                int exerciseCount = entry.getValue().exercises == null ? 0 : entry.getValue().exercises.size();
                counts.put(entry.getKey(), exerciseCount);
            }
        } catch (Exception e) {
            AppLog.warn("读取计划文件统计动作数失败: " + e.getMessage());
        }
        return counts;
    }

    public boolean fileExists() {
        return Files.exists(Paths.get(filePath));
    }

    /**
     * 加载所有计划（私有方法）
     */
    private Map<String, PlanData> loadAllPlans() throws IOException, ClassNotFoundException {
        Path path = Paths.get(filePath);
        if (!Files.exists(path)) {
            return new HashMap<>();
        }
        
        // 检查文件是否可读
        if (!Files.isReadable(path)) {
            AppLog.warn("警告：文件存在但无法读取: " + filePath);
            throw new IOException("文件存在但无法读取，请检查文件权限: " + filePath);
        }
        
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(filePath))) {
            Object obj = ois.readObject();
            if (obj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, PlanData> plans = (Map<String, PlanData>) obj;
                // 确保返回的Map不为null
                return plans != null ? plans : new HashMap<>();
            } else if (obj instanceof PlanData) {
                // 兼容旧格式：单个计划
                PlanData oldData = (PlanData) obj;
                Map<String, PlanData> plans = new HashMap<>();
                if (oldData.planName != null && !oldData.planName.trim().isEmpty()) {
                    plans.put(oldData.planName, oldData);
                    // 转换并保存为新格式
                    try {
                        saveAllPlans(plans);
                    } catch (IOException e) {
                        // 如果保存失败，仍然返回数据，但不更新文件
                        AppLog.warn("警告：无法将旧格式转换为新格式: " + e.getMessage());
                    }
                }
                return plans;
            } else {
                // 未知格式，返回空Map
                AppLog.warn("警告：文件格式未知，返回空计划列表");
                return new HashMap<>();
            }
        } catch (EOFException e) {
            // 文件为空或损坏，返回空Map
            AppLog.warn("警告：文件为空或损坏: " + e.getMessage());
            return new HashMap<>();
        } catch (InvalidClassException | StreamCorruptedException e) {
            // 文件格式损坏，记录错误但返回空Map，允许用户重新创建
            AppLog.warn("警告：文件格式损坏，无法读取: " + e.getMessage());
            AppLog.warn("建议：删除损坏的文件 " + filePath + " 并重新创建");
            throw new IOException("文件格式损坏，无法读取。建议删除文件并重新创建: " + e.getMessage(), e);
        } catch (ClassNotFoundException e) {
            // 类版本不匹配，重新抛出
            throw e;
        } catch (IOException e) {
            // 其他IO错误，重新抛出，但提供更详细的错误信息
            throw new IOException("读取文件失败: " + filePath + " - " + e.getMessage(), e);
        }
    }

    /**
     * 保存所有计划（私有方法）
     * 使用原子性写入：先写入临时文件，然后替换原文件，确保数据完整性
     */
    private void saveAllPlans(Map<String, PlanData> plans) throws IOException {
        if (plans == null) {
            plans = new HashMap<>();
        }
        // 创建临时文件，然后替换原文件，确保原子性
        Path tempPath = Paths.get(filePath + ".tmp");
        Path originalPath = Paths.get(filePath);
        
        try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(tempPath.toFile()))) {
            oos.writeObject(plans);
            oos.flush();
        } catch (IOException e) {
            // 如果写入失败，尝试清理临时文件
            try {
                if (Files.exists(tempPath)) {
                    Files.delete(tempPath);
                }
            } catch (IOException cleanupEx) {
                // 忽略清理错误
            }
            throw new IOException("写入临时文件失败: " + e.getMessage(), e);
        }
        
        // 如果原文件存在，先删除
        if (Files.exists(originalPath)) {
            try {
                Files.delete(originalPath);
            } catch (IOException e) {
                // 如果删除失败，尝试清理临时文件
                try {
                    if (Files.exists(tempPath)) {
                        Files.delete(tempPath);
                    }
                } catch (IOException cleanupEx) {
                    // 忽略清理错误
                }
                throw new IOException("无法删除原文件，可能被其他程序占用: " + e.getMessage(), e);
            }
        }
        
        // 将临时文件重命名为原文件
        try {
            Files.move(tempPath, originalPath);
        } catch (IOException e) {
            // 如果移动失败，尝试清理临时文件
            try {
                if (Files.exists(tempPath)) {
                    Files.delete(tempPath);
                }
            } catch (IOException cleanupEx) {
                // 忽略清理错误
            }
            throw new IOException("无法移动临时文件到目标位置: " + e.getMessage(), e);
        }
    }

    /**
     * 将TrainingPlan转换为PlanData
     */
    private PlanData convertToPlanData(TrainingPlan plan) {
        PlanData data = new PlanData();
        data.planName = plan.getName();
        
        // 保存动作列表
        data.exercises = new ArrayList<>();
        for (Exercise ex : plan.getExercises()) {
            ExerciseData exData = new ExerciseData();
            exData.name = ex.getName();
            exData.muscleGroup = ex.getMuscleGroup().name();
            exData.exerciseType = ex.getExerciseType().name();
            data.exercises.add(exData);
        }
        
        // 保存训练会话
        data.plannedSets = new HashMap<>();
        for (var entry : plan.getAllPlannedSets().entrySet()) {
            List<SetData> setDataList = new ArrayList<>();
            for (model.TrainingSet set : entry.getValue()) {
                SetData setData = new SetData();
                setData.weight = (int) Math.round(set.getWeight());
                setData.weightKg = set.getWeight();
                setData.reps = set.getReps();
                setDataList.add(setData);
            }
            data.plannedSets.put(entry.getKey(), setDataList);
        }

        data.sessions = new ArrayList<>();
        for (TrainingSession session : plan.getSessions()) {
            SessionData sessionData = new SessionData();
            sessionData.date = session.getDate().format(DateTimeFormatter.ISO_LOCAL_DATE);
            sessionData.records = new ArrayList<>();
            
            for (TrainingRecord record : session.getRecords()) {
                RecordData recordData = new RecordData();
                recordData.exerciseName = record.getExercise().getName();
                recordData.rpe = record.getRpe();
                recordData.velocity = record.getVelocity();
                
                // 保存新格式：所有组的数据
                recordData.setsList = new ArrayList<>();
                for (model.TrainingSet set : record.getSets()) {
                    SetData setData = new SetData();
                    setData.weight = (int) Math.round(set.getWeight());
                    setData.weightKg = set.getWeight();
                    setData.reps = set.getReps();
                    recordData.setsList.add(setData);
                }
                
                // 保存旧格式（向后兼容）：使用第一组的数据
                if (!record.getSets().isEmpty()) {
                    model.TrainingSet firstSet = record.getSets().get(0);
                    recordData.weight = (int) Math.round(firstSet.getWeight());
                    recordData.weightKg = firstSet.getWeight();
                    recordData.reps = firstSet.getReps();
                    recordData.sets = record.getSetCount();
                }
                
                sessionData.records.add(recordData);
            }
            
            data.sessions.add(sessionData);
        }
        
        // 保存身体数据
        BodyDataManager bodyDataManager = plan.getBodyDataManager();
        data.bodyMeasurements = new ArrayList<>();
        for (BodyMeasurement measurement : bodyDataManager.getAllMeasurements()) {
            BodyMeasurementData measurementData = convertToBodyMeasurementData(measurement);
            data.bodyMeasurements.add(measurementData);
        }
        
        // 保存目标数据
        if (bodyDataManager.getTargetMeasurement() != null) {
            data.targetMeasurement = convertToBodyMeasurementData(bodyDataManager.getTargetMeasurement());
        }
        
        return data;
    }
    
    /**
     * 将BodyMeasurement转换为BodyMeasurementData
     */
    private BodyMeasurementData convertToBodyMeasurementData(BodyMeasurement measurement) {
        BodyMeasurementData data = new BodyMeasurementData();
        data.name = measurement.getName();
        data.date = measurement.getDate().format(DateTimeFormatter.ISO_LOCAL_DATE);
        data.height = measurement.getHeight();
        data.weight = measurement.getWeight();
        data.bodyFatPercentage = measurement.getBodyFatPercentage();
        data.armCircumference = measurement.getArmCircumference();
        data.chestCircumference = measurement.getChestCircumference();
        data.waistCircumference = measurement.getWaistCircumference();
        data.forearmCircumference = measurement.getForearmCircumference();
        data.hipCircumference = measurement.getHipCircumference();
        data.thighCircumference = measurement.getThighCircumference();
        data.calfCircumference = measurement.getCalfCircumference();
        data.neckCircumference = measurement.getNeckCircumference();
        return data;
    }
    
    /**
     * 将BodyMeasurementData转换为BodyMeasurement
     */
    private BodyMeasurement convertFromBodyMeasurementData(BodyMeasurementData data) {
        if (data == null || data.date == null) {
            throw new IllegalArgumentException("BodyMeasurementData或日期不能为null");
        }
        LocalDate date = LocalDate.parse(data.date, DateTimeFormatter.ISO_LOCAL_DATE);
        BodyMeasurement measurement = new BodyMeasurement(date);
        measurement.setName(data.name);
        measurement.setHeight(data.height);
        measurement.setWeight(data.weight);
        measurement.setBodyFatPercentage(data.bodyFatPercentage);
        measurement.setArmCircumference(data.armCircumference);
        measurement.setChestCircumference(data.chestCircumference);
        measurement.setWaistCircumference(data.waistCircumference);
        measurement.setForearmCircumference(data.forearmCircumference);
        measurement.setHipCircumference(data.hipCircumference);
        measurement.setThighCircumference(data.thighCircumference);
        measurement.setCalfCircumference(data.calfCircumference);
        measurement.setNeckCircumference(data.neckCircumference);
        return measurement;
    }

    /**
     * 将PlanData转换为TrainingPlan
     */
    private TrainingPlan convertFromPlanData(PlanData data) {
        if (data == null) {
            throw new IllegalArgumentException("PlanData不能为null");
        }
        if (data.planName == null || data.planName.trim().isEmpty()) {
            throw new IllegalArgumentException("计划名称不能为空");
        }
        
        TrainingPlan plan = new TrainingPlan(data.planName);
        
        // 加载动作列表
        Map<String, Exercise> exerciseMap = new HashMap<>();
        if (data.exercises != null) {
            for (ExerciseData exData : data.exercises) {
                if (exData == null || exData.name == null || exData.muscleGroup == null || exData.exerciseType == null) {
                    AppLog.warn("警告：跳过无效的动作数据");
                    continue;
                }
                try {
                    MuscleGroup muscleGroup = MuscleGroup.valueOf(exData.muscleGroup);
                    ExerciseType exerciseType = ExerciseType.valueOf(exData.exerciseType);
                    Exercise exercise = new Exercise(exData.name, muscleGroup, exerciseType);
                    plan.addExercise(exercise);
                    exerciseMap.put(exData.name, exercise);
                } catch (IllegalArgumentException e) {
                    AppLog.warn("警告：无法加载动作 " + exData.name + ": " + e.getMessage());
                }
            }
        }
        
        // 加载训练会话
        if (data.plannedSets != null) {
            for (var entry : data.plannedSets.entrySet()) {
                List<model.TrainingSet> sets = new ArrayList<>();
                if (entry.getValue() != null) {
                    for (SetData setData : entry.getValue()) {
                        if (setData != null && setData.reps > 0) {
                            sets.add(new model.TrainingSet(setData.weightKg, setData.reps));
                        }
                    }
                }
                plan.setPlannedSets(entry.getKey(), sets);
            }
        }

        if (data.sessions != null) {
            for (SessionData sessionData : data.sessions) {
                if (sessionData == null || sessionData.date == null) {
                    AppLog.warn("警告：跳过无效的会话数据");
                    continue;
                }
                try {
                    LocalDate date = LocalDate.parse(sessionData.date, DateTimeFormatter.ISO_LOCAL_DATE);
                    TrainingSession session = new TrainingSession(date);
                    
                    if (sessionData.records != null) {
                        for (RecordData recordData : sessionData.records) {
                            if (recordData == null || recordData.exerciseName == null) {
                                AppLog.warn("警告：跳过无效的训练记录");
                                continue;
                            }
                            Exercise exercise = exerciseMap.get(recordData.exerciseName);
                            if (exercise != null) {
                                try {
                                    TrainingRecord record;
                                    // 优先使用新格式（setsList不为空）
                                    if (recordData.setsList != null && !recordData.setsList.isEmpty()) {
                                        List<model.TrainingSet> sets = new ArrayList<>();
                                        for (SetData setData : recordData.setsList) {
                                            double weight = setData.weightKg != 0
                                                    ? setData.weightKg : setData.weight;
                                            sets.add(new model.TrainingSet(weight, setData.reps));
                                        }
                                        record = new TrainingRecord(exercise, sets, recordData.rpe, recordData.velocity);
                                    } else {
                                        // 使用旧格式（向后兼容）
                                        double legacyWeight = recordData.weightKg != 0
                                                ? recordData.weightKg : recordData.weight;
                                        record = new TrainingRecord(
                                            exercise,
                                            legacyWeight,
                                            recordData.reps,
                                            recordData.sets,
                                            recordData.rpe,
                                            recordData.velocity
                                        );
                                    }
                                    session.addRecord(record);
                                } catch (IllegalArgumentException e) {
                                    AppLog.warn("警告：无法加载训练记录 " + recordData.exerciseName + ": " + e.getMessage());
                                }
                            } else {
                                AppLog.warn("警告：找不到动作 " + recordData.exerciseName + "，跳过该记录");
                            }
                        }
                    }
                    
                    plan.addSession(session);
                } catch (Exception e) {
                    AppLog.warn("警告：无法加载会话 " + sessionData.date + ": " + e.getMessage());
                }
            }
        }
        
        // 加载身体数据
        if (data.bodyMeasurements != null) {
            for (BodyMeasurementData measurementData : data.bodyMeasurements) {
                if (measurementData == null || measurementData.date == null) {
                    AppLog.warn("警告：跳过无效的身体数据");
                    continue;
                }
                try {
                    BodyMeasurement measurement = convertFromBodyMeasurementData(measurementData);
                    plan.getBodyDataManager().addMeasurement(measurement);
                } catch (Exception e) {
                    AppLog.warn("警告：无法加载身体数据 " + measurementData.date + ": " + e.getMessage());
                }
            }
        }
        
        // 加载目标数据
        if (data.targetMeasurement != null) {
            try {
                BodyMeasurement target = convertFromBodyMeasurementData(data.targetMeasurement);
                plan.getBodyDataManager().setTargetMeasurement(target);
            } catch (Exception e) {
                AppLog.warn("警告：无法加载目标数据: " + e.getMessage());
            }
        }
        
        return plan;
    }

    // 内部数据类，用于序列化
    private static class PlanData implements Serializable {
        private static final long serialVersionUID = 2L;
        String planName;
        List<ExerciseData> exercises;
        List<SessionData> sessions;
    Map<String, List<SetData>> plannedSets;
        List<BodyMeasurementData> bodyMeasurements;
        BodyMeasurementData targetMeasurement;
    }

    private static class ExerciseData implements Serializable {
        private static final long serialVersionUID = 1L;
        String name;
        String muscleGroup;
        String exerciseType;
    }

    private static class SessionData implements Serializable {
        private static final long serialVersionUID = 1L;
        String date;
        List<RecordData> records;
    }

    private static class RecordData implements Serializable {
        private static final long serialVersionUID = 2L;  // 更新版本号以反映结构变化
        String exerciseName;
        double rpe;
        double velocity;
        
        // 新格式：存储所有组的数据
        List<SetData> setsList;
        
        // 旧格式（向后兼容）：单一重量、次数、组数
        int weight;
        int reps;
        int sets;
        // 小数重量（新格式；旧数据为 0 时回退到整数 weight）
        double weightKg;
    }
    
    private static class SetData implements Serializable {
        private static final long serialVersionUID = 1L;
        int weight;
        int reps;
        // 小数重量（新格式；旧数据为 0 时回退到整数 weight）
        double weightKg;
    }
    
    private static class BodyMeasurementData implements Serializable {
        private static final long serialVersionUID = 2L;
        String name;
        String date;
        Double height;
        Double weight;
        Double bodyFatPercentage;
        Double armCircumference;
        Double chestCircumference;
        Double waistCircumference;
        Double forearmCircumference;
        Double hipCircumference;
        Double thighCircumference;
        Double calfCircumference;
        Double neckCircumference;
    }
}
