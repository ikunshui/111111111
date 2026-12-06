package com.winlator.deviceprofile;

import java.io.IOException;

/**
 * 闪退熔断的唯一决策点。纯逻辑：只读写 RunState，不碰 env、不碰容器。
 *
 * 状态机：beginRun 写 RUNNING → endRun 写 EXITED。
 * 下次 beginRun 读到的若是 RUNNING，说明上个进程没走到 endRun，判为闪退并升一档。
 *
 * 连续闪退 2 次到顶（MAX_LEVEL），第 3 次仍崩则标 hopeless，
 * 由 UI 去提示"配置无药可救"——本类只给结论，不弹窗。
 */
public final class LaunchGuard {
    public static final int MAX_LEVEL = 2;
    public static final int HOPELESS_STREAK = 3;

    /** 一次启动的判定结果。 */
    public static final class Diagnosis {
        public final String scope;
        public final boolean crashed;
        public final int level;
        public final int streak;
        public final boolean hopeless;
        public final RunState previous;

        Diagnosis(String scope, boolean crashed, int level, int streak, boolean hopeless, RunState previous) {
            this.scope = scope == null ? "" : scope;
            this.crashed = crashed;
            this.level = level;
            this.streak = streak;
            this.hopeless = hopeless;
            this.previous = previous;
        }

        /** 是否需要弹窗告知用户：只要判定为闪退就要提示，hopeless 时文案不同。 */
        public boolean shouldPrompt() {
            return crashed;
        }

        public static Diagnosis none(String scope) {
            return new Diagnosis(scope, false, 0, 0, false, null);
        }

        public String describe() {
            if (!crashed) return "no crash detected for " + scope;
            return "crash detected for " + scope + " streak=" + streak + " level=" + level
                + (hopeless ? " hopeless=true" : "");
        }
    }

    private final RunStateStore store;

    public LaunchGuard(RunStateStore store) {
        if (store == null) throw new IllegalArgumentException("store is required");
        this.store = store;
    }

    public RunStateStore store() {
        return store;
    }

    /** 只看不写：给 UI 预览用，不产生任何副作用。 */
    public Diagnosis inspect(String scope) {
        RunState previous = store.read(scope);
        if (previous == null || !previous.isRunning()) return Diagnosis.none(scope);
        return crashed(scope, previous);
    }

    /**
     * 启动前调用：读上次状态 → 判定 → 写 RUNNING（launchId+1）并落盘。
     * 写盘失败不阻断启动，但会退化成"这次记不到状态"，日志里必须留痕。
     */
    public Diagnosis beginRun(String scope, long nowMillis, String rulesetVersion, String planHash) {
        RunState previous = store.read(scope);
        Diagnosis diagnosis = previous != null && previous.isRunning()
            ? crashed(scope, previous)
            : Diagnosis.none(scope);

        int launchId = (previous == null ? 0 : previous.launchId()) + 1;
        RunState next = RunState.running(scope, launchId, diagnosis.streak, diagnosis.level,
            nowMillis, rulesetVersion, planHash);
        try {
            store.write(next);
        }
        catch (IOException e) {
            DeviceProfileFileLogger.error("run_state: cannot persist RUNNING for " + scope + ", crash detection disabled this launch", e);
        }
        if (diagnosis.crashed) DeviceProfileFileLogger.warn("run_state: " + diagnosis.describe());
        return diagnosis;
    }

    /** 正常退出：写 EXITED 并把连击清零，下次启动不再误判。 */
    public void endRun(String scope, long nowMillis, String rulesetVersion) {
        RunState previous = store.read(scope);
        if (previous == null) return;
        RunState exited = new RunState(scope, RunState.STATE_EXITED, previous.launchId(), 0, 0,
            nowMillis, rulesetVersion, previous.planHash());
        try {
            store.write(exited);
            DeviceProfileFileLogger.info("run_state: EXITED " + scope + " launch=" + exited.launchId());
        }
        catch (IOException e) {
            DeviceProfileFileLogger.error("run_state: cannot persist EXITED for " + scope, e);
        }
    }

    /** 连击数 → 降级档位。0 次不降级，1 次一档，≥2 次到顶。 */
    public static int levelFor(int crashStreak) {
        if (crashStreak <= 0) return 0;
        if (crashStreak == 1) return 1;
        return MAX_LEVEL;
    }

    private static Diagnosis crashed(String scope, RunState previous) {
        int streak = previous.crashStreak() + 1;
        return new Diagnosis(scope, true, levelFor(streak), streak, streak >= HOPELESS_STREAK, previous);
    }
}
