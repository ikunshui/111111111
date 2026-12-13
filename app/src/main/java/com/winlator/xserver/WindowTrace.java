package com.winlator.xserver;

import com.winlator.deviceprofile.DeviceProfileFileLogger;

import java.nio.ByteBuffer;

/**
 * 窗口内容追踪（只写日志，不改任何行为）。
 *
 * 起因（2026-12-13）：GTA 圣安地列斯在 OPPO K9 上"有声音没画面"，DXVK 和 WineD3D 都是
 * 过了 NVIDIA 开场 logo 之后全黑，但游戏其实在跑（蒙着眼睛按 F 都能骑上自行车）。
 * 光看 guest 日志已经查不出来了，只能进 X 服务端这一层看：
 *
 *   1. 游戏到底有没有 map 出窗口、多大、是不是 renderable；
 *   2. 窗口内容到底有没有在更新（present 有没有到 X 服务端）；
 *   3. 如果一直在更新，更新的画面是不是"全黑"（像素采样里黑色占比接近 1）。
 *
 * 三条组合起来就能分清是"游戏根本没送帧"还是"送了但内容全黑"，
 * 而不是继续在预设参数里瞎试。日志量做了严格上限，不会把 SESSION 刷爆。
 */
public final class WindowTrace {
    /** 内容更新最多记多少条。 */
    private static final int MAX_CONTENT_LOGS = 40;
    /** 每隔多少次内容更新采一条（首帧必记）。 */
    private static final int CONTENT_LOG_INTERVAL = 50;
    /** 采样多少像素来估算黑色占比。 */
    private static final int SAMPLE_POINTS = 1024;
    /** 非桌面窗口的最大条数控制：桌面/任务栏更新太吵，直接跳过。 */
    private static int contentUpdates;
    private static int contentLogs;
    private static int mapLogs;

    private WindowTrace() {}

    /** 窗口被 map 时调用：记下类名、大小、是否可渲染。 */
    public static void onMap(Window window) {
        if (window == null || mapLogs >= 30) return;
        try {
            mapLogs++;
            Drawable content = window.getContent();
            DeviceProfileFileLogger.step("win map: class=" + safe(window.getClassName())
                + " id=" + window.id
                + " geome=" + window.getX() + "," + window.getY()
                + " " + window.getWidth() + "x" + window.getHeight()
                + " renderable=" + window.isRenderable()
                + " desktop=" + window.isDesktopWindow()
                + " content=" + (content == null ? "null" : content.width + "x" + content.height)
                + " offscreen=" + (content != null && content.isOffscreenStorage())
                + " shared=" + (content != null && content.isUseSharedData()));
        }
        catch (Throwable ignored) {
        }
    }

    /** 窗口内容更新时调用：按频率采样，报告尺寸与黑色像素占比。 */
    public static void onContent(Window window) {
        if (window == null) return;
        try {
            // 桌面/任务栏不是我们要的，跳过，省日志。
            if (window.isDesktopWindow() || !window.isRenderable()) return;

            contentUpdates++;
            boolean first = contentUpdates <= 3;
            if (!first && contentUpdates % CONTENT_LOG_INTERVAL != 0) return;
            if (contentLogs >= MAX_CONTENT_LOGS) return;

            contentLogs++;
            Drawable content = window.getContent();
            String size = content == null ? "null" : content.width + "x" + content.height;
            String dark = content == null ? "n/a" : darkRatio(content);
            DeviceProfileFileLogger.step("win content#" + contentUpdates
                + ": class=" + safe(window.getClassName())
                + " content=" + size
                + " geometry=" + window.getWidth() + "x" + window.getHeight()
                + " dark=" + dark);
        }
        catch (Throwable ignored) {
        }
    }

    /**
     * 估算画面里"黑色像素"的比例（0~1）。
     * 全黑 = 1.00；正常游戏画面通常在 0.05~0.6 之间。
     */
    private static String darkRatio(Drawable drawable) {
        ByteBuffer data = drawable.getData();
        if (data == null) return "nodata";
        try {
            int pixels = Math.max(1, drawable.width * drawable.height);
            int step = Math.max(1, pixels / SAMPLE_POINTS);
            int dark = 0;
            int total = 0;
            synchronized (drawable.renderLock) {
                for (int i = 0; i < pixels; i += step) {
                    int offset = i * 4;
                    if (offset + 3 >= data.capacity()) break;
                    int b = data.get(offset) & 0xFF;
                    int g = data.get(offset + 1) & 0xFF;
                    int r = data.get(offset + 2) & 0xFF;
                    if (r < 8 && g < 8 && b < 8) dark++;
                    total++;
                }
            }
            if (total == 0) return "n/a";
            return String.format(java.util.Locale.ENGLISH, "%.2f", (float)dark / total);
        }
        catch (Throwable ignored) {
            return "err";
        }
    }

    private static String safe(String value) {
        return value == null ? "?" : value;
    }
}
