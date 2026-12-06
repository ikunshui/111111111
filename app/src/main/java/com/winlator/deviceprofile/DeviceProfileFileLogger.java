package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 测试版外部文件日志。写入 Download/winlatorikunshui/device_profile_yyyyMMdd.log，
 * 纯追加、按天拆分、每行带时间戳与级别。
 *
 * 约定：任何 IO 失败都静默吞掉，绝不向调用方抛异常，也绝不阻塞主流程；
 * 不申请权限、不弹窗，存储权限由测试版手动授予。
 */
public final class DeviceProfileFileLogger {
    public static final String DIR_PRIMARY = "/storage/emulated/0/Download/winlatorikunshui";
    public static final String DIR_FALLBACK = "/sdcard/Download/winlatorikunshui";

    private static final Object LOCK = new Object();
    private static File resolvedDir;
    /** 自检程序用前缀把自己刷的日志和真机日志分开，否则 c7/c42 这类测试作用域会误导排查。 */
    private static volatile String tagPrefix = "";

    private DeviceProfileFileLogger() {}

    public static void setTagPrefix(String prefix) {
        tagPrefix = prefix == null ? "" : prefix;
    }

    public static String tagPrefix() {
        return tagPrefix;
    }

    public static void info(String content) {
        write("INFO", content);
    }

    public static void warn(String content) {
        write("WARN", content);
    }

    /** 异常日志：类名 + message + 完整堆栈，异常为 null 时只写内容。 */
    public static void error(String content, Throwable throwable) {
        StringBuilder sb = new StringBuilder(content == null ? "" : content);
        if (throwable != null) {
            sb.append(" | ").append(throwable.getClass().getName());
            if (throwable.getMessage() != null) sb.append(": ").append(throwable.getMessage());
            for (StackTraceElement element : throwable.getStackTrace()) {
                sb.append("\n    at ").append(element.toString());
            }
        }
        write("ERROR", sb.toString());
    }

    /** 只记录指纹摘要，不含序列号/IMEI 等敏感标识。 */
    public static void fingerprint(DeviceFingerprint fingerprint) {
        if (fingerprint == null) {
            write("INFO", "fingerprint=null");
            return;
        }
        String summary = "abi=" + fingerprint.get(DeviceFingerprint.ABI)
            + " api=" + fingerprint.get(DeviceFingerprint.ANDROID_API)
            + " cores=" + fingerprint.get(DeviceFingerprint.CPU_CORES)
            + " ramMb=" + fingerprint.get(DeviceFingerprint.RAM_MB)
            + " adreno=" + fingerprint.get(DeviceFingerprint.ADRENO_MODEL)
            + " renderer=" + fingerprint.get(DeviceFingerprint.GL_RENDERER)
            + " complete=" + fingerprint.isComplete();
        write("INFO", "fingerprint: " + summary);
    }

    private static void write(String level, String content) {
        try {
            File dir = directory();
            if (dir == null) return;

            Date now = new Date();
            String day = new SimpleDateFormat("yyyyMMdd", Locale.ENGLISH).format(now);
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ENGLISH).format(now);
            File file = new File(dir, "device_profile_"+day+".log");

            String text = content == null ? "" : tagPrefix + content;
            StringBuilder lines = new StringBuilder();
            for (String line : text.split("\n", -1)) {
                lines.append('[').append(stamp).append("] [").append(level).append("] ").append(line).append('\n');
            }

            synchronized (LOCK) {
                FileWriter writer = null;
                try {
                    writer = new FileWriter(file, true);
                    writer.write(lines.toString());
                    writer.flush();
                }
                finally {
                    if (writer != null) writer.close();
                }
            }
        }
        catch (Throwable ignored) {
            // 测试版日志失败必须静默，不影响主流程
        }
    }

    private static File directory() {
        File cached = resolvedDir;
        if (cached != null && cached.isDirectory()) return cached;
        synchronized (LOCK) {
            if (resolvedDir != null && resolvedDir.isDirectory()) return resolvedDir;
            for (String path : new String[]{DIR_PRIMARY, DIR_FALLBACK}) {
                try {
                    File dir = new File(path);
                    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) continue;
                    resolvedDir = dir;
                    return dir;
                }
                catch (Throwable ignored) {
                }
            }
            return null;
        }
    }
}
