package com.chat.client.network;

import com.chat.common.protocol.AdminNotificationProtocol.Notification;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AdminNotificationGateTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

    @Test
    void rejectsReplayOfBothDisplayedAndThrottledMessages() {
        var gate = new AdminNotificationGate();
        var first = notice(NOW);
        var throttled = notice(NOW);
        assertTrue(gate.allowDisplay(first, NOW, 0));
        assertFalse(gate.allowDisplay(throttled, NOW + 999, SECOND - 1));
        assertFalse(gate.allowDisplay(first, NOW + 1000, SECOND));
        assertFalse(gate.allowDisplay(throttled, NOW + 1000, SECOND));
        assertTrue(gate.allowDisplay(notice(NOW + 1000), NOW + 1000, SECOND));
    }

    @Test
    void boundsReplayMemoryAndRecoversWhenEntriesExpire() {
        var gate = new AdminNotificationGate();
        assertTrue(gate.allowDisplay(notice(NOW), NOW, 0));
        for (int i = 1; i < 1024; i++) {
            assertFalse(gate.allowDisplay(notice(NOW), NOW, i));
        }
        assertFalse(gate.allowDisplay(notice(NOW + 30_000), NOW + 30_000, 30 * SECOND));
        assertTrue(gate.allowDisplay(notice(NOW + 30_001), NOW + 30_001, 30 * SECOND + 1));
    }

    private Notification notice(long timestamp) {
        return new Notification(UUID.randomUUID(), timestamp, "Thông báo");
    }
}