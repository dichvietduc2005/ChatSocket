package com.chat.server;

import com.chat.bot.CensorBotServer;
import com.chat.common.crypto.SSLUtil;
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

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
        try {
            RunningServer runningServer = startServer(config);
            Runtime.getRuntime().addShutdownHook(new Thread(runningServer::close, "server-shutdown-hook"));

            System.out.println("SERVER_READY port=" + runningServer.getPort()
                    + " executor=" + config.executorMode().name()
                    + " loadTest=" + config.isLoadTest());
            System.out.flush();

            if (config.isStopOnStdinEof()) {
                try {
                    while (System.in.read() != -1) {
                        // wait until parent closes stdin
                    }
                } catch (IOException ignored) {
                } finally {
                    runningServer.close();
                }
            } else {
                runningServer.awaitAcceptLoop();
            }
        } catch (Exception e) {
            System.err.println("Failed to start server: " + IpMasker.maskSensitiveText(e.getMessage()));
            System.exit(1);
        }
    }

    public static RunningServer startServer(ServerConfig config) throws Exception {
        ServerConfig.setCurrent(config);

        ExecutorService pool = config.executorMode() == ServerConfig.ExecutorMode.FIXED
                ? Executors.newFixedThreadPool(config.fixedThreads())
                : Executors.newVirtualThreadPerTaskExecutor();

        StructuredJsonLogger jsonLogger = config.jsonLogPath() != null
                ? new StructuredJsonLogger(config.jsonLogPath(), config.executorMode().name())
                : null;
        ServerMetricsSampler sampler = (config.metricsOutPath() != null || jsonLogger != null)
                ? new ServerMetricsSampler(jsonLogger, config.metricsOutPath(), config.executorMode().name(), 200L)
                : null;

        ACTIVE_LOGGER.set(jsonLogger);
        ACTIVE_SAMPLER.set(sampler);

        List<AutoCloseable> serviceStoppers = startConfiguredServices(config);
        if (config.isLoadTest()) {
            System.out.println(">>> LOAD-TEST MODE ACTIVE (executor=" + config.executorMode()
                    + ", backlog=" + config.backlog() + ") <<<");
        }

        ServerSocket serverSocket;
        if (config.isPlainTcp()) {
            serverSocket = createPlainServerSocket(config.host(), config.port(), config.backlog());
        } else {
            SSLContext sslContext = SSLUtil.createServerSSLContext(config.keystorePath(), config.keystorePassword());
            serverSocket = SSLUtil.createSSLServerSocket(config.host(), config.port(), config.backlog(), sslContext);
        }
        int boundPort = serverSocket.getLocalPort();

        if (jsonLogger != null) {
            jsonLogger.logEvent("SERVER_STARTED", "server", config.host(), 0L,
                    "port=" + boundPort + ",executor=" + config.executorMode().name());
        }

        AtomicBoolean running = new AtomicBoolean(true);
        String transportLabel = config.isPlainTcp() ? "TCP" : "SSL/TLS";
        Thread acceptThread = new Thread(() -> {
            System.out.println("[Service] " + transportLabel + " Chat Server is running on "
                    + config.host() + ":" + boundPort
                    + " (executor=" + config.executorMode() + ")");
            while (running.get() && !serverSocket.isClosed()) {
                try {
                    Socket clientSocket = serverSocket.accept();
                    if (clientSocket instanceof SSLSocket sslClientSocket) {
                        pool.execute(new ServerHandler(sslClientSocket));
                    } else {
                        pool.execute(new ServerHandler(clientSocket));
                    }
                } catch (IOException e) {
                    if (running.get() && !serverSocket.isClosed()) {
                        System.err.println("Error accepting client: " + IpMasker.maskSensitiveText(e.getMessage()));
                    }
                }
            }
        }, "chat-accept-thread");
        acceptThread.setPriority(Thread.MAX_PRIORITY);
        acceptThread.start();

        return new RunningServer(
                boundPort,
                running,
                serverSocket,
                acceptThread,
                pool,
                sampler,
                jsonLogger,
                serviceStoppers
        );
    }

    private static ServerSocket createPlainServerSocket(String host, int port, int backlog) throws IOException {
        ServerSocket serverSocket;
        if (host == null || host.isBlank() || "0.0.0.0".equals(host.trim()) || "::".equals(host.trim())) {
            serverSocket = new ServerSocket(port, backlog);
        } else {
            serverSocket = new ServerSocket(port, backlog, InetAddress.getByName(host.trim()));
        }
        serverSocket.setReuseAddress(true);
        return serverSocket;
    }

    private static List<AutoCloseable> startConfiguredServices(ServerConfig config) {
        List<AutoCloseable> stoppers = new ArrayList<>();
        boolean anyAux = config.isEnableUdpDiscovery()
                || config.isEnableMulticastAdmin()
                || config.isEnableCensorBot()
                || config.isEnableHttpFile()
                || config.isEnableWebSocket();

        if (!anyAux) {
            return stoppers;
        }

        System.out.println(">>> ĐANG KHỞI ĐỘNG HỆ THỐNG CHAT SERVER (CẤU HÌNH ĐỘNG) <<<");

        if (config.isEnableCensorBot()) {
            Thread botThread = new Thread(() -> {
                try {
                    System.out.println("[Service] Starting Censor Bot (Port " + config.grpcPort() + ")...");
                    CensorBotServer.main(new String[]{String.valueOf(config.grpcPort())});
                } catch (Exception e) {
                    System.err.println("⚠ Không thể khởi động Bot: " + e.getMessage());
                }
            }, "censor-bot-thread");
            botThread.setDaemon(true);
            botThread.start();
        }

        if (config.isEnableHttpFile()) {
            HttpFileServer httpFileServer = new HttpFileServer(config.host(), config.httpFilePort());
            stoppers.add(httpFileServer::stop);
            Thread httpThread = new Thread(() -> {
                System.out.println("[Service] Starting HTTP File Server (Port " + config.httpFilePort() + ")...");
                httpFileServer.start();
            }, "http-file-thread");
            httpThread.setDaemon(true);
            httpThread.start();
        }

        if (config.isEnableWebSocket()) {
            WebSocketServer wsServer = new WebSocketServer(config.host(), config.webSocketPort());
            stoppers.add(() -> {
                try {
                    wsServer.stop(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            Thread wsThread = new Thread(() -> {
                System.out.println("[Service] Starting WebSocket Log Server (Port " + config.webSocketPort() + ")...");
                wsServer.run();
            }, "websocket-log-thread");
            wsThread.setDaemon(true);
            wsThread.start();
        }

        if (config.isEnableUdpDiscovery()) {
            UdpDiscoveryServer udpServer = new UdpDiscoveryServer(config.udpDiscoveryPort());
            stoppers.add(udpServer::stop);
            Thread udpThread = new Thread(() -> {
                System.out.println("[Service] Starting UDP Discovery Server (Port " + config.udpDiscoveryPort() + ")...");
                udpServer.start();
            }, "udp-discovery-thread");
            udpThread.setDaemon(true);
            udpThread.start();
        }

        if (config.isEnableMulticastAdmin()) {
            MulticastAdminServer multicastServer =
                    new MulticastAdminServer(config.multicastAddress(), config.multicastPort());
            stoppers.add(multicastServer::stop);
            Thread multicastThread = new Thread(() -> {
                System.out.println("[Service] Starting Multicast Admin Server ("
                        + config.multicastAddress() + ":" + config.multicastPort() + ")...");
                multicastServer.start();
            }, "multicast-admin-thread");
            multicastThread.setDaemon(true);
            multicastThread.start();
        }

        return stoppers;
    }

    public static final class RunningServer implements AutoCloseable {
        private final int port;
        private final AtomicBoolean running;
        private final ServerSocket serverSocket;
        private final Thread acceptThread;
        private final ExecutorService pool;
        private final ServerMetricsSampler sampler;
        private final StructuredJsonLogger logger;
        private final List<AutoCloseable> serviceStoppers;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private RunningServer(
                int port,
                AtomicBoolean running,
                ServerSocket serverSocket,
                Thread acceptThread,
                ExecutorService pool,
                ServerMetricsSampler sampler,
                StructuredJsonLogger logger,
                List<AutoCloseable> serviceStoppers
        ) {
            this.port = port;
            this.running = running;
            this.serverSocket = serverSocket;
            this.acceptThread = acceptThread;
            this.pool = pool;
            this.sampler = sampler;
            this.logger = logger;
            this.serviceStoppers = serviceStoppers;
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
            running.set(false);
            for (AutoCloseable stopper : serviceStoppers) {
                try {
                    stopper.close();
                } catch (Exception ignored) {
                }
            }
            try {
                if (!serverSocket.isClosed()) {
                    serverSocket.close();
                }
            } catch (IOException ignored) {
            }
            try {
                acceptThread.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ServerManager.resetState();
            pool.shutdownNow();
            if (sampler != null) {
                sampler.close();
            }
            if (logger != null) {
                logger.logEvent("SERVER_STOPPED", "server", "0.0.0.0", 0L, "port=" + port);
                logger.close();
            }
            ACTIVE_SAMPLER.compareAndSet(sampler, null);
            ACTIVE_LOGGER.compareAndSet(logger, null);
        }
    }
}
