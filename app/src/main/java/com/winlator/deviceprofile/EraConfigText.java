package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "预设强制覆盖 / 切回自定义清场"的纯文本实现。
 *
 * 容器里的 dxwrapperConfig 和 graphicsDriverConfig 都是
 * {@code key1=value1,key2=value2|第二段} 这种形状（'|' 分段，',' 分隔键值）。
 * 安卓侧的 KeyValueSet 依赖 androidx，纯 Java 自检用不了，所以这里单独实现一份
 * 规则完全一致的最小解析/写回逻辑，两边共用同一份语义。
 *
 * 只改第一段（Direct3D / Vulkan），后面的段原样保留。
 */
public final class EraConfigText {

    private EraConfigText() {}

    /** 解析一段 "k=v,k=v"；空值和没有 '=' 的碎片直接丢弃。 */
    public static Map<String, String> parse(String segment) {
        Map<String, String> result = new LinkedHashMap<>();
        if (segment == null) return result;
        for (String item : segment.split(",")) {
            String entry = item.trim();
            int separator = entry.indexOf('=');
            if (separator <= 0) continue;
            result.put(entry.substring(0, separator), entry.substring(separator + 1));
        }
        return result;
    }

    public static String join(Map<String, String> values) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    /**
     * 只改第一段：移除 removeKeys，再用 values 强制覆盖，最后拼回后面的段。
     * 返回的新串与旧串语义相同则内容也相同（便于调用方比较后决定是否写盘）。
     */
    public static String mergeFirstSegment(String raw, Map<String, String> values, String[] removeKeys) {
        String text = raw == null ? "" : raw;
        int separator = text.indexOf('|');
        String first = separator >= 0 ? text.substring(0, separator) : text;
        String rest = separator >= 0 ? text.substring(separator) : "";

        Map<String, String> merged = parse(first);
        if (removeKeys != null) {
            for (String key : removeKeys) {
                if (key != null && !key.isEmpty()) merged.remove(key);
            }
        }
        if (values != null) {
            for (Map.Entry<String, String> entry : values.entrySet()) {
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        return join(merged) + rest;
    }

    /**
     * 预设落地：只写该档真正需要的键（现在只剩古董档的可选锁帧），
     * 同时把旧版本写进去的"毒点"清掉：DXVK 2.3.1、cnc-ddraw、1024MB 显存上限。
     */
    public static String applyPreset(String raw, String era, boolean lockFrameRate) {
        return applyPreset(raw, era, lockFrameRate, GameEraPreset.SOC_UNKNOWN, 0);
    }

    public static String applyPreset(String raw, String era, boolean lockFrameRate, String soc) {
        return applyPreset(raw, era, lockFrameRate, soc, 0);
    }

    /**
     * @param physicalRamMb 设备物理内存（MB），0 = 未知。用于把显存上限压到
     *                      "物理内存 1/4"以内，防止显存池把安卓顶到 OOM。
     */
    public static String applyPreset(String raw, String era, boolean lockFrameRate, String soc,
                                     int physicalRamMb) {
        String normalized = GameEraPreset.normalize(era);
        Map<String, String> current = firstSegment(raw);
        Map<String, String> values =
            fillOnly(GameEraPreset.dxwrapperConfig(normalized, lockFrameRate, soc, physicalRamMb), current);
        List<String> remove = new ArrayList<>(legacyKeysToRemove(current, normalized, soc));
        if (GameEraPreset.CLASSIC.equals(normalized) && !lockFrameRate
            && String.valueOf(GameEraPreset.CLASSIC_FRAME_RATE).equals(current.get("framerate"))) {
            remove.add("framerate");
        }
        return mergeFirstSegment(raw, values, remove.toArray(new String[0]));
    }

    /**
     * 显存这类键"以用户为准"：
     * 用户已经填过非空、非 0 的值就原样保留，只给空白/默认的容器注入预设值。
     */
    private static Map<String, String> fillOnly(Map<String, String> preset, Map<String, String> current) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : preset.entrySet()) {
            if (GameEraPreset.isFillOnlyKey(entry.getKey())) {
                String existing = current.get(entry.getKey());
                if (existing != null && !existing.isEmpty() && !existing.equals("0")) continue;
            }
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    /** 切回自定义：清掉该档拥有的键 + 旧版本遗留的毒点。 */
    public static String resetPreset(String raw, String era) {
        return resetPreset(raw, era, GameEraPreset.SOC_UNKNOWN);
    }

    public static String resetPreset(String raw, String era, String soc) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return raw == null ? "" : raw;

        Map<String, String> current = firstSegment(raw);
        List<String> remove = new ArrayList<>(legacyKeysToRemove(current, normalized, soc));
        for (String key : GameEraPreset.dxwrapperKeys(normalized, soc)) remove.add(key);
        // 显存撤掉"这一档预设写进去的那个值"；用户自己设的其它值保留。
        if (String.valueOf(GameEraPreset.maxDeviceMemoryMb(normalized))
            .equals(current.get("maxDeviceMemory"))) {
            remove.add("maxDeviceMemory");
        }
        return mergeFirstSegment(raw, new LinkedHashMap<String, String>(), remove.toArray(new String[0]));
    }

    /**
     * 旧版本预设写进去的值：DXVK 2.3.1、cnc-ddraw、1024MB 显存。
     * 只在值确实等于我们写的那一个时才删，避免误伤用户自己设的其它值。
     */
    private static List<String> legacyKeysToRemove(Map<String, String> current, String era, String soc) {
        List<String> remove = new ArrayList<>();
        // 2.3.1 和 cnc-ddraw 以前是"毒点"，现在按年代 × SoC 矩阵分档启用：
        // 这一档自己就要用它们的时候不能再删，否则预设刚写进去的版本/包装器立刻被清掉。
        List<String> owned = new ArrayList<>();
        for (String key : GameEraPreset.dxwrapperKeys(era, soc)) owned.add(key);
        if (GameEraPreset.LEGACY_PINNED_DXVK_VERSION.equals(current.get("version"))
            && !owned.contains("version")) {
            remove.add("version");
        }
        if (GameEraPreset.LEGACY_DDRAW_WRAPPER.equals(current.get("ddrawWrapper"))
            && !owned.contains("ddrawWrapper")) {
            remove.add("ddrawWrapper");
        }
        return remove;
    }

    /**
     * Vulkan 侧显存上限（Turnip 的 TU_OVERRIDE_HEAP_SIZE / Vortek 的 maxDeviceMemory）。
     */
    public static String applyTurnipPreset(String raw, String era) {
        return applyTurnipPreset(raw, era, 0);
    }

    /**
     * Vulkan 侧（Turnip / Vortek 的 maxDeviceMemory）：必须和 DXVK 侧同值，
     * 所以物理内存兜底也要用同一个参数算。
     */
    public static String applyTurnipPreset(String raw, String era, int physicalRamMb) {
        String normalized = GameEraPreset.normalize(era);
        Map<String, String> current = firstSegment(raw);
        Map<String, String> values = fillOnly(GameEraPreset.turnipConfig(normalized, physicalRamMb), current);
        if (values.isEmpty()) return raw == null ? "" : raw;
        return mergeFirstSegment(raw, values, new String[0]);
    }

    /**
     * 切回自定义：只撤回"这一档预设写进去的那个值"，用户自己设的其它值保留。
     * 预设值是年代映射出来的（1G/2G/4G 或物理内存兜底后的数），不是我们写的一律不动。
     */
    public static String resetTurnipPreset(String raw, String era) {
        return resetTurnipPreset(raw, era, 0);
    }

    public static String resetTurnipPreset(String raw, String era, int physicalRamMb) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return raw == null ? "" : raw;
        Map<String, String> current = firstSegment(raw);
        String written = String.valueOf(GameEraPreset.maxDeviceMemoryMb(normalized, physicalRamMb));
        if (GameEraPreset.maxDeviceMemoryMb(normalized, physicalRamMb) <= 0
            || !written.equals(current.get("maxDeviceMemory"))) {
            return raw == null ? "" : raw;
        }
        return mergeFirstSegment(raw, new LinkedHashMap<String, String>(), new String[]{"maxDeviceMemory"});
    }

    // ---- 环境变量串（"K=V K=V"，按空白分隔） ----

    /** 把预设的 env 强制写进去（同名键覆盖），删掉现代变量，其它键原样保留。 */
    public static String applyEnv(String rawEnv, String era) {
        return applyEnv(rawEnv, era, GameEraPreset.SOC_UNKNOWN, 0);
    }

    public static String applyEnv(String rawEnv, String era, String soc, int physicalRamMb) {
        String normalized = GameEraPreset.normalize(era);
        Map<String, String> values = GameEraPreset.envVars(normalized, soc, physicalRamMb);
        String[] remove = GameEraPreset.envVarsToRemove(normalized);
        if (values.isEmpty() && remove.length == 0) return rawEnv == null ? "" : rawEnv;
        Map<String, String> env = parseEnv(rawEnv);
        for (String key : remove) env.remove(key);
        env.putAll(values);
        return joinEnv(env);
    }

    /** 切回自定义：把预设写过、且值仍是预设值的 env 摘掉，用户改过的值保留。 */
    public static String resetEnv(String rawEnv, String era) {
        return resetEnv(rawEnv, era, GameEraPreset.SOC_UNKNOWN, 0);
    }

    public static String resetEnv(String rawEnv, String era, String soc, int physicalRamMb) {
        Map<String, String> values = GameEraPreset.envVars(GameEraPreset.normalize(era), soc, physicalRamMb);
        if (values.isEmpty()) return rawEnv == null ? "" : rawEnv;
        Map<String, String> env = parseEnv(rawEnv);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getValue().equals(env.get(entry.getKey()))) env.remove(entry.getKey());
        }
        return joinEnv(env);
    }

    public static Map<String, String> parseEnv(String rawEnv) {
        Map<String, String> env = new LinkedHashMap<>();
        if (rawEnv == null) return env;
        for (String item : rawEnv.trim().split("\\s+")) {
            int separator = item.indexOf('=');
            if (separator <= 0) continue;
            env.put(item.substring(0, separator), item.substring(separator + 1));
        }
        return env;
    }

    public static String joinEnv(Map<String, String> env) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    /** 取第一段的键值（'|' 之前）。 */
    public static Map<String, String> firstSegment(String raw) {
        String text = raw == null ? "" : raw;
        int separator = text.indexOf('|');
        return parse(separator >= 0 ? text.substring(0, separator) : text);
    }
}
