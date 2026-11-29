package com.winlator.deviceprofile;

import java.util.Locale;

/** 规则解析出的单个可执行动作，本身不写盘。 */
public final class Action {
    public enum Kind {
        ENV_SET, ENV_APPEND, ENV_UNSET,
        BOX64_OVERRIDE, COMPONENT_PIN, CONTAINER_DEFAULT, CPU_LIST, BLOCK
    }

    private final Kind kind;
    private final String key;
    private final String value;

    public Action(Kind kind, String key, String value) {
        this.kind = kind;
        this.key = key == null ? "" : key;
        this.value = value == null ? "" : value;
    }

    public Kind kind() { return kind; }
    public String key() { return key; }
    public String value() { return value; }

    public boolean isEnv() {
        return kind == Kind.ENV_SET || kind == Kind.ENV_APPEND || kind == Kind.ENV_UNSET;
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
        return kind + " " + key + (value.isEmpty() ? "" : "=" + value);
    }
}
