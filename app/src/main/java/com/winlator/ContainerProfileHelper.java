package com.winlator;

import android.content.Context;
import android.util.Log;

import com.winlator.container.Container;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.DefaultVersion;
import com.winlator.core.GPUHelper;
import com.winlator.core.KeyValueSet;
import com.winlator.deviceprofile.Action;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.EraConfigText;
import com.winlator.deviceprofile.GameEraPreset;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.deviceprofile.PlanApplier;
import com.winlator.deviceprofile.RuleSet;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 新建容器时"设备规则落地"的唯一实现。
 *
 * 完整设置页（ContainerDetailFragment）和简易设置页（ContainerQuickSetupFragment）
 * 都走这里，保证两边算出来的参数完全一致 —— 页面上看到的和后端真正写进去的必须是同一份。
 *
 * 逻辑本身不依赖 View：入参是一个准备写进 Container.loadData 的 JSONObject。
 */
public final class ContainerProfileHelper {

    private static final String TAG = "DeviceProfile";
    /** 容器 JSON 里图形驱动的键，值是 "vulkan,opengl" 两段式。 */
    private static final String GRAPHICS_DRIVER_KEY = "graphicsDriver";

    private ContainerProfileHelper() {}

    /**
     * 新建容器时 driver / dxvk 版本往往是空的（走默认值）。
     * 不补的话，所有依赖会话事实的规则都会判 UNKNOWN，页面就会显示"跳过"。
     *
     * 注意：这里**不能**调 DefaultVersion.DXVK(driver) 的探测分支。
     * 默认驱动在无 Adreno 的机器上是 vortek，DXVK(vortek) 会走 GPUHelper.vkGetApiVersion()，
     * 那是 native 建 VkInstance：MatePad SE（麒麟 710A / Mali-G51）上实测卡死/崩进程，
     * 而本方法在 UI 线程被创建容器流程调用，一崩就是整个进程消失、日志无 FATAL。
     */
    public static Map<String, String> runtimeFacts(Context context, JSONObject data) {
        Map<String, String> facts = new HashMap<>();
        try {
            String[] driverIdentifiers = GraphicsDrivers.parseIdentifiers(data.optString("graphicsDriver", ""));
            String driver = driverIdentifiers.length > 0 && !driverIdentifiers[0].isEmpty()
                ? driverIdentifiers[0] : GraphicsDrivers.TURNIP;
            facts.put(DeviceFingerprint.PRIMARY_DRIVER, driver);

            KeyValueSet dxwrapperConfig = new KeyValueSet(data.optString("dxwrapperConfig", ""));
            String dxvkVersion = dxwrapperConfig.get("version");
            if (dxvkVersion.isEmpty()) {
                dxvkVersion = context != null
                    ? GPUHelper.defaultDxvkVersion(context, driver)
                    : DefaultVersion.MAJOR_DXVK;
            }
            facts.put(DeviceFingerprint.DXVK_VERSION, dxvkVersion);

            // 只有用户真的选了年代预设才放这个事实；自定义时不放，era.* 规则自然判 UNKNOWN 跳过。
            String era = GameEraPreset.normalize(data.optString("gameEra", ""));
            if (GameEraPreset.isPreset(era)) facts.put(DeviceFingerprint.GAME_ERA, era);
        }
        catch (Throwable e) {
            Log.w(TAG, "runtime facts fallback used", e);
        }
        return facts;
    }

    /** 兼容旧调用：没有 Context 时按不探测的保守值走。 */
    public static Map<String, String> runtimeFacts(JSONObject data) {
        return runtimeFacts(null, data);
    }

    public static void applyEra(JSONObject data, String era) {
        applyEra(data, era, true);
    }

    /**
     * 游戏年代预设落地：只处理规则表写不了的容器级配置。
     *
     * - screenSize / winVersion / dxwrapper：分辨率、系统版本、包装器（现代档强制 VKD3D）；
     * - dxwrapperConfig：DirectDraw 包装器、可选帧率上限、DXVK 显存上限；
     * - graphicsDriverConfig：Turnip 最大显存（老游戏"DXVK 卡加载"的主要开关）。
     *
     * **预设为主**：用户选了年代就以预设值覆盖容器里的旧值，不再"只填空缺"。
     * DXVK 版本一律不写：2.4.1 兼容性最好，降级 2.3.1 会让别的游戏花屏/闪退。
     *
     * @param lockFrameRate 用户是否勾了"锁 30 帧"（只有古董档有这个开关）
     */
    public static void applyEra(JSONObject data, String era, boolean lockFrameRate) {
        applyEra(data, era, lockFrameRate, GameEraPreset.SOC_UNKNOWN);
    }

    /**
     * 年代预设落地（带 SoC 家族）。
     *
     * @param soc {@link GameEraPreset#socFamily(DeviceFingerprint)} 的结果，
     *            Adreno 和 Mali 会用两套完全不同的驱动矩阵（见 GameEraPreset 里的表）。
     */
    public static void applyEra(JSONObject data, String era, boolean lockFrameRate, String soc) {
        applyEra(data, era, lockFrameRate, soc, 0);
    }

    /**
     * 年代预设落地（带 SoC 家族 + 物理内存）。
     *
     * @param physicalRamMb 设备物理内存（MB），0 = 未知。显存上限会按"物理内存 1/4"
     *                      兜底后再同时写进 DXVK 与 Vulkan 两侧，两边数值永远一致。
     */
    public static void applyEra(JSONObject data, String era, boolean lockFrameRate, String soc,
                               int physicalRamMb) {
        if (data == null) return;
        String normalized = GameEraPreset.normalize(era);
        try {
            data.put("gameEra", normalized);
            if (!GameEraPreset.isPreset(normalized)) return;

            String eraScreenSize = GameEraPreset.screenSize(normalized);
            if (!eraScreenSize.isEmpty()) data.put("screenSize", eraScreenSize);

            // Windows 版本：容器 JSON 里没有这个键，它只活在容器的 .wine/system.reg，
            // 所以这里必须把"该档要的系统版本"写进 data，建容器/保存时由页面调
            // WineUtils.setWinVersion() 落到注册表。不写的话古董档会拿到默认的 Win10，
            // 红警2/CS1.6 这类老游戏直接起不来（用户实测就是这个现象）。
            data.put("winVersion", GameEraPreset.winVersion(normalized));

            String dxwrapper = GameEraPreset.dxwrapper(normalized, soc);
            // 现代档必须 VKD3D（DXVK 不实现 D3D12）；Mali 上 D3D 退回 WineD3D。
            if (!dxwrapper.isEmpty()) data.put("dxwrapper", dxwrapper);

            // 年代 × SoC 驱动矩阵：Vulkan 和 OpenGL 两段都可能被预设改写。
            // 一定要在这里落盘：光靠启动时兜底不够——容器的默认 OpenGL 是 Gladio，
            // 启动逻辑只在"还是 Zink"时才改，结果预设选的和实跑的永远对不上（2026-12-13 实机踩到）。
            String eraVulkan = GameEraPreset.vulkanDriver(normalized, soc);
            String eraOpenGL = GameEraPreset.openGLDriver(normalized, soc);
            if (!eraVulkan.isEmpty() || !eraOpenGL.isEmpty()) {
                String currentDriver = data.optString("graphicsDriver", "");
                if (currentDriver.isEmpty()) {
                    currentDriver = com.winlator.container.GraphicsDrivers.DEFAULT_VULKAN_DRIVER
                        + "," + com.winlator.container.GraphicsDrivers.DEFAULT_OPENGL_DRIVER;
                }
                if (!eraVulkan.isEmpty()) {
                    currentDriver = com.winlator.container.GraphicsDrivers
                        .replaceVulkanDriver(currentDriver, eraVulkan);
                }
                if (!eraOpenGL.isEmpty()) {
                    currentDriver = com.winlator.container.GraphicsDrivers
                        .replaceOpenGLDriver(currentDriver, eraOpenGL);
                }
                data.put("graphicsDriver", currentDriver);
            }

            // 预设为主：该档拥有的键（显存上限 / 锁帧 / cnc-ddraw / DXVK 版本）直接覆盖。
            data.put("dxwrapperConfig", EraConfigText.applyPreset(
                data.optString("dxwrapperConfig", ""), normalized, lockFrameRate, soc, physicalRamMb));

            // Vulkan 侧显存池：Turnip 的 TU_OVERRIDE_HEAP_SIZE / Vortek 的 maxDeviceMemory，
            // 与上面 DXVK 侧的 maxDeviceMemory 是同一个数（双端严格同步）。
            applyVulkanMemoryConfig(data, normalized, soc, physicalRamMb);

            // 环境变量：关掉 mesa_glthread、删掉 ZINK_* 这类现代变量，
            // 并写入 Vulkan 侧显存池（Adreno 走 TU_OVERRIDE_HEAP_SIZE，Mali 跳过）；D8VK 开关也按预设落。
            data.put("envVars", EraConfigText.applyEnv(
                data.optString("envVars", Container.DEFAULT_ENV_VARS), normalized, soc, physicalRamMb));
            Boolean d8vk = GameEraPreset.d8vk(normalized, soc);
            if (d8vk != null) data.put("d8vk", d8vk ? "1" : "0");

            // 诊断用：DXVK 默认级别被写死成 none，闪退时什么线索都没有。
            // 只影响日志，不影响渲染；容器自己设过就不动。
            com.winlator.core.EnvVars vars =
                new com.winlator.core.EnvVars(data.optString("envVars", Container.DEFAULT_ENV_VARS));
            if (!vars.has("DXVK_LOG_LEVEL")) {
                vars.put("DXVK_LOG_LEVEL", "warn");
                data.put("envVars", vars.toString());
            }
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "era applied: era=" + normalized
                + " soc=" + (soc == null || soc.isEmpty() ? "unknown" : soc)
                + " summary=" + GameEraPreset.summary(normalized, soc)
                + " screen=" + data.optString("screenSize", "")
                + " dxwrapper=" + data.optString("dxwrapper", "")
                + " vramMb=" + GameEraPreset.maxDeviceMemoryMb(normalized, physicalRamMb)
                + " ramMb=" + physicalRamMb
                + " lockFps=" + (lockFrameRate ? GameEraPreset.CLASSIC_FRAME_RATE : "off")
                + " dxwrapperConfig=" + data.optString("dxwrapperConfig", "")
                + " graphicsDriverConfig=" + data.optString("graphicsDriverConfig", ""));
        }
        catch (JSONException e) {
            Log.w(TAG, "cannot write era preset to container data", e);
        }
    }

    /**
     * 预设落盘前的最后一道闸：用「预设套完之后的最终值」再过一遍设备黑名单。
     *
     * 为什么需要：黑名单弹窗发生在套预设**之前**（用户点的是他看到的那个组合），
     * 而年代矩阵在这之后还会改 Vulkan/OpenGL 段。预设一旦改出一个本机必崩的组合，
     * 用户的那次确认就被静默覆盖了（2026-12-13 代码复查发现）。
     *
     * 这里不弹窗：该问的已经问过，直接按建议值修正并留痕。
     *
     * @return {driver, d8vk}，没有命中就原样返回。
     */
    public static String[] enforceBlacklist(Context context, String driver, String d8vk) {
        String currentDriver = driver == null ? "" : driver;
        String currentD8vk = d8vk == null ? "0" : d8vk;
        if (context == null) return new String[]{currentDriver, currentD8vk};
        try {
            List<com.winlator.deviceprofile.DeviceBlacklist.Issue> issues =
                com.winlator.deviceprofile.DeviceBlacklist.check(context, currentDriver, currentD8vk);
            if (issues.isEmpty()) return new String[]{currentDriver, currentD8vk};
            String fixedDriver = com.winlator.deviceprofile.DeviceBlacklist
                .applySuggestions(issues, currentDriver);
            String fixedD8vk = com.winlator.deviceprofile.DeviceBlacklist
                .applyD8VK(issues, currentD8vk);
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.UI,
                "blacklist after preset: driver " + currentDriver + " -> " + fixedDriver
                    + ", d8vk " + currentD8vk + " -> " + fixedD8vk);
            return new String[]{fixedDriver, fixedD8vk};
        }
        catch (Throwable e) {
            Log.w(TAG, "cannot enforce blacklist after preset", e);
            return new String[]{currentDriver, currentD8vk};
        }
    }

    /**
     * 切回「自定义」：把上一档预设写进去的参数清掉、恢复默认。
     *
     * - 分辨率回默认、gameEra 清空（Windows 版本由页面/注册表那边一起改）；
     * - dxwrapperConfig 里该档拥有的键全部移除，历史遗留的 2.3.1 也一并清掉；
     * - 现代档强制写过的 VKD3D 还原成 DXVK，用户自己选的 WINED3D 不碰。
     */
    public static void resetEra(JSONObject data, String previousEra) {
        if (data == null) return;
        String previous = GameEraPreset.normalize(previousEra);
        try {
            data.put("gameEra", "");
            if (!GameEraPreset.isPreset(previous)) return;

            data.put("screenSize", Container.DEFAULT_SCREEN_SIZE);
            // 切回自定义：系统版本也回默认，否则用户从古董档切回来会一直停在 XP。
            data.put("winVersion", com.winlator.win32.WinVersions.DEFAULT_VERSION);

            String currentDXWrapper = data.optString("dxwrapper", "");
            String previousDXWrapper = GameEraPreset.dxwrapper(previous);
            if (!previousDXWrapper.isEmpty() && previousDXWrapper.equals(currentDXWrapper)) {
                data.put("dxwrapper", Container.DEFAULT_DXWRAPPER);
            }

            data.put("envVars", EraConfigText.resetEnv(
                data.optString("envVars", Container.DEFAULT_ENV_VARS), previous));
            // 预设关掉的 D8VK 开关恢复成默认（开）。
            if (GameEraPreset.d8vk(previous) != null) data.remove("d8vk");

            data.put("dxwrapperConfig",
                EraConfigText.resetPreset(data.optString("dxwrapperConfig", ""), previous));

            // Vulkan 侧的显存池两个驱动都有（Turnip / Vortek 共用 maxDeviceMemory 键）。
            if (isTurnip(data) || isVortek(data)) {
                data.put("graphicsDriverConfig",
                    EraConfigText.resetTurnipPreset(data.optString("graphicsDriverConfig", ""), previous));
            }
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                "era reset to custom from=" + previous);
        }
        catch (JSONException e) {
            Log.w(TAG, "cannot reset era preset in container data", e);
        }
    }

    /**
     * Turnip 的配置在 graphicsDriverConfig 的第一个 KeyValueSet 里。
     * 只在 Vulkan 驱动确实是 Turnip 时写：Vortek 的配置结构不同，硬塞会污染用户配置。
     */
    private static boolean isTurnip(JSONObject data) {
        String[] drivers = GraphicsDrivers.parseIdentifiers(data.optString("graphicsDriver", ""));
        return drivers.length > 0 && GraphicsDrivers.TURNIP.equals(drivers[0].trim());
    }

    private static boolean isVortek(JSONObject data) {
        String[] drivers = GraphicsDrivers.parseIdentifiers(data.optString("graphicsDriver", ""));
        return drivers.length > 0 && GraphicsDrivers.VORTEK.equals(drivers[0].trim());
    }

    /**
     * Vulkan 侧显存池。Turnip 读 maxDeviceMemory 出 TU_OVERRIDE_HEAP_SIZE，
     * Vortek 读同一段配置自己的 maxDeviceMemory（VortekRendererComponent）。
     *
     * 注意：这里不能因为"这一档不压显存"就提前 return，否则老预设留下的 1024
     * 会一直赖在配置里（2026-12-13 圣安地列斯全黑那次就是它）。
     * Mali 走 VirGL，没有 Vulkan 池可压，直接跳过。
     */
    private static void applyVulkanMemoryConfig(JSONObject data, String era, String soc,
                                               int physicalRamMb) throws JSONException {
        if (GameEraPreset.isMali(soc)) return;
        if (!isTurnip(data) && !isVortek(data)) return;
        data.put("graphicsDriverConfig",
            EraConfigText.applyTurnipPreset(data.optString("graphicsDriverConfig", ""), era, physicalRamMb));
    }

    /**
     * 只改 graphicsDriverConfig 的 Vulkan 段（'|' 前面那段），OpenGL 段原样保留。
     * values 强制覆盖，removeKeys 移除。
     */
    private static String mergeVulkanConfig(String rawConfig, Map<String, String> values, String[] removeKeys) {
        return EraConfigText.mergeFirstSegment(rawConfig, values, removeKeys);
    }

    /**
     * 编辑已有容器时用：把规则算出的 env 动作合并进"页面上正在编辑的 env 串"，
     * 不写盘、不备份（用户点保存时随容器一起落盘）。
     */
    public static String mergePlanEnv(String envVars, OptimizationPlan plan) {
        return mergePlanEnv(envVars, plan, true);
    }

    /**
     * 只补缺：编辑已有容器时用，避免每次保存都把用户手改过的 env 又按预设改回去。
     */
    public static String mergePlanEnvMissing(String envVars, OptimizationPlan plan) {
        return mergePlanEnv(envVars, plan, false);
    }

    private static String mergePlanEnv(String envVars, OptimizationPlan plan, boolean overwrite) {
        if (plan == null) return envVars;
        com.winlator.core.EnvVars vars = new com.winlator.core.EnvVars(envVars);
        for (Action action : plan.actions()) {
            if (!action.isEnv()) continue;
            switch (action.kind()) {
                case ENV_SET:
                    if (overwrite || !vars.has(action.key())) vars.put(action.key(), action.value());
                    break;
                case ENV_APPEND: {
                    String existing = vars.get(action.key());
                    boolean present = false;
                    for (String token : existing.split(",")) {
                        if (token.trim().equalsIgnoreCase(action.value())) present = true;
                    }
                    if (!present) vars.put(action.key(), existing.isEmpty() ? action.value() : existing + "," + action.value());
                    break;
                }
                case ENV_UNSET:
                    vars.remove(action.key());
                    break;
                default:
                    break;
            }
        }
        return vars.toString();
    }

    /** 解析失败返回 null，由调用方降级为"用原有默认值创建"。 */
    public static OptimizationPlan planFor(Context context, JSONObject data) {
        DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "planFor: enter");
        try {
            Map<String, String> facts = runtimeFacts(context, data);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "planFor: runtime facts " + facts);
            OptimizationPlan plan = DeviceProfileService.resolve(context, facts, "new-container");
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "planFor: done actions="
                + (plan == null ? "null" : String.valueOf(plan.actions().size())));
            return plan;
        }
        catch (Throwable e) {
            // Throwable 而不是 Exception：静态初始化失败（ExceptionInInitializerError）、
            // 缺类（NoClassDefFoundError）这类 Error 以前会直接穿过这里把进程带走，
            // 日志里连一行都不留，只能靠猜。
            Log.w(TAG, "resolve failed, creating container with original defaults", e);
            DeviceProfileFileLogger.error(DeviceProfileFileLogger.LAUNCH,
                "planFor failed, using original container defaults", e);
            return null;
        }
    }

    /**
     * 只填空缺键：用户已决定的字段一律跳过。
     * env 类动作交给 PlanApplier（备份 -> 写 -> 审计 -> 回读校验），失败只记日志不中断创建。
     *
     * @return true 表示 env 写入通过回读校验
     */
    public static boolean apply(Context context, JSONObject data, OptimizationPlan plan) {
        if (context == null || data == null || plan == null) return false;
        boolean verified = false;
        try {
            for (Action action : plan.actions()) {
                switch (action.kind()) {
                    case CPU_LIST: {
                        // 32 位游戏走 cpuListWoW64，只写 cpuList 等于没生效；
                        // key=both（默认）两个字段一起写，native/wow64 只写各自的。
                        if (action.value().isEmpty() || !RuleSet.isValidCpuList(action.value())) break;
                        Action.CpuListTarget target = action.cpuListTarget();
                        if (target != Action.CpuListTarget.WOW64 && !data.has("cpuList")) {
                            data.put("cpuList", action.value());
                        }
                        if (target != Action.CpuListTarget.NATIVE && !data.has("cpuListWoW64")) {
                            data.put("cpuListWoW64", action.value());
                        }
                        break;
                    }
                    case CONTAINER_DEFAULT: {
                        if (action.key().isEmpty() || action.value().isEmpty()) break;
                        // graphicsDriver 是唯一允许覆盖"页面已选值"的键：两个新建页面都会在
                        // apply 之前先塞一个默认驱动，"只填空缺"会让 Mali 自动切 VirGL 永远不生效。
                        if (GRAPHICS_DRIVER_KEY.equals(action.key())) {
                            applyGraphicsDriverOverride(data, action.value());
                            break;
                        }
                        if (data.has(action.key())) break;
                        if ("box64Preset".equals(action.key())
                            && !com.winlator.box64.Box64PresetManager.hasPreset(context, action.value())) {
                            Log.w(TAG, "unknown box64 preset: " + action.value() + ", skipped");
                            break;
                        }
                        data.put(action.key(), action.value());
                        break;
                    }
                    default:
                        break;
                }
            }

            PlanApplier.Result result = applier(context).apply(envWriter(data), "new-container", plan, true);
            verified = result.verified;
            Log.i(TAG, "new container apply result: " + result);
        }
        catch (Exception e) {
            Log.w(TAG, "device profile apply failed, keeping original defaults", e);
        }
        return verified;
    }

    /**
     * Mali 自动切 VirGL 的唯一落地点。
     *
     * graphicsDriver 是 "vulkan,opengl" 两段（GraphicsDrivers.parseIdentifiers），
     * 所以这里只替换 OpenGL 段、保留 Vulkan 段 —— Mali 没有可用的 Turnip，
     * Vulkan 段继续保持 Vortek 包装，不要连带把用户已经能用的 Vulkan 配置改掉。
     *
     * 保守策略（宁可不动，也不要把能亮的机器改成黑屏）：
     * 1. 目标 OpenGL 驱动已经是当前值 —— 不动；
     * 2. OpenGL 段不是默认 Gladio（用户显式选了 Zink 等）—— 不动；
     * 3. 用户在 OpenGL 驱动的配置对话框里改过参数（第二段非空）—— 不动。
     */
    private static void applyGraphicsDriverOverride(JSONObject data, String wanted) {
        try {
            String[] wantedIds = GraphicsDrivers.parseIdentifiers(wanted);
            String wantedOpenGL = wantedIds.length > 1 ? wantedIds[1] : "";
            if (!GraphicsDrivers.isOpenGLDriver(wantedOpenGL)) {
                Log.w(TAG, "graphics driver rule rejected, not an OpenGL driver: " + wanted);
                return;
            }

            String current = data.optString(GRAPHICS_DRIVER_KEY, "");
            String[] currentIds = GraphicsDrivers.parseIdentifiers(current);
            String currentOpenGL = currentIds.length > 1 ? currentIds[1] : "";

            if (wantedOpenGL.equals(currentOpenGL)) return;

            // Vulkan 段被显式关掉（none）是用户/黑名单给出的逃生口：
            // 这台机器的 Vulkan 一建 instance 就崩，别再按 Mali 规则把 OpenGL 段改走。
            if (GraphicsDrivers.isVulkanDisabled(currentIds[0])) {
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                    "graphics driver kept: Vulkan explicitly disabled, rule wanted " + wantedOpenGL);
                return;
            }

            if (!GraphicsDrivers.GLADIO.equals(currentOpenGL)) {
                Log.i(TAG, "graphics driver kept: user picked " + currentOpenGL
                    + ", rule wanted " + wantedOpenGL);
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                    "graphics driver kept: current=" + currentOpenGL + " rule=" + wantedOpenGL);
                return;
            }

            KeyValueSet[] configs = GraphicsDrivers.parseConfigs(
                current, data.optString("graphicsDriverConfig", ""));
            if (configs.length > 1 && !configs[1].isEmpty()) {
                Log.i(TAG, "graphics driver kept: OpenGL driver has user config");
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                    "graphics driver kept: OpenGL config not empty, rule=" + wantedOpenGL);
                return;
            }

            String next = currentIds[0] + "," + wantedOpenGL;
            data.put(GRAPHICS_DRIVER_KEY, next);

            // graphicsDriverConfig 是 "vulkan段|opengl段"。旧值常常没有分隔符
            // （年代预设写的 Turnip 显存上限就是这种单段：Turnip 属于 Vulkan 段）。
            // 切换后值是复合串 "vortek,virgl"，而 parseConfigs 只认单段驱动标识，
            // 会两段都判不出、把配置整段丢掉。这里补成 "原配置|"，把它钉在 Vulkan 段上。
            String rawConfig = data.optString("graphicsDriverConfig", "");
            if (!rawConfig.isEmpty() && rawConfig.indexOf('|') == -1) {
                data.put("graphicsDriverConfig", rawConfig + "|");
            }

            Log.i(TAG, "graphics driver switched: " + current + " -> " + next);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                "graphics driver switched: " + current + " -> " + next
                    + " (Mali: Turnip/Vortek 不出图，OpenGL 段改走 VirGL)");
        }
        catch (Exception e) {
            Log.w(TAG, "cannot switch graphics driver to " + wanted, e);
        }
    }

    /** 给预览弹窗/页面用的可读文本。 */
    public static String previewText(OptimizationPlan plan) {
        StringBuilder message = new StringBuilder();
        if (plan == null) {
            message.append("规则表不可用，将使用默认值创建\n");
            return message.toString();
        }
        for (Action action : plan.actions()) {
            if (action.isWarning()) message.append("⚠ ").append(action.value()).append('\n');
            else if (action.kind() == Action.Kind.CONTAINER_DEFAULT && GRAPHICS_DRIVER_KEY.equals(action.key()))
                message.append("将切换图形驱动: ").append(action.value())
                    .append("（检测到 Mali，OpenGL 段自动改走 VirGL）\n");
            else message.append("将应用: ").append(action).append('\n');
        }
        for (String skipped : plan.skipped()) message.append("跳过: ").append(skipped).append('\n');
        for (OptimizationPlan.Conflict conflict : plan.conflicts()) message.append("冲突: ").append(conflict).append('\n');
        return message.toString();
    }

    /** 兼容性警告原文（例如三星 Xclipse），由 UI 决定怎么展示。 */
    public static List<String> warnings(OptimizationPlan plan) {
        List<String> result = new ArrayList<>();
        if (plan == null) return result;
        for (Action action : plan.actions()) if (action.isWarning()) result.add(action.value());
        return result;
    }

    /** 只把"会被应用"的动作列出来，供简易页的折叠卡片直接显示。 */
    public static String actionSummary(OptimizationPlan plan) {
        if (plan == null) return "规则表不可用";
        StringBuilder sb = new StringBuilder();
        for (Action action : plan.actions()) {
            if (action.isWarning() || action.kind() == Action.Kind.CPU_LIST) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(action.key()).append('=').append(action.value());
        }
        if (sb.length() == 0) return "无规则命中";
        return sb.toString();
    }

    public static PlanApplier applier(Context context) {
        File base = new File(context.getFilesDir(), "deviceprofile");
        return new PlanApplier.Default(new File(base, "backups"), new File(base, "audit"));
    }

    /** 把 JSONObject 的 envVars 暴露成 PlanApplier 需要的读写视图。 */
    public static PlanApplier.EnvWriter envWriter(final JSONObject data) {
        return new PlanApplier.EnvWriter() {
            @Override
            public Map<String, String> read() {
                // 新建容器的 data 里没有 envVars，直接读会得到空表：
                // 规则写回后容器只剩规则那几条，DEFAULT_ENV_VARS 全被丢掉。
                String raw = data.optString("envVars", "");
                if (raw.trim().isEmpty()) raw = Container.DEFAULT_ENV_VARS;
                return parseEnvVars(raw);
            }

            @Override
            public void write(Map<String, String> next) {
                try {
                    data.put("envVars", joinEnvVars(next));
                }
                catch (JSONException e) {
                    Log.w(TAG, "cannot write envVars back to container data", e);
                }
            }
        };
    }

    /** 与 EnvVars 相同的 "K=V K=V" 解析规则：按空白切分，只按第一个 '=' 拆键值。 */
    public static Map<String, String> parseEnvVars(String value) {
        Map<String, String> result = new LinkedHashMap<>();
        if (value == null) return result;

        String text = value.trim();
        int index = 0;
        while (index < text.length()) {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
            int start = index;
            while (index < text.length() && !Character.isWhitespace(text.charAt(index))) index++;
            if (index <= start) continue;
            String item = text.substring(start, index);
            int separator = item.indexOf('=');
            if (separator <= 0) continue;
            result.put(item.substring(0, separator), item.substring(separator + 1));
        }
        return result;
    }

    public static String joinEnvVars(Map<String, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }
}
