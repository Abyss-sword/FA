package service;

import model.BodyMeasurement;

import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 身体数据导出服务类
 * 支持将身体数据导出为CSV格式
 */
public class BodyDataExporter {
    
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    
    /**
     * 导出身体数据为CSV格式
     * @param measurements 身体数据记录列表
     * @param filePath 文件路径
     * @throws IOException 如果写入文件失败
     */
    public void exportToCSV(List<BodyMeasurement> measurements, String filePath) throws IOException {
        try (FileWriter writer = new FileWriter(filePath, false)) {
            // 写入BOM以支持Excel正确显示中文
            writer.write('\ufeff');
            
            // 写入CSV头部
            writer.write("日期,记录名称,身高(cm),体重(kg),体脂率(%),BMI,上臂围(cm),前臂围(cm),胸围(cm),腰围(cm),臀围(cm),大腿围(cm),小腿围(cm),颈围(cm)\n");
            
            // 按日期排序
            List<BodyMeasurement> sortedMeasurements = new java.util.ArrayList<>(measurements);
            sortedMeasurements.sort((m1, m2) -> m1.getDate().compareTo(m2.getDate()));
            
            // 遍历所有身体数据记录
            for (BodyMeasurement measurement : sortedMeasurements) {
                LocalDate date = measurement.getDate();
                String dateStr = date.format(DATE_FORMATTER);
                String name = measurement.getName() != null ? escapeCSV(measurement.getName()) : "";
                
                // 格式化数据，空值显示为空字符串
                String height = formatValue(measurement.getHeight());
                String weight = formatValue(measurement.getWeight());
                String bodyFat = formatValue(measurement.getBodyFatPercentage());
                String bmi = formatValue(measurement.calculateBMI());
                String arm = formatValue(measurement.getArmCircumference());
                String forearm = formatValue(measurement.getForearmCircumference());
                String chest = formatValue(measurement.getChestCircumference());
                String waist = formatValue(measurement.getWaistCircumference());
                String hip = formatValue(measurement.getHipCircumference());
                String thigh = formatValue(measurement.getThighCircumference());
                String calf = formatValue(measurement.getCalfCircumference());
                String neck = formatValue(measurement.getNeckCircumference());
                
                writer.write(String.format(java.util.Locale.ROOT, "%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s\n",
                        dateStr, name, height, weight, bodyFat, bmi,
                        arm, forearm, chest, waist, hip, thigh, calf, neck));
            }
        }
    }
    
    /**
     * 导出身体数据为详细文本格式
     * @param measurements 身体数据记录列表
     * @param filePath 文件路径
     * @throws IOException 如果写入文件失败
     */
    public void exportToText(List<BodyMeasurement> measurements, String filePath) throws IOException {
        try (FileWriter writer = new FileWriter(filePath, false)) {
            // 写入标题
            writer.write("═══════════════════════════════════════════════════════════\n");
            writer.write("身体数据记录\n");
            writer.write("导出时间: " + LocalDate.now().format(DATE_FORMATTER) + "\n");
            writer.write("═══════════════════════════════════════════════════════════\n\n");
            
            // 按日期排序
            List<BodyMeasurement> sortedMeasurements = new java.util.ArrayList<>(measurements);
            sortedMeasurements.sort((m1, m2) -> m1.getDate().compareTo(m2.getDate()));
            
            if (sortedMeasurements.isEmpty()) {
                writer.write("暂无身体数据记录。\n");
            } else {
                // 遍历所有身体数据记录
                int index = 1;
                for (BodyMeasurement measurement : sortedMeasurements) {
                    LocalDate date = measurement.getDate();
                    String dateStr = date.format(DATE_FORMATTER);
                    
                    writer.write("───────────────────────────────────────────────────────\n");
                    writer.write(String.format(java.util.Locale.ROOT, "记录 %d\n", index));
                    writer.write("日期: " + dateStr + "\n");
                    if (measurement.getName() != null && !measurement.getName().isEmpty()) {
                        writer.write("名称: " + measurement.getName() + "\n");
                    }
                    writer.write("───────────────────────────────────────────────────────\n");
                    
                    // 写入各项数据
                    if (measurement.getHeight() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "身高: %.1f cm\n", measurement.getHeight()));
                    }
                    if (measurement.getWeight() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "体重: %.1f kg\n", measurement.getWeight()));
                    }
                    if (measurement.getBodyFatPercentage() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "体脂率: %.1f %%\n", measurement.getBodyFatPercentage()));
                    }
                    Double bmi = measurement.calculateBMI();
                    if (bmi != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "BMI: %.2f\n", bmi));
                    }
                    
                    writer.write("\n围度数据:\n");
                    if (measurement.getArmCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  上臂围: %.1f cm\n", measurement.getArmCircumference()));
                    }
                    if (measurement.getForearmCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  前臂围: %.1f cm\n", measurement.getForearmCircumference()));
                    }
                    if (measurement.getChestCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  胸围: %.1f cm\n", measurement.getChestCircumference()));
                    }
                    if (measurement.getWaistCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  腰围: %.1f cm\n", measurement.getWaistCircumference()));
                    }
                    if (measurement.getHipCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  臀围: %.1f cm\n", measurement.getHipCircumference()));
                    }
                    if (measurement.getThighCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  大腿围: %.1f cm\n", measurement.getThighCircumference()));
                    }
                    if (measurement.getCalfCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  小腿围: %.1f cm\n", measurement.getCalfCircumference()));
                    }
                    if (measurement.getNeckCircumference() != null) {
                        writer.write(String.format(java.util.Locale.ROOT, "  颈围: %.1f cm\n", measurement.getNeckCircumference()));
                    }
                    
                    writer.write("\n");
                    index++;
                }
            }
            
            writer.write("═══════════════════════════════════════════════════════════\n");
            writer.write("导出完成\n");
        }
    }
    
    /**
     * 格式化数值，空值返回空字符串
     */
    private String formatValue(Double value) {
        if (value == null) {
            return "";
        }
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }
    
    /**
     * 转义CSV字段中的特殊字符
     * @param field 原始字段
     * @return 转义后的字段
     */
    private String escapeCSV(String field) {
        if (field == null) {
            return "";
        }
        // 如果包含逗号、引号或换行符，需要用引号括起来，并转义引号
        if (field.contains(",") || field.contains("\"") || field.contains("\n")) {
            return "\"" + field.replace("\"", "\"\"") + "\"";
        }
        return field;
    }
}

