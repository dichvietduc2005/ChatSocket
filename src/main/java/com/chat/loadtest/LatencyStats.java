package com.chat.loadtest;

import java.util.Arrays;

/**
 * Computes finite latency percentiles (p50, p95, p99) from nanosecond RTT samples.
 */
public final class LatencyStats {

    private final int count;
    private final double minMs;
    private final double meanMs;
    private final double p50Ms;
    private final double p95Ms;
    private final double p99Ms;
    private final double maxMs;

    private LatencyStats(int count, double minMs, double meanMs, double p50Ms, double p95Ms, double p99Ms, double maxMs) {
        this.count = count;
        this.minMs = sanitize(minMs);
        this.meanMs = sanitize(meanMs);
        this.p50Ms = sanitize(p50Ms);
        this.p95Ms = sanitize(p95Ms);
        this.p99Ms = sanitize(p99Ms);
        this.maxMs = sanitize(maxMs);
    }

    public static LatencyStats fromNanos(long[] rttNanos) {
        if (rttNanos == null || rttNanos.length == 0) {
            return new LatencyStats(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        }
        double[] sortedMs = new double[rttNanos.length];
        double sum = 0.0;
        for (int i = 0; i < rttNanos.length; i++) {
            double ms = Math.max(0.0, rttNanos[i] / 1_000_000.0);
            sortedMs[i] = ms;
            sum += ms;
        }
        Arrays.sort(sortedMs);

        return new LatencyStats(
                sortedMs.length,
                round3(sortedMs[0]),
                round3(sum / sortedMs.length),
                round3(percentile(sortedMs, 0.50)),
                round3(percentile(sortedMs, 0.95)),
                round3(percentile(sortedMs, 0.99)),
                round3(sortedMs[sortedMs.length - 1])
        );
    }

    private static double percentile(double[] sorted, double q) {
        if (sorted.length == 0) {
            return 0.0;
        }
        int idx = (int) (q * (sorted.length - 1));
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx];
    }

    private static double round3(double v) {
        double safe = sanitize(v);
        return Math.round(safe * 1000.0) / 1000.0;
    }

    private static double sanitize(double v) {
        return (Double.isFinite(v) && v >= 0.0) ? v : 0.0;
    }

    public int getCount() {
        return count;
    }

    public double getMinMs() {
        return minMs;
    }

    public double getMeanMs() {
        return meanMs;
    }

    public double getP50Ms() {
        return p50Ms;
    }

    public double getP95Ms() {
        return p95Ms;
    }

    public double getP99Ms() {
        return p99Ms;
    }

    public double getMaxMs() {
        return maxMs;
    }
}
