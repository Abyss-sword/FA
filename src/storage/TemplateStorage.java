package storage;

import model.TrainingPlanTemplate;

import java.io.*;
import java.nio.file.Files;
import java.sql.*;
import java.util.*;

/**
 * 自定义训练模板：结构化数据存 SQLite（template / template_exercise）。
 * 旧版 templates.dat 首次读取时自动迁移并改名 .migrated。
 */
public class TemplateStorage {

    private final String filePath;
    private boolean legacyChecked;

    public TemplateStorage() {
        // 工作区数据目录在启动/安全重启时才确定，路径必须延迟解析，不能做成类静态常量。
        this(util.StoragePaths.templateFile().toString());
    }

    public TemplateStorage(String filePath) {
        this.filePath = filePath;
    }

    public void saveTemplate(TrainingPlanTemplate template) throws IOException, ClassNotFoundException {
        saveTemplateToDb(template);
    }

    public TrainingPlanTemplate loadTemplate(String templateName) throws IOException, ClassNotFoundException {
        migrateLegacyIfNeeded();
        String sql = "SELECT id, name, description, template_type FROM template WHERE name = ?";
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, templateName);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return readTemplate(connection, rs);
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return null;
            }
            throw new IOException("读取模板失败", e);
        }
    }

    public List<TrainingPlanTemplate> loadAllTemplates() throws IOException, ClassNotFoundException {
        migrateLegacyIfNeeded();
        List<TrainingPlanTemplate> templates = new ArrayList<>();
        String sql = "SELECT id, name, description, template_type FROM template ORDER BY name";
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                templates.add(readTemplate(connection, rs));
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return templates;
            }
            throw new IOException("读取模板列表失败", e);
        }
        return templates;
    }

    public boolean deleteTemplate(String templateName) throws IOException, ClassNotFoundException {
        migrateLegacyIfNeeded();
        try (Connection connection = Database.getConnection();
             PreparedStatement deleteExercises = connection.prepareStatement(
                     "DELETE FROM template_exercise WHERE template_id IN "
                             + "(SELECT id FROM template WHERE name = ?)");
             PreparedStatement deleteTemplate = connection.prepareStatement(
                     "DELETE FROM template WHERE name = ?")) {
            deleteExercises.setString(1, templateName);
            deleteExercises.executeUpdate();
            deleteTemplate.setString(1, templateName);
            return deleteTemplate.executeUpdate() > 0;
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                return false;
            }
            throw new IOException("删除模板失败", e);
        }
    }

    public boolean templateExists(String templateName) throws IOException, ClassNotFoundException {
        return loadTemplate(templateName) != null;
    }

    public List<String> getAllTemplateNames() throws IOException, ClassNotFoundException {
        List<String> names = new ArrayList<>();
        for (TrainingPlanTemplate template : loadAllTemplates()) {
            names.add(template.getName());
        }
        return names;
    }

    private void saveTemplateToDb(TrainingPlanTemplate template) throws IOException, ClassNotFoundException {
        Database.inTransaction(connection -> {
            long templateId;
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id FROM template WHERE name = ?")) {
                select.setString(1, template.getName());
                try (ResultSet rs = select.executeQuery()) {
                    templateId = rs.next() ? rs.getLong(1) : -1;
                }
            }
            if (templateId > 0) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE template SET description = ?, template_type = ?, "
                                + "updated_at = CURRENT_TIMESTAMP WHERE id = ?")) {
                    update.setString(1, template.getDescription());
                    update.setString(2, template.getType().name());
                    update.setLong(3, templateId);
                    update.executeUpdate();
                }
            } else {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO template (name, description, template_type, updated_at, uuid) "
                                + "VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)",
                        Statement.RETURN_GENERATED_KEYS)) {
                    insert.setString(1, template.getName());
                    insert.setString(2, template.getDescription());
                    insert.setString(3, template.getType().name());
                    insert.setString(4, java.util.UUID.randomUUID().toString());
                    insert.executeUpdate();
                    try (ResultSet keys = insert.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new SQLException("保存模板失败：未获得ID");
                        }
                        templateId = keys.getLong(1);
                    }
                }
            }
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM template_exercise WHERE template_id = ?")) {
                delete.setLong(1, templateId);
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO template_exercise (template_id, sort_order, name, muscle_group, exercise_type) "
                            + "VALUES (?, ?, ?, ?, ?)")) {
                int order = 1;
                for (model.Exercise exercise : template.getExercises()) {
                    insert.setLong(1, templateId);
                    insert.setInt(2, order++);
                    insert.setString(3, exercise.getName());
                    insert.setString(4, exercise.getMuscleGroup().name());
                    insert.setString(5, exercise.getExerciseType().name());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            return null;
        }, "保存模板失败");
    }

    private TrainingPlanTemplate readTemplate(Connection connection, ResultSet row) throws SQLException {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
                row.getString("name"), row.getString("description"),
                parseType(row.getString("template_type")));
        long templateId = row.getLong("id");
        try (PreparedStatement stmt = connection.prepareStatement(
                "SELECT name, muscle_group, exercise_type FROM template_exercise "
                        + "WHERE template_id = ? ORDER BY sort_order")) {
            stmt.setLong(1, templateId);
            try (ResultSet exercises = stmt.executeQuery()) {
                while (exercises.next()) {
                    template.addExercise(new model.Exercise(exercises.getString("name"),
                            parseGroup(exercises.getString("muscle_group")),
                            parseExerciseType(exercises.getString("exercise_type"))));
                }
            }
        }
        return template;
    }

    private TrainingPlanTemplate.TemplateType parseType(String value) {
        try {
            return TrainingPlanTemplate.TemplateType.valueOf(value);
        } catch (Exception e) {
            return TrainingPlanTemplate.TemplateType.CUSTOM;
        }
    }

    private model.MuscleGroup parseGroup(String value) {
        try {
            return model.MuscleGroup.valueOf(value);
        } catch (Exception e) {
            return model.MuscleGroup.OTHERS;
        }
    }

    private model.ExerciseType parseExerciseType(String value) {
        try {
            return model.ExerciseType.valueOf(value);
        } catch (Exception e) {
            return model.ExerciseType.BODYWEIGHT;
        }
    }

    /** 旧版 templates.dat 迁移：仅在数据库为空且旧文件存在时执行一次。 */
    private synchronized void migrateLegacyIfNeeded() {
        if (legacyChecked) {
            return;
        }
        legacyChecked = true;
        File file = new File(filePath);
        if (!file.isFile()) {
            return;
        }
        try {
            long count;
            try (Connection connection = Database.getConnection();
                 Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM template")) {
                count = rs.next() ? rs.getLong(1) : 0;
            }
            if (count > 0) {
                return;
            }
            Map<String, TemplateData> legacy = loadLegacyMap(file);
            for (TemplateData data : legacy.values()) {
                saveTemplateToDb(convertFromTemplateData(data));
            }
            Files.move(file.toPath(), file.toPath().resolveSibling(file.getName() + ".migrated"));
        } catch (Exception e) {
            util.AppLog.warn("迁移旧模板失败：" + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, TemplateData> loadLegacyMap(File file) throws IOException, ClassNotFoundException {
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(file))) {
            Map<String, TemplateData> templates = (Map<String, TemplateData>) ois.readObject();
            return templates == null ? new HashMap<>() : templates;
        }
    }

    private TrainingPlanTemplate convertFromTemplateData(TemplateData data) {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
                data.templateName, data.description, data.type);
        template.setExercises(data.exercises);
        return template;
    }

    private static boolean isMissingTable(SQLException e) {
        return e.getMessage() != null && e.getMessage().contains("no such table");
    }

    /** 旧序列化数据类；名字必须保留，否则无法反序列化 templates.dat。 */
    private static class TemplateData implements Serializable {
        private static final long serialVersionUID = 1L;
        String templateName;
        String description;
        TrainingPlanTemplate.TemplateType type;
        List<model.Exercise> exercises;
    }
}
