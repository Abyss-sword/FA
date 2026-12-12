package service;

import model.*;

import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 训练日志导出服务类
 * 支持将训练日志导出为CSV格式
 */
public class TrainingLogExporter {
    
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    
    /**
     * 导出训练日志为CSV格式
     * @param plan 训练计划
     * @param filePath 文件路径
     * @throws IOException 如果写入文件失败
     */
    public void exportToCSV(TrainingPlan plan, String filePath) throws IOException {
        try (FileWriter writer = new FileWriter(filePath, false)) {
            // 写入BOM以支持Excel正确显示中文
            writer.write('\ufeff');
            
            // 写入CSV头部
            writer.write("日期,动作名称,肌群,动作类型,组数,重量(kg),次数,RPE,训练量\n");
            
            // 按日期排序会话
            List<TrainingSession> sessions = plan.getSessions();
            sessions.sort((s1, s2) -> s1.getDate().compareTo(s2.getDate()));
            
            // 遍历所有训练会话
            for (TrainingSession session : sessions) {
                LocalDate date = session.getDate();
                String dateStr = date.format(DATE_FORMATTER);
                
                // 遍历该会话的所有训练记录
                for (TrainingRecord record : session.getRecords()) {
                    Exercise exercise = record.getExercise();
                    String exerciseName = escapeCSV(exercise.getName());
                    String muscleGroup = escapeCSV(exercise.getMuscleGroup().getDescription());
                    String exerciseType = escapeCSV(exercise.getExerciseType().getDescription());
                    double rpe = record.getRpe();
                    double volume = record.getVolume();
                    
                    // 获取所有组的数据
                    List<TrainingSet> sets = record.getSets();
                    
                    if (sets.isEmpty()) {
                        // 如果没有组数据，只写一行基本信息
                        writer.write(String.format(java.util.Locale.ROOT, "%s,%s,%s,%s,0,0,0,%.1f,%.0f\n",
                                dateStr, exerciseName, muscleGroup, exerciseType, rpe, volume));
                    } else {
                        // 为每一组写入一行
                        for (int i = 0; i < sets.size(); i++) {
                            TrainingSet set = sets.get(i);
                            double weight = set.getWeight();
                            int reps = set.getReps();
                            
                            // 第一组包含完整信息，其他组只包含组数据
                            if (i == 0) {
                                writer.write(String.format(java.util.Locale.ROOT, "%s,%s,%s,%s,%d,%.1f,%d,%.1f,%.0f\n",
                                        dateStr, exerciseName, muscleGroup, exerciseType,
                                        sets.size(), weight, reps, rpe, volume));
                            } else {
                                writer.write(String.format(java.util.Locale.ROOT, "%s,%s,%s,%s,%d,%.1f,%d,,%.0f\n",
                                        dateStr, exerciseName, muscleGroup, exerciseType,
                                        sets.size(), weight, reps, volume));
                            }
                        }
                    }
                }
            }
        }
    }
    
    /**
     * 导出训练日志为详细文本格式
     * @param plan 训练计划
     * @param filePath 文件路径
     * @throws IOException 如果写入文件失败
     */
    public void exportToText(TrainingPlan plan, String filePath) throws IOException {
        try (FileWriter writer = new FileWriter(filePath, false)) {
            // 写入计划信息
            writer.write("═══════════════════════════════════════════════════════════\n");
            writer.write("训练计划: " + plan.getName() + "\n");
            writer.write("导出时间: " + LocalDate.now().format(DATE_FORMATTER) + "\n");
            writer.write("═══════════════════════════════════════════════════════════\n\n");
            
            // 按日期排序会话
            List<TrainingSession> sessions = plan.getSessions();
            sessions.sort((s1, s2) -> s1.getDate().compareTo(s2.getDate()));
            
            if (sessions.isEmpty()) {
                writer.write("暂无训练记录。\n");
            } else {
                // 遍历所有训练会话
                for (TrainingSession session : sessions) {
                    LocalDate date = session.getDate();
                    String dateStr = date.format(DATE_FORMATTER);
                    
                    writer.write("───────────────────────────────────────────────────────\n");
                    writer.write("训练日期: " + dateStr + "\n");
                    writer.write("总训练量: " + String.format(java.util.Locale.ROOT, "%.0f", session.getTotalVolume()) + "\n");
                    writer.write("训练动作数: " + session.getRecords().size() + "\n");
                    writer.write("───────────────────────────────────────────────────────\n\n");
                    
                    // 遍历该会话的所有训练记录
                    int recordIndex = 1;
                    for (TrainingRecord record : session.getRecords()) {
                        Exercise exercise = record.getExercise();
                        
                        writer.write(String.format(java.util.Locale.ROOT, "动作 %d: %s\n", recordIndex, exercise.getName()));
                        writer.write(String.format(java.util.Locale.ROOT, "  肌群: %s\n", exercise.getMuscleGroup().getDescription()));
                        writer.write(String.format(java.util.Locale.ROOT, "  类型: %s\n", exercise.getExerciseType().getDescription()));
                        writer.write(String.format(java.util.Locale.ROOT, "  RPE: %.1f\n", record.getRpe()));
                        writer.write(String.format(java.util.Locale.ROOT, "  训练量: %.0f\n", record.getVolume()));
                        writer.write("  详细数据:\n");
                        
                        // 写入所有组的数据
                        List<TrainingSet> sets = record.getSets();
                        for (int i = 0; i < sets.size(); i++) {
                            TrainingSet set = sets.get(i);
                            writer.write(String.format(java.util.Locale.ROOT, "    第%d组: %d kg × %d 次 (训练量: %.0f)\n",
                                    i + 1, set.getWeight(), set.getReps(), set.getVolume()));
                        }
                        
                        writer.write("\n");
                        recordIndex++;
                    }
                }
            }
            
            writer.write("═══════════════════════════════════════════════════════════\n");
            writer.write("导出完成\n");
        }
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

