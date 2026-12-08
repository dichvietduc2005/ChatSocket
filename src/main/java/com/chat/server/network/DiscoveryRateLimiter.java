package com.chat.server.network;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** A one-second admission window, independent of the client's scan cooldown. */
final class DiscoveryRateLimiter {
    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final int MAX_GLOBAL = 64;
    private static final int MAX_PER_ADDRESS = 8;

    private final Map<InetAddress, Integer> byAddress = new HashMap<>();
    private long windowStart;
    private int total;

    boolean allow(InetAddress address, long now) {
        if (total == 0 || now - windowStart >= WINDOW_NANOS) {
            windowStart = now;
            total = 0;
            byAddress.clear();
        }

        int count = byAddress.getOrDefault(address, 0);
        if (total >= MAX_GLOBAL || count >= MAX_PER_ADDRESS) {
            return false;
        }
        byAddress.put(address, count + 1);
        total++;
        return true;
    }
}