package com.winlator.deviceprofile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一次启动的持久化状态。落到 run_state 文件里，用于判断"上次是不是闪退"。
 *
 * 只有两个终态：RUNNING（启动时写入，进程还活着）和 EXITED（正常退出时写入）。
 * 下次启动读到 RUNNING，说明上个进程没走到退出路径，判为闪退。
 *
 * promptedFor 记录"哪一次启动的闪退已经弹过窗"，防止同一个崩溃标记反复弹窗；
 * 它只用于去重，不参与任何参数决策。
 */
public final class RunState {
    public static final String STATE_RUNNING = "RUNNING";
    public static final String STATE_EXITED = "EXITED";

    private final String scope;
    private final String state;
    private final int launchId;
    private final int crashStreak;
    private final int promptedFor;
    private final long startedAtMillis;
    private final String rulesetVersion;
    private final String planHash;

    public RunState(String scope, String state, int launchId, int crashStreak, int promptedFor,
                    long startedAtMillis, String rulesetVersion, String planHash) {
        this.scope = scope == null ? "" : scope;
        this.state = STATE_RUNNING.equals(state) ? STATE_RUNNING : STATE_EXITED;
        this.launchId = Math.max(0, launchId);
        this.crashStreak = Math.max(0, crashStreak);
        this.promptedFor = Math.max(0, promptedFor);
        this.startedAtMillis = startedAtMillis;
        this.rulesetVersion = rulesetVersion == null ? "" : rulesetVersion;
        this.planHash = planHash == null ? "" : planHash;
    }

    public static RunState running(String scope, int launchId, int crashStreak, int promptedFor,
                                   long now, String rulesetVersion, String planHash) {
        return new RunState(scope, STATE_RUNNING, launchId, crashStreak, promptedFor, now, rulesetVersion, planHash);
    }

    public String scope() { return scope; }
    public String state() { return state; }
    public int launchId() { return launchId; }
    public int crashStreak() { return crashStreak; }
    /** 已经弹过窗的那次启动编号；0 表示还没弹过。 */
    public int promptedFor() { return promptedFor; }
    public long startedAtMillis() { return startedAtMillis; }
    public String rulesetVersion() { return rulesetVersion; }
    public String planHash() { return planHash; }
    public boolean isRunning() { return STATE_RUNNING.equals(state); }

    /** 上次启动的闪退还没有告知过用户。 */
    public boolean hasUnpromptedCrash() {
        return isRunning() && launchId > promptedFor;
    }

    /** 行式 key=value，不引 JSON 解析器；值里不允许换行。 */
    public String serialize() {
        StringBuilder sb = new StringBuilder();
        sb.append("version=2\n");
        append(sb, "scope", scope);
        append(sb, "state", state);
        append(sb, "launchId", String.valueOf(launchId));
        append(sb, "crashStreak", String.valueOf(crashStreak));
        append(sb, "promptedFor", String.valueOf(promptedFor));
        append(sb, "startedAt", String.valueOf(startedAtMillis));
        append(sb, "rulesetVersion", rulesetVersion);
        append(sb, "planHash", planHash);
        return sb.toString();
    }

    /** 任何字段缺失都按默认值读，绝不抛异常；整体损坏由调用方判为"无状态"。 */
    public static RunState parse(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            values.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        String state = values.get("state");
        if (!STATE_RUNNING.equals(state) && !STATE_EXITED.equals(state)) return null;
        return new RunState(
            values.get("scope"),
            state,
            parseInt(values.get("launchId"), 0),
            parseInt(values.get("crashStreak"), 0),
            parseInt(values.get("promptedFor"), 0),
            parseLong(values.get("startedAt"), 0L),
            values.get("rulesetVersion"),
            values.get("planHash"));
    }

    private static void append(StringBuilder sb, String key, String value) {
        sb.append(key).append('=').append(sanitize(value)).append('\n');
    }

    private static String sanitize(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ');
    }

    private static int parseInt(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value.trim());
        }
        catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLong(String value, long fallback) {
        try {
            return value == null ? fallback : Long.parseLong(value.trim());
        }
        catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public String toString() {
        return "RunState[" + scope + " " + state + " launch=" + launchId + " streak=" + crashStreak + "]";
    }
}
