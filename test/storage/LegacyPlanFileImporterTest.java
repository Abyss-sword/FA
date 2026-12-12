package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import application.planning.PlanSnapshotCodec;
import application.planning.PlanVersionService;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import storage.PlanVersionStorage.PlanVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** 旧版计划文件导入：只补数据库缺少的计划，导入成功后改名，不重复导入。 */
class LegacyPlanFileImporterTest {

    @TempDir
    Path tempDir;

    private DatabaseTrainingPlanStorage dbStorage;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        dbStorage = new DatabaseTrainingPlanStorage();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static TrainingPlan plan(String name, String exerciseName) {
        TrainingPlan plan = new TrainingPlan(name);
        plan.addExercise(new Exercise(exerciseName, MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        return plan;
    }

    @Test
    @SuppressWarnings("deprecation")
    void importsMissingPlanAndMarksFile() throws Exception {
        Path legacyFile = StoragePaths.planFile();
        new FileTrainingPlanStorage(legacyFile.toString())
                .savePlan("旧计划", plan("旧计划", "卧推"));

        int imported = LegacyPlanFileImporter.importIfNeeded(dbStorage);

        assertEquals(1, imported);
        TrainingPlan loaded = dbStorage.loadPlanDefinition("旧计划");
        assertNotNull(loaded);
        assertEquals("卧推", loaded.getExercises().get(0).getName());
        assertFalse(Files.exists(legacyFile), "导入后旧文件应改名");
        assertTrue(Files.exists(legacyFile.resolveSibling("training_plans.dat.migrated")));
    }

    @Test
    @SuppressWarnings("deprecation")
    void secondRunImportsNothing() throws Exception {
        Path legacyFile = StoragePaths.planFile();
        new FileTrainingPlanStorage(legacyFile.toString())
                .savePlan("旧计划", plan("旧计划", "深蹲"));

        assertEquals(1, LegacyPlanFileImporter.importIfNeeded(dbStorage));
        assertEquals(0, LegacyPlanFileImporter.importIfNeeded(dbStorage));
    }

    @Test
    void noFileMeansNoImport() {
        assertEquals(0, LegacyPlanFileImporter.importIfNeeded(dbStorage));
    }

    @Test
    @SuppressWarnings("deprecation")
    @DisplayName("旧计划导入保留组数/重量/次数，RPE/RIR 缺失保持 null，版本快照与导入内容一致")
    void importPreservesSetsAndVersionSnapshotMatches() throws Exception {
        Path legacyFile = StoragePaths.planFile();
        TrainingPlan legacyPlan = plan("旧计划保真", "卧推");
        TrainingSet heavy = new TrainingSet(100.5, 5);
        TrainingSet backOff = new TrainingSet(80.0, 8);
        legacyPlan.setPlannedSets("卧推", List.of(heavy, backOff));
        new FileTrainingPlanStorage(legacyFile.toString()).savePlan("旧计划保真", legacyPlan);

        assertEquals(1, LegacyPlanFileImporter.importIfNeeded(dbStorage));

        TrainingPlan imported = dbStorage.loadPlanDefinition("旧计划保真");
        assertNotNull(imported);
        assertNotNull(imported.getUuid(), "导入后计划应有 v8 稳定 uuid");
        List<TrainingSet> importedSets = imported.getPlannedSets("卧推");
        assertEquals(2, importedSets.size(), "组数必须保留");
        assertEquals(100.5, importedSets.get(0).getWeight(), 1e-9, "小数重量必须保留");
        assertEquals(5, importedSets.get(0).getReps());
        assertEquals(80.0, importedSets.get(1).getWeight(), 1e-9);
        assertEquals(8, importedSets.get(1).getReps());
        assertNull(importedSets.get(0).getRpe(), "旧文件格式没有 RPE，导入后不得伪造 8");
        assertNull(importedSets.get(0).getRir(), "旧文件格式没有 RIR，导入后不得伪造 0");

        PlanVersion version = new PlanVersionService().publishCurrent(imported, "IMPORT");
        assertEquals(1, version.version());
        PlanSnapshotCodec.PlanSnapshot snapshot = PlanSnapshotCodec.decodePlan(version.snapshotJson());
        assertEquals("旧计划保真", snapshot.name());
        PlanSnapshotCodec.ExercisePrescription exercise = snapshot.findExercise("卧推");
        assertNotNull(exercise);
        assertEquals(importedSets.size(), exercise.plannedSets().size(),
                "版本快照的组数必须与导入内容一致");
        for (int i = 0; i < importedSets.size(); i++) {
            PlanSnapshotCodec.SetPrescription set = exercise.plannedSets().get(i);
            assertEquals(importedSets.get(i).getWeight(), set.weightKg(), 1e-9);
            assertEquals(importedSets.get(i).getReps(), set.reps().intValue());
            assertNull(set.rpe());
            assertNull(set.rir());
        }
    }
}
