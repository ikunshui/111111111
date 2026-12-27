package com.winlator.deviceprofile;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import com.winlator.core.GPUHelper;

import java.io.File;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * 运行时事实（graphics.primaryDriver）不属于设备自身属性，由启动路径通过
 * {@link #setLaunchFacts(Map)} 登记一次；之后所有调用方（含拿不到 Container 的
 * box64 rc 注入、设备适配页）都能看到同一套事实，避免"页面显示的动作"和
 * "实际生效的动作"不一致。
 *
 * 不持有任何 Context 引用（不缓存 Activity，也不缓存 Application），只在使用瞬间取
 * context.getApplicationContext().getAssets()。
 */
public final class DeviceProfileService {
    private static final String TAG = "DeviceProfile";
    private static final String RULES_ASSET = "deviceprofile/rules.json";

    private static final Object LOCK = new Object();
    private static final RuleMatcher MATCHER = new RuleMatcher();
    private static final OverrideStore IN_MEMORY_OVERRIDES = new OverrideStore();

    private static volatile RuleSet ruleSet;
    private static volatile DeviceFingerprint fingerprint;
    private static volatile boolean ruleSetUnavailable;
    private static volatile Map<String, String> launchFacts = Collections.emptyMap();
    private static volatile LaunchGuard guard;
    private static volatile String activeScope;
    /** 本进程本次启动的判定结果，按 scope 缓存，避免多次 resolve 各算一套。 */
    private static final Map<String, LaunchGuard.Diagnosis> activeDiagnoses = new java.util.concurrent.ConcurrentHashMap<>();

    private DeviceProfileService() {}

    /** 登记本次启动的运行时事实（当前只有 graphics.primaryDriver）。重复调用以最后一次为准。 */
    public static void setLaunchFacts(Map<String, String> runtimeFacts) {
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        if (runtimeFacts != null) {
            for (Map.Entry<String, String> entry : runtimeFacts.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                if (entry.getValue().trim().isEmpty()) continue;
                copy.put(entry.getKey(), entry.getValue().trim());
            }
        }
        launchFacts = Collections.unmodifiableMap(copy);
        if (!copy.isEmpty()) {
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "launch facts registered: " + copy);
        }
    }

    public static Map<String, String> launchFacts() {
        return launchFacts;
    }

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
                    DeviceProfileFileLogger.error(DeviceProfileFileLogger.RULES, "rule set invalid: " + errors, null);
                    ruleSetUnavailable = true;
                    return null;
                }
                ruleSet = parsed;
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.RULES, "rule set loaded: id="+parsed.rulesetId()
                    +" version="+parsed.rulesetVersion()+" rules="+parsed.rules().size());
                return ruleSet;
            }
            catch (Throwable e) {
                // Error（缺类/静态初始化失败）以前会直接穿过去把进程带走，这里一并记下。
                Log.e(TAG, "rule set load failed: " + RULES_ASSET, e);
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.RULES, "rule set load failed: " + RULES_ASSET, e);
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
                    String board = Build.BOARD;
                    if (board != null && !board.isEmpty() && !board.equals(Build.UNKNOWN)) {
                        // 规则表用小写 "sm7" 匹配，Build.BOARD 在不同厂商手里大小写不定。
                        facts.put(DeviceFingerprint.BOARD, board.toLowerCase(java.util.Locale.ENGLISH));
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

                    // 按实际拓扑选最多 4 个性能核，不依赖 SoC 型号表，也不硬编码核心号。
                    CpuTopology topology = CpuTopology.read();
                    if (topology.coreCount() > 0) {
                        facts.put(DeviceFingerprint.CPU_MAX_MHZ, String.valueOf(topology.maxFreqMhz()));
                        String perfList = topology.affinityCoreCsv();
                        if (!perfList.isEmpty()) facts.put(DeviceFingerprint.CPU_PERF_LIST, perfList);
                        if (topology.isLowPerformance()) {
                            facts.put(DeviceFingerprint.CPU_LOW_PERF, "1");
                            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.RULES,
                                topology.lowPerformanceWarning());
                        }
                        DeviceProfileFileLogger.info(DeviceProfileFileLogger.RULES, topology.describe());
                    }

                    String renderer = GPUHelper.glGetRenderer(app);
                    if (renderer != null && !renderer.isEmpty()) facts.put(DeviceFingerprint.GL_RENDERER, renderer);
                    String glVendor = GPUHelper.glGetVendor(app);
                    if (glVendor != null && !glVendor.isEmpty()) facts.put(DeviceFingerprint.GL_VENDOR, glVendor);

                    short adrenoModelId = GPUHelper.getAdrenoModelId(app);
                    if (adrenoModelId > 0) facts.put(DeviceFingerprint.ADRENO_MODEL, String.valueOf(adrenoModelId));

                }
            }
            catch (Throwable e) {
                Log.e(TAG, "fingerprint collection partially failed, keeping collected fields", e);
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.RULES, "fingerprint collection partially failed", e);
            }
            // 即使在采集 GPU 字段时发生异常，也要落唯一路线/T1-T3；缺失字段按非 Adreno、
            // RAM 兜底，绝不让规则层拿到半套事实后多头判定。
            DeviceFingerprint snapshot = new DeviceFingerprint(facts, System.currentTimeMillis());
            facts.put(DeviceFingerprint.GPU_ROUTE, SocMatrix.gpuRoute(snapshot));
            facts.put(DeviceFingerprint.CPU_TIER, SocMatrix.cpuTier(snapshot));
            fingerprint = new DeviceFingerprint(facts, System.currentTimeMillis());
            DeviceProfileFileLogger.fingerprint(DeviceProfileFileLogger.RULES, fingerprint);
            return fingerprint;
        }
    }

    /** 规则表不可用或匹配异常时返回空 plan，绝不把异常抛给 UI。 */
    public static OptimizationPlan resolve(Context context, Map<String, String> runtimeFacts) {
        return resolve(context, runtimeFacts, "auto");
    }

    /**
     * 解析入口。崩溃检测不再介入匹配：plan 永远是规则表算出来的那一份，
     * 闪退只触发弹窗，由用户自己决定要不要去设备适配页调整。
     *
     * @param caller 调用方标签（ui / launch / box64rc / new-container / turnip），只用于日志归因，
     *               因为同一次启动会有多个调用方各解析一次。
     */
    public static OptimizationPlan resolve(Context context, Map<String, String> runtimeFacts, String caller) {
        OptimizationPlan empty = new OptimizationPlan();
        final String tag = caller == null || caller.isEmpty() ? "auto" : caller;

        Context appContext = applicationContext(context);
        if (appContext != null && !appContext.getSharedPreferences("device_profile", Context.MODE_PRIVATE)
                .getBoolean("auto_adapt", true)) {
            DeviceProfileFileLogger.info(channelFor(tag), "resolve["+tag+"] skipped: auto adapt disabled by user");
            return empty;
        }

        RuleSet set = getRuleSet(context);
        if (set == null) {
            Log.w(TAG, "resolve["+tag+"] skipped: rule set unavailable");
            return empty;
        }
        DeviceFingerprint fp = getFingerprint(context);

        // 会话级事实打底，调用方显式传入的优先。
        Map<String, String> merged = new LinkedHashMap<>(launchFacts);
        if (runtimeFacts != null) merged.putAll(runtimeFacts);

        Confidence available = fp.isComplete() ? Confidence.HIGH : Confidence.LOW;
        DeviceProfileFileLogger.info(channelFor(tag), "resolve["+tag+"] enter ruleset="+set.rulesetVersion()
            +" facts="+merged.size()+" confidence="+available);
        try {
            OptimizationPlan plan = MATCHER.resolve(fp, merged, set, overrides(context), available);
            DeviceProfileFileLogger.info(channelFor(tag), "resolve["+tag+"] matcher done actions="+plan.actions().size());
            Action affinity = buildAffinityAction(fp, cpuAffinityEnabled(context));
            if (affinity != null) {
                plan.addAction(affinity);
                plan.addNote("cpu affinity: " + affinityLabel()
                    + " [" + affinity.value() + "]");
            }
            logMatch(tag, plan, merged, available);
            return plan;
        }
        catch (Throwable e) {
            // 同上：Error 也要落盘，否则崩溃现场只剩一行指纹信息。
            Log.e(TAG, "resolve["+tag+"] failed, returning empty plan", e);
            DeviceProfileFileLogger.error(channelFor(tag), "resolve["+tag+"] failed, returning empty plan", e);
            return empty;
        }
    }

    /** CPU 亲和性开关。沿用旧 key，老用户设置不丢。 */
    public static final String PREF_CPU_AFFINITY = "big_core_only";

    public static boolean cpuAffinityEnabled(Context context) {
        Context appContext = applicationContext(context);
        if (appContext == null) return false;
        return appContext.getSharedPreferences("device_profile", Context.MODE_PRIVATE)
            .getBoolean(PREF_CPU_AFFINITY, true);
    }

    /**
     * 把 CPU 亲和性翻译成一条 CPU_LIST 动作。
     *
     * 纯函数，方便离线自检。开关关闭或拓扑不可用时返回 null。
     * native / WoW64 通过 key="both" 同步，不分开写。
     */
    static Action buildAffinityAction(DeviceFingerprint fingerprint, boolean enabled) {
        if (!enabled) return null;
        String list = buildAffinityCsv(fingerprint);
        if (list.isEmpty()) return null;
        return new Action(Action.Kind.CPU_LIST, "both", list);
    }

    private static String affinityLabel() {
        return "4-core affinity";
    }

    /**
     * 拓扑算法选出的 4 核列表。检测失败（指纹里没有 cpu.perfList）时退回全核：
     * 全核也是合法选择，并且不会越界；没有 cpu.cores 时返回空串，不下发动作。
     */
    public static String buildAffinityCsv(DeviceFingerprint fingerprint) {
        if (fingerprint == null) return "";
        String perfList = fingerprint.get(DeviceFingerprint.CPU_PERF_LIST);
        if (!perfList.isEmpty() && RuleSet.isValidCpuList(perfList)) {
            int cores = parseInt(fingerprint.get(DeviceFingerprint.CPU_CORES), 0);
            if (cores <= 0 || validWithin(perfList, cores)) return perfList;
        }
        // 同构/读不到/检测失败：全核。编号严格限定在 0..cores-1。
        int cores = parseInt(fingerprint.get(DeviceFingerprint.CPU_CORES), 0);
        if (cores <= 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cores; i++) {
            if (i > 0) sb.append(',');
            sb.append(i);
        }
        return sb.toString();
    }

    private static int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text == null ? "" : text.trim());
        }
        catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean validWithin(String csv, int cores) {
        for (String item : csv.split(",")) {
            try {
                int index = Integer.parseInt(item.trim());
                if (index < 0 || index >= cores) return false;
            }
            catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /**
     * UI 预览入口：补上「假设事实」，让适配页展示的是"如果现在用 Turnip 启动会应用什么"，
     * 而不是因为没有会话事实就把一半规则记成 UNKNOWN。
     *
     * 注意这是假设，不写盘、不登记会话事实，日志里用 ui-preview 归因。
     */
    public static OptimizationPlan resolveForUi(Context context) {
        Map<String, String> assume = new LinkedHashMap<>();
        assume.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        assume.put(DeviceFingerprint.DXVK_VERSION, com.winlator.core.DefaultVersion.DXVK("turnip"));
        return resolve(context, assume, "ui-preview");
    }

    /**
     * 匹配日志。字段齐全时 INFO；有规则因字段缺失被判 UNKNOWN 时降级为 WARN，
     * 因为那意味着"规则表里有规则这次根本没参与决策"。
     *
     * 标记只有一个 skippedUnknown：崩溃不再降级参数，所以不存在 degraded 这种状态，
     * 留着它只会让 UI 预览看起来像被熔断过。
     */
    private static void logMatch(String tag, OptimizationPlan plan, Map<String, String> facts, Confidence available) {
        String driver = facts.containsKey(DeviceFingerprint.PRIMARY_DRIVER)
            ? facts.get(DeviceFingerprint.PRIMARY_DRIVER) : "unknown";
        int skippedUnknown = 0;
        for (String skipped : plan.skipped()) if (skipped.contains("UNKNOWN")) skippedUnknown++;
        String line = "match["+tag+"] driver="+driver
            +" rules="+plan.coverage()
            +" actions=["+plan.actionsJoined()+"]"
            +" skipped=["+OptimizationPlan.join(plan.skipped())+"]"
            +" notes=["+OptimizationPlan.join(plan.notes())+"]"
            +" conflicts=["+joinConflicts(plan)+"]"
            +" confidence="+available
            +" skippedUnknown="+skippedUnknown;

        String channel = channelFor(tag);
        if (skippedUnknown > 0) {
            DeviceProfileFileLogger.warn(channel, line);
            Log.w(TAG, line);
        }
        else {
            DeviceProfileFileLogger.info(channel, line);
        }
    }

    /** UI 预览进 UI 文件，启动链路进 RULES 文件：一次启动会解析四五次，分开才看得清。 */
    private static String channelFor(String tag) {
        return tag != null && tag.startsWith("ui")
            ? DeviceProfileFileLogger.UI : DeviceProfileFileLogger.RULES;
    }

    private static String joinConflicts(OptimizationPlan plan) {
        StringBuilder sb = new StringBuilder();
        for (OptimizationPlan.Conflict conflict : plan.conflicts()) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(conflict);
        }
        return sb.toString();
    }

    /** 带持久化的锁定存储（SharedPreferences: device_profile_overrides）。 */
    public static OverrideStore overrides(Context context) {
        Context appContext = applicationContext(context);
        if (appContext == null) return IN_MEMORY_OVERRIDES;

        final android.content.SharedPreferences prefs =
            appContext.getSharedPreferences("device_profile_overrides", Context.MODE_PRIVATE);

        return new OverrideStore(new OverrideStore.Storage() {
            @Override
            public Map<String, String> entries() {
                Map<String, String> result = new LinkedHashMap<>();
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

    /**
     * 启动登记：读上次状态判定是否闪退，并把本次 RUNNING 落盘。
     *
     * 同一进程内对同一 scope 只做一次——启动路径会按 stage 多次 resolve，
     * 若每次都 beginRun，第一次写下的 RUNNING 会被自己误读成崩溃。
     */
    public static LaunchGuard.Diagnosis beginRun(Context context, String scope, String rulesetVersion) {
        if (scope == null || scope.trim().isEmpty()) return LaunchGuard.Diagnosis.none("");
        String key = scope.trim();

        synchronized (LOCK) {
            LaunchGuard.Diagnosis cached = activeDiagnoses.get(key);
            if (cached != null) return cached;

            LaunchGuard guard = launchGuard(context);
            if (guard == null) return LaunchGuard.Diagnosis.none(key);

            LaunchGuard.Diagnosis diagnosis = guard.beginRun(key, System.currentTimeMillis(),
                rulesetVersion == null ? "" : rulesetVersion, "");
            registerDiagnosis(key, diagnosis);
            activeScope = key;
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.STATE,
                "begin " + key + " launch=" + (diagnosis.crashed ? "crash" : "clean") + " " + diagnosis.describe());
            return diagnosis;
        }
    }

    /** 正常退出登记。任何异常都不影响退出流程。 */
    public static void endRun(Context context, String scope) {
        if (scope == null || scope.trim().isEmpty()) return;
        String key = scope.trim();
        synchronized (LOCK) {
            activeDiagnoses.remove(key);
            if (key.equals(activeScope)) activeScope = null;
            LaunchGuard guard = launchGuard(context);
            if (guard == null) return;
            try {
                guard.endRun(key, System.currentTimeMillis(), currentRulesetVersion(context));
            }
            catch (Exception e) {
                Log.w(TAG, "endRun failed for " + key, e);
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.STATE, "end failed for " + key, e);
            }
        }
    }

    public static LaunchGuard.Diagnosis lastDiagnosis(String scope) {
        if (scope == null) return null;
        return activeDiagnoses.get(scope.trim());
    }

    /**
     * 当前正在启动的作用域。box64 rc 注入等拿不到 Container 的调用方用它来对齐熔断结果，
     * 否则"设备页显示已降级、实际 rc 里还是激进值"。
     */
    public static String activeScope() {
        return activeScope;
    }

    /** 登记判定结果（beginRun 与自检共用）。 */
    static void registerDiagnosis(String scope, LaunchGuard.Diagnosis diagnosis) {
        if (scope == null || diagnosis == null) return;
        activeDiagnoses.put(scope, diagnosis);
    }

    private static LaunchGuard launchGuard(Context context) {
        LaunchGuard local = guard;
        if (local != null) return local;
        Context app = applicationContext(context);
        if (app == null) return null;

        synchronized (LOCK) {
            if (guard != null) return guard;
            try {
                File dir = new File(app.getFilesDir(), "deviceprofile/run_state");
                guard = new LaunchGuard(new RunStateStore(dir));
                return guard;
            }
            catch (Exception e) {
                Log.w(TAG, "launch guard unavailable", e);
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.STATE,
                    "run_state: guard unavailable, crash detection disabled this launch", e);
                return null;
            }
        }
    }

    private static String currentRulesetVersion(Context context) {
        RuleSet set = getRuleSet(context);
        return set == null ? "" : set.rulesetVersion();
    }

    /**
     * 容器 + exe 组成熔断作用域：一个游戏崩了不该拖累别的游戏。
     * 没有 exe（直接启动容器、没有快捷方式）时退化为 "c<id>:*"，容器内所有程序共享一份状态。
     */
    public static String scopeOf(int containerId, String executable) {
        String exe = executable == null ? "" : executable.trim();
        int slash = Math.max(exe.lastIndexOf('\\'), exe.lastIndexOf('/'));
        if (slash >= 0) exe = exe.substring(slash + 1);
        exe = exe.toLowerCase(java.util.Locale.ENGLISH);
        return "c" + containerId + ":" + (exe.isEmpty() ? "*" : exe);
    }

    private static Context applicationContext(Context context) {
        if (context == null) return null;
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }
}
