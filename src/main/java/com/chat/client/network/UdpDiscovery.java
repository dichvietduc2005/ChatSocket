package com.chat.client.network;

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
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public final class UdpDiscovery {
    public static final int REQUEST_INTERVAL_SECONDS = 5;

    private static final long RECEIVE_WINDOW_NS = TimeUnit.MILLISECONDS.toNanos(900);
    private static final long REQUEST_INTERVAL_NS = TimeUnit.SECONDS.toNanos(REQUEST_INTERVAL_SECONDS);
    private static final Pattern RESPONSE = Pattern.compile(NetworkConstants.DISCOVERY_RESPONSE + " ([0-9]{1,5})");

    private static CompletableFuture<List<Server>> lastScan;
    private static long lastRequestNanos;

    private UdpDiscovery() {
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

    /** Calls made during the cooldown share the previous scan and send no extra packets. */
    public static synchronized CompletableFuture<List<Server>> discoverServers() {
        if (lastScan == null || (lastScan.isDone() && System.nanoTime() - lastRequestNanos >= REQUEST_INTERVAL_NS)) {
            lastRequestNanos = System.nanoTime();
            lastScan = CompletableFuture.supplyAsync(UdpDiscovery::scan);
        }
        return lastScan.copy();
    }

    public static CompletableFuture<String> discoverServer() {
        return discoverServers().thenApply(servers -> servers.isEmpty() ? null : servers.getFirst().toString());
    }

    public static CompletableFuture<String> discoverServer(int timeoutMs) {
        return discoverServer().completeOnTimeout(null, timeoutMs, TimeUnit.MILLISECONDS);
    }

    private static List<Server> scan() {
        Set<Server> servers = new LinkedHashSet<>();
        try (MulticastSocket socket = new MulticastSocket(null)) {
            var localAddress = LanMulticast.configuredAddress();
            NetworkInterface network = localAddress == null ? null : NetworkInterface.getByInetAddress(localAddress);
            socket.bind(new InetSocketAddress(localAddress, 0));
            socket.setTimeToLive(1);
            socket.setBroadcast(true);
            if (network != null) {
                socket.setNetworkInterface(network);
            }

            InetAddress target = targetAddress(localAddress, network);
            byte[] request = NetworkConstants.DISCOVERY_REQUEST.getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(request, request.length, target, NetworkConstants.UDP_DISCOVERY_PORT));
            long sentAt = System.nanoTime();
            synchronized (UdpDiscovery.class) {
                lastRequestNanos = sentAt;
            }

            collectResponses(socket, servers, sentAt + RECEIVE_WINDOW_NS);
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("UDP Discovery failed: " + e.getMessage());
        }
        return List.copyOf(servers);
    }

    private static InetAddress targetAddress(Inet4Address localAddress, NetworkInterface network) throws IOException {
        String mode = System.getenv("CHAT_DISCOVERY_MODE");
        if (mode == null || mode.isBlank() || mode.strip().equalsIgnoreCase("multicast")) {
            return InetAddress.getByName(NetworkConstants.DISCOVERY_MULTICAST_ADDRESS);
        }
        if (!mode.strip().equalsIgnoreCase("broadcast")) {
            throw new IllegalArgumentException("CHAT_DISCOVERY_MODE must be multicast or broadcast");
        }
        if (network != null) {
            for (InterfaceAddress address : network.getInterfaceAddresses()) {
                if (address.getAddress().equals(localAddress) && address.getBroadcast() != null) {
                    return address.getBroadcast();
                }
            }
        }
        return InetAddress.getByName("255.255.255.255");
    }

    private static void collectResponses(MulticastSocket socket, Set<Server> servers, long deadline)
            throws IOException {
        byte[] buffer = new byte[NetworkConstants.DISCOVERY_RESPONSE.length() + 7];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        long remainingNanos;
        while ((remainingNanos = deadline - System.nanoTime()) > 0) {
            socket.setSoTimeout((int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            packet.setLength(buffer.length);
            try {
                socket.receive(packet);
            } catch (SocketTimeoutException e) {
                continue;
            }

            if (packet.getPort() == NetworkConstants.UDP_DISCOVERY_PORT
                    && packet.getAddress() instanceof Inet4Address address) {
                var matcher = RESPONSE.matcher(new String(buffer, 0, packet.getLength(), StandardCharsets.UTF_8));
                if (matcher.matches()) {
                    int port = Integer.parseInt(matcher.group(1));
                    if (port > 0 && port <= 65535) {
                        servers.add(new Server(address, port));
                    }
                }
            }
        }
    }
}