package com.winlator.ai;

import java.util.LinkedHashMap;
import java.util.Map;

/** One whitelisted configuration change proposed by the LLM or the local rule engine. */
public final class AiChange {
    public final String key;
    public final String before;
    public final String after;
    public final String reason;

    public AiChange(String key, String before, String after, String reason) {
        this.key = key == null ? "" : key;
        this.before = before == null ? "" : before;
        this.after = after == null ? "" : after;
        this.reason = reason == null ? "" : reason;
    }

    public Map<String, Object> toMap() {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("key", key);
        map.put("before", before);
        map.put("after", after);
        map.put("reason", reason);
        return map;
    }

    public static AiChange fromMap(Map<?, ?> map) {
        return new AiChange(
            string(map.get("key")),
            string(map.get("before")),
            string(map.get("after")),
            string(map.get("reason")));
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    public String display() {
        return key + ": " + (before.isEmpty() ? "(空)" : before)
            + " → " + (after.isEmpty() ? "(空)" : after) + "  [" + reason + "]";
    }
}
