package model;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 身体数据记录类
 * 记录用户的身体测量数据，包括身高、体重、体脂率、各部位围度等
 */
public class BodyMeasurement implements Serializable {
    private static final long serialVersionUID = 2L;
    
    private String name;  // 记录名称（可选）
    private LocalDate date;  // 记录日期
    private Double height;  // 身高 (cm)
    private Double weight;  // 体重 (kg)
    private Double bodyFatPercentage;  // 体脂率 (%)
    private Double armCircumference;  // 臂围 (cm)
    private Double chestCircumference;  // 胸围 (cm)
    private Double waistCircumference;  // 腰围 (cm)
    private Double forearmCircumference;  // 小臂围 (cm)
    private Double hipCircumference;  // 臀围 (cm)
    private Double thighCircumference;  // 腿围 (cm)
    private Double calfCircumference;  // 小腿围 (cm)
    private Double neckCircumference;  // 脖围 (cm)
    
    /**
     * 构造函数
     * @param date 记录日期
     */
    public BodyMeasurement(LocalDate date) {
        if (date == null) {
            throw new IllegalArgumentException("记录日期不能为null");
        }
        this.date = date;
    }
    
    /**
     * 获取记录日期
     */
    public LocalDate getDate() {
        return date;
    }
    
    /**
     * 设置记录日期
     */
    public void setDate(LocalDate date) {
        if (date == null) {
            throw new IllegalArgumentException("记录日期不能为null");
        }
        this.date = date;
    }
    
    /**
     * 获取记录名称
     */
    public String getName() {
        return name;
    }
    
    /**
     * 设置记录名称
     */
    public void setName(String name) {
        this.name = name != null ? name.trim() : null;
    }
    
    /**
     * 获取身高 (cm)
     */
    public Double getHeight() {
        return height;
    }
    
    /**
     * 设置身高 (cm)
     */
    public void setHeight(Double height) {
        if (height != null && height <= 0) {
            throw new IllegalArgumentException("身高必须大于0");
        }
        this.height = height;
    }
    
    /**
     * 获取体重 (kg)
     */
    public Double getWeight() {
        return weight;
    }
    
    /**
     * 设置体重 (kg)
     */
    public void setWeight(Double weight) {
        if (weight != null && weight <= 0) {
            throw new IllegalArgumentException("体重必须大于0");
        }
        this.weight = weight;
    }
    
    /**
     * 获取体脂率 (%)
     */
    public Double getBodyFatPercentage() {
        return bodyFatPercentage;
    }
    
    /**
     * 设置体脂率 (%)
     */
    public void setBodyFatPercentage(Double bodyFatPercentage) {
        if (bodyFatPercentage != null && (bodyFatPercentage < 0 || bodyFatPercentage > 100)) {
            throw new IllegalArgumentException("体脂率必须在0-100之间");
        }
        this.bodyFatPercentage = bodyFatPercentage;
    }
    
    /**
     * 获取臂围 (cm)
     */
    public Double getArmCircumference() {
        return armCircumference;
    }
    
    /**
     * 设置臂围 (cm)
     */
    public void setArmCircumference(Double armCircumference) {
        if (armCircumference != null && armCircumference <= 0) {
            throw new IllegalArgumentException("臂围必须大于0");
        }
        this.armCircumference = armCircumference;
    }
    
    /**
     * 获取胸围 (cm)
     */
    public Double getChestCircumference() {
        return chestCircumference;
    }
    
    /**
     * 设置胸围 (cm)
     */
    public void setChestCircumference(Double chestCircumference) {
        if (chestCircumference != null && chestCircumference <= 0) {
            throw new IllegalArgumentException("胸围必须大于0");
        }
        this.chestCircumference = chestCircumference;
    }
    
    /**
     * 获取腰围 (cm)
     */
    public Double getWaistCircumference() {
        return waistCircumference;
    }
    
    /**
     * 设置腰围 (cm)
     */
    public void setWaistCircumference(Double waistCircumference) {
        if (waistCircumference != null && waistCircumference <= 0) {
            throw new IllegalArgumentException("腰围必须大于0");
        }
        this.waistCircumference = waistCircumference;
    }
    
    /**
     * 获取小臂围 (cm)
     */
    public Double getForearmCircumference() {
        return forearmCircumference;
    }
    
    /**
     * 设置小臂围 (cm)
     */
    public void setForearmCircumference(Double forearmCircumference) {
        if (forearmCircumference != null && forearmCircumference <= 0) {
            throw new IllegalArgumentException("小臂围必须大于0");
        }
        this.forearmCircumference = forearmCircumference;
    }
    
    /**
     * 获取臀围 (cm)
     */
    public Double getHipCircumference() {
        return hipCircumference;
    }
    
    /**
     * 设置臀围 (cm)
     */
    public void setHipCircumference(Double hipCircumference) {
        if (hipCircumference != null && hipCircumference <= 0) {
            throw new IllegalArgumentException("臀围必须大于0");
        }
        this.hipCircumference = hipCircumference;
    }
    
    /**
     * 获取腿围 (cm)
     */
    public Double getThighCircumference() {
        return thighCircumference;
    }
    
    /**
     * 设置腿围 (cm)
     */
    public void setThighCircumference(Double thighCircumference) {
        if (thighCircumference != null && thighCircumference <= 0) {
            throw new IllegalArgumentException("腿围必须大于0");
        }
        this.thighCircumference = thighCircumference;
    }
    
    /**
     * 获取小腿围 (cm)
     */
    public Double getCalfCircumference() {
        return calfCircumference;
    }
    
    /**
     * 设置小腿围 (cm)
     */
    public void setCalfCircumference(Double calfCircumference) {
        if (calfCircumference != null && calfCircumference <= 0) {
            throw new IllegalArgumentException("小腿围必须大于0");
        }
        this.calfCircumference = calfCircumference;
    }
    
    /**
     * 获取脖围 (cm)
     */
    public Double getNeckCircumference() {
        return neckCircumference;
    }
    
    /**
     * 设置脖围 (cm)
     */
    public void setNeckCircumference(Double neckCircumference) {
        if (neckCircumference != null && neckCircumference <= 0) {
            throw new IllegalArgumentException("脖围必须大于0");
        }
        this.neckCircumference = neckCircumference;
    }
    
    /**
     * 计算BMI（身体质量指数）
     * @return BMI值，如果身高或体重为空则返回null
     */
    public Double calculateBMI() {
        if (height == null || weight == null || height <= 0) {
            return null;
        }
        double heightInMeters = height / 100.0;
        return weight / (heightInMeters * heightInMeters);
    }
    
    /**
     * 检查是否有任何数据
     * @return 如果至少有一个数据字段不为null，返回true
     */
    public boolean hasAnyData() {
        return height != null || weight != null || bodyFatPercentage != null ||
               armCircumference != null || chestCircumference != null ||
               waistCircumference != null || forearmCircumference != null ||
               hipCircumference != null || thighCircumference != null ||
               calfCircumference != null || neckCircumference != null;
    }
    
    @Override
    public String toString() {
        String displayName = name != null && !name.isEmpty() ? name : date.toString();
        return "BodyMeasurement{name=" + displayName + 
               ", date=" + date + 
               ", height=" + height + 
               ", weight=" + weight + 
               ", bodyFat=" + bodyFatPercentage + "}";
    }
    
    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (obj == null || getClass() != obj.getClass()) return false;
        BodyMeasurement that = (BodyMeasurement) obj;
        return date.equals(that.date);
    }
    
    @Override
    public int hashCode() {
        return date.hashCode();
    }
}