package com.chat.common.protocol;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

public final class DiscoveryProtocol {
    public static final int MAX_PACKET_BYTES = 51;

    private static final String NONCE = "([0-9a-f]{32})";
    private static final Pattern REQUEST = Pattern.compile(NetworkConstants.DISCOVERY_REQUEST + " " + NONCE);
    private static final Pattern RESPONSE = Pattern.compile(NetworkConstants.DISCOVERY_RESPONSE + " ([0-9]{1,5}) " + NONCE);

    private DiscoveryProtocol() {
    }

    public static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static byte[] request(String nonce) {
        return (NetworkConstants.DISCOVERY_REQUEST + " " + nonce).getBytes(StandardCharsets.US_ASCII);
    }

    public static String requestNonce(byte[] packet, int length) {
        var request = REQUEST.matcher(new String(packet, 0, length, StandardCharsets.US_ASCII));
        return request.matches() ? request.group(1) : null;
    }

    public static byte[] response(int port, String nonce) {
        return (NetworkConstants.DISCOVERY_RESPONSE + " " + port + " " + nonce).getBytes(StandardCharsets.US_ASCII);
    }

    public static int responsePort(byte[] packet, int length, String nonce) {
        var response = RESPONSE.matcher(new String(packet, 0, length, StandardCharsets.US_ASCII));
        if (!response.matches() || !nonce.equals(response.group(2))) {
            return -1;
        }
        int port = Integer.parseInt(response.group(1));
        return port > 0 && port <= 65535 ? port : -1;
    }
}