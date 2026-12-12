package intelligence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 器械最小增量与周期阶段来自真实字段/周次，不按经验猜。 */
class EquipmentAndCycleResolverTest {

    @Test
    @DisplayName("器械映射：杠铃 2.5、器械 5、未知 null")
    void equipmentIncrements() {
        assertEquals(2.5, ExerciseEquipmentResolver.minimumIncrement("杠铃"), 1e-9);
        assertEquals(2.5, ExerciseEquipmentResolver.minimumIncrement("Barbell"), 1e-9);
        assertEquals(5.0, ExerciseEquipmentResolver.minimumIncrement("器械"), 1e-9);
        assertEquals(4.0, ExerciseEquipmentResolver.minimumIncrement("Kettlebell"), 1e-9);
        assertNull(ExerciseEquipmentResolver.minimumIncrement("其他"));
        assertNull(ExerciseEquipmentResolver.minimumIncrement(null));
    }

    @Test
    @DisplayName("周期阶段：减载名称进入 DELOAD，并带当前周次")
    void cyclePhase() {
        LocalDate start = LocalDate.of(2026, 11, 1);
        var deload = CyclePhaseResolver.resolve("增肌周期 · 减载周", "deload",
                5, start, LocalDate.of(2026, 12, 2));
        assertEquals("DELOAD", deload.phase());
        assertEquals(5, deload.weekIndex());

        var normal = CyclePhaseResolver.resolve("增肌周期", "hypertrophy",
                5, start, LocalDate.of(2026, 12, 2));
        assertNull(normal.phase());
        assertEquals(5, normal.weekIndex());
    }
}
