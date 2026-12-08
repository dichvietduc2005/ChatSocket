package com.chat.server.core;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.OpCode;
import com.chat.server.config.ServerConfig;
import com.chat.server.memory.RAMStorage;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

public class ServerManager {
    // Danh sách tất cả các Client đang kết nối (TCP + SSL)
    private static final Set<ServerHandler> clients = ConcurrentHashMap.newKeySet();

    // Quản lý phòng chat an toàn luồng (phòng -> tập client trong phòng)
    private static final ConcurrentHashMap<String, Set<ServerHandler>> rooms = new ConcurrentHashMap<>();

    // Lưu lịch sử tối đa 50 tin nhắn cho mỗi phòng chat
    private static final ConcurrentHashMap<String, List<ChatMessage>> roomHistories = new ConcurrentHashMap<>();
    private static final int MAX_HISTORY = 50;
    private static final ReentrantLock historyLock = new ReentrantLock();

    // Đăng ký Client mới
    public static void addClient(ServerHandler client) {
        if (client != null) {
            clients.add(client);
        }
    }

    // Xóa Client (mặc định coi là ngắt kết nối đột ngột để tương thích ngược)
    public static void removeClient(ServerHandler client) {
        removeClient(client, true);
    }

    // Xóa Client khỏi server & phòng hiện tại; phát LEFT và cập nhật danh sách user
    public static void removeClient(ServerHandler client, boolean abruptDisconnect) {
        if (client == null) {
            return;
        }
        boolean existed = clients.remove(client);
        String room = client.getCurrentRoom();
        if (room != null) {
            leaveRoomInternal(client, room);
        }

        if (!ServerConfig.current().isLoadTest()) {
            String username = client.getUsername();
            if (existed && username != null && !username.isBlank()) {
                String reason = abruptDisconnect ? " (disconnected)" : "";
                ChatMessage leftMsg = new ChatMessage(
                        OpCode.LEFT,
                        "Server",
                        room,
                        "LEFT " + username + reason
                );
                if (room != null && rooms.containsKey(room)) {
                    for (ServerHandler member : rooms.getOrDefault(room, Collections.emptySet())) {
                        member.send(leftMsg);
                    }
                } else {
                    for (ServerHandler remaining : clients) {
                        remaining.send(leftMsg);
                    }
                }
            }
            broadcastUserList();
        }
    }

    /**
     * Tạo (nếu chưa có) và đưa client vào phòng chat mới, tự động rời phòng cũ.
     *
     * @return tên phòng đã chuẩn hóa, hoặc null nếu tên phòng không hợp lệ
     */
    public static String joinRoom(ServerHandler client, String rawRoomName) {
        if (client == null || rawRoomName == null) {
            return null;
        }
        String targetRoom = rawRoomName.trim();
        if (targetRoom.isEmpty()
                || targetRoom.length() > NetworkConstants.MAX_ROOM_NAME_LENGTH
                || targetRoom.matches(".*\\s+.*")) {
            return null;
        }

        String previousRoom = client.getCurrentRoom();
        if (previousRoom != null && !previousRoom.equals(targetRoom)) {
            leaveRoomInternal(client, previousRoom);
        }

        rooms.compute(targetRoom, (key, members) -> {
            Set<ServerHandler> set = (members != null) ? members : ConcurrentHashMap.newKeySet();
            set.add(client);
            return set;
        });
        client.setCurrentRoom(targetRoom);
        return targetRoom;
    }

    private static void leaveRoomInternal(ServerHandler client, String roomName) {
        if (roomName == null) {
            return;
        }
        rooms.computeIfPresent(roomName, (key, members) -> {
            members.remove(client);
            if (members.isEmpty() && !NetworkConstants.DEFAULT_ROOM.equals(key)) {
                roomHistories.remove(key);
                return null;
            }
            return members;
        });
    }

    // Gửi tin nhắn cho phòng hiện tại (hoặc phòng chỉ định ở receiver)
    public static void broadcast(ChatMessage msg, ServerHandler sender) {
        String targetRoom = NetworkConstants.DEFAULT_ROOM;
        if (msg != null && msg.getReceiver() != null && !msg.getReceiver().isBlank()
                && rooms.containsKey(msg.getReceiver().trim())) {
            targetRoom = msg.getReceiver().trim();
        } else if (sender != null && sender.getCurrentRoom() != null && !sender.getCurrentRoom().isBlank()) {
            targetRoom = sender.getCurrentRoom();
        }
        broadcastToRoom(targetRoom, msg, sender);
    }

    public static void broadcastToRoom(String roomName, ChatMessage msg, ServerHandler sender) {
        if (msg == null) {
            return;
        }
        String room = (roomName == null || roomName.isBlank()) ? NetworkConstants.DEFAULT_ROOM : roomName.trim();

        if (msg.getOpCode() == OpCode.CHAT_GROUP) {
            saveToHistory(room, msg);
        }

        Set<ServerHandler> members = rooms.get(room);
        if (members != null && !members.isEmpty()) {
            for (ServerHandler member : members) {
                member.send(msg);
            }
        } else if (NetworkConstants.DEFAULT_ROOM.equals(room)) {
            for (ServerHandler client : clients) {
                client.send(msg);
            }
        }
    }

    // Gửi tin nhắn riêng 1-1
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
        if (target != sender && sender != null) {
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
    private static void saveToHistory(String roomName, ChatMessage msg) {
        historyLock.lock();
        try {
            List<ChatMessage> history = roomHistories.computeIfAbsent(roomName, k -> new CopyOnWriteArrayList<>());
            history.add(msg);
            if (history.size() > MAX_HISTORY) {
                history.remove(0);
            }
        } finally {
            historyLock.unlock();
        }
    }

    // [LOGIC TẢI LẠI] Gửi lịch sử cho 1 người cụ thể (dùng khi Login hoặc JOIN phòng)
    public static void sendHistoryTo(ServerHandler client) {
        if (client == null) {
            return;
        }
        String room = client.getCurrentRoom() != null ? client.getCurrentRoom() : NetworkConstants.DEFAULT_ROOM;
        sendHistoryTo(client, room);
    }

    public static void sendHistoryTo(ServerHandler client, String roomName) {
        if (client == null) {
            return;
        }
        String room = (roomName == null || roomName.isBlank()) ? NetworkConstants.DEFAULT_ROOM : roomName.trim();
        List<ChatMessage> history = roomHistories.get(room);
        if (history == null) {
            return;
        }
        for (ChatMessage msg : history) {
            client.send(msg);
        }
    }

    public static Set<String> getRoomNames() {
        return Collections.unmodifiableSet(rooms.keySet());
    }

    public static Set<ServerHandler> getRoomMembers(String roomName) {
        if (roomName == null) {
            return Collections.emptySet();
        }
        Set<ServerHandler> members = rooms.get(roomName.trim());
        return members == null ? Collections.emptySet() : Collections.unmodifiableSet(members);
    }

    public static int getClientCount() {
        return clients.size();
    }

    public static void resetState() {
        for (ServerHandler client : List.copyOf(clients)) {
            client.forceCloseQuietly();
        }
        clients.clear();
        rooms.clear();
        roomHistories.clear();
        RAMStorage.onlineUsers.clear();
    }
}
