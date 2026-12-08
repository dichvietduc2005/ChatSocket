package com.chat.client.ui;

import java.util.Objects;

/**
 * Immutable sidebar entry representing a room, the read-only admin alert channel, or a direct user conversation.
 */
public record ConversationItem(
        String key,
        Kind kind,
        String displayName,
        String subtitle,
        boolean online,
        boolean self,
        int unreadCount
) {
    public enum Kind {
        ROOM,
        ADMIN,
        USER
    }

    public ConversationItem {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(kind, "kind");
        displayName = displayName == null ? key : displayName;
        subtitle = subtitle == null ? "" : subtitle;
        unreadCount = Math.max(0, unreadCount);
    }

    public ConversationItem withUnread(int nextUnread) {
        return new ConversationItem(key, kind, displayName, subtitle, online, self, nextUnread);
    }
}
