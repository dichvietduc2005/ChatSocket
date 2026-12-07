package com.chat.server.logging;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks IP addresses, usernames, and sensitive tokens before writing logs or AI analysis artifacts.
 */
public final class IpMasker {

    private static final Pattern IPV4_PATTERN =
            Pattern.compile("(?<!\\d)(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?!\\d)");
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern IPV6_PATTERN =
            Pattern.compile("(?<![0-9a-fA-F:])(?:(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{0,4}:){1,6}:(?:[0-9a-fA-F]{0,4}:){0,5}[0-9a-fA-F]{0,4})(?![0-9a-fA-F:])");

    private IpMasker() {
    }

    /**
     * Masks an IPv4/IPv6 address or socket endpoint string (e.g. "/127.0.0.1:54321" -> "127.0.x.x").
     */
    public static String maskIp(String rawIpOrEndpoint) {
        if (rawIpOrEndpoint == null || rawIpOrEndpoint.isBlank()) {
            return "unknown";
        }
        String cleaned = rawIpOrEndpoint.trim();
        if (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        int zoneIdx = cleaned.indexOf('%');
        if (zoneIdx > 0) {
            cleaned = cleaned.substring(0, zoneIdx);
        }
        if (cleaned.startsWith("[")) {
            int closeBracket = cleaned.indexOf(']');
            if (closeBracket > 1) {
                cleaned = cleaned.substring(1, closeBracket);
            }
        } else {
            int firstColon = cleaned.indexOf(':');
            int lastColon = cleaned.lastIndexOf(':');
            // IPv4 with port has exactly one colon
            if (firstColon > 0 && firstColon == lastColon) {
                cleaned = cleaned.substring(0, firstColon);
            }
        }

        Matcher ipv4 = IPV4_PATTERN.matcher(cleaned);
        if (ipv4.matches()) {
            return ipv4.group(1) + "." + ipv4.group(2) + ".x.x";
        }

        if (cleaned.contains(":")) {
            if ("::1".equals(cleaned) || "0:0:0:0:0:0:0:1".equals(cleaned)) {
                return "::x";
            }
            String[] parts = cleaned.split(":", -1);
            if (parts.length >= 2) {
                String p0 = parts[0].isEmpty() ? "0" : parts[0];
                String p1 = parts[1].isEmpty() ? "0" : parts[1];
                return p0 + ":" + p1 + ":x:x";
            }
            return "ipv6:x:x";
        }

        return "masked-host";
    }

    /**
     * Masks real user identifiers while keeping synthetic load-test prefixes ("lt-") recognizable.
     */
    public static String maskUser(String username) {
        if (username == null || username.isBlank()) {
            return "unknown";
        }
        String trimmed = username.trim();
        if (trimmed.startsWith("lt-")) {
            return trimmed;
        }
        return "user_" + shortHash(trimmed);
    }

    /**
     * Sanitizes free-form text (e.g. exception messages) so no raw IPv4, IPv6, or email leaks into logs.
     */
    public static String maskSensitiveText(String text) {
        if (text == null) {
            return "";
        }
        String sanitized = EMAIL_PATTERN.matcher(text).replaceAll("[masked-email]");

        Matcher ipv4Matcher = IPV4_PATTERN.matcher(sanitized);
        StringBuffer sb = new StringBuffer();
        while (ipv4Matcher.find()) {
            String replacement = ipv4Matcher.group(1) + "." + ipv4Matcher.group(2) + ".x.x";
            ipv4Matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        ipv4Matcher.appendTail(sb);
        sanitized = sb.toString();

        sanitized = IPV6_PATTERN.matcher(sanitized).replaceAll("[masked-ipv6]");
        return sanitized.replace("::1", "::x");
    }

    private static String shortHash(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(6);
            for (int i = 0; i < 3; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(value.hashCode());
        }
    }
}
