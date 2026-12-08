package com.chat.server.network;

import com.chat.common.protocol.DiscoveryProtocol;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;
import com.chat.common.protocol.NetworkWorker;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

public final class UdpDiscoveryServer implements AutoCloseable {
    private static final int MAX_PENDING_REPLIES = 128;

    private final int chatPort;
    private final Inet4Address localAddress;
    private final int discoveryPort;
    private MulticastSocket socket;
    private ScheduledExecutorService replies;
    private Thread worker;

    public UdpDiscoveryServer(int chatPort, Inet4Address localAddress) {
        this(chatPort, localAddress, NetworkConstants.UDP_DISCOVERY_PORT);
    }

    public UdpDiscoveryServer(int chatPort, Inet4Address localAddress, int discoveryPort) {
        if (chatPort < 1 || chatPort > 65535) {
            throw new IllegalArgumentException("Discovery requires the bound chat port");
        }
        this.chatPort = chatPort;
        this.localAddress = localAddress;
        this.discoveryPort = discoveryPort > 0 ? discoveryPort : NetworkConstants.UDP_DISCOVERY_PORT;
    }

    public synchronized void start() throws IOException {
        if (socket != null && !socket.isClosed()) {
            return;
        }
        close();

        var group = new InetSocketAddress(NetworkConstants.DISCOVERY_MULTICAST_ADDRESS, discoveryPort);
        MulticastSocket listener = new MulticastSocket(null);
        try {
            listener.setReuseAddress(false);
            listener.bind(new InetSocketAddress(group.getPort()));
            try {
                LanMulticast.join(listener, group, localAddress);
            } catch (IOException e) {
                if (localAddress != null) {
                    throw e;
                }
                System.err.println("Discovery multicast unavailable; listening for broadcast: " + e.getMessage());
            }
            var scheduler = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("udp-discovery-replies").factory());
            socket = listener;
            replies = scheduler;
            worker = Thread.ofPlatform().daemon().name("udp-discovery-listener")
                    .unstarted(() -> listen(listener, scheduler));
            worker.start();
        } catch (IOException | RuntimeException e) {
            listener.close();
            close();
            throw e;
        }
        System.out.printf("UDP Discovery Server started on %s:%d%n",
                NetworkConstants.DISCOVERY_MULTICAST_ADDRESS, discoveryPort);
    }

    private void listen(MulticastSocket listener, ScheduledExecutorService scheduler) {
        Set<InetSocketAddress> pending = ConcurrentHashMap.newKeySet();
        var limiter = new DiscoveryRateLimiter();
        byte[] buffer = new byte[DiscoveryProtocol.MAX_PACKET_BYTES + 1];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        try {
            while (!listener.isClosed()) {
                packet.setLength(buffer.length);
                listener.receive(packet);
                if (packet.getLength() > DiscoveryProtocol.MAX_PACKET_BYTES) {
                    continue;
                }
                String nonce = DiscoveryProtocol.requestNonce(buffer, packet.getLength());
                if (nonce == null || !limiter.allow(packet.getAddress(), System.nanoTime())) {
                    continue;
                }

                var destination = new InetSocketAddress(packet.getAddress(), packet.getPort());
                if (pending.size() < MAX_PENDING_REPLIES && pending.add(destination)) {
                    scheduler.schedule(() -> reply(listener, pending, destination, nonce),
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
        }
    }

    private void reply(MulticastSocket listener, Set<InetSocketAddress> pending, InetSocketAddress destination,
                       String nonce) {
        try {
            byte[] response = DiscoveryProtocol.response(chatPort, nonce);
            listener.send(new DatagramPacket(response, response.length, destination));
        } catch (IOException e) {
            if (!listener.isClosed()) {
                System.err.println("Failed to reply to discovery request: " + e.getMessage());
            }
        } finally {
            pending.remove(destination);
        }
    }

    @Override
    public synchronized void close() {
        if (socket != null) {
            socket.close();
            replies.shutdownNow();
            NetworkWorker.awaitExit(worker);
            replies.close();
            socket = null;
            replies = null;
            worker = null;
        }
    }
}
