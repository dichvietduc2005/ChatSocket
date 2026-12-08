package com.chat.loadtest;

import com.chat.common.crypto.SSLUtil;
import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.OpCode;
import com.chat.server.ServerMain;
import com.chat.server.config.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerConcurrencyIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void fixedAndVirtualModesHandleSslClientsAndProduceMaskedArtifacts() throws Exception {
        runRoundtripVerification(ServerConfig.ExecutorMode.FIXED, 20, "fixed", true);
        runRoundtripVerification(ServerConfig.ExecutorMode.VIRTUAL, 150, "virtual", true);
    }

    @Test
    void fullModeWithDiscoveryHandlesConcurrentTlsSessionsInBothExecutorModes() throws Exception {
        runRoundtripVerification(ServerConfig.ExecutorMode.FIXED, 12, "full-fixed", false);
        runRoundtripVerification(ServerConfig.ExecutorMode.VIRTUAL, 24, "full-virtual", false);
    }

    private ChatMessage nextChatReply(ObjectInputStream in, Predicate<ChatMessage> expected) throws Exception {
        ChatMessage message;
        do {
            message = assertInstanceOf(ChatMessage.class, in.readObject());
        } while (!expected.test(message));
        return message;
    }

    private void runRoundtripVerification(ServerConfig.ExecutorMode mode, int clientCount, String tag,
                                          boolean loadTest) throws Exception {
        Path logPath = tempDir.resolve("events-" + tag + ".jsonl");
        Path metricsPath = tempDir.resolve("metrics-" + tag + ".json");

        ServerConfig config = new ServerConfig(
                "127.0.0.1",
                0,
                mode,
                100,
                1024,
                "server.jks",
                "changeme",
                logPath,
                metricsPath,
                loadTest,
                true,
                false,
                5000
        );

        SSLContext clientContext = loadTest
                ? SSLUtil.createClientSSLContext("client-truststore.jks", "changeme")
                : SSLUtil.createPinnedClientSSLContext("client-truststore.jks", "changeme");
        AtomicInteger successCount = new AtomicInteger(0);

        try (ServerMain.RunningServer server = ServerMain.startServer(config);
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {

            int port = server.getPort();
            assertTrue(port > 0);

            List<Future<?>> futures = new ArrayList<>(clientCount);
            for (int i = 0; i < clientCount; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    String username = "lt-" + tag + "-" + idx;
                    try (SSLSocket socket = SSLUtil.createSSLSocket("127.0.0.1", port, clientContext)) {
                        socket.setTcpNoDelay(true);
                        socket.setSoTimeout(5000);
                        ObjectOutputStream out = new ObjectOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                        out.flush();
                        ObjectInputStream in = new ObjectInputStream(new BufferedInputStream(socket.getInputStream()));

                        out.writeObject(new ChatMessage(OpCode.LOGIN, username, "hi"));
                        out.flush();

                        if (loadTest) {
                            assertEquals(OpCode.SUCCESS, assertInstanceOf(ChatMessage.class, in.readObject()).getOpCode());
                        } else {
                            // Full mode confirms login by publishing the user's presence.
                            nextChatReply(in, message -> message.getOpCode() == OpCode.USER_LIST
                                    && Arrays.stream(message.getContent().split(",")).anyMatch(user -> user.startsWith(username + ":")));
                        }

                        String probe = "PROBE|" + idx;
                        out.writeObject(new ChatMessage(OpCode.CHAT_MSG, username, username, probe));
                        out.flush();

                        ChatMessage echoReply = loadTest ? assertInstanceOf(ChatMessage.class, in.readObject())
                                : nextChatReply(in, message -> message.getOpCode() == OpCode.CHAT_MSG);
                        assertEquals(probe, echoReply.getContent());

                        out.writeObject(new ChatMessage(OpCode.LOGOUT, username, "bye"));
                        out.flush();
                        successCount.incrementAndGet();
                    } catch (Exception e) {
                        throw new RuntimeException("Client " + idx + " failed: " + e.getMessage(), e);
                    }
                }));
            }

            for (Future<?> f : futures) {
                f.get();
            }
        }

        assertEquals(clientCount, successCount.get());
        assertTrue(Files.exists(logPath), "JSONL log file must exist");
        assertTrue(Files.exists(metricsPath), "Metrics summary JSON must exist");

        String logContent = Files.readString(logPath, StandardCharsets.UTF_8);
        assertFalse(logContent.isBlank());
        assertFalse(logContent.contains("127.0.0.1"), "Real IP 127.0.0.1 must be masked");
        assertTrue(logContent.contains("127.0.x.x"), "Masked IP must appear in log");

        String metricsJson = Files.readString(metricsPath, StandardCharsets.UTF_8);
        assertTrue(metricsJson.contains(mode.name()));
    }
}
