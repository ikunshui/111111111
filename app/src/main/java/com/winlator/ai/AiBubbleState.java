package com.winlator.ai;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Pure state for the first-entry AI bubble: this-session dismiss is memory-only, permanent dismiss
 * is persisted globally and for the current container.
 */
public final class AiBubbleState {
    public static final String KEY_GLOBAL_DISABLED = "ai_bubble_global_disabled";
    public static final String KEY_CONTAINER_PREFIX = "ai_bubble_container_";

    private final Map<String, Boolean> persisted;
    private final Set<Integer> sessionDismissed;

    public AiBubbleState(Map<String, Boolean> persisted, Set<Integer> sessionDismissed) {
        this.persisted = persisted == null ? new LinkedHashMap<>() : new LinkedHashMap<>(persisted);
        this.sessionDismissed = sessionDismissed == null ? new HashSet<>() : new HashSet<>(sessionDismissed);
    }

    public static String containerKey(int containerId) {
        return KEY_CONTAINER_PREFIX + containerId;
    }

    public boolean isVisible(int containerId) {
        if (Boolean.TRUE.equals(persisted.get(KEY_GLOBAL_DISABLED))) return false;
        if (Boolean.TRUE.equals(persisted.get(containerKey(containerId)))) return false;
        return !sessionDismissed.contains(containerId);
    }

    public void dismissThisTime(int containerId) {
        sessionDismissed.add(containerId);
    }

    public void dismissPermanently(int containerId) {
        persisted.put(KEY_GLOBAL_DISABLED, Boolean.TRUE);
        persisted.put(containerKey(containerId), Boolean.TRUE);
        sessionDismissed.add(containerId);
    }

    public Map<String, Boolean> persistedSnapshot() {
        return new LinkedHashMap<>(persisted);
    }

    public Set<Integer> sessionSnapshot() {
        return new HashSet<>(sessionDismissed);
    }
}
