package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 规则匹配器：只做决策，不写任何东西。 */
public final class RuleMatcher {

    public OptimizationPlan resolve(DeviceFingerprint fingerprint, Map<String, String> extraFacts,
                                    RuleSet ruleSet, OverrideStore overrides, Confidence available) {
        Map<String, String> facts = new LinkedHashMap<>(fingerprint.facts());
        if (extraFacts != null) facts.putAll(extraFacts);

        List<Rule> matched = new ArrayList<>();
        OptimizationPlan plan = new OptimizationPlan();
        int enabledRules = 0;
        // 互斥组只有一个赢家：rules 已按 priority 降序，先到先得。
        // 否则梯队规则会同时命中（SM8 的设备往往也满足 ram>=7000），
        // 同一 key 出现两个不同的 BOX64_OVERRIDE 值是 ConflictDetector 不覆盖的盲区。
        Map<String, Rule> groupWinners = new LinkedHashMap<>();

        for (Rule rule : ruleSet.rules()) {
            if (!rule.enabled()) continue;
            enabledRules++;
            if (!available.satisfies(rule.confidenceRequired())) {
                plan.addSkipped(rule.id() + ": confidence " + available + " < required " + rule.confidenceRequired());
                continue;
            }
            Condition.Match match = rule.condition().test(facts);
            if (match == Condition.Match.FALSE) continue;
            if (match == Condition.Match.UNKNOWN) {
                plan.addSkipped(rule.id() + ": condition UNKNOWN (missing or unparsable field)");
                continue;
            }
            String group = rule.exclusiveGroup();
            if (!group.isEmpty()) {
                Rule winner = groupWinners.get(group);
                if (winner != null) {
                    plan.addSkipped(rule.id() + ": exclusive_group " + group + " already taken by " + winner.id());
                    continue;
                }
                groupWinners.put(group, rule);
            }
            matched.add(rule);
        }
        plan.setRuleCounts(enabledRules, matched.size());

        // 完全相同的动作（同 kind/同 key/同 value）只保留一次，其余记为归并说明，
        // 避免多条规则各 append 一遍同一个值把日志和 diff 撑乱。
        Map<String, String> addedBy = new LinkedHashMap<>();
        for (Rule rule : matched) {
            for (Action action : rule.actions()) {
                if (action.kind() == Action.Kind.BLOCK) continue;
                if (overrides != null && overrides.isLocked(action.key())) {
                    plan.addSkipped(rule.id() + ": key locked by user: " + action.key());
                    continue;
                }
                String signature = action.kind() + "|" + action.key() + "|" + action.value();
                String previous = addedBy.get(signature);
                if (previous != null) {
                    plan.addNote("merged duplicate " + action + " from " + rule.id() + " into " + previous);
                    continue;
                }
                addedBy.put(signature, rule.id());
                plan.addAction(action);
            }
        }

        List<OptimizationPlan.Conflict> conflicts = ConflictDetector.detect(matched);
        for (OptimizationPlan.Conflict conflict : conflicts) {
            plan.addConflict(conflict);
            if (conflict.reason().startsWith("exclusive_group")) continue;
            plan.removeKey(conflict.key());
        }
        return plan;
    }

    public OptimizationPlan resolve(DeviceFingerprint fingerprint, RuleSet ruleSet, OverrideStore overrides) {
        Confidence available = fingerprint.isComplete() ? Confidence.HIGH : Confidence.LOW;
        return resolve(fingerprint, null, ruleSet, overrides, available);
    }
}
