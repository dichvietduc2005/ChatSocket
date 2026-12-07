package com.chat.loadtest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LatencyStatsTest {

    @Test
    void emptyInputProducesZeroFiniteMetrics() {
        LatencyStats stats = LatencyStats.fromNanos(new long[0]);
        assertEquals(0, stats.getCount());
        assertEquals(0.0, stats.getMinMs());
        assertEquals(0.0, stats.getMeanMs());
        assertEquals(0.0, stats.getP50Ms());
        assertEquals(0.0, stats.getP95Ms());
        assertEquals(0.0, stats.getP99Ms());
        assertEquals(0.0, stats.getMaxMs());
        assertTrue(Double.isFinite(stats.getP95Ms()));
    }

    @Test
    void singleSampleProducesConsistentMetrics() {
        LatencyStats stats = LatencyStats.fromNanos(new long[]{5_000_000L});
        assertEquals(1, stats.getCount());
        assertEquals(5.0, stats.getMinMs(), 0.001);
        assertEquals(5.0, stats.getMeanMs(), 0.001);
        assertEquals(5.0, stats.getP50Ms(), 0.001);
        assertEquals(5.0, stats.getP95Ms(), 0.001);
        assertEquals(5.0, stats.getP99Ms(), 0.001);
        assertEquals(5.0, stats.getMaxMs(), 0.001);
    }

    @Test
    void hundredSamplesComputeOrderedPercentiles() {
        long[] nanos = new long[100];
        for (int i = 0; i < 100; i++) {
            nanos[i] = (i + 1) * 1_000_000L; // 1.0 ms .. 100.0 ms
        }
        LatencyStats stats = LatencyStats.fromNanos(nanos);
        assertEquals(100, stats.getCount());
        assertEquals(1.0, stats.getMinMs(), 0.001);
        assertEquals(50.5, stats.getMeanMs(), 0.001);
        assertEquals(50.0, stats.getP50Ms(), 1.0);
        assertEquals(95.0, stats.getP95Ms(), 1.0);
        assertEquals(99.0, stats.getP99Ms(), 1.0);
        assertEquals(100.0, stats.getMaxMs(), 0.001);
        assertTrue(stats.getP50Ms() <= stats.getP95Ms());
        assertTrue(stats.getP95Ms() <= stats.getP99Ms());
        assertTrue(stats.getP99Ms() <= stats.getMaxMs());
    }
}
