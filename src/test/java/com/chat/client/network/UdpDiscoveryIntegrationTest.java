package com.chat.client.network;

import com.chat.common.protocol.DiscoveryProtocol;
import com.chat.common.protocol.NetworkConstants;
import com.chat.server.network.UdpDiscoveryServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class UdpDiscoveryIntegrationTest {
    @Test
    @Timeout(15)
    void discoversActualTlsPortViaMulticastAndBroadcastAfterConcurrentRestart() throws Exception {
        var adapter = TestLan.adapter();
        try (var server = new UdpDiscoveryServer(18443, adapter.address());
             var racers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.start();
            server.start();
            var closing = racers.submit(server::close);
            var starting = racers.submit(() -> {
                server.start();
                return null;
            });
            closing.get(3, TimeUnit.SECONDS);
            starting.get(3, TimeUnit.SECONDS);
            server.start();

            var multicast = InetAddress.getByName(NetworkConstants.DISCOVERY_MULTICAST_ADDRESS);
            for (var destination : List.of(multicast, adapter.broadcast())) {
                var found = UdpDiscovery.scan(adapter.address(),
                        new InetSocketAddress(destination, NetworkConstants.UDP_DISCOVERY_PORT), () -> {});
                assertEquals(List.of(new UdpDiscovery.Server(adapter.address(), 18443)), found);
            }
        }
    }

    @Test
    @Timeout(10)
    void rejectsStaleMalformedAndDuplicateResponsesWithoutAutoTrustingCandidates() throws Exception {
        Inet4Address local = (Inet4Address) InetAddress.getByName("127.0.0.1");
        try (var mockServer = new DatagramSocket(new InetSocketAddress(local, 0));
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            mockServer.setSoTimeout(3000);
            var responder = workers.submit(() -> {
                DatagramPacket request = new DatagramPacket(new byte[60], 60);
                mockServer.receive(request);
                String nonce = DiscoveryProtocol.requestNonce(request.getData(), request.getLength());
                assertNotNull(nonce);
                send(mockServer, request, "I_AM_SERVER".getBytes(StandardCharsets.US_ASCII));
                send(mockServer, request, "SERVICE chat 8889".getBytes(StandardCharsets.US_ASCII));
                send(mockServer, request, DiscoveryProtocol.response(8889, "0".repeat(32)));
                send(mockServer, request, DiscoveryProtocol.response(0, nonce));
                send(mockServer, request, DiscoveryProtocol.response(65536, nonce));
                send(mockServer, request, DiscoveryProtocol.response(18443, nonce));
                send(mockServer, request, DiscoveryProtocol.response(18443, nonce));
                send(mockServer, request, DiscoveryProtocol.response(19443, nonce));
                return null;
            });
            var candidates = UdpDiscovery.scan(local, (InetSocketAddress) mockServer.getLocalSocketAddress(), () -> {});
            responder.get(3, TimeUnit.SECONDS);
            assertEquals(2, candidates.size());
            assertEquals(List.of(18443, 19443), candidates.stream().map(UdpDiscovery.Server::port).sorted().toList());
        }
    }

    @Test
    @Timeout(10)
    void serverLimitsParallelRequestsAndRecoversAfterBurst() throws Exception {
        var adapter = TestLan.adapter();
        var endpoint = new InetSocketAddress(adapter.address(), NetworkConstants.UDP_DISCOVERY_PORT);
        try (var server = new UdpDiscoveryServer(18443, adapter.address());
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.start();
            try (var oldClient = new DatagramSocket(new InetSocketAddress(adapter.address(), 0))) {
                oldClient.setSoTimeout(350);
                byte[] legacy = "WHERE_IS_SERVER?".getBytes(StandardCharsets.US_ASCII);
                oldClient.send(new DatagramPacket(legacy, legacy.length, endpoint));
                assertThrows(SocketTimeoutException.class,
                        () -> oldClient.receive(new DatagramPacket(new byte[60], 60)));
            }
            var ready = new CountDownLatch(24);
            var fire = new CountDownLatch(1);
            var requests = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 24; i++) {
                requests.add(workers.submit(() -> {
                    try (var socket = new DatagramSocket(new InetSocketAddress(adapter.address(), 0))) {
                        socket.setSoTimeout(750);
                        ready.countDown();
                        if (!fire.await(2, TimeUnit.SECONDS)) {
                            return false;
                        }
                        String nonce = DiscoveryProtocol.newNonce();
                        byte[] query = DiscoveryProtocol.request(nonce);
                        socket.send(new DatagramPacket(query, query.length, endpoint));
                        var reply = new DatagramPacket(new byte[60], 60);
                        socket.receive(reply);
                        assertEquals(18443, DiscoveryProtocol.responsePort(reply.getData(), reply.getLength(), nonce));
                        return true;
                    } catch (SocketTimeoutException e) {
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            fire.countDown();
            int responses = 0;
            for (var request : requests) {
                if (request.get(3, TimeUnit.SECONDS)) {
                    responses++;
                }
            }
            assertTrue(responses > 0 && responses <= 8, "Responses in one window: " + responses);
            Thread.sleep(1050);
            assertEquals(18443, UdpDiscovery.scan(adapter.address(), endpoint, () -> {}).getFirst().port());
        }
    }

    @Test
    void suppressesRepeatSendsUntilFiveSecondsAfterActualSend() throws Exception {
        var now = new AtomicLong();
        var count = new AtomicInteger();
        var discovery = new UdpDiscovery(sent -> {
            count.incrementAndGet();
            now.addAndGet(Duration.ofMillis(10).toNanos());
            sent.run();
            return List.of();
        }, now::get);

        discovery.discover().get(2, TimeUnit.SECONDS);
        now.addAndGet(Duration.ofSeconds(5).toNanos() - 1);
        discovery.discover().get(2, TimeUnit.SECONDS);
        assertEquals(1, count.get());
        now.incrementAndGet();
        discovery.discover().get(2, TimeUnit.SECONDS);
        assertEquals(2, count.get());
    }

    @Test
    void parsesDiscoveryModesAndRejectsUnknownMode() {
        assertEquals(UdpDiscovery.DiscoveryMode.AUTO, UdpDiscovery.parseMode(null));
        assertEquals(UdpDiscovery.DiscoveryMode.AUTO, UdpDiscovery.parseMode("  "));
        assertEquals(UdpDiscovery.DiscoveryMode.AUTO, UdpDiscovery.parseMode("AUTO"));
        assertEquals(UdpDiscovery.DiscoveryMode.MULTICAST, UdpDiscovery.parseMode("multicast"));
        assertEquals(UdpDiscovery.DiscoveryMode.BROADCAST, UdpDiscovery.parseMode(" Broadcast "));
        assertThrows(IllegalArgumentException.class, () -> UdpDiscovery.parseMode("invalid"));
    }

    @Test
    void resolveTargetsSkipsLinkLocalAndPrioritizesPhysicalInterfaces() throws Exception {
        List<UdpDiscovery.InterfaceTarget> plans = UdpDiscovery.resolveTargets(
                null, UdpDiscovery.DiscoveryMode.AUTO, NetworkConstants.UDP_DISCOVERY_PORT);
        assertFalse(plans.isEmpty());
        int prevPriority = -1;
        for (UdpDiscovery.InterfaceTarget plan : plans) {
            if (plan.localAddress() != null) {
                assertFalse(plan.localAddress().isLinkLocalAddress());
            }
            assertFalse(plan.targets().isEmpty());
            assertTrue(plan.priority() >= prevPriority);
            prevPriority = plan.priority();
        }
    }

    @Test
    @Timeout(10)
    void autoModeScansMulticastAndBroadcastAndDeduplicatesServer() throws Exception {
        var adapter = TestLan.adapter();
        try (var server = new UdpDiscoveryServer(18443, adapter.address())) {
            server.start();
            var plans = UdpDiscovery.resolveTargets(
                    adapter.address(), UdpDiscovery.DiscoveryMode.AUTO, NetworkConstants.UDP_DISCOVERY_PORT);
            assertEquals(1, plans.size());
            assertEquals(2, plans.getFirst().targets().size());
            var found = UdpDiscovery.scanAll(plans, NetworkConstants.UDP_DISCOVERY_PORT, () -> {});
            assertEquals(List.of(new UdpDiscovery.Server(adapter.address(), 18443)), found);
        }
    }

    @Test
    @Timeout(10)
    void scanAllContinuesWhenOneInterfaceFails() throws Exception {
        Inet4Address local = (Inet4Address) InetAddress.getByName("127.0.0.1");
        Inet4Address unbindable = (Inet4Address) InetAddress.getByAddress(new byte[]{(byte) 203, 0, 113, 1});
        try (var mockServer = new DatagramSocket(new InetSocketAddress(local, 0));
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            mockServer.setSoTimeout(3000);
            var responder = workers.submit(() -> {
                DatagramPacket request = new DatagramPacket(new byte[60], 60);
                mockServer.receive(request);
                String nonce = DiscoveryProtocol.requestNonce(request.getData(), request.getLength());
                assertNotNull(nonce);
                send(mockServer, request, DiscoveryProtocol.response(18443, nonce));
                return null;
            });
            var failingPlan = new UdpDiscovery.InterfaceTarget(
                    unbindable, List.of((InetSocketAddress) mockServer.getLocalSocketAddress()), 0);
            var validPlan = new UdpDiscovery.InterfaceTarget(
                    local, List.of((InetSocketAddress) mockServer.getLocalSocketAddress()), 1);
            var sentCalls = new AtomicInteger();
            var found = UdpDiscovery.scanAll(
                    List.of(failingPlan, validPlan),
                    mockServer.getLocalPort(),
                    sentCalls::incrementAndGet);
            responder.get(3, TimeUnit.SECONDS);
            assertEquals(1, sentCalls.get());
            assertEquals(List.of(new UdpDiscovery.Server(local, 18443)), found);
        }
    }

    private void send(DatagramSocket socket, DatagramPacket to, byte[] data) throws Exception {
        socket.send(new DatagramPacket(data, data.length, to.getSocketAddress()));
    }
}