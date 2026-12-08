package com.chat.server.network;

import com.chat.common.protocol.AdminNotificationProtocol;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.util.Objects;

public final class MulticastAdminServer implements AutoCloseable {
    private final PrivateKey signingKey;
    private final int ttl;
    private final String multicastAddress;
    private final int multicastPort;
    private MulticastSocket socket;
    private InetAddress multicastGroup;

    public MulticastAdminServer(PrivateKey signingKey, int ttl) {
        this(signingKey, ttl, NetworkConstants.MULTICAST_ADDRESS, NetworkConstants.MULTICAST_PORT);
    }

    public MulticastAdminServer(PrivateKey signingKey, int ttl, String multicastAddress, int multicastPort) {
        this.signingKey = Objects.requireNonNull(signingKey);
        if (ttl != 1 && ttl != 4) {
            throw new IllegalArgumentException("CHAT_ADMIN_MULTICAST_TTL must be 1 or 4");
        }
        this.ttl = ttl;
        this.multicastAddress = (multicastAddress == null || multicastAddress.isBlank())
                ? NetworkConstants.MULTICAST_ADDRESS
                : multicastAddress.trim();
        this.multicastPort = multicastPort > 0 ? multicastPort : NetworkConstants.MULTICAST_PORT;
    }

    public synchronized void start() throws IOException {
        if (socket != null) {
            return;
        }

        var address = LanMulticast.configuredAddress();
        multicastGroup = InetAddress.getByName(multicastAddress);
        MulticastSocket sender = new MulticastSocket();
        try {
            sender.setTimeToLive(ttl);
            if (address != null) {
                sender.setNetworkInterface(NetworkInterface.getByInetAddress(address));
            }
            socket = sender;
        } catch (IOException | RuntimeException e) {
            sender.close();
            throw e;
        }
        System.out.printf("Multicast Admin Server started on %s:%d (TTL=%d)%n",
                multicastGroup.getHostAddress(), multicastPort, ttl);
    }

    public synchronized void sendAdminNotification(String message) throws IOException, GeneralSecurityException {
        if (socket == null) {
            throw new IllegalStateException("Multicast Admin Server is not running");
        }
        byte[] data = AdminNotificationProtocol.sign(signingKey, message);
        socket.send(new DatagramPacket(data, data.length, multicastGroup, multicastPort));
    }

    @Override
    public synchronized void close() {
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }
}
