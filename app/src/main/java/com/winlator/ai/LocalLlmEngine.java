package com.winlator.ai;

import android.content.Context;

import java.io.File;

/** Real local GGUF engine backed by llama.cpp. No native library is simulated or faked. */
public final class LocalLlmEngine implements AiRawEngine {
    private static final Object LOCK = new Object();
    private static long handle;
    private static String loadedPath;
    private static long loadedMtime;
    private static long loadedSize;

    private final File modelFile;

    public LocalLlmEngine(Context context) {
        this.modelFile = AiModelManager.modelFile(context);
    }

    @Override
    public String generate(String systemPrompt, String userPrompt, long timeoutMs) throws Exception {
        if (modelFile == null || !modelFile.isFile()) throw new IllegalStateException("模型文件不存在");
        if (modelFile.length() < 1024L * 1024L) throw new IllegalStateException("模型文件不完整");
        synchronized (LOCK) {
            ensureLoaded();
            String prompt = "<|im_start|>system\n" + systemPrompt
                + "<|im_end|>\n<|im_start|>user\n" + userPrompt
                + "<|im_end|>\n<|im_start|>assistant\n";
            return LlamaBridge.generate(handle, prompt, 512, 0.2f, (int)Math.max(1000L, timeoutMs));
        }
    }

    private void ensureLoaded() {
        if (handle != 0L && modelFile.getAbsolutePath().equals(loadedPath)
            && modelFile.lastModified() == loadedMtime && modelFile.length() == loadedSize) {
            return;
        }
        if (handle != 0L) {
            LlamaBridge.freeModel(handle);
            handle = 0L;
        }
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        handle = LlamaBridge.loadModel(modelFile.getAbsolutePath(), 4096, threads);
        loadedPath = modelFile.getAbsolutePath();
        loadedMtime = modelFile.lastModified();
        loadedSize = modelFile.length();
    }
}
