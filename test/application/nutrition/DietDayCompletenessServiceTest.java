package application.nutrition;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M5.5：整日饮食完整度必须用户确认并持久化。 */
class DietDayCompletenessServiceTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("食物记录变化后旧确认失效")
    void dataHashChangeInvalidatesConfirmation() {
        LocalDate day = LocalDate.of(2026, 11, 30);
        var before = java.util.List.of(model.DietEntry.newEntry(day, "Breakfast", "Oats", 300, 10, 50, 5));
        String hashBefore = DietDayCompletenessService.dayContentHash(before);
        DietDayCompletenessService service = new DietDayCompletenessService(tempDir);
        service.confirmComplete(day, hashBefore);
        assertTrue(service.isConfirmedComplete(day, hashBefore));
        var after = java.util.List.of(model.DietEntry.newEntry(day, "Breakfast", "Oats", 320, 10, 50, 5));
        assertFalse(service.isConfirmedComplete(day, DietDayCompletenessService.dayContentHash(after)));
    }

    @Test
    @DisplayName("确认/撤销持久化；未确认日期不进入完整日集合")
    void confirmPersistAndClear() throws Exception {
        LocalDate day = LocalDate.of(2026, 11, 30);
        String hash = "hash-v1";
        DietDayCompletenessService service = new DietDayCompletenessService(tempDir);
        assertFalse(service.isConfirmedComplete(day, hash));
        assertFalse(service.confirmedDays(day.minusDays(1), day,
                java.util.Map.of(day, hash)).contains(day));
        service.confirmComplete(day, hash);
        assertTrue(service.isConfirmedComplete(day, hash));
        assertFalse(service.isConfirmedComplete(day, "hash-v2"));
        assertTrue(Files.isRegularFile(tempDir.resolve("nutrition").resolve("day_completeness.json")));

        DietDayCompletenessService reloaded = new DietDayCompletenessService(tempDir);
        assertTrue(reloaded.isConfirmedComplete(day, hash));
        reloaded.clear(day);
        assertFalse(reloaded.isConfirmedComplete(day, hash));
    }
}
