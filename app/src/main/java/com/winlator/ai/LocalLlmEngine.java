package com.winlator.ai;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/** Real local GGUF engine backed by llama.cpp. No native library is simulated or faked. */
public final class LocalLlmEngine implements AiStreamingEngine {
    private static final Object LOCK = new Object();
    private static final long HIGH_RAM_BYTES = 6L * 1024L * 1024L * 1024L;
    private static final long LARGE_MODEL_BYTES = 2_200_000_000L;
    private static final long MMAP_MODEL_BYTES = 1_600_000_000L;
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
        return generateChat(systemPrompt, new String[]{"user"}, new String[]{userPrompt}, timeoutMs, null);
    }

    @Override
    public String generate(String systemPrompt, String userPrompt, long timeoutMs,
                           LlamaBridge.TokenSink sink) throws Exception {
        return generateChat(systemPrompt, new String[]{"user"}, new String[]{userPrompt}, timeoutMs, sink);
    }

    @Override
    public String generateChat(String systemPrompt, String[] roles, String[] contents,
                               long timeoutMs, LlamaBridge.TokenSink sink) throws Exception {
        if (modelFile == null || !modelFile.isFile()) throw new IllegalStateException("模型文件不存在");
        if (modelFile.length() < 1024L * 1024L) throw new IllegalStateException("模型文件不完整");
        int count = roles == null || contents == null ? 0 : Math.min(roles.length, contents.length);
        boolean hasSystem = systemPrompt != null && !systemPrompt.isEmpty();
        int total = count + (hasSystem ? 1 : 0);
        String[] allRoles = new String[total];
        String[] allContents = new String[total];
        int index = 0;
        if (hasSystem) {
            allRoles[index] = "system";
            allContents[index] = systemPrompt;
            index++;
        }
        for (int i = 0; i < count; i++) {
            allRoles[index] = roles[i] == null || roles[i].isEmpty() ? "user" : roles[i];
            allContents[index] = contents[i] == null ? "" : contents[i];
            index++;
        }
        AiRunLog.log(context, "engine", "generate start file=" + modelFile.getName()
            + " sizeMB=" + (modelFile.length() / 1024 / 1024)
            + " messages=" + count
            + " systemChars=" + (systemPrompt == null ? 0 : systemPrompt.length())
            + " timeoutMs=" + timeoutMs);
        long started = System.currentTimeMillis();
        synchronized (LOCK) {
            try {
                ensureLoaded();
                String prompt;
                try {
                    prompt = LlamaBridge.applyChatTemplate(handle, allRoles, allContents);
                    if (prompt == null || prompt.isEmpty()) throw new IllegalStateException("empty chat template result");
                    AiRunLog.log(context, "engine", "chat template ok messages=" + total
                        + " promptChars=" + (prompt == null ? 0 : prompt.length()));
                }
                catch (Throwable e) {
                    AiRunLog.log(context, "engine", "chat template failed, using fallback prompt error=" + e);
                    prompt = fallbackPrompt(systemPrompt, allRoles, allContents);
                    AiRunLog.log(context, "engine", "fallback prompt chars=" + prompt.length());
                }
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

    private static String fallbackPrompt(String systemPrompt, String[] roles, String[] contents) {
        StringBuilder prompt = new StringBuilder();
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            prompt.append(systemPrompt).append("\n\n");
        }
        for (int i = 0; i < roles.length; i++) {
            String role = roles[i] == null ? "user" : roles[i];
            if ("system".equals(role)) continue;
            prompt.append("assistant".equals(role) ? "助手：" : "用户：")
                .append(contents[i] == null ? "" : contents[i]).append('\n');
        }
        return prompt.append("助手：").toString();
    }

    private static long memInfoBytes(String key) {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith(key + ":")) continue;
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2) return Long.parseLong(parts[1]) * 1024L;
            }
        }
        catch (Exception ignored) {
        }
        return -1L;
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
        final long modelSize = modelFile.length();
        final long totalRam = memInfoBytes("MemTotal");
        final long availableRam = memInfoBytes("MemAvailable");
        // Loading weights into RAM avoids first-token stalls from mmap page faults. Use mmap
        // when the model is very large or when the phone may not have enough memory for it.
        boolean useMmap = modelSize > MMAP_MODEL_BYTES;
        if (modelSize <= LARGE_MODEL_BYTES && totalRam > 0 && availableRam > 0) {
            boolean highRam = totalRam >= HIGH_RAM_BYTES;
            boolean enoughAvailable = availableRam >= (long)(modelSize * 0.75f);
            useMmap = modelSize > MMAP_MODEL_BYTES && !(highRam && enoughAvailable);
        }
        AiRunLog.log(context, "engine", "model load start path=" + modelFile.getAbsolutePath()
            + " threads=" + threads + " useMmap=" + useMmap
            + " totalMB=" + (totalRam > 0 ? totalRam / 1024 / 1024 : 0)
            + " availMB=" + (availableRam > 0 ? availableRam / 1024 / 1024 : 0)
            + " libraryLoaded=" + LlamaBridge.isLoaded());
        long started = System.currentTimeMillis();
        try {
            handle = LlamaBridge.loadModel(modelFile.getAbsolutePath(), 4096, threads, useMmap);
            if (handle == 0L) throw new IllegalStateException("model load returned 0");
        }
        catch (RuntimeException first) {
            if (useMmap) throw first;
            AiRunLog.log(context, "engine", "model load failed without mmap, retrying with mmap error=" + first);
            useMmap = true;
            handle = LlamaBridge.loadModel(modelFile.getAbsolutePath(), 4096, threads, true);
            if (handle == 0L) throw new IllegalStateException("model load returned 0");
        }
        AiRunLog.log(context, "engine", "model load done elapsedMs="
            + (System.currentTimeMillis() - started) + " handle=" + handle + " useMmap=" + useMmap);
        loadedPath = modelFile.getAbsolutePath();
        loadedMtime = modelFile.lastModified();
        loadedSize = modelFile.length();
    }
}
