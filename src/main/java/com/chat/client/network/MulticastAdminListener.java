package com.chat.client.network;

import com.chat.common.crypto.AdminSigningKeys;
import com.chat.common.model.ChatMessage;
import com.chat.common.protocol.AdminNotificationProtocol;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.NetworkWorker;
import com.chat.common.protocol.OpCode;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

public final class MulticastAdminListener implements AutoCloseable {
    private final AdminNotificationGate gate = new AdminNotificationGate();

    private record Session(MulticastSocket socket, Thread worker, Object dispatchMonitor) {
    }

    private Session current;

    public void start(Executor dispatcher, Consumer<ChatMessage> callback) throws IOException {
        String publicKeyFile = System.getenv("CHAT_ADMIN_PUBLIC_KEY_FILE");
        if (publicKeyFile == null || publicKeyFile.isBlank()) {
            throw new IOException("Set CHAT_ADMIN_PUBLIC_KEY_FILE to enable admin multicast");
        }
        try {
            start(AdminSigningKeys.readPublicKey(Path.of(publicKeyFile)), LanMulticast.configuredAddress(),
                    new InetSocketAddress(NetworkConstants.MULTICAST_ADDRESS, NetworkConstants.MULTICAST_PORT),
                    dispatcher, callback);
        } catch (GeneralSecurityException e) {
            throw new IOException("Invalid admin public key", e);
        }
    }

    void start(PublicKey key, Inet4Address localAddress, InetSocketAddress group, Executor dispatcher,
               Consumer<ChatMessage> callback) throws IOException {
        Objects.requireNonNull(dispatcher);
        Objects.requireNonNull(callback);
        while (true) {
            Session previous;
            synchronized (this) {
                previous = current;
                if (previous == null || !previous.worker().isAlive()) {
                    MulticastSocket socket = new MulticastSocket(group.getPort());
                    try {
                        LanMulticast.join(socket, group, localAddress);
                        Object dispatchMonitor = new Object();
                        Thread worker = Thread.ofPlatform().daemon().name("multicast-admin-listener")
                                .unstarted(() -> listen(socket, key, dispatcher, callback, dispatchMonitor));
                        current = new Session(socket, worker, dispatchMonitor);
                        worker.start();
                    } catch (IOException | RuntimeException e) {
                        socket.close();
                        throw e;
                    }
                    return;
                }

                if (!previous.socket().isClosed()) {
                    return;
                }
                if (previous.worker() == Thread.currentThread()) {
                    throw new IllegalStateException("Cannot restart a multicast listener from its own callback");
                }
            }
            NetworkWorker.awaitExit(previous.worker());
        }
    }

    private void listen(MulticastSocket socket, PublicKey key, Executor dispatcher,
                        Consumer<ChatMessage> callback, Object dispatchMonitor) {
        byte[] buffer = new byte[AdminNotificationProtocol.MAX_PACKET_BYTES + 1];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
            while (!socket.isClosed()) {
                packet.setLength(buffer.length);
                socket.receive(packet);
                long now = System.currentTimeMillis();
                var notification = AdminNotificationProtocol.verify(key, buffer, packet.getLength(), now);
                if (notification != null && gate.allowDisplay(notification, now, System.nanoTime())) {
                    dispatcher.execute(() -> {
                        synchronized (dispatchMonitor) {
                            if (!socket.isClosed()) {
                                callback.accept(new ChatMessage(OpCode.ADMIN_NOTIFICATION, "ADMIN", notification.text()));
                            }
                        }
                    });
                }
            }
        } catch (IOException | GeneralSecurityException e) {
            if (!socket.isClosed()) {
                System.err.println("Multicast Admin Listener failed: " + e.getMessage());
            }
        } finally {
            socket.close();
        }
    }

    @Override
    public void close() {
        Session stopped;
        synchronized (this) {
            stopped = current;
        }
        if (stopped == null) {
            return;
        }
        synchronized (stopped.dispatchMonitor()) {
            stopped.socket().close();
        }
        NetworkWorker.awaitExit(stopped.worker());
    }
}