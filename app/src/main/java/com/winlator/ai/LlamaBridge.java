package com.winlator.ai;

/** Thin JNI surface for the real llama.cpp backend (see app/src/main/cpp/ai/llama_jni.cpp). */
public final class LlamaBridge {
    private static boolean loaded;

    public interface TokenSink {
        void onTokenBytes(byte[] bytes);
    }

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
        return loadModel(path, contextSize, threads, true);
    }

    public static long loadModel(String path, int contextSize, int threads, boolean useMmap) {
        if (!loaded) throw new IllegalStateException("libllama_jni.so 未加载");
        return nativeLoadModel(path, contextSize, threads, useMmap);
    }

    public static void freeModel(long handle) {
        if (loaded && handle != 0L) nativeFreeModel(handle);
    }

    public static String generate(long handle, String prompt, int maxTokens, float temperature, int timeoutMs) {
        return generate(handle, prompt, maxTokens, temperature, timeoutMs, null);
    }

    public static String generate(long handle, String prompt, int maxTokens, float temperature, int timeoutMs,
                                  TokenSink sink) {
        if (!loaded) throw new IllegalStateException("libllama_jni.so 未加载");
        return nativeGenerate(handle, prompt, maxTokens, temperature, timeoutMs, sink);
    }

    /** Formats role/content pairs with the chat template embedded in the loaded GGUF. */
    public static String applyChatTemplate(long handle, String[] roles, String[] contents) {
        if (!loaded) throw new IllegalStateException("libllama_jni.so 未加载");
        return nativeApplyChatTemplate(handle, roles, contents);
    }

    public static void cancel() {
        if (loaded) nativeCancel();
    }

    private static native long nativeLoadModel(String path, int contextSize, int threads, boolean useMmap);
    private static native void nativeFreeModel(long handle);
    private static native String nativeGenerate(long handle, String prompt, int maxTokens, float temperature,
                                                int timeoutMs, TokenSink sink);
    private static native String nativeApplyChatTemplate(long handle, String[] roles, String[] contents);
    private static native void nativeCancel();
}
