package com.winlator.deviceprofile;

import java.io.File;
import java.io.InputStream;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 1.3 年代预设 / CPU 亲和性 / 唯一 Box64 规则的纯 Java 自检。
 * 不依赖 JUnit / Android，可直接：
 *
 *   javac -d /tmp/classes <pure-java files>
 *   java -cp /tmp/classes com.winlator.deviceprofile.DeviceProfileSelfTest \
 *        app/src/main/assets/deviceprofile/rules.json
 */
public final class DeviceProfileSelfTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("FAIL: usage: DeviceProfileSelfTest <rules.json>");
            System.exit(2);
        }
        // 统一入口：先跑全厂商 GPU/CPU 矩阵，再跑预设与亲和性。
        int matrixFailed = SocMatrixSelfTest.runSuite();
        passed += SocMatrixSelfTest.passedCount();
        failed += matrixFailed;
        String rulesJson = readFile(new File(args[0]));
        testRules(rulesJson);
        testEraMatrix();
        testEraConfigText();
        testCpuTopology();

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void testRules(String rulesJson) {
        RuleSet set = RuleSet.parse(rulesJson);
        check("ruleset validates", set.validate().isEmpty());
        check("ruleset is 1.3.0", "1.3.0".equals(set.rulesetVersion()));
        check("ruleset has exactly 4 rules", set.rules().size() == 4);

        int tierRules = 0;
        for (Rule rule : set.rules()) {
            if (!rule.id().startsWith("cpu.tier.")) continue;
            tierRules++;
            check(rule.id() + " is exclusive", "cpu.tier".equals(rule.exclusiveGroup()));
            Map<String, String> own = new HashMap<>();
            own.put(DeviceFingerprint.CPU_TIER, rule.id().substring("cpu.tier.".length()));
            check(rule.id() + " matches its single tier",
                rule.condition().test(own) == Condition.Match.TRUE);
        }
        check("exactly three CPU tier rules", tierRules == 3);

        for (String tier : new String[]{SocMatrix.TIER_T1, SocMatrix.TIER_T2, SocMatrix.TIER_T3}) {
            Map<String, String> facts = new HashMap<>();
            facts.put(DeviceFingerprint.ABI, "arm64-v8a");
            facts.put(DeviceFingerprint.GL_RENDERER, "Adreno (TM) 740");
            facts.put(DeviceFingerprint.CPU_TIER, tier);
            OptimizationPlan plan = new RuleMatcher().resolve(
                new DeviceFingerprint(facts, 0L), set, new OverrideStore());
            check(tier + " has no conflicts", !plan.hasConflicts());
            check(tier + " emits exactly one set", assertBox64(plan, tier));
        }
    }

    private static boolean assertBox64(OptimizationPlan plan, String tier) {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("BOX64_DYNAREC_BIGBLOCK", "t1".equals(tier) ? "3" : "t2".equals(tier) ? "2" : "1");
        expected.put("BOX64_DYNAREC_FORWARD", "t1".equals(tier) ? "1024" : "t2".equals(tier) ? "512" : "128");
        expected.put("BOX64_DYNAREC_CALLRET", "t3".equals(tier) ? "0" : "1");
        // 所有档位统一加 STRONGMEM=1：T1 原来是 0，x86 游戏会因过激的内存访问直接 c0000005。
        expected.put("BOX64_DYNAREC_STRONGMEM", "1");
        if ("t3".equals(tier)) expected.put("BOX64_DYNAREC_X87DOUBLE", "1");

        int box64Actions = 0;
        for (Action action : plan.actions()) {
            if (action.kind() != Action.Kind.BOX64_OVERRIDE) continue;
            box64Actions++;
            if (!expected.containsKey(action.key())) return false;
            if (!expected.get(action.key()).equals(action.value())) return false;
        }
        if (box64Actions != expected.size()) return false;
        // T1/T2 不额外下发 X87DOUBLE，避免骁龙专属压低/抬高参数。
        return "t3".equals(tier) || !hasKey(plan.actions(), "BOX64_DYNAREC_X87DOUBLE");
    }

    private static void testEraMatrix() {
        check("three presets plus custom", GameEraPreset.IDS.length == 3
            && GameEraPreset.OLD_3D.equals(GameEraPreset.IDS[0])
            && GameEraPreset.ANY_2D.equals(GameEraPreset.IDS[1])
            && GameEraPreset.NEW_3D.equals(GameEraPreset.IDS[2])
            && GameEraPreset.CUSTOM.isEmpty());
        check("old IDs map to the three presets",
            GameEraPreset.OLD_3D.equals(GameEraPreset.normalize("dx7"))
                && GameEraPreset.OLD_3D.equals(GameEraPreset.normalize("dx8"))
                && GameEraPreset.OLD_3D.equals(GameEraPreset.normalize("dx9"))
                && GameEraPreset.ANY_2D.equals(GameEraPreset.normalize("2d-new"))
                && GameEraPreset.NEW_3D.equals(GameEraPreset.normalize("dx10"))
                && GameEraPreset.NEW_3D.equals(GameEraPreset.normalize("dx11"))
                && GameEraPreset.NEW_3D.equals(GameEraPreset.normalize("dx12"))
                && GameEraPreset.NEW_3D.equals(GameEraPreset.normalize("modern"))
                && GameEraPreset.CUSTOM.equals(GameEraPreset.normalize("wat")));
        check("D8VK preset default is off", !GameEraPreset.DEFAULT_D8VK_ENABLED);
        check("Windows without XP",
            "win7".equals(GameEraPreset.winVersion(GameEraPreset.OLD_3D))
                && "win7".equals(GameEraPreset.winVersion(GameEraPreset.ANY_2D))
                && "win10".equals(GameEraPreset.winVersion(GameEraPreset.NEW_3D))
                && GameEraPreset.winVersion(GameEraPreset.CUSTOM).isEmpty());
        check("no forced old resolutions",
            GameEraPreset.screenSize(GameEraPreset.OLD_3D).isEmpty()
                && GameEraPreset.screenSize(GameEraPreset.ANY_2D).isEmpty()
                && GameEraPreset.screenSize(GameEraPreset.NEW_3D).isEmpty());

        String adreno = GameEraPreset.SOC_ADRENO;
        String safe = GameEraPreset.SOC_NON_ADRENO;
        check("old 3D Adreno stack",
            "vortek".equals(GameEraPreset.vulkanDriver(GameEraPreset.OLD_3D, adreno))
                && "gladio".equals(GameEraPreset.openGLDriver(GameEraPreset.OLD_3D, adreno))
                && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.OLD_3D, adreno))
                && "1.10.3".equals(GameEraPreset.dxvkVersion(GameEraPreset.OLD_3D, adreno)));
        check("old 3D non-Adreno safe stack",
            GameEraPreset.vulkanDriver(GameEraPreset.OLD_3D, safe).isEmpty()
                && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.OLD_3D, safe))
                && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.OLD_3D, safe))
                && GameEraPreset.dxvkVersion(GameEraPreset.OLD_3D, safe).isEmpty());
        check("2D Adreno stack",
            "vortek".equals(GameEraPreset.vulkanDriver(GameEraPreset.ANY_2D, adreno))
                && "gladio".equals(GameEraPreset.openGLDriver(GameEraPreset.ANY_2D, adreno))
                && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.ANY_2D, adreno))
                && "cnc-ddraw".equals(GameEraPreset.ddrawWrapper(GameEraPreset.ANY_2D, adreno))
                && GameEraPreset.dxvkVersion(GameEraPreset.ANY_2D, adreno).isEmpty());
        check("2D non-Adreno safe stack",
            GameEraPreset.vulkanDriver(GameEraPreset.ANY_2D, safe).isEmpty()
                && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.ANY_2D, safe))
                && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.ANY_2D, safe))
                && "cnc-ddraw".equals(GameEraPreset.ddrawWrapper(GameEraPreset.ANY_2D, safe)));
        check("new 3D Adreno stack",
            "turnip".equals(GameEraPreset.vulkanDriver(GameEraPreset.NEW_3D, adreno))
                && GameEraPreset.openGLDriver(GameEraPreset.NEW_3D, adreno).isEmpty()
                && "dxvk".equals(GameEraPreset.dxwrapper(GameEraPreset.NEW_3D, adreno))
                && "2.3.1".equals(GameEraPreset.dxvkVersion(GameEraPreset.NEW_3D, adreno)));
        check("new 3D non-Adreno safe stack",
            GameEraPreset.vulkanDriver(GameEraPreset.NEW_3D, safe).isEmpty()
                && "virgl".equals(GameEraPreset.openGLDriver(GameEraPreset.NEW_3D, safe))
                && "wined3d".equals(GameEraPreset.dxwrapper(GameEraPreset.NEW_3D, safe))
                && GameEraPreset.dxvkVersion(GameEraPreset.NEW_3D, safe).isEmpty());

        check("old 3D Adreno env exact", envIs(GameEraPreset.OLD_3D, adreno,
            "mesa_glthread=false", "MESA_EXTENSION_MAX_YEAR=2003", "TU_DEBUG=noconform"));
        check("old 3D non-Adreno env exact", envIs(GameEraPreset.OLD_3D, safe,
            "mesa_glthread=false", "MESA_EXTENSION_MAX_YEAR=2003"));
        check("2D Adreno env exact", envIs(GameEraPreset.ANY_2D, adreno,
            "mesa_glthread=false", "RENPY_LESS_MEMORY=1", "RENPY_GL_VSYNC=0",
            "RENPY_DISABLE_JOYSTICK=1", "TU_DEBUG=noconform"));
        check("2D non-Adreno env exact", envIs(GameEraPreset.ANY_2D, safe,
            "mesa_glthread=false", "RENPY_LESS_MEMORY=1", "RENPY_GL_VSYNC=0",
            "RENPY_DISABLE_JOYSTICK=1"));
        check("new 3D Adreno env exact", envIs(GameEraPreset.NEW_3D, adreno,
            "TU_DEBUG=noconform"));
        check("new 3D non-Adreno injects no Turnip env",
            GameEraPreset.envVars(GameEraPreset.NEW_3D, safe).isEmpty());

        check("old 3D / 2D use 1GB, new 3D has no forced cap",
            GameEraPreset.maxDeviceMemoryMb(GameEraPreset.OLD_3D) == 1024
                && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.ANY_2D) == 1024
                && GameEraPreset.maxDeviceMemoryMb(GameEraPreset.NEW_3D) == 0
                && !GameEraPreset.wantsVideoMemoryCap(GameEraPreset.NEW_3D));

        Map<String, String> oldCfg =
            GameEraPreset.dxwrapperConfig(GameEraPreset.OLD_3D, false, adreno, 0);
        check("old 3D DXVK version is stored for manual DXVK switch", "1.10.3".equals(oldCfg.get("version")));
        check("old 3D reports 1GB through both DXVK and WineD3D",
            "1024".equals(oldCfg.get("maxDeviceMemory")) && "1024".equals(oldCfg.get("VideoMemorySize")));
        Map<String, String> newCfg =
            GameEraPreset.dxwrapperConfig(GameEraPreset.NEW_3D, false, adreno, 0);
        check("new 3D has DXVK 2.3.1 and no forced memory",
            "2.3.1".equals(newCfg.get("version"))
                && !newCfg.containsKey("maxDeviceMemory")
                && !newCfg.containsKey("VideoMemorySize"));
        check("2D owns cnc-ddraw",
            "cnc-ddraw".equals(GameEraPreset.dxwrapperConfig(
                GameEraPreset.ANY_2D, false, adreno, 0).get("ddrawWrapper")));
        check("30 fps only through DXVK config and old 3D checkbox",
            "30".equals(GameEraPreset.dxwrapperConfig(GameEraPreset.OLD_3D, true, adreno, 0)
                .get("framerate"))
                && !GameEraPreset.dxwrapperConfig(GameEraPreset.ANY_2D, true, adreno, 0)
                    .containsKey("framerate")
                && !GameEraPreset.dxwrapperConfig(GameEraPreset.NEW_3D, true, adreno, 0)
                    .containsKey("framerate"));

        check("unknown device falls back to non-Adreno",
            GameEraPreset.SOC_NON_ADRENO.equals(
                GameEraPreset.socFamily("", "", 0, ""))
                && "virgl".equals(GameEraPreset.openGLDriver(
                    GameEraPreset.OLD_3D, GameEraPreset.socFamily("", "", 0, ""))));
        check("Adreno/non-Adreno driver matrix keeps new 3D user OpenGL",
            "vortek,gladio".equals(GameEraPreset.applyDriverMatrix(
                "turnip,gladio", GameEraPreset.OLD_3D, adreno))
                && "turnip,virgl".equals(GameEraPreset.applyDriverMatrix(
                    "turnip,zink", GameEraPreset.ANY_2D, safe))
                && "turnip,gladio".equals(GameEraPreset.applyDriverMatrix(
                    "turnip,gladio", GameEraPreset.NEW_3D, adreno))
                && "turnip,virgl".equals(GameEraPreset.applyDriverMatrix(
                    "turnip,virgl", GameEraPreset.NEW_3D, safe)));
        check("preset notes reflect unique stacks",
            GameEraPreset.noteExtra(GameEraPreset.OLD_3D, adreno)
                .contains("Vortek + Gladio + WineD3D")
                && GameEraPreset.noteExtra(GameEraPreset.ANY_2D, safe)
                .contains("VirGL + WineD3D")
                && GameEraPreset.noteExtra(GameEraPreset.NEW_3D, adreno)
                .contains("Turnip + DXVK")
                && GameEraPreset.noteExtra(GameEraPreset.CUSTOM, adreno).isEmpty());
    }

    private static void testEraConfigText() {
        String stale = "mesa_glthread=true TU_DEBUG=sysmem TU_OVERRIDE_HEAP_SIZE=1024 "
            + "RENPY_LESS_MEMORY=0 ZINK_DEBUG=compact USER_KEEP=1";
        Map<String, String> env = EraConfigText.parseEnv(
            EraConfigText.applyEnv(stale, GameEraPreset.OLD_3D, GameEraPreset.SOC_ADRENO));
        check("epoch env clears previous preset keys",
            "false".equals(env.get("mesa_glthread"))
                && "2003".equals(env.get("MESA_EXTENSION_MAX_YEAR"))
                && "noconform".equals(env.get("TU_DEBUG"))
                && env.get("TU_OVERRIDE_HEAP_SIZE") == null
                && env.get("RENPY_LESS_MEMORY") == null
                && env.get("ZINK_DEBUG") == null
                && "1".equals(env.get("USER_KEEP")));
        Map<String, String> nonAdreno = EraConfigText.parseEnv(
            EraConfigText.applyEnv("TU_DEBUG=noconform", GameEraPreset.NEW_3D,
                GameEraPreset.SOC_NON_ADRENO));
        check("non-Adreno new 3D removes stale TU_DEBUG",
            !nonAdreno.containsKey("TU_DEBUG"));

        String raw = "version=2.3.1,maxDeviceMemory=1024,ddrawWrapper=cnc-ddraw,"
            + "VideoMemorySize=1024,USER=1|vkd3d=2.14.1";
        String applied = EraConfigText.applyPreset(raw, GameEraPreset.OLD_3D, false,
            GameEraPreset.SOC_ADRENO);
        Map<String, String> first = EraConfigText.firstSegment(applied);
        check("old 3D replaces stale wrapper keys with unique values",
            "1.10.3".equals(first.get("version"))
                && "1024".equals(first.get("maxDeviceMemory"))
                && "1024".equals(first.get("VideoMemorySize"))
                && first.get("ddrawWrapper") == null
                && "1".equals(first.get("USER"))
                && applied.endsWith("|vkd3d=2.14.1"));

        String newApplied = EraConfigText.applyPreset(raw, GameEraPreset.NEW_3D, false,
            GameEraPreset.SOC_ADRENO);
        Map<String, String> newFirst = EraConfigText.firstSegment(newApplied);
        check("new 3D removes old cap/ddraw but keeps DXVK 2.3.1",
            "2.3.1".equals(newFirst.get("version"))
                && newFirst.get("maxDeviceMemory") == null
                && newFirst.get("VideoMemorySize") == null
                && newFirst.get("ddrawWrapper") == null);

        String turnipNew = EraConfigText.applyTurnipPreset(
            "maxDeviceMemory=1024|opengl=1", GameEraPreset.NEW_3D, GameEraPreset.SOC_ADRENO, 0);
        check("new 3D clears previous Vortek memory cap",
            EraConfigText.firstSegment(turnipNew).get("maxDeviceMemory") == null
                && turnipNew.endsWith("|opengl=1"));
        String turnipOld = EraConfigText.applyTurnipPreset("", GameEraPreset.OLD_3D,
            GameEraPreset.SOC_ADRENO, 0);
        check("old 3D Adreno writes Vortek 1GB",
            "1024".equals(EraConfigText.firstSegment(turnipOld).get("maxDeviceMemory")));
    }

    private static void testCpuTopology() throws Exception {
        File temp = Files.createTempDirectory("deviceprofile13").toFile();
        try {
            File r2 = new File(temp, "cpu2");
            writeCpu(r2, new long[]{1800000L, 2400000L}, new int[]{400, 1024});
            CpuTopology t2 = CpuTopology.read(r2, 64);
            check("2 cores: all cores", "0,1".equals(t2.affinityCoreCsv()));

            File r4 = new File(temp, "cpu4");
            writeCpu(r4, new long[]{1800000L, 1800000L, 2400000L, 2400000L},
                new int[]{400, 400, 1024, 1024});
            check("4 cores: all cores", "0,1,2,3".equals(CpuTopology.read(r4, 64).affinityCoreCsv()));

            File r6 = new File(temp, "cpu6");
            writeCpu(r6, new long[]{1800000L, 1800000L, 1800000L, 1800000L, 2400000L, 2400000L},
                new int[]{400, 400, 400, 400, 1024, 1024});
            check("6 cores: 2 top + 2 next", "2,3,4,5".equals(
                CpuTopology.read(r6, 64).affinityCoreCsv()));

            File r8 = new File(temp, "cpu8");
            writeCpu(r8, new long[]{2000000L, 2000000L, 2000000L, 2000000L, 2000000L,
                    2800000L, 2800000L, 3200000L},
                new int[]{350, 350, 350, 350, 350, 800, 800, 1024});
            CpuTopology t8 = CpuTopology.read(r8, 64);
            check("8 cores: top cluster then next", "4,5,6,7".equals(t8.affinityCoreCsv()));

            File r8p = new File(temp, "cpu8p");
            writeCpu(r8p, new long[]{2000000L, 2000000L, 2000000L, 2800000L, 2800000L,
                    3200000L, 3200000L, 3200000L},
                new int[]{350, 350, 350, 800, 800, 1024, 1024, 1024});
            check("8 cores: big top cluster is not capped at 2", "4,5,6,7".equals(
                CpuTopology.read(r8p, 64).affinityCoreCsv()));

            File rh = new File(temp, "cpuh");
            writeCpu(rh, new long[]{2400000L, 2400000L, 2400000L, 2400000L,
                    2400000L, 2400000L, 2400000L, 2400000L},
                new int[]{1024, 1024, 1024, 1024, 1024, 1024, 1024, 1024});
            check("homogeneous 8 cores: all", "0,1,2,3,4,5,6,7".equals(
                CpuTopology.read(rh, 64).affinityCoreCsv()));

            File rl = new File(temp, "cpul");
            writeCpu(rl, new long[]{1700000L, 1700000L, 1700000L, 1700000L,
                    1700000L, 1700000L, 1700000L, 1700000L},
                new int[]{400, 400, 400, 400, 400, 400, 400, 400});
            CpuTopology little = CpuTopology.read(rl, 64);
            check("pure little cores: first 4 and warning",
                "0,1,2,3".equals(little.affinityCoreCsv())
                    && little.isLowPerformance()
                    && CpuTopology.LOW_PERF_WARNING.equals(little.lowPerformanceWarning()));

            File r768 = new File(temp, "cpu768");
            writeCpu(r768, new long[]{1800000L, 1800000L, 1800000L, 1800000L,
                    1800000L, 1800000L, 2200000L, 2400000L}, null);
            check("frequency-only fallback still selects 4,5,6,7", "4,5,6,7".equals(
                CpuTopology.read(r768, 64).affinityCoreCsv()));

            // 目录存在但主频读不到 = 检测失败，仍要全核且不 WARN。
            File ru = new File(temp, "cpuunknown");
            for (int i = 0; i < 8; i++) new File(ru, "cpu" + i + "/cpufreq").mkdirs();
            CpuTopology unknown = CpuTopology.read(ru, 64);
            check("unreadable frequency falls back to all cores",
                "0,1,2,3,4,5,6,7".equals(unknown.affinityCoreCsv())
                    && !unknown.isLowPerformance());

            CpuTopology missing = CpuTopology.read(new File(temp, "does-not-exist"), 64);
            check("missing topology does not invent cores",
                missing.coreCount() == 0 && missing.affinityCoreCsv().isEmpty());

            Action affinity = new Action(Action.Kind.CPU_LIST, "both", "4,5,6,7");
            check("native and WoW64 use the same list", affinity.cpuListTarget()
                == Action.CpuListTarget.BOTH && "4,5,6,7".equals(affinity.value()));
            check("CPU list validator rejects out-of-range shape",
                !RuleSet.isValidCpuList("") && !RuleSet.isValidCpuList("4,,5"));
        }
        finally {
            deleteRecursively(temp);
        }
    }

    private static boolean envIs(String era, String route, String... expected) {
        Map<String, String> env = GameEraPreset.envVars(era, route);
        if (env.size() != expected.length) return false;
        for (String pair : expected) {
            int at = pair.indexOf('=');
            if (!pair.substring(at + 1).equals(env.get(pair.substring(0, at)))) return false;
        }
        return true;
    }

    private static boolean hasKey(Iterable<Action> actions, String key) {
        for (Action action : actions) if (key.equals(action.key())) return true;
        return false;
    }

    private static void writeCpu(File root, long[] freqs, int[] caps) throws Exception {
        for (int i = 0; i < freqs.length; i++) {
            File dir = new File(root, "cpu" + i + "/cpufreq");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("mkdir failed");
            Files.write(new File(dir, "cpuinfo_max_freq").toPath(),
                String.valueOf(freqs[i]).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (caps != null && i < caps.length && caps[i] > 0) {
                File cpu = new File(root, "cpu" + i);
                Files.write(new File(cpu, "cpu_capacity").toPath(),
                    String.valueOf(caps[i]).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }

    private static String readFile(File file) throws Exception {
        try (InputStream in = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        }
        else {
            failed++;
            System.out.println("!!!! FAIL: " + name + " !!!!");
        }
    }
}
