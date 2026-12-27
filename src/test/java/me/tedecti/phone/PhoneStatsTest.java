package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhoneStatsTest {
    @Test
    void beginsAnewAfterEachReport() {
        PhoneStats stats = new PhoneStats();
        stats.add(PhoneStats.TICK, System.nanoTime() - 2_000_000);
        stats.add(PhoneStats.TICK, System.nanoTime() - 6_000_000);
        var report = stats.report();
        assertEquals(2, report.size());
        assertTrue(report.get(1).startsWith("тик: "), report.get(1));
        assertEquals(1, stats.report().size());
    }
}
