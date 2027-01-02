package com.winlator.ai;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

/**
 * Real local GGUF engine backed by llama.cpp. No native library is simulated or faked.
 * Runtime settings are read from {@link AiLocalSettings} so the same APK can be tuned on device.
 */
public final class LocalLlmEngine implements AiStreamingEngine {
    public interface LoadCallback {
        void onLoaded();
        void onFailed(Throwable error);
    }

    private static final Object LOCK = new Object();
    private static volatile long handle;
    private static volatile String loadedPath;
    private static volatile long loadedMtime;
    private static volatile long loadedSize;
    private static volatile int loadedLoadMode;
    private static volatile int loadedThreads;
    private static volatile int loadedContextSize;
    private static volatile boolean loadedUseMmap;

    private final Context context;
    private final File modelFile;

    public LocalLlmEngine(Context context) {
        this(context, AiModelManager.activeSpec(context));
    }

    public LocalLlmEngine(Context context, AiModelManager.ModelSpec spec) {
        this.context = context.getApplicationContext();
        this.modelFile = AiModelManager.modelFile(context, spec);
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
        AiLocalConfig config = AiLocalSettings.get(context);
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
            + " context=" + config.contextSize
            + " maxTokens=" + config.maxTokens
            + " temperature=" + config.temperature
            + " timeoutMs=" + timeoutMs);
        long started = System.currentTimeMillis();
        synchronized (LOCK) {
            try {
                ensureLoaded(config);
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
                String reply = LlamaBridge.generate(handle, prompt, config.maxTokens, config.temperature,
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

    /** Loads (or reloads) the current local model without blocking the UI thread. */
    public static void preloadAsync(Context context, AiModelManager.ModelSpec spec, boolean force,
                                    LoadCallback callback) {
        final Context app = context.getApplicationContext();
        if (spec == null || spec == AiModelManager.MODEL_API || spec.fileName == null) {
            if (callback != null) callback.onFailed(new IllegalStateException("模型文件不存在"));
            return;
        }
        new Thread(() -> {
            try {
                LocalLlmEngine engine = new LocalLlmEngine(app, spec);
                AiLocalConfig config = AiLocalSettings.get(app);
                synchronized (LOCK) {
                    if (force) freeHandleLocked();
                    engine.ensureLoaded(config);
                }
                if (callback != null) callback.onLoaded();
            }
            catch (Throwable e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                AiRunLog.log(app, "engine", "preload failed file=" + spec.fileName + " error=" + message);
                if (callback != null) callback.onFailed(e);
            }
        }, "ai-model-load").start();
    }

    /** True when the live native handle matches this model and the saved runtime settings. */
    public static boolean isLoadedFor(Context context, AiModelManager.ModelSpec spec) {
        if (context == null || spec == null || spec == AiModelManager.MODEL_API || handle == 0L) {
            return false;
        }
        File file = AiModelManager.modelFile(context, spec);
        if (file == null || !file.isFile()) return false;
        if (!file.getAbsolutePath().equals(loadedPath)) return false;
        if (file.lastModified() != loadedMtime || file.length() != loadedSize) return false;
        AiLocalConfig config = AiLocalSettings.get(context);
        int threads = AiLocalConfig.resolveThreads(config.threads,
            Runtime.getRuntime().availableProcessors());
        return loadedLoadMode == config.loadMode
            && loadedContextSize == config.contextSize
            && loadedThreads == threads;
    }

    public static boolean isUsingMmap() {
        return handle != 0L && loadedUseMmap;
    }

    public static int getLoadedThreads() {
        return loadedThreads;
    }

    public static int getLoadedContextSize() {
        return loadedContextSize;
    }

    private static void freeHandleLocked() {
        if (handle != 0L) LlamaBridge.freeModel(handle);
        handle = 0L;
        loadedPath = null;
        loadedMtime = 0L;
        loadedSize = 0L;
        loadedThreads = 0;
        loadedContextSize = 0;
        loadedUseMmap = false;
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

    private static String loadModeName(int loadMode) {
        if (loadMode == AiLocalConfig.LOAD_MMAP) return "mmap";
        if (loadMode == AiLocalConfig.LOAD_RAM) return "ram";
        return "auto";
    }

    private boolean matchesLoaded(AiLocalConfig config) {
        if (handle == 0L || !modelFile.getAbsolutePath().equals(loadedPath)) return false;
        if (modelFile.lastModified() != loadedMtime || modelFile.length() != loadedSize) return false;
        int threads = AiLocalConfig.resolveThreads(config.threads,
            Runtime.getRuntime().availableProcessors());
        return loadedLoadMode == config.loadMode
            && loadedContextSize == config.contextSize
            && loadedThreads == threads;
    }

    private void ensureLoaded(AiLocalConfig config) {
        if (matchesLoaded(config)) return;
        if (handle != 0L) freeHandleLocked();
        int cores = Runtime.getRuntime().availableProcessors();
        int threads = AiLocalConfig.resolveThreads(config.threads, cores);
        final long modelSize = modelFile.length();
        final long totalRam = memInfoBytes("MemTotal");
        final long availableRam = memInfoBytes("MemAvailable");
        boolean useMmap = AiLocalConfig.resolveUseMmap(config.loadMode, modelSize, totalRam, availableRam);
        AiRunLog.log(context, "engine", "model load start path=" + modelFile.getAbsolutePath()
            + " loadMode=" + loadModeName(config.loadMode)
            + " threads=" + threads
            + " context=" + config.contextSize
            + " useMmap=" + useMmap
            + " totalMB=" + (totalRam > 0 ? totalRam / 1024 / 1024 : 0)
            + " availMB=" + (availableRam > 0 ? availableRam / 1024 / 1024 : 0)
            + " libraryLoaded=" + LlamaBridge.isLoaded());
        long started = System.currentTimeMillis();
        try {
            handle = LlamaBridge.loadModel(modelFile.getAbsolutePath(), config.contextSize, threads, useMmap);
            if (handle == 0L) throw new IllegalStateException("model load returned 0");
        }
        catch (RuntimeException first) {
            if (useMmap) throw first;
            AiRunLog.log(context, "engine", "model load failed without mmap, retrying with mmap error=" + first);
            useMmap = true;
            handle = LlamaBridge.loadModel(modelFile.getAbsolutePath(), config.contextSize, threads, true);
            if (handle == 0L) throw new IllegalStateException("model load returned 0");
        }
        loadedPath = modelFile.getAbsolutePath();
        loadedMtime = modelFile.lastModified();
        loadedSize = modelFile.length();
        loadedLoadMode = config.loadMode;
        loadedThreads = threads;
        loadedContextSize = config.contextSize;
        loadedUseMmap = useMmap;
        AiRunLog.log(context, "engine", "model load done elapsedMs="
            + (System.currentTimeMillis() - started) + " handle=" + handle
            + " loadMode=" + loadModeName(config.loadMode)
            + " threads=" + threads
            + " context=" + config.contextSize
            + " useMmap=" + useMmap);
    }
}
