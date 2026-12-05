package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 规则匹配的产物：待执行动作 + 冲突 + 被跳过的规则 + 归并说明。本身零副作用。 */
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
    private final List<String> notes = new ArrayList<>();
    private int enabledRules;
    private int matchedRules;

    public void addAction(Action action) { actions.add(action); }
    public void addConflict(Conflict conflict) { conflicts.add(conflict); }
    public void addSkipped(String reason) { skipped.add(reason); }

    /** 不阻断应用的说明：重复动作被归并、互斥组字段重叠等。 */
    public void addNote(String note) { notes.add(note); }

    /** 命中覆盖率：便于日志里一眼看出"有多少规则因字段缺失没参与"。 */
    public void setRuleCounts(int enabledRules, int matchedRules) {
        this.enabledRules = enabledRules;
        this.matchedRules = matchedRules;
    }

    public List<Action> actions() { return Collections.unmodifiableList(actions); }
    public List<Conflict> conflicts() { return Collections.unmodifiableList(conflicts); }
    public List<String> skipped() { return Collections.unmodifiableList(skipped); }
    public List<String> notes() { return Collections.unmodifiableList(notes); }
    public int enabledRules() { return enabledRules; }
    public int matchedRules() { return matchedRules; }
    public String coverage() { return matchedRules + "/" + enabledRules; }
    public boolean isEmpty() { return actions.isEmpty(); }
    public boolean hasConflicts() { return !conflicts.isEmpty(); }

    /** 是否有动作走的是 env 之外的通路（rc / 组件 / 容器默认值），此时 env 回读校验不覆盖它们。 */
    public boolean hasNonEnvActions() {
        for (Action action : actions) if (!action.isEnv()) return true;
        return false;
    }

    public void removeKey(String key) {
        for (int i = actions.size() - 1; i >= 0; i--) {
            if (actions.get(i).key().equals(key)) actions.remove(i);
        }
    }

    /** "A | B | C" 形式的动作串，日志与预览共用，避免各处重复实现。 */
    public String actionsJoined() {
        StringBuilder sb = new StringBuilder();
        for (Action action : actions) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(action);
        }
        return sb.toString();
    }

    public static String join(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String value : values) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(value);
        }
        return sb.toString();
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
        sb.append("],\"notes\":[");
        for (int i = 0; i < notes.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(escape(notes.get(i))).append('"');
        }
        sb.append("],\"coverage\":\"").append(coverage()).append("\"}");
        return sb.toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @Override
    public String toString() { return toJson(); }
}
