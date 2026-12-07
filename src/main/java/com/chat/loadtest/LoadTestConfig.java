package com.chat.loadtest;

import com.chat.common.protocol.NetworkConstants;

import java.nio.file.Path;

/**
 * CLI and programmatic configuration for LoadTestRunner.
 */
public final class LoadTestConfig {

    private final String host;
    private final int port;
    private final int clients;
    private final int messagesPerClient;
    private final long intervalMs;
    private final long holdMs;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final String truststorePath;
    private final String truststorePassword;
    private final String executorLabel;
    private final Path serverMetricsPath;
    private final Path jsonOutPath;

    public LoadTestConfig(
            String host,
            int port,
            int clients,
            int messagesPerClient,
            long intervalMs,
            long holdMs,
            int connectTimeoutMs,
            int readTimeoutMs,
            String truststorePath,
            String truststorePassword,
            String executorLabel,
            Path serverMetricsPath,
            Path jsonOutPath
    ) {
        this.host = (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
        this.port = port;
        this.clients = Math.max(1, clients);
        this.messagesPerClient = Math.max(1, messagesPerClient);
        this.intervalMs = Math.max(0L, intervalMs);
        this.holdMs = Math.max(0L, holdMs);
        this.connectTimeoutMs = Math.max(500, connectTimeoutMs);
        this.readTimeoutMs = Math.max(500, readTimeoutMs);
        this.truststorePath = (truststorePath == null || truststorePath.isBlank())
                ? "client-truststore.jks" : truststorePath.trim();
        this.truststorePassword = truststorePassword == null ? "changeme" : truststorePassword;
        this.executorLabel = (executorLabel == null || executorLabel.isBlank()) ? "UNKNOWN" : executorLabel.trim();
        this.serverMetricsPath = serverMetricsPath;
        this.jsonOutPath = jsonOutPath;
    }

    public static LoadTestConfig fromArgs(String[] args) {
        String host = envOr("LOADTEST_HOST", "127.0.0.1");
        int port = parseIntOr(System.getenv("LOADTEST_PORT"), NetworkConstants.TCP_SSL_PORT);
        int clients = parseIntOr(System.getenv("LOADTEST_CLIENTS"), 100);
        int messages = parseIntOr(System.getenv("LOADTEST_MESSAGES"), 10);
        long intervalMs = parseLongOr(System.getenv("LOADTEST_INTERVAL_MS"), 120L);
        long holdMs = parseLongOr(System.getenv("LOADTEST_HOLD_MS"), 2500L);
        int connectTimeoutMs = parseIntOr(System.getenv("LOADTEST_CONNECT_TIMEOUT_MS"), 4000);
        int readTimeoutMs = parseIntOr(System.getenv("LOADTEST_READ_TIMEOUT_MS"), 2500);
        String truststore = envOr("LOADTEST_TRUSTSTORE", "client-truststore.jks");
        String truststorePassword = envOr("LOADTEST_TRUSTSTORE_PASSWORD", "changeme");
        String executorLabel = envOr("LOADTEST_EXECUTOR_LABEL", "UNKNOWN");
        Path serverMetricsPath = null;
        Path jsonOutPath = null;

        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--host" -> { if (i + 1 < args.length) host = args[++i]; }
                    case "--port" -> { if (i + 1 < args.length) port = parseIntOr(args[++i], port); }
                    case "--clients" -> { if (i + 1 < args.length) clients = parseIntOr(args[++i], clients); }
                    case "--messages" -> { if (i + 1 < args.length) messages = parseIntOr(args[++i], messages); }
                    case "--interval-ms" -> { if (i + 1 < args.length) intervalMs = parseLongOr(args[++i], intervalMs); }
                    case "--hold-ms" -> { if (i + 1 < args.length) holdMs = parseLongOr(args[++i], holdMs); }
                    case "--connect-timeout-ms" -> { if (i + 1 < args.length) connectTimeoutMs = parseIntOr(args[++i], connectTimeoutMs); }
                    case "--read-timeout-ms" -> { if (i + 1 < args.length) readTimeoutMs = parseIntOr(args[++i], readTimeoutMs); }
                    case "--truststore" -> { if (i + 1 < args.length) truststore = args[++i]; }
                    case "--truststore-password" -> { if (i + 1 < args.length) truststorePassword = args[++i]; }
                    case "--executor-label" -> { if (i + 1 < args.length) executorLabel = args[++i]; }
                    case "--server-metrics" -> { if (i + 1 < args.length) serverMetricsPath = Path.of(args[++i]); }
                    case "--json-out" -> { if (i + 1 < args.length) jsonOutPath = Path.of(args[++i]); }
                    default -> { }
                }
            }
        }

        return new LoadTestConfig(
                host, port, clients, messages, intervalMs, holdMs,
                connectTimeoutMs, readTimeoutMs, truststore, truststorePassword,
                executorLabel, serverMetricsPath, jsonOutPath
        );
    }

    private static String envOr(String key, String fallback) {
        String val = System.getenv(key);
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    private static int parseIntOr(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Integer.parseInt(raw.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    private static long parseLongOr(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Long.parseLong(raw.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    public String host() { return host; }
    public int port() { return port; }
    public int clients() { return clients; }
    public int messagesPerClient() { return messagesPerClient; }
    public long intervalMs() { return intervalMs; }
    public long holdMs() { return holdMs; }
    public int connectTimeoutMs() { return connectTimeoutMs; }
    public int readTimeoutMs() { return readTimeoutMs; }
    public String truststorePath() { return truststorePath; }
    public String truststorePassword() { return truststorePassword; }
    public String executorLabel() { return executorLabel; }
    public Path serverMetricsPath() { return serverMetricsPath; }
    public Path jsonOutPath() { return jsonOutPath; }
}
