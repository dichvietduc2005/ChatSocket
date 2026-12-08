package com.chat.server.core;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.OpCode;
import com.chat.server.ServerMain;
import com.chat.server.config.ServerConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiClientServerTest {

    @AfterEach
    void cleanup() {
        ServerManager.resetState();
    }

    private ServerConfig testServerConfig() {
        return ServerConfig.builder()
                .host("127.0.0.1")
                .port(0)
                .plainTcp(true)
                .loadTest(false)
                .disableEmail(true)
                .enableUdpDiscovery(false)
                .enableMulticastAdmin(false)
                .enableCensorBot(false)
                .enableHttpFile(false)
                .enableWebSocket(false)
                .sendQueueCapacity(NetworkConstants.CLIENT_SEND_QUEUE_CAPACITY)
                .build();
    }

    @Test
    void supportsGroupChatPrivateChatAndRoomIsolationWithJoinCommands() throws Exception {
        try (ServerMain.RunningServer server = ServerMain.startServer(testServerConfig());
             TestClient alice = TestClient.connect("127.0.0.1", server.getPort(), "Alice", true);
             TestClient bob = TestClient.connect("127.0.0.1", server.getPort(), "Bob", true);
             TestClient charlie = TestClient.connect("127.0.0.1", server.getPort(), "Charlie", true)) {

            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.USER_LIST && m.getContent().contains("Charlie"), 3000));

            // 1. Group broadcast in default "general" room reaches all 3 clients
            alice.send(new ChatMessage(OpCode.CHAT_GROUP, "Alice", "hello-general"));
            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "hello-general".equals(m.getContent()), 3000));
            assertNotNull(bob.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "hello-general".equals(m.getContent()), 3000));
            assertNotNull(charlie.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "hello-general".equals(m.getContent()), 3000));

            // 2. Private 1-1 chat reaches Alice and Bob, not Charlie
            alice.send(new ChatMessage(OpCode.CHAT_MSG, "Alice", "Bob", "secret-1on1"));
            assertNotNull(bob.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_MSG && "secret-1on1".equals(m.getContent()), 3000));
            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_MSG && "secret-1on1".equals(m.getContent()), 3000));
            assertNull(charlie.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_MSG && "secret-1on1".equals(m.getContent()), 300));

            // 3. Join room via "/join dev" and "JOIN dev"
            alice.send(new ChatMessage(OpCode.CHAT_GROUP, "Alice", "/join dev"));
            ChatMessage aliceJoin = alice.awaitMessage(m -> m.getOpCode() == OpCode.JOIN_ROOM, 3000);
            assertNotNull(aliceJoin);
            assertEquals("dev", aliceJoin.getReceiver());

            bob.send(new ChatMessage(OpCode.CHAT_GROUP, "Bob", "JOIN dev"));
            ChatMessage bobJoin = bob.awaitMessage(m -> m.getOpCode() == OpCode.JOIN_ROOM, 3000);
            assertNotNull(bobJoin);
            assertEquals("dev", bobJoin.getReceiver());

            Set<ServerHandler> devMembers = ServerManager.getRoomMembers("dev");
            assertEquals(2, devMembers.size());
            assertEquals(1, ServerManager.getRoomMembers(NetworkConstants.DEFAULT_ROOM).size());

            // 4. Broadcast in "dev" reaches Alice and Bob, isolated from Charlie in "general"
            alice.send(new ChatMessage(OpCode.CHAT_GROUP, "Alice", "room-dev-only"));
            assertNotNull(bob.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "room-dev-only".equals(m.getContent()), 3000));
            assertNull(charlie.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "room-dev-only".equals(m.getContent()), 400));
        }
    }

    @Test
    void abruptDisconnectBroadcastsLeftNotification() throws Exception {
        try (ServerMain.RunningServer server = ServerMain.startServer(testServerConfig());
             TestClient alice = TestClient.connect("127.0.0.1", server.getPort(), "Alice", true)) {

            TestClient bob = TestClient.connect("127.0.0.1", server.getPort(), "Bob", true);
            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.USER_LIST && m.getContent().contains("Bob"), 3000));

            // Abruptly kill Bob's socket without sending LOGOUT
            bob.abruptClose();

            ChatMessage leftNotice = alice.awaitMessage(
                    m -> m.getOpCode() == OpCode.LEFT && m.getContent() != null && m.getContent().contains("LEFT Bob"),
                    5000
            );
            assertNotNull(leftNotice, "Expected LEFT notification when Bob disconnected abruptly");
        }
    }

    @Test
    void boundedQueueEvictsSlowClientWithoutBlockingFastClient() throws Exception {
        try (ServerMain.RunningServer server = ServerMain.startServer(testServerConfig());
             TestClient sender = TestClient.connect("127.0.0.1", server.getPort(), "Sender", true);
             TestClient fast = TestClient.connect("127.0.0.1", server.getPort(), "Fast", true);
             TestClient slow = TestClient.connect("127.0.0.1", server.getPort(), "Slow", false)) {

            // Shrink Slow client's TCP receive window so its socket backpressures quickly
            slow.socket.setReceiveBufferSize(1024);

            assertNotNull(fast.awaitMessage(m -> m.getOpCode() == OpCode.USER_LIST && m.getContent().contains("Slow"), 3000));

            ServerHandler slowHandler = ServerManager.getRoomMembers(NetworkConstants.DEFAULT_ROOM).stream()
                    .filter(h -> "Slow".equals(h.getUsername()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(100, slowHandler.getSendQueueCapacity());

            // Burst 32KB messages so Slow's TCP window + ArrayBlockingQueue(100) fill up while Fast keeps reading
            String largePayload = "X".repeat(32 * 1024);
            int totalBurst = 500;
            for (int i = 0; i < totalBurst; i++) {
                sender.send(new ChatMessage(OpCode.CHAT_GROUP, "Sender", "MSG-" + i + "-" + largePayload));
                if (slowHandler.isSlowClientEvicted()) {
                    break;
                }
            }

            // Slow client must be evicted and Fast client notified via LEFT without stalling
            ChatMessage leftNotice = fast.awaitMessage(
                    m -> m.getOpCode() == OpCode.LEFT && m.getContent() != null && m.getContent().contains("LEFT Slow"),
                    10000
            );
            assertNotNull(leftNotice, "Slow client should have been evicted once its 100-message queue filled");
            assertTrue(slowHandler.isSlowClientEvicted());

            // Fast client still receives new messages promptly after Slow was disconnected
            sender.send(new ChatMessage(OpCode.CHAT_GROUP, "Sender", "after-eviction-ok"));
            ChatMessage afterMsg = fast.awaitMessage(
                    m -> m.getOpCode() == OpCode.CHAT_GROUP && "after-eviction-ok".equals(m.getContent()),
                    3000
            );
            assertNotNull(afterMsg);
        }
    }

    @Test
    void leaveRoomClearsEmptyRoomHistoryAndRejectsOversizedRoomName() throws Exception {
        try (ServerMain.RunningServer server = ServerMain.startServer(testServerConfig());
             TestClient alice = TestClient.connect("127.0.0.1", server.getPort(), "Alice", true)) {

            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.USER_LIST && m.getContent().contains("Alice"), 3000));

            // Room name > 64 chars must be rejected with ERROR
            String oversized = "r".repeat(NetworkConstants.MAX_ROOM_NAME_LENGTH + 1);
            alice.send(new ChatMessage(OpCode.CHAT_GROUP, "Alice", "/join " + oversized));
            ChatMessage error = alice.awaitMessage(m -> m.getOpCode() == OpCode.ERROR, 3000);
            assertNotNull(error);

            // Join temporary room, post a message, then leave via OpCode.LEAVE_ROOM
            alice.send(new ChatMessage(OpCode.CHAT_GROUP, "Alice", "/join temp-room"));
            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.JOIN_ROOM && "temp-room".equals(m.getReceiver()), 3000));

            alice.send(new ChatMessage(OpCode.CHAT_GROUP, "Alice", "ephemeral-msg"));
            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "ephemeral-msg".equals(m.getContent()), 3000));

            alice.send(new ChatMessage(OpCode.LEAVE_ROOM, "Alice", ""));
            ChatMessage leftRoom = alice.awaitMessage(m -> m.getOpCode() == OpCode.LEAVE_ROOM, 3000);
            assertNotNull(leftRoom);
            assertEquals(NetworkConstants.DEFAULT_ROOM, leftRoom.getReceiver());
            assertTrue(ServerManager.getRoomMembers("temp-room").isEmpty());

            // Re-joining temp-room later must NOT replay old history from the disbanded room
            alice.send(new ChatMessage(OpCode.JOIN_ROOM, "Alice", "temp-room"));
            assertNotNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.JOIN_ROOM && "temp-room".equals(m.getReceiver()), 3000));
            assertNull(alice.awaitMessage(m -> m.getOpCode() == OpCode.CHAT_GROUP && "ephemeral-msg".equals(m.getContent()), 400));
        }
    }

    private static final class TestClient implements AutoCloseable {
        private final Socket socket;
        private final ObjectOutputStream out;
        private final ObjectInputStream in;
        private final BlockingQueue<ChatMessage> inbox = new LinkedBlockingQueue<>();
        private final Thread readerThread;
        private volatile boolean running = true;

        private TestClient(Socket socket, ObjectOutputStream out, ObjectInputStream in, boolean startReader) {
            this.socket = socket;
            this.out = out;
            this.in = in;
            if (startReader) {
                this.readerThread = new Thread(this::readLoop, "test-client-reader");
                this.readerThread.setDaemon(true);
                this.readerThread.start();
            } else {
                this.readerThread = null;
            }
        }

        static TestClient connect(String host, int port, String username, boolean startReader) throws Exception {
            Socket sock = new Socket(host, port);
            sock.setTcpNoDelay(true);
            ObjectOutputStream out = new ObjectOutputStream(new BufferedOutputStream(sock.getOutputStream()));
            out.flush();
            ObjectInputStream in = new ObjectInputStream(new BufferedInputStream(sock.getInputStream()));
            TestClient client = new TestClient(sock, out, in, startReader);
            client.send(new ChatMessage(OpCode.LOGIN, username, "hi"));
            return client;
        }

        void send(ChatMessage msg) throws IOException {
            out.writeObject(msg);
            out.flush();
        }

        private void readLoop() {
            while (running && !socket.isClosed()) {
                try {
                    Object obj = in.readObject();
                    if (obj instanceof ChatMessage msg) {
                        inbox.offer(msg);
                    }
                } catch (Exception e) {
                    break;
                }
            }
        }

        ChatMessage awaitMessage(Predicate<ChatMessage> predicate, long timeoutMs) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (true) {
                long remainingNs = deadline - System.nanoTime();
                if (remainingNs <= 0) {
                    return null;
                }
                ChatMessage msg = inbox.poll(remainingNs, TimeUnit.NANOSECONDS);
                if (msg == null) {
                    return null;
                }
                if (predicate.test(msg)) {
                    return msg;
                }
            }
        }

        void abruptClose() {
            running = false;
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() {
            abruptClose();
        }
    }
}
