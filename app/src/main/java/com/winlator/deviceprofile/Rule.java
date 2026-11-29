package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.List;

/** 一条声明式规则。字段与 assets/deviceprofile/rules.json 一一对应。 */
public final class Rule {
    private final String id;
    private final int priority;
    private final boolean enabled;
    private final Confidence confidenceRequired;
    private final String source;
    private final String reason;
    private final Condition condition;
    private final List<Action> actions;
    private final List<String> conflictsWith;
    private final String exclusiveGroup;

    public Rule(String id, int priority, boolean enabled, Confidence confidenceRequired,
                String source, String reason, Condition condition, List<Action> actions,
                List<String> conflictsWith, String exclusiveGroup) {
        this.id = id == null ? "" : id;
        this.priority = priority;
        this.enabled = enabled;
        this.confidenceRequired = confidenceRequired;
        this.source = source == null ? "" : source;
        this.reason = reason == null ? "" : reason;
        this.condition = condition;
        this.actions = actions == null ? Collections.<Action>emptyList() : actions;
        this.conflictsWith = conflictsWith == null ? Collections.<String>emptyList() : conflictsWith;
        this.exclusiveGroup = exclusiveGroup == null ? "" : exclusiveGroup;
    }

    public String id() { return id; }
    public int priority() { return priority; }
    public boolean enabled() { return enabled; }
    public Confidence confidenceRequired() { return confidenceRequired; }
    public String source() { return source; }
    public String reason() { return reason; }
    public Condition condition() { return condition; }
    public List<Action> actions() { return actions; }
    public List<String> conflictsWith() { return conflictsWith; }
    public String exclusiveGroup() { return exclusiveGroup; }
}
