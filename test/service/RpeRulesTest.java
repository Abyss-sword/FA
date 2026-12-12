package service;

import org.junit.jupiter.api.Test;

import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M1-07 回归：未填写 RPE 不得回落为 8，未知必须是「未记录」。 */
class RpeRulesTest {

    @Test
    void blankInputIsUnrecordedNotEight() {
        assertEquals(OptionalDouble.empty(), RpeRules.parse(null));
        assertEquals(OptionalDouble.empty(), RpeRules.parse(""));
        assertEquals(OptionalDouble.empty(), RpeRules.parse("   "));
        assertEquals(RpeRules.UNRECORDED_SESSION, RpeRules.parseSessionOrUnrecorded(""));
        assertEquals(0.0, RpeRules.parseSessionOrUnrecorded("   "), 0.0001);
        assertFalse(RpeRules.isRecorded(RpeRules.parseSessionOrUnrecorded("")));
    }

    @Test
    void validRpeParsesAndFormats() {
        assertEquals(OptionalDouble.of(8.0), RpeRules.parse("8"));
        assertEquals(OptionalDouble.of(8.5), RpeRules.parse(" 8.5 "));
        assertEquals(OptionalDouble.of(1.0), RpeRules.parse("1"));
        assertEquals(OptionalDouble.of(10.0), RpeRules.parse("10"));
        assertEquals(8.5, RpeRules.parseSessionOrUnrecorded("8.5"), 0.0001);
        assertEquals("8.5", RpeRules.formatOptional(8.5));
        assertEquals("", RpeRules.formatOptional(RpeRules.UNRECORDED_SESSION));
    }

    @Test
    void invalidRangesAndTextsAreUnrecorded() {
        assertEquals(OptionalDouble.empty(), RpeRules.parse("0"));
        assertEquals(OptionalDouble.empty(), RpeRules.parse("-1"));
        assertEquals(OptionalDouble.empty(), RpeRules.parse("10.5"));
        assertEquals(OptionalDouble.empty(), RpeRules.parse("abc"));
        assertEquals(OptionalDouble.empty(), RpeRules.parse("NaN"));
        assertEquals(OptionalDouble.empty(), RpeRules.parse("Infinity"));
        assertNull(RpeRules.parseSetOrNull(""));
        assertNull(RpeRules.parseSetOrNull("0"));
        assertEquals(Double.valueOf(9.5), RpeRules.parseSetOrNull("9.5"));
    }

    @Test
    void recordedBoundariesAreInclusive() {
        assertTrue(RpeRules.isRecorded(1.0));
        assertTrue(RpeRules.isRecorded(10.0));
        assertFalse(RpeRules.isRecorded(0.0));
        assertFalse(RpeRules.isRecorded(10.1));
    }
}