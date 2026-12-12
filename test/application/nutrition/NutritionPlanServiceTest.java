package application.nutrition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.NutritionAssessment;
import intelligence.nutrition.Sex;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import model.BodyMeasurement;
import model.DietEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.BodyDataStorage;
import storage.Database;
import storage.DietStorage;
import util.StoragePaths;

/** M4.5 第四批：动态营养目标持续评估、提案/确认/拒绝/历史/回滚（本地 JSON，不自动应用）。 */
class NutritionPlanServiceTest {

    @TempDir
    Path tempDir;

    private NutritionPlanService service;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        FitnessProfileStore.save(FitnessProfile.of(30, Sex.MALE, 178.0, NutritionGoal.FAT_LOSS,
                ActivityLevel.MODERATE, MacroPreference.BALANCED, FitnessProfileStore.EXPERIENCE_INTERMEDIATE,
                4, false, false, false));
        LocalDate today = LocalDate.now();
        for (int i = 0; i < 7; i++) {
            BodyMeasurement body = new BodyMeasurement(today.minusDays(i));
            body.setWeight(80.0 - i * 0.1);
            new BodyDataStorage().saveBodyData(body);
            new DietStorage().addEntry(new DietEntry(0, today.minusDays(i), "dinner", "合成餐",
                    2000, 150, 200, 60, DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE,
                    DietEntry.PROVENANCE_MANUAL));
        }
        service = new NutritionPlanService();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("评估→提案→确认→历史；提案不自动生效")
    void proposeConfirmHistory() {
        NutritionAssessment assessment = service.evaluate(LocalDate.now());
        assertNotNull(assessment);
        assertTrue(service.active().isEmpty());
        assertNotNull(assessment.targets());
        NutritionPlanService.Entry proposal = service.proposeAdjustment(assessment, "初次目标")
                .orElseThrow();
        assertEquals(NutritionPlanService.STATUS_PROPOSED, proposal.status());
        assertTrue(service.active().isEmpty(), "提案不得自动生效");

        NutritionPlanService.Entry active = service.confirm(proposal.id());
        assertEquals(NutritionPlanService.STATUS_ACTIVE, active.status());
        assertTrue(service.active().isPresent());
        assertEquals(1, service.history().size());

        NutritionPlanService.Entry second = service.proposeTargets(
                targetsWith(assessment.targets(), assessment.targets().caloriesKcal() - 100),
                "下调 100").orElseThrow();
        service.reject(second.id());
        assertEquals(2, service.history().size());
        assertTrue(service.active().isPresent());
    }

    private static intelligence.nutrition.NutritionTargets targetsWith(
            intelligence.nutrition.NutritionTargets base, double calories) {
        return new intelligence.nutrition.NutritionTargets(calories, base.proteinG(), base.fatG(),
                base.carbsG(), base.initialEstimate(), base.uncertaintyLowKcal(),
                base.uncertaintyHighKcal(), base.uncertaintyNote(), base.macroEnergyCheck(),
                base.dataCompleteness(), base.algorithmVersion(), base.sourceIds(), base.warnings(),
                base.basedOn());
    }

    @Test
    @DisplayName("回滚只创建新提案，确认后恢复历史目标")
    void rollbackCreatesProposal() {
        NutritionAssessment assessment = service.evaluate(LocalDate.now());
        NutritionPlanService.Entry first = service.proposeAdjustment(assessment, "初始")
                .orElseThrow();
        service.confirm(first.id());
        NutritionPlanService.Entry historical = service.active().orElseThrow();

        NutritionPlanService.Entry second = service.proposeTargets(
                targetsWith(assessment.targets(), assessment.targets().caloriesKcal() + 100),
                "上调 100").orElseThrow();
        service.confirm(second.id());
        assertFalse(service.active().orElseThrow().id().equals(historical.id()));

        NutritionPlanService.Entry rollback = service.proposeRollback(historical.id());
        assertEquals(NutritionPlanService.STATUS_PROPOSED, rollback.status());
        service.confirm(rollback.id());
        assertEquals(historical.targets().caloriesKcal(),
                service.active().orElseThrow().targets().caloriesKcal(), 1e-9);
        assertTrue(service.history().size() >= 3);
    }
}