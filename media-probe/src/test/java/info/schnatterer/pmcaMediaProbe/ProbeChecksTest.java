package info.schnatterer.pmcaMediaProbe;

import org.junit.Test;

import static org.junit.Assert.*;

public class ProbeChecksTest {
    @Test
    public void comparesNumericDatesWithoutGuessingUnits() {
        assertTrue(ProbeChecks.compareDates("9", "10") < 0);
        assertEquals(0, ProbeChecks.compareDates("0010", "10"));
        assertTrue(ProbeChecks.compareDates("20261124093000", "20261124103000") < 0);
    }

    @Test
    public void comparesFixedFormatDateStrings() {
        assertTrue(ProbeChecks.compareDates("2026:11:23 20:00:00", "2026:11:24 09:00:00") < 0);
    }

    @Test
    public void rangeIncludesBothBoundsAndRejectsOutsideValues() {
        assertTrue(ProbeChecks.inRange("10", "10", "20"));
        assertTrue(ProbeChecks.inRange("20", "10", "20"));
        assertFalse(ProbeChecks.inRange("9", "10", "20"));
        assertFalse(ProbeChecks.inRange("21", "10", "20"));
    }

    @Test
    public void preservesSeparateMediaCategories() {
        assertEquals("pair", ProbeChecks.category("1", "1"));
        assertEquals("raw", ProbeChecks.category("0", "1"));
        assertEquals("jpeg", ProbeChecks.category("1", "0"));
        assertEquals("unknown", ProbeChecks.category("", ""));
    }
}
