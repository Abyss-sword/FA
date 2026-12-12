package application.analysis.core;

import domain.exercise.ExerciseIds;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.StorageException;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3 硬化 A：JdbcDatasetEnrichment 把计划版本/动作库 ID/身体测量/饮食带入数据集与 datasetVersion。 */
class DatasetEnrichmentTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);
    private static final String PLAN_UUID = "plan-enrich-uuid";

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectories(tempDir.resolve("data"));
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        seedPlanVersion();
        seedExercises();
        seedBodyData(DAY, 80.5, 18.5, 82.0, "body-uuid-1");
        seedBodyData(DAY.minusDays(10), 79.0, null, null, "body-uuid-0");
        seedDiet(DAY, "LUNCH", "鸡胸肉", 520, 48, 12, 14, "MANUAL", "diet-uuid-1");
        seedDiet(DAY.minusDays(10), "DINNER", "米饭", 300, 6, 60, 2, "MANUAL", "diet-uuid-0");
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static TrainingPlan plan() {
        TrainingPlan plan = new TrainingPlan("补充数据计划");
        plan.setUuid(PLAN_UUID);
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("未知动作", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        return plan;
    }

    private static AnalysisDataset dataset() {
        return AnalysisDatasetBuilder.from(plan(), Instant.EPOCH,
                JdbcDatasetEnrichment.load(plan()));
    }

    @Test
    @DisplayName("JdbcDatasetEnrichment 只读装载最新 plan_version/动作库 ID/身体测量/饮食")
    void loadReadsAllEnrichment() {
        AnalysisDatasetEnrichment enrichment = JdbcDatasetEnrichment.load(plan());
        assertEquals("pv-2", enrichment.planInfo().versionId());
        assertEquals(2, enrichment.planInfo().versionNumber());
        assertEquals("2026-12-01T00:00:00Z", enrichment.planInfo().versionCreatedAt());
        assertEquals(PLAN_UUID, enrichment.planInfo().planUuid());
        assertEquals(4, enrichment.measurements().size(), "DAY 行的体重/体脂/腰围 + 10 天前的体重");
        assertEquals(2, enrichment.diets().size());
        assertEquals("EX-BENCH", enrichment.catalogIdFor(
                new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED)));

        AnalysisDataset dataset = dataset();
        assertEquals("pv-2", dataset.planInfo().versionId());
        assertEquals(2, dataset.planInfo().versionNumber());
        assertEquals("EX-BENCH", dataset.exercises().get(0).catalogExerciseId());
        assertEquals("", dataset.exercises().get(1).catalogExerciseId(), "未知动作不注册、不伪造 ID");

        AnalysisDataset.MeasurementInfo weight = dataset.measurements().stream()
                .filter(item -> item.kind().equals(JdbcDatasetEnrichment.KIND_WEIGHT))
                .filter(item -> item.date().equals(DAY))
                .findFirst().orElseThrow();
        assertEquals(80.5, weight.value(), 1e-9);
        assertEquals("kg", weight.unit());
        AnalysisDataset.MeasurementInfo bodyFat = dataset.measurements().stream()
                .filter(item -> item.kind().equals(JdbcDatasetEnrichment.KIND_BODY_FAT))
                .findFirst().orElseThrow();
        assertEquals(18.5, bodyFat.value(), 1e-9);
        assertEquals("%", bodyFat.unit());
        AnalysisDataset.MeasurementInfo waist = dataset.measurements().stream()
                .filter(item -> item.kind().equals(JdbcDatasetEnrichment.KIND_WAIST))
                .findFirst().orElseThrow();
        assertEquals(82.0, waist.value(), 1e-9);

        AnalysisDataset.DietInfo lunch = dataset.diets().stream()
                .filter(item -> item.name().equals("鸡胸肉"))
                .findFirst().orElseThrow();
        assertEquals(DAY, lunch.date());
        assertEquals("LUNCH", lunch.meal());
        assertEquals("MANUAL", lunch.provenance());
        assertEquals(520.0, lunch.calories(), 1e-9);
        assertEquals(48.0, lunch.proteinG(), 1e-9);
        assertEquals(12.0, lunch.carbsG(), 1e-9);
        assertEquals(14.0, lunch.fatG(), 1e-9);
    }

    @Test
    @DisplayName("datasetVersion 随身体测量与饮食变化")
    void datasetVersionChangesWithBodyAndDiet() {
        String before = dataset().datasetVersion();
        seedBodyData(DAY, 81.0, 18.5, 82.0, "body-uuid-1");
        String afterBody = dataset().datasetVersion();
        assertNotEquals(before, afterBody, "身体测量变化必须反映到 datasetVersion");
        seedDiet(DAY, "LUNCH", "鸡胸肉", 560, 50, 12, 14, "MANUAL", "diet-uuid-1");
        String afterDiet = dataset().datasetVersion();
        assertNotEquals(afterBody, afterDiet, "饮食变化必须反映到 datasetVersion");
    }

    @Test
    @DisplayName("window 保留 planInfo，身体测量/饮食按日期窗裁剪")
    void windowFiltersBodyAndDiet() {
        AnalysisDataset dataset = dataset();
        AnalysisDataset windowed = dataset.window(DAY, DAY);
        assertEquals("pv-2", windowed.planInfo().versionId());
        assertEquals(1, windowed.measurements().stream()
                .filter(item -> item.kind().equals(JdbcDatasetEnrichment.KIND_WEIGHT)).count());
        assertEquals(1, windowed.diets().size());
        assertEquals("鸡胸肉", windowed.diets().get(0).name());
    }

    @Test
    @DisplayName("没有 plan_version 的计划只返回身份、不伪造版本号")
    void missingPlanVersionKeepsIdentityOnly() {
        TrainingPlan plan = plan();
        plan.setUuid("plan-without-version");
        AnalysisDatasetEnrichment enrichment = JdbcDatasetEnrichment.load(plan);
        assertEquals("plan-without-version", enrichment.planInfo().planUuid());
        assertEquals("", enrichment.planInfo().versionId());
        assertNull(enrichment.planInfo().versionNumber());
        assertFalse(enrichment.planInfo().hasVersion());
    }

    @Test
    @DisplayName("表缺失时身体/饮食为空并记日志，不影响计划与动作数据")
    void missingTablesYieldEmptyLists() {
        dropTable("body_data");
        dropTable("diet_entry");
        AnalysisDatasetEnrichment enrichment = JdbcDatasetEnrichment.load(plan());
        assertTrue(enrichment.measurements().isEmpty());
        assertTrue(enrichment.diets().isEmpty());
        assertEquals("pv-2", enrichment.planInfo().versionId());
        assertEquals("EX-BENCH", enrichment.catalogIdFor(
                new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED)));
    }

    @Test
    @DisplayName("schema 错误（缺列）不被吞掉，抛 StorageException")
    void schemaErrorPropagates() {
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE body_data DROP COLUMN weight");
        } catch (java.sql.SQLException e) {
            throw new AssertionError("准备 schema 错误失败", e);
        }
        assertThrows(StorageException.class, () -> JdbcDatasetEnrichment.load(plan()));
    }

    private static void seedPlanVersion() {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO plan_version(id, plan_id, plan_uuid, version, created_at, reason,
                        parent_version_id, snapshot_json, published)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """)) {
                ps.setString(1, "pv-1");
                ps.setNull(2, java.sql.Types.INTEGER);
                ps.setString(3, PLAN_UUID);
                ps.setInt(4, 1);
                ps.setString(5, "2026-11-01T00:00:00Z");
                ps.setString(6, "TEST");
                ps.setNull(7, java.sql.Types.VARCHAR);
                ps.setString(8, "{}");
                ps.setInt(9, 1);
                ps.executeUpdate();
                ps.setString(1, "pv-2");
                ps.setInt(4, 2);
                ps.setString(5, "2026-12-01T00:00:00Z");
                ps.executeUpdate();
            }
            return null;
        }, "写入计划版本失败");
    }

    private static void seedExercises() {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO exercise(exercise_id, name_zh, name_en, tracking_type, source,
                        custom_flag, active) VALUES (?,?,?,?,?,?,?)
                    """)) {
                ps.setString(1, "EX-BENCH");
                ps.setString(2, "卧推");
                ps.setString(3, "Bench Press");
                ps.setString(4, "WEIGHTED");
                ps.setString(5, "BUILTIN");
                ps.setInt(6, 0);
                ps.setInt(7, 1);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO exercise_alias(exercise_id, alias, normalized, source, confidence)
                    VALUES (?,?,?,?,?)
                    """)) {
                ps.setString(1, "EX-BENCH");
                ps.setString(2, "杠铃卧推");
                ps.setString(3, ExerciseIds.matchKey("杠铃卧推"));
                ps.setString(4, "BUILTIN");
                ps.setDouble(5, 1.0);
                ps.executeUpdate();
            }
            return null;
        }, "写入动作库失败");
    }

    private static void seedBodyData(LocalDate date, double weight, Double bodyFat, Double waist,
                                     String uuid) {
        Database.inTransaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE body_data SET date=?, weight=?, body_fat=?, waist=? WHERE uuid=?")) {
                update.setString(1, date.toString());
                update.setDouble(2, weight);
                if (bodyFat == null) update.setNull(3, java.sql.Types.REAL); else update.setDouble(3, bodyFat);
                if (waist == null) update.setNull(4, java.sql.Types.REAL); else update.setDouble(4, waist);
                update.setString(5, uuid);
                if (update.executeUpdate() > 0) {
                    return null;
                }
            }
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO body_data(user_id, date, weight, body_fat, waist, uuid, profile_id)
                    VALUES (?,?,?,?,?,?,?)
                    """)) {
                ps.setInt(1, 1);
                ps.setString(2, date.toString());
                ps.setDouble(3, weight);
                if (bodyFat == null) ps.setNull(4, java.sql.Types.REAL); else ps.setDouble(4, bodyFat);
                if (waist == null) ps.setNull(5, java.sql.Types.REAL); else ps.setDouble(5, waist);
                ps.setString(6, uuid);
                ps.setString(7, Database.DEFAULT_PROFILE_ID);
                ps.executeUpdate();
            }
            return null;
        }, "写入身体数据失败");
    }

    private static void seedDiet(LocalDate date, String meal, String name, double calories,
                                 double protein, double carbs, double fat, String provenance,
                                 String uuid) {
        Database.inTransaction(connection -> {
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE diet_entry SET entry_date=?, meal=?, name=?, calories=?, protein=?, "
                            + "carbs=?, fat=?, provenance=? WHERE uuid=?")) {
                update.setString(1, date.toString());
                update.setString(2, meal);
                update.setString(3, name);
                update.setDouble(4, calories);
                update.setDouble(5, protein);
                update.setDouble(6, carbs);
                update.setDouble(7, fat);
                update.setString(8, provenance);
                update.setString(9, uuid);
                if (update.executeUpdate() > 0) {
                    return null;
                }
            }
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO diet_entry(entry_date, meal, name, calories, protein, carbs, fat,
                        provenance, uuid, profile_id)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """)) {
                ps.setString(1, date.toString());
                ps.setString(2, meal);
                ps.setString(3, name);
                ps.setDouble(4, calories);
                ps.setDouble(5, protein);
                ps.setDouble(6, carbs);
                ps.setDouble(7, fat);
                ps.setString(8, provenance);
                ps.setString(9, uuid);
                ps.setString(10, Database.DEFAULT_PROFILE_ID);
                ps.executeUpdate();
            }
            return null;
        }, "写入饮食记录失败");
    }

    private static void dropTable(String table) {
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE " + table);
        } catch (java.sql.SQLException e) {
            throw new AssertionError("删除测试表失败：" + table, e);
        }
    }
}
