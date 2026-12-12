package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import model.DietEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 份量换算纯逻辑测试（M1-10 / NU-01）。
 *
 * <p>锁定：150g 对 100g 基准按比例换算、宏量缺失不当真实 0、份量非法被拒绝、
 * TOTAL 旧模式与 PER_100G 口径的完整度判定。</p>
 */
class NutritionPortionTest {

    @Test
    @DisplayName("150g 对 100g 基准按比例换算（含小数）")
    void scalesPer100For150Grams() {
        NutritionPortion portion = NutritionPortion.fromPer100(165, 31.0, 0.0, 3.6, 150);

        assertEquals(247.5, portion.calories(), 1e-9);
        assertEquals(46.5, portion.protein(), 1e-9);
        assertEquals(0.0, portion.carbs(), 1e-9);
        assertEquals(5.4, portion.fat(), 1e-9);
        assertEquals(DietEntry.COMPLETE, portion.completeness());
        assertFalse(portion.partial(), "四项齐全时不应标记缺失");
    }

    @Test
    @DisplayName("100g / 50g / 125g 边界的等比缩放")
    void scalesFractionalPortions() {
        NutritionPortion hundred = NutritionPortion.fromPer100(52, 10.5, 3.25, 0.9, 100);
        assertEquals(52.0, hundred.calories(), 1e-9);
        assertEquals(10.5, hundred.protein(), 1e-9);
        assertEquals(3.25, hundred.carbs(), 1e-9);
        assertEquals(0.9, hundred.fat(), 1e-9);

        NutritionPortion fifty = NutritionPortion.fromPer100(52, 10.5, 3.25, 0.9, 50);
        assertEquals(26.0, fifty.calories(), 1e-9);
        assertEquals(5.25, fifty.protein(), 1e-9);
        assertEquals(1.625, fifty.carbs(), 1e-9);
        assertEquals(0.45, fifty.fat(), 1e-9);

        NutritionPortion oneTwentyFive = NutritionPortion.fromPer100(52, 10.5, 3.25, 0.9, 125);
        assertEquals(65.0, oneTwentyFive.calories(), 1e-9);
        assertEquals(13.125, oneTwentyFive.protein(), 1e-9);
        assertEquals(4.0625, oneTwentyFive.carbs(), 1e-9);
        assertEquals(1.125, oneTwentyFive.fat(), 1e-9);
    }

    @Test
    @DisplayName("宏量缺失：对应值写 0 占位，但完整度是 PARTIAL 不能当真实 0")
    void missingMacrosBecomePartialNotRealZero() {
        NutritionPortion result = NutritionPortion.fromPer100(120, null, 30.0, null, 200);

        assertEquals(240.0, result.calories(), 1e-9);
        assertEquals(0.0, result.protein(), 1e-9, "缺失的蛋白质只是占位 0");
        assertEquals(60.0, result.carbs(), 1e-9);
        assertEquals(0.0, result.fat(), 1e-9, "缺失的脂肪只是占位 0");
        assertEquals(DietEntry.PARTIAL, result.completeness());
        assertTrue(result.partial());
    }

    @Test
    @DisplayName("份量为 0 或负数被拒绝")
    void rejectsNonPositiveGrams() {
        assertThrows(IllegalArgumentException.class,
                () -> NutritionPortion.fromPer100(100, 10.0, 20.0, 5.0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> NutritionPortion.fromPer100(100, 10.0, 20.0, 5.0, -150));
    }

    @Test
    @DisplayName("TOTAL 旧模式：整份合计；缺失宏量同样标 PARTIAL")
    void totalModeKeepsTotals() {
        NutritionPortion complete = NutritionPortion.total(520, 35.0, 60.0, 12.0);
        assertEquals(520.0, complete.calories(), 1e-9);
        assertEquals(35.0, complete.protein(), 1e-9);
        assertEquals(60.0, complete.carbs(), 1e-9);
        assertEquals(12.0, complete.fat(), 1e-9);
        assertEquals(DietEntry.COMPLETE, complete.completeness());

        NutritionPortion partial = NutritionPortion.total(300, 20.0, null, null);
        assertEquals(300.0, partial.calories(), 1e-9);
        assertEquals(20.0, partial.protein(), 1e-9);
        assertEquals(0.0, partial.carbs(), 1e-9);
        assertEquals(0.0, partial.fat(), 1e-9);
        assertEquals(DietEntry.PARTIAL, partial.completeness());
    }
}
