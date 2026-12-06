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
 * 落盘位置按"能不能写"自动选，绝不假设有存储权限：
 *   1. Download/winlatorikunshui（有权限时用户能直接拿到）
 *   2. /sdcard/Download/winlatorikunshui（老路径兜底）
 *   3. App 私有目录 files/deviceprofile/logs（永远可写，没权限也能留证据）
 * 选中前会真的写一个探针文件验证，所以"目录存在但不可写"不会导致日志全丢。
 *
 * 约定：任何 IO 失败都静默吞掉，绝不向调用方抛异常，也绝不阻塞主流程；
 * 不申请权限、不弹窗。单个文件超过 MAX_FILE_BYTES 会滚成 .1，避免撑爆存储。
 */
public final class DeviceProfileFileLogger {
    public static final String DIR_PRIMARY = "/storage/emulated/0/Download/winlatorikunshui";
    public static final String DIR_FALLBACK = "/sdcard/Download/winlatorikunshui";
    /** 单个日志文件上限，超过后滚成 .1（只保留一代，避免无限增长）。 */
    private static final long MAX_FILE_BYTES = 2L * 1024L * 1024L;
    /** 私有兜底目录在 files/ 下的名字。 */
    private static final String PRIVATE_SUBDIR = "deviceprofile/logs";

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
    /** App 私有兜底目录；由 init() 注入，没有它就只能用外部目录。 */
    private static volatile String privateDirPath;
    /** 用户开关：关掉之后一行都不写。 */
    private static volatile boolean enabled = true;
    /** 自检运行期间打开：所有写入强制进 SELFTEST 文件，物理上不可能污染真机日志。 */
    private static volatile boolean selftestMode;

    private DeviceProfileFileLogger() {}

    /**
     * 必须在写日志之前调用一次（MainActivity / XServerDisplayActivity 的 onCreate）。
     * 只取 files 目录路径，不持有 Context，避免泄漏。
     */
    public static void init(android.content.Context context) {
        if (context == null) return;
        try {
            android.content.Context app = context.getApplicationContext();
            java.io.File files = (app != null ? app : context).getFilesDir();
            if (files == null) return;
            // 尊重用户在设备适配页关掉的开关：不读这一下的话，
            // 关掉日志后下次启动又会因为静态默认值 true 偷偷写。
            try {
                enabled = (app != null ? app : context)
                    .getSharedPreferences("device_profile", android.content.Context.MODE_PRIVATE)
                    .getBoolean("diagnostic_log", true);
            }
            catch (Throwable ignored) {
            }

            String path = new java.io.File(files, PRIVATE_SUBDIR).getAbsolutePath();
            if (!path.equals(privateDirPath)) {
                privateDirPath = path;
                synchronized (LOCK) {
                    resolvedDir = null;
                }
            }
        }
        catch (Throwable ignored) {
        }
    }

    public static void setEnabled(boolean on) {
        enabled = on;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** 当前实际使用的目录；排查"日志去哪了"时用。 */
    public static File currentDir() {
        return directory();
    }

    /** 可写的 Download 目录（没有权限时返回 null），导出用。 */
    public static File downloadDir() {
        for (String path : new String[]{DIR_PRIMARY, DIR_FALLBACK}) {
            try {
                File dir = new File(path);
                if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) continue;
                if (isWritable(dir)) return dir;
            }
            catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 把当前目录里的日志复制到 targetDir，返回复制的文件数。
     * 用户把日志写在私有目录时，没有它就只能靠 adb 或 root 才能拿到。
     */
    public static int exportTo(File targetDir) {
        if (targetDir == null) return 0;
        File source = directory();
        if (source == null || !source.isDirectory()) return 0;
        if (source.getAbsolutePath().equals(targetDir.getAbsolutePath())) return 0;
        if (!targetDir.isDirectory() && !targetDir.mkdirs() && !targetDir.isDirectory()) return 0;

        File[] files = source.listFiles();
        if (files == null) return 0;
        int copied = 0;
        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            if (!file.getName().startsWith("device_profile_")) continue;
            try (java.io.InputStream in = new java.io.FileInputStream(file);
                 java.io.OutputStream out = new java.io.FileOutputStream(new File(targetDir, file.getName()))) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
                copied++;
            }
            catch (Throwable ignored) {
            }
        }
        return copied;
    }

    public static void setSelftestMode(boolean on) {
        selftestMode = on;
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
        if (!enabled) return;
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
                rotateIfNeeded(file);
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
            for (String path : candidates()) {
                try {
                    File dir = new File(path);
                    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) continue;
                    if (!isWritable(dir)) continue;
                    resolvedDir = dir;
                    return dir;
                }
                catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    private static String[] candidates() {
        String privateDir = privateDirPath;
        if (privateDir == null || privateDir.isEmpty()) {
            return new String[]{DIR_PRIMARY, DIR_FALLBACK};
        }
        return new String[]{DIR_PRIMARY, DIR_FALLBACK, privateDir};
    }

    /**
     * 真的写一个文件再删掉。只判断 isDirectory() 会踩坑：
     * 别人装完没给存储权限时，Download 目录可能仍然存在但不可写，日志会静默全丢。
     */
    private static boolean isWritable(File dir) {
        File probe = new File(dir, ".probe_" + System.nanoTime());
        try {
            if (!probe.createNewFile()) return false;
            probe.delete();
            return true;
        }
        catch (Throwable ignored) {
            probe.delete();
            return false;
        }
    }

    /** 单文件超限时滚成 .1；只留一代，够排查又不至于吃光存储。 */
    private static void rotateIfNeeded(File file) {
        try {
            if (!file.isFile() || file.length() < MAX_FILE_BYTES) return;
            File rolled = new File(file.getParentFile(), file.getName() + ".1");
            if (rolled.isFile() && !rolled.delete()) return;
            if (!file.renameTo(rolled)) {
                // 改名失败就截断，总比无限制增长强。
                file.delete();
            }
        }
        catch (Throwable ignored) {
        }
    }
}
