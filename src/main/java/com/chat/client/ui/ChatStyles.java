package com.chat.client.ui;

import javafx.scene.Scene;
import javafx.scene.control.DialogPane;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * Shared JavaFX stylesheet loader and pure formatting helpers for the chat UI.
 */
public final class ChatStyles {
    public static final String STYLESHEET_PATH = "/com/chat/client/styles/chat-theme.css";
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private ChatStyles() {
    }

    public static String stylesheetUrl() {
        return Objects.requireNonNull(
                ChatStyles.class.getResource(STYLESHEET_PATH),
                "Missing stylesheet resource: " + STYLESHEET_PATH
        ).toExternalForm();
    }

    public static void apply(Scene scene) {
        if (scene == null) {
            return;
        }
        String url = stylesheetUrl();
        if (!scene.getStylesheets().contains(url)) {
            scene.getStylesheets().add(url);
        }
    }

    public static void apply(DialogPane pane) {
        if (pane == null) {
            return;
        }
        String url = stylesheetUrl();
        if (!pane.getStylesheets().contains(url)) {
            pane.getStylesheets().add(url);
        }
    }

    public static String initials(String name) {
        if (name == null) {
            return "?";
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return "?";
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        }
        return (parts[0].substring(0, 1) + parts[parts.length - 1].substring(0, 1)).toUpperCase();
    }

    public static String formatTime(LocalDateTime timestamp) {
        return timestamp == null ? "" : TIME_FORMATTER.format(timestamp);
    }

    public static boolean isImageUrl(String url) {
        if (url == null || !url.startsWith("http")) {
            return false;
        }
        String lower = url.toLowerCase();
        return lower.endsWith(".png")
                || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg")
                || lower.endsWith(".gif")
                || lower.endsWith(".webp");
    }

    public static boolean isFileUrl(String url) {
        return url != null && url.startsWith("http") && url.contains("/files/") && !isImageUrl(url);
    }

    public static String extractCleanFileName(String url) {
        if (url == null || url.isBlank()) {
            return "Tệp đính kèm";
        }
        int slash = url.lastIndexOf('/');
        String name = slash >= 0 ? url.substring(slash + 1) : url;
        if (name.length() > 9 && name.charAt(8) == '_') {
            return name.substring(9);
        }
        return name.isBlank() ? "Tệp đính kèm" : name;
    }
}
