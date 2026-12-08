package com.chat.server.core;

import com.chat.common.model.ChatMessage;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

public class ServerHandler implements Runnable {
    private static final AtomicLong CONN_SEQ = new AtomicLong(0);
    private static final int OBJECT_STREAM_RESET_INTERVAL = 64;

    private Socket socket;
    private SSLSocket sslSocket;
    private ObjectOutputStream out;
    private ObjectInputStream in;
    private String username;
    private String userEmail; // [MỚI] Email người dùng (để gửi tin offline)
    private final String connId = "conn-" + CONN_SEQ.incrementAndGet();
    private final ReentrantLock sendLock = new ReentrantLock();
    private int writtenCount = 0;

    // --- CẤU HÌNH GRPC CENSOR BOT (Khởi tạo lười, bỏ qua khi load-test) ---
    private static volatile ManagedChannel censorChannel;
    private static volatile CensorServiceGrpc.CensorServiceBlockingStub censorStub;
    private static final ReentrantLock CENSOR_INIT_LOCK = new ReentrantLock();

    private static CensorServiceGrpc.CensorServiceBlockingStub getCensorStub() {
        if (ServerConfig.current().isLoadTest()) {
            return null;
        }
        if (censorStub != null) {
            return censorStub;
        }
        CENSOR_INIT_LOCK.lock();
        try {
            if (censorStub == null) {
                censorChannel = ManagedChannelBuilder.forAddress("localhost", 50051)
                        .usePlaintext()
                        .build();
                censorStub = CensorServiceGrpc.newBlockingStub(censorChannel);
                System.out.println("[ServerHandler] Connected to Censor Bot.");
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
        this.socket = socket;
        this.sslSocket = null;
    }

    public ServerHandler(SSLSocket sslSocket) {
        this.sslSocket = sslSocket;
        this.socket = sslSocket;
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

    public String getUserEmail() { // [MỚI]
        return userEmail;
    }

    @Override
    public void run() {
        ServerConfig config = ServerConfig.current();
        StructuredJsonLogger jsonLogger = ServerMain.getActiveLogger();
        ServerMetricsSampler sampler = ServerMain.getActiveSampler();
        String clientIp = getClientIP();
        boolean countedOpen = false;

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
                jsonLogger.logEvent("CLIENT_CONNECTED", connId, clientIp, handshakeMicros, "tls_ready");
            }

            // Đăng ký kết nối (nhưng chưa có tên)
            ServerManager.addClient(this);

            while (true) {
                try {
                    Object obj = in.readObject();
                    if (obj instanceof ChatMessage msg) {
                        if (msg.getOpCode() == OpCode.LOGOUT) {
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
                    if (!config.isLoadTest()) {
                        System.err.println("[!!!] Mất kết nối đột ngột (SocketException) với: "
                                + (username != null ? username : "Unknown"));
                        com.chat.server.network.WebSocketServer.broadcastLog("System: Connection reset for " + username);
                    }
                    if (jsonLogger != null) {
                        jsonLogger.logEvent("SOCKET_RESET", connId, clientIp, 0L, e.getMessage());
                    }
                    break;
                } catch (EOFException e) {
                    if (!config.isLoadTest()) {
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
            if (!config.isLoadTest()) {
                System.err.println("[Network] Error in ServerHandler for " + username + ": " + e.getMessage());
            }
            if (jsonLogger != null) {
                jsonLogger.logEvent("CLIENT_ERROR", connId, clientIp, 0L, e.getMessage());
            }
        } finally {
            if (countedOpen && sampler != null) {
                sampler.onConnectionClosed();
            }
            closeConnection();
        }
    }

    private void handleMessage(ChatMessage msg, ServerConfig config) throws IOException {
        boolean isLoadTest = config.isLoadTest();

        if (!isLoadTest) {
            try {
                String logContent = String.format("User [%s] sent [%s]: %s",
                        msg.getSender(),
                        msg.getOpCode(),
                        msg.getContent());
                com.chat.server.network.WebSocketServer.broadcastLog(logContent);
            } catch (Exception e) {
                System.err.println("Lỗi gửi log WebSocket: " + e.getMessage());
            }

            if (msg.getContent() != null && !msg.getContent().isEmpty()) {
                String cleanMsg = filterProfanity(msg.getContent());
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

                if (isLoadTest) {
                    this.send(new ChatMessage(OpCode.SUCCESS, "Server", this.username, "LOGIN_OK"));
                } else {
                    System.out.println("User logged in: " + username + " (Email: " + userEmail + ")");
                    ServerManager.broadcastUserList();
                    ServerManager.sendHistoryTo(this);
                }
                break;

            case LOGOUT:
                break;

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

            case CHAT_GROUP:
                ServerManager.broadcast(msg, this);
                break;

            default:
                break;
        }
    }

    /**
     * Thread-safe write using ReentrantLock instead of synchronized to prevent JDK 21 virtual-thread pinning.
     */
    public void send(ChatMessage msg) {
        sendLock.lock();
        try {
            if (socket != null && !socket.isClosed() && out != null) {
                out.writeObject(msg);
                writtenCount++;
                if (writtenCount % OBJECT_STREAM_RESET_INTERVAL == 0) {
                    out.reset();
                }
                out.flush();
            }
        } catch (IOException ignored) {
        } finally {
            sendLock.unlock();
        }
    }

    private String filterProfanity(String originalText) {
        CensorServiceGrpc.CensorServiceBlockingStub stub = getCensorStub();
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

    private void closeConnection() {
        if (!ServerConfig.current().isLoadTest()) {
            System.out.println("[Cleanup] Đang giải phóng tài nguyên cho: " + (username != null ? username : "Unknown"));
        }
        if (username != null) {
            RAMStorage.onlineUsers.remove(username, this);
        }
        ServerManager.removeClient(this);
        try {
            if (in != null)
                in.close();
            if (out != null)
                out.close();
            if (socket != null)
                socket.close();
        } catch (IOException ignored) {
        }
    }
}
