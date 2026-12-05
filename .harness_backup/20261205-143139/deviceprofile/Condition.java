package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 声明式条件树。三态求值：字段缺失或类型不符一律返回 UNKNOWN，
 * 由 RuleMatcher 保守跳过，绝不把"不知道"当成"匹配"。
 */
public final class Condition {
    public enum Match { TRUE, FALSE, UNKNOWN }

    private final String op;
    private final String field;
    private final String value;
    private final List<String> values;
    private final List<Condition> children;

    private Condition(String op, String field, String value, List<String> values, List<Condition> children) {
        this.op = op;
        this.field = field == null ? "" : field;
        this.value = value == null ? "" : value;
        this.values = values == null ? Collections.<String>emptyList() : values;
        this.children = children == null ? Collections.<Condition>emptyList() : children;
    }

    public static Condition leaf(String field, String op, String value, List<String> values) {
        return new Condition(op, field, value, values, null);
    }

    public static Condition group(String op, List<Condition> children) {
        return new Condition(op, null, null, null, children);
    }

    public String op() { return op; }

    public Match test(Map<String, String> facts) {
        switch (op) {
            case "all": {
                boolean unknown = false;
                for (Condition child : children) {
                    Match m = child.test(facts);
                    if (m == Match.FALSE) return Match.FALSE;
                    if (m == Match.UNKNOWN) unknown = true;
                }
                return unknown ? Match.UNKNOWN : Match.TRUE;
            }
            case "any": {
                boolean unknown = false;
                for (Condition child : children) {
                    Match m = child.test(facts);
                    if (m == Match.TRUE) return Match.TRUE;
                    if (m == Match.UNKNOWN) unknown = true;
                }
                return unknown ? Match.UNKNOWN : Match.FALSE;
            }
            case "none": {
                boolean unknown = false;
                for (Condition child : children) {
                    Match m = child.test(facts);
                    if (m == Match.TRUE) return Match.FALSE;
                    if (m == Match.UNKNOWN) unknown = true;
                }
                return unknown ? Match.UNKNOWN : Match.TRUE;
            }
            default:
                return testLeaf(facts);
        }
    }

    private Match testLeaf(Map<String, String> facts) {
        String raw = facts.get(field);
        if (raw == null || raw.isEmpty()) return Match.UNKNOWN;

        switch (op) {
            case "eq":     return raw.equalsIgnoreCase(value) ? Match.TRUE : Match.FALSE;
            case "neq":    return raw.equalsIgnoreCase(value) ? Match.FALSE : Match.TRUE;
            case "in":     return containsIgnoreCase(values, raw) ? Match.TRUE : Match.FALSE;
            case "none_of":return containsIgnoreCase(values, raw) ? Match.FALSE : Match.TRUE;
            case "contains": return raw.toLowerCase().contains(value.toLowerCase()) ? Match.TRUE : Match.FALSE;
            case "gte": case "lte": {
                Double left = parseNumber(raw);
                Double right = parseNumber(value);
                if (left == null || right == null) return Match.UNKNOWN;
                if (op.equals("gte")) return left >= right ? Match.TRUE : Match.FALSE;
                return left <= right ? Match.TRUE : Match.FALSE;
            }
            default:
                return Match.UNKNOWN;
        }
    }

    private static boolean containsIgnoreCase(List<String> list, String target) {
        for (String item : list) if (item.equalsIgnoreCase(target)) return true;
        return false;
    }

    private static Double parseNumber(String text) {
        try {
            return Double.valueOf(text.trim());
        }
        catch (NumberFormatException e) {
            return null;
        }
    }
}
