package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 冲突检测：同键不同终值、SET 与 APPEND 混用、互斥组同时命中。
 * 检出冲突的键由 RuleMatcher 整体剔除，不做"后写覆盖"。
 */
public abstract class ConflictDetector {

    public static List<OptimizationPlan.Conflict> detect(List<Rule> matched) {
        List<OptimizationPlan.Conflict> conflicts = new ArrayList<>();
        Map<String, List<Action>> byKey = new LinkedHashMap<>();
        Map<String, Set<String>> rulesByKey = new LinkedHashMap<>();

        for (Rule rule : matched) {
            for (Action action : rule.actions()) {
                if (action.kind() == Action.Kind.BLOCK) continue;
                String key = action.key();
                if (key.isEmpty()) continue;
                byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(action);
                rulesByKey.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(rule.id());
            }
        }

        for (Map.Entry<String, List<Action>> entry : byKey.entrySet()) {
            String key = entry.getKey();
            List<Action> actions = entry.getValue();
            if (actions.size() < 2) continue;

            String setValue = null;
            boolean hasSet = false;
            boolean hasAppend = false;
            boolean hasUnset = false;

            for (Action action : actions) {
                switch (action.kind()) {
                    case ENV_SET:
                        if (hasSet && !action.value().equals(setValue)) {
                            conflicts.add(new OptimizationPlan.Conflict(key,
                                new ArrayList<>(rulesByKey.get(key)),
                                "two ENV_SET with different values (" + setValue + " vs " + action.value() + ")"));
                        }
                        hasSet = true;
                        setValue = action.value();
                        break;
                    case ENV_APPEND:
                        hasAppend = true;
                        break;
                    case ENV_UNSET:
                        hasUnset = true;
                        break;
                    default:
                        break;
                }
            }

            if (hasSet && hasAppend) {
                conflicts.add(new OptimizationPlan.Conflict(key, new ArrayList<>(rulesByKey.get(key)),
                    "ENV_SET mixed with ENV_APPEND is ambiguous"));
            }
            if (hasUnset && (hasSet || hasAppend)) {
                conflicts.add(new OptimizationPlan.Conflict(key, new ArrayList<>(rulesByKey.get(key)),
                    "ENV_UNSET mixed with write actions"));
            }

            // BOX64_OVERRIDE / CONTAINER_DEFAULT 是单值枚举，同键不同值不可能"合并"，
            // 必须按冲突处理（整键剔除），否则 box64 读到哪个值取决于写入顺序。
            String singleValue = null;
            boolean singleKind = false;
            for (Action action : actions) {
                boolean isSingle = action.kind() == Action.Kind.BOX64_OVERRIDE
                    || action.kind() == Action.Kind.CONTAINER_DEFAULT;
                if (!isSingle) continue;
                if (!singleKind) {
                    singleKind = true;
                    singleValue = action.value();
                }
                else if (!action.value().equals(singleValue)) {
                    conflicts.add(new OptimizationPlan.Conflict(key, new ArrayList<>(rulesByKey.get(key)),
                        "two single-value actions with different values (" + singleValue + " vs " + action.value() + ")"));
                    break;
                }
            }
        }

        Map<String, List<String>> byGroup = new LinkedHashMap<>();
        for (Rule rule : matched) {
            if (rule.exclusiveGroup().isEmpty()) continue;
            byGroup.computeIfAbsent(rule.exclusiveGroup(), k -> new ArrayList<>()).add(rule.id());
        }
        for (Map.Entry<String, List<String>> entry : byGroup.entrySet()) {
            if (entry.getValue().size() > 1) {
                conflicts.add(new OptimizationPlan.Conflict(entry.getKey(), entry.getValue(),
                    "exclusive_group matched by multiple rules"));
            }
        }

        for (Rule rule : matched) {
            for (String other : rule.conflictsWith()) {
                for (Rule candidate : matched) {
                    if (candidate.id().equals(other)) {
                        List<String> ids = new ArrayList<>();
                        ids.add(rule.id());
                        ids.add(candidate.id());
                        conflicts.add(new OptimizationPlan.Conflict(rule.id(), ids,
                            "declared conflicts_with"));
                    }
                }
            }
        }
        return conflicts;
    }
}
