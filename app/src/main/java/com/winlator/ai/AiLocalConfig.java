package com.winlator.ai;

/** Pure-Java local model runtime settings and resolution rules. */
public final class AiLocalConfig {
    public static final int LOAD_AUTO = 0;
    public static final int LOAD_MMAP = 1;
    public static final int LOAD_RAM = 2;

    public static final int DEFAULT_CONTEXT = 2048;
    public static final int DEFAULT_MAX_TOKENS = 512;
    public static final float DEFAULT_TEMPERATURE = 0.2f;

    private static final long AUTO_MMAP_LIMIT = 2_200_000_000L;
    private static final long RAM_HEADROOM = 768L * 1024L * 1024L;

    public final int loadMode;
    public final int threads;
    public final int contextSize;
    public final int maxTokens;
    public final float temperature;

    public AiLocalConfig(int loadMode, int threads, int contextSize, int maxTokens, float temperature) {
        this.loadMode = clamp(loadMode, LOAD_AUTO, LOAD_RAM);
        this.threads = clamp(threads, 0, 8);
        this.contextSize = clamp(contextSize, 512, 8192);
        this.maxTokens = clamp(maxTokens, 16, 2048);
        this.temperature = Math.max(0f, Math.min(1f, temperature));
    }

    public static AiLocalConfig defaults() {
        return new AiLocalConfig(LOAD_AUTO, 0, DEFAULT_CONTEXT, DEFAULT_MAX_TOKENS,
            DEFAULT_TEMPERATURE);
    }

    /** Returns the number of worker threads after applying the device limit. */
    public static int resolveThreads(int requested, int cores) {
        int max = Math.max(1, Math.min(8, cores));
        if (requested <= 0) return Math.max(1, Math.min(4, max));
        return Math.max(1, Math.min(requested, max));
    }

    /**
     * Decides whether the model should be mmap-ed. Loading a small model fully into RAM avoids
     * page faults, but never at the cost of leaving the device without headroom.
     */
    public static boolean resolveUseMmap(int loadMode, long modelBytes, long totalRam,
                                         long availableRam) {
        if (loadMode == LOAD_MMAP) return true;
        if (loadMode == LOAD_RAM) return false;
        if (modelBytes <= 0 || modelBytes > AUTO_MMAP_LIMIT) return true;
        if (totalRam <= 0 || availableRam <= 0) return true;
        return availableRam < modelBytes + RAM_HEADROOM;
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
