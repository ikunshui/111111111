package com.winlator.ai;

/** Thin JNI surface for the real llama.cpp backend (see app/src/main/cpp/ai/llama_jni.cpp). */
public final class LlamaBridge {
    private static boolean loaded;

    static {
        try {
            System.loadLibrary("llama_jni");
            loaded = true;
        }
        catch (Throwable ignored) {
        }
    }

    private LlamaBridge() {}

    public static boolean isLoaded() {
        return loaded;
    }

    public static long loadModel(String path, int contextSize, int threads) {
        if (!loaded) throw new IllegalStateException("libllama_jni.so 未加载");
        return nativeLoadModel(path, contextSize, threads);
    }

    public static void freeModel(long handle) {
        if (loaded && handle != 0L) nativeFreeModel(handle);
    }

    public static String generate(long handle, String prompt, int maxTokens, float temperature, int timeoutMs) {
        if (!loaded) throw new IllegalStateException("libllama_jni.so 未加载");
        return nativeGenerate(handle, prompt, maxTokens, temperature, timeoutMs);
    }

    public static void cancel() {
        if (loaded) nativeCancel();
    }

    private static native long nativeLoadModel(String path, int contextSize, int threads);
    private static native void nativeFreeModel(long handle);
    private static native String nativeGenerate(long handle, String prompt, int maxTokens, float temperature, int timeoutMs);
    private static native void nativeCancel();
}
