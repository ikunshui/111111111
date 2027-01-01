package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileOutputStream;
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
 * 落盘位置**只有一个**：Documents/winlatorikunshui（下面两个等价路径互相兜底）。
 *
 * 为什么不是 Download（2026-12-13 用户朋友实测）：他在 Download 里 `ls` 找自己下载的东西，
 * 结果 ls 会先把子目录摊开，满屏都是 device_profile_*.log，根本认不出哪个是自己要的文件。
 * Documents 是"用户文档"区，和下载区物理分开，ls Download 再也不会被日志淹掉。
 * 权限由 StorageAccess 在 App 打开时先要，目录由 prepareStorage() 真建 + 探针验证。
 *
 * 写不进去的时候**绝不退到别的地方**（尤其不写共享存储根目录 / Download 根目录）：
 * 日志全部憋在内存缓冲（spill）里，
 * 由「设备适配页」直接显示，权限补上或重试成功后一次性补写进当次 SESSION 文件。
 *
 * 约定：任何 IO 失败都静默吞掉，绝不向调用方抛异常，也绝不阻塞主流程；
 * 本类自己不申请权限、不弹窗。单个文件超过 MAX_FILE_BYTES 会滚成 .1，避免撑爆存储。
 */
public final class DeviceProfileFileLogger {
    public static final String DIR_PRIMARY = "/storage/emulated/0/Documents/winlatorikunshui";
    public static final String DIR_FALLBACK = "/sdcard/Documents/winlatorikunshui";
    /** 老版本把日志写在 Download/winlatorikunshui 和 Download 根目录；启动时搬过来。 */
    private static final String LEGACY_DIR = "/storage/emulated/0/Download/winlatorikunshui";
    private static final String LEGACY_ROOT = "/storage/emulated/0/Download";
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
    /** guest（box64/wine）的完整输出，单独一个文件，避免把 SESSION 撑爆。 */
    public static final String GUEST = "GUEST";
    /** 每次启动一个文件：device_profile_session_20261206-175830.log */
    public static final String SESSION = "SESSION";

    private static final Object LOCK = new Object();
    private static File resolvedDir;
    /** App 私有兜底目录；由 init() 注入，只在导出/排查时按需使用，普通日志不再往里写。 */
    private static volatile String privateDirPath;
    /**
     * 外部目录写不进去时的内存缓冲：日志一行都不外流，全部憋在这里等设备适配页展示。
     * 上限 3000 行，超过丢最老的，避免长时间崩溃循环把内存吃满。
     */
    private static final int SPILL_MAX_LINES = 3000;
    private static final java.util.ArrayDeque<String> SPILL = new java.util.ArrayDeque<>();
    /** 上次确认"写不进去"的时间：30 秒内不再重复 mkdir + 探针，免得日志热路径反复碰磁盘。 */
    private static volatile long lastResolveFailAt;
    /** 用户开关：关掉之后一行都不写。 */
    private static volatile boolean enabled = true;
    /** 本地 AI 运行日志的独立开关。 */
    private static volatile boolean aiLogEnabled = true;
    private static volatile boolean crashHandlerInstalled;
    /** 本次进程的启动日志文件名；startSession() 之前写入会退化成按天文件。 */
    private static volatile String sessionFileName;
    /** 容器输出行数上限：wine 的 fixme 刷屏上千行，全存下来只会把日志淹掉。 */
    private static final int CONTAINER_LINE_LIMIT = 400;
    /** 启动日志保留个数。 */
    private static final int MAX_SESSION_FILES = 20;
    private static int containerLineCount;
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
                android.content.SharedPreferences prefs = (app != null ? app : context)
                    .getSharedPreferences("device_profile", android.content.Context.MODE_PRIVATE);
                enabled = prefs.getBoolean("diagnostic_log", true);
                aiLogEnabled = prefs.getBoolean("ai_log_enabled", true);
            }
            catch (Throwable ignored) {
            }

            String path = new java.io.File(files, PRIVATE_SUBDIR).getAbsolutePath();
            installCrashHandler();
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

    /**
     * 开一次"启动日志"。每次打开软件（或从快捷方式直接进游戏）都新建一个文件，
     * 文件名带启动时间，排查时不用在一整天的日志里猜哪一段是这一次。
     *
     * @param where 启动来源，例如 "main" / "game"，只用于首行说明。
     */
    public static void startSession(android.content.Context context, String where) {
        Date now = new Date();
        sessionFileName = "device_profile_session_"
            + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ENGLISH).format(now) + ".log";

        String version = "";
        String model = "";
        try {
            android.content.Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
            version = app.getPackageManager()
                .getPackageInfo(app.getPackageName(), 0).versionName;
            model = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL;
        }
        catch (Throwable ignored) {
        }

        File dir = directory();
        pruneSessions(dir);
        info(SESSION, "===== session start =====");
        info(SESSION, "where=" + (where == null ? "?" : where)
            + " version=" + version
            + " device=" + model
            + " pid=" + android.os.Process.myPid()
            + " enabled=" + enabled);
        info(SESSION, "log dir=" + (dir == null ? "UNAVAILABLE" : dir.getAbsolutePath()));
        if (dir == null) {
            info(SESSION, "WARN: Documents/winlatorikunshui 暂不可写，日志先憋在内存缓冲里，"
                + "可在「设备适配」页直接查看；拿到存储权限后会自动补写");
        }
    }

    /** 启动日志每次开一个文件，保留最近 MAX_SESSION_FILES 个，避免越攒越多。 */
    private static void pruneSessions(File dir) {
        if (dir == null) return;
        try {
            File[] files = dir.listFiles();
            if (files == null) return;
            java.util.List<File> sessions = new java.util.ArrayList<>();
            for (File file : files) {
                if (file != null && file.isFile() && file.getName().startsWith("device_profile_session_")) {
                    sessions.add(file);
                }
            }
            if (sessions.size() <= MAX_SESSION_FILES) return;
            java.util.Collections.sort(sessions, (a, b) -> a.getName().compareTo(b.getName()));
            int remove = sessions.size() - MAX_SESSION_FILES;
            for (int i = 0; i < remove && i < sessions.size(); i++) {
                sessions.get(i).delete();
            }
        }
        catch (Throwable ignored) {
        }
    }

    public static String sessionFileName() {
        return sessionFileName;
    }

    /**
     * 容器内进程的一行输出（wine / box64 / 游戏自己的 stderr）。
     * 有的游戏崩溃前只在这里留一句话，规则日志里什么都没有。
     */
    /**
     * 最近若干行 guest 输出（环形）。进程正常退出时整段写进 SESSION，
     * 这样"wine 为什么退出"永远能看到尾巴，而不是只有开头。
     */
    private static final int GUEST_TAIL_LINES = 120;
    /** guest 行异步队列：最多攒这么多行，超了直接丢（宁可丢日志也不能卡游戏）。 */
    private static final int GUEST_PENDING_MAX = 512;
    private static final String[][] guestQueue = new String[GUEST_PENDING_MAX][];
    private static int guestQueueHead;
    private static int guestQueueTail;
    private static int guestPending;
    private static final String[] guestTail = new String[GUEST_TAIL_LINES];
    private static int guestTailCount = 0;
    private static int guestTotalLines = 0;

    public static void containerLine(String line) {
        if (line == null) return;
        String text = line.trim();
        if (text.isEmpty()) return;
        if (text.length() > 512) text = text.substring(0, 512) + "…";
        com.winlator.ai.AiLogMonitor.onContainerLine(text);

        boolean toSession;
        synchronized (LOCK) {
            guestTotalLines++;
            guestTail[guestTailCount % GUEST_TAIL_LINES] = text;
            guestTailCount++;
            toSession = containerLineCount < CONTAINER_LINE_LIMIT;
            if (toSession) containerLineCount++;

            // 【只入内存，不落盘】
            // 这段代码跑在"读游戏 stderr"的线程上。原来是每行同步 open/flush/close
            // 两个文件（/sdcard 是 FUSE，一次几毫秒），box64 开着 trace 时每秒几十行，
            // 读取线程被拖慢后 stderr 管道写满，游戏自己就会卡在 write() 上掉帧。
            if (guestPending < GUEST_PENDING_MAX) {
                guestQueue[guestQueueTail] = toSession ? new String[]{text, "1"} : new String[]{text, "0"};
                guestQueueTail = (guestQueueTail + 1) % GUEST_PENDING_MAX;
                guestPending++;
            }
            if (hotFlusherStarted) return;
            hotFlusherStarted = true;
        }
        startHotFlusher();
    }

    /** 由后台线程调用：把攒下的 guest 行批量落盘。 */
    private static void flushGuestQueue() {
        int count;
        String[][] batch;
        synchronized (LOCK) {
            count = guestPending;
            if (count == 0) return;
            batch = new String[count][];
            for (int i = 0; i < count; i++) {
                batch[i] = guestQueue[guestQueueHead];
                guestQueue[guestQueueHead] = null;
                guestQueueHead = (guestQueueHead + 1) % GUEST_PENDING_MAX;
            }
            guestPending = 0;
        }
        for (int i = 0; i < count; i++) {
            String[] item = batch[i];
            if (item == null) continue;
            writeNoSync(GUEST, "INFO", item[0]);
            if ("1".equals(item[1])) write(SESSION, "INFO", "guest| " + item[0]);
        }
    }

    /**
     * guest 退出时调用：把最后 120 行打进 SESSION。
     * 这是"容器为什么退"的唯一证据来源，比开头几百行有用得多。
     */
    public static void flushGuestTail(String reason) {
        synchronized (LOCK) {
            write(SESSION, "INFO", "guest tail begin: " + reason
                + " totalLines=" + guestTotalLines + " tailLines=" + Math.min(guestTailCount, GUEST_TAIL_LINES));
            int count = Math.min(guestTailCount, GUEST_TAIL_LINES);
            int start = guestTailCount - count;
            for (int i = 0; i < count; i++) {
                String line = guestTail[(start + i) % GUEST_TAIL_LINES];
                write(SESSION, "INFO", "guesstail| " + line);
            }
            write(SESSION, "INFO", "guest tail end");
        }
    }

    /** 不做 fsync 的写入：box64 调试输出一启动就是几千行，逐行 fsync 会把 guest 拖死。 */
    private static void writeNoSync(String tag, String level, String content) {
        if (!enabled) return;
        try {
            File dir = directory();
            if (dir == null) {
                // guest 输出同样只进内存缓冲：绝不写到共享存储根目录去。
                spill(level, moduleOf(tag).toUpperCase(Locale.ENGLISH), content);
                return;
            }
            Date now = new Date();
            File file = new File(dir, fileNameFor(tag, now));
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ENGLISH).format(now);
            String module = moduleOf(tag).toUpperCase(Locale.ENGLISH);
            synchronized (LOCK) {
                rotateIfNeeded(file);
                FileOutputStream out = null;
                try {
                    out = new FileOutputStream(file, true);
                    out.write(("[" + stamp + "] [" + level + "] [" + module + "] " + content + "\n")
                        .getBytes("UTF-8"));
                    out.flush();
                }
                catch (Throwable ignored) {
                }
                finally {
                    if (out != null) {
                        try {
                            out.close();
                        }
                        catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        catch (Throwable ignored) {
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // X 热路径专用通道：纯内存环形缓冲，回调线程上【绝不】碰文件
    //
    // 背景：X 的 epoll 回调是高频的，之前每条事件都 open/flush/close 一个日志文件，
    // 还要抢全局 LOCK。回调线程被拖进磁盘 I/O 之后，一旦碰上任何 JNI 层的异常，
    // 表现就是"容器开几秒整个 App 无声消失"。现在这里只写内存，由一个后台守护线程
    // 每 700ms 批量刷盘；进程真被带走时最多丢最后不到一秒的尾巴，但不会再把进程拖死。
    // ─────────────────────────────────────────────────────────────────────
    private static final int HOT_RING_SIZE = 256;
    private static final String[] hotRing = new String[HOT_RING_SIZE];
    private static int hotRingHead;
    private static int hotRingTail;
    private static int hotRingPending;
    private static boolean hotFlusherStarted;
    /** 该通道的总计数上限，防止异常场景刷爆内存。 */
    private static final int HOT_TOTAL_LIMIT = 400;
    private static int hotTotalCount;

    /**
     * 把一条记录放进内存环形缓冲。调用方可能正是 X 的 epoll 回调线程，
     * 因此这里只做一次数组赋值，不分配文件句柄、不做格式化、不等待磁盘。
     */
    private static void hotEnqueue(String line) {
        if (line == null || !enabled) return;
        synchronized (LOCK) {
            if (hotTotalCount >= HOT_TOTAL_LIMIT) return;
            hotTotalCount++;
            if (hotRingPending == HOT_RING_SIZE) {
                // 满了丢最旧的：崩溃现场最有价值的是最后几条。
                hotRing[hotRingTail] = null;
                hotRingTail = (hotRingTail + 1) % HOT_RING_SIZE;
                hotRingPending--;
            }
            hotRing[hotRingHead] = line;
            hotRingHead = (hotRingHead + 1) % HOT_RING_SIZE;
            hotRingPending++;
            if (hotFlusherStarted) return;
            hotFlusherStarted = true;
        }
        startHotFlusher();
    }

    private static void startHotFlusher() {
        try {
            Thread flusher = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(700L);
                        }
                        catch (InterruptedException e) {
                            return;
                        }
                        try {
                            flushHotRing();
                        }
                        catch (Throwable ignored) {
                        }
                        try {
                            flushGuestQueue();
                        }
                        catch (Throwable ignored) {
                        }
                    }
                }
            }, "dp-hotlog-flush");
            flusher.setDaemon(true);
            flusher.start();
        }
        catch (Throwable ignored) {
        }
    }

    /** 由后台线程调用：把缓冲里的记录批量落到 SESSION。 */
    private static void flushHotRing() {
        String[] batch;
        int count;
        synchronized (LOCK) {
            count = hotRingPending;
            if (count == 0) return;
            batch = new String[count];
            for (int i = 0; i < count; i++) {
                batch[i] = hotRing[hotRingTail];
                hotRing[hotRingTail] = null;
                hotRingTail = (hotRingTail + 1) % HOT_RING_SIZE;
            }
            hotRingPending = 0;
        }
        for (int i = 0; i < count; i++) {
            if (batch[i] != null) write(SESSION, "INFO", batch[i]);
        }
    }

    /** X 连接回调追踪（走内存缓冲，不碰文件）。 */
    public static void xconn(String text) {
        hotEnqueue("xconn| " + text);
    }

    /** MIT-SHM 请求追踪（走内存缓冲，不碰文件）。 */
    public static void shmRequest(int opcode, String extra) {
        hotEnqueue("shm| opcode=" + opcode + (extra == null ? "" : " " + extra));
    }

    /** X 请求追踪（走内存缓冲，不碰文件）。 */
    public static void xRequest(int opcode, int requestLength) {
        hotEnqueue("xreq| opcode=" + opcode + " " + xOpcodeName(opcode) + " len=" + requestLength);
    }

    /**
     * 主动把热路径缓冲刷盘。进程正常收尾（例如退出容器）时调用，
     * 免得最后不到一秒的记录留在内存里丢掉。
     */
    public static void flushHotPath() {
        try {
            flushGuestQueue();
        }
        catch (Throwable ignored) {
        }
        try {
            flushHotRing();
        }
        catch (Throwable ignored) {
        }
    }

    /** 只列启动链路里会出现的 opcode，其余显示数字即可。 */
    private static String xOpcodeName(int opcode) {
        switch (opcode) {
            case 1: return "CreateWindow";
            case 2: return "ChangeWindowAttributes";
            case 3: return "GetWindowAttributes";
            case 8: return "MapWindow";
            case 10: return "UnmapWindow";
            case 12: return "ConfigureWindow";
            case 16: return "InternAtom";
            case 18: return "ChangeProperty";
            case 20: return "GetProperty";
            case 43: return "GetInputFocus";
            case 45: return "OpenFont";
            case 53: return "CreatePixmap";
            case 54: return "FreePixmap";
            case 55: return "CreateGC";
            case 56: return "ChangeGC";
            case 60: return "FreeGC";
            case 61: return "ClearArea";
            case 62: return "CopyArea";
            case 64: return "PolyPoint";
            case 70: return "PolyFillRectangle";
            case 71: return "PolyFillArc";
            case 72: return "PutImage";
            case 73: return "GetImage";
            case 74: return "PolyText8";
            case 76: return "ImageText8";
            case 77: return "CreateColormap";
            case 78: return "FreeColormap";
            case 84: return "AllocColor";
            case 85: return "AllocNamedColor";
            case 91: return "QueryColors";
            case 98: return "QueryExtension";
            case 99: return "ListExtensions";
            case 101: return "GetKeyboardMapping";
            case 103: return "GetPointerMapping";
            case 109: return "QueryPointer";
            case 116: return "SetSelectionOwner";
            case 132: return "QueryShape?";
            case 133: return "SHM?";
            default: return (opcode < 0 ? "extension(" + (opcode & 0xFF) + ")" : "op" + opcode);
        }
    }

    /**
     * 全局崩溃兜底：把未捕获异常连同堆栈写进 STATE 文件。
     * 别人把软件推出去之后，这是唯一不依赖 adb 也能拿到崩溃现场的办法。
     */
    public static void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        try {
            final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
                String where = "uncaught exception on thread " + (thread == null ? "?" : thread.getName());
                // 同时写 SESSION 和 STATE：用户看的是 session 文件，
                // 以前只写 STATE，结果"闪退时日志里只有 session start"。
                try { error(SESSION, "FATAL " + where, throwable); } catch (Throwable ignored) {}
                try { error(STATE, where, throwable); } catch (Throwable ignored) {}
                try { android.util.Log.e("WinlatorFatal", where, throwable); } catch (Throwable ignored) {}
                if (previous != null) previous.uncaughtException(thread, throwable);
            });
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

    public static void setAiLogEnabled(boolean on) {
        aiLogEnabled = on;
    }

    public static boolean isAiLogEnabled() {
        return aiLogEnabled;
    }

    /** 本地 AI 模型加载 / 生成日志，独立开关，写入同一 Documents/winlatorikunshui 目录。 */
    public static void aiLog(String content) {
        if (!aiLogEnabled) return;
        writeCore("AI_CHAT", "INFO", content);
    }

    /** 当前实际使用的目录；排查"日志去哪了"时用。 */
    public static File currentDir() {
        return directory();
    }

    /** 可写的 Documents 日志目录（没有权限时返回 null），导出用。 */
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

    /**
     * 启动阶段的分步标记：崩在哪一步，日志最后一行就是哪一步。
     * 写 SESSION（用户看的那个文件）+ logcat。
     */
    public static void step(String content) {
        info(SESSION, "step| " + content);
        try { android.util.Log.i("WinlatorStep", content == null ? "" : content); } catch (Throwable ignored) {}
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
            + " soc=" + fingerprint.get(DeviceFingerprint.SOC_MODEL)
            + " board=" + fingerprint.get(DeviceFingerprint.BOARD)
            + " adreno=" + fingerprint.get(DeviceFingerprint.ADRENO_MODEL)
            + " renderer=" + fingerprint.get(DeviceFingerprint.GL_RENDERER)
            + " glVersion=" + fingerprint.get(DeviceFingerprint.GL_VERSION)
            + " vkApi=" + fingerprint.get(DeviceFingerprint.VK_API_VERSION)
            + " affinity=" + fingerprint.get(DeviceFingerprint.CPU_PERF_LIST)
            + " lowPerf=" + fingerprint.get(DeviceFingerprint.CPU_LOW_PERF)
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
        return new File(dir, fileNameFor(tag, new Date()));
    }

    private static void write(String tag, String level, String content) {
        if (!enabled) return;
        writeCore(tag, level, content);
    }

    private static void writeCore(String tag, String level, String content) {
        try {
            String module = moduleOf(tag).toUpperCase(Locale.ENGLISH);
            String text = content == null ? "" : content;
            if (selftestMode && !SELFTEST.equalsIgnoreCase(module)) {
                // 保留原模块名，方便对照真机链路；文件本身固定在 selftest 里。
                text = "(was " + module + ") " + text;
            }

            File dir = directory();
            if (dir == null) {
                // 写不进去：一行都不许落到别处，全部进内存缓冲，等权限/目录好了再补写。
                spill(level, module, text);
                return;
            }

            Date now = new Date();
            File file = new File(dir, fileNameFor(tag, now));
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ENGLISH).format(now);

            StringBuilder lines = new StringBuilder();
            for (String line : text.split("\n", -1)) {
                lines.append('[').append(stamp).append("] [").append(level)
                     .append("] [").append(module).append("] ").append(line).append('\n');
            }

            synchronized (LOCK) {
                rotateIfNeeded(file);
                // 用 FileOutputStream 而不是 FileWriter：
                // 只有 getFD().sync() 能把数据真正压到外置存储，否则文件管理器里看起来"慢半拍"。
                FileOutputStream out = null;
                try {
                    out = new FileOutputStream(file, true);
                    out.write(lines.toString().getBytes("UTF-8"));
                    out.flush();
                    out.getFD().sync();
                }
                catch (Throwable flushFailed) {
                    // 某些 FUSE 实现不支持 fsync，退回普通 flush 即可，不能让日志写失败。
                }
                finally {
                    if (out != null) {
                        try {
                            out.close();
                        }
                        catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        catch (Throwable ignored) {
            // 测试版日志失败必须静默，不影响主流程
        }
    }

    /** 模块名只允许字母数字下划线，防止调用方传进来的字符串变成路径。 */
    /** 模块名 + 文件名：SESSION 用启动时间命名，其余按 模块_天。 */
    private static String fileNameFor(String tag, Date now) {
        String module = moduleOf(tag);
        if (SESSION.equalsIgnoreCase(module)) {
            String session = sessionFileName;
            if (session != null && !session.isEmpty()) return session;
        }
        return "device_profile_" + module + "_" + dayOf(now) + ".log";
    }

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

    // ─────────────────────────────────────────────────────────────────────
    // 内存缓冲 spill + 目录准备
    // ─────────────────────────────────────────────────────────────────────

    /** 记一行到内存缓冲（格式和落盘完全一致，设备适配页里看到的就是将要写进文件的内容）。 */
    private static void spill(String level, String module, String text) {
        try {
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ENGLISH).format(new Date());
            String content = text == null ? "" : text;
            synchronized (LOCK) {
                for (String line : content.split("\n", -1)) {
                    if (SPILL.size() >= SPILL_MAX_LINES) SPILL.removeFirst();
                    SPILL.addLast("[" + stamp + "] [" + level + "] [" + module + "] " + line);
                }
            }
        }
        catch (Throwable ignored) {
        }
    }

    /** 缓冲里现有多少行。 */
    public static int spillCount() {
        synchronized (LOCK) {
            return SPILL.size();
        }
    }

    /** 取最近 max 行缓冲（最多 500 行，给设备适配页用）。 */
    public static java.util.List<String> spillSnapshot(int max) {
        java.util.List<String> out = new java.util.ArrayList<>();
        synchronized (LOCK) {
            int limit = Math.max(1, Math.min(max, 500));
            int skip = Math.max(0, SPILL.size() - limit);
            int i = 0;
            for (String line : SPILL) {
                if (i++ < skip) continue;
                out.add(line);
            }
        }
        return out;
    }

    /** 外部日志目录当前可用吗（可用 = Documents/winlatorikunshui 已建好且探针写入成功）。 */
    public static boolean storageReady() {
        return directory() != null;
    }

    /**
     * 建目录 + 探针验证 + 收拾历史残局 + 补写内存缓冲。
     *
     * App 打开时（拿到存储权限之后）和从系统设置页回来时各调一次。
     * 返回 true 表示 Documents/winlatorikunshui 已经真的能写了。
     */
    public static boolean prepareStorage() {
        try {
            synchronized (LOCK) {
                resolvedDir = null;
            }
            lastResolveFailAt = 0;
            File dir = directory();
            if (dir == null) return false;
            migrateLegacyLogs(dir);
            flushSpill(dir);
            return true;
        }
        catch (Throwable ignored) {
            return false;
        }
    }

    /** 把内存缓冲里的行一次性补写进当次 SESSION 文件，然后清空缓冲。 */
    private static void flushSpill(File dir) {
        if (dir == null) return;
        java.util.List<String> pending;
        synchronized (LOCK) {
            if (SPILL.isEmpty()) return;
            pending = new java.util.ArrayList<>(SPILL);
            SPILL.clear();
        }
        File file = new File(dir, fileNameFor(SESSION, new Date()));
        synchronized (LOCK) {
            FileOutputStream out = null;
            try {
                rotateIfNeeded(file);
                out = new FileOutputStream(file, true);
                StringBuilder sb = new StringBuilder();
                sb.append("----- 以下 ").append(pending.size())
                  .append(" 行是写盘前憋在内存里的缓冲（权限/目录当时不可用）-----\n");
                for (String line : pending) sb.append(line).append('\n');
                sb.append("----- 缓冲补写结束 -----\n");
                out.write(sb.toString().getBytes("UTF-8"));
                out.flush();
                try {
                    out.getFD().sync();
                }
                catch (Throwable ignored) {
                }
            }
            catch (Throwable ignored) {
                // 补写失败就原样放回缓冲，别把证据弄丢。
                synchronized (LOCK) {
                    for (int i = pending.size() - 1; i >= 0; i--) SPILL.addFirst(pending.get(i));
                    while (SPILL.size() > SPILL_MAX_LINES) SPILL.removeFirst();
                }
            }
            finally {
                if (out != null) {
                    try {
                        out.close();
                    }
                    catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    /**
     * 搬家：把老位置（Download/winlatorikunshui、以及更老的 Download 根目录）里的日志
     * 统统挪到 Documents/winlatorikunshui，挪空之后把旧目录删掉。
     *
     * 只在目标目录确认可写之后执行；重名加 .moved 后缀，绝不覆盖任何文件。
     * 用户自己放在 Download 里的其它文件一律不碰。
     */
    private static void migrateLegacyLogs(File dir) {
        if (dir == null) return;
        try {
            // 1) 老二级目录里的全部日志文件，整目录搬。
            File legacyDir = new File(LEGACY_DIR);
            if (legacyDir.isDirectory() && !legacyDir.getAbsolutePath().equals(dir.getAbsolutePath())) {
                File[] files = legacyDir.listFiles();
                if (files != null) {
                    for (File file : files) {
                        if (file == null || !file.isFile()) continue;
                        if (!file.getName().startsWith("device_profile_")) continue;
                        moveInto(file, dir);
                    }
                }
                // 目录空了才删，里面还留着用户别的东西就原地不动。
                try {
                    String[] left = legacyDir.list();
                    if (left != null && left.length == 0) legacyDir.delete();
                }
                catch (Throwable ignored) {
                }
            }

            // 2) 更老的版本把日志直接写在 Download 根目录。
            File legacyRoot = new File(LEGACY_ROOT);
            if (legacyRoot.isDirectory()) {
                File[] files = legacyRoot.listFiles();
                if (files != null) {
                    for (File file : files) {
                        if (file == null || !file.isFile()) continue;
                        String name = file.getName();
                        if (!name.startsWith("device_profile_") || !name.endsWith(".log")) continue;
                        moveInto(file, dir);
                    }
                }
            }
        }
        catch (Throwable ignored) {
        }
    }

    /** 把单个文件搬进目标目录（rename 优先，跨分区时退回复制 + 删除）。 */
    private static void moveInto(File file, File dir) {
        if (file == null || dir == null || !file.isFile()) return;
        try {
            File target = new File(dir, file.getName());
            if (target.exists()) target = new File(dir, file.getName() + ".moved");
            if (target.exists()) return;
            if (file.renameTo(target)) return;
            try (java.io.InputStream in = new java.io.FileInputStream(file);
                 java.io.OutputStream out = new java.io.FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
                file.delete();
            }
        }
        catch (Throwable ignored) {
            // 单个文件搬不动就算了，不能因为搬家把启动卡住。
        }
    }

    private static File directory() {
        File cached = resolvedDir;
        if (cached != null && cached.isDirectory()) return cached;
        // 已经确认写不进去就别每行都去 mkdir + 写探针：等 prepareStorage() 或 30 秒后再试。
        if (lastResolveFailAt != 0 && System.currentTimeMillis() - lastResolveFailAt < 30000L) return null;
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
            lastResolveFailAt = System.currentTimeMillis();
            return null;
        }
    }

    /**
     * 候选目录只有 Documents/winlatorikunshui 这一处（两条路径指向同一个位置）。
     *
     * 故意不再退到 App 私有目录：私有目录用户拿不到，以前的"兜底"实际上等于日志失踪；
     * 写不进去就进内存缓冲、在设备适配页里给用户看，比写到一个谁都找不到的地方强。
     */
    private static String[] candidates() {
        return new String[]{DIR_PRIMARY, DIR_FALLBACK};
    }

    /**
     * 真的写一个文件再删掉。只判断 isDirectory() 会踩坑：
     * 别人装完没给存储权限时，目录可能仍然存在但不可写，日志会静默全丢。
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
