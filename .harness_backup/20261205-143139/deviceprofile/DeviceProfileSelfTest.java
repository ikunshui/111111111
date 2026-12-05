package com.winlator.deviceprofile;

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
        String rulesJson = readFile(new File(args[0]));
        File temp = Files.createTempDirectory("deviceprofile").toFile();

        RuleSet ruleSet = RuleSet.parse(rulesJson);
        check("T1 ruleset validates without errors: " + ruleSet.validate(), ruleSet.validate().isEmpty());
        check("T1b schemaVersion=1", ruleSet.schemaVersion() == 1);
        check("T1c rule count>=3", ruleSet.rules().size() >= 3);

        DeviceFingerprint adreno730 = fingerprint("730");
        DeviceFingerprint adreno720 = fingerprint("720");
        DeviceFingerprint unknown = new DeviceFingerprint(single(DeviceFingerprint.PRIMARY_DRIVER, "turnip"), 0L);

        RuleMatcher matcher = new RuleMatcher();
        Map<String, String> driver = single(DeviceFingerprint.PRIMARY_DRIVER, "turnip");

        OptimizationPlan plan730 = matcher.resolve(adreno730, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T2 730 -> sysmem", hasAction(plan730, "TU_DEBUG", "sysmem"));
        check("T2b 730 -> no gmem", !hasAction(plan730, "TU_DEBUG", "gmem"));
        check("T2c 730 -> deck_emu", hasAction(plan730, "TU_DEBUG", "deck_emu"));
        check("T2d 730 no conflicts", !plan730.hasConflicts());

        OptimizationPlan plan720 = matcher.resolve(adreno720, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T3 720 -> gmem", hasAction(plan720, "TU_DEBUG", "gmem"));
        check("T3b 720 -> no sysmem", !hasAction(plan720, "TU_DEBUG", "sysmem"));

        OptimizationPlan planUnknown = matcher.resolve(unknown, ruleSet, new OverrideStore());
        check("T4 unknown GPU -> deck_emu present, no memmode", hasAction(planUnknown, "TU_DEBUG", "deck_emu")
            && !hasAction(planUnknown, "TU_DEBUG", "sysmem") && !hasAction(planUnknown, "TU_DEBUG", "gmem"));
        check("T4b unknown GPU -> deck_emu present", hasAction(planUnknown, "TU_DEBUG", "deck_emu"));
        check("T4c unknown GPU -> memmode rules skipped", !planUnknown.skipped().isEmpty());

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
        check("T8c env merged in order", env.read().get("TU_DEBUG").equals("noconform,sysmem,deck_emu"));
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
        bigDevice.put(DeviceFingerprint.RAM_MB, "12288");
        bigDevice.put(DeviceFingerprint.PRIMARY_DRIVER, "turnip");
        DeviceFingerprint big = new DeviceFingerprint(bigDevice, 0L);
        OptimizationPlan bigPlan = matcher.resolve(big, driver, ruleSet, new OverrideStore(), Confidence.HIGH);
        check("T14 box64 forward rule hits", hasAction(bigPlan, "BOX64_DYNAREC_FORWARD", "512"));
        check("T14b container preset rule hits", hasAction(bigPlan, "box64Preset", "performance"));
        check("T14c disabled rules stay silent", !hasKey(bigPlan, "BOX64_DYNAREC_STRONGMEM") && !hasKey(bigPlan, "cpuList"));

        DeviceFingerprint roundTrip = DeviceFingerprint.fromJson(adreno730.toJson());
        check("T12 fingerprint json round-trip", roundTrip.get(DeviceFingerprint.ADRENO_MODEL).equals("730"));

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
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

    private static int auditLines(File dir) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int total = 0;
        for (File file : files) total += readFile(file).split("\n").length;
        return total;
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
