package com.chat.server.network;

import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public class UdpDiscoveryServer {
    private static final byte[] REQUEST = NetworkConstants.DISCOVERY_REQUEST.getBytes(StandardCharsets.UTF_8);
    private static final int MAX_PENDING_REPLIES = 128;

    private final byte[] response;
    private MulticastSocket socket;
    private ScheduledExecutorService replies;

    public UdpDiscoveryServer() {
        this(NetworkConstants.TCP_SSL_PORT);
    }

    public UdpDiscoveryServer(int chatPort) {
        if (chatPort < 1 || chatPort > 65535) {
            throw new IllegalArgumentException("Discovery requires the bound chat port");
        }
        response = (NetworkConstants.DISCOVERY_RESPONSE + " " + chatPort).getBytes(StandardCharsets.UTF_8);
    }

    public synchronized void start() {
        if (socket != null) {
            return;
        }

        MulticastSocket listener = null;
        try {
            var localAddress = LanMulticast.configuredAddress();
            var group = new InetSocketAddress(NetworkConstants.DISCOVERY_MULTICAST_ADDRESS,
                    NetworkConstants.UDP_DISCOVERY_PORT);
            listener = new MulticastSocket(group.getPort());
            try {
                LanMulticast.join(listener, group, localAddress);
            } catch (IOException e) {
                System.err.println("Discovery multicast unavailable; listening for broadcast: " + e.getMessage());
            }

            socket = listener;
            replies = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("udp-discovery-replies").factory());
            MulticastSocket activeSocket = socket;
            ScheduledExecutorService activeReplies = replies;
            Thread.ofPlatform().daemon().name("udp-discovery-listener")
                    .start(() -> listen(activeSocket, activeReplies));
            System.out.printf("UDP Discovery Server started on %s:%d%n",
                    NetworkConstants.DISCOVERY_MULTICAST_ADDRESS, NetworkConstants.UDP_DISCOVERY_PORT);
        } catch (IOException e) {
            if (listener != null) {
                listener.close();
            }
            System.err.println("Failed to start UDP Discovery Server: " + e.getMessage());
        }
    }

    private void listen(MulticastSocket listener, ScheduledExecutorService scheduler) {
        Set<InetSocketAddress> pending = ConcurrentHashMap.newKeySet();
        byte[] buffer = new byte[REQUEST.length + 1];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
            while (!listener.isClosed()) {
                packet.setLength(buffer.length);
                listener.receive(packet);
                if (packet.getLength() != REQUEST.length
                        || !Arrays.equals(REQUEST, 0, REQUEST.length, buffer, 0, REQUEST.length)) {
                    continue;
                }

                var destination = new InetSocketAddress(packet.getAddress(), packet.getPort());
                if (pending.size() < MAX_PENDING_REPLIES && pending.add(destination)) {
                    scheduler.schedule(() -> reply(listener, pending, destination),
                            ThreadLocalRandom.current().nextInt(301), TimeUnit.MILLISECONDS);
                }
            }
        } catch (IOException | RejectedExecutionException e) {
            if (!listener.isClosed()) {
                System.err.println("UDP Discovery Server failed: " + e.getMessage());
            }
        } finally {
            listener.close();
            scheduler.shutdownNow();
            synchronized (this) {
                if (socket == listener) {
                    socket = null;
                    replies = null;
                }
            }
        }
    }

    private void reply(MulticastSocket listener, Set<InetSocketAddress> pending, InetSocketAddress destination) {
        try {
            listener.send(new DatagramPacket(response, response.length, destination));
        } catch (IOException e) {
            if (!listener.isClosed()) {
                System.err.println("Failed to reply to discovery request: " + e.getMessage());
            }
        } finally {
            pending.remove(destination);
        }
    }

    public synchronized void stop() {
        if (socket != null) {
            socket.close();
            replies.shutdownNow();
            socket = null;
            replies = null;
        }
    }
}