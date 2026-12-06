package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 降级策略：把已匹配的 plan 换成保守值，本身不写盘。
 *
 * 两档：
 *  L1 —— 用规则表里声明的 fallback_value（每条动作自己知道退到哪）；
 *  L2 —— 在 L1 基础上再压到"地板值"：box64 按键给死上限，其余键沿用 fallback。
 *
 * 所有产出值都要过 RuleSet 的取值域校验，否则 box64 会整段忽略，
 * 那比不降级更糟：日志显示"已降级"，实际没生效。
 */
public final class FallbackPolicy {

    /** 二级降级的地板值：不论规则写什么，都不允许比这里更激进。 */
    private static final Map<String, String> FLOOR;
    /** 有大小顺序的键，用于"取更保守的那个"。 */
    private static final Map<String, List<String>> ORDER;

    static {
        Map<String, String> floor = new HashMap<>();
        floor.put("BOX64_DYNAREC_FORWARD", "256");
        floor.put("BOX64_DYNAREC_BIGBLOCK", "1");
        floor.put("BOX64_DYNAREC_SAFEFLAGS", "2");
        floor.put("BOX64_DYNAREC_STRONGMEM", "2");
        floor.put("BOX64_DYNAREC_X87DOUBLE", "1");
        floor.put("BOX64_DYNAREC_CALLRET", "0");
        floor.put("BOX64_DYNAREC_NATIVEFLAGS", "0");
        floor.put("BOX64_DYNAREC_WEAKBARRIER", "0");
        floor.put("BOX64_DYNAREC_FASTNAN", "0");
        floor.put("BOX64_DYNAREC_FASTROUND", "0");
        floor.put("BOX64_DYNAREC_WAIT", "1");
        FLOOR = Collections.unmodifiableMap(floor);

        Map<String, List<String>> order = new HashMap<>();
        order.put("BOX64_DYNAREC_FORWARD", Arrays.asList("0", "128", "256", "512", "1024"));
        order.put("BOX64_DYNAREC_BIGBLOCK", Arrays.asList("0", "1", "2", "3"));
        order.put("BOX64_DYNAREC_SAFEFLAGS", Arrays.asList("0", "1", "2"));
        order.put("BOX64_DYNAREC_STRONGMEM", Arrays.asList("0", "1", "2", "3", "4"));
        order.put("BOX64_DYNAREC_WEAKBARRIER", Arrays.asList("0", "1", "2"));
        order.put("BOX64_DYNAREC_FASTROUND", Arrays.asList("0", "1", "2"));
        ORDER = Collections.unmodifiableMap(order);
    }

    private FallbackPolicy() {}

    /** level<=0 原样返回（仍复制一份，调用方不能改到原 plan）。 */
    public static OptimizationPlan degrade(OptimizationPlan plan, int level) {
        OptimizationPlan out = copyShell(plan);
        if (plan == null) return out;
        if (level <= 0) {
            for (Action action : plan.actions()) out.addAction(action);
            return out;
        }

        for (Action action : plan.actions()) {
            String next = degradedValue(action, level);
            if (next == null || next.equals(action.value())) {
                out.addAction(action);
                continue;
            }
            out.addAction(action.withValue(next));
            out.addNote("degraded L" + Math.min(level, LaunchGuard.MAX_LEVEL) + " "
                + action.key() + " " + action.value() + "->" + next
                + " (" + (action.kind() == Action.Kind.BOX64_OVERRIDE ? "box64" : "component") + ")");
        }
        return out;
    }

    /** 结合 Diagnosis 的便捷入口：未崩溃时 level 为 0，等价于不降级。 */
    public static OptimizationPlan degrade(OptimizationPlan plan, LaunchGuard.Diagnosis diagnosis) {
        return degrade(plan, diagnosis == null ? 0 : diagnosis.level);
    }

    /** 算出该动作在给定档位的值；不需要降级返回 null。 */
    static String degradedValue(Action action, int level) {
        if (action == null || level <= 0) return null;

        String candidate = action.hasFallback() ? action.fallbackValue() : null;
        if (level >= 2 && action.kind() == Action.Kind.BOX64_OVERRIDE) {
            String floor = floorFor(action.key(), candidate != null ? candidate : action.value());
            if (floor != null) candidate = floor;
        }
        if (candidate == null || candidate.isEmpty()) return null;
        if (candidate.equals(action.value())) return null;

        // 越域的值直接放弃降级，宁可保持原值也不要写一个 box64 会忽略的值。
        if (action.kind() == Action.Kind.BOX64_OVERRIDE && !RuleSet.isBox64ValueAllowed(action.key(), candidate)) {
            return null;
        }
        return candidate;
    }

    /** 取"当前值与地板值中更保守的一个"，避免把已经是 128 的 FORWARD 反向抬到 256。 */
    static String floorFor(String key, String current) {
        String floor = FLOOR.get(key);
        if (floor == null) return null;
        List<String> order = ORDER.get(key);
        if (order == null) return floor;
        int currentIndex = order.indexOf(current);
        int floorIndex = order.indexOf(floor);
        if (currentIndex < 0 || floorIndex < 0) return floor;
        return order.get(Math.min(currentIndex, floorIndex));
    }

    private static OptimizationPlan copyShell(OptimizationPlan plan) {
        OptimizationPlan out = new OptimizationPlan();
        if (plan == null) return out;
        for (OptimizationPlan.Conflict conflict : plan.conflicts()) out.addConflict(conflict);
        for (String skipped : plan.skipped()) out.addSkipped(skipped);
        for (String note : plan.notes()) out.addNote(note);
        out.setRuleCounts(plan.enabledRules(), plan.matchedRules());
        return out;
    }

    /** 供日志/UI 用的摘要。 */
    public static String describe(OptimizationPlan plan) {
        List<String> parts = new ArrayList<>();
        for (String note : plan.notes()) if (note.startsWith("degraded ")) parts.add(note);
        return OptimizationPlan.join(parts);
    }
}
