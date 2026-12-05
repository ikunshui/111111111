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

    private static final String PREFIX = "lock:";

    /** 持久化后端；由 Android 侧用 SharedPreferences 实现，保证本类仍是纯 Java。 */
    public interface Storage {
        Map<String, String> entries();
        void put(String name, String value);
        void remove(String name);
    }

    private final Map<String, Entry> locked = new LinkedHashMap<>();
    private final Storage storage;

    /** 仅内存，供纯 Java 自检使用。 */
    public OverrideStore() {
        this(null);
    }

    public OverrideStore(Storage storage) {
        this.storage = storage;
        if (storage != null) {
            for (Map.Entry<String, String> entry : storage.entries().entrySet()) {
                String name = entry.getKey();
                if (!name.startsWith(PREFIX)) continue;
                locked.put(name.substring(PREFIX.length()), new Entry(entry.getValue(), "user", 0L));
            }
        }
    }

    public boolean isLocked(String key) { return locked.containsKey(key); }

    public void lock(String key, String value, String note) {
        if (key == null || key.isEmpty()) return;
        locked.put(key, new Entry(value, note, System.currentTimeMillis()));
        if (storage != null) storage.put(PREFIX+key, value);
    }

    public void unlock(String key) {
        locked.remove(key);
        if (storage != null) storage.remove(PREFIX+key);
    }

    public Map<String, Entry> lockedEntries() {
        return Collections.unmodifiableMap(locked);
    }
}
