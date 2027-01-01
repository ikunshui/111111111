package com.winlator.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;

import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Model files are never bundled in the APK. Download only starts from an explicit UI click.
 */
public final class AiModelManager {
    public static final int SOURCE_GITHUB = 0;
    public static final int SOURCE_MODELSCOPE = 1;

    public static final class ModelSpec {
        public final String id;
        public final String displayName;
        public final String fileName;
        public final long expectedBytes;
        public final String modelscopeUrl;
        public final String githubUrl;

        ModelSpec(String id, String displayName, String fileName, long expectedBytes,
                  String modelscopeUrl, String githubUrl) {
            this.id = id;
            this.displayName = displayName;
            this.fileName = fileName;
            this.expectedBytes = expectedBytes;
            this.modelscopeUrl = modelscopeUrl;
            this.githubUrl = githubUrl;
        }

        public boolean hasGithub() {
            return githubUrl != null && !githubUrl.isEmpty();
        }
    }

    public static final ModelSpec MODEL_1_5B = new ModelSpec(
        "qwen2.5-1.5b", "Qwen2.5 1.5B",
        "Qwen2.5-1.5B-Instruct-Q4_K_M.gguf", 986_048_512L,
        "https://www.modelscope.cn/models/second-state/Qwen2.5-1.5B-Instruct-GGUF/resolve/master/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf",
        null);
    public static final ModelSpec MODEL_3B = new ModelSpec(
        "qwen2.5-3b", "Qwen2.5 3B",
        "Qwen2.5-3B-Instruct-Q4_K_M.gguf", 1_929_903_008L,
        "https://www.modelscope.cn/models/second-state/Qwen2.5-3B-Instruct-GGUF/resolve/master/Qwen2.5-3B-Instruct-Q4_K_M.gguf",
        "https://github.com/ikunshui/111111111/releases/download/v1.0-beta/Qwen2.5-3B-Instruct-Q4_K_M.gguf");
    public static final ModelSpec MODEL_API = new ModelSpec(
        "api", "API 密钥", null, 0L, null, null);
    public static final ModelSpec MODEL_CUSTOM = new ModelSpec(
        "custom", "自选模型", "custom-model.gguf", 0L, null, null);
    public static final ModelSpec[] MODELS = new ModelSpec[]{MODEL_API, MODEL_3B, MODEL_1_5B, MODEL_CUSTOM};

    /** Legacy names kept for older call sites. */
    public static final String DEFAULT_MODEL_NAME = MODEL_3B.fileName;
    public static final long EXPECTED_BYTES = MODEL_3B.expectedBytes;
    public static final String GITHUB_URL = MODEL_3B.githubUrl;
    public static final String MODELSCOPE_URL = MODEL_3B.modelscopeUrl;
    private static final String PREF_ACTIVE_MODEL = "ai_active_model_id";
    private static final long FREE_SPACE_MARGIN = 128L * 1024L * 1024L;
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile boolean PAUSED;
    private static volatile boolean CANCELLED;
    private static volatile boolean DOWNLOAD_TASK;
    private static volatile boolean IMPORT_TASK;
    private static volatile HttpURLConnection ACTIVE_CONNECTION;
    private static volatile ModelSpec CURRENT_SPEC;

    public interface Listener {
        void onProgress(long done, long total, int source);
        void onSuccess(File file);
        void onError(String message);
        void onPaused();
        void onCancelled();
    }

    public static final class Status {
        public final boolean exists;
        public final boolean partial;
        public final long size;
        public final long partialSize;
        public final boolean validGguf;
        public final long expectedBytes;

        Status(boolean exists, boolean partial, long size, long partialSize, boolean validGguf, long expectedBytes) {
            this.exists = exists;
            this.partial = partial;
            this.size = size;
            this.partialSize = partialSize;
            this.validGguf = validGguf;
            this.expectedBytes = expectedBytes;
        }

        public String describe() {
            if (expectedBytes <= 0) {
                if (exists) return "本地模型已就绪（" + (size / 1024 / 1024) + " MB）";
                return "未安装本地模型";
            }
            if (exists && !validGguf) return "本地模型文件头无效，请重新下载或导入";
            if (exists) return "本地模型已就绪（" + (size / 1024 / 1024) + " MB）";
            if (partial) {
                return "已下载 " + (partialSize / 1024 / 1024) + " MB / 约 "
                    + (expectedBytes / 1024 / 1024) + " MB，可继续下载";
            }
            return "未安装本地模型";
        }
    }

    private AiModelManager() {}

    public static ModelSpec specById(String id) {
        if (id == null) return null;
        for (ModelSpec spec : MODELS) {
            if (spec.id.equals(id)) return spec;
        }
        return null;
    }

    public static ModelSpec activeSpec(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        ModelSpec spec = specById(prefs.getString(PREF_ACTIVE_MODEL, null));
        if (spec != null) return spec;
        if (AiApiConfig.isReady(context)) return MODEL_API;
        if (status(context, MODEL_1_5B).exists) return MODEL_1_5B;
        if (status(context, MODEL_3B).exists) return MODEL_3B;
        return MODEL_API;
    }

    public static void setActiveSpec(Context context, ModelSpec spec) {
        if (spec == null) return;
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit().putString(PREF_ACTIVE_MODEL, spec.id).apply();
    }

    public static File modelDir(Context context) {
        return new File(context.getFilesDir(), "models");
    }

    public static File modelFile(Context context, ModelSpec spec) {
        if (spec == null || spec.fileName == null) return null;
        return new File(modelDir(context), spec.fileName);
    }

    public static File modelFile(Context context) {
        return modelFile(context, activeSpec(context));
    }

    public static File partFile(Context context, ModelSpec spec) {
        if (spec == null || spec.fileName == null) return null;
        return new File(modelDir(context), spec.fileName + ".part");
    }

    public static File partFile(Context context) {
        return partFile(context, activeSpec(context));
    }

    public static File importPartFile(Context context, ModelSpec spec) {
        if (spec == null || spec.fileName == null) return null;
        return new File(modelDir(context), spec.fileName + ".import.part");
    }

    public static Status status(Context context, ModelSpec spec) {
        if (spec == null || spec.fileName == null) {
            return new Status(false, false, 0L, 0L, false, 0L);
        }
        File model = modelFile(context, spec);
        File part = partFile(context, spec);
        boolean exists = model.isFile() && model.length() > 0;
        return new Status(exists, part.isFile() && part.length() > 0,
            exists ? model.length() : 0, part.isFile() ? part.length() : 0,
            exists && isGguf(model), spec.expectedBytes);
    }

    public static Status status(Context context) {
        return status(context, activeSpec(context));
    }

    public static boolean isBusy() {
        return BUSY.get();
    }

    public static boolean isDownloading() {
        return BUSY.get() && DOWNLOAD_TASK;
    }

    public static boolean isImporting() {
        return BUSY.get() && IMPORT_TASK;
    }

    public static void pauseDownload() {
        if (!isDownloading()) return;
        PAUSED = true;
        HttpURLConnection connection = ACTIVE_CONNECTION;
        if (connection != null) connection.disconnect();
    }

    public static void cancelDownload(Context context, ModelSpec spec) {
        if (spec == null || spec.fileName == null) return;
        if (isDownloading() && CURRENT_SPEC != null && CURRENT_SPEC.id.equals(spec.id)) {
            CANCELLED = true;
            PAUSED = false;
            HttpURLConnection connection = ACTIVE_CONNECTION;
            if (connection != null) connection.disconnect();
        }
        else {
            File part = partFile(context, spec);
            if (part.exists()) part.delete();
        }
    }

    public static void cancelDownload(Context context) {
        cancelDownload(context, activeSpec(context));
    }

    public static void deleteModel(Context context, ModelSpec spec) {
        if (spec == null || spec.fileName == null) return;
        File model = modelFile(context, spec);
        File part = partFile(context, spec);
        if (model.exists()) model.delete();
        if (part.exists()) part.delete();
        File importPart = importPartFile(context, spec);
        if (importPart.exists()) importPart.delete();
    }

    public static void deleteModel(Context context) {
        deleteModel(context, activeSpec(context));
    }

    public static void downloadAsync(Context context, Listener listener) {
        downloadAsync(context, activeSpec(context), SOURCE_MODELSCOPE, listener);
    }

    public static void downloadAsync(Context context, int source, Listener listener) {
        downloadAsync(context, activeSpec(context), source, listener);
    }

    public static void downloadAsync(Context context, ModelSpec spec, int source, Listener listener) {
        final Context app = context.getApplicationContext();
        if (spec == null || spec.modelscopeUrl == null || spec.fileName == null) {
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("该模型不支持在线下载"));
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("已有模型任务正在进行"));
            return;
        }
        if (source == SOURCE_GITHUB && !spec.hasGithub()) {
            BUSY.set(false);
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("该模型没有 GitHub 下载源，请使用 ModelScope"));
            return;
        }
        final boolean useGitHub = source == SOURCE_GITHUB;
        final int sourceCode = useGitHub ? SOURCE_GITHUB : SOURCE_MODELSCOPE;
        final String url = useGitHub ? spec.githubUrl : spec.modelscopeUrl;
        PAUSED = false;
        CANCELLED = false;
        DOWNLOAD_TASK = true;
        IMPORT_TASK = false;
        CURRENT_SPEC = spec;
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                File dir = modelDir(app);
                if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("无法创建模型目录");
                File existing = modelFile(app, spec);
                if (existing.isFile() && existing.length() == spec.expectedBytes && isGguf(existing)) {
                    main.post(() -> listener.onSuccess(existing));
                    return;
                }
                File part = partFile(app, spec);
                long pos = part.isFile() ? part.length() : 0;
                long needed = Math.max(0, spec.expectedBytes - pos);
                long available = new StatFs(dir.getAbsolutePath()).getAvailableBytes();
                if (available < needed + FREE_SPACE_MARGIN) {
                    throw new java.io.IOException("剩余空间不足，至少还需要 " + ((needed + FREE_SPACE_MARGIN) / 1024 / 1024) + " MB");
                }
                fetch(app, spec, url, spec.expectedBytes, sourceCode, listener, main);
                main.post(() -> listener.onSuccess(modelFile(app, spec)));
            }
            catch (Exception e) {
                if (CANCELLED) {
                    File part = partFile(app, spec);
                    if (part.exists()) part.delete();
                    main.post(listener::onCancelled);
                }
                else if (PAUSED) {
                    main.post(listener::onPaused);
                }
                else {
                    String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    main.post(() -> listener.onError(message));
                }
            }
            finally {
                ACTIVE_CONNECTION = null;
                DOWNLOAD_TASK = false;
                BUSY.set(false);
                CURRENT_SPEC = null;
            }
        }, "ai-model-download").start();
    }

    private static void fetch(Context context, ModelSpec spec, String urlText, long expected, int source,
                              Listener listener, Handler main) throws Exception {
        File part = partFile(context, spec);
        File model = modelFile(context, spec);
        long pos = part.isFile() ? part.length() : 0;
        if (pos == expected) {
            if (!part.renameTo(model)) throw new java.io.IOException("无法完成模型文件重命名");
            return;
        }
        if (CANCELLED) throw new java.io.IOException("cancelled");
        HttpURLConnection connection = (HttpURLConnection)new URL(urlText).openConnection();
        ACTIVE_CONNECTION = connection;
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(30_000);
        connection.setReadTimeout(60_000);
        connection.setRequestProperty("User-Agent", "Winlator-AI/1.0");
        connection.setRequestProperty("Accept-Encoding", "identity");
        if (pos > 0) connection.setRequestProperty("Range", "bytes=" + pos + "-");
        try {
            int code = connection.getResponseCode();
            if (code == 416 && pos == expected) {
                if (!part.renameTo(model)) throw new java.io.IOException("无法完成模型文件重命名");
                return;
            }
            if (code != 200 && code != 206) throw new java.io.IOException("HTTP " + code);
            boolean append = code == 206 && pos > 0;
            if (!append) pos = 0;
            long total = expected;
            long contentLength = connection.getContentLengthLong();
            if (contentLength > 0) total = append ? pos + contentLength : contentLength;
            long lastReport = 0L;
            long lastTime = 0L;
            try (InputStream in = connection.getInputStream();
                 OutputStream out = new FileOutputStream(part, append)) {
                byte[] buffer = new byte[1024 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (CANCELLED || PAUSED) throw new java.io.IOException("interrupted");
                    out.write(buffer, 0, read);
                    pos += read;
                    long now = System.currentTimeMillis();
                    if (now - lastTime > 400) {
                        lastTime = now;
                        final long done = pos;
                        final long shownTotal = total;
                        main.post(() -> listener.onProgress(done, shownTotal, source));
                    }
                }
                out.flush();
            }
            if (pos != expected) throw new java.io.IOException("文件大小不完整：" + pos + "/" + expected);
            final long done = pos;
            main.post(() -> listener.onProgress(done, expected, source));
            if (!part.renameTo(model)) throw new java.io.IOException("无法完成模型文件重命名");
        }
        finally {
            ACTIVE_CONNECTION = null;
            connection.disconnect();
        }
    }

    public static void importAsync(Context context, Uri uri, Listener listener) {
        importAsync(context, uri, activeSpec(context), listener);
    }

    public static void importAsync(Context context, Uri uri, ModelSpec spec, Listener listener) {
        final Context app = context.getApplicationContext();
        if (spec == null || spec.fileName == null) {
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("该模型不支持本地导入"));
            return;
        }
        if (!BUSY.compareAndSet(false, true)) {
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("已有模型任务正在进行"));
            return;
        }
        PAUSED = false;
        CANCELLED = false;
        DOWNLOAD_TASK = false;
        IMPORT_TASK = true;
        CURRENT_SPEC = spec;
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            File dir = modelDir(app);
            File part = importPartFile(app, spec);
            File model = modelFile(app, spec);
            try {
                if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("无法创建模型目录");
                long total = -1;
                try (android.content.res.AssetFileDescriptor afd = app.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                    if (afd != null) total = afd.getLength();
                }
                catch (Exception ignored) {
                }
                if (total > 0) {
                    long available = new StatFs(dir.getAbsolutePath()).getAvailableBytes();
                    if (available < total + FREE_SPACE_MARGIN) {
                        throw new java.io.IOException("剩余空间不足，至少还需要 " + ((total + FREE_SPACE_MARGIN) / 1024 / 1024) + " MB");
                    }
                }
                try (InputStream in = app.getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(part)) {
                    if (in == null) throw new java.io.IOException("无法读取所选文件");
                    byte[] buffer = new byte[1024 * 1024];
                    long done = 0L;
                    long lastTime = 0L;
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                        done += read;
                        long now = System.currentTimeMillis();
                        if (now - lastTime > 400) {
                            lastTime = now;
                            final long shownDone = done;
                            final long shownTotal = total;
                            main.post(() -> listener.onProgress(shownDone, shownTotal, 2));
                        }
                    }
                    out.flush();
                }
                if (!isGguf(part)) throw new java.io.IOException("所选文件不是有效的 GGUF 文件");
                if (model.exists()) model.delete();
                File downloadPart = partFile(app, spec);
                if (downloadPart.exists()) downloadPart.delete();
                if (!part.renameTo(model)) throw new java.io.IOException("无法保存导入的模型");
                main.post(() -> listener.onSuccess(model));
            }
            catch (Exception e) {
                if (part.exists()) part.delete();
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                main.post(() -> listener.onError(message));
            }
            finally {
                IMPORT_TASK = false;
                BUSY.set(false);
                CURRENT_SPEC = null;
            }
        }, "ai-model-import").start();
    }

    public static boolean isGguf(File file) {
        if (file == null || !file.isFile() || file.length() < 4) return false;
        try (InputStream in = new FileInputStream(file)) {
            byte[] magic = new byte[4];
            if (in.read(magic) != 4) return false;
            return magic[0] == 'G' && magic[1] == 'G' && magic[2] == 'U' && magic[3] == 'F';
        }
        catch (Exception e) {
            return false;
        }
    }
}
