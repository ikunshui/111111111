package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用户手动覆盖/锁定。锁定的键，规则层一律不得修改。
 * B1 为内存实现；持久化（SharedPreferences）留到接线阶段。
 */
public final class OverrideStore {
    public static final class Entry {
        public final String value;
        public final String note;
        public final long lockedAtMillis;

        Entry(String value, String note, long lockedAtMillis) {
            this.value = value == null ? "" : value;
            this.note = note == null ? "" : note;
            this.lockedAtMillis = lockedAtMillis;
        }
    }

    private final Map<String, Entry> locked = new LinkedHashMap<>();

    public boolean isLocked(String key) { return locked.containsKey(key); }

    public void lock(String key, String value, String note) {
        if (key == null || key.isEmpty()) return;
        locked.put(key, new Entry(value, note, System.currentTimeMillis()));
    }

    public void unlock(String key) { locked.remove(key); }

    public Map<String, Entry> lockedEntries() {
        return Collections.unmodifiableMap(locked);
    }
}
