package com.winlator.ai;

import java.util.List;

/** Small collection helpers shared by the Android history store and pure-Java self-tests. */
public final class AiHistory {
    public static final int MAX_ITEMS = 10;

    private AiHistory() {}

    public static <T> void addNewestFirst(List<T> list, T item, int maxItems) {
        list.add(0, item);
        trimToMax(list, maxItems);
    }

    public static <T> void trimToMax(List<T> list, int maxItems) {
        int limit = Math.max(0, maxItems);
        while (list.size() > limit) list.remove(list.size() - 1);
    }
}
