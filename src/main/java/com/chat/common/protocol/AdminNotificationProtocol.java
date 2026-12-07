package com.chat.common.protocol;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Wire format: magic/version, UUID, epoch milliseconds, UTF-8 text, HMAC-SHA-256. */
public final class AdminNotificationProtocol {
    public static final int MAX_PACKET_BYTES = 1200;

    private static final String HMAC = "HmacSHA256";
    private static final int MAGIC = 0x43534131; // CSA1
    private static final int HEADER_BYTES = Integer.BYTES + 3 * Long.BYTES;
    private static final int SIGNATURE_BYTES = 32;
    private static final int MAX_TEXT_BYTES = MAX_PACKET_BYTES - HEADER_BYTES - SIGNATURE_BYTES;
    private static final long MAX_AGE_MS = 30_000;
    private static final long MAX_CLOCK_SKEW_MS = 5_000;
    private static final long DISPLAY_INTERVAL_NS = TimeUnit.SECONDS.toNanos(1);

    private final Mac mac;

    public AdminNotificationProtocol(SecretKey key) {
        try {
            mac = Mac.getInstance(HMAC);
            mac.init(key);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Cannot initialize notification HMAC", e);
        }
    }

    public static SecretKey configuredKey() {
        String value = System.getenv("CHAT_ADMIN_MULTICAST_KEY");
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Set CHAT_ADMIN_MULTICAST_KEY to enable admin multicast");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(value.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("CHAT_ADMIN_MULTICAST_KEY must be valid Base64");
        }
        if (decoded.length < 32) {
            throw new IllegalArgumentException("CHAT_ADMIN_MULTICAST_KEY must encode at least 32 bytes");
        }
        return new SecretKeySpec(decoded, HMAC);
    }

    public byte[] encode(String text) {
        return encode(text, UUID.randomUUID(), System.currentTimeMillis());
    }

    byte[] encode(String text, UUID id, long timestamp) {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        if (text.isBlank() || body.length > MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("Notification must contain 1–" + MAX_TEXT_BYTES + " UTF-8 bytes");
        }

        ByteBuffer packet = ByteBuffer.allocate(HEADER_BYTES + body.length + SIGNATURE_BYTES);
        packet.putInt(MAGIC).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        packet.putLong(timestamp).put(body);
        mac.update(packet.array(), 0, packet.position());
        packet.put(mac.doFinal());
        return packet.array();
    }

    public static final class Receiver {
        private final AdminNotificationProtocol protocol;
        private final Map<UUID, Long> displayedIds = new HashMap<>();
        private Long lastDisplayNanos;

        public Receiver(SecretKey key) {
            protocol = new AdminNotificationProtocol(key);
        }

        public String receive(byte[] packet, int length, long nowMillis, long nowNanos) {
            if (length <= HEADER_BYTES + SIGNATURE_BYTES || length > MAX_PACKET_BYTES || length > packet.length
                    || (lastDisplayNanos != null && nowNanos - lastDisplayNanos < DISPLAY_INTERVAL_NS)) {
                return null;
            }

            ByteBuffer header = ByteBuffer.wrap(packet, 0, length);
            if (header.getInt() != MAGIC) {
                return null;
            }
            UUID id = new UUID(header.getLong(), header.getLong());
            long timestamp = header.getLong();
            if (timestamp < nowMillis - MAX_AGE_MS || timestamp > nowMillis + MAX_CLOCK_SKEW_MS) {
                return null;
            }

            Long expiry = displayedIds.get(id);
            if (expiry != null && nowMillis <= expiry) {
                return null;
            }

            int signatureOffset = length - SIGNATURE_BYTES;
            protocol.mac.update(packet, 0, signatureOffset);
            if (!MessageDigest.isEqual(protocol.mac.doFinal(), Arrays.copyOfRange(packet, signatureOffset, length))) {
                return null;
            }

            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder()
                        .decode(ByteBuffer.wrap(packet, HEADER_BYTES, signatureOffset - HEADER_BYTES)).toString();
            } catch (CharacterCodingException e) {
                return null;
            }
            if (text.isBlank()) {
                return null;
            }

            displayedIds.values().removeIf(validUntil -> nowMillis > validUntil);
            displayedIds.put(id, timestamp + MAX_AGE_MS);
            lastDisplayNanos = nowNanos;
            return text;
        }
    }
}