package com.winlator.ai;

import java.util.regex.Pattern;

/** Truncates and redacts log text before it is put into a prompt or shown in a result popup. */
public final class AiLogSanitizer {
    private static final Pattern WINDOWS_USER = Pattern.compile("(?i)([A-Za-z]:\\\\Users\\\\)([^\\\\\\s]+)");
    private static final Pattern UNIX_HOME = Pattern.compile("(/home/)([^/\\s]+)");
    private static final Pattern ANDROID_APP = Pattern.compile("(/data/user/0/)([^/\\s]+)");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern TOKEN = Pattern.compile("\\b(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9]{16,})\\b");
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._-]{8,}");
    private static final Pattern IDENTIFIER = Pattern.compile(
        "(?i)(serial|android_id|imei)(\\s*[=:]\\s*)[A-Za-z0-9._-]+");

    private AiLogSanitizer() {}

    public static String sanitize(String raw, int maxChars) {
        int limit = Math.max(64, maxChars);
        String text = raw == null ? "" : raw.replace("\r\n", "\n").replace('\r', '\n').trim();
        text = WINDOWS_USER.matcher(text).replaceAll("$1<user>");
        text = UNIX_HOME.matcher(text).replaceAll("$1<user>");
        text = ANDROID_APP.matcher(text).replaceAll("$1<app>");
        text = EMAIL.matcher(text).replaceAll("<email>");
        text = TOKEN.matcher(text).replaceAll("<token>");
        text = BEARER.matcher(text).replaceAll("$1<redacted>");
        text = IDENTIFIER.matcher(text).replaceAll("$1$2<redacted>");
        if (text.length() <= limit) return text;
        String marker = "…[较早日志已截断]\n";
        int tail = Math.max(0, limit - marker.length());
        if (tail == 0) return text.substring(text.length() - limit);
        return marker + text.substring(text.length() - tail);
    }
}
