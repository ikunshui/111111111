package com.winlator.ai;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Android persistence for the first-entry AI bubble. */
public final class AiBubbleStore {
    private static final String PREFS = "ai_tuning";
    private static final Set<Integer> SESSION_DISMISSED = new HashSet<>();

    private AiBubbleStore() {}

    public static boolean isVisible(Context context, int containerId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        LinkedHashMap<String, Boolean> persisted = new LinkedHashMap<>();
        persisted.put(AiBubbleState.KEY_GLOBAL_DISABLED, prefs.getBoolean(AiBubbleState.KEY_GLOBAL_DISABLED, false));
        persisted.put(AiBubbleState.containerKey(containerId), prefs.getBoolean(AiBubbleState.containerKey(containerId), false));
        return new AiBubbleState(persisted, SESSION_DISMISSED).isVisible(containerId);
    }

    public static void dismissThisTime(int containerId) {
        SESSION_DISMISSED.add(containerId);
    }

    public static void dismissPermanently(Context context, int containerId) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(AiBubbleState.KEY_GLOBAL_DISABLED, true)
            .putBoolean(AiBubbleState.containerKey(containerId), true)
            .apply();
        SESSION_DISMISSED.add(containerId);
    }
}
