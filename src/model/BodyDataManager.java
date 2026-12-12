package model;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import util.LanguageManager;

/**
 * 身体数据管理类
 * 管理现有身体数据记录和目标身体数据
 */
public class BodyDataManager implements Serializable {
    private static final long serialVersionUID = 1L;
    
    private final List<BodyMeasurement> measurements = new ArrayList<>();  // 历史测量记录
    private BodyMeasurement targetMeasurement;  // 目标数据
    
    /**
     * 添加身体数据记录
     * @param measurement 身体数据记录
     */
    public void addMeasurement(BodyMeasurement measurement) {
        if (measurement == null) {
            throw new IllegalArgumentException("身体数据记录不能为null");
        }
        // 如果该日期已有记录，则替换
        removeMeasurementByDate(measurement.getDate());
        measurements.add(measurement);
        // 按日期排序
        measurements.sort(Comparator.comparing(BodyMeasurement::getDate));
    }
    
    /**
     * 根据日期获取身体数据记录
     * @param date 日期
     * @return 该日期的身体数据记录，如果不存在则返回null
     */
    public BodyMeasurement getMeasurementByDate(LocalDate date) {
        if (date == null) {
            return null;
        }
        return measurements.stream()
                .filter(m -> m.getDate().equals(date))
                .findFirst()
                .orElse(null);
    }
    
    /**
     * 获取最新的身体数据记录
     * @return 最新的记录，如果没有记录则返回null
     */
    public BodyMeasurement getLatestMeasurement() {
        if (measurements.isEmpty()) {
            return null;
        }
        return measurements.get(measurements.size() - 1);
    }
    
    /**
     * 获取所有身体数据记录（按日期排序）
     * @return 所有记录的列表
     */
    public List<BodyMeasurement> getAllMeasurements() {
        return new ArrayList<>(measurements);
    }
    
    /**
     * 根据日期删除身体数据记录
     * @param date 日期
     * @return 如果成功删除返回true，如果记录不存在返回false
     */
    public boolean removeMeasurementByDate(LocalDate date) {
        if (date == null) {
            return false;
        }
        return measurements.removeIf(m -> m.getDate().equals(date));
    }
    
    /**
     * 根据名称获取身体数据记录
     * @param name 记录名称
     * @return 该名称的身体数据记录，如果不存在则返回null
     */
    public BodyMeasurement getMeasurementByName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        return measurements.stream()
                .filter(m -> name.equals(m.getName()))
                .findFirst()
                .orElse(null);
    }
    
    /**
     * 删除身体数据记录
     * @param measurement 要删除的记录
     * @return 如果成功删除返回true，如果记录不存在返回false
     */
    public boolean removeMeasurement(BodyMeasurement measurement) {
        if (measurement == null) {
            return false;
        }
        return measurements.remove(measurement);
    }
    
    /**
     * 更新身体数据记录
     * @param oldMeasurement 旧记录
     * @param newMeasurement 新记录
     * @return 如果成功更新返回true，如果旧记录不存在返回false
     */
    public boolean updateMeasurement(BodyMeasurement oldMeasurement, BodyMeasurement newMeasurement) {
        if (oldMeasurement == null || newMeasurement == null) {
            return false;
        }
        int index = measurements.indexOf(oldMeasurement);
        if (index == -1) {
            return false;
        }
        measurements.set(index, newMeasurement);
        // 重新排序
        measurements.sort(Comparator.comparing(BodyMeasurement::getDate));
        return true;
    }
    
    /**
     * 设置目标身体数据
     * @param target 目标数据
     */
    public void setTargetMeasurement(BodyMeasurement target) {
        this.targetMeasurement = target;
    }
    
    /**
     * 获取目标身体数据
     * @return 目标数据，如果未设置则返回null
     */
    public BodyMeasurement getTargetMeasurement() {
        return targetMeasurement;
    }
    
    /**
     * 清除目标数据
     */
    public void clearTarget() {
        this.targetMeasurement = null;
    }
    
    /**
     * 获取指定日期范围内的身体数据记录
     * @param startDate 开始日期（包含）
     * @param endDate 结束日期（包含）
     * @return 该日期范围内的记录列表
     */
    public List<BodyMeasurement> getMeasurementsInRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null || endDate == null) {
            return new ArrayList<>();
        }
        return measurements.stream()
                .filter(m -> !m.getDate().isBefore(startDate) && !m.getDate().isAfter(endDate))
                .sorted(Comparator.comparing(BodyMeasurement::getDate))
                .collect(Collectors.toList());
    }
    
    /**
     * 比较现有数据与目标数据的差异
     * @param current 现有数据（如果为null，则使用最新记录）
     * @return 对比结果字符串
     */
    public String compareWithTarget(BodyMeasurement current) {
        LanguageManager langManager = LanguageManager.getInstance();

        if (targetMeasurement == null) {
            return langManager.getString("body.data.no.target");
        }
        if (current == null) {
            current = getLatestMeasurement();
        }
        if (current == null) {
            return langManager.getString("body.data.no.current");
        }

        StringBuilder sb = new StringBuilder();
        sb.append(langManager.getString("body.data.compare.title")).append("\n");
                sb.append(java.text.MessageFormat.format(langManager.getString("body.data.compare.date"), current.getDate())).append("\n\n");

        appendCompareLine(sb, "body.data.metric.height", "cm", current.getHeight(),
                targetMeasurement.getHeight(), true);
        appendCompareLine(sb, "body.data.metric.weight", "kg", current.getWeight(),
                targetMeasurement.getWeight(), false);
        appendCompareLine(sb, "body.data.metric.bodyFat", "%", current.getBodyFatPercentage(),
                targetMeasurement.getBodyFatPercentage(), false);
        appendCompareLine(sb, "body.data.metric.arm", "cm", current.getArmCircumference(),
                targetMeasurement.getArmCircumference(), true);
        appendCompareLine(sb, "body.data.metric.chest", "cm", current.getChestCircumference(),
                targetMeasurement.getChestCircumference(), true);
        appendCompareLine(sb, "body.data.metric.waist", "cm", current.getWaistCircumference(),
                targetMeasurement.getWaistCircumference(), false);
        appendCompareLine(sb, "body.data.metric.forearm", "cm", current.getForearmCircumference(),
                targetMeasurement.getForearmCircumference(), true);
        appendCompareLine(sb, "body.data.metric.hip", "cm", current.getHipCircumference(),
                targetMeasurement.getHipCircumference(), true);
        appendCompareLine(sb, "body.data.metric.thigh", "cm", current.getThighCircumference(),
                targetMeasurement.getThighCircumference(), true);
        appendCompareLine(sb, "body.data.metric.calf", "cm", current.getCalfCircumference(),
                targetMeasurement.getCalfCircumference(), true);
        appendCompareLine(sb, "body.data.metric.neck", "cm", current.getNeckCircumference(),
                targetMeasurement.getNeckCircumference(), false);

        appendCompareLine(sb, "body.data.metric.bmi", "", current.calculateBMI(),
                targetMeasurement.calculateBMI(), false);
        return sb.toString();
    }

    /** 输出一行指标对比：{status} 指标: 当前值 (目标: X, 差异: ±Y)。 */
    private void appendCompareLine(StringBuilder sb, String labelKey, String unit,
                                   Double current, Double target, boolean higherIsBetter) {
        if (current == null || target == null) {
            return;
        }
        LanguageManager langManager = LanguageManager.getInstance();
        double diff = current - target;
        String status = diff == 0 ? "＝" : ((higherIsBetter ? diff > 0 : diff < 0) ? "↑" : "↓");
        String currentText = String.format(java.util.Locale.ROOT, "%.1f%s", current, unit);
        String targetText = String.format(java.util.Locale.ROOT, "%.1f%s", target, unit);
        String diffText = String.format(java.util.Locale.ROOT, "%+.1f%s", diff, unit);
        sb.append(java.text.MessageFormat.format(langManager.getString("body.data.compare.line"),
                status, langManager.getString(labelKey), currentText, targetText, diffText)).append("\n");
    }

}