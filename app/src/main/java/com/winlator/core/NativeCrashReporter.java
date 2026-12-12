package com.winlator.core;

/**
 * 原生崩溃记录器（JNI）。
 *
 * Java 层的 UncaughtExceptionHandler 只能抓 Java 异常；进程被原生代码带走时
 * 什么都不会留下。装一个信号处理器，把 signal / si_code / 出错地址 / PC 写进文件，
 * 至少能回答"是崩的还是被系统杀的"。
 */
public final class NativeCrashReporter {

    static {
        try {
            System.loadLibrary("winlator");
        }
        catch (Throwable ignored) {
        }
    }

    private NativeCrashReporter() {}

    private static native boolean install(String path);

    /**
     * @return true 表示信号处理器已装好；false 表示这个 .so 里没有对应符号或文件打不开。
     *         任何失败都不抛异常，绝不能因为它让启动挂掉。
     */
    public static boolean installIfPossible(String path) {
        if (path == null || path.isEmpty()) return false;
        try {
            return install(path);
        }
        catch (Throwable ignored) {
            return false;
        }
    }
}
