package intelligence;

import org.junit.jupiter.api.Test;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricTest {

    @Test
    void metricJsonRoundTripKeepsNullValueFlagsAndWindow() {
        MetricWindow window = MetricWindow.rolling7d(LocalDate.of(2026, 11, 29));
        Metric metric = new Metric("alg01.test", null, "kg", window, 0,
                DataCompleteness.INSUFFICIENT, Set.of("B_FLAG", "A_FLAG"),
                AlgorithmVersion.ALG_01, List.of("session:x"));
        Metric parsed = Metric.fromJson(metric.toJson());
        assertEquals("alg01.test", parsed.metricId());
        assertNull(parsed.value());
        assertEquals(DataCompleteness.INSUFFICIENT, parsed.dataCompleteness());
        assertEquals(Set.of("A_FLAG", "B_FLAG"), parsed.qualityFlags());
        assertEquals(List.of("session:x"), parsed.sourceIds());
        assertEquals("ROLLING_7D", parsed.window().kind());
        assertEquals(LocalDate.of(2026, 11, 23), parsed.window().start());
        assertEquals(LocalDate.of(2026, 11, 29), parsed.window().end());
        assertEquals(AlgorithmVersion.ALG_01, parsed.algorithmVersion());
    }

    @Test
    void metricJsonFormatsWholeNumbersWithoutTrailingZero() {
        Metric metric = Metric.of("alg01.test", 1080.0, "kg", MetricWindow.allHistory(), 2,
                DataCompleteness.FULL, Set.of());
        String json = metric.toJson();
        assertTrue(json.contains("1080"));
        assertFalse(json.contains("1080.0"));
        assertEquals(1080.0, Metric.fromJson(json).value(), 1e-9);
    }

    @Test
    void metricJsonHandlesNullWindow() {
        Metric metric = new Metric("alg01.test", 1.5, "ratio", null, 3,
                DataCompleteness.PARTIAL, Set.of(), AlgorithmVersion.CURRENT, List.of());
        Metric parsed = Metric.fromJson(metric.toJson());
        assertNull(parsed.window());
    }

    @Test
    void metricJsonEscapesControlCharactersAndQuotes() {
        Metric metric = Metric.of("alg01.test", 1.0, "kg", MetricWindow.allHistory(), 1,
                DataCompleteness.FULL, Set.of("Q"));
        String json = metric.toJson();
        Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
        assertEquals("alg01.test", SimpleJson.string(map, "metricId"));
        assertEquals(1.0, SimpleJson.number(map, "value", -1), 1e-9);
    }

    @Test
    void metricRejectsBlankIdAndNormalizesInvalidValue() {
        assertThrows(IllegalArgumentException.class,
                () -> Metric.of("  ", 1.0, "kg", MetricWindow.allHistory(), 1, DataCompleteness.FULL, Set.of()));
        Metric metric = Metric.of("alg01.test", Double.NaN, "kg", MetricWindow.allHistory(), 1,
                DataCompleteness.INSUFFICIENT, Set.of());
        assertNull(metric.value());
    }

    @Test
    void naturalWeekWindowIsIsoMondayToSunday() {
        MetricWindow window = MetricWindow.naturalWeek(LocalDate.of(2026, 11, 25));
        assertEquals("NATURAL_WEEK", window.kind());
        assertEquals(LocalDate.of(2026, 11, 23), window.start());
        assertEquals(LocalDate.of(2026, 11, 29), window.end());
        assertTrue(window.contains(LocalDate.of(2026, 11, 25)));
        assertFalse(window.contains(LocalDate.of(2026, 11, 30)));
        assertTrue(window.label().contains("自然周"));
    }

    @Test
    void rollingWindowCoversSevenCalendarDays() {
        MetricWindow window = MetricWindow.rolling7d(LocalDate.of(2026, 11, 29));
        assertEquals(LocalDate.of(2026, 11, 23), window.start());
        assertEquals(LocalDate.of(2026, 11, 29), window.end());
        assertEquals(7, window.end().toEpochDay() - window.start().toEpochDay() + 1);
        assertTrue(window.label().contains("滚动7日"));
    }

    @Test
    void algorithmVersionExposesSpecifiedDefaults() {
        assertEquals(0.5, AlgorithmVersion.DEFAULT_ALPHA, 1e-9);
        assertEquals(2, AlgorithmVersion.E1RM_MIN_REPS);
        assertEquals(10, AlgorithmVersion.E1RM_MAX_REPS);
        assertEquals(7, AlgorithmVersion.ACWR_ACUTE_DAYS);
        assertEquals(28, AlgorithmVersion.ACWR_CHRONIC_DAYS);
        assertEquals(7, AlgorithmVersion.RECOMMENDATION_VALIDITY_DAYS);
        assertEquals(2.5, AlgorithmVersion.DEFAULT_LOAD_STEP_KG, 1e-9);
    }

    @Test
    void dataCompletenessWorstKeepsWeakestLevel() {
        assertEquals(DataCompleteness.INSUFFICIENT,
                DataCompleteness.worst(DataCompleteness.FULL, DataCompleteness.INSUFFICIENT));
        assertEquals(DataCompleteness.PARTIAL,
                DataCompleteness.worst(DataCompleteness.PARTIAL, DataCompleteness.FULL));
    }
}
