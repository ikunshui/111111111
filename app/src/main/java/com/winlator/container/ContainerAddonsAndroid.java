package com.winlator.container;

import android.content.Context;
import android.content.res.AssetManager;

import com.winlator.deviceprofile.DeviceProfileFileLogger;

import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * Android 侧胶水：把 assets/container_addons.tzst 交给 ContainerAddons 解压。
 * 整个方法不会抛出任何异常，失败只记日志 —— 建容器流程不能因为它中断。
 */
public final class ContainerAddonsAndroid {
    private static final String TAG = "ContainerAddons";

    private ContainerAddonsAndroid() {}

    public static void installIfNeeded(Context context, File containerDir) {
        if (context == null || containerDir == null) return;
        try {
            ContainerAddons.Result result = ContainerAddons.installIfNeeded(
                containerDir,
                () -> openAsset(context, ContainerAddons.ASSET),
                ContainerAddons.VERSION);

            switch (result.status) {
                case INSTALLED:
                    DeviceProfileFileLogger.info(DeviceProfileFileLogger.GENERAL,
                        "container_addons: " + result.message + " container=" + containerDir.getPath());
                    break;
                case FAILED:
                    DeviceProfileFileLogger.warn(DeviceProfileFileLogger.GENERAL,
                        "container_addons: " + result.message + " container=" + containerDir.getPath()
                            + " (container still created)");
                    break;
                case MISSING:
                    // 没有打进 APK 是默认状态，记一行就够，别刷屏。
                    DeviceProfileFileLogger.info(DeviceProfileFileLogger.GENERAL,
                        "container_addons: not bundled (" + ContainerAddons.ASSET + "), skipped");
                    break;
                default:
                    break;
            }
        }
        catch (Throwable e) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.GENERAL,
                "container_addons: failed to install, continuing: " + e);
        }
    }

    /** 打开 assets 里的 .tzst 并解掉 zstd，返回 tar 流；包不存在返回 null。 */
    private static InputStream openAsset(Context context, String name) throws IOException {
        AssetManager assets = context.getAssets();
        try {
            return new ZstdCompressorInputStream(new BufferedInputStream(assets.open(name), 64 * 1024));
        }
        catch (IOException e) {
            return null;
        }
    }
}
