package com.chat.server.core;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.OpCode;
import com.chat.grpc.CensorProto;
import com.chat.grpc.CensorServiceGrpc;
import com.chat.server.ServerMain;
import com.chat.server.config.ServerConfig;
import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.chat.server.logging.StructuredJsonLogger;
import com.chat.server.memory.RAMStorage;
import com.chat.server.service.EmailService;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;

import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

public class ServerHandler implements Runnable {
    private static final AtomicLong CONN_SEQ = new AtomicLong(0);
    private static final int OBJECT_STREAM_RESET_INTERVAL = 64;
    private static final ChatMessage POISON_PILL = new ChatMessage(OpCode.LOGOUT, "__SYSTEM__", "__POISON__");

    private final Socket socket;
    private final SSLSocket sslSocket;
    private final int sendQueueCapacity;
    private final ArrayBlockingQueue<ChatMessage> sendQueue;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean slowClientEvicted = new AtomicBoolean(false);
    private final AtomicBoolean gracefulLogout = new AtomicBoolean(false);

    private ObjectOutputStream out;
    private ObjectInputStream in;
    private volatile Thread writerThread;
    private volatile String username;
    private volatile String userEmail;
    private volatile String currentRoom = NetworkConstants.DEFAULT_ROOM;
    private final String connId = "conn-" + CONN_SEQ.incrementAndGet();
    private int writtenCount = 0;

    // --- CẤU HÌNH GRPC CENSOR BOT (Khởi tạo lười, bỏ qua khi load-test hoặc khi tắt service) ---
    private static volatile ManagedChannel censorChannel;
    private static volatile CensorServiceGrpc.CensorServiceBlockingStub censorStub;
    private static final ReentrantLock CENSOR_INIT_LOCK = new ReentrantLock();

    private static CensorServiceGrpc.CensorServiceBlockingStub getCensorStub(ServerConfig config) {
        if (config.isLoadTest() || !config.isEnableCensorBot()) {
            return null;
        }
        if (censorStub != null) {
            return censorStub;
        }
        CENSOR_INIT_LOCK.lock();
        try {
            if (censorStub == null) {
                censorChannel = ManagedChannelBuilder.forAddress(config.grpcHost(), config.grpcPort())
                        .usePlaintext()
                        .build();
                censorStub = CensorServiceGrpc.newBlockingStub(censorChannel);
                System.out.println("[ServerHandler] Connected to Censor Bot at "
                        + config.grpcHost() + ":" + config.grpcPort());
            }
        } catch (Exception e) {
            System.err.println("[ServerHandler] Warning: Censor Bot not available.");
        } finally {
            CENSOR_INIT_LOCK.unlock();
        }
        return censorStub;
    }

    public static void closeCensorChannel() {
        CENSOR_INIT_LOCK.lock();
        try {
            if (censorChannel != null) {
                censorChannel.shutdownNow();
                censorChannel = null;
                censorStub = null;
            }
        } finally {
            CENSOR_INIT_LOCK.unlock();
        }
    }

    public ServerHandler(Socket socket) {
        this(socket, ServerConfig.current().sendQueueCapacity());
    }

    public ServerHandler(Socket socket, int sendQueueCapacity) {
        this.socket = socket;
        this.sslSocket = null;
        this.sendQueueCapacity = Math.max(1, sendQueueCapacity);
        this.sendQueue = new ArrayBlockingQueue<>(this.sendQueueCapacity);
    }

    public ServerHandler(SSLSocket sslSocket) {
        this(sslSocket, ServerConfig.current().sendQueueCapacity());
    }

    public ServerHandler(SSLSocket sslSocket, int sendQueueCapacity) {
        this.sslSocket = sslSocket;
        this.socket = sslSocket;
        this.sendQueueCapacity = Math.max(1, sendQueueCapacity);
        this.sendQueue = new ArrayBlockingQueue<>(this.sendQueueCapacity);
    }

    public String getClientIP() {
        if (socket != null && !socket.isClosed() && socket.getInetAddress() != null) {
            return socket.getInetAddress().getHostAddress();
        }
        return "127.0.0.1";
    }

    public String getUsername() {
        return username;
    }

    public String getUserEmail() {
        return userEmail;
    }

    public String getCurrentRoom() {
        return currentRoom;
    }

    public void setCurrentRoom(String currentRoom) {
        this.currentRoom = currentRoom;
    }

    public int getSendQueueSize() {
        return sendQueue.size();
    }

    public int getSendQueueCapacity() {
        return sendQueueCapacity;
    }

    public boolean isSlowClientEvicted() {
        return slowClientEvicted.get();
    }

    public boolean isClosed() {
        return closed.get();
    }

    @Override
    public void run() {
        ServerConfig config = ServerConfig.current();
        StructuredJsonLogger jsonLogger = ServerMain.getActiveLogger();
        ServerMetricsSampler sampler = ServerMain.getActiveSampler();
        String clientIp = getClientIP();
        boolean countedOpen = false;
        boolean abruptDisconnect = true;

        try {
            socket.setTcpNoDelay(true);
            if (config.soTimeoutMs() > 0) {
                socket.setSoTimeout(config.soTimeoutMs());
            }

            long connectStart = System.nanoTime();
            if (sslSocket != null) {
                // Execute TLS handshake on the worker thread instead of blocking the accept thread
                sslSocket.startHandshake();
            }

            out = new ObjectOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            out.flush();
            in = new ObjectInputStream(new BufferedInputStream(socket.getInputStream()));

            if (sampler != null) {
                sampler.onConnectionOpened();
                countedOpen = true;
            }
            if (jsonLogger != null) {
                long handshakeMicros = (System.nanoTime() - connectStart) / 1_000L;
                jsonLogger.logEvent("CLIENT_CONNECTED", connId, clientIp, handshakeMicros,
                        sslSocket != null ? "tls_ready" : "tcp_ready");
            }

            // Khởi động luồng ghi riêng đọc từ ArrayBlockingQueue trước khi đăng ký vào ServerManager
            startWriterThread(config);

            // Đăng ký kết nối (nhưng chưa có tên)
            ServerManager.addClient(this);

            while (!closed.get()) {
                try {
                    Object obj = in.readObject();
                    if (obj instanceof ChatMessage msg) {
                        if (msg.getOpCode() == OpCode.LOGOUT) {
                            gracefulLogout.set(true);
                            abruptDisconnect = false;
                            if (!config.isLoadTest()) {
                                System.out.println("[System] Người dùng chủ động đăng xuất: " + username);
                            }
                            if (jsonLogger != null) {
                                jsonLogger.logEvent("LOGOUT", connId, clientIp, 0L,
                                        "user=" + IpMasker.maskUser(username));
                            }
                            break;
                        }
                        long msgStart = System.nanoTime();
                        handleMessage(msg, config);
                        if (jsonLogger != null) {
                            long procMicros = (System.nanoTime() - msgStart) / 1_000L;
                            jsonLogger.logEvent(msg.getOpCode().name(), connId, clientIp, procMicros,
                                    "user=" + IpMasker.maskUser(msg.getSender()));
                        }
                    }
                } catch (SocketException e) {
                    if (!closed.get() && !config.isLoadTest()) {
                        System.err.println("[!!!] Mất kết nối đột ngột (SocketException) với: "
                                + (username != null ? username : "Unknown"));
                        if (config.isEnableWebSocket()) {
                            com.chat.server.network.WebSocketServer.broadcastLog(
                                    "System: Connection reset for " + username);
                        }
                    }
                    if (jsonLogger != null) {
                        jsonLogger.logEvent("SOCKET_RESET", connId, clientIp, 0L, e.getMessage());
                    }
                    break;
                } catch (EOFException e) {
                    if (!closed.get() && !config.isLoadTest()) {
                        System.err.println("[!!!] Luồng dữ liệu bị ngắt quãng (EOF) với: "
                                + (username != null ? username : "Unknown"));
                    }
                    if (jsonLogger != null) {
                        jsonLogger.logEvent("CLIENT_EOF", connId, clientIp, 0L, "eof");
                    }
                    break;
                }
            }
        } catch (IOException | ClassNotFoundException e) {
            if (!closed.get() && !config.isLoadTest()) {
                System.err.println("[Network] Error in ServerHandler for " + username + ": " + e.getMessage());
            }
            if (jsonLogger != null) {
                jsonLogger.logEvent("CLIENT_ERROR", connId, clientIp, 0L, e.getMessage());
            }
        } finally {
            if (countedOpen && sampler != null) {
                sampler.onConnectionClosed();
            }
            closeConnection(abruptDisconnect && !gracefulLogout.get());
        }
    }

    private void startWriterThread(ServerConfig config) {
        if (config.executorMode() == ServerConfig.ExecutorMode.VIRTUAL) {
            writerThread = Thread.ofVirtual().name("writer-" + connId).start(this::writerLoop);
        } else {
            Thread t = new Thread(this::writerLoop, "writer-" + connId);
            t.setDaemon(true);
            t.start();
            writerThread = t;
        }
    }

    private void writerLoop() {
        try {
            while (!closed.get()) {
                ChatMessage msg = sendQueue.take();
                if (msg == POISON_PILL) {
                    break;
                }
                if (out == null || socket == null || socket.isClosed()) {
                    break;
                }
                out.writeObject(msg);
                writtenCount++;
                if (writtenCount % OBJECT_STREAM_RESET_INTERVAL == 0) {
                    out.reset();
                }
                out.flush();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            if (!closed.get()) {
                closeConnection(true);
            }
        }
    }

    private void handleMessage(ChatMessage msg, ServerConfig config) {
        boolean isLoadTest = config.isLoadTest();

        if (!isLoadTest) {
            if (config.isEnableWebSocket()) {
                try {
                    String logContent = String.format("User [%s] sent [%s]: %s",
                            msg.getSender(),
                            msg.getOpCode(),
                            msg.getContent());
                    com.chat.server.network.WebSocketServer.broadcastLog(logContent);
                } catch (Exception e) {
                    System.err.println("Lỗi gửi log WebSocket: " + e.getMessage());
                }
            }

            if (config.isEnableCensorBot() && msg.getContent() != null && !msg.getContent().isEmpty()) {
                String cleanMsg = filterProfanity(msg.getContent(), config);
                msg.setContent(cleanMsg);
            }
        }

        switch (msg.getOpCode()) {
            case LOGIN:
                this.username = msg.getSender();
                this.userEmail = msg.getSenderEmail();
                if (this.username != null) {
                    RAMStorage.onlineUsers.put(this.username, this);
                }
                ServerManager.joinRoom(this, NetworkConstants.DEFAULT_ROOM);

                if (isLoadTest) {
                    this.send(new ChatMessage(OpCode.SUCCESS, "Server", this.username, "LOGIN_OK"));
                } else {
                    System.out.println("User logged in: " + username + " (Email: " + userEmail + ")");
                    ServerManager.broadcastUserList();
                    ServerManager.sendHistoryTo(this, this.currentRoom);
                }
                break;

            case LOGOUT:
                break;

            case JOIN_ROOM: {
                String requestedRoom = (msg.getContent() != null && !msg.getContent().isBlank())
                        ? msg.getContent()
                        : msg.getReceiver();
                String parsed = parseJoinCommand(requestedRoom);
                handleJoinRoom(parsed != null ? parsed : requestedRoom);
                break;
            }

            case CHAT_MSG:
                if (msg.getReceiver() != null) {
                    boolean isOnline = ServerManager.sendPrivate(msg, msg.getReceiver(), this);

                    if (!isOnline && !isLoadTest && !config.isDisableEmail()) {
                        System.out.println("User " + msg.getReceiver() + " is offline. Sending email...");
                        String receiverEmail = msg.getSenderEmail();
                        if (receiverEmail != null && !receiverEmail.trim().isEmpty()) {
                            EmailService.sendOfflineNotification(
                                    msg.getReceiver(),
                                    msg.getSender(),
                                    msg.getContent(),
                                    receiverEmail
                            );
                        } else {
                            EmailService.sendOfflineNotification(
                                    msg.getReceiver(),
                                    msg.getSender(),
                                    msg.getContent()
                            );
                        }

                        String warningText = "[SYSTEM] " + msg.getReceiver() + " đang OFFLINE.\n" +
                                "Tin nhắn này và các tin nhắn tiếp theo sẽ được chuyển tiếp qua Email.";

                        ChatMessage notify = new ChatMessage(
                                OpCode.CHAT_MSG,
                                msg.getReceiver(),
                                msg.getSender(),
                                warningText
                        );
                        this.send(notify);
                    }
                } else {
                    msg.setOpCode(OpCode.CHAT_GROUP);
                    handleMessage(msg, config);
                }
                break;

            case CHAT_GROUP: {
                String content = msg.getContent();
                if (isJoinCommand(content)) {
                    handleJoinRoom(parseJoinCommand(content));
                    break;
                }
                if (msg.getReceiver() == null || msg.getReceiver().isBlank()) {
                    msg.setReceiver(this.currentRoom);
                }
                ServerManager.broadcastToRoom(this.currentRoom, msg, this);
                break;
            }

            default:
                break;
        }
    }

    private static boolean isJoinCommand(String content) {
        if (content == null) {
            return false;
        }
        String trimmed = content.trim();
        if (trimmed.equalsIgnoreCase("/join") || trimmed.equalsIgnoreCase("join")) {
            return true;
        }
        return (trimmed.length() > 6 && trimmed.substring(0, 6).equalsIgnoreCase("/join "))
                || (trimmed.length() > 5 && trimmed.substring(0, 5).equalsIgnoreCase("join "));
    }

    private static String parseJoinCommand(String content) {
        if (content == null) {
            return null;
        }
        String trimmed = content.trim();
        if (trimmed.equalsIgnoreCase("/join") || trimmed.equalsIgnoreCase("join")) {
            return "";
        }
        if (trimmed.length() > 6 && trimmed.substring(0, 6).equalsIgnoreCase("/join ")) {
            return trimmed.substring(6).trim();
        }
        if (trimmed.length() > 5 && trimmed.substring(0, 5).equalsIgnoreCase("join ")) {
            return trimmed.substring(5).trim();
        }
        return null;
    }

    private void handleJoinRoom(String requestedRoom) {
        String joined = ServerManager.joinRoom(this, requestedRoom);
        if (joined == null) {
            this.send(new ChatMessage(
                    OpCode.ERROR,
                    "Server",
                    this.username,
                    "Tên phòng không hợp lệ. Cú pháp: JOIN <phòng> hoặc /join <phòng>"
            ));
            return;
        }
        this.send(new ChatMessage(
                OpCode.JOIN_ROOM,
                "Server",
                joined,
                "JOINED " + joined
        ));
        ServerManager.sendHistoryTo(this, joined);
    }

    /**
     * Đẩy tin nhắn vào hàng đợi giới hạn (mặc định 100) bằng offer();
     * nếu hàng đợi đầy -> phát hiện client quá chậm và ngắt kết nối ngay để không làm nghẽn client khác.
     */
    public boolean send(ChatMessage msg) {
        if (msg == null || closed.get()) {
            return false;
        }
        boolean accepted = sendQueue.offer(msg);
        if (!accepted) {
            evictSlowClient();
            return false;
        }
        return true;
    }

    private void evictSlowClient() {
        if (!slowClientEvicted.compareAndSet(false, true)) {
            return;
        }
        if (!ServerConfig.current().isLoadTest()) {
            System.err.println("[SlowClient] Hàng đợi đầy (" + sendQueueCapacity
                    + " tin) -> ngắt kết nối client chậm: " + (username != null ? username : connId));
        }
        StructuredJsonLogger jsonLogger = ServerMain.getActiveLogger();
        if (jsonLogger != null) {
            jsonLogger.logEvent(
                    "SLOW_CLIENT_DISCONNECTED",
                    connId,
                    getClientIP(),
                    0L,
                    "user=" + IpMasker.maskUser(username) + ",queueCapacity=" + sendQueueCapacity
            );
        }
        closeConnection(true);
    }

    private String filterProfanity(String originalText, ServerConfig config) {
        CensorServiceGrpc.CensorServiceBlockingStub stub = getCensorStub(config);
        if (originalText == null || stub == null)
            return originalText;
        try {
            if (originalText.startsWith("http"))
                return originalText;

            CensorProto.TextRequest request = CensorProto.TextRequest.newBuilder()
                    .setText(originalText)
                    .build();
            CensorProto.ProfanityResponse response = stub.checkProfanity(request);

            if (response.getHasProfanity()) {
                return "*** [CENSORED] ***";
            }
        } catch (Exception ignored) {
        }
        return originalText;
    }

    void forceCloseQuietly() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (username != null) {
            RAMStorage.onlineUsers.remove(username, this);
        }
        sendQueue.clear();
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
        if (writerThread != null && Thread.currentThread() != writerThread) {
            writerThread.interrupt();
        }
        closeStreamsQuietly();
    }

    private void closeConnection(boolean abruptDisconnect) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (!ServerConfig.current().isLoadTest()) {
            System.out.println("[Cleanup] Đang giải phóng tài nguyên cho: "
                    + (username != null ? username : "Unknown")
                    + (abruptDisconnect ? " (abrupt)" : ""));
        }
        if (username != null) {
            RAMStorage.onlineUsers.remove(username, this);
        }

        if (!abruptDisconnect && writerThread != null && Thread.currentThread() != writerThread) {
            sendQueue.offer(POISON_PILL);
            try {
                writerThread.join(250L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // Đóng socket trước để giải phóng writerThread/readerThread nếu đang block trên I/O
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }

        sendQueue.clear();
        if (writerThread != null && Thread.currentThread() != writerThread) {
            writerThread.interrupt();
        }

        closeStreamsQuietly();
        ServerManager.removeClient(this, abruptDisconnect);
    }

    private void closeStreamsQuietly() {
        try {
            if (in != null)
                in.close();
        } catch (IOException ignored) {
        }
        try {
            if (out != null)
                out.close();
        } catch (IOException ignored) {
        }
    }
}
