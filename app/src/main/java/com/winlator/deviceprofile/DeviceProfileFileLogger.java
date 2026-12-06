package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 测试版外部文件日志。按「模块 + 天」分文件：
 *
 *   device_profile_state_yyyyMMdd.log     状态机与弹窗判定，只有几行，专治"到底判没判闪退"
 *   device_profile_launch_yyyyMMdd.log    启动链路：应用/回滚、box64 rc 注入、备份
 *   device_profile_rules_yyyyMMdd.log     规则表加载、匹配结果
 *   device_profile_ui_yyyyMMdd.log        设备适配页预览
 *   device_profile_selftest_yyyyMMdd.log  自检程序的输出，物理隔离，永不出现在真机链路里
 *
 * 每行都带 [时间] [级别] [模块]，所以即使文件被合并或贴到聊天里也能认出出处。
 *
 * 约定：任何 IO 失败都静默吞掉，绝不向调用方抛异常，也绝不阻塞主流程；
 * 不申请权限、不弹窗，存储权限由测试版手动授予。
 */
public final class DeviceProfileFileLogger {
    public static final String DIR_PRIMARY = "/storage/emulated/0/Download/winlatorikunshui";
    public static final String DIR_FALLBACK = "/sdcard/Download/winlatorikunshui";

    /** 模块名。分文件后一个文件只装一件事，排查时不用在自检噪声里捞真机日志。 */
    public static final String SELFTEST = "SELFTEST";
    public static final String LAUNCH = "LAUNCH";
    public static final String RULES = "RULES";
    public static final String STATE = "STATE";
    public static final String UI = "UI";
    /** 归不到具体模块时的兜底模块，正常链路不该出现。 */
    public static final String GENERAL = "GENERAL";

    private static final Object LOCK = new Object();
    private static File resolvedDir;
    /** 自检运行期间打开：所有写入强制进 SELFTEST 文件，物理上不可能污染真机日志。 */
    private static volatile boolean selftestMode;

    private DeviceProfileFileLogger() {}

    public static void setSelftestMode(boolean enabled) {
        selftestMode = enabled;
    }

    public static boolean isSelftestMode() {
        return selftestMode;
    }

    public static void info(String tag, String content) {
        write(tag, "INFO", content);
    }

    public static void warn(String tag, String content) {
        write(tag, "WARN", content);
    }

    /** 异常日志：类名 + message + 完整堆栈，异常为 null 时只写内容。 */
    public static void error(String tag, String content, Throwable throwable) {
        StringBuilder sb = new StringBuilder(content == null ? "" : content);
        if (throwable != null) {
            sb.append(" | ").append(throwable.getClass().getName());
            if (throwable.getMessage() != null) sb.append(": ").append(throwable.getMessage());
            for (StackTraceElement element : throwable.getStackTrace()) {
                sb.append("\n    at ").append(element.toString());
            }
        }
        write(tag, "ERROR", sb.toString());
    }

    /** 只记录指纹摘要，不含序列号/IMEI 等敏感标识。 */
    public static void fingerprint(String tag, DeviceFingerprint fingerprint) {
        if (fingerprint == null) {
            write(tag, "INFO", "fingerprint=null");
            return;
        }
        String summary = "abi=" + fingerprint.get(DeviceFingerprint.ABI)
            + " api=" + fingerprint.get(DeviceFingerprint.ANDROID_API)
            + " cores=" + fingerprint.get(DeviceFingerprint.CPU_CORES)
            + " ramMb=" + fingerprint.get(DeviceFingerprint.RAM_MB)
            + " adreno=" + fingerprint.get(DeviceFingerprint.ADRENO_MODEL)
            + " renderer=" + fingerprint.get(DeviceFingerprint.GL_RENDERER)
            + " complete=" + fingerprint.isComplete();
        write(tag, "INFO", "fingerprint: " + summary);
    }

    /**
     * 模块对应的日志文件。给诊断/自检用：同一模块同一天永远是同一个文件。
     * 目录不可用时返回 null。
     */
    public static File fileFor(String tag) {
        File dir = directory();
        if (dir == null) return null;
        return new File(dir, "device_profile_" + moduleOf(tag) + "_" + dayOf(new Date()) + ".log");
    }

    private static void write(String tag, String level, String content) {
        try {
            File dir = directory();
            if (dir == null) return;

            Date now = new Date();
            File file = new File(dir, "device_profile_" + moduleOf(tag) + "_" + dayOf(now) + ".log");
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ENGLISH).format(now);
            String module = moduleOf(tag).toUpperCase(Locale.ENGLISH);

            String text = content == null ? "" : content;
            if (selftestMode && !SELFTEST.equalsIgnoreCase(module)) {
                // 保留原模块名，方便对照真机链路；文件本身固定在 selftest 里。
                text = "(was " + module + ") " + text;
            }
            StringBuilder lines = new StringBuilder();
            for (String line : text.split("\n", -1)) {
                lines.append('[').append(stamp).append("] [").append(level)
                     .append("] [").append(module).append("] ").append(line).append('\n');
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

    /** 模块名只允许字母数字下划线，防止调用方传进来的字符串变成路径。 */
    private static String moduleOf(String tag) {
        if (selftestMode) return SELFTEST.toLowerCase(Locale.ENGLISH);
        String value = tag == null ? "" : tag.trim();
        if (value.isEmpty()) return GENERAL.toLowerCase(Locale.ENGLISH);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length() && sb.length() < 16; i++) {
            char c = value.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        if (sb.length() == 0) return GENERAL.toLowerCase(Locale.ENGLISH);
        return sb.toString().toLowerCase(Locale.ENGLISH);
    }

    private static String dayOf(Date date) {
        return new SimpleDateFormat("yyyyMMdd", Locale.ENGLISH).format(date);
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
