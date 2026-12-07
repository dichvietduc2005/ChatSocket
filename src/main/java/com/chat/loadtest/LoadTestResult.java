package com.chat.loadtest;

import com.chat.server.logging.ServerMetricsSampler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured, IP-masked result of a single load-test execution.
 */
public final class LoadTestResult {

    private final String executorLabel;
    private final String maskedTargetHost;
    private final int port;
    private final int targetClients;
    private final int messagesPerClient;
    private final long expectedTotalMessages;
    private final long holdMs;
    private final int readTimeoutMs;
    private final String timestampIso;

    private final int connectedClients;
    private final int completedClients;
    private final int failedClients;
    private final double clientErrorRatePct;
    private final long totalMessagesSent;
    private final long totalMessagesAcked;
    private final long failedMessages;
    private final double overallOperationErrorRatePct;
    private final long durationMs;
    private final double throughputMsgPerSec;
    private final double p50Ms;
    private final double p95Ms;
    private final double p99Ms;
    private final double meanMs;
    private final double minMs;
    private final double maxMs;
    private final Map<String, Long> errorBreakdown;

    private double serverCpuAvgPct;
    private double serverCpuPeakPct;
    private double serverHeapAvgMb;
    private double serverHeapPeakMb;
    private int serverPlatformThreadsPeak;
    private int serverPeakActiveConnections;

    public LoadTestResult(
            String executorLabel,
            String maskedTargetHost,
            int port,
            int targetClients,
            int messagesPerClient,
            long expectedTotalMessages,
            long holdMs,
            int readTimeoutMs,
            String timestampIso,
            int connectedClients,
            int completedClients,
            int failedClients,
            double clientErrorRatePct,
            long totalMessagesSent,
            long totalMessagesAcked,
            long failedMessages,
            double overallOperationErrorRatePct,
            long durationMs,
            double throughputMsgPerSec,
            LatencyStats latencyStats,
            Map<String, Long> errorBreakdown
    ) {
        this.executorLabel = executorLabel;
        this.maskedTargetHost = maskedTargetHost;
        this.port = port;
        this.targetClients = targetClients;
        this.messagesPerClient = messagesPerClient;
        this.expectedTotalMessages = expectedTotalMessages;
        this.holdMs = holdMs;
        this.readTimeoutMs = readTimeoutMs;
        this.timestampIso = timestampIso;
        this.connectedClients = connectedClients;
        this.completedClients = completedClients;
        this.failedClients = failedClients;
        this.clientErrorRatePct = round2(clientErrorRatePct);
        this.totalMessagesSent = totalMessagesSent;
        this.totalMessagesAcked = totalMessagesAcked;
        this.failedMessages = failedMessages;
        this.overallOperationErrorRatePct = round2(overallOperationErrorRatePct);
        this.durationMs = Math.max(0L, durationMs);
        this.throughputMsgPerSec = round2(throughputMsgPerSec);
        this.p50Ms = latencyStats.getP50Ms();
        this.p95Ms = latencyStats.getP95Ms();
        this.p99Ms = latencyStats.getP99Ms();
        this.meanMs = latencyStats.getMeanMs();
        this.minMs = latencyStats.getMinMs();
        this.maxMs = latencyStats.getMaxMs();
        this.errorBreakdown = errorBreakdown == null ? new LinkedHashMap<>() : new LinkedHashMap<>(errorBreakdown);
    }

    public void attachServerMetrics(ServerMetricsSampler.Summary summary) {
        if (summary == null) {
            return;
        }
        this.serverCpuAvgPct = round2(summary.getCpuAvgPct());
        this.serverCpuPeakPct = round2(summary.getCpuPeakPct());
        this.serverHeapAvgMb = round2(summary.getHeapAvgMb());
        this.serverHeapPeakMb = round2(summary.getHeapPeakMb());
        this.serverPlatformThreadsPeak = Math.max(0, summary.getPlatformThreadsPeak());
        this.serverPeakActiveConnections = Math.max(0, summary.getPeakActiveConnections());
    }

    private static double round2(double v) {
        if (!Double.isFinite(v) || v < 0.0) {
            return 0.0;
        }
        return Math.round(v * 100.0) / 100.0;
    }

    public String getExecutorLabel() { return executorLabel; }
    public String getMaskedTargetHost() { return maskedTargetHost; }
    public int getPort() { return port; }
    public int getTargetClients() { return targetClients; }
    public int getMessagesPerClient() { return messagesPerClient; }
    public long getExpectedTotalMessages() { return expectedTotalMessages; }
    public long getHoldMs() { return holdMs; }
    public int getReadTimeoutMs() { return readTimeoutMs; }
    public String getTimestampIso() { return timestampIso; }
    public int getConnectedClients() { return connectedClients; }
    public int getCompletedClients() { return completedClients; }
    public int getFailedClients() { return failedClients; }
    public double getClientErrorRatePct() { return clientErrorRatePct; }
    public long getTotalMessagesSent() { return totalMessagesSent; }
    public long getTotalMessagesAcked() { return totalMessagesAcked; }
    public long getFailedMessages() { return failedMessages; }
    public double getOverallOperationErrorRatePct() { return overallOperationErrorRatePct; }
    public long getDurationMs() { return durationMs; }
    public double getThroughputMsgPerSec() { return throughputMsgPerSec; }
    public double getP50Ms() { return p50Ms; }
    public double getP95Ms() { return p95Ms; }
    public double getP99Ms() { return p99Ms; }
    public double getMeanMs() { return meanMs; }
    public double getMinMs() { return minMs; }
    public double getMaxMs() { return maxMs; }
    public Map<String, Long> getErrorBreakdown() { return errorBreakdown; }
    public double getServerCpuAvgPct() { return serverCpuAvgPct; }
    public double getServerCpuPeakPct() { return serverCpuPeakPct; }
    public double getServerHeapAvgMb() { return serverHeapAvgMb; }
    public double getServerHeapPeakMb() { return serverHeapPeakMb; }
    public int getServerPlatformThreadsPeak() { return serverPlatformThreadsPeak; }
    public int getServerPeakActiveConnections() { return serverPeakActiveConnections; }
}
