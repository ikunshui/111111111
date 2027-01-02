package com.winlator.ai;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.winlator.R;

/** Persistent local model runtime settings. */
public final class AiLocalSettings {
    public static final int[] CONTEXT_OPTIONS = {512, 1024, 2048, 4096, 8192};
    public static final int[] MAX_TOKEN_OPTIONS = {64, 128, 256, 512, 1024, 2048};

    private static final String PREF_LOAD_MODE = "ai_local_load_mode";
    private static final String PREF_THREADS = "ai_local_threads";
    private static final String PREF_CONTEXT = "ai_local_context";
    private static final String PREF_MAX_TOKENS = "ai_local_max_tokens";
    private static final String PREF_TEMPERATURE = "ai_local_temperature";

    private AiLocalSettings() {}

    public static AiLocalConfig get(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        AiLocalConfig defaults = AiLocalConfig.defaults();
        return new AiLocalConfig(
            prefs.getInt(PREF_LOAD_MODE, defaults.loadMode),
            prefs.getInt(PREF_THREADS, defaults.threads),
            prefs.getInt(PREF_CONTEXT, defaults.contextSize),
            prefs.getInt(PREF_MAX_TOKENS, defaults.maxTokens),
            prefs.getFloat(PREF_TEMPERATURE, defaults.temperature));
    }

    public static void save(Context context, AiLocalConfig config) {
        if (config == null) return;
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putInt(PREF_LOAD_MODE, config.loadMode)
            .putInt(PREF_THREADS, config.threads)
            .putInt(PREF_CONTEXT, config.contextSize)
            .putInt(PREF_MAX_TOKENS, config.maxTokens)
            .putFloat(PREF_TEMPERATURE, config.temperature)
            .apply();
    }

    public static String loadModeLabel(Context context, int loadMode) {
        if (loadMode == AiLocalConfig.LOAD_RAM) return context.getString(R.string.ai_local_load_mode_ram);
        if (loadMode == AiLocalConfig.LOAD_MMAP) return context.getString(R.string.ai_local_load_mode_mmap);
        return context.getString(R.string.ai_local_load_mode_auto);
    }

    /** Shows the effective runtime when loaded, otherwise the saved configuration. */
    public static String summary(Context context) {
        AiLocalConfig config = get(context);
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(context);
        boolean loaded = spec != AiModelManager.MODEL_API && LocalLlmEngine.isLoadedFor(context, spec);
        String load;
        int threads;
        int contextSize;
        if (loaded) {
            load = context.getString(LocalLlmEngine.isUsingMmap()
                ? R.string.ai_local_runtime_mmap : R.string.ai_local_runtime_ram);
            threads = LocalLlmEngine.getLoadedThreads();
            contextSize = LocalLlmEngine.getLoadedContextSize();
        }
        else {
            if (config.loadMode == AiLocalConfig.LOAD_RAM) load = context.getString(R.string.ai_local_runtime_ram);
            else if (config.loadMode == AiLocalConfig.LOAD_MMAP) load = context.getString(R.string.ai_local_runtime_mmap);
            else load = context.getString(R.string.ai_local_runtime_auto);
            threads = AiLocalConfig.resolveThreads(config.threads,
                Runtime.getRuntime().availableProcessors());
            contextSize = config.contextSize;
        }
        return context.getString(R.string.ai_local_runtime_summary, load, threads, contextSize,
            config.maxTokens, config.temperature);
    }

}
