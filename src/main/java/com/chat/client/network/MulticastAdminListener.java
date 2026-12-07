package com.chat.client.network;

import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.AdminNotificationProtocol;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.OpCode;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.util.Objects;
import java.util.function.Consumer;

public class MulticastAdminListener {
    private MulticastSocket socket;

    /** The callback runs on the receiver thread. UI callers dispatch to JavaFX. */
    public synchronized void start(Consumer<ChatMessage> callback) throws IOException {
        Objects.requireNonNull(callback);
        if (socket != null) {
            return;
        }

        AdminNotificationProtocol.Receiver receiver;
        try {
            receiver = new AdminNotificationProtocol.Receiver(AdminNotificationProtocol.configuredKey());
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }

        var address = LanMulticast.configuredAddress();
        var group = new InetSocketAddress(NetworkConstants.MULTICAST_ADDRESS, NetworkConstants.MULTICAST_PORT);
        MulticastSocket listener = new MulticastSocket(NetworkConstants.MULTICAST_PORT);
        try {
            LanMulticast.join(listener, group, address);
        } catch (IOException | RuntimeException e) {
            listener.close();
            throw e;
        }

        socket = listener;
        Thread.ofPlatform().daemon().name("multicast-admin-listener")
                .start(() -> listen(listener, receiver, callback));
    }

    private void listen(MulticastSocket listener, AdminNotificationProtocol.Receiver receiver,
                        Consumer<ChatMessage> callback) {
        // The extra byte lets the receiver reject an oversized datagram even when truncated.
        byte[] buffer = new byte[AdminNotificationProtocol.MAX_PACKET_BYTES + 1];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
            while (!listener.isClosed()) {
                packet.setLength(buffer.length);
                listener.receive(packet);
                String message = receiver.receive(buffer, packet.getLength(),
                        System.currentTimeMillis(), System.nanoTime());
                if (message != null && !listener.isClosed()) {
                    callback.accept(new ChatMessage(OpCode.ADMIN_NOTIFICATION, "ADMIN", message));
                }
            }
        } catch (IOException e) {
            if (!listener.isClosed()) {
                System.err.println("Multicast Admin Listener failed: " + e.getMessage());
            }
        } finally {
            listener.close();
            synchronized (this) {
                if (socket == listener) {
                    socket = null;
                }
            }
        }
    }

    public synchronized void stop() {
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }
}