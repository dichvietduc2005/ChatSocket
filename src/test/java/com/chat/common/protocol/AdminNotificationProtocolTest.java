package com.chat.common.protocol;

import com.chat.common.crypto.AdminSigningKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AdminNotificationProtocolTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void authenticatesUtf8AndRejectsTamperingAndAnUntrustedSigner(@TempDir Path directory) throws Exception {
        Path privateKey = directory.resolve("admin-private.pk8");
        Path publicKey = directory.resolve("admin-public.der");
        AdminSigningKeys.main(new String[]{privateKey.toString(), publicKey.toString()});
        var signer = AdminSigningKeys.readPrivateKey(privateKey);
        var verifier = AdminSigningKeys.readPublicKey(publicKey);
        assertThrows(java.security.spec.InvalidKeySpecException.class, () -> AdminSigningKeys.readPrivateKey(publicKey));

        String text = "Khẩn cấp: Hãy di chuyển đến khu vực an toàn!";
        var notification = new AdminNotificationProtocol.Notification(UUID.randomUUID(), NOW, text);
        byte[] valid = AdminNotificationProtocol.sign(signer, notification);
        byte[] tampered = valid.clone();
        tampered[28] ^= 1;
        var anotherPair = KeyPairGenerator.getInstance(AdminSigningKeys.ALGORITHM).generateKeyPair();
        byte[] untrusted = AdminNotificationProtocol.sign(anotherPair.getPrivate(), notification);

        assertEquals(notification, AdminNotificationProtocol.verify(verifier, valid, valid.length, NOW));
        assertNull(AdminNotificationProtocol.verify(verifier, tampered, tampered.length, NOW));
        assertNull(AdminNotificationProtocol.verify(verifier, untrusted, untrusted.length, NOW));
        byte[] oversize = Arrays.copyOf(valid, AdminNotificationProtocol.MAX_PACKET_BYTES + 1);
        assertNull(AdminNotificationProtocol.verify(verifier, oversize, oversize.length, NOW));
        assertThrows(IllegalArgumentException.class, () -> AdminNotificationProtocol.sign(signer, "ế".repeat(400)));
    }

    @Test
    void acceptsExactTimestampBoundariesAndRejectsATimestampOneMillisecondBeyond() throws Exception {
        var key = KeyPairGenerator.getInstance(AdminSigningKeys.ALGORITHM).generateKeyPair();
        for (long offset : new long[]{-30_001, -30_000, 5_000, 5_001}) {
            var notice = new AdminNotificationProtocol.Notification(UUID.randomUUID(), NOW + offset, "Kiểm thử");
            byte[] packet = AdminNotificationProtocol.sign(key.getPrivate(), notice);
            var decoded = AdminNotificationProtocol.verify(key.getPublic(), packet, packet.length, NOW);
            if (offset == -30_000 || offset == 5_000) {
                assertEquals(notice, decoded);
            } else {
                assertNull(decoded);
            }
        }
    }
}