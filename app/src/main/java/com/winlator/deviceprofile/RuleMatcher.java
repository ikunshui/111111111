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
