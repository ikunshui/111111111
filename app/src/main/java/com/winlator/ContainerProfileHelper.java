package com.winlator;

import android.content.Context;
import android.util.Log;

import com.winlator.container.Container;
import com.winlator.container.DXWrappers;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.DefaultVersion;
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

    private ContainerProfileHelper() {}

    /**
     * 新建容器时 driver / dxvk 版本往往是空的（走默认值）。
     * 不补的话，所有依赖会话事实的规则都会判 UNKNOWN，页面就会显示"跳过"。
     */
    public static Map<String, String> runtimeFacts(JSONObject data) {
        Map<String, String> facts = new HashMap<>();
        try {
            String[] driverIdentifiers = GraphicsDrivers.parseIdentifiers(data.optString("graphicsDriver", ""));
            String driver = driverIdentifiers.length > 0 && !driverIdentifiers[0].isEmpty()
                ? driverIdentifiers[0] : GraphicsDrivers.TURNIP;
            facts.put(DeviceFingerprint.PRIMARY_DRIVER, driver);

            KeyValueSet dxwrapperConfig = new KeyValueSet(data.optString("dxwrapperConfig", ""));
            String dxvkVersion = dxwrapperConfig.get("version");
            if (dxvkVersion.isEmpty()) dxvkVersion = DefaultVersion.DXVK(driver);
            facts.put(DeviceFingerprint.DXVK_VERSION, dxvkVersion);

            // 只有用户真的选了年代预设才放这个事实；自定义时不放，era.* 规则自然判 UNKNOWN 跳过。
            String era = GameEraPreset.normalize(data.optString("gameEra", ""));
            if (GameEraPreset.isPreset(era)) facts.put(DeviceFingerprint.GAME_ERA, era);
        }
        catch (Exception e) {
            Log.w(TAG, "runtime facts fallback used", e);
        }
        return facts;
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
        if (data == null) return;
        String normalized = GameEraPreset.normalize(era);
        try {
            data.put("gameEra", normalized);
            if (!GameEraPreset.isPreset(normalized)) return;

            String eraScreenSize = GameEraPreset.screenSize(normalized);
            if (!eraScreenSize.isEmpty()) data.put("screenSize", eraScreenSize);

            String dxwrapper = GameEraPreset.dxwrapper(normalized);
            // 现代档必须 VKD3D（DXVK 不实现 D3D12）；其它年代不动用户选的包装器。
            if (!dxwrapper.isEmpty()) data.put("dxwrapper", dxwrapper);

            // 预设为主：该档拥有的键直接覆盖，历史遗留的 DXVK 2.3.1 也在这里摘掉。
            data.put("dxwrapperConfig",
                EraConfigText.applyPreset(data.optString("dxwrapperConfig", ""), normalized, lockFrameRate));

            // Turnip：不再写任何显存上限，只把旧版本写的 1GB 清掉。
            if (isTurnip(data)) {
                data.put("graphicsDriverConfig",
                    EraConfigText.cleanLegacyTurnip(data.optString("graphicsDriverConfig", "")));
            }
            applyTurnipConfig(data, GameEraPreset.turnipConfig(normalized));

            // 诊断用：DXVK 默认级别被写死成 none，闪退时什么线索都没有。
            // 只影响日志，不影响渲染；容器自己设过就不动。
            com.winlator.core.EnvVars vars =
                new com.winlator.core.EnvVars(data.optString("envVars", Container.DEFAULT_ENV_VARS));
            if (!vars.has("DXVK_LOG_LEVEL")) {
                vars.put("DXVK_LOG_LEVEL", "warn");
                data.put("envVars", vars.toString());
            }
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "era applied: era=" + normalized
                + " summary=" + GameEraPreset.summary(normalized)
                + " screen=" + data.optString("screenSize", "")
                + " dxwrapper=" + data.optString("dxwrapper", "")
                + " dxwrapperConfig=" + data.optString("dxwrapperConfig", "")
                + " graphicsDriverConfig=" + data.optString("graphicsDriverConfig", ""));
        }
        catch (JSONException e) {
            Log.w(TAG, "cannot write era preset to container data", e);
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

            String currentDXWrapper = data.optString("dxwrapper", "");
            if (GameEraPreset.MODERN.equals(previous) && DXWrappers.VKD3D.equals(currentDXWrapper)) {
                data.put("dxwrapper", Container.DEFAULT_DXWRAPPER);
            }

            data.put("dxwrapperConfig",
                EraConfigText.resetPreset(data.optString("dxwrapperConfig", ""), previous));

            if (isTurnip(data)) {
                data.put("graphicsDriverConfig",
                    EraConfigText.cleanLegacyTurnip(data.optString("graphicsDriverConfig", "")));
            }
            resetTurnipConfig(data, GameEraPreset.turnipKeys(previous));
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

    private static void applyTurnipConfig(JSONObject data, Map<String, String> eraConfig) throws JSONException {
        if (eraConfig.isEmpty()) return;
        if (!isTurnip(data)) return;
        data.put("graphicsDriverConfig", mergeVulkanConfig(
            data.optString("graphicsDriverConfig", ""), eraConfig, new String[0]));
    }

    /** 切回自定义：把预设写过的 Turnip 键从第一段配置里摘掉。 */
    private static void resetTurnipConfig(JSONObject data, String[] keys) throws JSONException {
        if (keys.length == 0) return;
        if (!isTurnip(data)) return;
        data.put("graphicsDriverConfig", mergeVulkanConfig(
            data.optString("graphicsDriverConfig", ""), Collections.emptyMap(), keys));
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
        try {
            return DeviceProfileService.resolve(context, runtimeFacts(data), "new-container");
        }
        catch (Exception e) {
            Log.w(TAG, "resolve failed, creating container with original defaults", e);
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
                        if (action.key().isEmpty() || action.value().isEmpty() || data.has(action.key())) break;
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

    /** 给预览弹窗/页面用的可读文本。 */
    public static String previewText(OptimizationPlan plan) {
        StringBuilder message = new StringBuilder();
        if (plan == null) {
            message.append("规则表不可用，将使用默认值创建\n");
            return message.toString();
        }
        for (Action action : plan.actions()) {
            if (action.isWarning()) message.append("⚠ ").append(action.value()).append('\n');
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
