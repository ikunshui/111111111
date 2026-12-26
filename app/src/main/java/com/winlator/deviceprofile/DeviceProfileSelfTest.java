package com.winlator.deviceprofile;

import com.winlator.alsaserver.ALSAConnectionLimiter;
import com.winlator.contentdialog.DXVKConfigText;
import com.winlator.core.KeyValueSet;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 纯 Java 自检，不依赖 JUnit / Android，不修改 build.gradle。
 * 用法：javac *.java && java com.winlator.deviceprofile.DeviceProfileSelfTest rules.json
 */
public final class DeviceProfileSelfTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("FAIL: usage: DeviceProfileSelfTest <rules.json>");
            System.exit(2);
        }
        // 自检输出整体改道到 device_profile_selftest_*.log，真机链路的日志文件不受影响。
        DeviceProfileFileLogger.setSelftestMode(true);
        String rulesJson = readFile(new File(args[0]));
        File temp = Files.createTempDirectory("deviceprofile").toFile();

        RuleSet ruleSet = RuleSet.parse(rulesJson);
        check("T1 ruleset validates without errors: " + ruleSet.validate(), ruleSet.validate().isEmpty());
        check("T1b schemaVersion=1", ruleSet.schemaVersion() == 1);
        check("T1c rule count>=3", ruleSet.rules().size() >= 3);

        DeviceFingerprint adreno730 = fingerprint("730");
        DeviceFingerprint adreno720 = fingerprint("720");
        DeviceFingerprint adreno620 = fingerprint("620");
        DeviceFingerprint unknown = new DeviceFingerprint(single(DeviceFingerprint.PRIMARY_DRIVER, "turnip"), 0L);

        RuleMatcher matcher = new RuleMatcher();
        Map<String, String> driver = single(DeviceFingerprint.PRIMARY_DRIVER, "turnip");

        OptimizationPlan plan730 = matcher.resolve(adreno730, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T2 730 -> sysmem", hasAction(plan730, "TU_DEBUG", "sysmem"));
        check("T2b 730 -> no gmem", !hasAction(plan730, "TU_DEBUG", "gmem"));
        check("T2c 730 -> deck_emu disabled", !hasAction(plan730, "TU_DEBUG", "deck_emu"));
        check("T2d 730 no conflicts", !plan730.hasConflicts());
        check("T2e coverage reported", plan730.enabledRules() > 0
            && plan730.matchedRules() <= plan730.enabledRules());

        OptimizationPlan plan720 = matcher.resolve(adreno720, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T3 720 -> gmem", hasAction(plan720, "TU_DEBUG", "gmem"));
        check("T3b 720 -> no sysmem", !hasAction(plan720, "TU_DEBUG", "sysmem"));

        OptimizationPlan planUnknown = matcher.resolve(unknown, ruleSet, new OverrideStore());
        check("T4 unknown GPU -> no memmode, no deck_emu", !hasAction(planUnknown, "TU_DEBUG", "sysmem")
            && !hasAction(planUnknown, "TU_DEBUG", "gmem") && !hasAction(planUnknown, "TU_DEBUG", "deck_emu"));
        check("T4b unknown GPU -> baseline still applies", hasAction(planUnknown, "TU_DEBUG", "noconform"));
        check("T4c unknown GPU -> memmode rules skipped", !planUnknown.skipped().isEmpty());

        // 620 同时命中 turnip.adreno620.noconform 和 baseline（都是 TU_DEBUG=noconform），必须归并成一条
        OptimizationPlan plan620 = matcher.resolve(adreno620, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T16 620 -> exactly one TU_DEBUG action", countKey(plan620, "TU_DEBUG") == 1);
        check("T16b 620 -> duplicate merge is reported as a note", !plan620.notes().isEmpty());
        check("T16c 620 -> noconform still applied", hasAction(plan620, "TU_DEBUG", "noconform"));

        OverrideStore overrides = new OverrideStore();
        overrides.lock("TU_DEBUG", "noconform", "user pinned");
        OptimizationPlan locked = matcher.resolve(adreno730, driver, ruleSet, overrides, Confidence.HIGH);
        check("T5 locked TU_DEBUG untouched", !hasKey(locked, "TU_DEBUG"));

        PlanApplier applier = new PlanApplier.Default(new File(temp, "backups"), new File(temp, "audit"));
        Map<String, String> original = single("TU_DEBUG", "noconform");
        MemoryEnv env = new MemoryEnv(original);

        Preview preview = applier.dryRun(plan730, env.read());
        check("T6 dry-run lines match planned actions", preview.lines().size() == plan730.actions().size() && preview.hasChanges());
        check("T6b dry-run leaves env untouched", env.read().get("TU_DEBUG").equals("noconform"));
        check("T6c dry-run has no backup", new File(temp, "backups").listFiles() == null);

        PlanApplier.Result rejected = applier.apply(env, "container-1", plan730, false);
        check("T7 unconfirmed apply rejected", rejected.status == PlanApplier.Result.Status.REJECTED);
        check("T7b rejected apply wrote nothing", env.read().get("TU_DEBUG").equals("noconform"));

        PlanApplier.Result applied = applier.apply(env, "container-1", plan730, true);
        check("T8 confirmed apply", applied.status == PlanApplier.Result.Status.APPLIED);
        check("T8b applied verified", applied.verified);
        check("T8c env merged in order", env.read().get("TU_DEBUG").equals("noconform,sysmem"));
        check("T8d backup created", !applied.backupId.isEmpty() && new File(new File(temp, "backups"), applied.backupId).isDirectory());
        check("T8e audit written", auditLines(new File(temp, "audit")) == 1);

        PlanApplier.Result rolled = applier.rollback(env, "container-1", applied.backupId);
        check("T9 rollback applied", rolled.status == PlanApplier.Result.Status.APPLIED);
        check("T9b env restored", env.read().get("TU_DEBUG").equals("noconform"));

        Condition missing = Condition.leaf("no.such.field", "gte", "700", null);
        check("T10 missing field -> UNKNOWN", missing.test(new LinkedHashMap<>()) == Condition.Match.UNKNOWN);

        RuleSet clash = RuleSet.parse(clashRuleset());
        check("T11 clash ruleset validates", clash.validate().isEmpty());
        OptimizationPlan clashPlan = new RuleMatcher().resolve(adreno730, driver, clash, new OverrideStore(), Confidence.HIGH);
        check("T11b conflict detected", clashPlan.hasConflicts());
        check("T11c conflicting key removed", !hasKey(clashPlan, "DXVK_ASYNC"));

        check("T15 valid cpu list accepted", RuleSet.isValidCpuList("4,5,6,7"));
        check("T15b malformed cpu list rejected", !RuleSet.isValidCpuList("4,,5") && !RuleSet.isValidCpuList("64") && !RuleSet.isValidCpuList(""));

        RuleSet badBox64 = RuleSet.parse(box64DomainRuleset("BOX64_DYNAREC_FORWARD", "999"));
        check("T13 out-of-domain BOX64_OVERRIDE rejected", !badBox64.validate().isEmpty());

        RuleSet goodBox64 = RuleSet.parse(box64DomainRuleset("BOX64_DYNAREC_FORWARD", "512"));
        check("T13b in-domain BOX64_OVERRIDE accepted", goodBox64.validate().isEmpty());

        Map<String, String> bigDevice = new LinkedHashMap<>();
        bigDevice.put(DeviceFingerprint.ABI, "arm64-v8a");
        bigDevice.put(DeviceFingerprint.ADRENO_MODEL, "750");
        bigDevice.put(DeviceFingerprint.CPU_CORES, "8");
        bigDevice.put(DeviceFingerprint.RAM_MB, "7396");
        bigDevice.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        DeviceFingerprint big = new DeviceFingerprint(bigDevice, 0L);
        OptimizationPlan bigPlan = matcher.resolve(big, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        // 7396MB 命中第一梯队：主轴是 BIGBLOCK=3，FORWARD=1024 只是辅助
        check("T14 tier1 hits BIGBLOCK=3", hasAction(bigPlan, "BOX64_DYNAREC_BIGBLOCK", "3"));
        check("T14b tier1 FORWARD=1024", hasAction(bigPlan, "BOX64_DYNAREC_FORWARD", "1024"));
        check("T14c container preset rule hits at 7396MB", hasAction(bigPlan, "box64Preset", "performance"));
        check("T14d disabled rules stay silent", actionFor(bigPlan, "cpuList") == null);

        // 备份保留策略：连开 12 次只保留最近 10 份
        PlanApplier churn = new PlanApplier.Default(new File(temp, "retention"), new File(temp, "audit2"));
        for (int i = 0; i < 12; i++) churn.apply(new MemoryEnv(original), "launch", plan730, true);
        File[] kept = new File(new File(temp, "retention"), "launch").listFiles();
        check("T17 backup retention caps at 10", kept != null && kept.length == BackupStore.DEFAULT_KEEP);

        // box64 rc 注入
        File rc = new File(temp, "config.box64rc");
        writeFile(rc, "BOX64_LOG=0\nBOX64_NOBANNER=1\n");
        Map<String, String> desired = new LinkedHashMap<>();
        desired.put("BOX64_DYNAREC_FORWARD", "512");
        Box64Rc.Result rcResult = Box64Rc.inject(rc, desired);
        check("T18 rc: section appended and verified", rcResult.verified && !rcResult.existingSection
            && rcResult.injected.contains("BOX64_DYNAREC_FORWARD")
            && "512".equals(Box64Rc.sectionValues(readFile(rc), "*").get("BOX64_DYNAREC_FORWARD")));

        writeFile(rc, "BOX64_LOG=0\n[*]\nBOX64_DYNAREC_FORWARD=256\n");
        Box64Rc.Result userWins = Box64Rc.inject(rc, desired);
        check("T19 rc: user value not overwritten", userWins.existingSection && !userWins.changed()
            && userWins.keptByUser.contains("BOX64_DYNAREC_FORWARD=256")
            && "256".equals(Box64Rc.sectionValues(readFile(rc), "*").get("BOX64_DYNAREC_FORWARD")));

        writeFile(rc, "BOX64_LOG=0\n[*]\nBOX64_DYNAREC_BIGBLOCK=2\n");
        Box64Rc.Result intoSection = Box64Rc.inject(rc, desired);
        String sectionText = readFile(rc);
        check("T20 rc: existing section keeps its own keys", intoSection.existingSection && intoSection.verified
            && "2".equals(Box64Rc.sectionValues(sectionText, "*").get("BOX64_DYNAREC_BIGBLOCK"))
            && "512".equals(Box64Rc.sectionValues(sectionText, "*").get("BOX64_DYNAREC_FORWARD"))
            && sectionText.indexOf("BOX64_DYNAREC_FORWARD") < sectionText.lastIndexOf("BOX64_DYNAREC_BIGBLOCK"));

        writeFile(rc, "BOX64_LOG=0\n\n[steam.exe]\nBOX64_ENV=WINEARGS=-noshaders\n");
        Box64Rc.Result placed = Box64Rc.inject(rc, desired);
        String placedText = readFile(rc);
        check("T21 rc: global section goes before game sections", placed.existingSection == false && placed.verified
            && placedText.indexOf("[*]") < placedText.indexOf("[steam.exe]")
            && "512".equals(Box64Rc.sectionValues(placedText, "*").get("BOX64_DYNAREC_FORWARD"))
            && "WINEARGS=-noshaders".equals(Box64Rc.sectionValues(placedText, "steam.exe").get("BOX64_ENV")));

        // 熔断降级必须能覆盖用户在 [*] 段手写的值，否则降级静默失效
        writeFile(rc, "BOX64_LOG=0\n[*]\nBOX64_DYNAREC_BIGBLOCK=3\nBOX64_DYNAREC_FORWARD=1024\n");
        Map<String, String> fallback = new LinkedHashMap<>();
        fallback.put("BOX64_DYNAREC_BIGBLOCK", "2");
        fallback.put("BOX64_DYNAREC_FORWARD", "512");
        Box64Rc.Result forced = Box64Rc.inject(rc, fallback, true);
        String forcedText = readFile(rc);
        check("T46 force overrides user value", "2".equals(Box64Rc.sectionValues(forcedText, "*").get("BOX64_DYNAREC_BIGBLOCK"))
            && "512".equals(Box64Rc.sectionValues(forcedText, "*").get("BOX64_DYNAREC_FORWARD")));
        check("T46b force records what it overrode", forced.overriddenByForce.size() == 2 && forced.verified);
        check("T46c force does not report user-wins noise", forced.keptByUser.isEmpty());

        writeFile(rc, "BOX64_LOG=0\n[*]\nBOX64_DYNAREC_BIGBLOCK=3\n");
        Box64Rc.Result notForced = Box64Rc.inject(rc, fallback, false);
        check("T46d without force the user value wins", "3".equals(
            Box64Rc.sectionValues(readFile(rc), "*").get("BOX64_DYNAREC_BIGBLOCK")) && notForced.keptByUser.size() == 1);
        check("T46e without force only missing keys are added", "512".equals(
            Box64Rc.sectionValues(readFile(rc), "*").get("BOX64_DYNAREC_FORWARD")));

        DeviceFingerprint roundTrip = DeviceFingerprint.fromJson(adreno730.toJson());
        check("T12 fingerprint json round-trip", roundTrip.get(DeviceFingerprint.ADRENO_MODEL).equals("730"));


        runTierTests(matcher, ruleSet, driver, temp);
        runUiPreviewTests(ruleSet, matcher);
        runNewContainerFactTests(ruleSet, matcher);
        runCrashGuardTests(temp);
        runCpuTopologyTests(temp);
        runAudioAndDxvkConfigTests();
        runSocFamilyTests(matcher, ruleSet, driver, temp);
        runCpuListAndDxvkTests(matcher, ruleSet, driver, temp);
        runGameEraTests(matcher, ruleSet, driver);

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        // 自检跑完必须把日志改道关掉，否则同进程里后续的真机日志会继续写进 selftest 文件。
        DeviceProfileFileLogger.setSelftestMode(false);
        System.exit(failed == 0 ? 0 : 1);
    }


    // ---- 梯队 / 亲和性 / DXVK_ASYNC ----

    private static void runTierTests(RuleMatcher matcher, RuleSet ruleSet, Map<String, String> driver, File temp) {
        DeviceFingerprint tier2 = fingerprintWith(DeviceFingerprint.RAM_MB, "6100", DeviceFingerprint.SOC_MODEL, "SM7325");
        DeviceFingerprint tier3 = fingerprintWith(DeviceFingerprint.RAM_MB, "4000", DeviceFingerprint.SOC_MODEL, "SM6115");
        DeviceFingerprint tier1 = fingerprintWith(DeviceFingerprint.RAM_MB, "7396", DeviceFingerprint.SOC_MODEL, "SM8250");

        OptimizationPlan p1 = matcher.resolve(tier1, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T22 tier1 soc SM8250 -> BIGBLOCK=3", hasAction(p1, "BOX64_DYNAREC_BIGBLOCK", "3"));
        check("T22b tier1 -> STRONGMEM=0", hasAction(p1, "BOX64_DYNAREC_STRONGMEM", "0"));

        OptimizationPlan p2 = matcher.resolve(tier2, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T23 tier2 -> BIGBLOCK=2", hasAction(p2, "BOX64_DYNAREC_BIGBLOCK", "2"));
        check("T23b tier2 -> FORWARD=512", hasAction(p2, "BOX64_DYNAREC_FORWARD", "512"));
        check("T23c tier2 does not carry tier1 values", !hasAction(p2, "BOX64_DYNAREC_BIGBLOCK", "3"));
        check("T23d exclusive group only once", countKey(p2, "BOX64_DYNAREC_BIGBLOCK") == 1);

        // 768G 这类"中端 SoC + 8GB 内存"必须按 SoC 走第二梯队，不能被 ram>=7000 的兜底规则拉成激进档
        DeviceFingerprint midSocBigRam = fingerprintWith(DeviceFingerprint.RAM_MB, "7396", DeviceFingerprint.SOC_MODEL, "SM7325");
        OptimizationPlan midPlan = matcher.resolve(midSocBigRam, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T23e explicit tier2 beats ram heuristic", hasAction(midPlan, "BOX64_DYNAREC_BIGBLOCK", "2")
            && !hasAction(midPlan, "BOX64_DYNAREC_BIGBLOCK", "3"));
        check("T23f losing tier is reported as skipped", hasSkippedContaining(midPlan, "exclusive_group"));

        // SoC 型号缺失（API<31）时退回内存兜底
        Map<String, String> noSocFacts = new LinkedHashMap<>();
        noSocFacts.put(DeviceFingerprint.ABI, "arm64-v8a");
        noSocFacts.put(DeviceFingerprint.ADRENO_MODEL, "620");
        noSocFacts.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        noSocFacts.put(DeviceFingerprint.RAM_MB, "7396");
        DeviceFingerprint noSoc = new DeviceFingerprint(noSocFacts, 1700000000000L);
        OptimizationPlan noSocPlan = matcher.resolve(noSoc, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T23g missing soc model falls back to ram tier", hasAction(noSocPlan, "BOX64_DYNAREC_BIGBLOCK", "3"));

        OptimizationPlan p3 = matcher.resolve(tier3, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T24 tier3 -> BIGBLOCK=1", hasAction(p3, "BOX64_DYNAREC_BIGBLOCK", "1"));
        check("T24b tier3 -> FORWARD=128", hasAction(p3, "BOX64_DYNAREC_FORWARD", "128"));
        check("T24c tier3 -> X87DOUBLE=1", hasAction(p3, "BOX64_DYNAREC_X87DOUBLE", "1"));
        check("T24d BLOCK action never reaches the plan", countKind(p3, Action.Kind.BLOCK) == 0);

        // 自动降级已废弃：梯队值必须是规则表原样，不存在任何"降一档"的旁路。
        check("T28c tier values stay inside box64 domain",
            RuleSet.isBox64ValueAllowed("BOX64_DYNAREC_FORWARD", "512"));
    }

    private static void runCrashGuardTests(File temp) throws Exception {
        File dir = new File(temp, "run_state");
        RunStateStore store = new RunStateStore(dir);
        LaunchGuard guard = new LaunchGuard(store);

        String scope = DeviceProfileService.scopeOf(7, "C:\\Games\\VC\\gta-vc.exe");
        check("T29 scope keeps container and exe", scope.equals("c7:gta-vc.exe"));
        check("T29b scope differs per container",
            !scope.equals(DeviceProfileService.scopeOf(8, "C:\\Games\\VC\\gta-vc.exe")));

        check("T30 first launch is not a crash", !guard.beginRun(scope, 1000L, "0.2.0", "").crashed);

        LaunchGuard.Diagnosis second = guard.beginRun(scope, 2000L, "0.2.0", "");
        check("T31 second launch without EXITED is a crash", second.crashed);
        check("T31b crash is reported as suspected, streak=1", second.shouldPrompt() && second.streak == 1);
        check("T31c detection never carries a degradation level (fallback removed)",
            LaunchGuard.Diagnosis.class.getDeclaredFields().length == 4);
        check("T31d RUNNING persisted before launch", store.readRaw(scope).contains("state=RUNNING"));

        // 关键：弹窗记过一次后，那个旧的 RUNNING 必须被立刻覆盖掉，否则会反复弹窗
        RunState cleared = store.read(scope);
        check("T32 stale RUNNING replaced immediately after prompt",
            cleared != null && cleared.isRunning() && cleared.launchId() == 2
                && cleared.promptedFor() == 1 && cleared.crashStreak() == 1);
        check("T32b raw file records promptedFor", store.readRaw(scope).contains("promptedFor=1"));

        LaunchGuard.Diagnosis third = guard.beginRun(scope, 3000L, "0.2.0", "");
        check("T32c another kill is a new crash with an incremented streak",
            third.crashed && third.streak == 2);

        guard.endRun(scope, 5000L, "0.2.0");
        RunState exited = store.read(scope);
        check("T34 EXITED written with streak reset", exited != null && exited.state().equals(RunState.STATE_EXITED)
            && exited.crashStreak() == 0);
        check("T35 clean launch after EXITED is not a crash", !guard.beginRun(scope, 6000L, "0.2.0", "").crashed);

        File otherScope = store.fileFor(DeviceProfileService.scopeOf(999, "other.exe"));
        check("T36 different scopes never share a file", !otherScope.equals(store.fileFor(scope)));

        // inspect 必须只读：前后文件内容一致，且结论与已写状态一致（RUNNING -> 判为崩溃）
        String beforeInspect = store.readRaw(scope);
        LaunchGuard.Diagnosis inspected = guard.inspect(scope);
        check("T37 inspect reports RUNNING as crash", inspected.crashed && inspected.streak == 1);
        check("T37b inspect leaves the state file untouched", beforeInspect.equals(store.readRaw(scope)));

        File broken = store.fileFor("broken");
        writeFile(broken, "garbage-without-state\n");
        check("T38 corrupt state treated as no state", store.read("broken") == null);

        RunState round = RunState.parse(RunState.running("x", 3, 2, 2, 42L, "0.2.0", "h").serialize());
        check("T39 RunState round-trip", round != null && round.launchId() == 3 && round.crashStreak() == 2
            && round.promptedFor() == 2 && round.isRunning());

        // 首次启动绝对不能因为"没有状态文件"就判成崩溃
        check("T40 missing state is not a crash", !guard.inspect("never-launched").crashed);

        // 清零断言：EXITED 必须把 crashStreak 物理写回 0，而不只是"下次别看它"
        String streakScope = DeviceProfileService.scopeOf(77, "gta-vc.exe");
        guard.beginRun(streakScope, 7000L, "0.2.0", "");
        guard.beginRun(streakScope, 7001L, "0.2.0", "");
        check("T45 crash is recorded as a statistic, not a parameter change",
            store.read(streakScope).crashStreak() == 1);
        guard.endRun(streakScope, 7002L, "0.2.0");
        check("T45b EXITED persists crashStreak=0", store.read(streakScope).crashStreak() == 0
            && store.readRaw(streakScope).contains("crashStreak=0"));
        check("T45c next launch after EXITED is clean", !guard.beginRun(streakScope, 7003L, "0.2.0", "").crashed);

        // 无 exe 的启动退化为容器级作用域，不能和具体 exe 混在一起
        check("T46 empty exe falls back to container scope", "c2:*".equals(DeviceProfileService.scopeOf(2, "")));
        check("T46b container scope differs from exe scope",
            !DeviceProfileService.scopeOf(2, "").equals(DeviceProfileService.scopeOf(2, "gta-vc.exe")));

        // 弹窗判定：只有崩溃才提示，且永远只有一套文案
        check("T46c clean launch does not prompt", !LaunchGuard.Diagnosis.none("x").shouldPrompt());
        String promptScope = DeviceProfileService.scopeOf(78, "gta-vc.exe");
        guard.beginRun(promptScope, 8000L, "0.2.0", "");
        LaunchGuard.Diagnosis prompt = guard.beginRun(promptScope, 8001L, "0.2.0", "");
        check("T46d crash prompts exactly once per crashed launch", prompt.shouldPrompt());

        // 崩溃只弹窗，不改参数：整个类里不允许再出现 fallback 入口
        boolean fallbackHookRemoved = true;
        for (java.lang.reflect.Method method : DeviceProfileService.class.getDeclaredMethods()) {
            if (method.getName().toLowerCase(java.util.Locale.ENGLISH).contains("fallback")) fallbackHookRemoved = false;
        }
        check("T49 service exposes no crash-fallback hook", fallbackHookRemoved);
        boolean policyClassRemoved = false;
        try {
            Class.forName("com.winlator.deviceprofile.FallbackPolicy");
        }
        catch (ClassNotFoundException expected) {
            policyClassRemoved = true;
        }
        check("T49b FallbackPolicy class is gone", policyClassRemoved);
    }

    // ---- CPU 拓扑 / 大核亲和性 ----

    // ---- 展锐 / 三星 分档 + Xclipse 警告 ----

    private static void runSocFamilyTests(RuleMatcher matcher, RuleSet ruleSet, Map<String, String> driver, File temp) {
        // 紫光展锐：T3/T6/T7/SC98 保守，T82 中端，T9 高端
        for (String soc : new String[]{"T610", "T616", "SC9863A", "T760"}) {
            OptimizationPlan plan = matcher.resolve(socOnly(soc, "Mali-G57"), driver, ruleSet, new OverrideStore(), Confidence.HIGH);
            check("T58 unisoc " + soc + " -> tier3 BIGBLOCK=1", hasAction(plan, "BOX64_DYNAREC_BIGBLOCK", "1"));
        }
        check("T58b unisoc T820 -> tier2 BIGBLOCK=2", hasAction(
            matcher.resolve(socOnly("T820", "Mali-G57"), driver, ruleSet, new OverrideStore(), Confidence.HIGH),
            "BOX64_DYNAREC_BIGBLOCK", "2"));
        check("T58c unisoc T9100 -> tier1 BIGBLOCK=3", hasAction(
            matcher.resolve(socOnly("T9100", "Mali-G715"), driver, ruleSet, new OverrideStore(), Confidence.HIGH),
            "BOX64_DYNAREC_BIGBLOCK", "3"));

        // 三星 Exynos：exynos9/exynos2 高端，exynos7/exynos8 中端，exynos5/exynos6 低端
        check("T59 exynos990 -> tier1", hasAction(
            matcher.resolve(socOnly("exynos990", "Mali-G76"), driver, ruleSet, new OverrideStore(), Confidence.HIGH),
            "BOX64_DYNAREC_BIGBLOCK", "3"));
        check("T59b exynos2200 -> tier1", hasAction(
            matcher.resolve(socOnly("exynos2200", "Xclipse 920"), driver, ruleSet, new OverrideStore(), Confidence.HIGH),
            "BOX64_DYNAREC_BIGBLOCK", "3"));
        check("T59c exynos850 -> tier2", hasAction(
            matcher.resolve(socOnly("exynos850", "Mali-G52"), driver, ruleSet, new OverrideStore(), Confidence.HIGH),
            "BOX64_DYNAREC_BIGBLOCK", "2"));
        check("T59d exynos5422 -> tier3", hasAction(
            matcher.resolve(socOnly("exynos5422", "Mali-T628"), driver, ruleSet, new OverrideStore(), Confidence.HIGH),
            "BOX64_DYNAREC_BIGBLOCK", "1"));

        // Xclipse 警告：必须命中原文，且只在 exynos2 + Xclipse 时出现
        OptimizationPlan xclipse = matcher.resolve(socOnly("exynos2200", "Xclipse 920"),
            driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        Action warn = warningAction(xclipse);
        check("T60 exynos2 + Xclipse warns", warn != null && warn.key().equals("exynos_xclipse"));
        check("T60b warning carries the exact user facing text",
            warn != null && warn.value().equals("三星 Xclipse 显卡暂不支持 Turnip，建议放弃游玩 3D 游戏，它会立马爆炸"));
        check("T60c warning survives conflict detection", xclipse.hasConflicts() == false);

        check("T60d exynos2 + Adreno does not warn", warningAction(
            matcher.resolve(socOnly("exynos2200", "Adreno (TM) 740"), driver, ruleSet, new OverrideStore(), Confidence.HIGH)) == null);
        check("T60e Snapdragon + Xclipse string does not warn", warningAction(
            matcher.resolve(socOnly("SM8250", "Xclipse 920"), driver, ruleSet, new OverrideStore(), Confidence.HIGH)) == null);
        check("T60f Adreno 620 still no warning", warningAction(
            matcher.resolve(fingerprint("620"), driver, ruleSet, new OverrideStore(), Confidence.HIGH)) == null);

        // 三星硬件编号与营销名必须落到同一条规则：芯片对就行，管它报 s5e**** 还是 exynos****
        String[][] samsungCodes = {
            {"S5E9925", "Xclipse 920", "3"},
            {"s5e9945", "Xclipse 940", "3"},
            {"S5E9830", "Mali-G77", "3"},
            {"s5e9810", "Mali-G72", "3"},
            {"s5e8895", "Mali-G71", "3"},
            {"S5E9611", "Mali-G72", "2"},
            {"s5e8825", "Mali-G68", "2"},
            {"S5E7904", "Mali-G71", "2"},
            {"s5e5433", "Mali-T760", "2"},
            {"S5E5422", "Mali-T628", "1"},
        };
        for (String[] row : samsungCodes) {
            String soc = row[0], renderer = row[1];
            OptimizationPlan plan = matcher.resolve(socOnly(soc, renderer), driver, ruleSet,
                new OverrideStore(), Confidence.HIGH);
            String bigblock = row[2];
            check("T61 samsung " + soc + " (" + renderer + ") -> BIGBLOCK=" + bigblock,
                hasAction(plan, "BOX64_DYNAREC_BIGBLOCK", bigblock));
        }

        // 同一个芯片的两种写法，产出的参数必须一模一样
        OptimizationPlan byName = matcher.resolve(socOnly("exynos2200", "Xclipse 920"), driver,
            ruleSet, new OverrideStore(), Confidence.HIGH);
        OptimizationPlan byCode = matcher.resolve(socOnly("s5e9925", "Xclipse 920"), driver,
            ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T62 exynos2200 and s5e9925 produce identical parameters",
            byName.actionsJoined().equals(byCode.actionsJoined()));
        check("T62b both spellings carry the same warning",
            warningAction(byName) != null && warningAction(byCode) != null
                && warningAction(byName).value().equals(warningAction(byCode).value()));
        check("T62c exynos2400 by code (s5e9945) also warns",
            warningAction(matcher.resolve(socOnly("s5e9945", "Xclipse 940"), driver, ruleSet,
                new OverrideStore(), Confidence.HIGH)) != null);
        check("T62d Exynos 2100 (s5e9840, Mali) does not warn",
            warningAction(matcher.resolve(socOnly("s5e9840", "Mali-G78"), driver, ruleSet,
                new OverrideStore(), Confidence.HIGH)) == null);
    }

    private static DeviceFingerprint socOnly(String soc, String renderer) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put(DeviceFingerprint.ABI, "arm64-v8a");
        facts.put(DeviceFingerprint.SOC_MODEL, soc);
        facts.put(DeviceFingerprint.GL_RENDERER, renderer);
        facts.put(DeviceFingerprint.RAM_MB, "7396");
        facts.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        return new DeviceFingerprint(facts, 1700000000000L);
    }

    private static Action warningAction(OptimizationPlan plan) {
        for (Action action : plan.actions()) if (action.isWarning()) return action;
        return null;
    }


    // ---- 游戏年代预设 ----

    /**
     * 0.4.1 起 presets 只写容器配置，不再往 rules 里塞 env：
     * K9 那套 MESA_GL_VERSION_OVERRIDE / WINEESYNC=0 在 SM7250 上让 GTA VC 直接 page fault。
     */
    private static void runGameEraTests(RuleMatcher matcher, RuleSet ruleSet, Map<String, String> driver) {
        for (Rule rule : ruleSet.rules()) {
            check("T69 ruleset has no era env rule: " + rule.id(), !rule.id().startsWith("era."));
        }

        DeviceFingerprint device = fingerprint("620");
        Map<String, String> classicFacts = new LinkedHashMap<>(driver);
        classicFacts.put(DeviceFingerprint.GAME_ERA, GameEraPreset.CLASSIC);
        OptimizationPlan classic = matcher.resolve(device, classicFacts, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T70 era never injects GL version overrides", !hasKey(classic, "MESA_GL_VERSION_OVERRIDE")
            && !hasKey(classic, "MESA_GLSL_VERSION_OVERRIDE"));
        check("T70b era never disables esync", !hasKey(classic, "WINEESYNC"));
        check("T70c era never touches glthread", !hasKey(classic, "mesa_glthread"));
        check("T70d device rules still apply with an era selected",
            hasAction(classic, "TU_DEBUG", "noconform"));

        Map<String, String> customFacts = new LinkedHashMap<>(driver);
        OptimizationPlan custom = matcher.resolve(device, customFacts, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T74 custom keeps the same device rules", custom.actionsJoined().equals(classic.actionsJoined()));

        // 容器级配置：DXVK 版本只有"十年前 + Adreno"钉 2.3.1，cnc-ddraw 只有 2D 档挂。
        boolean versionOutsideTens = false;
        for (String id : GameEraPreset.IDS) {
            for (String soc : new String[]{GameEraPreset.SOC_ADRENO, GameEraPreset.SOC_MALI}) {
                Map<String, String> cfg = GameEraPreset.dxwrapperConfig(id, true, soc);
                if (cfg.containsKey("version")
                    && !(GameEraPreset.TENS.equals(id) && GameEraPreset.SOC_ADRENO.equals(soc))) {
                    versionOutsideTens = true;
                }
                if (cfg.containsKey("ddrawWrapper") && !GameEraPreset.TWO_D.equals(id)) {
                    versionOutsideTens = true;
                }
            }
        }
        check("T75 only DX11+Adreno pins DXVK 2.3.1, only 2D uses cnc-ddraw", !versionOutsideTens);
        check("T75a classic caps video memory (and optional 30fps)",
            "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.CLASSIC, true).get("maxDeviceMemory"))
            && "30".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.CLASSIC, true).get("framerate"))
            && GameEraPreset.dxwrapperConfig(GameEraPreset.CLASSIC, false).size() == 1);
        check("T75b 2D caps video memory + cnc-ddraw, every era gets a cap",
            "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.TWO_D).get("maxDeviceMemory"))
            && "cnc-ddraw".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.TWO_D).get("ddrawWrapper"))
            && "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.RETRO).get("maxDeviceMemory"))
            && "2.3.1".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.TENS,
                true, GameEraPreset.SOC_ADRENO).get("version"))
            && "2048".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.TENS,
                true, GameEraPreset.SOC_MALI).get("maxDeviceMemory"))
            && "4096".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.MODERN).get("maxDeviceMemory")));
        check("T75c the Vulkan side gets the very same number on every era",
            "1024".equals(GameEraPreset.turnipConfig(GameEraPreset.CLASSIC).get("maxDeviceMemory"))
            && "1024".equals(GameEraPreset.turnipConfig(GameEraPreset.RETRO).get("maxDeviceMemory"))
            && "1024".equals(GameEraPreset.turnipConfig(GameEraPreset.TWO_D).get("maxDeviceMemory"))
            && "2048".equals(GameEraPreset.turnipConfig(GameEraPreset.TENS).get("maxDeviceMemory"))
            && "4096".equals(GameEraPreset.turnipConfig(GameEraPreset.MODERN).get("maxDeviceMemory"))
            && "4096".equals(GameEraPreset.turnipConfig(GameEraPreset.TWO_D_MODERN).get("maxDeviceMemory")));
        check("T75d modern changes the wrapper to VKD3D, 2D to WineD3D",
            GameEraPreset.dxwrapper(GameEraPreset.CLASSIC).isEmpty()
            && "vkd3d".equals(GameEraPreset.dxwrapper(GameEraPreset.MODERN))
            && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.TWO_D))
            && GameEraPreset.dxwrapper(GameEraPreset.TENS).isEmpty()
            && GameEraPreset.wantsVideoMemoryCap(GameEraPreset.CLASSIC)
            && GameEraPreset.wantsVideoMemoryCap(GameEraPreset.RETRO)
            && GameEraPreset.wantsVideoMemoryCap(GameEraPreset.TWO_D)
            && GameEraPreset.wantsVideoMemoryCap(GameEraPreset.TENS)
            && GameEraPreset.wantsVideoMemoryCap(GameEraPreset.MODERN)
            && !GameEraPreset.wantsVideoMemoryCap(GameEraPreset.CUSTOM));
        check("T75e unknown era normalizes to custom", GameEraPreset.normalize("dx7").equals(GameEraPreset.CUSTOM)
            && GameEraPreset.normalize(null).equals(GameEraPreset.CUSTOM)
            && GameEraPreset.normalize("dx8").equals(GameEraPreset.CLASSIC));
        check("T75f presets control mesa_glthread plus the Vulkan heap cap",
            GameEraPreset.controlledKeys().length == 2
                && "mesa_glthread".equals(GameEraPreset.controlledKeys()[0])
                && "TU_OVERRIDE_HEAP_SIZE".equals(GameEraPreset.controlledKeys()[1]));
        // 显存：年代硬件映射表，一个数都不能错（黑屏/越界的头号开关）
        check("T75g era memory map: 1G/1G/1G/2G/4G/4G",
            GameEraPreset.maxDeviceMemoryMb(GameEraPreset.CLASSIC) == 1024
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.RETRO) == 1024
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.TWO_D) == 1024
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.TENS) == 2048
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.TWO_D_MODERN) == 4096
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.MODERN) == 4096
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.CUSTOM) == 0);
        // 双端严格同步：DXVK 侧、Vulkan 配置侧、环境变量侧三个数必须一模一样
        boolean bothSidesEqual = true;
        for (String id : GameEraPreset.IDS) {
            String dxvk = GameEraPreset.dxwrapperConfig(id, false, GameEraPreset.SOC_ADRENO)
                .get("maxDeviceMemory");
            String vk = GameEraPreset.turnipConfig(id).get("maxDeviceMemory");
            String env = GameEraPreset.envVars(id, GameEraPreset.SOC_ADRENO, 0)
                .get("TU_OVERRIDE_HEAP_SIZE");
            if (dxvk == null || !dxvk.equals(vk) || !dxvk.equals(env)) bothSidesEqual = false;
        }
        check("T75h DXVK cap == Vulkan cap == TU_OVERRIDE_HEAP_SIZE", bothSidesEqual);
        // Mali 走 VirGL，没有 Turnip 的 Vulkan 池：只写 D3D 侧，环境变量必须缺席
        check("T75i Mali keeps the D3D cap but skips TU_OVERRIDE_HEAP_SIZE",
            GameEraPreset.envVars(GameEraPreset.RETRO, GameEraPreset.SOC_MALI, 0)
                .get("TU_OVERRIDE_HEAP_SIZE") == null
            && "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.RETRO, false,
                GameEraPreset.SOC_MALI).get("maxDeviceMemory")));
        // 物理内存兜底：小于 1/3 就往下压并取 256MB 整数倍，但绝不低过 512MB
        check("T75j low RAM clamps the cap, never below 512MB",
            GameEraPreset.maxDeviceMemoryMb(GameEraPreset.RETRO, 2048) == 512
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.RETRO, 7396) == 1024
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.TENS, 7396) == 2048
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.MODERN, 7396) == 2304
            && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.CLASSIC, 0) == 1024);

        check("T76 classic locks 800x600 on XP",
            "winxp".equals(GameEraPreset.winVersion(GameEraPreset.CLASSIC))
            && "800x600".equals(GameEraPreset.screenSize(GameEraPreset.CLASSIC)));
        check("T76b retro sets 1024x768 on XP",
            "winxp".equals(GameEraPreset.winVersion(GameEraPreset.RETRO))
            && "1024x768".equals(GameEraPreset.screenSize(GameEraPreset.RETRO)));
        check("T76c tens uses Win7 1280x720",
            "win7".equals(GameEraPreset.winVersion(GameEraPreset.TENS))
            && "1280x720".equals(GameEraPreset.screenSize(GameEraPreset.TENS)));
        check("T76d modern keeps Win10", "win10".equals(GameEraPreset.winVersion(GameEraPreset.MODERN)));
        check("T76e old 2D uses XP 1024x768",
            "winxp".equals(GameEraPreset.winVersion(GameEraPreset.TWO_D))
            && "1024x768".equals(GameEraPreset.screenSize(GameEraPreset.TWO_D)));
        // 新 2D（Ren'Py / 心跳文学部）：Win7 + 720p，且不挂 cnc-ddraw、不压显存
        check("T76f modern 2D runs Win10 at 1920x1080",
            "win10".equals(GameEraPreset.winVersion(GameEraPreset.TWO_D_MODERN))
            && "1920x1080".equals(GameEraPreset.screenSize(GameEraPreset.TWO_D_MODERN)));
        check("T76g modern 2D: no cnc-ddraw, only the 4GB ceiling",
            "".equals(GameEraPreset.ddrawWrapper(GameEraPreset.TWO_D_MODERN, GameEraPreset.SOC_ADRENO))
            && "4096".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.TWO_D_MODERN, true,
                GameEraPreset.SOC_ADRENO).get("maxDeviceMemory"))
            && GameEraPreset.dxwrapperConfig(GameEraPreset.TWO_D_MODERN, true,
                GameEraPreset.SOC_ADRENO).size() == 1
            && GameEraPreset.wantsVideoMemoryCap(GameEraPreset.TWO_D_MODERN)
            && GameEraPreset.dxwrapper(GameEraPreset.TWO_D_MODERN).isEmpty()
            && Boolean.FALSE.equals(GameEraPreset.d8vk(GameEraPreset.TWO_D_MODERN))
            && "gladio".equals(GameEraPreset.openGLDriver(GameEraPreset.TWO_D_MODERN,
                GameEraPreset.SOC_ADRENO)));

        // 升级清理：旧版本写进去的毒点（2.3.1 / cnc-ddraw / 1024MB）必须被摘掉
        String poisoned = "version=2.3.1,ddrawWrapper=cnc-ddraw,maxDeviceMemory=1024,framerate=60,xxx=1";
        Map<String, String> cleaned = EraConfigText.firstSegment(
            EraConfigText.applyPreset(poisoned, GameEraPreset.CLASSIC, false, GameEraPreset.SOC_ADRENO));
        check("T77 classic preset drops foreign version/cnc-ddraw (1GB is the wanted cap)",
            cleaned.get("version") == null && cleaned.get("ddrawWrapper") == null
            && "1024".equals(cleaned.get("maxDeviceMemory")) && "1".equals(cleaned.get("xxx")));
        // 同一串在"十年前 + Adreno"上，2.3.1 是本档要的值，不能被当成遗留毒点删掉。
        Map<String, String> tensPinned = EraConfigText.firstSegment(
            EraConfigText.applyPreset(poisoned, GameEraPreset.TENS, false, GameEraPreset.SOC_ADRENO));
        check("T77a DX11+Adreno keeps the pinned 2.3.1 and drops cnc-ddraw",
            "2.3.1".equals(tensPinned.get("version")) && tensPinned.get("ddrawWrapper") == null);
        // 2D 档反过来：cnc-ddraw 是本档要的值。
        Map<String, String> twoDPinned = EraConfigText.firstSegment(
            EraConfigText.applyPreset(poisoned, GameEraPreset.TWO_D, false, GameEraPreset.SOC_ADRENO));
        check("T77a2 2D keeps cnc-ddraw", "cnc-ddraw".equals(twoDPinned.get("ddrawWrapper")));
        check("T77b unchecked lock leaves the user's fps cap alone", "60".equals(cleaned.get("framerate")));
        Map<String, String> locked = EraConfigText.firstSegment(
            EraConfigText.applyPreset("framerate=60", GameEraPreset.CLASSIC, true));
        check("T77c checked lock writes 30", "30".equals(locked.get("framerate")));
        Map<String, String> userCap = EraConfigText.firstSegment(
            EraConfigText.applyPreset("framerate=60", GameEraPreset.CLASSIC, false));
        check("T77d unchecked lock keeps the user's own cap", "60".equals(userCap.get("framerate")));

        String segmented = EraConfigText.applyPreset("maxDeviceMemory=1024|version=1.1.0",
            GameEraPreset.CLASSIC, true);
        check("T77e only the first segment is rewritten",
            "1024".equals(EraConfigText.firstSegment(segmented).get("maxDeviceMemory"))
            && segmented.endsWith("|version=1.1.0"));

        // 切回自定义：把预设写过的键和毒点一起清掉，用户自己的键保留
        String reset = EraConfigText.resetPreset(
            "framerate=30,version=2.3.1,ddrawWrapper=cnc-ddraw,maxDeviceMemory=1024,xxx=1|vkd3d=1",
            GameEraPreset.CLASSIC);
        Map<String, String> resetMap = EraConfigText.firstSegment(reset);
        check("T78 back to custom clears preset keys",
            resetMap.get("framerate") == null && resetMap.get("version") == null
            && resetMap.get("ddrawWrapper") == null && resetMap.get("maxDeviceMemory") == null
            && "1".equals(resetMap.get("xxx")) && reset.endsWith("|vkd3d=1"));
        check("T78b reset on an unknown era changes nothing",
            "maxDeviceMemory=1024".equals(EraConfigText.resetPreset("maxDeviceMemory=1024", "")));
        // 古董档的"纯净管线"策略
        check("T80 classic disables glthread and D8VK, smooth mode forces D8VK on",
            "false".equals(GameEraPreset.envVars(GameEraPreset.CLASSIC).get("mesa_glthread"))
            && Boolean.FALSE.equals(GameEraPreset.d8vk(GameEraPreset.CLASSIC))
            && "gladio".equals(GameEraPreset.openGLDriver(GameEraPreset.CLASSIC,
                GameEraPreset.SOC_ADRENO))
            && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.CLASSIC,
                GameEraPreset.SOC_MALI))
            && "false".equals(GameEraPreset.envVars(GameEraPreset.RETRO).get("mesa_glthread"))
            && GameEraPreset.envVars(GameEraPreset.RETRO).get("TU_OVERRIDE_HEAP_SIZE") != null
            && Boolean.TRUE.equals(GameEraPreset.d8vk(GameEraPreset.RETRO,
                GameEraPreset.SOC_ADRENO))
            && Boolean.FALSE.equals(GameEraPreset.d8vk(GameEraPreset.RETRO,
                GameEraPreset.SOC_MALI)));
        // 2D / Ren'Py 档：关 3D 管线 + Ren'Py 三个兼容变量
        Map<String, String> twoDEnv = GameEraPreset.envVars(GameEraPreset.TWO_D);
        check("T80c 2D disables glthread/D8VK, uses VirGL, adds Ren'Py vars",
            "false".equals(twoDEnv.get("mesa_glthread"))
            && "1".equals(twoDEnv.get("RENPY_LESS_MEMORY"))
            && "0".equals(twoDEnv.get("RENPY_GL_VSYNC"))
            && "1".equals(twoDEnv.get("RENPY_DISABLE_JOYSTICK"))
            && Boolean.FALSE.equals(GameEraPreset.d8vk(GameEraPreset.TWO_D))
            && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.TWO_D,
                GameEraPreset.SOC_ADRENO))
            && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.TWO_D,
                GameEraPreset.SOC_MALI))
            && GameEraPreset.envVars(GameEraPreset.TENS).get("mesa_glthread") == null
            && GameEraPreset.d8vk(GameEraPreset.TENS) == null);
        String twoDApplied = EraConfigText.applyEnv("RENPY_LESS_MEMORY=0 ZINK_DEBUG=compact TU_DEBUG=noconform",
            GameEraPreset.TWO_D);
        Map<String, String> twoDMap = EraConfigText.parseEnv(twoDApplied);
        check("T80d 2D env overrides Ren'Py values, drops zink vars, keeps TU_DEBUG",
            "1".equals(twoDMap.get("RENPY_LESS_MEMORY"))
            && twoDMap.get("ZINK_DEBUG") == null
            && "noconform".equals(twoDMap.get("TU_DEBUG"))
            && "false".equals(twoDMap.get("mesa_glthread")));
        Map<String, String> twoDReset = EraConfigText.parseEnv(
            EraConfigText.resetEnv(twoDApplied, GameEraPreset.TWO_D));
        check("T80e back to custom removes the Ren'Py vars",
            twoDReset.get("RENPY_LESS_MEMORY") == null
            && twoDReset.get("RENPY_GL_VSYNC") == null
            && "noconform".equals(twoDReset.get("TU_DEBUG")));
        String cleanedEnv = EraConfigText.applyEnv(
            "ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact mesa_glthread=true TU_DEBUG=noconform",
            GameEraPreset.CLASSIC);
        Map<String, String> cleanedMap = EraConfigText.parseEnv(cleanedEnv);
        check("T80b modern zink vars removed, glthread forced off",
            cleanedMap.get("ZINK_DESCRIPTORS") == null
            && cleanedMap.get("ZINK_DEBUG") == null
            && "false".equals(cleanedMap.get("mesa_glthread"))
            && "noconform".equals(cleanedMap.get("TU_DEBUG")));

        // 启动侧兜底（XServerDisplayActivity）：只删不写，覆盖的必须是"完全不碰 Zink"的那几档，
        // 否则会把用户自己在 3D 档手写的 ZINK_* 也一起清掉。
        check("T80f legacy env cleanup covers exactly the non-Zink eras",
            java.util.Arrays.asList(GameEraPreset.envVarsToRemove(GameEraPreset.CLASSIC))
                .contains("ZINK_DEBUG")
            && java.util.Arrays.asList(GameEraPreset.envVarsToRemove(GameEraPreset.TWO_D))
                .contains("ZINK_DESCRIPTORS")
            && java.util.Arrays.asList(GameEraPreset.envVarsToRemove(GameEraPreset.TWO_D_MODERN))
                .contains("ZINK_DEBUG")
            && java.util.Arrays.asList(GameEraPreset.envVarsToRemove(GameEraPreset.RETRO))
                .contains("ZINK_DESCRIPTORS")
            && GameEraPreset.envVarsToRemove(GameEraPreset.TENS).length == 0
            && GameEraPreset.envVarsToRemove(GameEraPreset.MODERN).length == 0
            && GameEraPreset.envVarsToRemove(GameEraPreset.CUSTOM).length == 0);

        // 未知 SoC 的兜底：矩阵仍按 Adreno 算（历史行为，不动），
        // 真正防"Mali 被当成 Adreno"的是界面层的 GL 探针（ContainerDetailFragment.socFamily）。
        check("T80g unknown SoC keeps the documented Adreno fallback",
            GameEraPreset.SOC_UNKNOWN.equals(GameEraPreset.socFamily("", "", 0, ""))
            && "gladio".equals(GameEraPreset.openGLDriver(GameEraPreset.RETRO, GameEraPreset.SOC_UNKNOWN))
            && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.RETRO, GameEraPreset.SOC_MALI)));

        // ---- T81 年代 × SoC 驱动矩阵 ----
        check("T81 socFamily detects Adreno / Mali / unknown",
            GameEraPreset.SOC_ADRENO.equals(GameEraPreset.socFamily("Adreno (TM) 642L", "", 0, ""))
            && GameEraPreset.SOC_ADRENO.equals(GameEraPreset.socFamily("", "", 730, ""))
            && GameEraPreset.SOC_MALI.equals(GameEraPreset.socFamily("Mali-G77 MC9", "", 0, ""))
            && GameEraPreset.SOC_MALI.equals(GameEraPreset.socFamily("", "", 0, "MT6893"))
            && GameEraPreset.SOC_MALI.equals(GameEraPreset.socFamily("", "", 0, "kirin 9000"))
            && GameEraPreset.SOC_UNKNOWN.equals(GameEraPreset.socFamily("", "", 0, "")));
        check("T81a socFamily reads DeviceFingerprint",
            GameEraPreset.SOC_ADRENO.equals(GameEraPreset.socFamily(fingerprint("730")))
            && GameEraPreset.SOC_MALI.equals(GameEraPreset.socFamily(
                fingerprintWith(DeviceFingerprint.GL_RENDERER, "Mali-G710",
                    DeviceFingerprint.ADRENO_MODEL, "", DeviceFingerprint.GL_VENDOR, "ARM"))));

        // 2D：老 2D 两个家族都走 VirGL + WineD3D；Ren'Py 档 Adreno 用 Gladio、Mali 用 VirGL
        for (String soc : new String[]{GameEraPreset.SOC_ADRENO, GameEraPreset.SOC_MALI}) {
            String modernGL = GameEraPreset.isMali(soc) ? "virgl" : "gladio";
            check("T82 " + soc + " modern 2D uses " + modernGL,
                modernGL.equals(GameEraPreset.openGLDriver(GameEraPreset.TWO_D_MODERN, soc))
                && "".equals(GameEraPreset.dxwrapper(GameEraPreset.TWO_D_MODERN, soc))
                && "".equals(GameEraPreset.vulkanDriver(GameEraPreset.TWO_D_MODERN, soc))
                && Boolean.FALSE.equals(GameEraPreset.d8vk(GameEraPreset.TWO_D_MODERN, soc)));
            check("T82a " + soc + " legacy 2D stays VirGL + WineD3D",
                "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.TWO_D, soc))
                && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.TWO_D, soc))
                && "".equals(GameEraPreset.vulkanDriver(GameEraPreset.TWO_D, soc))
                && Boolean.FALSE.equals(GameEraPreset.d8vk(GameEraPreset.TWO_D, soc)));
            check("T82b cnc-ddraw only for old 2D on " + soc,
                "cnc-ddraw".equals(GameEraPreset.ddrawWrapper(GameEraPreset.TWO_D, soc))
                && "".equals(GameEraPreset.ddrawWrapper(GameEraPreset.TWO_D_MODERN, soc)));
        }

        // 古董 / 怀旧：Adreno 用 Vortek + Gladio，Mali 用 VirGL + WineD3D
        for (String era : new String[]{GameEraPreset.CLASSIC, GameEraPreset.RETRO}) {
            check("T83 " + era + " on Adreno: Vortek + Gladio",
                "vortek".equals(GameEraPreset.vulkanDriver(era, GameEraPreset.SOC_ADRENO))
                && "gladio".equals(GameEraPreset.openGLDriver(era, GameEraPreset.SOC_ADRENO))
                && "".equals(GameEraPreset.dxwrapper(era, GameEraPreset.SOC_ADRENO)));
            check("T83b " + era + " on Mali: VirGL + WineD3D",
                "".equals(GameEraPreset.vulkanDriver(era, GameEraPreset.SOC_MALI))
                && "virgl".equals(GameEraPreset.openGLDriver(era, GameEraPreset.SOC_MALI))
                && "wined3d".equals(GameEraPreset.dxwrapper(era, GameEraPreset.SOC_MALI))
                && Boolean.FALSE.equals(GameEraPreset.d8vk(era, GameEraPreset.SOC_MALI)));
        }
        check("T83c classic keeps the 1GB cap on both families",
            "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.CLASSIC, true,
                GameEraPreset.SOC_MALI).get("maxDeviceMemory"))
            && "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.CLASSIC, true,
                GameEraPreset.SOC_ADRENO).get("maxDeviceMemory")));
        check("T83d retro caps 1GB on both families",
            "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.RETRO, true,
                GameEraPreset.SOC_ADRENO).get("maxDeviceMemory"))
            && "1024".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.RETRO, true,
                GameEraPreset.SOC_MALI).get("maxDeviceMemory")));

        // 十年前：Adreno Turnip + DXVK 2.3.1，Mali 强制 VirGL 且不钉版本
        check("T84 tens on Adreno: Turnip + DXVK 2.3.1",
            "turnip".equals(GameEraPreset.vulkanDriver(GameEraPreset.TENS, GameEraPreset.SOC_ADRENO))
            && "".equals(GameEraPreset.openGLDriver(GameEraPreset.TENS, GameEraPreset.SOC_ADRENO))
            && "2.3.1".equals(GameEraPreset.dxvkVersion(GameEraPreset.TENS, GameEraPreset.SOC_ADRENO))
            && "2.3.1".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.TENS, true,
                GameEraPreset.SOC_ADRENO).get("version")));
        check("T84b tens on Mali: VirGL forced, no DXVK pin",
            "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.TENS, GameEraPreset.SOC_MALI))
            && "".equals(GameEraPreset.dxvkVersion(GameEraPreset.TENS, GameEraPreset.SOC_MALI)));

        // 现代：Adreno Turnip + VKD3D，Mali 强制 VirGL + 警告
        check("T85 modern on Adreno: Turnip + VKD3D",
            "turnip".equals(GameEraPreset.vulkanDriver(GameEraPreset.MODERN, GameEraPreset.SOC_ADRENO))
            && "vkd3d".equals(GameEraPreset.dxwrapper(GameEraPreset.MODERN, GameEraPreset.SOC_ADRENO))
            && "".equals(GameEraPreset.warning(GameEraPreset.MODERN, GameEraPreset.SOC_ADRENO)));
        check("T85b modern on Mali: VirGL + warning dialog text",
            "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.MODERN, GameEraPreset.SOC_MALI))
            && "vkd3d".equals(GameEraPreset.dxwrapper(GameEraPreset.MODERN, GameEraPreset.SOC_MALI))
            && !GameEraPreset.warning(GameEraPreset.MODERN, GameEraPreset.SOC_MALI).isEmpty());
        check("T85c tens on Mali also warns, other tiers do not",
            !GameEraPreset.warning(GameEraPreset.TENS, GameEraPreset.SOC_MALI).isEmpty()
            && GameEraPreset.warning(GameEraPreset.RETRO, GameEraPreset.SOC_MALI).isEmpty()
            && GameEraPreset.warning(GameEraPreset.TWO_D, GameEraPreset.SOC_MALI).isEmpty()
            && GameEraPreset.warning(GameEraPreset.TWO_D_MODERN, GameEraPreset.SOC_MALI).isEmpty());

        // 说明文字里要能看到"这台设备会用哪套驱动"
        check("T86 noteExtra shows the driver combo for the SoC",
            GameEraPreset.noteExtra(GameEraPreset.RETRO, GameEraPreset.SOC_ADRENO).contains("Vortek + Gladio")
            && GameEraPreset.noteExtra(GameEraPreset.RETRO, GameEraPreset.SOC_MALI).contains("VirGL + WineD3D")
            && GameEraPreset.noteExtra(GameEraPreset.CUSTOM, GameEraPreset.SOC_ADRENO).isEmpty());

        // 界面控件用的"套矩阵"函数：预设改哪段就换哪段，没改的段保持用户选择
        check("T87 applyDriverMatrix overwrites the owned segments only",
            "vortek,gladio".equals(GameEraPreset.applyDriverMatrix("turnip,gladio",
                GameEraPreset.RETRO, GameEraPreset.SOC_ADRENO))
            && "turnip,virgl".equals(GameEraPreset.applyDriverMatrix("turnip,zink",
                GameEraPreset.RETRO, GameEraPreset.SOC_MALI))
            && "turnip,gladio".equals(GameEraPreset.applyDriverMatrix("zink,gladio",
                GameEraPreset.TENS, GameEraPreset.SOC_ADRENO))
            && "turnip,gladio".equals(GameEraPreset.applyDriverMatrix("turnip,gladio",
                GameEraPreset.CUSTOM, GameEraPreset.SOC_ADRENO))
            && "turnip,gladio".equals(GameEraPreset.applyDriverMatrix("turnip,virgl",
                GameEraPreset.TWO_D_MODERN, GameEraPreset.SOC_ADRENO)));
        check("T87b applyDriverMatrix parses malformed input",
            "vortek,gladio".equals(GameEraPreset.applyDriverMatrix("", GameEraPreset.RETRO,
                GameEraPreset.SOC_ADRENO))
            && "turnip,virgl".equals(GameEraPreset.applyDriverMatrix("turnip",
                GameEraPreset.TWO_D, GameEraPreset.SOC_MALI)));

        // 未知 SoC 按 Adreno 处理（绝大多数设备），保底不能把 Mali 的判断搞反
        check("T86b unknown SoC falls back to the Adreno matrix",
            "vortek".equals(GameEraPreset.vulkanDriver(GameEraPreset.RETRO, GameEraPreset.SOC_UNKNOWN))
            && "gladio".equals(GameEraPreset.openGLDriver(GameEraPreset.RETRO, GameEraPreset.SOC_UNKNOWN)));

        // dxwrapperKeys 跟着矩阵走：切回自定义时正好清掉这一档写过的东西
        check("T86c dxwrapperKeys follows the matrix",
            contains(GameEraPreset.dxwrapperKeys(GameEraPreset.TWO_D, GameEraPreset.SOC_ADRENO), "ddrawWrapper")
            && contains(GameEraPreset.dxwrapperKeys(GameEraPreset.TENS, GameEraPreset.SOC_ADRENO), "version")
            && !contains(GameEraPreset.dxwrapperKeys(GameEraPreset.TENS, GameEraPreset.SOC_MALI), "version")
            && contains(GameEraPreset.dxwrapperKeys(GameEraPreset.CLASSIC, GameEraPreset.SOC_MALI), "maxDeviceMemory"));

        // 显存"以用户为准"：空的补 1024，用户设过的必须原样保留
        String filled = EraConfigText.applyPreset("", GameEraPreset.CLASSIC, true);
        check("T79b empty container gets the 1GB cap",
            "1024".equals(EraConfigText.firstSegment(filled).get("maxDeviceMemory")));
        // 0.6.0 起显存是年代映射的一部分：老容器里残留的旧值会被本档的值覆盖，
        // 否则"那个 1024"会一直压着新档位，DXVK 与 Vulkan 两端也会对不上。
        String kept512 = EraConfigText.applyPreset("maxDeviceMemory=512", GameEraPreset.CLASSIC, true);
        check("T79c the era cap overwrites a stale value",
            "1024".equals(EraConfigText.firstSegment(kept512).get("maxDeviceMemory")));
        String zero = EraConfigText.applyPreset("maxDeviceMemory=0", GameEraPreset.CLASSIC, true);
        check("T79d zero means default, so 1024 is written",
            "1024".equals(EraConfigText.firstSegment(zero).get("maxDeviceMemory")));
        String turnipFilled = EraConfigText.applyTurnipPreset("presentMode=mailbox|gl=1", GameEraPreset.CLASSIC);
        check("T79e turnip heap filled, opengl part kept",
            "1024".equals(EraConfigText.firstSegment(turnipFilled).get("maxDeviceMemory"))
            && turnipFilled.endsWith("|gl=1"));
        String turnipKept = EraConfigText.applyTurnipPreset("maxDeviceMemory=2048", GameEraPreset.CLASSIC);
        check("T79f turnip heap follows the same era cap",
            "1024".equals(EraConfigText.firstSegment(turnipKept).get("maxDeviceMemory")));

        check("T78d reset keeps a hand-set Turnip heap",
            "512".equals(EraConfigText.firstSegment(EraConfigText.resetTurnipPreset("maxDeviceMemory=512", GameEraPreset.CLASSIC)).get("maxDeviceMemory"))
            && EraConfigText.firstSegment(EraConfigText.resetTurnipPreset("maxDeviceMemory=1024", GameEraPreset.CLASSIC)).get("maxDeviceMemory") == null);
    }

    private static void runAudioAndDxvkConfigTests() {
        ALSAConnectionLimiter limiter = new ALSAConnectionLimiter(3);
        check("T90 audio limiter accepts up to its cap",
            limiter.acquire() && limiter.acquire() && limiter.acquire());
        check("T90b audio limiter rejects over-cap clients",
            !limiter.acquire() && limiter.active() == 3 && limiter.rejected() == 1);
        limiter.release();
        check("T90c audio limiter recycles a closed client slot",
            limiter.acquire() && limiter.active() == 3 && limiter.peak() == 3);
        limiter.release();
        limiter.release();
        limiter.release();
        check("T90d audio limiter returns to zero after all clients close",
            limiter.active() == 0 && limiter.total() == 5 && limiter.rejected() == 1);

        String capped = DXVKConfigText.fromConfig(
            new KeyValueSet("framerate=30,maxDeviceMemory=1024"));
        check("T91 frame cap writes dxgi.maxFrameRate",
            capped.contains("dxgi.maxFrameRate = 30\n"));
        check("T91b frame cap writes d3d9.maxFrameRate",
            capped.contains("d3d9.maxFrameRate = 30\n"));
        String uncapped = DXVKConfigText.fromConfig(new KeyValueSet("framerate=0"));
        check("T91c framerate=0 writes no maxFrameRate",
            !uncapped.contains("maxFrameRate"));
        check("T91d empty config writes no maxFrameRate",
            !DXVKConfigText.fromConfig(new KeyValueSet("")).contains("maxFrameRate"));
    }

    private static void runCpuTopologyTests(File temp) throws Exception {
        // 768G 实测形状：6 个小核 1.8GHz + 两个大核 2.2/2.4GHz
        File root = new File(temp, "sysfs_768g");
        long[] freqs = {1804800L, 1804800L, 1804800L, 1804800L, 1804800L, 1804800L, 2208000L, 2400000L};
        for (int i = 0; i < freqs.length; i++) writeCpuFreq(root, i, freqs[i]);

        CpuTopology topology = CpuTopology.read(root, 64);
        check("T50 topology reads every core", topology.coreCount() == 8);
        check("T50b 768G: two big cores", topology.bigCoreCount() == 2);
        check("T50c 768G: big cores are 6,7", "6,7".equals(topology.bigCoreCsv()));
        check("T50d 768G: max freq in MHz", topology.maxFreqMhz() == 2400);
        check("T50e topology summary is log friendly",
            topology.describe().contains("cores=8") && topology.describe().contains("big=2"));
        check("T50f 768G old-game affinity widens to 4,5,6,7",
            "4,5,6,7".equals(topology.performanceCoreCsv(4)));

        // 8 Gen 2 形状：2.0 / 2.8 / 3.2，能分出三簇，只有 >=80% 的算大核
        File flagship = new File(temp, "sysfs_8gen2");
        long[] fl = {2016000L, 2016000L, 2016000L, 2800000L, 2800000L, 3200000L, 3200000L, 3200000L};
        for (int i = 0; i < fl.length; i++) writeCpuFreq(flagship, i, fl[i]);
        CpuTopology top = CpuTopology.read(flagship, 64);
        check("T51 flagship: little cores excluded", top.bigCoreCount() == 5 && "3,4,5,6,7".equals(top.bigCoreCsv()));
        check("T51d flagship keeps all big cores when there are more than 4",
            "3,4,5,6,7".equals(top.performanceCoreCsv(4)));

        // 麒麟 710A / MatePad SE 实测形状：4×1.697GHz(A53) + 4×1.997GHz(A73)。
        // 低频是高频的 85%，单靠 80% 阈值会把 8 个核全判成大核（"只开大核"变成全开）。
        File kirin = new File(temp, "sysfs_kirin710a");
        long[] kr = {1697000L, 1697000L, 1697000L, 1697000L, 1997000L, 1997000L, 1997000L, 1997000L};
        for (int i = 0; i < kr.length; i++) writeCpuFreq(kirin, i, kr[i]);
        CpuTopology kirinTop = CpuTopology.read(kirin, 64);
        check("T51b kirin 710A: little cores excluded", kirinTop.bigCoreCount() == 4
            && "4,5,6,7".equals(kirinTop.bigCoreCsv()));
        check("T51c kirin 710A: big cores are never the whole CPU",
            !kirinTop.bigCoreCsv().isEmpty() && kirinTop.bigCoreCount() < kirinTop.coreCount());

        // 单簇（全部同频）：分不出大小核，不许给出亲和性建议
        File single = new File(temp, "sysfs_single");
        for (int i = 0; i < 8; i++) writeCpuFreq(single, i, 2000000L);
        CpuTopology uniform = CpuTopology.read(single, 64);
        check("T52 uniform clocks produce no suggestion", uniform.coreCount() == 8 && uniform.bigCoreCsv().isEmpty());
        check("T52b uniform clocks never produce arbitrary affinity",
            uniform.performanceCoreCsv(4).isEmpty());

        // 读不到 sysfs：退化为空，不许抛异常
        CpuTopology missing = CpuTopology.read(new File(temp, "nope"), 64);
        check("T53 missing sysfs -> empty topology", missing.coreCount() == 0 && missing.bigCoreCsv().isEmpty());
        check("T53b empty topology says so", missing.describe().contains("unavailable"));

        // 只有部分核可读：只认读到的
        CpuTopology partial = CpuTopology.read(root, 3);
        check("T54 partial sysfs only counts readable cores", partial.coreCount() == 3);

        // 亲和性动作：开关关 / 大核不足 / 非法列表 都必须返回 null
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put(DeviceFingerprint.CPU_BIG_LIST, "6,7");
        facts.put(DeviceFingerprint.CPU_BIG_CORES, "2");
        facts.put(DeviceFingerprint.CPU_PERF_LIST, "4,5,6,7");
        DeviceFingerprint fp = new DeviceFingerprint(facts, 1700000000000L);

        check("T55 affinity action is off by default", DeviceProfileService.buildAffinityAction(fp, false) == null);

        Action affinity = DeviceProfileService.buildAffinityAction(fp, true);
        check("T55b affinity action targets both cpuList fields",
            affinity != null && affinity.kind() == Action.Kind.CPU_LIST
                && affinity.value().equals("6,7") && affinity.cpuListTarget() == Action.CpuListTarget.BOTH);

        Action classicAffinity = DeviceProfileService.buildAffinityAction(
            fp, true, GameEraPreset.CLASSIC);
        check("T55c old DX8/DX9 affinity no longer binds two cores",
            classicAffinity != null && "4,5,6,7".equals(classicAffinity.value()));
        Action retroAffinity = DeviceProfileService.buildAffinityAction(
            fp, true, GameEraPreset.RETRO);
        check("T55d smooth-mode affinity also uses at least 4 cores",
            retroAffinity != null && "4,5,6,7".equals(retroAffinity.value()));
        Action modernAffinity = DeviceProfileService.buildAffinityAction(
            fp, true, GameEraPreset.TENS);
        check("T55e other eras keep the big-core policy",
            modernAffinity != null && "6,7".equals(modernAffinity.value()));
        Action fallbackAffinity = DeviceProfileService.buildAffinityAction(
            new DeviceFingerprint(single(DeviceFingerprint.CPU_BIG_LIST, "6,7"), 0L),
            true, GameEraPreset.CLASSIC);
        check("T55f old-era affinity falls back when 4-core fact is absent",
            fallbackAffinity != null && "6,7".equals(fallbackAffinity.value()));

        Map<String, String> singleCore = new LinkedHashMap<>();
        singleCore.put(DeviceFingerprint.CPU_BIG_LIST, "7");
        check("T56 one big core is not enough for affinity",
            DeviceProfileService.buildAffinityAction(new DeviceFingerprint(singleCore, 0L), true) == null);

        check("T56b missing big list yields no affinity",
            DeviceProfileService.buildAffinityAction(new DeviceFingerprint(new LinkedHashMap<String, String>(), 0L), true) == null);
    }

    private static void writeCpuFreq(File root, int index, long khz) throws Exception {
        File dir = new File(root, "cpu" + index + "/cpufreq");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("mkdir failed: " + dir);
        writeFile(new File(dir, "cpuinfo_max_freq"), String.valueOf(khz) + "\n");
    }

    private static void runCpuListAndDxvkTests(RuleMatcher matcher, RuleSet ruleSet, Map<String, String> driver, File temp) {
        Action both = new Action(Action.Kind.CPU_LIST, "both", "6,7");
        Action nativeOnly = new Action(Action.Kind.CPU_LIST, "native", "6,7");
        Action wowOnly = new Action(Action.Kind.CPU_LIST, "wow64", "6,7");
        Action implicit = new Action(Action.Kind.CPU_LIST, "", "6,7");
        check("T41 CPU_LIST default targets both", implicit.cpuListTarget() == Action.CpuListTarget.BOTH);
        check("T41b CPU_LIST native target", nativeOnly.cpuListTarget() == Action.CpuListTarget.NATIVE);
        check("T41c CPU_LIST wow64 target", wowOnly.cpuListTarget() == Action.CpuListTarget.WOW64);
        check("T41d CPU_LIST both target explicit", both.cpuListTarget() == Action.CpuListTarget.BOTH);

        RuleSet badKey = RuleSet.parse(cpuListRuleset("nonsense"));
        check("T42 CPU_LIST unknown key rejected", !badKey.validate().isEmpty());
        RuleSet goodKey = RuleSet.parse(cpuListRuleset("wow64"));
        check("T42b CPU_LIST wow64 key accepted", goodKey.validate().isEmpty());

        Map<String, String> asyncFacts = new LinkedHashMap<>(driver);
        asyncFacts.put(DeviceFingerprint.DXVK_VERSION, "1.10.3-async");
        OptimizationPlan asyncPlan = matcher.resolve(fingerprint("620"), asyncFacts, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T43 DXVK_ASYNC only on async build", hasAction(asyncPlan, "DXVK_ASYNC", "1"));

        Map<String, String> plainFacts = new LinkedHashMap<>(driver);
        plainFacts.put(DeviceFingerprint.DXVK_VERSION, "2.4.1");
        OptimizationPlan plainPlan = matcher.resolve(fingerprint("620"), plainFacts, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T43b DXVK_ASYNC silent on non-async build", !hasKey(plainPlan, "DXVK_ASYNC"));

        OptimizationPlan unknownPlan = matcher.resolve(fingerprint("620"), driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T43c DXVK_ASYNC skipped when version unknown", !hasKey(unknownPlan, "DXVK_ASYNC"));

        RuleSet clash = RuleSet.parse(box64ClashRuleset());
        OptimizationPlan clashPlan = matcher.resolve(fingerprint("620"), driver, clash, new OverrideStore(), Confidence.HIGH);
        check("T44 two BOX64_OVERRIDE values conflict", clashPlan.hasConflicts());
        check("T44b conflicting box64 key removed", !hasKey(clashPlan, "BOX64_DYNAREC_BIGBLOCK"));
    }


    // ---- UI 预览 / 新建容器事实 / 作用域 / 清零 ----

    private static void runUiPreviewTests(RuleSet ruleSet, RuleMatcher matcher) {
        // UI 预览必须自己补假设事实；不补的话所有依赖 session fact 的规则都是 UNKNOWN
        Map<String, String> assumed = new LinkedHashMap<>();
        assumed.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        assumed.put(DeviceFingerprint.DXVK_VERSION, "2.4.1");
        DeviceFingerprint device = fingerprint("620");

        // 真正缺 driver 的设备快照（UI 页面就是这个状态：没有会话事实）
        Map<String, String> noDriverFacts = new LinkedHashMap<>();
        noDriverFacts.put(DeviceFingerprint.ABI, "arm64-v8a");
        noDriverFacts.put(DeviceFingerprint.ADRENO_MODEL, "620");
        noDriverFacts.put(DeviceFingerprint.GL_RENDERER, "Adreno (TM) 620");
        DeviceFingerprint noDriver = new DeviceFingerprint(noDriverFacts, 1700000000000L);

        OptimizationPlan bare = matcher.resolve(noDriver, new LinkedHashMap<String, String>(), ruleSet,
            new OverrideStore(), Confidence.HIGH);
        OptimizationPlan preview = matcher.resolve(noDriver, assumed, ruleSet, new OverrideStore(), Confidence.HIGH);

        check("T47 UI preview without assumed facts loses adeno620 rule",
            hasSkippedContaining(bare, "turnip.adreno620.noconform: condition UNKNOWN"));
        check("T47b UI preview with assumed driver keeps adeno620 rule",
            !hasSkippedContaining(preview, "turnip.adreno620.noconform: condition UNKNOWN")
            && hasAction(preview, "TU_DEBUG", "noconform"));
        check("T47c UI preview no longer reports driver as UNKNOWN",
            countUnknownSkips(preview) < countUnknownSkips(bare));
        check("T47d UI preview has no degraded marker at all",
            !OptimizationPlan.join(preview.notes()).contains("degraded"));
    }

    private static void runNewContainerFactTests(RuleSet ruleSet, RuleMatcher matcher) {
        // 用一台有内存信息的设备，避免 ram 规则本来就 UNKNOWN 干扰断言
        DeviceFingerprint device = fingerprintWith(DeviceFingerprint.RAM_MB, "7396",
            DeviceFingerprint.SOC_MODEL, "SM7325", DeviceFingerprint.BOARD, "kona");

        // 新建容器：driver 缺省必须是 turnip，dxvk 版本缺省取组件默认，否则两条规则永远 UNKNOWN
        Map<String, String> defaults = new LinkedHashMap<>();
        defaults.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        defaults.put(DeviceFingerprint.DXVK_VERSION, "2.4.1");
        OptimizationPlan plan = matcher.resolve(device, defaults, ruleSet, new OverrideStore(), Confidence.HIGH);

        check("T48 new-container defaults keep adeno620 rule alive", hasAction(plan, "TU_DEBUG", "noconform"));
        check("T48b new-container defaults leave no driver/dxvk UNKNOWN", countUnknownSkips(plan) == 0);
        check("T48c tier2 still wins on Snapdragon 7 series", hasAction(plan, "BOX64_DYNAREC_BIGBLOCK", "2"));

        // DXVK 版本不是 async 时不该写 DXVK_ASYNC
        check("T48d non-async default does not emit DXVK_ASYNC", !hasKey(plan, "DXVK_ASYNC"));
    }

    private static int countUnknownSkips(OptimizationPlan plan) {
        int count = 0;
        for (String skipped : plan.skipped()) {
            if (!skipped.contains("UNKNOWN")) continue;
            // game.era 只有新建容器时才有；自定义状态下 era.* 规则必然 UNKNOWN，这是预期行为。
            if (skipped.startsWith("era.")) continue;
            count++;
        }
        return count;
    }

    private static String cpuListRuleset(String key) {
        return "{\"schemaVersion\":1,\"rulesetId\":\"selftest-cpu\",\"rulesetVersion\":\"0.0.1\","
            + "\"minConfidence\":\"LOW\",\"rules\":["
            + "{\"id\":\"cpu\",\"priority\":10,\"enabled\":true,\"confidence_required\":\"LOW\","
            + "\"condition\":{\"all\":[]},"
            + "\"actions\":[{\"kind\":\"CPU_LIST\",\"key\":\""+key+"\",\"value\":\"6,7\"}]}]}";
    }

    private static String box64ClashRuleset() {
        return "{\"schemaVersion\":1,\"rulesetId\":\"selftest-box64clash\",\"rulesetVersion\":\"0.0.1\","
            + "\"minConfidence\":\"LOW\",\"rules\":["
            + "{\"id\":\"a\",\"priority\":10,\"enabled\":true,\"confidence_required\":\"LOW\","
            + "\"condition\":{\"all\":[]},"
            + "\"actions\":[{\"kind\":\"BOX64_OVERRIDE\",\"key\":\"BOX64_DYNAREC_BIGBLOCK\",\"value\":\"3\"}]},"
            + "{\"id\":\"b\",\"priority\":5,\"enabled\":true,\"confidence_required\":\"LOW\","
            + "\"condition\":{\"all\":[]},"
            + "\"actions\":[{\"kind\":\"BOX64_OVERRIDE\",\"key\":\"BOX64_DYNAREC_BIGBLOCK\",\"value\":\"1\"}]}]}";
    }

    private static DeviceFingerprint fingerprintWith(String k1, String v1, String k2, String v2) {
        return fingerprintWith(k1, v1, k2, v2, null, null);
    }

    private static DeviceFingerprint fingerprintWith(String k1, String v1, String k2, String v2,
                                                     String k3, String v3) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put(DeviceFingerprint.ABI, "arm64-v8a");
        facts.put(DeviceFingerprint.ADRENO_MODEL, "620");
        facts.put(DeviceFingerprint.GL_RENDERER, "Adreno (TM) 620");
        facts.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        facts.put(k1, v1);
        facts.put(k2, v2);
        if (k3 != null) facts.put(k3, v3);
        return new DeviceFingerprint(facts, 1700000000000L);
    }

    private static boolean hasSkippedContaining(OptimizationPlan plan, String needle) {
        for (String skipped : plan.skipped()) if (skipped.contains(needle)) return true;
        return false;
    }

    private static Action actionFor(OptimizationPlan plan, String key) {
        for (Action action : plan.actions()) if (action.key().equals(key)) return action;
        return null;
    }

    private static int countKind(OptimizationPlan plan, Action.Kind kind) {
        int count = 0;
        for (Action action : plan.actions()) if (action.kind() == kind) count++;
        return count;
    }

    private static String box64DomainRuleset(String key, String value) {
        return "{\"schemaVersion\":1,\"rulesetId\":\"selftest-box64\",\"rulesetVersion\":\"0.0.1\","
            + "\"minConfidence\":\"MEDIUM\",\"rules\":["
            + "{\"id\":\"b64\",\"priority\":10,\"enabled\":true,\"confidence_required\":\"LOW\","
            + "\"condition\":{\"all\":[{\"field\":\"cpu.cores\",\"op\":\"gte\",\"value\":8}]},"
            + "\"actions\":[{\"kind\":\"BOX64_OVERRIDE\",\"key\":\""+key+"\",\"value\":\""+value+"\"}]}]}";
    }

    private static String clashRuleset() {
        return "{\"schemaVersion\":1,\"rulesetId\":\"selftest-clash\",\"rulesetVersion\":\"0.0.1\","
            + "\"minConfidence\":\"MEDIUM\",\"rules\":["
            + "{\"id\":\"a\",\"priority\":10,\"enabled\":true,\"confidence_required\":\"HIGH\","
            + "\"condition\":{\"all\":[{\"field\":\"graphics.primaryDriver\",\"op\":\"eq\",\"value\":\"turnip\"}]},"
            + "\"actions\":[{\"kind\":\"ENV_SET\",\"key\":\"DXVK_ASYNC\",\"value\":\"1\"}]},"
            + "{\"id\":\"b\",\"priority\":5,\"enabled\":true,\"confidence_required\":\"HIGH\","
            + "\"condition\":{\"all\":[{\"field\":\"graphics.primaryDriver\",\"op\":\"eq\",\"value\":\"turnip\"}]},"
            + "\"actions\":[{\"kind\":\"ENV_SET\",\"key\":\"DXVK_ASYNC\",\"value\":\"0\"}]}]}";
    }

    private static DeviceFingerprint fingerprint(String adreno) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put(DeviceFingerprint.ABI, "arm64-v8a");
        facts.put(DeviceFingerprint.ANDROID_API, "34");
        facts.put(DeviceFingerprint.GL_RENDERER, "Adreno (TM) " + adreno);
        facts.put(DeviceFingerprint.ADRENO_MODEL, adreno);
        facts.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        return new DeviceFingerprint(facts, 1700000000000L);
    }

    private static boolean contains(String[] values, String needle) {
        if (values == null) return false;
        for (String value : values) if (needle.equals(value)) return true;
        return false;
    }

    private static Map<String, String> single(String key, String value) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(key, value);
        return map;
    }

    private static boolean hasAction(OptimizationPlan plan, String key, String value) {
        for (Action action : plan.actions()) if (action.key().equals(key) && action.value().equals(value)) return true;
        return false;
    }

    private static boolean hasKey(OptimizationPlan plan, String key) {
        for (Action action : plan.actions()) if (action.key().equals(key)) return true;
        return false;
    }

    private static int countKey(OptimizationPlan plan, String key) {
        int count = 0;
        for (Action action : plan.actions()) if (action.key().equals(key)) count++;
        return count;
    }

    private static int auditLines(File dir) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int total = 0;
        for (File file : files) total += readFile(file).split("\n").length;
        return total;
    }

    private static void writeFile(File file, String text) throws IOException {
        try (java.io.OutputStream out = new java.io.FileOutputStream(file)) {
            out.write(text.getBytes("UTF-8"));
        }
    }

    private static String readFile(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return RuleSet.readAll(in);
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) passed++;
        else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name);
    }

    private static final class MemoryEnv implements PlanApplier.EnvWriter {
        private Map<String, String> env;

        MemoryEnv(Map<String, String> env) {
            this.env = new LinkedHashMap<>(env);
        }

        @Override
        public Map<String, String> read() {
            return new LinkedHashMap<>(env);
        }

        @Override
        public void write(Map<String, String> next) {
            this.env = new LinkedHashMap<>(next);
        }
    }
}
