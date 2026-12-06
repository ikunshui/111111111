package com.winlator.deviceprofile;

import java.util.Locale;

/**
 * 规则解析出的单个可执行动作，本身不写盘。
 *
 * fallbackValue 是熔断降级时使用的保守值：规则表只声明一个 fallback，
 * 二级降级（floor）由 {@link FallbackPolicy} 按 BOX64 取值域再压一档。
 * 空字符串表示该动作不可降级（例如 CPU_LIST、BLOCK）。
 */
public final class Action {
    public enum Kind {
        ENV_SET, ENV_APPEND, ENV_UNSET,
        BOX64_OVERRIDE, COMPONENT_PIN, CONTAINER_DEFAULT, CPU_LIST, BLOCK
    }

    /** CPU_LIST 的目标进程：box64 对 32 位（WoW64）和 64 位进程用两个独立字段。 */
    public enum CpuListTarget {
        BOTH, NATIVE, WOW64
    }

    private final Kind kind;
    private final String key;
    private final String value;
    private final String fallbackValue;

    public Action(Kind kind, String key, String value) {
        this(kind, key, value, "");
    }

    public Action(Kind kind, String key, String value, String fallbackValue) {
        this.kind = kind;
        this.key = key == null ? "" : key;
        this.value = value == null ? "" : value;
        this.fallbackValue = fallbackValue == null ? "" : fallbackValue;
    }

    public Kind kind() { return kind; }
    public String key() { return key; }
    public String value() { return value; }
    public String fallbackValue() { return fallbackValue; }

    /** 有非空且与当前值不同的 fallback 才值得降级。 */
    public boolean hasFallback() {
        return !fallbackValue.isEmpty() && !fallbackValue.equals(value);
    }

    /** 产出一个同键、值被替换的新动作，fallback 信息保留（便于日志追溯）。 */
    public Action withValue(String newValue) {
        return new Action(kind, key, newValue, fallbackValue);
    }

    public boolean isEnv() {
        return kind == Kind.ENV_SET || kind == Kind.ENV_APPEND || kind == Kind.ENV_UNSET;
    }

    /**
     * CPU_LIST 落到容器的哪个字段。key 为空或 "both" 时两个字段一起写，
     * 这是本次修复的默认行为：32 位游戏读的是 cpuListWoW64，只写 cpuList 等于没生效。
     */
    public CpuListTarget cpuListTarget() {
        String normalized = key.trim().toLowerCase(Locale.ENGLISH);
        if (normalized.equals("wow64") || normalized.equals("32")) return CpuListTarget.WOW64;
        if (normalized.equals("native") || normalized.equals("64")) return CpuListTarget.NATIVE;
        return CpuListTarget.BOTH;
    }

    public static Kind parseKind(String text) {
        if (text == null) return null;
        try {
            return Kind.valueOf(text.trim().toUpperCase(Locale.ENGLISH));
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public String toString() {
        String base = kind + " " + key + (value.isEmpty() ? "" : "=" + value);
        return fallbackValue.isEmpty() || fallbackValue.equals(value) ? base : base + " (fallback=" + fallbackValue + ")";
    }
}
