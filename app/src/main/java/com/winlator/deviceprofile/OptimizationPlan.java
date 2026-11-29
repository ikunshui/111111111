package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 规则匹配的产物：待执行动作 + 冲突 + 被跳过的规则。本身零副作用。 */
public final class OptimizationPlan {
    public static final class Conflict {
        private final String key;
        private final List<String> ruleIds;
        private final String reason;

        public Conflict(String key, List<String> ruleIds, String reason) {
            this.key = key;
            this.ruleIds = Collections.unmodifiableList(new ArrayList<>(ruleIds));
            this.reason = reason == null ? "" : reason;
        }

        public String key() { return key; }
        public List<String> ruleIds() { return ruleIds; }
        public String reason() { return reason; }

        @Override
        public String toString() {
            return "conflict[" + key + "] " + ruleIds + " " + reason;
        }
    }

    private final List<Action> actions = new ArrayList<>();
    private final List<Conflict> conflicts = new ArrayList<>();
    private final List<String> skipped = new ArrayList<>();
    private final Map<String, String> actionRule = new LinkedHashMap<>();

    public void addAction(String ruleId, Action action) {
        actions.add(action);
        actionRule.put(action.key() + "#" + action.kind() + "#" + actions.size(), ruleId);
    }

    public void addConflict(Conflict conflict) { conflicts.add(conflict); }
    public void addSkipped(String reason) { skipped.add(reason); }

    public List<Action> actions() { return Collections.unmodifiableList(actions); }
    public List<Conflict> conflicts() { return Collections.unmodifiableList(conflicts); }
    public List<String> skipped() { return Collections.unmodifiableList(skipped); }
    public boolean isEmpty() { return actions.isEmpty(); }
    public boolean hasConflicts() { return !conflicts.isEmpty(); }

    public void removeKey(String key) {
        for (int i = actions.size() - 1; i >= 0; i--) {
            if (actions.get(i).key().equals(key)) actions.remove(i);
        }
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder("{\"actions\":[");
        for (int i = 0; i < actions.size(); i++) {
            if (i > 0) sb.append(',');
            Action a = actions.get(i);
            sb.append("{\"kind\":\"").append(a.kind()).append("\",\"key\":\"").append(escape(a.key()))
              .append("\",\"value\":\"").append(escape(a.value())).append("\"}");
        }
        sb.append("],\"conflicts\":[");
        for (int i = 0; i < conflicts.size(); i++) {
            if (i > 0) sb.append(',');
            Conflict c = conflicts.get(i);
            sb.append("{\"key\":\"").append(escape(c.key())).append("\",\"rules\":[");
            for (int j = 0; j < c.ruleIds().size(); j++) {
                if (j > 0) sb.append(',');
                sb.append('"').append(escape(c.ruleIds().get(j))).append('"');
            }
            sb.append("]}");
        }
        sb.append("],\"skipped\":[");
        for (int i = 0; i < skipped.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(escape(skipped.get(i))).append('"');
        }
        return sb.append("]}").toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @Override
    public String toString() { return toJson(); }
}
