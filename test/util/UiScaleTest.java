package util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UiScaleTest {

    @Test
    void fontSizeScalesFromBase() {
        assertEquals(13.0, UiScale.fontSizePx(100), 1e-9);
        assertEquals(14.3, UiScale.fontSizePx(110), 0.01);
        assertEquals(16.25, UiScale.fontSizePx(125), 0.01);
    }

    @Test
    void clampsOutOfRangeValues() {
        assertEquals(13.0, UiScale.fontSizePx(50), 1e-9);
        assertEquals(19.5, UiScale.fontSizePx(300), 1e-9);
    }
}
