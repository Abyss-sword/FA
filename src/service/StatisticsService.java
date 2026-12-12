package service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import model.MuscleGroup;
import model.TrainingRecord;
import model.TrainingSession;

/**
 * 统计服务
 * 提供训练数据的统计分析功能
 */
public class StatisticsService {
    
    // RPE 强度分类阈值
    private static final double LIGHT_INTENSITY_THRESHOLD = 6.0;
    private static final double MODERATE_INTENSITY_THRESHOLD = 8.0;
    
    // 滚动平均窗口大小
    private static final int ROLLING_AVERAGE_WINDOW = 7;
    
    /**
     * 计算训练量汇总
     * @param sessions 训练会话列表
     * @return 总训练量
     */
    public double calculateTotalVolume(List<TrainingSession> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            return 0.0;
        }
        return sessions.stream()
                .mapToDouble(TrainingSession::getTotalVolume)
                .sum();
    }
    
    /**
     * 计算强度分布
     * 按 RPE 分类：
     * - 轻度：RPE ≤ 6
     * - 中度：6 < RPE < 8
     * - 重度：RPE ≥ 8
     * 
     * @param sessions 训练会话列表
     * @return 强度分布映射，key 为强度类别（LIGHT/MODERATE/HEAVY），value 为训练次数
     */
    public Map<IntensityCategory, Integer> calculateIntensityDistribution(List<TrainingSession> sessions) {
        Map<IntensityCategory, Integer> distribution = new EnumMap<>(IntensityCategory.class);
        distribution.put(IntensityCategory.LIGHT, 0);
        distribution.put(IntensityCategory.MODERATE, 0);
        distribution.put(IntensityCategory.HEAVY, 0);
        
        if (sessions == null || sessions.isEmpty()) {
            return distribution;
        }
        
        for (TrainingSession session : sessions) {
            if (session.getRecords().isEmpty()) {
                continue;
            }
            
            // 计算会话的平均 RPE
            double avgRpe = session.getRecords().stream()
                    .mapToDouble(TrainingRecord::getRpe)
                    .average()
                    .orElse(0.0);
            
            IntensityCategory category = classifyIntensity(avgRpe);
            distribution.put(category, distribution.get(category) + 1);
        }
        
        return distribution;
    }
    
    /**
     * 根据 RPE 值分类强度
     */
    private IntensityCategory classifyIntensity(double rpe) {
        if (rpe <= LIGHT_INTENSITY_THRESHOLD) {
            return IntensityCategory.LIGHT;
        } else if (rpe < MODERATE_INTENSITY_THRESHOLD) {
            return IntensityCategory.MODERATE;
        } else {
            return IntensityCategory.HEAVY;
        }
    }
    
    /**
     * 计算各肌肉群训练量
     * @param sessions 训练会话列表
     * @return 肌肉群训练量映射
     */
    public Map<MuscleGroup, Double> calculateMuscleGroupVolume(List<TrainingSession> sessions) {
        Map<MuscleGroup, Double> volumeMap = new EnumMap<>(MuscleGroup.class);
        
        // 初始化所有肌肉群
        for (MuscleGroup group : MuscleGroup.values()) {
            volumeMap.put(group, 0.0);
        }
        
        if (sessions == null || sessions.isEmpty()) {
            return volumeMap;
        }
        
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                MuscleGroup group = record.getExercise().getMuscleGroup();
                double volume = record.getVolume();
                volumeMap.put(group, volumeMap.get(group) + volume);
            }
        }
        
        return volumeMap;
    }
    
    /**
     * 计算 7 天滚动平均训练量
     * @param sessions 训练会话列表（需按日期排序）
     * @return 滚动平均值列表，每个元素包含日期和对应的滚动平均值
     */
    public List<RollingAverageData> calculateRollingAverage(List<TrainingSession> sessions) {
        List<RollingAverageData> result = new ArrayList<>();
        
        if (sessions == null || sessions.isEmpty()) {
            return result;
        }
        
        // 按日期排序
        List<TrainingSession> sortedSessions = new ArrayList<>(sessions);
        sortedSessions.sort((s1, s2) -> s1.getDate().compareTo(s2.getDate()));
        
        // 滑动窗口计算滚动平均
        for (int i = 0; i < sortedSessions.size(); i++) {
            LocalDate currentDate = sortedSessions.get(i).getDate();
            
            // 计算窗口内的训练量
            double sum = 0.0;
            int count = 0;
            
            // 向前查找窗口内的会话
            for (int j = Math.max(0, i - ROLLING_AVERAGE_WINDOW + 1); j <= i; j++) {
                sum += sortedSessions.get(j).getTotalVolume();
                count++;
            }
            
            double average = count > 0 ? sum / count : 0.0;
            result.add(new RollingAverageData(currentDate, average));
        }
        
        return result;
    }
    
    /**
     * 强度类别枚举
     */
    public enum IntensityCategory {
        LIGHT,    // 轻度：RPE ≤ 6
        MODERATE, // 中度：6 < RPE < 8
        HEAVY     // 重度：RPE ≥ 8
    }
    
    /**
     * 滚动平均数据类
     */
    public static class RollingAverageData {
        private final LocalDate date;
        private final double average;
        
        public RollingAverageData(LocalDate date, double average) {
            this.date = date;
            this.average = average;
        }
        
        public LocalDate getDate() {
            return date;
        }
        
        public double getAverage() {
            return average;
        }
    }
}

