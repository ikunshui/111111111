package com.winlator.core;

import com.winlator.deviceprofile.DeviceProfileFileLogger;

import java.io.File;
import java.util.Locale;

/**
 * Ren'Py 7.x SDK 在 Wine 下的 Python 2.7 大小写导入冲突修复。
 *
 * Ren'Py 7.6 的 Windows SDK 同时带了：
 *   lib/python2.7/SocketServer.pyo     （Python 2.7 真正的 SocketServer 模块）
 *   lib/python2.7/socketserver/        （future 包的兼容包，内容只有 from SocketServer import *）
 *
 * Python 2.7 在 Windows 上本来会做大小写校验，但在 Wine + 大小写不敏感的安卓共享存储上，
 * import SocketServer 可能落到 lower-case 的 socketserver 包上。该包再执行
 * from SocketServer import * 时读到的是半初始化的自己，于是没有 TCPServer，
 * BaseHTTPServer 继承失败，Ren'Py Launcher 在启动时直接崩溃（web.rpy:29 import webserver）。
 *
 * 这里只做一件事：启动 Ren'Py 之前把 lowercase 的兼容包目录改名备份，让
 * import SocketServer 落到真正的 SocketServer.pyo。只在确认 SDK 布局完整时动手，
 * 不碰普通 Python 程序，也不碰 Ren'Py 8.x（Python 3 没有这个大小写冲突）。
 */
public final class RenpyCompatFix {
    private static final String PYTHON_LIB = "lib/python2.7";
    private static final String BACKUP_NAME = "socketserver.winlator-backup";

    private RenpyCompatFix() {}

    /** 对游戏/启动器可执行文件所在的 SDK 做修复；不是 Ren'Py 7.x SDK 时返回 false。 */
    public static boolean applyForExecutable(File executable) {
        if (executable == null) return false;
        File dir = executable.isDirectory() ? executable : executable.getParentFile();
        File sdkRoot = findSdkRoot(dir);
        if (sdkRoot == null) return false;
        return applyToSdk(sdkRoot);
    }

    /**
     * 容器启动时的兜底：D: 默认映射下载目录，E: 映射内部存储，Ren'Py SDK 通常解压在
     * 驱动根目录（如 D:\renpy-7.6.0-sdk）。扫描这些根目录下的 renpy* 文件夹，
     * 不递归，避免在首次启动时遍历整张存储卡。
     */
    public static void fixDriveRoot(File driveRoot) {
        if (driveRoot == null || !driveRoot.isDirectory()) return;
        applyToSdk(driveRoot);
        File[] children = driveRoot.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (!child.isDirectory()) continue;
            String name = child.getName().toLowerCase(Locale.ENGLISH);
            if (name.startsWith("renpy")) applyToSdk(child);
        }
    }

    /** 从可执行文件目录往上找 4 层，兼容 renpy.exe 直接放根目录和 lib/py2-... 下的 python.exe。 */
    static File findSdkRoot(File start) {
        File dir = start;
        for (int depth = 0; depth <= 4 && dir != null; depth++, dir = dir.getParentFile()) {
            if (isRenpy7Sdk(dir)) return dir;
        }
        return null;
    }

    private static boolean isRenpy7Sdk(File dir) {
        File pyLib = new File(dir, PYTHON_LIB);
        File aliasDir = new File(pyLib, "socketserver");
        File aliasInit = new File(aliasDir, "__init__.pyo");
        File aliasInitPy = new File(aliasDir, "__init__.py");
        File aliasInitPyc = new File(aliasDir, "__init__.pyc");
        File launcher = new File(dir, "launcher/game/web.rpy");
        if (!new File(dir, "launcher/game/web.rpyc").isFile() && !launcher.isFile()) return false;
        boolean hasRealModule = new File(pyLib, "SocketServer.pyo").isFile()
            || new File(pyLib, "SocketServer.py").isFile()
            || new File(pyLib, "SocketServer.pyc").isFile();
        return hasRealModule && aliasDir.isDirectory()
            && (aliasInit.isFile() || aliasInitPy.isFile() || aliasInitPyc.isFile());
    }

    /** 真正的改名动作。已改过、缺文件或没权限时返回 false，不会删除任何内容。 */
    public static boolean applyToSdk(File sdkRoot) {
        if (!isRenpy7Sdk(sdkRoot)) return false;

        File pyLib = new File(sdkRoot, PYTHON_LIB);
        File aliasDir = new File(pyLib, "socketserver");
        File backup = new File(pyLib, BACKUP_NAME);
        int suffix = 2;
        while (backup.exists() && suffix < 20) {
            backup = new File(pyLib, BACKUP_NAME + "." + suffix);
            suffix++;
        }

        if (backup.exists()) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.LAUNCH,
                "renpy compat: all backup names taken, skip: sdk=" + sdkRoot.getPath());
            return false;
        }

        if (!aliasDir.renameTo(backup)) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.LAUNCH,
                "renpy compat: rename failed (read-only share?): sdk=" + sdkRoot.getPath());
            return false;
        }

        DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
            "renpy compat: renamed " + aliasDir.getName() + " -> " + backup.getName()
                + " so Python 2.7 imports SocketServer.pyo (sdk=" + sdkRoot.getPath() + ")");
        return true;
    }
}
