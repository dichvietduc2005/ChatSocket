package com.chat.server.core;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.OpCode;
import com.chat.server.config.ServerConfig;
import com.chat.server.memory.RAMStorage;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

public class ServerManager {
    // Danh sách tất cả các Client đang kết nối (TCP + SSL)
    private static final Set<ServerHandler> clients = ConcurrentHashMap.newKeySet();

    // [QUAN TRỌNG] Lưu lịch sử 50 tin nhắn
    private static final List<ChatMessage> chatHistory = new CopyOnWriteArrayList<>();
    private static final int MAX_HISTORY = 50;
    private static final ReentrantLock historyLock = new ReentrantLock();

    // Đăng ký Client mới
    public static void addClient(ServerHandler client) {
        clients.add(client);
    }

    // Xóa Client
    public static void removeClient(ServerHandler client) {
        clients.remove(client);
        if (!ServerConfig.current().isLoadTest()) {
            broadcastUserList();
        }
    }

    // Gửi tin nhắn cho tất cả (Có lưu lịch sử)
    public static void broadcast(ChatMessage msg, ServerHandler sender) {
        // 1. Lưu vào lịch sử nếu là chat nhóm
        if (msg.getOpCode() == OpCode.CHAT_GROUP) {
            saveToHistory(msg);
        }

        // 2. Gửi cho tất cả
        for (ServerHandler client : clients) {
            client.send(msg);
        }
    }

    // Gửi tin nhắn riêng
    public static boolean sendPrivate(ChatMessage msg, String receiverName, ServerHandler sender) {
        ServerHandler target = receiverName != null ? RAMStorage.onlineUsers.get(receiverName) : null;
        if (target == null) {
            for (ServerHandler client : clients) {
                if (client.getUsername() != null && client.getUsername().equals(receiverName)) {
                    target = client;
                    break;
                }
            }
        }

        if (target == null) {
            return false;
        }

        String receiverEmail = target.getUserEmail();
        target.send(msg);
        if (target != sender) {
            sender.send(msg);
        }

        // Lưu email receiver vào message để dùng nếu offline
        if (receiverEmail != null && !receiverEmail.trim().isEmpty()) {
            msg.setSenderEmail(receiverEmail);
        }

        return true;
    }

    // Gửi danh sách user online
    public static void broadcastUserList() {
        StringBuilder sb = new StringBuilder();
        for (ServerHandler client : clients) {
            if (client.getUsername() != null) {
                String ip = client.getClientIP();
                sb.append(client.getUsername()).append(":").append(ip).append(",");
            }
        }
        String content = sb.length() > 0 ? sb.substring(0, sb.length() - 1) : "";
        ChatMessage msg = new ChatMessage(OpCode.USER_LIST, "Server", null, content);

        for (ServerHandler client : clients) {
            client.send(msg);
        }
    }

    // [LOGIC LƯU TRỮ] Dùng ReentrantLock tránh pinning Virtual Threads trên JDK 21
    private static void saveToHistory(ChatMessage msg) {
        historyLock.lock();
        try {
            chatHistory.add(msg);
            if (chatHistory.size() > MAX_HISTORY) {
                chatHistory.remove(0);
            }
        } finally {
            historyLock.unlock();
        }
    }

    // [LOGIC TẢI LẠI] Gửi lịch sử cho 1 người cụ thể (dùng khi Login)
    public static void sendHistoryTo(ServerHandler client) {
        for (ChatMessage msg : chatHistory) {
            client.send(msg);
        }
    }
}
