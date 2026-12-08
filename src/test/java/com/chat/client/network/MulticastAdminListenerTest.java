package com.chat.client.network;

import com.chat.common.crypto.AdminSigningKeys;
import com.chat.common.protocol.AdminNotificationProtocol;
import com.chat.common.protocol.NetworkConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.security.KeyPairGenerator;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MulticastAdminListenerTest {
    @Test
    @Timeout(15)
    void listenerRestartKeepsReplayProtectionAndDiscardsQueuedCallbacks() throws Exception {
        var adapter = TestLan.adapter();
        int port;
        try (var unused = new DatagramSocket(0)) {
            port = unused.getLocalPort();
        }
        var group = new InetSocketAddress(NetworkConstants.MULTICAST_ADDRESS, port);
        var key = KeyPairGenerator.getInstance(AdminSigningKeys.ALGORITHM).generateKeyPair();
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var received = new AtomicInteger();

        try (var listener = new MulticastAdminListener(); var sender = new MulticastSocket()) {
            sender.setNetworkInterface(NetworkInterface.getByInetAddress(adapter.address()));
            listener.start(key.getPublic(), adapter.address(), group, dispatch::add, notice -> received.incrementAndGet());
            byte[] original = AdminNotificationProtocol.sign(key.getPrivate(), "Thông báo đã ký");
            sender.send(new DatagramPacket(original, original.length, group));
            Runnable oldCallback = dispatch.poll(3, TimeUnit.SECONDS);
            assertNotNull(oldCallback);

            try (var racers = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = racers.submit(listener::close);
                var second = racers.submit(listener::close);
                first.get(3, TimeUnit.SECONDS);
                second.get(3, TimeUnit.SECONDS);
            }
            listener.start(key.getPublic(), adapter.address(), group, dispatch::add, notice -> received.incrementAndGet());
            oldCallback.run();
            assertEquals(0, received.get());

            Thread.sleep(1100);
            sender.send(new DatagramPacket(original, original.length, group));
            assertNull(dispatch.poll(300, TimeUnit.MILLISECONDS));
            byte[] next = AdminNotificationProtocol.sign(key.getPrivate(), "Thông báo mới");
            sender.send(new DatagramPacket(next, next.length, group));
            Runnable newCallback = dispatch.poll(3, TimeUnit.SECONDS);
            assertNotNull(newCallback);
            newCallback.run();
            assertEquals(1, received.get());
        }
    }
}