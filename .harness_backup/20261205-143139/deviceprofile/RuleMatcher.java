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

        for (Rule rule : ruleSet.rules()) {
            if (!rule.enabled()) continue;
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

        for (Rule rule : matched) {
            for (Action action : rule.actions()) {
                if (action.kind() == Action.Kind.BLOCK) continue;
                if (overrides != null && overrides.isLocked(action.key())) {
                    plan.addSkipped(rule.id() + ": key locked by user: " + action.key());
                    continue;
                }
                plan.addAction(rule.id(), action);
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
