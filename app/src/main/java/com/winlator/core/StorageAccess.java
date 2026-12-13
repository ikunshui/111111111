package com.winlator.core;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

/**
 * 存储权限闸门：**先要权限，再建目录，最后才写日志**。
 *
 * 背景（2026-12-13 用户反馈）：朋友的平板上 Download 根目录全是 device_profile_*.log，
 * 偏偏没有 Download/winlatorikunshui 这个二级目录。原因是旧链路在权限还没到位时就开始写日志，
 * 目录建不出来就退化到"能写哪写哪"，最后散在 Download 根目录里，用户根本分不清哪些是自己的文件。
 *
 * 现在的规矩：
 * 1. 打开 App 先过这里：没有存储权限就地申请（老系统要 WRITE_EXTERNAL_STORAGE，
 *    Android 11+ 且 targetSdk>=30 时再要「所有文件访问权限」）；
 * 2. 权限到手后由 DeviceProfileFileLogger.prepareStorage() 真建目录 + 写探针验证；
 * 3. 建不出来就一行都不往外部存储写，日志全憋在设备适配页（见 Logger 的 spill 缓冲）。
 *
 * 注意：本工程 targetSdkVersion 是 28，走的是「旧版存储模型」，
 * 这种情况下 WRITE_EXTERNAL_STORAGE 本身就等于整块共享存储的读写权；
 * MANAGE_EXTERNAL_STORAGE（所有文件访问）只有 targetSdk>=30 才允许申请，
 * 所以这里用 canRequestAllFiles() 兜住，避免把用户带到一个灰掉的开关页。
 */
public final class StorageAccess {
    /** 权限申请请求码，MainActivity 里对齐使用。 */
    public static final int REQUEST_CODE = 5;

    private StorageAccess() {}

    /** 旧版存储权限（Android 10 及以下叫"文件管理权限"）。 */
    public static boolean hasLegacy(Context context) {
        if (context == null) return false;
        return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** 所有文件访问权限；Android 11 以下没有这个概念，视为已有。 */
    public static boolean hasAllFiles() {
        if (Build.VERSION.SDK_INT < 30) return true;
        try {
            return Environment.isExternalStorageManager();
        }
        catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 这个 App 有没有资格申请「所有文件访问」。
     * 只有 targetSdkVersion >= 30 才会出现在系统那个开关页里，target 28 去申请只会看到灰开关。
     */
    public static boolean canRequestAllFiles(Context context) {
        if (Build.VERSION.SDK_INT < 30 || context == null) return false;
        try {
            return context.getApplicationInfo().targetSdkVersion >= 30;
        }
        catch (Throwable ignored) {
            return false;
        }
    }

    /** 权限是否已经足够让日志写进 Download。 */
    public static boolean isReady(Context context) {
        if (!hasLegacy(context)) return false;
        return !canRequestAllFiles(context) || hasAllFiles();
    }

    /**
     * 申请还缺的那一项。返回 true 表示"已经弹出/跳转了申请界面"，
     * 调用方要等回调（onRequestPermissionsResult / onResume）再做后续动作。
     */
    public static boolean requestIfNeeded(Activity activity) {
        if (activity == null) return false;

        if (!hasLegacy(activity)) {
            try {
                ActivityCompat.requestPermissions(activity,
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                 Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_CODE);
                return true;
            }
            catch (Throwable ignored) {
                return false;
            }
        }

        if (Build.VERSION.SDK_INT >= 30 && canRequestAllFiles(activity) && !hasAllFiles()) {
            return openAllFilesSettings(activity);
        }
        return false;
    }

    /** 跳到系统的「所有文件访问权限」页面；跳不过去就退回本应用的详情页。 */
    public static boolean openAllFilesSettings(Activity activity) {
        if (activity == null) return false;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(intent);
            return true;
        }
        catch (Throwable ignored) {
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            return true;
        }
        catch (Throwable ignored) {
        }
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(intent);
            return true;
        }
        catch (Throwable ignored) {
        }
        return false;
    }
}
