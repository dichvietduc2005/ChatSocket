package com.chat.server;

import com.chat.common.protocol.NetworkConstants;
import com.chat.server.config.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ServerStartupIntegrationTest {
    @Test
    @Timeout(25)
    void rollsBackFullModeWhenDiscoveryPortIsBusyAndCanRestart(@TempDir Path temp) throws Exception {
        int port;
        try (var available = new ServerSocket(0)) {
            port = available.getLocalPort();
        }
        var config = ServerConfig.builder()
                .host("0.0.0.0")
                .port(port)
                .executorMode(ServerConfig.ExecutorMode.VIRTUAL)
                .fixedThreads(10)
                .backlog(100)
                .keystorePath("server.jks")
                .keystorePassword("changeme")
                .jsonLogPath(temp.resolve("events.jsonl"))
                .metricsOutPath(temp.resolve("metrics.json"))
                .loadTest(false)
                .disableEmail(true)
                .enableUdpDiscovery(true)
                .enableMulticastAdmin(true)
                .enableCensorBot(true)
                .enableHttpFile(true)
                .enableWebSocket(true)
                .build();

        try (var blocker = new DatagramSocket(null)) {
            blocker.setReuseAddress(false);
            blocker.bind(new InetSocketAddress(NetworkConstants.UDP_DISCOVERY_PORT));
            assertThrows(java.net.BindException.class, () -> ServerMain.startServer(config));
            assertNull(ServerMain.getActiveLogger());
            assertNull(ServerMain.getActiveSampler());
            try (var tlsPortWasReleased = new ServerSocket(port)) {
                assertEquals(port, tlsPortWasReleased.getLocalPort());
            }
        }

        for (int attempt = 0; attempt < 2; attempt++) {
            try (var server = ServerMain.startServer(config)) {
                assertEquals(port, server.getPort());
                assertNotNull(ServerMain.getActiveSampler());
            }
            assertNull(ServerMain.getActiveLogger());
            assertNull(ServerMain.getActiveSampler());
        }
    }
}
