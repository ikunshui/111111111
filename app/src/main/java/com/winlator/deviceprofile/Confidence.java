package com.winlator.deviceprofile;

import java.util.Locale;

/** 规则命中所需的最低设备指纹置信度。 */
public enum Confidence {
    HIGH, MEDIUM, LOW;

    /** 已知置信度是否满足规则要求（HIGH>MEDIUM>LOW）。 */
    public boolean satisfies(Confidence required) {
        return required == null || ordinal() <= required.ordinal();
    }

    /** 解析失败返回 null，由调用方按配置错误处理，不静默降级。 */
    public static Confidence parse(String value) {
        if (value == null) return null;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ENGLISH));
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }
}
