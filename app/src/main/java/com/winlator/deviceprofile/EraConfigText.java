package com.winlator.deviceprofile;

import java.util.LinkedHashMap;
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
     * 预设落地：清掉上一档可能留下的所有预设键，再写当前档的唯一值。
     * 这样从 2D 切到新 3D 不会残留下一个世界的 cnc-ddraw / 1GB 显存 / DXVK 版本。
     */
    public static String applyPreset(String raw, String era, boolean lockFrameRate, String route,
                                     int physicalRamMb) {
        Map<String, String> current = firstSegment(raw);
        Map<String, String> values =
            GameEraPreset.dxwrapperConfig(era, lockFrameRate, route, physicalRamMb);
        // 只清当前档拥有的键；用户在本档里后来手动改的其它键保持不动。
        String[] remove = GameEraPreset.dxwrapperKeys(era, route);
        return mergeFirstSegment(raw, values, remove);
    }

    public static String applyPreset(String raw, String era, boolean lockFrameRate, String route) {
        return applyPreset(raw, era, lockFrameRate, route, 0);
    }

    public static String applyPreset(String raw, String era, boolean lockFrameRate) {
        return applyPreset(raw, era, lockFrameRate, GameEraPreset.SOC_NON_ADRENO, 0);
    }

    /** 切回自定义：清掉预设拥有的 dxwrapper 键。 */
    public static String resetPreset(String raw, String era, String route) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return raw == null ? "" : raw;
        return mergeFirstSegment(raw, new LinkedHashMap<String, String>(),
            GameEraPreset.dxwrapperKeys(normalized, route));
    }

    public static String resetPreset(String raw, String era) {
        return resetPreset(raw, era, GameEraPreset.SOC_NON_ADRENO);
    }

    /**
     * Vulkan 侧显存上限（Vortek / Turnip 的 maxDeviceMemory）。
     * 老 3D / 2D 的 Adreno 写 1024；新 3D 不强制，但切档时移除上一档的预设值。
     */
    public static String applyTurnipPreset(String raw, String era, String route, int physicalRamMb) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return raw == null ? "" : raw;
        Map<String, String> values = GameEraPreset.turnipConfig(normalized, route);
        // 预设切档时清掉旧的 maxDeviceMemory，再把当前档应写的值写回。
        // 新 3D 的“显存不强制”由此真正生效，不会继承上一档的 1GB。
        return mergeFirstSegment(raw, values, new String[]{"maxDeviceMemory"});
    }

    public static String applyTurnipPreset(String raw, String era, int physicalRamMb) {
        return applyTurnipPreset(raw, era, GameEraPreset.SOC_NON_ADRENO, physicalRamMb);
    }

    public static String resetTurnipPreset(String raw, String era, String route) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return raw == null ? "" : raw;
        Map<String, String> current = firstSegment(raw);
        int written = GameEraPreset.vulkanMemoryMb(normalized, route);
        if (written <= 0 || !String.valueOf(written).equals(current.get("maxDeviceMemory"))) {
            return raw == null ? "" : raw;
        }
        return mergeFirstSegment(raw, new LinkedHashMap<String, String>(), new String[]{"maxDeviceMemory"});
    }

    public static String resetTurnipPreset(String raw, String era) {
        return resetTurnipPreset(raw, era, GameEraPreset.SOC_NON_ADRENO);
    }

    // ---- 环境变量串（"K=V K=V"，按空白分隔） ----

    /** 预设拥有的 env 全部替换成当前档的唯一值；其它用户变量原样保留。 */
    public static String applyEnv(String rawEnv, String era, String route, int physicalRamMb) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return rawEnv == null ? "" : rawEnv;
        Map<String, String> env = parseEnv(rawEnv);
        for (String key : GameEraPreset.controlledKeys()) env.remove(key);
        env.putAll(GameEraPreset.envVars(normalized, route, physicalRamMb));
        return joinEnv(env);
    }

    public static String applyEnv(String rawEnv, String era, String route) {
        return applyEnv(rawEnv, era, route, 0);
    }

    public static String applyEnv(String rawEnv, String era) {
        return applyEnv(rawEnv, era, GameEraPreset.SOC_NON_ADRENO, 0);
    }

    /** 切回自定义：只摘掉仍是预设值的 env，用户手改过的值保留。 */
    public static String resetEnv(String rawEnv, String era, String route, int physicalRamMb) {
        Map<String, String> values =
            GameEraPreset.envVars(GameEraPreset.normalize(era), route, physicalRamMb);
        if (values.isEmpty()) return rawEnv == null ? "" : rawEnv;
        Map<String, String> env = parseEnv(rawEnv);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getValue().equals(env.get(entry.getKey()))) env.remove(entry.getKey());
        }
        return joinEnv(env);
    }

    public static String resetEnv(String rawEnv, String era, String route) {
        return resetEnv(rawEnv, era, route, 0);
    }

    public static String resetEnv(String rawEnv, String era) {
        return resetEnv(rawEnv, era, GameEraPreset.SOC_NON_ADRENO, 0);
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
