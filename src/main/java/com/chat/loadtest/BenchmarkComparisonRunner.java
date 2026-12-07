package com.chat.loadtest;

import com.chat.server.config.ServerConfig;
import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs a controlled Before/After benchmark matrix:
 * FixedThreadPool(100) vs Java 21 Virtual Threads across 100 / 500 / 1,000 / 2,000 concurrent SSL clients.
 */
public final class BenchmarkComparisonRunner {

    private static final int[] CLIENT_TIERS = {100, 500, 1000, 2000};
    private static final int MESSAGES_PER_CLIENT = 10;
    private static final long INTERVAL_MS = 200L;
    private static final long HOLD_MS = 3500L;
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 3000;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static void main(String[] args) throws Exception {
        Path logsDir = Path.of("logs");
        Path benchmarksDir = Path.of("docs", "benchmarks");
        Files.createDirectories(logsDir);
        Files.createDirectories(benchmarksDir);

        List<LoadTestResult> allRuns = new ArrayList<>();
        ServerConfig.ExecutorMode[] modes = {
                ServerConfig.ExecutorMode.FIXED,
                ServerConfig.ExecutorMode.VIRTUAL
        };

        for (ServerConfig.ExecutorMode mode : modes) {
            for (int clients : CLIENT_TIERS) {
                System.out.printf("%n=== Running %s mode with %d concurrent SSL clients ===%n", mode.name(), clients);
                LoadTestResult result = runSingleScenario(mode, clients, logsDir);
                allRuns.add(result);
                LoadTestRunner.printConsoleSummary(result);
            }
        }

        Map<String, Object> summaryPayload = new LinkedHashMap<>();
        summaryPayload.put("generatedAt", Instant.now().toString());
        summaryPayload.put("environment", buildEnvironmentInfo());
        summaryPayload.put("scenario", Map.of(
                "protocol", "TCP + SSL/TLS (server.jks / client-truststore.jks)",
                "clientTiers", CLIENT_TIERS,
                "messagesPerClient", MESSAGES_PER_CLIENT,
                "messageIntervalMs", INTERVAL_MS,
                "sessionHoldMs", HOLD_MS,
                "connectTimeoutMs", CONNECT_TIMEOUT_MS,
                "readTimeoutMs", READ_TIMEOUT_MS,
                "fixedThreadPoolSize", 100
        ));
        summaryPayload.put("runs", allRuns);

        Path summaryPath = benchmarksDir.resolve("benchmark-summary.json");
        LoadTestRunner.writeResultJson(summaryPath, summaryPayload);

        Path sampleLogPath = benchmarksDir.resolve("sample-server-events-masked.jsonl");
        exportMaskedSampleEvents(
                logsDir.resolve("server-fixed-1000.jsonl"),
                logsDir.resolve("server-virtual-2000.jsonl"),
                sampleLogPath
        );

        printMarkdownComparison(allRuns);
        System.out.println("\nSaved benchmark summary to: " + summaryPath.toAbsolutePath());
        System.out.println("Saved masked JSONL sample to: " + sampleLogPath.toAbsolutePath());
    }

    private static LoadTestResult runSingleScenario(
            ServerConfig.ExecutorMode mode,
            int clients,
            Path logsDir
    ) throws Exception {
        String tag = mode.name().toLowerCase() + "-" + clients;
        Path serverLogPath = logsDir.resolve("server-" + tag + ".jsonl");
        Path serverMetricsPath = logsDir.resolve("server-metrics-" + tag + ".json");
        Path loadResultPath = logsDir.resolve("loadtest-" + tag + ".json");

        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = resolveClasspath();

        List<String> cmd = List.of(
                javaBin,
                "-Xmx1024m",
                "-cp", classpath,
                "com.chat.server.ServerMain",
                "--host", "127.0.0.1",
                "--port", "0",
                "--executor", mode.name().toLowerCase(),
                "--threads", "100",
                "--backlog", "4096",
                "--load-test",
                "--disable-email",
                "--stop-on-stdin-eof",
                "--log-json", serverLogPath.toString(),
                "--metrics-out", serverMetricsPath.toString()
        );

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process serverProcess = pb.start();

        int actualPort = -1;
        List<String> startupLines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(serverProcess.getInputStream(), StandardCharsets.UTF_8))) {

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < deadline) {
                String line = reader.readLine();
                if (line == null) {
                    break;
                }
                startupLines.add(line);
                if (line.startsWith("SERVER_READY ")) {
                    actualPort = extractPort(line);
                    break;
                }
            }

            if (actualPort <= 0) {
                serverProcess.destroyForcibly();
                throw new IllegalStateException("Server failed to become ready for " + tag + ": " + startupLines);
            }

            // Drain remaining server stdout asynchronously so child buffer never blocks
            Thread drainThread = new Thread(() -> {
                try {
                    while (reader.readLine() != null) {
                        // discard verbose output
                    }
                } catch (IOException ignored) {
                }
            }, "drain-" + tag);
            drainThread.setDaemon(true);
            drainThread.start();

            LoadTestConfig loadConfig = new LoadTestConfig(
                    "127.0.0.1",
                    actualPort,
                    clients,
                    MESSAGES_PER_CLIENT,
                    INTERVAL_MS,
                    HOLD_MS,
                    CONNECT_TIMEOUT_MS,
                    READ_TIMEOUT_MS,
                    "client-truststore.jks",
                    "changeme",
                    mode == ServerConfig.ExecutorMode.FIXED ? "FixedThreadPool(100)" : "VirtualThreads(Java21)",
                    serverMetricsPath,
                    loadResultPath
            );

            LoadTestResult result = LoadTestRunner.runLoadTest(loadConfig);

            // Trigger clean shutdown via stdin EOF so JSON logger and metrics sampler flush cleanly
            try {
                serverProcess.getOutputStream().close();
            } catch (IOException ignored) {
            }
            boolean exited = serverProcess.waitFor(15, TimeUnit.SECONDS);
            if (!exited) {
                serverProcess.destroyForcibly();
                serverProcess.waitFor(5, TimeUnit.SECONDS);
            }
            drainThread.join(1000L);

            if (Files.exists(serverMetricsPath)) {
                String metricsJson = Files.readString(serverMetricsPath, StandardCharsets.UTF_8);
                ServerMetricsSampler.Summary summary = GSON.fromJson(metricsJson, ServerMetricsSampler.Summary.class);
                result.attachServerMetrics(summary);
            }
            LoadTestRunner.writeResultJson(loadResultPath, result);
            return result;
        } finally {
            if (serverProcess.isAlive()) {
                serverProcess.destroyForcibly();
            }
        }
    }

    private static String resolveClasspath() {
        ClassLoader cl = BenchmarkComparisonRunner.class.getClassLoader();
        if (cl instanceof URLClassLoader ucl) {
            List<String> entries = new ArrayList<>();
            for (URL url : ucl.getURLs()) {
                try {
                    entries.add(Path.of(url.toURI()).toString());
                } catch (Exception ignored) {
                }
            }
            if (!entries.isEmpty()) {
                return String.join(File.pathSeparator, entries);
            }
        }
        return System.getProperty("java.class.path");
    }

    private static int extractPort(String readyLine) {
        for (String token : readyLine.split("\\s+")) {
            if (token.startsWith("port=")) {
                return Integer.parseInt(token.substring("port=".length()));
            }
        }
        return -1;
    }

    private static void exportMaskedSampleEvents(Path fixedLog, Path virtualLog, Path outPath) throws IOException {
        List<String> sample = new ArrayList<>();
        collectRepresentativeLines(fixedLog, sample, 45);
        collectRepresentativeLines(virtualLog, sample, 45);
        Files.write(outPath, sample, StandardCharsets.UTF_8);
    }

    private static void collectRepresentativeLines(Path source, List<String> out, int limit) throws IOException {
        if (!Files.exists(source)) {
            return;
        }
        List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
        int added = 0;
        int metaCount = 0;
        int errorCount = 0;
        for (String line : lines) {
            if (added >= limit) break;
            if ((line.contains("SERVER_") || line.contains("METRICS_SNAPSHOT")) && metaCount < 10) {
                out.add(IpMasker.maskSensitiveText(line));
                metaCount++;
                added++;
            } else if ((line.contains("ERROR") || line.contains("RESET") || line.contains("EOF")) && errorCount < 15) {
                out.add(IpMasker.maskSensitiveText(line));
                errorCount++;
                added++;
            }
        }
        for (String line : lines) {
            if (added >= limit) break;
            if (!line.contains("METRICS_SNAPSHOT") && !line.contains("SERVER_")
                    && !line.contains("ERROR") && !line.contains("RESET") && !line.contains("EOF")) {
                out.add(IpMasker.maskSensitiveText(line));
                added++;
            }
        }
    }

    private static Map<String, Object> buildEnvironmentInfo() {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("osName", System.getProperty("os.name"));
        env.put("osArch", System.getProperty("os.arch"));
        env.put("javaVersion", System.getProperty("java.version"));
        env.put("javaVendor", System.getProperty("java.vendor"));
        env.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        return env;
    }

    private static void printMarkdownComparison(List<LoadTestResult> runs) {
        System.out.println("\n=== BẢNG SO SÁNH HIỆU NĂNG TRƯỚC / SAU ===");
        System.out.println("| Executor | Clients | Ok/Total | Client Err (%) | Op Err (%) | Throughput (msg/s) | p50 (ms) | p95 (ms) | p99 (ms) | Srv CPU Avg/Peak (%) | Srv Heap Avg/Peak (MB) | Peak Platform Threads |");
        System.out.println("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
        for (LoadTestResult r : runs) {
            System.out.printf(
                    "| %s | %d | %d/%d | %.2f | %.2f | %.1f | %.2f | %.2f | %.2f | %.1f / %.1f | %.1f / %.1f | %d |%n",
                    r.getExecutorLabel(),
                    r.getTargetClients(),
                    r.getCompletedClients(),
                    r.getTargetClients(),
                    r.getClientErrorRatePct(),
                    r.getOverallOperationErrorRatePct(),
                    r.getThroughputMsgPerSec(),
                    r.getP50Ms(),
                    r.getP95Ms(),
                    r.getP99Ms(),
                    r.getServerCpuAvgPct(),
                    r.getServerCpuPeakPct(),
                    r.getServerHeapAvgMb(),
                    r.getServerHeapPeakMb(),
                    r.getServerPlatformThreadsPeak()
            );
        }
    }
}
