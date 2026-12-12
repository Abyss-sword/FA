package util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UnitsTest {

    @AfterEach
    void restoreDefaults() {
        Units.forceUnitsForTesting(null, null);
    }

    @Test
    void metricIsDefault() {
        assertEquals("kg", Units.weightUnit());
        assertEquals("cm", Units.lengthUnit());
        assertEquals(100.0, Units.weightToDisplay(100), 1e-9);
        assertEquals(180.0, Units.lengthToDisplay(180), 1e-9);
    }

    @Test
    void imperialConversionsRoundTrip() {
        Units.forceUnitsForTesting(true, true);

        assertEquals("lb", Units.weightUnit());
        assertEquals("in", Units.lengthUnit());
        assertEquals(220.462, Units.weightToDisplay(100), 0.01);
        assertEquals(100.0, Units.weightToStorage(Units.weightToDisplay(100)), 1e-6);
        assertEquals(100, Units.weightToStorageInt(220));
        assertEquals(70.866, Units.lengthToDisplay(180), 0.01);
        assertEquals(180.0, Units.lengthToStorage(Units.lengthToDisplay(180)), 1e-6);
    }

    @Test
    void decimalWeightsArePreserved() {
        assertEquals(2.5, Units.weightToStorage(2.5), 1e-9);
        assertEquals("2.5", Units.formatWeightCompact(2.5));
        assertEquals("80", Units.formatWeightCompact(80));
        Units.forceUnitsForTesting(true, true);
        assertEquals(2.5, Units.weightToDisplay(Units.weightToStorage(2.5)), 1e-9);
    }

    @Test
    void labelsAndFormatsUseSelectedUnits() {
        Units.forceUnitsForTesting(true, true);
        assertEquals("体重 (lb)", Units.localizeUnitSuffix("体重 (kg)"));
        assertEquals("身高 (in)", Units.localizeUnitSuffix("身高 (cm)"));
        assertEquals("220.5", Units.formatWeight(100));
        assertEquals("220", Units.formatWeightInt(100));
        assertEquals("2205", Units.formatVolume(1000));
    }
}
