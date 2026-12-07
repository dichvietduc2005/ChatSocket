package com.chat.server;

import com.chat.bot.CensorBotServer;
import com.chat.common.crypto.SSLUtil;
import com.chat.server.config.ServerConfig;
import com.chat.server.core.ServerHandler;
import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.chat.server.logging.StructuredJsonLogger;
import com.chat.server.network.HttpFileServer;
import com.chat.server.network.MulticastAdminServer;
import com.chat.server.network.UdpDiscoveryServer;
import com.chat.server.network.WebSocketServer;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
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
                if (runningServer.adminServer != null) {
                    Thread.ofPlatform().daemon().name("multicast-admin-console")
                            .start(runningServer.adminServer::readConsole);
                }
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

        if (config.isLoadTest()) {
            System.out.println(">>> LOAD-TEST MODE ACTIVE (executor=" + config.executorMode()
                    + ", backlog=" + config.backlog() + ") <<<");
        }

        SSLContext sslContext = SSLUtil.createServerSSLContext(config.keystorePath(), config.keystorePassword());
        SSLServerSocket sslServerSocket = SSLUtil.createSSLServerSocket(config.port(), config.backlog(), sslContext);
        int boundPort = sslServerSocket.getLocalPort();

        UdpDiscoveryServer discoveryServer = null;
        MulticastAdminServer adminServer = null;
        if (!config.isLoadTest()) {
            startAuxiliaryServices();
            discoveryServer = new UdpDiscoveryServer(boundPort);
            discoveryServer.start();
            adminServer = new MulticastAdminServer();
            adminServer.start();
        }

        if (jsonLogger != null) {
            jsonLogger.logEvent("SERVER_STARTED", "server", config.host(), 0L,
                    "port=" + boundPort + ",executor=" + config.executorMode().name());
        }

        AtomicBoolean running = new AtomicBoolean(true);
        Thread acceptThread = new Thread(() -> {
            System.out.println("[Service] SSL/TLS Chat Server is running on port " + boundPort
                    + " (executor=" + config.executorMode() + ")");
            while (running.get() && !sslServerSocket.isClosed()) {
                try {
                    SSLSocket sslClientSocket = (SSLSocket) sslServerSocket.accept();
                    pool.execute(new ServerHandler(sslClientSocket));
                } catch (IOException e) {
                    if (running.get() && !sslServerSocket.isClosed()) {
                        System.err.println("Error accepting SSL client: " + IpMasker.maskSensitiveText(e.getMessage()));
                    }
                }
            }
        }, "ssl-accept-thread");
        acceptThread.setPriority(Thread.MAX_PRIORITY);
        acceptThread.start();

        return new RunningServer(boundPort, running, sslServerSocket, acceptThread, pool, sampler, jsonLogger,
                discoveryServer, adminServer);
    }

    private static void startAuxiliaryServices() {
        System.out.println(">>> ĐANG KHỞI ĐỘNG HỆ THỐNG CHAT SERVER ĐA DỊCH VỤ <<<");

        Thread botThread = new Thread(() -> {
            try {
                System.out.println("[Service] Starting Censor Bot (Port 50051)...");
                CensorBotServer.main(new String[]{});
            } catch (Exception e) {
                System.err.println("⚠ Không thể khởi động Bot: " + e.getMessage());
            }
        }, "censor-bot-thread");
        botThread.setDaemon(true);
        botThread.start();

        Thread httpThread = new Thread(() -> {
            System.out.println("[Service] Starting HTTP File Server (Port 8080)...");
            new HttpFileServer().start();
        }, "http-file-thread");
        httpThread.setDaemon(true);
        httpThread.start();

        Thread wsThread = new Thread(() -> {
            System.out.println("[Service] Starting WebSocket Log Server (Port 8887)...");
            new WebSocketServer().run();
        }, "websocket-log-thread");
        wsThread.setDaemon(true);
        wsThread.start();
    }

    public static final class RunningServer implements AutoCloseable {
        private final int port;
        private final AtomicBoolean running;
        private final SSLServerSocket serverSocket;
        private final Thread acceptThread;
        private final ExecutorService pool;
        private final ServerMetricsSampler sampler;
        private final StructuredJsonLogger logger;
        private final UdpDiscoveryServer discoveryServer;
        private final MulticastAdminServer adminServer;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private RunningServer(
                int port,
                AtomicBoolean running,
                SSLServerSocket serverSocket,
                Thread acceptThread,
                ExecutorService pool,
                ServerMetricsSampler sampler,
                StructuredJsonLogger logger,
                UdpDiscoveryServer discoveryServer,
                MulticastAdminServer adminServer
        ) {
            this.port = port;
            this.running = running;
            this.serverSocket = serverSocket;
            this.acceptThread = acceptThread;
            this.pool = pool;
            this.sampler = sampler;
            this.logger = logger;
            this.discoveryServer = discoveryServer;
            this.adminServer = adminServer;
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
            if (discoveryServer != null) {
                discoveryServer.stop();
            }
            if (adminServer != null) {
                adminServer.stop();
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
