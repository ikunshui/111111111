package com.winlator.ai;

import android.content.Context;
import android.util.Log;

import com.winlator.deviceprofile.DeviceProfileFileLogger;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Small persistent log for local model loading / generation phases. */
public final class AiRunLog {
    private static final String TAG = "WinlatorAI";
    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 512L * 1024L;

    private AiRunLog() {}

    public static File file(Context context) {
        return new File(new File(context.getFilesDir(), "ai"), "ai-chat.log");
    }

    public static void log(Context context, String tag, String message) {
        String safe = message == null ? "" : message.replace('\n', ' ').replace('\r', ' ');
        Log.i(TAG, tag + ": " + safe);
        if (context == null) return;
        if (!DeviceProfileFileLogger.isAiLogEnabled()) return;
        DeviceProfileFileLogger.aiLog(tag + ": " + safe);
        synchronized (LOCK) {
            try {
                File file = file(context);
                File dir = file.getParentFile();
                if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
                if (file.length() > MAX_BYTES) {
                    byte[] tail = readTail(file, (int)(MAX_BYTES / 2));
                    try (FileOutputStream out = new FileOutputStream(file, false)) {
                        out.write(tail);
                    }
                }
                String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ENGLISH)
                    .format(new Date()) + " [" + tag + "] " + safe + "\n";
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                }
            }
            catch (Exception e) {
                Log.i(TAG, "log write failed: " + e);
            }
        }
    }

    private static byte[] readTail(File file, int keep) throws Exception {
        long skip = Math.max(0, file.length() - keep);
        try (InputStream in = new FileInputStream(file)) {
            long skipped = 0;
            while (skipped < skip) {
                long n = in.skip(skip - skipped);
                if (n <= 0) break;
                skipped += n;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }
}
