package com.chat.client.ui;

import com.chat.client.ui.ConversationItem.Kind;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatUiHelpersTest {

    @Test
    void loadsThemeStylesheetResource() {
        String url = ChatStyles.stylesheetUrl();
        assertTrue(url.endsWith("/com/chat/client/styles/chat-theme.css"));
    }

    @Test
    void formatsInitialsAndTimestamps() {
        assertEquals("NT", ChatStyles.initials("Nguyen Thinh"));
        assertEquals("AN", ChatStyles.initials("An"));
        assertEquals("?", ChatStyles.initials("   "));
        assertEquals("?", ChatStyles.initials(null));
        assertEquals("09:05", ChatStyles.formatTime(LocalDateTime.of(2026, 12, 8, 9, 5)));
        assertEquals("", ChatStyles.formatTime(null));
    }

    @Test
    void detectsImageAndFileUrlsAndCleansUuidPrefix() {
        assertTrue(ChatStyles.isImageUrl("http://127.0.0.1:8080/files/a1b2c3d4_avatar.PNG"));
        assertFalse(ChatStyles.isImageUrl("http://127.0.0.1:8080/files/a1b2c3d4_report.pdf"));
        assertTrue(ChatStyles.isFileUrl("http://127.0.0.1:8080/files/a1b2c3d4_report.pdf"));
        assertFalse(ChatStyles.isFileUrl("https://example.com/hello.txt"));
        assertEquals("report.pdf", ChatStyles.extractCleanFileName("http://127.0.0.1:8080/files/a1b2c3d4_report.pdf"));
    }

    @Test
    void updatesUnreadCountOnConversationItem() {
        ConversationItem item = new ConversationItem("Alice", Kind.USER, "Alice", "Đang trực tuyến", true, false, 0);
        ConversationItem updated = item.withUnread(3);
        assertEquals(0, item.unreadCount());
        assertEquals(3, updated.unreadCount());
        assertEquals("Alice", updated.displayName());
    }
}
