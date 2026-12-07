package com.chat.common.protocol;

import org.junit.jupiter.api.Test;

import javax.crypto.spec.SecretKeySpec;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AdminNotificationProtocolTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final SecretKeySpec KEY = new SecretKeySpec(new byte[32], "HmacSHA256");

    private final AdminNotificationProtocol sender = new AdminNotificationProtocol(KEY);
    private final AdminNotificationProtocol.Receiver receiver = new AdminNotificationProtocol.Receiver(KEY);

    @Test
    void authenticatesVietnameseTextAndRejectsTamperingAndWrongKey() {
        String content = "Khẩn cấp: Hãy di chuyển đến khu vực an toàn!";
        byte[] valid = packet(content, NOW);
        byte[] tampered = valid.clone();
        tampered[28] ^= 1;

        byte[] otherKey = new byte[32];
        Arrays.fill(otherKey, (byte) 1);
        byte[] forged = new AdminNotificationProtocol(new SecretKeySpec(otherKey, "HmacSHA256"))
                .encode(content, UUID.randomUUID(), NOW);

        assertNull(receive(tampered, NOW, 0));
        assertNull(receive(forged, NOW, 0));
        assertEquals(content, receive(valid, NOW, 0));
    }

    @Test
    void rejectsExpiredFutureAndReplayedMessagesWithoutBlockingValidOnes() {
        UUID id = UUID.randomUUID();
        byte[] valid = sender.encode("Thông báo", id, NOW);

        assertNull(receive(packet("Quá hạn", NOW - 30_001), NOW, 0));
        assertNull(receive(packet("Chưa đến hạn", NOW + 5_001), NOW, 0));
        assertEquals("Thông báo", receive(valid, NOW, 0));

        assertNull(receive(valid, NOW + 1000, SECOND));
        assertNull(receive(sender.encode("Đổi nội dung", id, NOW), NOW + 1000, SECOND));
        assertEquals("Tin mới", receive(packet("Tin mới", NOW + 1000), NOW + 1000, SECOND));
    }

    @Test
    void limitsNotificationBurstsAndRejectsOversizedPackets() {
        assertThrows(IllegalArgumentException.class, () -> sender.encode("ế".repeat(400)));
        byte[] first = packet("Đầu tiên", NOW);
        byte[] later = packet("Tin tiếp theo", NOW);

        assertNull(receive(Arrays.copyOf(first, AdminNotificationProtocol.MAX_PACKET_BYTES + 1), NOW, 0));
        assertEquals("Đầu tiên", receive(first, NOW, 0));
        assertNull(receive(later, NOW + 999, SECOND - 1));
        assertEquals("Tin tiếp theo", receive(later, NOW + 1000, SECOND));
    }

    private byte[] packet(String text, long timestamp) {
        return sender.encode(text, UUID.randomUUID(), timestamp);
    }

    private String receive(byte[] packet, long nowMillis, long nowNanos) {
        return receiver.receive(packet, packet.length, nowMillis, nowNanos);
    }
}