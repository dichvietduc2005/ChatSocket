package com.chat.common.protocol;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;

public final class LanMulticast {
    private LanMulticast() {
    }

    public static Inet4Address configuredAddress() throws IOException {
        String value = System.getenv("CHAT_LAN_IP");
        if (value == null || value.isBlank()) {
            return null;
        }

        InetAddress address = InetAddress.getByName(value.strip());
        if (address instanceof Inet4Address ipv4 && NetworkInterface.getByInetAddress(ipv4) != null) {
            return ipv4;
        }
        throw new SocketException("CHAT_LAN_IP must be an IPv4 address on this machine");
    }

    public static void join(MulticastSocket socket, InetSocketAddress group, Inet4Address localAddress)
            throws IOException {
        if (localAddress != null) {
            socket.joinGroup(group, NetworkInterface.getByInetAddress(localAddress));
            return;
        }

        boolean joined = false;
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            try {
                if (network.isUp() && network.supportsMulticast()
                        && network.inetAddresses().anyMatch(Inet4Address.class::isInstance)) {
                    socket.joinGroup(group, network);
                    joined = true;
                }
            } catch (IOException ignored) {
                // An unavailable interface must not prevent joining the remaining interfaces.
            }
        }
        if (!joined) {
            throw new SocketException("No IPv4 multicast interface could join " + group);
        }
    }
}