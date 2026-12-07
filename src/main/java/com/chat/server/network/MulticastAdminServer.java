package com.chat.server.network;

import com.chat.common.protocol.AdminNotificationProtocol;
import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

public class MulticastAdminServer {
    private volatile MulticastSocket socket;
    private InetAddress multicastGroup;
    private AdminNotificationProtocol protocol;

    public synchronized void start() {
        if (socket != null) {
            return;
        }

        MulticastSocket sender = null;
        try {
            protocol = new AdminNotificationProtocol(AdminNotificationProtocol.configuredKey());
            int ttl = configuredTtl();
            var localAddress = LanMulticast.configuredAddress();
            multicastGroup = InetAddress.getByName(NetworkConstants.MULTICAST_ADDRESS);
            sender = new MulticastSocket();
            sender.setTimeToLive(ttl);
            if (localAddress != null) {
                sender.setNetworkInterface(NetworkInterface.getByInetAddress(localAddress));
            }
            socket = sender;
            System.out.printf("Multicast Admin Server started on %s:%d (TTL=%d)%n",
                    multicastGroup.getHostAddress(), NetworkConstants.MULTICAST_PORT, ttl);
        } catch (IOException | IllegalArgumentException e) {
            if (sender != null) {
                sender.close();
            }
            System.err.println("Failed to start Multicast Admin Server: " + e.getMessage());
        }
    }

    public synchronized void sendAdminNotification(String message) {
        if (socket == null) {
            System.err.println("Multicast Admin Server is not running");
            return;
        }

        try {
            byte[] data = protocol.encode(message);
            socket.send(new DatagramPacket(data, data.length, multicastGroup, NetworkConstants.MULTICAST_PORT));
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("Failed to send admin notification: " + e.getMessage());
        }
    }

    public void readConsole() {
        MulticastSocket current = socket;
        if (current == null) {
            return;
        }
        System.out.println("Type an admin notification and press Enter ('exit' stops multicast sending).");

        // System.in belongs to the server process and must remain open when reading ends.
        Scanner input = new Scanner(System.in, StandardCharsets.UTF_8);
        while (!current.isClosed() && input.hasNextLine()) {
            String line = input.nextLine();
            if (current.isClosed()) {
                return;
            }
            if (line.strip().equalsIgnoreCase("exit")) {
                stop();
                return;
            }
            if (!line.isBlank()) {
                sendAdminNotification(line);
            }
        }
    }

    public synchronized void stop() {
        if (socket != null) {
            socket.close();
            socket = null;
        }
    }

    private static int configuredTtl() {
        String value = System.getenv("CHAT_ADMIN_MULTICAST_TTL");
        if (value == null || value.isBlank() || value.strip().equals("1")) {
            return 1;
        }
        if (value.strip().equals("4")) {
            return 4;
        }
        throw new IllegalArgumentException("CHAT_ADMIN_MULTICAST_TTL must be 1 or 4");
    }
}