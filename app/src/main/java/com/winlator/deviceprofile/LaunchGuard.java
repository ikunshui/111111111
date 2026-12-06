package com.winlator.deviceprofile;

import java.io.IOException;

/**
 * 闪退检测的唯一决策点。纯逻辑：只读写 RunState，不碰 env、不碰容器、不改任何参数。
 *
 * 状态机：beginRun 写 RUNNING → endRun 写 EXITED。
 * 下次 beginRun 读到的若是 RUNNING，说明上个进程没走到 endRun，判为"疑似闪退"，
 * 由 UI 弹窗提示用户自己去设备适配页调整——本类不做任何自动降级。
 *
 * 弹过一次就不再重复：新的 RUNNING 会记住 promptedFor = 上次的 launchId，
 * 等于立刻清掉了那个旧的 RUNNING 标记，避免同一个崩溃反复弹窗。
 */
public final class LaunchGuard {

    /** 一次启动的判定结果。只描述事实，不带任何"该降几档"的意见。 */
    public static final class Diagnosis {
        public final String scope;
        public final boolean crashed;
        public final int streak;
        public final RunState previous;

        Diagnosis(String scope, boolean crashed, int streak, RunState previous) {
            this.scope = scope == null ? "" : scope;
            this.crashed = crashed;
            this.streak = Math.max(0, streak);
            this.previous = previous;
        }

        /** 判定为闪退就要告知用户；不涉及任何参数修改。 */
        public boolean shouldPrompt() {
            return crashed;
        }

        public static Diagnosis none(String scope) {
            return new Diagnosis(scope, false, 0, null);
        }

        public String describe() {
            if (!crashed) return "no crash detected for " + scope;
            return "crash detected for " + scope + " streak=" + streak
                + " (prompt only, plan untouched)";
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
        if (previous == null || !previous.hasUnpromptedCrash()) return Diagnosis.none(scope);
        return crashed(scope, previous);
    }

    /**
     * 启动前调用：读上次状态 → 判定 → 写新的 RUNNING（launchId+1）并落盘。
     *
     * 判定为闪退时，写下的仍是 RUNNING（这次启动要能继续被检测），但 crashStreak 归零、
     * promptedFor 记住已告知过的 launchId —— 旧的崩溃标记就此清除，不会反复弹窗。
     * 写盘失败不阻断启动，但会退化成"这次记不到状态"，日志里必须留痕。
     */
    public Diagnosis beginRun(String scope, long nowMillis, String rulesetVersion, String planHash) {
        RunState previous = store.read(scope);
        Diagnosis diagnosis = previous != null && previous.hasUnpromptedCrash()
            ? crashed(scope, previous)
            : Diagnosis.none(scope);

        int launchId = (previous == null ? 0 : previous.launchId()) + 1;
        int promptedFor = diagnosis.crashed
            ? previous.launchId()
            : (previous == null ? 0 : previous.promptedFor());
        // crashStreak 只做统计与日志，不参与任何参数决策。
        int streak = diagnosis.crashed ? diagnosis.streak : 0;

        RunState next = RunState.running(scope, launchId, streak, promptedFor,
            nowMillis, rulesetVersion, planHash);
        try {
            store.write(next);
        }
        catch (IOException e) {
            DeviceProfileFileLogger.error(DeviceProfileFileLogger.STATE,
                "cannot persist RUNNING for " + scope + ", crash detection disabled this launch", e);
        }
        if (diagnosis.crashed) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.STATE,
                diagnosis.describe() + " | stale RUNNING cleared (launch=" + launchId
                    + " promptedFor=" + promptedFor + ")");
        }
        return diagnosis;
    }

    /** 正常退出：写 EXITED 并把连击清零，下次启动不再误判。 */
    public void endRun(String scope, long nowMillis, String rulesetVersion) {
        RunState previous = store.read(scope);
        if (previous == null) return;
        // 干净退出后没有任何待告知的崩溃，promptedFor 直接对齐本次 launchId。
        RunState exited = new RunState(scope, RunState.STATE_EXITED, previous.launchId(), 0,
            previous.launchId(), nowMillis, rulesetVersion, previous.planHash());
        try {
            store.write(exited);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.STATE,
                "EXITED " + scope + " launch=" + exited.launchId());
        }
        catch (IOException e) {
            DeviceProfileFileLogger.error(DeviceProfileFileLogger.STATE,
                "cannot persist EXITED for " + scope, e);
        }
    }

    private static Diagnosis crashed(String scope, RunState previous) {
        return new Diagnosis(scope, true, previous.crashStreak() + 1, previous);
    }
}
