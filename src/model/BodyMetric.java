package model;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 身体指标类（用于图表展示）
 * 简化版的身体数据，包含日期、体重和体脂率
 */
public class BodyMetric implements Serializable {
    private static final long serialVersionUID = 1L;
    
    private final LocalDate date;
    private final double weight;  // 体重 (kg)
    private final double bodyFatPercentage;  // 体脂率 (%)
    
    /**
     * 构造函数
     * @param date 记录日期
     * @param weight 体重 (kg)
     * @param bodyFatPercentage 体脂率 (%)
     */
    public BodyMetric(LocalDate date, double weight, double bodyFatPercentage) {
        if (date == null) {
            throw new IllegalArgumentException("记录日期不能为null");
        }
        if (weight < 0) {
            throw new IllegalArgumentException("体重不能小于0");
        }
        if (bodyFatPercentage < 0 || bodyFatPercentage > 100) {
            throw new IllegalArgumentException("体脂率必须在0-100之间");
        }
        this.date = date;
        this.weight = weight;
        this.bodyFatPercentage = bodyFatPercentage;
    }
    
    /**
     * 从 BodyMeasurement 创建 BodyMetric
     * @param measurement 身体测量数据
     * @return BodyMetric 对象，如果 weight 或 bodyFatPercentage 为 null 则返回 null
     */
    public static BodyMetric fromBodyMeasurement(BodyMeasurement measurement) {
        if (measurement == null) {
            return null;
        }
        Double weight = measurement.getWeight();
        Double bodyFat = measurement.getBodyFatPercentage();
        if (weight == null || bodyFat == null) {
            return null;
        }
        return new BodyMetric(measurement.getDate(), weight, bodyFat);
    }
    
    /**
     * 获取记录日期
     */
    public LocalDate getDate() {
        return date;
    }
    
    /**
     * 获取体重
     */
    public double getWeight() {
        return weight;
    }
    
    /**
     * 获取体脂率
     */
    public double getBodyFatPercentage() {
        return bodyFatPercentage;
    }
    
    @Override
    public String toString() {
        return "BodyMetric{date=" + date + ", weight=" + weight + ", bodyFat=" + bodyFatPercentage + "}";
    }
}

