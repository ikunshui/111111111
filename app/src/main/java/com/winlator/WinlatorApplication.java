package com.winlator;

import android.app.Application;

import com.winlator.deviceprofile.DeviceProfileFileLogger;

/**
 * 进程级兜底：在最早期就装好日志和崩溃捕获。
 *
 * 以前只有进入某个 Activity 之后才 init 日志，一旦崩溃发生在 Activity 初始化之前
 * （例如静态初始化、容器数据损坏、驱动探测），日志里就只有一行 session start，
 * 连堆栈都拿不到。现在进程一起来就装好 uncaught handler，任何线程的崩溃都会落盘。
 */
public class WinlatorApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            DeviceProfileFileLogger.init(this);
            DeviceProfileFileLogger.installCrashHandler();
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.GENERAL, "app onCreate pid="
                + android.os.Process.myPid());
        }
        catch (Throwable ignored) {
            // 日志本身失败绝不能影响启动
        }
    }
}
