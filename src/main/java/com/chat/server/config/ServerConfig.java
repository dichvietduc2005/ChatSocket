package com.chat.server.config;

import com.chat.common.protocol.NetworkConstants;

import java.nio.file.Path;
import java.util.Map;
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

    private final boolean plainTcp;
    private final boolean enableUdpDiscovery;
    private final boolean enableMulticastAdmin;
    private final boolean enableCensorBot;
    private final boolean enableHttpFile;
    private final boolean enableWebSocket;
    private final int udpDiscoveryPort;
    private final String multicastAddress;
    private final int multicastPort;
    private final int httpFilePort;
    private final int webSocketPort;
    private final String grpcHost;
    private final int grpcPort;
    private final int sendQueueCapacity;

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
        this(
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
                soTimeoutMs,
                false,
                !loadTest,
                !loadTest,
                false,
                false,
                false,
                NetworkConstants.UDP_DISCOVERY_PORT,
                NetworkConstants.MULTICAST_ADDRESS,
                NetworkConstants.MULTICAST_PORT,
                NetworkConstants.HTTP_FILE_PORT,
                NetworkConstants.WEBSOCKET_PORT,
                NetworkConstants.DEFAULT_CLIENT_HOST,
                NetworkConstants.GRPC_PORT,
                NetworkConstants.CLIENT_SEND_QUEUE_CAPACITY
        );
    }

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
            int soTimeoutMs,
            boolean plainTcp,
            boolean enableUdpDiscovery,
            boolean enableMulticastAdmin,
            boolean enableCensorBot,
            boolean enableHttpFile,
            boolean enableWebSocket,
            int udpDiscoveryPort,
            String multicastAddress,
            int multicastPort,
            int httpFilePort,
            int webSocketPort,
            String grpcHost,
            int grpcPort,
            int sendQueueCapacity
    ) {
        this.host = (host == null || host.isBlank()) ? NetworkConstants.DEFAULT_HOST : host.trim();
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
        this.plainTcp = plainTcp;
        this.enableUdpDiscovery = enableUdpDiscovery;
        this.enableMulticastAdmin = enableMulticastAdmin;
        this.enableCensorBot = enableCensorBot;
        this.enableHttpFile = enableHttpFile;
        this.enableWebSocket = enableWebSocket;
        this.udpDiscoveryPort = udpDiscoveryPort > 0 ? udpDiscoveryPort : NetworkConstants.UDP_DISCOVERY_PORT;
        this.multicastAddress = (multicastAddress == null || multicastAddress.isBlank())
                ? NetworkConstants.MULTICAST_ADDRESS
                : multicastAddress.trim();
        this.multicastPort = multicastPort > 0 ? multicastPort : NetworkConstants.MULTICAST_PORT;
        this.httpFilePort = httpFilePort > 0 ? httpFilePort : NetworkConstants.HTTP_FILE_PORT;
        this.webSocketPort = webSocketPort > 0 ? webSocketPort : NetworkConstants.WEBSOCKET_PORT;
        this.grpcHost = (grpcHost == null || grpcHost.isBlank())
                ? NetworkConstants.DEFAULT_CLIENT_HOST
                : grpcHost.trim();
        this.grpcPort = grpcPort > 0 ? grpcPort : NetworkConstants.GRPC_PORT;
        this.sendQueueCapacity = Math.max(1, sendQueueCapacity);
    }

    public static ServerConfig defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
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
        return fromArgsAndEnv(args, System.getenv());
    }

    public static ServerConfig fromArgsAndEnv(String[] args, Map<String, String> env) {
        Map<String, String> safeEnv = env == null ? Map.of() : env;

        Builder b = builder();
        b.host(envOr(safeEnv, "CHAT_HOST", NetworkConstants.DEFAULT_HOST));
        b.port(parseIntOr(safeEnv.get("CHAT_PORT"), NetworkConstants.TCP_SSL_PORT));
        b.executorMode(parseExecutorMode(envOr(safeEnv, "CHAT_EXECUTOR", "virtual")));
        b.fixedThreads(parseIntOr(safeEnv.get("CHAT_FIXED_THREADS"), 100));
        b.backlog(parseIntOr(safeEnv.get("CHAT_BACKLOG"), 4096));
        b.keystorePath(envOr(safeEnv, "CHAT_KEYSTORE", "server.jks"));
        b.keystorePassword(envOr(safeEnv, "CHAT_KEYSTORE_PASSWORD", "changeme"));

        String jsonLogEnv = safeEnv.get("CHAT_LOG_JSON");
        if (jsonLogEnv != null && !jsonLogEnv.isBlank()) {
            b.jsonLogPath(Path.of(jsonLogEnv.trim()));
        }
        String metricsEnv = safeEnv.get("CHAT_METRICS_OUT");
        if (metricsEnv != null && !metricsEnv.isBlank()) {
            b.metricsOutPath(Path.of(metricsEnv.trim()));
        }

        boolean loadTest = Boolean.parseBoolean(envOr(safeEnv, "CHAT_LOAD_TEST", "false"));
        b.loadTest(loadTest);
        b.disableEmail(Boolean.parseBoolean(envOr(safeEnv, "CHAT_DISABLE_EMAIL", "false")));
        b.soTimeoutMs(parseIntOr(safeEnv.get("CHAT_SO_TIMEOUT_MS"), 0));
        b.plainTcp(Boolean.parseBoolean(envOr(safeEnv, "CHAT_PLAIN_TCP", "false")));

        boolean allServices = Boolean.parseBoolean(envOr(safeEnv, "CHAT_ALL_SERVICES", "false"));
        boolean defaultCh5 = !loadTest;
        b.enableUdpDiscovery(parseBoolOr(safeEnv.get("CHAT_ENABLE_UDP_DISCOVERY"), allServices || defaultCh5));
        b.enableMulticastAdmin(parseBoolOr(safeEnv.get("CHAT_ENABLE_MULTICAST"), allServices || defaultCh5));
        b.enableCensorBot(parseBoolOr(safeEnv.get("CHAT_ENABLE_CENSOR_BOT"), allServices));
        b.enableHttpFile(parseBoolOr(safeEnv.get("CHAT_ENABLE_HTTP_FILE"), allServices));
        b.enableWebSocket(parseBoolOr(safeEnv.get("CHAT_ENABLE_WEBSOCKET"), allServices));

        b.udpDiscoveryPort(parseIntOr(safeEnv.get("CHAT_UDP_DISCOVERY_PORT"), NetworkConstants.UDP_DISCOVERY_PORT));
        b.multicastAddress(envOr(safeEnv, "CHAT_MULTICAST_ADDRESS", NetworkConstants.MULTICAST_ADDRESS));
        b.multicastPort(parseIntOr(safeEnv.get("CHAT_MULTICAST_PORT"), NetworkConstants.MULTICAST_PORT));
        b.httpFilePort(parseIntOr(safeEnv.get("CHAT_HTTP_PORT"), NetworkConstants.HTTP_FILE_PORT));
        b.webSocketPort(parseIntOr(safeEnv.get("CHAT_WS_PORT"), NetworkConstants.WEBSOCKET_PORT));
        b.grpcHost(envOr(safeEnv, "CHAT_GRPC_HOST", NetworkConstants.DEFAULT_CLIENT_HOST));
        b.grpcPort(parseIntOr(safeEnv.get("CHAT_GRPC_PORT"), NetworkConstants.GRPC_PORT));
        b.sendQueueCapacity(parseIntOr(safeEnv.get("CHAT_SEND_QUEUE_CAPACITY"), NetworkConstants.CLIENT_SEND_QUEUE_CAPACITY));

        boolean explicitUdpDiscovery = safeEnv.containsKey("CHAT_ENABLE_UDP_DISCOVERY");
        boolean explicitMulticast = safeEnv.containsKey("CHAT_ENABLE_MULTICAST");

        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--host" -> {
                        if (i + 1 < args.length) b.host(args[++i]);
                    }
                    case "--port" -> {
                        if (i + 1 < args.length) b.port(parseIntOr(args[++i], b.port));
                    }
                    case "--executor" -> {
                        if (i + 1 < args.length) b.executorMode(parseExecutorMode(args[++i]));
                    }
                    case "--threads" -> {
                        if (i + 1 < args.length) b.fixedThreads(parseIntOr(args[++i], b.fixedThreads));
                    }
                    case "--backlog" -> {
                        if (i + 1 < args.length) b.backlog(parseIntOr(args[++i], b.backlog));
                    }
                    case "--keystore" -> {
                        if (i + 1 < args.length) b.keystorePath(args[++i]);
                    }
                    case "--keystore-password" -> {
                        if (i + 1 < args.length) b.keystorePassword(args[++i]);
                    }
                    case "--log-json" -> {
                        if (i + 1 < args.length) b.jsonLogPath(Path.of(args[++i]));
                    }
                    case "--metrics-out" -> {
                        if (i + 1 < args.length) b.metricsOutPath(Path.of(args[++i]));
                    }
                    case "--so-timeout-ms" -> {
                        if (i + 1 < args.length) b.soTimeoutMs(parseIntOr(args[++i], b.soTimeoutMs));
                    }
                    case "--load-test" -> {
                        b.loadTest(true);
                        if (!explicitUdpDiscovery) b.enableUdpDiscovery(false);
                        if (!explicitMulticast) b.enableMulticastAdmin(false);
                        b.enableCensorBot(false);
                        b.enableHttpFile(false);
                        b.enableWebSocket(false);
                    }
                    case "--disable-email" -> b.disableEmail(true);
                    case "--stop-on-stdin-eof" -> b.stopOnStdinEof(true);
                    case "--plain-tcp" -> b.plainTcp(true);
                    case "--ssl" -> b.plainTcp(false);
                    case "--enable-udp-discovery" -> {
                        b.enableUdpDiscovery(true);
                        explicitUdpDiscovery = true;
                    }
                    case "--disable-udp-discovery" -> {
                        b.enableUdpDiscovery(false);
                        explicitUdpDiscovery = true;
                    }
                    case "--enable-multicast" -> {
                        b.enableMulticastAdmin(true);
                        explicitMulticast = true;
                    }
                    case "--disable-multicast" -> {
                        b.enableMulticastAdmin(false);
                        explicitMulticast = true;
                    }
                    case "--enable-censor-bot" -> b.enableCensorBot(true);
                    case "--disable-censor-bot" -> b.enableCensorBot(false);
                    case "--enable-http-file" -> b.enableHttpFile(true);
                    case "--disable-http-file" -> b.enableHttpFile(false);
                    case "--enable-websocket" -> b.enableWebSocket(true);
                    case "--disable-websocket" -> b.enableWebSocket(false);
                    case "--chapter5-only" -> {
                        b.enableUdpDiscovery(true);
                        b.enableMulticastAdmin(true);
                        b.enableCensorBot(false);
                        b.enableHttpFile(false);
                        b.enableWebSocket(false);
                        explicitUdpDiscovery = true;
                        explicitMulticast = true;
                    }
                    case "--all-services" -> {
                        b.enableUdpDiscovery(true);
                        b.enableMulticastAdmin(true);
                        b.enableCensorBot(true);
                        b.enableHttpFile(true);
                        b.enableWebSocket(true);
                        explicitUdpDiscovery = true;
                        explicitMulticast = true;
                    }
                    case "--udp-discovery-port" -> {
                        if (i + 1 < args.length) b.udpDiscoveryPort(parseIntOr(args[++i], b.udpDiscoveryPort));
                    }
                    case "--multicast-address" -> {
                        if (i + 1 < args.length) b.multicastAddress(args[++i]);
                    }
                    case "--multicast-port" -> {
                        if (i + 1 < args.length) b.multicastPort(parseIntOr(args[++i], b.multicastPort));
                    }
                    case "--http-port" -> {
                        if (i + 1 < args.length) b.httpFilePort(parseIntOr(args[++i], b.httpFilePort));
                    }
                    case "--ws-port" -> {
                        if (i + 1 < args.length) b.webSocketPort(parseIntOr(args[++i], b.webSocketPort));
                    }
                    case "--grpc-host" -> {
                        if (i + 1 < args.length) b.grpcHost(args[++i]);
                    }
                    case "--grpc-port" -> {
                        if (i + 1 < args.length) b.grpcPort(parseIntOr(args[++i], b.grpcPort));
                    }
                    case "--send-queue-capacity" -> {
                        if (i + 1 < args.length) b.sendQueueCapacity(parseIntOr(args[++i], b.sendQueueCapacity));
                    }
                    default -> {
                    }
                }
            }
        }

        return b.build();
    }

    private static ExecutorMode parseExecutorMode(String raw) {
        if (raw == null) {
            return ExecutorMode.VIRTUAL;
        }
        return "fixed".equalsIgnoreCase(raw.trim()) ? ExecutorMode.FIXED : ExecutorMode.VIRTUAL;
    }

    private static String envOr(Map<String, String> env, String name, String fallback) {
        String value = env.get(name);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static boolean parseBoolOr(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return Boolean.parseBoolean(raw.trim());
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

    public boolean isPlainTcp() {
        return plainTcp;
    }

    public boolean isEnableUdpDiscovery() {
        return enableUdpDiscovery;
    }

    public boolean isEnableMulticastAdmin() {
        return enableMulticastAdmin;
    }

    public boolean isEnableCensorBot() {
        return enableCensorBot;
    }

    public boolean isEnableHttpFile() {
        return enableHttpFile;
    }

    public boolean isEnableWebSocket() {
        return enableWebSocket;
    }

    public int udpDiscoveryPort() {
        return udpDiscoveryPort;
    }

    public String multicastAddress() {
        return multicastAddress;
    }

    public int multicastPort() {
        return multicastPort;
    }

    public int httpFilePort() {
        return httpFilePort;
    }

    public int webSocketPort() {
        return webSocketPort;
    }

    public String grpcHost() {
        return grpcHost;
    }

    public int grpcPort() {
        return grpcPort;
    }

    public int sendQueueCapacity() {
        return sendQueueCapacity;
    }

    public static final class Builder {
        private String host = NetworkConstants.DEFAULT_HOST;
        private int port = NetworkConstants.TCP_SSL_PORT;
        private ExecutorMode executorMode = ExecutorMode.VIRTUAL;
        private int fixedThreads = 100;
        private int backlog = 4096;
        private String keystorePath = "server.jks";
        private String keystorePassword = "changeme";
        private Path jsonLogPath;
        private Path metricsOutPath;
        private boolean loadTest;
        private boolean disableEmail;
        private boolean stopOnStdinEof;
        private int soTimeoutMs;
        private boolean plainTcp;
        private boolean enableUdpDiscovery = true;
        private boolean enableMulticastAdmin = true;
        private boolean enableCensorBot;
        private boolean enableHttpFile;
        private boolean enableWebSocket;
        private int udpDiscoveryPort = NetworkConstants.UDP_DISCOVERY_PORT;
        private String multicastAddress = NetworkConstants.MULTICAST_ADDRESS;
        private int multicastPort = NetworkConstants.MULTICAST_PORT;
        private int httpFilePort = NetworkConstants.HTTP_FILE_PORT;
        private int webSocketPort = NetworkConstants.WEBSOCKET_PORT;
        private String grpcHost = NetworkConstants.DEFAULT_CLIENT_HOST;
        private int grpcPort = NetworkConstants.GRPC_PORT;
        private int sendQueueCapacity = NetworkConstants.CLIENT_SEND_QUEUE_CAPACITY;

        public Builder host(String host) {
            this.host = host;
            return this;
        }

        public Builder port(int port) {
            this.port = port;
            return this;
        }

        public Builder executorMode(ExecutorMode executorMode) {
            this.executorMode = executorMode;
            return this;
        }

        public Builder fixedThreads(int fixedThreads) {
            this.fixedThreads = fixedThreads;
            return this;
        }

        public Builder backlog(int backlog) {
            this.backlog = backlog;
            return this;
        }

        public Builder keystorePath(String keystorePath) {
            this.keystorePath = keystorePath;
            return this;
        }

        public Builder keystorePassword(String keystorePassword) {
            this.keystorePassword = keystorePassword;
            return this;
        }

        public Builder jsonLogPath(Path jsonLogPath) {
            this.jsonLogPath = jsonLogPath;
            return this;
        }

        public Builder metricsOutPath(Path metricsOutPath) {
            this.metricsOutPath = metricsOutPath;
            return this;
        }

        public Builder loadTest(boolean loadTest) {
            this.loadTest = loadTest;
            return this;
        }

        public Builder disableEmail(boolean disableEmail) {
            this.disableEmail = disableEmail;
            return this;
        }

        public Builder stopOnStdinEof(boolean stopOnStdinEof) {
            this.stopOnStdinEof = stopOnStdinEof;
            return this;
        }

        public Builder soTimeoutMs(int soTimeoutMs) {
            this.soTimeoutMs = soTimeoutMs;
            return this;
        }

        public Builder plainTcp(boolean plainTcp) {
            this.plainTcp = plainTcp;
            return this;
        }

        public Builder enableUdpDiscovery(boolean enableUdpDiscovery) {
            this.enableUdpDiscovery = enableUdpDiscovery;
            return this;
        }

        public Builder enableMulticastAdmin(boolean enableMulticastAdmin) {
            this.enableMulticastAdmin = enableMulticastAdmin;
            return this;
        }

        public Builder enableCensorBot(boolean enableCensorBot) {
            this.enableCensorBot = enableCensorBot;
            return this;
        }

        public Builder enableHttpFile(boolean enableHttpFile) {
            this.enableHttpFile = enableHttpFile;
            return this;
        }

        public Builder enableWebSocket(boolean enableWebSocket) {
            this.enableWebSocket = enableWebSocket;
            return this;
        }

        public Builder udpDiscoveryPort(int udpDiscoveryPort) {
            this.udpDiscoveryPort = udpDiscoveryPort;
            return this;
        }

        public Builder multicastAddress(String multicastAddress) {
            this.multicastAddress = multicastAddress;
            return this;
        }

        public Builder multicastPort(int multicastPort) {
            this.multicastPort = multicastPort;
            return this;
        }

        public Builder httpFilePort(int httpFilePort) {
            this.httpFilePort = httpFilePort;
            return this;
        }

        public Builder webSocketPort(int webSocketPort) {
            this.webSocketPort = webSocketPort;
            return this;
        }

        public Builder grpcHost(String grpcHost) {
            this.grpcHost = grpcHost;
            return this;
        }

        public Builder grpcPort(int grpcPort) {
            this.grpcPort = grpcPort;
            return this;
        }

        public Builder sendQueueCapacity(int sendQueueCapacity) {
            this.sendQueueCapacity = sendQueueCapacity;
            return this;
        }

        public ServerConfig build() {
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
                    soTimeoutMs,
                    plainTcp,
                    enableUdpDiscovery,
                    enableMulticastAdmin,
                    enableCensorBot,
                    enableHttpFile,
                    enableWebSocket,
                    udpDiscoveryPort,
                    multicastAddress,
                    multicastPort,
                    httpFilePort,
                    webSocketPort,
                    grpcHost,
                    grpcPort,
                    sendQueueCapacity
            );
        }
    }
}
