package com.winlator;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.OptimizationPlan;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 首次使用引导：把"这台设备被适配成什么样"用一屏说清楚。
 *
 * 两个入口：
 *   - 打开软件时（只弹一次，之后可在设备适配页查看）
 *   - 第一次新建容器时（只弹一次，之后看简易页顶部的折叠卡）
 *
 * 内容全部来自真实 resolve 结果，不写死文案，避免引导页和实际规则对不上。
 */
public final class DeviceAdaptIntro {
    private static final String PREFS = "device_profile";
    private static final String KEY_LAUNCH = "intro_launch_shown";
    private static final String KEY_CONTAINER = "intro_container_shown";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private DeviceAdaptIntro() {}

    /** 软件启动时调用；已经看过就直接返回。 */
    public static void showOnceOnLaunch(final Activity activity, final Runnable openProfile) {
        if (activity == null || isShown(activity, KEY_LAUNCH)) return;
        markShown(activity, KEY_LAUNCH);
        show(activity, activity.getString(R.string.intro_title), openProfile);
    }

    /** The first-run setup wizard already explains adaptation, so skip the legacy launch dialog. */
    public static void markLaunchShown(Context context) {
        markShown(context, KEY_LAUNCH);
    }

    /** 第一次进简易设置页时调用。 */
    public static void showOnceForContainer(final Activity activity, final Runnable openProfile) {
        if (activity == null || isShown(activity, KEY_CONTAINER)) return;
        markShown(activity, KEY_CONTAINER);
        show(activity, activity.getString(R.string.intro_container_title), openProfile);
    }

    private static boolean isShown(Context context, String key) {
        return prefs(context).getBoolean(key, false);
    }

    private static void markShown(Context context, String key) {
        prefs(context).edit().putBoolean(key, true).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void show(final Activity activity, final String title, final Runnable openProfile) {
        final Context appContext = activity.getApplicationContext() != null
            ? activity.getApplicationContext() : activity;

        EXECUTOR.execute(() -> {
            String body;
            try {
                DeviceFingerprint fingerprint = DeviceProfileService.getFingerprint(appContext);
                OptimizationPlan plan = ContainerProfileHelper.planFor(appContext,
                    new org.json.JSONObject());
                body = describe(fingerprint, plan);
            }
            catch (Throwable e) {
                body = "无法读取设备信息，稍后可在「设备适配」页重试。";
            }

            final String text = body;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setMessage(text)
                    .setNegativeButton(R.string.intro_ok, null);
                if (openProfile != null) {
                    builder.setPositiveButton(R.string.intro_go, (dialog, which) -> {
                        if (!activity.isFinishing() && !activity.isDestroyed()) openProfile.run();
                    });
                }
                builder.show();
            });
        });
    }

    private static String describe(DeviceFingerprint fingerprint, OptimizationPlan plan) {
        String soc = fingerprint.get(DeviceFingerprint.SOC_MODEL);
        if (soc.isEmpty()) soc = fingerprint.get(DeviceFingerprint.BOARD);
        if (soc.isEmpty()) soc = "未知 SoC";

        String adreno = fingerprint.get(DeviceFingerprint.ADRENO_MODEL);
        String gpu = adreno.isEmpty() ? fingerprint.get(DeviceFingerprint.GL_RENDERER) : "Adreno " + adreno;
        if (gpu.isEmpty()) gpu = "未知 GPU";

        StringBuilder sb = new StringBuilder();
        sb.append("SoC：").append(soc).append('\n');
        sb.append("GPU：").append(gpu).append('\n');
        sb.append("CPU：").append(fingerprint.get(DeviceFingerprint.CPU_CORES)).append(" 核");
        String affinity = DeviceProfileService.buildAffinityCsv(fingerprint);
        if (!affinity.isEmpty()) sb.append("（亲和性：").append(affinity).append("）");
        sb.append('\n');
        if ("1".equals(fingerprint.get(DeviceFingerprint.CPU_LOW_PERF))) {
            sb.append("⚠ ").append(com.winlator.deviceprofile.CpuTopology.LOW_PERF_WARNING).append('\n');
        }
        sb.append("内存：").append(fingerprint.get(DeviceFingerprint.RAM_MB)).append(" MB\n\n");

        if (plan == null) {
            sb.append("适配：规则表不可用，将使用默认参数。");
            return sb.toString();
        }

        sb.append("适配：").append(plan.actions().isEmpty() ? "未命中规则，使用默认参数" : "已适配")
          .append("（命中 ").append(plan.coverage()).append("）\n");
        sb.append("将应用：").append(ContainerProfileHelper.actionSummary(plan));

        List<String> warnings = ContainerProfileHelper.warnings(plan);
        for (String warning : warnings) sb.append('\n').append("⚠ ").append(warning);

        sb.append("\n\n想调整可以去「设备适配」页：自动适配总开关、4 核 CPU 亲和性、手动锁定参数。");
        return sb.toString();
    }
}
