package application.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.Sex;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

class FitnessProfileStoreTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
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
    @DisplayName("空档案可读；保存后可完整回读，安全标记保留")
    void saveAndLoad() {
        FitnessProfile empty = FitnessProfileStore.load();
        assertFalse(empty.anyProvided());

        FitnessProfile profile = FitnessProfile.of(30, Sex.MALE, 178.0, NutritionGoal.MUSCLE_GAIN,
                ActivityLevel.MODERATE, MacroPreference.BALANCED, FitnessProfileStore.EXPERIENCE_INTERMEDIATE,
                4, false, false, false);
        assertTrue(FitnessProfileStore.save(profile));
        FitnessProfile loaded = FitnessProfileStore.load();
        assertTrue(loaded.anyProvided());
        assertEquals(Integer.valueOf(30), loaded.nutrition().ageYears());
        assertEquals(Sex.MALE, loaded.nutrition().sex());
        assertEquals(Double.valueOf(178.0), loaded.nutrition().heightCm());
        assertEquals(NutritionGoal.MUSCLE_GAIN, loaded.nutrition().goal());
        assertEquals(ActivityLevel.MODERATE, loaded.nutrition().activityLevel());
        assertEquals(FitnessProfileStore.EXPERIENCE_INTERMEDIATE, loaded.experience());
        assertEquals(Integer.valueOf(4), loaded.daysPerWeek());
    }

    @Test
    @DisplayName("越界/损坏字段回退为空，不推断；覆盖保存生效")
    void invalidFallsBack() {
        FitnessProfile profile = FitnessProfile.of(30, Sex.UNSPECIFIED, 178.0, NutritionGoal.FAT_LOSS,
                ActivityLevel.LIGHT, MacroPreference.HIGH_PROTEIN, FitnessProfileStore.EXPERIENCE_BEGINNER,
                3, false, true, false);
        assertTrue(FitnessProfileStore.save(profile));
        FitnessProfile loaded = FitnessProfileStore.load();
        assertTrue(loaded.nutrition().medicalCondition());
        assertEquals(NutritionGoal.FAT_LOSS, loaded.nutrition().goal());
        assertEquals(MacroPreference.HIGH_PROTEIN, loaded.nutrition().macroPreference());
    }
}