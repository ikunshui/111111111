package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** dry-run 结果：只描述"如果应用会怎样"，不产生任何副作用。 */
public final class Preview {
    public static final class DiffLine {
        public final String kind;   // env / blocked / note
        public final String key;
        public final String before;
        public final String after;
        public final String ruleId;

        DiffLine(String kind, String key, String before, String after, String ruleId) {
            this.kind = kind;
            this.key = key == null ? "" : key;
            this.before = before == null ? "" : before;
            this.after = after == null ? "" : after;
            this.ruleId = ruleId == null ? "" : ruleId;
        }

        @Override
        public String toString() {
            String beforeText = before.isEmpty() ? "<unset>" : "\"" + before + "\"";
            String afterText = after.isEmpty() ? "<unset>" : "\"" + after + "\"";
            return "[" + kind + "] " + key + ": " + beforeText + " -> " + afterText
                + (ruleId.isEmpty() ? "" : "   (rule " + ruleId + ")");
        }
    }

    private final List<DiffLine> lines = new ArrayList<>();
    private final List<String> blocked = new ArrayList<>();

    public void add(DiffLine line) { lines.add(line); }
    public void block(String reason) { blocked.add(reason); }
    public List<DiffLine> lines() { return Collections.unmodifiableList(lines); }
    public List<String> blocked() { return Collections.unmodifiableList(blocked); }
    public boolean hasChanges() { return !lines.isEmpty(); }

    public Preview mergedWith(Preview other) {
        Preview result = new Preview();
        result.lines.addAll(this.lines);
        result.lines.addAll(other.lines);
        result.blocked.addAll(this.blocked);
        result.blocked.addAll(other.blocked);
        return result;
    }

    public String toPrintable() {
        StringBuilder sb = new StringBuilder();
        for (DiffLine line : lines) sb.append(line).append('\n');
        for (String reason : blocked) sb.append("[block] ").append(reason).append('\n');
        if (sb.length() == 0) sb.append("(no changes)\n");
        return sb.toString();
    }
}
