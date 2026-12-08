package com.chat.client.network;

import com.chat.common.protocol.DiscoveryProtocol;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

public final class UdpDiscovery {
    public static final int REQUEST_INTERVAL_SECONDS = 5;
    private static final Duration RECEIVE_WINDOW = Duration.ofMillis(900);
    private static final long REQUEST_INTERVAL_NS = Duration.ofSeconds(REQUEST_INTERVAL_SECONDS).toNanos();
    private static final int MAX_RESULTS = 128;
    private static final UdpDiscovery DEFAULT = new UdpDiscovery(UdpDiscovery::configuredScan, System::nanoTime);

    private final Scan scan;
    private final LongSupplier clock;
    private CompletableFuture<List<Server>> lastScan;
    private long lastRequestNanos;

    @FunctionalInterface
    interface Scan {
        List<Server> run(Runnable sent) throws IOException;
    }

    UdpDiscovery(Scan scan, LongSupplier clock) {
        this.scan = scan;
        this.clock = clock;
    }

    public record Server(Inet4Address address, int port) {
        public String host() {
            return address.getHostAddress();
        }

        @Override
        public String toString() {
            return host() + ":" + port;
        }
    }

    public static CompletableFuture<List<Server>> discoverServers() {
        return DEFAULT.discover();
    }

    /** One request per five seconds and a 900 ms receive window. Results are unverified connection candidates. */
    synchronized CompletableFuture<List<Server>> discover() {
        long now = clock.getAsLong();
        if (lastScan == null || (lastScan.isDone() && now - lastRequestNanos >= REQUEST_INTERVAL_NS)) {
            lastRequestNanos = now;
            lastScan = new CompletableFuture<>();
            CompletableFuture<List<Server>> result = lastScan;
            Thread.ofVirtual().name("udp-discovery-scan").start(() -> {
                try {
                    result.complete(scan.run(this::recordSend));
                } catch (IOException | RuntimeException e) {
                    result.completeExceptionally(e);
                }
            });
        }
        return lastScan.copy();
    }

    private synchronized void recordSend() {
        lastRequestNanos = clock.getAsLong();
    }

    private static List<Server> configuredScan(Runnable sent) throws IOException {
        var localAddress = LanMulticast.configuredAddress();
        String mode = System.getenv("CHAT_DISCOVERY_MODE");
        if (mode != null && !mode.isBlank() && !mode.strip().equalsIgnoreCase("multicast")
                && !mode.strip().equalsIgnoreCase("broadcast")) {
            throw new IllegalArgumentException("CHAT_DISCOVERY_MODE must be multicast or broadcast");
        }
        boolean broadcast = mode != null && mode.strip().equalsIgnoreCase("broadcast");
        InetAddress target = broadcast ? broadcastAddress(localAddress)
                : InetAddress.getByName(NetworkConstants.DISCOVERY_MULTICAST_ADDRESS);
        return scan(localAddress, new InetSocketAddress(target, NetworkConstants.UDP_DISCOVERY_PORT), sent);
    }

    static List<Server> scan(Inet4Address localAddress, InetSocketAddress target, Runnable sent) throws IOException {
        try (MulticastSocket socket = new MulticastSocket(null)) {
            socket.bind(new InetSocketAddress(localAddress, 0));
            socket.setTimeToLive(1);
            socket.setBroadcast(true);
            if (localAddress != null) {
                socket.setNetworkInterface(NetworkInterface.getByInetAddress(localAddress));
            }

            String nonce = DiscoveryProtocol.newNonce();
            byte[] request = DiscoveryProtocol.request(nonce);
            socket.send(new DatagramPacket(request, request.length, target));
            sent.run();

            return collectResponses(socket, target.getPort(), nonce);
        }
    }

    private static InetAddress broadcastAddress(Inet4Address address) throws IOException {
        if (address != null) {
            for (InterfaceAddress bound : NetworkInterface.getByInetAddress(address).getInterfaceAddresses()) {
                if (bound.getAddress().equals(address) && bound.getBroadcast() != null) {
                    return bound.getBroadcast();
                }
            }
        }
        return InetAddress.getByName("255.255.255.255");
    }

    private static List<Server> collectResponses(MulticastSocket socket, int sourcePort, String nonce) throws IOException {
        Set<Server> servers = new LinkedHashSet<>();
        byte[] buffer = new byte[DiscoveryProtocol.MAX_PACKET_BYTES + 1];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        long deadline = System.nanoTime() + RECEIVE_WINDOW.toNanos();
        long remaining;
        while (servers.size() < MAX_RESULTS && (remaining = deadline - System.nanoTime()) > 0) {
            socket.setSoTimeout((int) Math.max(1, Duration.ofNanos(remaining).toMillis()));
            packet.setLength(buffer.length);
            try {
                socket.receive(packet);
            } catch (SocketTimeoutException e) {
                continue;
            }

            if (packet.getPort() == sourcePort && packet.getAddress() instanceof Inet4Address address
                    && packet.getLength() <= DiscoveryProtocol.MAX_PACKET_BYTES) {
                int port = DiscoveryProtocol.responsePort(buffer, packet.getLength(), nonce);
                if (port > 0) {
                    servers.add(new Server(address, port));
                }
            }
        }
        return List.copyOf(servers);
    }
}