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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

public final class UdpDiscovery {
    public static final int REQUEST_INTERVAL_SECONDS = 5;
    private static final Duration RECEIVE_WINDOW = Duration.ofMillis(900);
    private static final long REQUEST_INTERVAL_NS = Duration.ofSeconds(REQUEST_INTERVAL_SECONDS).toNanos();
    private static final int MAX_RESULTS = 128;
    private static final List<String> VIRTUAL_INTERFACE_MARKERS = List.of(
            "vmware", "vmnet", "virtualbox", "vbox", "hyper-v", "vethernet",
            "wsl", "docker", "tailscale", "zerotier", "tap", "tun"
    );
    private static final UdpDiscovery DEFAULT = new UdpDiscovery(UdpDiscovery::configuredScan, System::nanoTime);

    enum DiscoveryMode {
        AUTO, MULTICAST, BROADCAST
    }

    record InterfaceTarget(Inet4Address localAddress, List<InetSocketAddress> targets, int priority) {
    }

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

    static DiscoveryMode parseMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return DiscoveryMode.AUTO;
        }
        return switch (raw.strip().toLowerCase(Locale.ROOT)) {
            case "auto" -> DiscoveryMode.AUTO;
            case "multicast" -> DiscoveryMode.MULTICAST;
            case "broadcast" -> DiscoveryMode.BROADCAST;
            default -> throw new IllegalArgumentException("CHAT_DISCOVERY_MODE must be auto, multicast, or broadcast");
        };
    }

    static List<InterfaceTarget> resolveTargets(Inet4Address configuredAddress, DiscoveryMode mode, int port)
            throws IOException {
        InetAddress multicastAddr = InetAddress.getByName(NetworkConstants.DISCOVERY_MULTICAST_ADDRESS);
        if (configuredAddress != null) {
            Set<InetSocketAddress> targets = new LinkedHashSet<>();
            if (mode != DiscoveryMode.BROADCAST) {
                targets.add(new InetSocketAddress(multicastAddr, port));
            }
            if (mode != DiscoveryMode.MULTICAST) {
                targets.add(new InetSocketAddress(broadcastAddress(configuredAddress), port));
            }
            return List.of(new InterfaceTarget(configuredAddress, List.copyOf(targets), 0));
        }

        List<InterfaceTarget> resolved = new ArrayList<>();
        InetAddress limitedBroadcast = InetAddress.getByName("255.255.255.255");
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nic.isUp()) {
                continue;
            }
            boolean supportsMulticast = nic.supportsMulticast();
            boolean virtualNic = isVirtualInterface(nic);
            for (InterfaceAddress binding : nic.getInterfaceAddresses()) {
                if (!(binding.getAddress() instanceof Inet4Address ipv4) || ipv4.isLinkLocalAddress()) {
                    continue;
                }
                int priority = ipv4.isLoopbackAddress() ? 2 : (virtualNic ? 1 : 0);
                Set<InetSocketAddress> targets = new LinkedHashSet<>();
                if (mode != DiscoveryMode.BROADCAST && supportsMulticast) {
                    targets.add(new InetSocketAddress(multicastAddr, port));
                }
                if (mode != DiscoveryMode.MULTICAST) {
                    if (binding.getBroadcast() != null) {
                        targets.add(new InetSocketAddress(binding.getBroadcast(), port));
                    } else if (!ipv4.isLoopbackAddress()) {
                        targets.add(new InetSocketAddress(limitedBroadcast, port));
                    }
                }
                if (!targets.isEmpty()) {
                    resolved.add(new InterfaceTarget(ipv4, List.copyOf(targets), priority));
                }
            }
        }
        resolved.sort(Comparator.comparingInt(InterfaceTarget::priority));
        if (!resolved.isEmpty()) {
            return List.copyOf(resolved);
        }

        Set<InetSocketAddress> fallbackTargets = new LinkedHashSet<>();
        if (mode != DiscoveryMode.BROADCAST) {
            fallbackTargets.add(new InetSocketAddress(multicastAddr, port));
        }
        if (mode != DiscoveryMode.MULTICAST) {
            fallbackTargets.add(new InetSocketAddress(limitedBroadcast, port));
        }
        return List.of(new InterfaceTarget(null, List.copyOf(fallbackTargets), 3));
    }

    private static boolean isVirtualInterface(NetworkInterface nic) {
        if (nic.isVirtual()) {
            return true;
        }
        String combined = (nic.getName() + " " + nic.getDisplayName()).toLowerCase(Locale.ROOT);
        for (String marker : VIRTUAL_INTERFACE_MARKERS) {
            if (combined.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static List<Server> configuredScan(Runnable sent) throws IOException {
        DiscoveryMode mode = parseMode(System.getenv("CHAT_DISCOVERY_MODE"));
        List<InterfaceTarget> plans = resolveTargets(
                LanMulticast.configuredAddress(), mode, NetworkConstants.UDP_DISCOVERY_PORT);
        return scanAll(plans, NetworkConstants.UDP_DISCOVERY_PORT, sent);
    }

    static List<Server> scan(Inet4Address localAddress, InetSocketAddress target, Runnable sent) throws IOException {
        return scanTargets(localAddress, List.of(target), target.getPort(), sent);
    }

    static List<Server> scanTargets(Inet4Address localAddress, List<InetSocketAddress> targets, int sourcePort,
                                    Runnable sent) throws IOException {
        try (MulticastSocket socket = new MulticastSocket(null)) {
            socket.bind(new InetSocketAddress(localAddress, 0));
            socket.setTimeToLive(1);
            socket.setBroadcast(true);
            if (localAddress != null) {
                NetworkInterface nic = NetworkInterface.getByInetAddress(localAddress);
                if (nic != null && nic.supportsMulticast()) {
                    socket.setNetworkInterface(nic);
                }
            }

            String nonce = DiscoveryProtocol.newNonce();
            byte[] request = DiscoveryProtocol.request(nonce);
            int sentCount = 0;
            IOException lastError = null;
            for (InetSocketAddress target : targets) {
                try {
                    socket.send(new DatagramPacket(request, request.length, target));
                    sentCount++;
                } catch (IOException e) {
                    lastError = e;
                }
            }
            if (sentCount == 0) {
                throw lastError != null ? lastError : new IOException("No discovery targets could be reached");
            }
            sent.run();

            return collectResponses(socket, sourcePort, nonce);
        }
    }

    static List<Server> scanAll(List<InterfaceTarget> plans, int sourcePort, Runnable sent) throws IOException {
        if (plans.isEmpty()) {
            return List.of();
        }
        if (plans.size() == 1) {
            InterfaceTarget single = plans.getFirst();
            return scanTargets(single.localAddress(), single.targets(), sourcePort, sent);
        }

        AtomicBoolean notified = new AtomicBoolean();
        Runnable onceSent = () -> {
            if (notified.compareAndSet(false, true)) {
                sent.run();
            }
        };

        Set<Server> merged = new LinkedHashSet<>();
        int succeeded = 0;
        IOException firstIo = null;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<Server>>> futures = new ArrayList<>(plans.size());
            for (InterfaceTarget plan : plans) {
                futures.add(executor.submit(() -> scanTargets(plan.localAddress(), plan.targets(), sourcePort, onceSent)));
            }
            for (Future<List<Server>> future : futures) {
                try {
                    List<Server> found = future.get();
                    succeeded++;
                    for (Server server : found) {
                        if (merged.size() >= MAX_RESULTS) {
                            break;
                        }
                        merged.add(server);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Discovery scan interrupted", e);
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException ioe) {
                        if (firstIo == null) {
                            firstIo = ioe;
                        }
                    } else if (cause instanceof RuntimeException re) {
                        throw re;
                    } else if (cause instanceof Error err) {
                        throw err;
                    } else {
                        if (firstIo == null) {
                            firstIo = new IOException(cause);
                        }
                    }
                }
            }
        }
        if (succeeded == 0 && firstIo != null) {
            throw firstIo;
        }
        return List.copyOf(merged);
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