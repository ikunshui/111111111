package com.winlator.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import androidx.preference.PreferenceManager;

/**
 * UI-only preferences shared by the launcher screens.
 *
 * The old "app_theme" preference (0 = light, 1 = dark) is kept for migration only.
 * New versions use "ui_theme_mode" (system / light / dark) and "ui_dynamic_color".
 */
public final class UiSettings {
    public static final String KEY_THEME_MODE = "ui_theme_mode";
    public static final String KEY_DYNAMIC_COLOR = "ui_dynamic_color";
    public static final String MODE_SYSTEM = "system";
    public static final String MODE_LIGHT = "light";
    public static final String MODE_DARK = "dark";

    private UiSettings() {}

    private static SharedPreferences prefs(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static String getThemeMode(Context context) {
        SharedPreferences preferences = prefs(context);
        if (preferences.contains(KEY_THEME_MODE)) {
            String mode = preferences.getString(KEY_THEME_MODE, MODE_SYSTEM);
            if (MODE_LIGHT.equals(mode) || MODE_DARK.equals(mode)) return mode;
            return MODE_SYSTEM;
        }
        if (preferences.contains("app_theme")) {
            return preferences.getInt("app_theme", 1) == 0 ? MODE_LIGHT : MODE_DARK;
        }
        return MODE_SYSTEM;
    }

    public static boolean isDark(Context context) {
        String mode = getThemeMode(context);
        if (MODE_LIGHT.equals(mode)) return false;
        if (MODE_DARK.equals(mode)) return true;
        int nightMode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return nightMode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean isDynamicColorEnabled(Context context) {
        return prefs(context).getBoolean(KEY_DYNAMIC_COLOR, false);
    }

    public static void setThemeMode(Context context, String mode) {
        String safeMode = (MODE_LIGHT.equals(mode) || MODE_DARK.equals(mode)) ? mode : MODE_SYSTEM;
        prefs(context).edit().putString(KEY_THEME_MODE, safeMode).apply();
    }

    public static void setDynamicColorEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_DYNAMIC_COLOR, enabled).apply();
    }
}
