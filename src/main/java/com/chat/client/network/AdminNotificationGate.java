package com.chat.client.network;

import com.chat.common.protocol.AdminNotificationProtocol.Notification;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.chat.common.protocol.AdminNotificationProtocol.MAX_AGE_MS;

/** Owned by a display for its lifetime, including multicast socket restarts. */
final class AdminNotificationGate {
    private static final int MAX_TRACKED_IDS = 1024;
    private static final long DISPLAY_INTERVAL_NS = TimeUnit.SECONDS.toNanos(1);

    private final Map<UUID, Long> seen = new HashMap<>();
    private Long lastDisplayNanos;

    boolean allowDisplay(Notification notification, long nowMillis, long nowNanos) {
        seen.values().removeIf(expiry -> nowMillis > expiry);
        if (seen.size() == MAX_TRACKED_IDS || seen.containsKey(notification.id())) {
            return false;
        }

        // Record every authenticated notification before applying the UI throttle.
        seen.put(notification.id(), notification.timestamp() + MAX_AGE_MS);
        if (lastDisplayNanos != null && nowNanos - lastDisplayNanos < DISPLAY_INTERVAL_NS) {
            return false;
        }
        lastDisplayNanos = nowNanos;
        return true;
    }
}