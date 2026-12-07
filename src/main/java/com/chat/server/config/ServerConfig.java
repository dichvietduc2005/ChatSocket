package com.chat.server.config;

import com.chat.common.protocol.NetworkConstants;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runtime configuration for ChatSocket Server parsed from CLI arguments and environment variables.
 */
public final class ServerConfig {

    public enum ExecutorMode {
        FIXED,
        VIRTUAL
    }

    private static final AtomicReference<ServerConfig> CURRENT = new AtomicReference<>(defaults());

    private final String host;
    private final int port;
    private final ExecutorMode executorMode;
    private final int fixedThreads;
    private final int backlog;
    private final String keystorePath;
    private final String keystorePassword;
    private final Path jsonLogPath;
    private final Path metricsOutPath;
    private final boolean loadTest;
    private final boolean disableEmail;
    private final boolean stopOnStdinEof;
    private final int soTimeoutMs;

    public ServerConfig(
            String host,
            int port,
            ExecutorMode executorMode,
            int fixedThreads,
            int backlog,
            String keystorePath,
            String keystorePassword,
            Path jsonLogPath,
            Path metricsOutPath,
            boolean loadTest,
            boolean disableEmail,
            boolean stopOnStdinEof,
            int soTimeoutMs
    ) {
        this.host = (host == null || host.isBlank()) ? "0.0.0.0" : host.trim();
        this.port = port;
        this.executorMode = executorMode == null ? ExecutorMode.VIRTUAL : executorMode;
        this.fixedThreads = Math.max(1, fixedThreads);
        this.backlog = Math.max(50, backlog);
        this.keystorePath = (keystorePath == null || keystorePath.isBlank()) ? "server.jks" : keystorePath.trim();
        this.keystorePassword = keystorePassword == null ? "changeme" : keystorePassword;
        this.jsonLogPath = jsonLogPath;
        this.metricsOutPath = metricsOutPath;
        this.loadTest = loadTest;
        this.disableEmail = disableEmail;
        this.stopOnStdinEof = stopOnStdinEof;
        this.soTimeoutMs = Math.max(0, soTimeoutMs);
    }

    public static ServerConfig defaults() {
        return new ServerConfig(
                "0.0.0.0",
                NetworkConstants.TCP_SSL_PORT,
                ExecutorMode.VIRTUAL,
                100,
                4096,
                "server.jks",
                "changeme",
                null,
                null,
                false,
                false,
                false,
                0
        );
    }

    public static ServerConfig current() {
        return CURRENT.get();
    }

    public static void setCurrent(ServerConfig config) {
        if (config != null) {
            CURRENT.set(config);
        }
    }

    public static ServerConfig fromArgs(String[] args) {
        String host = envOr("CHAT_HOST", "0.0.0.0");
        int port = parseIntOr(System.getenv("CHAT_PORT"), NetworkConstants.TCP_SSL_PORT);
        ExecutorMode executorMode = parseExecutorMode(envOr("CHAT_EXECUTOR", "virtual"));
        int fixedThreads = parseIntOr(System.getenv("CHAT_FIXED_THREADS"), 100);
        int backlog = parseIntOr(System.getenv("CHAT_BACKLOG"), 4096);
        String keystorePath = envOr("CHAT_KEYSTORE", "server.jks");
        String keystorePassword = envOr("CHAT_KEYSTORE_PASSWORD", "changeme");
        String jsonLogEnv = System.getenv("CHAT_LOG_JSON");
        Path jsonLogPath = (jsonLogEnv == null || jsonLogEnv.isBlank()) ? null : Path.of(jsonLogEnv.trim());
        String metricsEnv = System.getenv("CHAT_METRICS_OUT");
        Path metricsOutPath = (metricsEnv == null || metricsEnv.isBlank()) ? null : Path.of(metricsEnv.trim());
        boolean loadTest = Boolean.parseBoolean(envOr("CHAT_LOAD_TEST", "false"));
        boolean disableEmail = Boolean.parseBoolean(envOr("CHAT_DISABLE_EMAIL", "false"));
        boolean stopOnStdinEof = false;
        int soTimeoutMs = parseIntOr(System.getenv("CHAT_SO_TIMEOUT_MS"), 0);

        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--host" -> {
                        if (i + 1 < args.length) host = args[++i];
                    }
                    case "--port" -> {
                        if (i + 1 < args.length) port = parseIntOr(args[++i], port);
                    }
                    case "--executor" -> {
                        if (i + 1 < args.length) executorMode = parseExecutorMode(args[++i]);
                    }
                    case "--threads" -> {
                        if (i + 1 < args.length) fixedThreads = parseIntOr(args[++i], fixedThreads);
                    }
                    case "--backlog" -> {
                        if (i + 1 < args.length) backlog = parseIntOr(args[++i], backlog);
                    }
                    case "--keystore" -> {
                        if (i + 1 < args.length) keystorePath = args[++i];
                    }
                    case "--keystore-password" -> {
                        if (i + 1 < args.length) keystorePassword = args[++i];
                    }
                    case "--log-json" -> {
                        if (i + 1 < args.length) jsonLogPath = Path.of(args[++i]);
                    }
                    case "--metrics-out" -> {
                        if (i + 1 < args.length) metricsOutPath = Path.of(args[++i]);
                    }
                    case "--so-timeout-ms" -> {
                        if (i + 1 < args.length) soTimeoutMs = parseIntOr(args[++i], soTimeoutMs);
                    }
                    case "--load-test" -> loadTest = true;
                    case "--disable-email" -> disableEmail = true;
                    case "--stop-on-stdin-eof" -> stopOnStdinEof = true;
                    default -> {
                    }
                }
            }
        }

        return new ServerConfig(
                host,
                port,
                executorMode,
                fixedThreads,
                backlog,
                keystorePath,
                keystorePassword,
                jsonLogPath,
                metricsOutPath,
                loadTest,
                disableEmail,
                stopOnStdinEof,
                soTimeoutMs
        );
    }

    private static ExecutorMode parseExecutorMode(String raw) {
        if (raw == null) {
            return ExecutorMode.VIRTUAL;
        }
        return "fixed".equalsIgnoreCase(raw.trim()) ? ExecutorMode.FIXED : ExecutorMode.VIRTUAL;
    }

    private static String envOr(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static int parseIntOr(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public ExecutorMode executorMode() {
        return executorMode;
    }

    public int fixedThreads() {
        return fixedThreads;
    }

    public int backlog() {
        return backlog;
    }

    public String keystorePath() {
        return keystorePath;
    }

    public String keystorePassword() {
        return keystorePassword;
    }

    public Path jsonLogPath() {
        return jsonLogPath;
    }

    public Path metricsOutPath() {
        return metricsOutPath;
    }

    public boolean isLoadTest() {
        return loadTest;
    }

    public boolean isDisableEmail() {
        return disableEmail;
    }

    public boolean isStopOnStdinEof() {
        return stopOnStdinEof;
    }

    public int soTimeoutMs() {
        return soTimeoutMs;
    }
}
