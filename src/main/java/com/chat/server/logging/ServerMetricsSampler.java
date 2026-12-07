package com.chat.server.logging;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Periodically samples JVM process CPU, heap memory, platform thread counts, and active socket count.
 */
public final class ServerMetricsSampler implements AutoCloseable {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final StructuredJsonLogger jsonLogger;
    private final Path metricsOutPath;
    private final String executorLabel;
    private final com.sun.management.OperatingSystemMXBean osBean;
    private final MemoryMXBean memoryBean;
    private final ThreadMXBean threadBean;
    private final ScheduledExecutorService scheduler;

    private final AtomicInteger activeConnections = new AtomicInteger(0);
    private final AtomicInteger peakActiveConnections = new AtomicInteger(0);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final ReentrantLock statsLock = new ReentrantLock();

    private int sampleCount = 0;
    private double cpuSumPct = 0.0;
    private int validCpuSamples = 0;
    private double cpuPeakPct = 0.0;
    private double heapSumMb = 0.0;
    private double heapPeakMb = 0.0;
    private int platformThreadsPeak = 0;

    public ServerMetricsSampler(StructuredJsonLogger jsonLogger, Path metricsOutPath, String executorLabel, long intervalMs) {
        this.jsonLogger = jsonLogger;
        this.metricsOutPath = metricsOutPath;
        this.executorLabel = executorLabel == null ? "UNKNOWN" : executorLabel;
        this.osBean = ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
        this.memoryBean = ManagementFactory.getMemoryMXBean();
        this.threadBean = ManagementFactory.getThreadMXBean();

        long period = Math.max(50L, intervalMs);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "server-metrics-sampler");
            t.setDaemon(true);
            return t;
        });
        // Prime initial CPU reading and schedule periodic samples
        sampleOnce(false);
        this.scheduler.scheduleAtFixedRate(() -> sampleOnce(true), period, period, TimeUnit.MILLISECONDS);
    }

    public void onConnectionOpened() {
        int current = activeConnections.incrementAndGet();
        peakActiveConnections.accumulateAndGet(current, Math::max);
    }

    public void onConnectionClosed() {
        activeConnections.updateAndGet(v -> Math.max(0, v - 1));
    }

    private void sampleOnce(boolean recordIntoAverages) {
        double rawCpu = osBean != null ? osBean.getProcessCpuLoad() : -1.0;
        double cpuPct = (Double.isFinite(rawCpu) && rawCpu >= 0.0) ? Math.min(100.0, rawCpu * 100.0) : -1.0;
        long usedBytes = memoryBean.getHeapMemoryUsage().getUsed();
        double heapMb = Math.max(0.0, usedBytes / (1024.0 * 1024.0));
        int platformThreads = Math.max(0, threadBean.getThreadCount());
        int active = activeConnections.get();

        if (!recordIntoAverages) {
            statsLock.lock();
            try {
                platformThreadsPeak = Math.max(platformThreadsPeak, platformThreads);
                heapPeakMb = Math.max(heapPeakMb, heapMb);
            } finally {
                statsLock.unlock();
            }
            return;
        }

        statsLock.lock();
        try {
            sampleCount++;
            if (cpuPct >= 0.0) {
                cpuSumPct += cpuPct;
                validCpuSamples++;
                if (cpuPct > cpuPeakPct) {
                    cpuPeakPct = cpuPct;
                }
            }
            heapSumMb += heapMb;
            if (heapMb > heapPeakMb) {
                heapPeakMb = heapMb;
            }
            if (platformThreads > platformThreadsPeak) {
                platformThreadsPeak = platformThreads;
            }
        } finally {
            statsLock.unlock();
        }

        if (jsonLogger != null) {
            jsonLogger.logMetricsSnapshot(cpuPct >= 0.0 ? cpuPct : 0.0, heapMb, platformThreads, active);
        }
    }

    public Summary getSummary() {
        statsLock.lock();
        try {
            double avgCpu = validCpuSamples > 0 ? round2(cpuSumPct / validCpuSamples) : 0.0;
            double avgHeap = sampleCount > 0 ? round2(heapSumMb / sampleCount) : round2(heapPeakMb);
            int peakThreads = Math.max(platformThreadsPeak, threadBean.getPeakThreadCount());
            return new Summary(
                    executorLabel,
                    sampleCount,
                    avgCpu,
                    round2(cpuPeakPct),
                    avgHeap,
                    round2(heapPeakMb),
                    peakThreads,
                    peakActiveConnections.get(),
                    jsonLogger != null ? jsonLogger.getDroppedEvents() : 0L
            );
        } finally {
            statsLock.unlock();
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            scheduler.shutdownNow();
            sampleOnce(true);
            if (metricsOutPath != null) {
                try {
                    Path parent = metricsOutPath.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    Files.writeString(metricsOutPath, GSON.toJson(getSummary()), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    System.err.println("[ServerMetricsSampler] Failed writing metrics summary: "
                            + IpMasker.maskSensitiveText(e.getMessage()));
                }
            }
        }
    }

    private static double round2(double value) {
        if (!Double.isFinite(value) || value < 0.0) {
            return 0.0;
        }
        return Math.round(value * 100.0) / 100.0;
    }

    public static final class Summary {
        private final String executorLabel;
        private final int sampleCount;
        private final double cpuAvgPct;
        private final double cpuPeakPct;
        private final double heapAvgMb;
        private final double heapPeakMb;
        private final int platformThreadsPeak;
        private final int peakActiveConnections;
        private final long droppedLogEvents;

        public Summary(
                String executorLabel,
                int sampleCount,
                double cpuAvgPct,
                double cpuPeakPct,
                double heapAvgMb,
                double heapPeakMb,
                int platformThreadsPeak,
                int peakActiveConnections,
                long droppedLogEvents
        ) {
            this.executorLabel = executorLabel;
            this.sampleCount = sampleCount;
            this.cpuAvgPct = cpuAvgPct;
            this.cpuPeakPct = cpuPeakPct;
            this.heapAvgMb = heapAvgMb;
            this.heapPeakMb = heapPeakMb;
            this.platformThreadsPeak = platformThreadsPeak;
            this.peakActiveConnections = peakActiveConnections;
            this.droppedLogEvents = droppedLogEvents;
        }

        public String getExecutorLabel() {
            return executorLabel;
        }

        public int getSampleCount() {
            return sampleCount;
        }

        public double getCpuAvgPct() {
            return cpuAvgPct;
        }

        public double getCpuPeakPct() {
            return cpuPeakPct;
        }

        public double getHeapAvgMb() {
            return heapAvgMb;
        }

        public double getHeapPeakMb() {
            return heapPeakMb;
        }

        public int getPlatformThreadsPeak() {
            return platformThreadsPeak;
        }

        public int getPeakActiveConnections() {
            return peakActiveConnections;
        }

        public long getDroppedLogEvents() {
            return droppedLogEvents;
        }
    }
}
