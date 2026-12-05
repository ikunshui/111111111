package com.winlator.deviceprofile;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import com.winlator.core.GPUHelper;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * deviceprofile 的门面：规则表加载与缓存、指纹采集与缓存、规则匹配、用户覆盖。
 *
 * 线程约定：本类所有方法都是同步的，内部不创建线程。指纹采集可能触发 GPUHelper 的
 * EGL 探测（几十到数百毫秒），调用方必须在后台线程调用 getFingerprint/resolve，示例：
 *
 *   Executors.newSingleThreadExecutor().execute(() -> {
 *       DeviceFingerprint fp = DeviceProfileService.getFingerprint(context);
 *       OptimizationPlan plan = DeviceProfileService.resolve(context, runtimeFacts);
 *       mainHandler.post(() -> applyOnUi(plan));
 *   });
 *
 * 不持有任何 Context 引用（不缓存 Activity，也不缓存 Application），只在使用瞬间取
 * context.getApplicationContext().getAssets()。
 */
public final class DeviceProfileService {
    private static final String TAG = "DeviceProfile";
    private static final String RULES_ASSET = "deviceprofile/rules.json";

    private static final Object LOCK = new Object();
    private static final RuleMatcher MATCHER = new RuleMatcher();
    private static final OverrideStore OVERRIDES = new OverrideStore();

    private static volatile RuleSet ruleSet;
    private static volatile DeviceFingerprint fingerprint;
    private static volatile boolean ruleSetUnavailable;

    private DeviceProfileService() {}

    public static RuleSet getRuleSet(Context context) {
        RuleSet local = ruleSet;
        if (local != null) return local;
        if (ruleSetUnavailable) return null;

        synchronized (LOCK) {
            if (ruleSet != null) return ruleSet;
            if (ruleSetUnavailable) return null;

            Context app = applicationContext(context);
            if (app == null) {
                Log.e(TAG, "rule set not loaded: null context");
                return null;
            }
            try (InputStream in = app.getAssets().open(RULES_ASSET)) {
                RuleSet parsed = RuleSet.parse(RuleSet.readAll(in));
                List<String> errors = parsed.validate();
                if (!errors.isEmpty()) {
                    Log.e(TAG, "rule set invalid: " + errors);
                    DeviceProfileFileLogger.error("rule set invalid: " + errors, null);
                    ruleSetUnavailable = true;
                    return null;
                }
                ruleSet = parsed;
                DeviceProfileFileLogger.info("rule set loaded: id="+parsed.rulesetId()
                    +" version="+parsed.rulesetVersion()+" rules="+parsed.rules().size());
                return ruleSet;
            }
            catch (Exception e) {
                Log.e(TAG, "rule set load failed: " + RULES_ASSET, e);
                DeviceProfileFileLogger.error("rule set load failed: " + RULES_ASSET, e);
                ruleSetUnavailable = true;
                return null;
            }
        }
    }

    public static boolean isRuleSetAvailable(Context context) {
        return getRuleSet(context) != null;
    }

    public static DeviceFingerprint getFingerprint(Context context) {
        DeviceFingerprint local = fingerprint;
        if (local != null) return local;

        synchronized (LOCK) {
            if (fingerprint != null) return fingerprint;
            Context app = applicationContext(context);
            Map<String, String> facts = new HashMap<>();
            try {
                if (app != null) {
                    String[] abis = Build.SUPPORTED_ABIS;
                    if (abis != null && abis.length > 0 && abis[0] != null && !abis[0].isEmpty()) {
                        facts.put(DeviceFingerprint.ABI, abis[0]);
                    }
                    if (Build.VERSION.SDK_INT >= 31) {
                        String socModel = Build.SOC_MODEL;
                        if (socModel != null && !socModel.isEmpty() && !socModel.equals(Build.UNKNOWN)) {
                            facts.put(DeviceFingerprint.SOC_MODEL, socModel);
                        }
                    }
                    facts.put(DeviceFingerprint.ANDROID_API, String.valueOf(Build.VERSION.SDK_INT));
                    facts.put(DeviceFingerprint.CPU_CORES, String.valueOf(Runtime.getRuntime().availableProcessors()));

                    ActivityManager activityManager = (ActivityManager)app.getSystemService(Context.ACTIVITY_SERVICE);
                    if (activityManager != null) {
                        ActivityManager.MemoryInfo memoryInfo = new ActivityManager.MemoryInfo();
                        activityManager.getMemoryInfo(memoryInfo);
                        if (memoryInfo.totalMem > 0) {
                            facts.put(DeviceFingerprint.RAM_MB, String.valueOf(memoryInfo.totalMem / (1024L * 1024L)));
                        }
                    }

                    String renderer = GPUHelper.glGetRenderer(app);
                    if (renderer != null && !renderer.isEmpty()) facts.put(DeviceFingerprint.GL_RENDERER, renderer);

                    short adrenoModelId = GPUHelper.getAdrenoModelId(app);
                    if (adrenoModelId > 0) facts.put(DeviceFingerprint.ADRENO_MODEL, String.valueOf(adrenoModelId));
                }
            }
            catch (Exception e) {
                Log.e(TAG, "fingerprint collection partially failed, keeping collected fields", e);
                DeviceProfileFileLogger.error("fingerprint collection partially failed", e);
            }
            fingerprint = new DeviceFingerprint(facts, System.currentTimeMillis());
            DeviceProfileFileLogger.fingerprint(fingerprint);
            return fingerprint;
        }
    }

    /** 规则表不可用或匹配异常时返回空 plan，绝不把异常抛给 UI。 */
    public static OptimizationPlan resolve(Context context, Map<String, String> runtimeFacts) {
        OptimizationPlan empty = new OptimizationPlan();

        Context appContext = applicationContext(context);
        if (appContext != null && !appContext.getSharedPreferences("device_profile", Context.MODE_PRIVATE)
                .getBoolean("auto_adapt", true)) {
            DeviceProfileFileLogger.info("resolve skipped: auto adapt disabled by user");
            return empty;
        }

        RuleSet set = getRuleSet(context);
        if (set == null) {
            Log.w(TAG, "resolve skipped: rule set unavailable");
            return empty;
        }
        DeviceFingerprint fp = getFingerprint(context);
        Confidence available = fp.isComplete() ? Confidence.HIGH : Confidence.LOW;
        try {
            OptimizationPlan plan = MATCHER.resolve(fp, runtimeFacts, set, overrides(context), available);
            DeviceProfileFileLogger.info("match: actions=[" + joinActions(plan)
                + "] skipped=[" + joinStrings(plan.skipped())
                + "] conflicts=[" + joinConflicts(plan)
                + "] confidence=" + available);
            return plan;
        }
        catch (Exception e) {
            Log.e(TAG, "resolve failed, returning empty plan", e);
            DeviceProfileFileLogger.error("resolve failed, returning empty plan", e);
            return empty;
        }
    }

    private static String joinActions(OptimizationPlan plan) {
        StringBuilder sb = new StringBuilder();
        for (Action action : plan.actions()) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(action.toString());
        }
        return sb.toString();
    }

    private static String joinStrings(java.util.List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String value : values) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(value);
        }
        return sb.toString();
    }

    private static String joinConflicts(OptimizationPlan plan) {
        StringBuilder sb = new StringBuilder();
        for (OptimizationPlan.Conflict conflict : plan.conflicts()) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(conflict.toString());
        }
        return sb.toString();
    }

    public static OverrideStore overrides() {
        return OVERRIDES;
    }

    /** 带持久化的锁定存储（SharedPreferences: device_profile_overrides）。 */
    public static OverrideStore overrides(Context context) {
        Context appContext = applicationContext(context);
        if (appContext == null) return OVERRIDES;

        final android.content.SharedPreferences prefs =
            appContext.getSharedPreferences("device_profile_overrides", Context.MODE_PRIVATE);

        return new OverrideStore(new OverrideStore.Storage() {
            @Override
            public Map<String, String> entries() {
                Map<String, String> result = new java.util.LinkedHashMap<>();
                for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                    result.put(entry.getKey(), entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
                }
                return result;
            }

            @Override
            public void put(String name, String value) {
                prefs.edit().putString(name, value).apply();
            }

            @Override
            public void remove(String name) {
                prefs.edit().remove(name).apply();
            }
        });
    }

    public static void invalidateCache() {
        synchronized (LOCK) {
            ruleSet = null;
            fingerprint = null;
            ruleSetUnavailable = false;
        }
        Log.i(TAG, "cache invalidated");
    }

    private static Context applicationContext(Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }
}
