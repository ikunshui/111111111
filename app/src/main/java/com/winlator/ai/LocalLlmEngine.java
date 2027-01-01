package com.winlator.ai;

import android.content.Context;

import java.io.File;

/** Real local GGUF engine backed by llama.cpp. No native library is simulated or faked. */
public final class LocalLlmEngine implements AiStreamingEngine {
    private static final Object LOCK = new Object();
    private static long handle;
    private static String loadedPath;
    private static long loadedMtime;
    private static long loadedSize;

    private final Context context;
    private final File modelFile;

    public LocalLlmEngine(Context context) {
        this.context = context.getApplicationContext();
        this.modelFile = AiModelManager.modelFile(context);
    }

    @Override
    public String generate(String systemPrompt, String userPrompt, long timeoutMs) throws Exception {
        return generate(systemPrompt, userPrompt, timeoutMs, null);
    }

    @Override
    public String generate(String systemPrompt, String userPrompt, long timeoutMs,
                           LlamaBridge.TokenSink sink) throws Exception {
        if (modelFile == null || !modelFile.isFile()) throw new IllegalStateException("模型文件不存在");
        if (modelFile.length() < 1024L * 1024L) throw new IllegalStateException("模型文件不完整");
        AiRunLog.log(context, "engine", "generate start file=" + modelFile.getName()
            + " sizeMB=" + (modelFile.length() / 1024 / 1024)
            + " promptChars=" + (systemPrompt.length() + userPrompt.length())
            + " timeoutMs=" + timeoutMs);
        long started = System.currentTimeMillis();
        synchronized (LOCK) {
            try {
                ensureLoaded();
                String prompt = "<|im_start|>system\n" + systemPrompt
                    + "<|im_end|>\n<|im_start|>user\n" + userPrompt
                    + "<|im_end|>\n<|im_start|>assistant\n";
                String reply = LlamaBridge.generate(handle, prompt, 512, 0.2f,
                    (int)Math.max(1000L, timeoutMs), sink);
                AiRunLog.log(context, "engine", "generate done elapsedMs="
                    + (System.currentTimeMillis() - started) + " replyChars=" + (reply == null ? 0 : reply.length()));
                return reply;
            }
            catch (Throwable e) {
                AiRunLog.log(context, "engine", "generate failed elapsedMs="
                    + (System.currentTimeMillis() - started) + " error=" + e);
                throw e;
            }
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
        // 小模型直接把权重读进内存，避免低内存平板上每次推理都从闪存懒加载权重。
        boolean useMmap = modelFile.length() > 1_600_000_000L;
        AiRunLog.log(context, "engine", "model load start path=" + modelFile.getAbsolutePath()
            + " threads=" + threads + " useMmap=" + useMmap + " libraryLoaded=" + LlamaBridge.isLoaded());
        long started = System.currentTimeMillis();
        handle = LlamaBridge.loadModel(modelFile.getAbsolutePath(), 4096, threads, useMmap);
        AiRunLog.log(context, "engine", "model load done elapsedMs="
            + (System.currentTimeMillis() - started) + " handle=" + handle);
        loadedPath = modelFile.getAbsolutePath();
        loadedMtime = modelFile.lastModified();
        loadedSize = modelFile.length();
    }
}
