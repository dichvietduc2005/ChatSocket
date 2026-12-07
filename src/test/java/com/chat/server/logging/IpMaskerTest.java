package com.chat.server.logging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IpMaskerTest {

    @Test
    void masksStandardIpv4AddressesAndEndpoints() {
        assertEquals("192.168.x.x", IpMasker.maskIp("192.168.1.45"));
        assertEquals("127.0.x.x", IpMasker.maskIp("/127.0.0.1:54321"));
        assertEquals("10.0.x.x", IpMasker.maskIp("10.0.5.9"));
    }

    @Test
    void masksIpv6AddressesAndBracketedEndpoints() {
        String maskedFull = IpMasker.maskIp("fe80:0:0:0:202:b3ff:fe1e:8329");
        assertTrue(maskedFull.endsWith(":x:x"), "Expected masked suffix :x:x, got: " + maskedFull);
        assertFalse(maskedFull.contains("fe1e:8329"), "Real IPv6 tail must not remain");

        String maskedLoopback = IpMasker.maskIp("[::1]:8889");
        assertFalse(maskedLoopback.contains("::1"), "Loopback IPv6 must be masked");
        assertTrue(maskedLoopback.contains("x"));
    }

    @Test
    void masksEmbeddedIpsAndEmailsInFreeFormText() {
        String raw = "2026-12-07T04:59:21.921Z Connect failed from 192.168.1.45:8889 for user@gmail.com via fe80::1";
        String sanitized = IpMasker.maskSensitiveText(raw);

        assertTrue(sanitized.contains("2026-12-07T04:59:21.921Z"), "ISO timestamp must not be corrupted: " + sanitized);
        assertFalse(sanitized.contains("192.168.1.45"));
        assertFalse(sanitized.contains("fe80::1"));
        assertFalse(sanitized.contains("user@gmail.com"));
        assertTrue(sanitized.contains("192.168.x.x"));
    }

    @Test
    void handlesNullAndBlankInputsGracefully() {
        assertEquals("unknown", IpMasker.maskIp(null));
        assertEquals("unknown", IpMasker.maskIp("   "));
        assertEquals("", IpMasker.maskSensitiveText(null));
        assertEquals("unknown", IpMasker.maskUser(null));
    }
}
