package com.chat.server.network;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DiscoveryRateLimiterTest {
    @Test
    void limitsBurstsPerAddressAndGloballyAndRefillsAfterOneSecond() throws Exception {
        var limiter = new DiscoveryRateLimiter();
        var first = InetAddress.getByName("192.0.2.1");
        for (int i = 0; i < 8; i++) {
            assertTrue(limiter.allow(first, 0));
        }
        assertFalse(limiter.allow(first, 0));

        for (int i = 2; i <= 57; i++) {
            assertTrue(limiter.allow(InetAddress.getByName("192.0.2." + i), 0));
        }
        var newAddress = InetAddress.getByName("192.0.2.58");
        assertFalse(limiter.allow(newAddress, TimeUnit.SECONDS.toNanos(1) - 1));
        assertTrue(limiter.allow(newAddress, TimeUnit.SECONDS.toNanos(1)));
        assertTrue(limiter.allow(first, TimeUnit.SECONDS.toNanos(1)));
    }
}