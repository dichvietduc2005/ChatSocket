package com.chat.server;

import com.chat.bot.CensorBotServer;
import com.chat.common.crypto.AdminSigningKeys;
import com.chat.common.crypto.SSLUtil;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkWorker;
import com.chat.server.config.ServerConfig;
import com.chat.server.core.ServerHandler;
import com.chat.server.core.ServerManager;
import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.chat.server.logging.StructuredJsonLogger;
import com.chat.server.network.HttpFileServer;
import com.chat.server.network.MulticastAdminServer;
import com.chat.server.network.UdpDiscoveryServer;
import com.chat.server.network.WebSocketServer;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class ServerMain {
    private static final AtomicReference<StructuredJsonLogger> ACTIVE_LOGGER = new AtomicReference<>();
    private static final AtomicReference<ServerMetricsSampler> ACTIVE_SAMPLER = new AtomicReference<>();

    public static StructuredJsonLogger getActiveLogger() {
        return ACTIVE_LOGGER.get();
    }

    public static ServerMetricsSampler getActiveSampler() {
        return ACTIVE_SAMPLER.get();
    }

    public static void main(String[] args) {
        ServerConfig config = ServerConfig.fromArgs(args);
        try (RunningServer server = startServer(config)) {
            Runtime.getRuntime().addShutdownHook(new Thread(server::close, "server-shutdown-hook"));
            System.out.println("SERVER_READY port=" + server.getPort()
                    + " executor=" + config.executorMode().name()
                    + " loadTest=" + config.isLoadTest());
            System.out.flush();

            if (config.isStopOnStdinEof()) {
                while (System.in.read() != -1) {
                    // The parent process signals shutdown by closing stdin.
                }
            } else {
                if (server.admin != null) {
                    readAdminConsole(server.admin);
                }
                server.awaitAcceptLoop();
            }
        } catch (Exception e) {
            System.err.println("Failed to run server: " + IpMasker.maskSensitiveText(e.getMessage()));
            System.exit(1);
        }
    }

    private static void readAdminConsole(MulticastAdminServer admin) {
        System.out.println("Type an admin notification and press Enter ('exit' stops multicast sending).");
        // The command-line process owns stdin. The multicast service never creates an input worker.
        Scanner input = new Scanner(System.in, StandardCharsets.UTF_8);
        while (input.hasNextLine()) {
            String line = input.nextLine();
            if (line.strip().equalsIgnoreCase("exit")) {
                admin.close();
                return;
            }
            if (!line.isBlank()) {
                try {
                    admin.sendAdminNotification(line);
                } catch (Exception e) {
                    System.err.println("Failed to send admin notification: " + e.getMessage());
                }
            }
        }
    }

    public static RunningServer startServer(ServerConfig config) throws Exception {
        StartupResources resources = new StartupResources();
        try {
            ServerSocket listener;
            if (config.isPlainTcp()) {
                listener = resources.add(createPlainServerSocket(config.host(), config.port(), config.backlog()));
            } else {
                var tls = SSLUtil.createServerSSLContext(config.keystorePath(), config.keystorePassword());
                listener = resources.add(
                        SSLUtil.createSSLServerSocket(config.host(), config.port(), config.backlog(), tls));
            }
            int port = listener.getLocalPort();

            StructuredJsonLogger logger = config.jsonLogPath() == null ? null
                    : resources.add(new StructuredJsonLogger(config.jsonLogPath(), config.executorMode().name()));
            ServerMetricsSampler sampler = config.metricsOutPath() == null && logger == null ? null
                    : resources.add(new ServerMetricsSampler(logger, config.metricsOutPath(), config.executorMode().name(), 200L));

            MulticastAdminServer admin = null;
            if (config.isLoadTest()) {
                System.out.println(">>> LOAD-TEST MODE ACTIVE (executor=" + config.executorMode()
                        + ", backlog=" + config.backlog() + ") <<<");
            }
            if (config.isEnableCensorBot() || config.isEnableHttpFile() || config.isEnableWebSocket()) {
                startAuxiliaryServices(resources, config);
            }
            if (config.isEnableUdpDiscovery()) {
                resources.add(new UdpDiscoveryServer(
                        port, LanMulticast.configuredAddress(), config.udpDiscoveryPort())).start();
            }
            if (config.isEnableMulticastAdmin()) {
                String privateKeyFile = System.getenv("CHAT_ADMIN_PRIVATE_KEY_FILE");
                if (privateKeyFile != null && !privateKeyFile.isBlank()) {
                    String ttlSetting = System.getenv("CHAT_ADMIN_MULTICAST_TTL");
                    int ttl = ttlSetting == null || ttlSetting.isBlank() ? 1 : Integer.parseInt(ttlSetting.strip());
                    var signingKey = AdminSigningKeys.readPrivateKey(Path.of(privateKeyFile));
                    admin = resources.add(new MulticastAdminServer(
                            signingKey, ttl, config.multicastAddress(), config.multicastPort()));
                    admin.start();
                } else {
                    System.out.println("Admin multicast is disabled. Set CHAT_ADMIN_PRIVATE_KEY_FILE to enable it.");
                }
            }

            ExecutorService pool = resources.add(config.executorMode() == ServerConfig.ExecutorMode.FIXED
                    ? Executors.newFixedThreadPool(config.fixedThreads()) : Executors.newVirtualThreadPerTaskExecutor());
            var server = new RunningServer(
                    listener,
                    resources,
                    pool,
                    logger,
                    sampler,
                    admin,
                    config.host(),
                    config.isPlainTcp(),
                    config.executorMode()
            );
            if (logger != null) {
                logger.logEvent("SERVER_STARTED", "server", config.host(), 0L,
                        "port=" + port + ",executor=" + config.executorMode().name());
            }
            ServerConfig.setCurrent(config);
            ACTIVE_LOGGER.set(logger);
            ACTIVE_SAMPLER.set(sampler);
            server.acceptThread.start();
            return server;
        } catch (Exception | Error e) {
            try {
                resources.close();
            } catch (Exception cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private static ServerSocket createPlainServerSocket(String host, int port, int backlog) throws IOException {
        ServerSocket serverSocket;
        if (host == null || host.isBlank() || "0.0.0.0".equals(host.trim()) || "::".equals(host.trim())) {
            serverSocket = new ServerSocket(port, backlog);
        } else {
            serverSocket = new ServerSocket(port, backlog, InetAddress.getByName(host.trim()));
        }
        try {
            serverSocket.setReuseAddress(true);
            return serverSocket;
        } catch (IOException e) {
            try {
                serverSocket.close();
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private static void startAuxiliaryServices(StartupResources resources, ServerConfig config) throws Exception {
        if (config.isEnableCensorBot()) {
            var bot = CensorBotServer.start(config.grpcPort());
            resources.add(() -> {
                ServerHandler.closeCensorChannel();
                bot.shutdownNow();
                bot.awaitTermination(3, TimeUnit.SECONDS);
            });
        }
        if (config.isEnableHttpFile()) {
            resources.add(new HttpFileServer(config.host(), config.httpFilePort())).start();
        }
        if (config.isEnableWebSocket()) {
            resources.add(new WebSocketServer(config.host(), config.webSocketPort())).startAndAwait();
        }
    }

    private static final class StartupResources implements AutoCloseable {
        private final Deque<AutoCloseable> resources = new ArrayDeque<>();

        <T extends AutoCloseable> T add(T resource) {
            resources.addLast(resource);
            return resource;
        }

        @Override
        public void close() throws Exception {
            Exception failure = null;
            boolean interrupted = false;
            while (!resources.isEmpty()) {
                try {
                    resources.removeLast().close();
                } catch (Exception e) {
                    interrupted |= e instanceof InterruptedException;
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    public static final class RunningServer implements AutoCloseable {
        private final int port;
        private final ServerSocket listener;
        private final StartupResources resources;
        private final ExecutorService pool;
        private final StructuredJsonLogger logger;
        private final ServerMetricsSampler sampler;
        private final MulticastAdminServer admin;
        private final Thread acceptThread;
        private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean closed = new AtomicBoolean();

        private RunningServer(
                ServerSocket listener,
                StartupResources resources,
                ExecutorService pool,
                StructuredJsonLogger logger,
                ServerMetricsSampler sampler,
                MulticastAdminServer admin,
                String host,
                boolean plainTcp,
                ServerConfig.ExecutorMode mode
        ) {
            this.port = listener.getLocalPort();
            this.listener = listener;
            this.resources = resources;
            this.pool = pool;
            this.logger = logger;
            this.sampler = sampler;
            this.admin = admin;
            String transport = plainTcp ? "TCP" : "SSL/TLS";
            acceptThread = Thread.ofPlatform().name("chat-accept-thread").priority(Thread.MAX_PRIORITY)
                    .unstarted(() -> accept(transport, host, mode));
        }

        private void accept(String transport, String host, ServerConfig.ExecutorMode mode) {
            System.out.println("[Service] " + transport + " Chat Server is running on "
                    + host + ":" + port + " (executor=" + mode + ")");
            while (!closed.get()) {
                try {
                    Socket client = listener.accept();
                    clients.add(client);
                    try {
                        pool.execute(() -> {
                            try {
                                if (client instanceof SSLSocket sslClient) {
                                    new ServerHandler(sslClient).run();
                                } else {
                                    new ServerHandler(client).run();
                                }
                            } finally {
                                closeClient(client);
                            }
                        });
                    } catch (RejectedExecutionException e) {
                        closeClient(client);
                        if (!closed.get()) {
                            System.err.println("Chat worker rejected a connection: " + e.getMessage());
                        }
                    }
                } catch (IOException e) {
                    if (!closed.get()) {
                        System.err.println("Error accepting client: " + IpMasker.maskSensitiveText(e.getMessage()));
                    }
                }
            }
        }

        private void closeClient(Socket client) {
            try {
                client.close();
            } catch (IOException e) {
                System.err.println("Could not close chat connection: " + IpMasker.maskSensitiveText(e.getMessage()));
            } finally {
                clients.remove(client);
            }
        }

        public int getPort() {
            return port;
        }

        public void awaitAcceptLoop() throws InterruptedException {
            acceptThread.join();
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                listener.close();
            } catch (IOException e) {
                System.err.println("Could not close listener: " + IpMasker.maskSensitiveText(e.getMessage()));
            }
            NetworkWorker.awaitExit(acceptThread);
            clients.forEach(this::closeClient);
            ServerManager.resetState();
            pool.shutdownNow();
            if (logger != null) {
                logger.logEvent("SERVER_STOPPED", "server", "0.0.0.0", 0L, "port=" + port);
            }
            try {
                resources.close();
            } catch (Exception e) {
                System.err.println("Could not close all chat server resources: " + IpMasker.maskSensitiveText(e.getMessage()));
            } finally {
                ACTIVE_SAMPLER.compareAndSet(sampler, null);
                ACTIVE_LOGGER.compareAndSet(logger, null);
            }
        }
    }
}
