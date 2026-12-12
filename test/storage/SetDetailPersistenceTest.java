package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** 训练记录的休息、热身、RPE、RIR 和失败标记可回读。 */
class SetDetailPersistenceTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("休息秒数写在 rest_seconds，不再占用 velocity")
    void storesRestSeparately() {
        TrainingPlan plan = new TrainingPlan("休息计划");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSet warmup = new TrainingSet(20, 10);
        warmup.setWarmup(true);
        TrainingSet work = new TrainingSet(80, 5);
        work.setRpe(9.0);
        work.setRir(1.0);
        work.setRestSeconds(120);
        work.setFailed(true);
        TrainingRecord record = new TrainingRecord(bench, List.of(warmup, work), 8, 0);
        record.setRestSeconds(120);
        TrainingSession session = new TrainingSession(LocalDate.of(2026, 11, 10));
        session.addRecord(record);
        plan.addSession(session);
        new TrainingSessionStorage().saveSession(plan, session);

        TrainingPlan fresh = new TrainingPlan(plan.getName());
        fresh.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        TrainingSession loaded = new TrainingSessionStorage().loadSession(fresh, session.getDate());

        assertNotNull(loaded);
        TrainingRecord loadedRecord = loaded.getRecords().get(0);
        assertEquals(120, loadedRecord.getRestSeconds());
        assertEquals(0, loadedRecord.getVelocity(), 1e-9);
        assertTrue(loadedRecord.getSets().get(0).isWarmup());
        TrainingSet loadedWork = loadedRecord.getSets().get(1);
        assertEquals(9.0, loadedWork.getRpe(), 1e-9);
        assertEquals(1.0, loadedWork.getRir(), 1e-9);
        assertEquals(120, loadedWork.getRestSeconds());
        assertTrue(loadedWork.isFailed());
        assertFalse(loadedWork.isWarmup());
    }
}
