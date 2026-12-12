package service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import model.BodyMeasurement;
import model.BodyMetric;
import model.FatigueRecord;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import service.FatigueEstimator;
import service.StatisticsService.IntensityCategory;
import service.StatisticsService.RollingAverageData;

/**
 * 图表数据服务
 * 提供所有图表所需的已聚合、已计算的数据
 * 不包含任何 UI 或 JavaFX 代码
 */
public class ChartDataService {
    
    private final StatisticsService statisticsService;
    private final FatigueEstimator fatigueEstimator;
    
    public ChartDataService() {
        this.statisticsService = new StatisticsService();
        this.fatigueEstimator = new FatigueEstimator();
    }
    
    /**
     * 获取训练量趋势数据
     * @param plan 训练计划
     * @return 日期和训练量的映射列表（按日期排序）
     */
    public List<VolumeDataPoint> getVolumeTrendData(TrainingPlan plan) {
        List<VolumeDataPoint> data = new ArrayList<>();
        
        if (plan == null || plan.getSessions().isEmpty()) {
            return data;
        }
        
        List<TrainingSession> sessions = plan.getSessions();
        sessions.sort((s1, s2) -> s1.getDate().compareTo(s2.getDate()));
        
        for (TrainingSession session : sessions) {
            LocalDate date = session.getDate();
            double volume = session.getTotalVolume();
            data.add(new VolumeDataPoint(date, volume));
        }
        
        return data;
    }
    
    /**
     * 获取强度分布数据
     * @param plan 训练计划
     * @return 强度类别和数量的映射
     */
    public Map<IntensityCategory, Integer> getIntensityDistributionData(TrainingPlan plan) {
        if (plan == null) {
            Map<IntensityCategory, Integer> empty = new EnumMap<>(IntensityCategory.class);
            empty.put(IntensityCategory.LIGHT, 0);
            empty.put(IntensityCategory.MODERATE, 0);
            empty.put(IntensityCategory.HEAVY, 0);
            return empty;
        }
        return statisticsService.calculateIntensityDistribution(plan.getSessions());
    }
    
    /**
     * 获取肌肉群平衡数据
     * @param plan 训练计划
     * @return 肌肉群和训练量的映射
     */
    public Map<MuscleGroup, Double> getMuscleBalanceData(TrainingPlan plan) {
        if (plan == null) {
            Map<MuscleGroup, Double> empty = new EnumMap<>(MuscleGroup.class);
            for (MuscleGroup group : MuscleGroup.values()) {
                empty.put(group, 0.0);
            }
            return empty;
        }
        return statisticsService.calculateMuscleGroupVolume(plan.getSessions());
    }
    
    /**
     * 获取滚动平均数据
     * @param plan 训练计划
     * @return 滚动平均值列表
     */
    public List<RollingAverageData> getRollingAverageData(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return new ArrayList<>();
        }
        return statisticsService.calculateRollingAverage(plan.getSessions());
    }
    
    /**
     * 获取身体指标数据
     * @param plan 训练计划
     * @return 身体指标列表（按日期排序）
     */
    public List<BodyMetric> getBodyMetricData(TrainingPlan plan) {
        List<BodyMetric> data = new ArrayList<>();
        
        if (plan == null) {
            return data;
        }
        
        List<BodyMeasurement> measurements = plan.getBodyDataManager().getAllMeasurements();
        measurements.sort((m1, m2) -> m1.getDate().compareTo(m2.getDate()));
        
        for (BodyMeasurement measurement : measurements) {
            BodyMetric metric = BodyMetric.fromBodyMeasurement(measurement);
            if (metric != null) {
                data.add(metric);
            }
        }
        
        return data;
    }
    
    /**
     * 获取疲劳记录数据
     * @param plan 训练计划
     * @return 疲劳记录列表（按日期排序）
     */
    public List<FatigueRecord> getFatigueData(TrainingPlan plan) {
        List<FatigueRecord> data = new ArrayList<>();
        
        if (plan == null || plan.getSessions().isEmpty()) {
            return data;
        }
        
        List<TrainingSession> sessions = plan.getSessions();
        sessions.sort((s1, s2) -> s1.getDate().compareTo(s2.getDate()));
        
        for (TrainingSession session : sessions) {
            LocalDate date = session.getDate();
            double fatigueValue = fatigueEstimator.calculateSessionFatigue(session);
            
            // 将疲劳值转换为 0-100 的分数
            // 假设最大疲劳值为 10000，映射到 100 分
            double maxFatigue = 10000.0;
            double fatigueScore = Math.min(100.0, (fatigueValue / maxFatigue) * 100.0);
            
            data.add(new FatigueRecord(date, fatigueScore));
        }
        
        return data;
    }
    
    /**
     * 训练量数据点
     */
    public static class VolumeDataPoint {
        private final LocalDate date;
        private final double volume;
        
        public VolumeDataPoint(LocalDate date, double volume) {
            this.date = date;
            this.volume = volume;
        }
        
        public LocalDate getDate() {
            return date;
        }
        
        public double getVolume() {
            return volume;
        }
    }
}

