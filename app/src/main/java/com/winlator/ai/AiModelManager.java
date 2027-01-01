package com.winlator.ai;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Model files are never bundled in the APK. Download only starts from an explicit Settings click.
 */
public final class AiModelManager {
    public static final String DEFAULT_MODEL_NAME = "Qwen2.5-3B-Instruct-Q4_K_M.gguf";
    public static final long EXPECTED_BYTES = 1_929_903_008L;
    public static final String GITHUB_URL = "https://github.com/ikunshui/111111111/releases/download/v1.0-beta/" + DEFAULT_MODEL_NAME;
    public static final String MODELSCOPE_URL = "https://www.modelscope.cn/models/second-state/Qwen2.5-3B-Instruct-GGUF/resolve/master/" + DEFAULT_MODEL_NAME;
    private static final long FREE_SPACE_MARGIN = 128L * 1024L * 1024L;
    public static final int SOURCE_GITHUB = 0;
    public static final int SOURCE_MODELSCOPE = 1;
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile boolean PAUSED;
    private static volatile boolean CANCELLED;
    private static volatile boolean DOWNLOAD_TASK;
    private static volatile boolean IMPORT_TASK;
    private static volatile HttpURLConnection ACTIVE_CONNECTION;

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

        Status(boolean exists, boolean partial, long size, long partialSize, boolean validGguf) {
            this.exists = exists;
            this.partial = partial;
            this.size = size;
            this.partialSize = partialSize;
            this.validGguf = validGguf;
        }

        public String describe() {
            if (exists && !validGguf) return "本地模型文件头无效，请重新下载或导入";
            if (exists) return "本地模型已就绪（" + (size / 1024 / 1024) + " MB）";
            if (partial) return "已下载 " + (partialSize / 1024 / 1024) + " MB / 约 1840 MB，可继续下载";
            return "未安装本地模型";
        }
    }

    private AiModelManager() {}

    public static File modelDir(Context context) {
        return new File(context.getFilesDir(), "models");
    }

    public static File modelFile(Context context) {
        return new File(modelDir(context), DEFAULT_MODEL_NAME);
    }

    public static File partFile(Context context) {
        return new File(modelDir(context), DEFAULT_MODEL_NAME + ".part");
    }

    public static Status status(Context context) {
        File model = modelFile(context);
        File part = partFile(context);
        boolean exists = model.isFile() && model.length() > 0;
        return new Status(exists, part.isFile() && part.length() > 0,
            exists ? model.length() : 0, part.isFile() ? part.length() : 0,
            exists && isGguf(model));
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

    public static void cancelDownload(Context context) {
        if (isDownloading()) {
            CANCELLED = true;
            PAUSED = false;
            HttpURLConnection connection = ACTIVE_CONNECTION;
            if (connection != null) connection.disconnect();
        }
        else {
            File part = partFile(context);
            if (part.exists()) part.delete();
        }
    }

    public static void deleteModel(Context context) {
        File model = modelFile(context);
        File part = partFile(context);
        if (model.exists()) model.delete();
        if (part.exists()) part.delete();
        File importPart = new File(modelDir(context), DEFAULT_MODEL_NAME + ".import.part");
        if (importPart.exists()) importPart.delete();
    }

    public static void downloadAsync(Context context, Listener listener) {
        downloadAsync(context, SOURCE_MODELSCOPE, listener);
    }

    public static void downloadAsync(Context context, int source, Listener listener) {
        final Context app = context.getApplicationContext();
        if (!BUSY.compareAndSet(false, true)) {
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("已有模型任务正在进行"));
            return;
        }
        final boolean useGitHub = source == SOURCE_GITHUB;
        final int sourceCode = useGitHub ? SOURCE_GITHUB : SOURCE_MODELSCOPE;
        final String url = useGitHub ? GITHUB_URL : MODELSCOPE_URL;
        PAUSED = false;
        CANCELLED = false;
        DOWNLOAD_TASK = true;
        IMPORT_TASK = false;
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                File dir = modelDir(app);
                if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("无法创建模型目录");
                File existing = modelFile(app);
                if (existing.isFile() && existing.length() == EXPECTED_BYTES && isGguf(existing)) {
                    main.post(() -> listener.onSuccess(existing));
                    return;
                }
                File part = partFile(app);
                long pos = part.isFile() ? part.length() : 0;
                long needed = Math.max(0, EXPECTED_BYTES - pos);
                long available = new StatFs(dir.getAbsolutePath()).getAvailableBytes();
                if (available < needed + FREE_SPACE_MARGIN) {
                    throw new java.io.IOException("剩余空间不足，至少还需要 " + ((needed + FREE_SPACE_MARGIN) / 1024 / 1024) + " MB");
                }
                fetch(app, url, EXPECTED_BYTES, sourceCode, listener, main);
                main.post(() -> listener.onSuccess(modelFile(app)));
            }
            catch (Exception e) {
                if (CANCELLED) {
                    File part = partFile(app);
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
            }
        }, "ai-model-download").start();
    }

    private static void fetch(Context context, String urlText, long expected, int source,
                              Listener listener, Handler main) throws Exception {
        File part = partFile(context);
        File model = modelFile(context);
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
        final Context app = context.getApplicationContext();
        if (!BUSY.compareAndSet(false, true)) {
            new Handler(Looper.getMainLooper()).post(() -> listener.onError("已有模型任务正在进行"));
            return;
        }
        PAUSED = false;
        CANCELLED = false;
        DOWNLOAD_TASK = false;
        IMPORT_TASK = true;
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            File dir = modelDir(app);
            File part = new File(dir, DEFAULT_MODEL_NAME + ".import.part");
            File model = modelFile(app);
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
                File downloadPart = partFile(app);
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
