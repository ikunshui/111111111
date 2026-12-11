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
     * 预设落地：强制覆盖该档拥有的键，同时摘掉历史遗留的 DXVK 版本钉。
     * 用户没勾锁帧时只清掉预设自己写的 30，别人的帧率上限不动。
     */
    public static String applyPreset(String raw, String era, boolean lockFrameRate) {
        String normalized = GameEraPreset.normalize(era);
        Map<String, String> values = GameEraPreset.dxwrapperConfig(normalized, lockFrameRate);
        Map<String, String> current = firstSegment(raw);
        List<String> remove = new ArrayList<>();
        if (GameEraPreset.LEGACY_PINNED_DXVK_VERSION.equals(current.get("version"))) {
            remove.add("version");
        }
        if (GameEraPreset.CLASSIC.equals(normalized) && !lockFrameRate
            && String.valueOf(GameEraPreset.CLASSIC_FRAME_RATE).equals(current.get("framerate"))) {
            remove.add("framerate");
        }
        return mergeFirstSegment(raw, values, remove.toArray(new String[0]));
    }

    /** 切回自定义：清掉该档拥有的键 + 历史遗留的版本钉。 */
    public static String resetPreset(String raw, String era) {
        String normalized = GameEraPreset.normalize(era);
        if (!GameEraPreset.isPreset(normalized)) return raw == null ? "" : raw;

        List<String> remove = new ArrayList<>();
        for (String key : GameEraPreset.dxwrapperKeys(normalized)) remove.add(key);
        if (GameEraPreset.LEGACY_PINNED_DXVK_VERSION.equals(firstSegment(raw).get("version"))) {
            remove.add("version");
        }
        return mergeFirstSegment(raw, new LinkedHashMap<String, String>(), remove.toArray(new String[0]));
    }

    /** 取第一段的键值（'|' 之前）。 */
    public static Map<String, String> firstSegment(String raw) {
        String text = raw == null ? "" : raw;
        int separator = text.indexOf('|');
        return parse(separator >= 0 ? text.substring(0, separator) : text);
    }
}
