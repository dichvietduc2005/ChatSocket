package com.chat.common.protocol;

import com.chat.common.crypto.AdminSigningKeys;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.UUID;

/** Wire format: CSA2, UUID, epoch milliseconds, UTF-8 message, 64-byte Ed25519 signature. */
public final class AdminNotificationProtocol {
    public static final int MAX_PACKET_BYTES = 1200;
    public static final long MAX_AGE_MS = 30_000;
    private static final long MAX_CLOCK_SKEW_MS = 5_000;
    private static final int MAGIC = 0x43534132;
    private static final int HEADER_BYTES = Integer.BYTES + 3 * Long.BYTES;
    private static final int SIGNATURE_BYTES = 64;
    private static final int MAX_TEXT_BYTES = MAX_PACKET_BYTES - HEADER_BYTES - SIGNATURE_BYTES;

    private AdminNotificationProtocol() {
    }

    public record Notification(UUID id, long timestamp, String text) {
    }

    public static byte[] sign(PrivateKey key, String text) throws GeneralSecurityException {
        return sign(key, new Notification(UUID.randomUUID(), System.currentTimeMillis(), text));
    }

    static byte[] sign(PrivateKey key, Notification notification) throws GeneralSecurityException {
        byte[] body = notification.text().getBytes(StandardCharsets.UTF_8);
        if (notification.text().isBlank() || body.length > MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("Notification must contain 1–" + MAX_TEXT_BYTES + " UTF-8 bytes");
        }
        ByteBuffer packet = ByteBuffer.allocate(HEADER_BYTES + body.length + SIGNATURE_BYTES);
        UUID id = notification.id();
        packet.putInt(MAGIC).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        packet.putLong(notification.timestamp()).put(body);

        Signature signature = Signature.getInstance(AdminSigningKeys.ALGORITHM);
        signature.initSign(key);
        signature.update(packet.array(), 0, packet.position());
        packet.put(signature.sign());
        return packet.array();
    }

    public static Notification verify(PublicKey key, byte[] packet, int length, long nowMillis)
            throws GeneralSecurityException {
        if (length <= HEADER_BYTES + SIGNATURE_BYTES || length > MAX_PACKET_BYTES || length > packet.length) {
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

        int signatureOffset = length - SIGNATURE_BYTES;
        Signature signature = Signature.getInstance(AdminSigningKeys.ALGORITHM);
        signature.initVerify(key);
        signature.update(packet, 0, signatureOffset);
        try {
            if (!signature.verify(packet, signatureOffset, SIGNATURE_BYTES)) {
                return null;
            }
        } catch (java.security.SignatureException e) {
            return null; // A malformed signature is an invalid datagram.
        }

        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(packet, HEADER_BYTES, signatureOffset - HEADER_BYTES)).toString();
            return text.isBlank() ? null : new Notification(id, timestamp, text);
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}