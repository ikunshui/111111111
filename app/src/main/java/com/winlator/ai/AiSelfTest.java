package com.winlator.ai;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Java self-tests (no Android/JUnit). Example:
 *   javac -d /tmp/ai-classes app/src/main/java/com/winlator/ai/*.java
 *   java -cp /tmp/ai-classes com.winlator.ai.AiSelfTest
 */
public final class AiSelfTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        testPromptTemplate();
        testSanitizer();
        testParserAndWhitelist();
        testWhitelistApplication();
        testRuleEngine();
        testCoordinatorFallbacks();
        testBackupAndHistory();
        testBubblePersistence();
        testLocalConfig();
        testLogMonitor();
        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void testPromptTemplate() {
        String system = AiPromptBuilder.systemPrompt();
        check("prompt exists", system != null && system.length() > 200);
        check("prompt contains strict schema", system.contains("\"diagnosis\"") && system.contains("\"confidence\"") && system.contains("\"changes\""));
        check("prompt declares whitelist", system.contains("graphicsDriver") && system.contains("BOX64_DYNAREC_FORWARD") && system.contains("env.set:"));
        check("prompt states what not to output", system.contains("不许输出") && system.contains("shell 命令"));
        check("prompt avoids forbidden terminology", !system.contains("越权"));
        AiConfigSnapshot snapshot = snapshot();
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("gpu.route", "adreno");
        String user = AiPromptBuilder.userPrompt("启动游戏时闪退", snapshot, facts, "FATAL c0000005", true);
        check("user prompt includes config", user.contains("graphicsDriver") && user.contains("env"));
        check("user prompt includes fingerprint", user.contains("gpu.route"));
        check("user prompt includes freshness", user.contains("true"));
    }

    private static void testLocalConfig() {
        long gb = 1024L * 1024L * 1024L;
        long mb = 1024L * 1024L;
        check("3B auto uses mmap under memory pressure",
            AiLocalConfig.resolveUseMmap(AiLocalConfig.LOAD_AUTO, 1840L * mb, 7396L * mb, 1641L * mb));
        check("1.5B auto loads into RAM with headroom",
            !AiLocalConfig.resolveUseMmap(AiLocalConfig.LOAD_AUTO, 940L * mb, 7396L * mb, 2236L * mb));
        check("3B auto loads into RAM with lots of free memory",
            !AiLocalConfig.resolveUseMmap(AiLocalConfig.LOAD_AUTO, 1840L * mb, 12L * gb, 8L * gb));
        check("explicit mmap wins", AiLocalConfig.resolveUseMmap(AiLocalConfig.LOAD_MMAP, 1L, 1L, 1L));
        check("explicit RAM wins", !AiLocalConfig.resolveUseMmap(AiLocalConfig.LOAD_RAM, 1L, 1L, 1L));
        check("unknown memory falls back to mmap",
            AiLocalConfig.resolveUseMmap(AiLocalConfig.LOAD_AUTO, 1840L * mb, -1L, -1L));
        check("auto threads use four on an 8-core phone",
            AiLocalConfig.resolveThreads(0, 8) == 4);
        check("requested threads are honored",
            AiLocalConfig.resolveThreads(6, 8) == 6);
        check("requested threads are capped by cores",
            AiLocalConfig.resolveThreads(8, 4) == 4);
        check("invalid context is clamped",
            new AiLocalConfig(AiLocalConfig.LOAD_AUTO, 0, 1, 99999, 3f).contextSize == 512
                && new AiLocalConfig(AiLocalConfig.LOAD_AUTO, 0, 1, 99999, 3f).temperature == 1f);
    }

    private static void testLogMonitor() {
        try {
            AiLogMonitor.start(7);
            Thread.sleep(2);
            AiLogMonitor.onContainerLine("boom");
            AiLogMonitor.Session session = AiLogMonitor.stop(7);
            check("fresh container line is detected",
                session != null && session.hasNewLogs && session.lines.size() == 1);
            AiLogMonitor.consumeStopped(7);

            AiLogMonitor.start(7);
            AiLogMonitor.markReproFinished(7);
            check("reproduction-finished marker is consumed once",
                AiLogMonitor.consumeReproFinished(7));
            check("reproduction-finished marker is not reused",
                !AiLogMonitor.consumeReproFinished(7));
            AiLogMonitor.Session empty = AiLogMonitor.stop(7);
            check("no lines means no fresh logs",
                empty != null && !empty.hasNewLogs);
            AiLogMonitor.consumeStopped(7);
        }
        catch (Exception e) {
            check("log monitor test: " + e.getMessage(), false);
        }
    }

    private static void testSanitizer() {
        String raw = "C:\\Users\\alice\\AppData\\Local\\game.log /home/bob/x /data/user/0/com.foo/cache\n"
            + "mail alice@example.com token ghp_ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890\n"
            + "Authorization: Bearer abcdefghijklmnop serial=ABC123\n";
        String cleaned = AiLogSanitizer.sanitize(raw, 3000);
        check("windows user redacted", cleaned.contains("C:\\Users\\<user>") && !cleaned.contains("alice"));
        check("unix home redacted", cleaned.contains("/home/<user>") && !cleaned.contains("bob"));
        check("android app redacted", cleaned.contains("/data/user/0/<app>"));
        check("email redacted", cleaned.contains("<email>") && !cleaned.contains("alice@example.com"));
        check("token redacted", cleaned.contains("<token>") && !cleaned.contains("ghp_"));
        check("serial redacted", cleaned.contains("serial=<redacted>"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 2000; i++) big.append("line-").append(i).append('\n');
        String truncated = AiLogSanitizer.sanitize(big.toString(), 3000);
        check("log truncation <= 3000", truncated.length() <= 3000);
        check("log truncation keeps newest line", truncated.endsWith("line-1999"));
    }

    private static void testParserAndWhitelist() {
        AiConfigSnapshot snapshot = snapshot();
        String valid = "{\"diagnosis\":\"内存访问不稳定\",\"confidence\":0.8,\"changes\":["
            + "{\"key\":\"env.set:BOX64_DYNAREC_STRONGMEM\",\"before\":\"0\",\"after\":\"1\",\"reason\":\"stable\"}]}";
        try {
            AiDiagnosis d = AiResponseParser.parse(valid, snapshot, 8);
            check("valid strict JSON accepted", d.confidence == 0.8 && d.changes.size() == 1);
            check("valid change keeps key", "env.set:BOX64_DYNAREC_STRONGMEM".equals(d.changes.get(0).key));
        }
        catch (Exception e) {
            check("valid strict JSON accepted: " + e.getMessage(), false);
        }
        reject("missing fields", "{\"diagnosis\":\"x\",\"confidence\":0.8}", snapshot);
        reject("bad JSON", "not json", snapshot);
        reject("non-whitelist key", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[{\"key\":\"autostart\",\"before\":\"0\",\"after\":\"1\",\"reason\":\"r\"}]}", snapshot);
        reject("invalid resolution", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[{\"key\":\"resolution\",\"before\":\"1280x720\",\"after\":\"1281x720\",\"reason\":\"r\"}]}", snapshot);
        reject("invalid CPU core", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[{\"key\":\"cpuList\",\"before\":\"0,1,2,3\",\"after\":\"0,2,8\",\"reason\":\"r\"}]}", snapshot);
        reject("FORWARD out of range", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[{\"key\":\"env.set:BOX64_DYNAREC_FORWARD\",\"before\":\"512\",\"after\":\"2048\",\"reason\":\"r\"}]}", snapshot);
        reject("env key not whitelisted", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[{\"key\":\"env.set:PATH\",\"before\":\"\",\"after\":\"/tmp\",\"reason\":\"r\"}]}", snapshot);
        reject("before mismatch", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[{\"key\":\"d8vk\",\"before\":\"1\",\"after\":\"0\",\"reason\":\"r\"}]}", snapshot);
        reject("confidence out of range", "{\"diagnosis\":\"x\",\"confidence\":1.2,\"changes\":[]}", snapshot);
        reject("extra root field", "{\"diagnosis\":\"x\",\"confidence\":0.8,\"changes\":[],\"extra\":1}", snapshot);

        try {
            List<AiChange> changes = AiChangeValidator.validateChanges(Arrays.asList(
                new AiChange("env.unset:BOX64_DYNAREC_STRONGMEM", "0", "", "off"),
                new AiChange("resolution", "1280x720", "1024x768", "lower load")
            ), snapshot, 8);
            check("env.unset + resolution validated", changes.size() == 2 && "".equals(changes.get(0).after));
        }
        catch (Exception e) {
            check("env.unset + resolution validated: " + e.getMessage(), false);
        }
    }

    private static void testRuleEngine() {
        AiConfigSnapshot snapshot = snapshot();
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("gpu.route", "nonadreno");
        facts.put("cpu.perfList", "0,1,2,3");
        String[] symptoms = {"启动后闪退 c0000005", "进入游戏黑屏", "没有声音", "玩起来很卡顿掉帧", "老游戏 dx8 画面", "dx11 画面异常", "内存访问异常"};
        for (String symptom : symptoms) {
            AiDiagnosis d = AiLocalRuleEngine.analyze(snapshot, facts, symptom, "", true, 8);
            check("rule has diagnosis: " + symptom, d.diagnosis != null && !d.diagnosis.isEmpty());
            check("rule engine field: " + symptom, "local_rule".equals(d.engine));
            check("rule produces changes: " + symptom, !d.changes.isEmpty());
            for (AiChange change : d.changes) {
                check("rule change whitelisted: " + change.key, isWhitelisted(change.key));
            }
        }
        AiDiagnosis unknown = AiLocalRuleEngine.analyze(snapshot, facts, "完全不知道的问题 xyz", "", false, 8);
        check("unknown symptom has no changes", unknown.changes.isEmpty());
        check("unknown symptom low confidence", unknown.confidence < 0.55);
    }

    private static void testWhitelistApplication() throws Exception {
        AiConfigSnapshot snapshot = snapshot();
        List<AiChange> changes = AiChangeValidator.validateChanges(Arrays.asList(
            new AiChange("resolution", "1280x720", "1024x768", "lower load"),
            new AiChange("env.set:BOX64_DYNAREC_STRONGMEM", "0", "1", "stability"),
            new AiChange("d8vk", "0", "1", "enable D8VK"),
            new AiChange("cpuList", "0,1,2,3", "0,1", "performance cores")
        ), snapshot, 8);
        LinkedHashMap<String, String> fields = new LinkedHashMap<>(snapshot.fields());
        LinkedHashMap<String, String> env = new LinkedHashMap<>(snapshot.env());
        for (AiChange change : changes) {
            if (change.key.startsWith("env.set:")) {
                env.put(change.key.substring("env.set:".length()), change.after);
            }
            else if (change.key.startsWith("env.unset:")) {
                env.remove(change.key.substring("env.unset:".length()));
            }
            else if (fields.containsKey(change.key)) {
                fields.put(change.key, change.after);
            }
        }
        check("apply resolution to config", "1024x768".equals(fields.get("resolution")));
        check("apply env.set to env", "1".equals(env.get("BOX64_DYNAREC_STRONGMEM")));
        check("apply d8vk to config", "1".equals(fields.get("d8vk")));
        check("apply cpuList to config", "0,1".equals(fields.get("cpuList")));
        List<AiChange> unset = AiChangeValidator.validateChanges(Arrays.asList(
            new AiChange("env.unset:BOX64_DYNAREC_STRONGMEM", "0", "", "remove")
        ), snapshot, 8);
        if (!unset.isEmpty()) env.remove(unset.get(0).key.substring("env.unset:".length()));
        check("apply env.unset to env", !env.containsKey("BOX64_DYNAREC_STRONGMEM"));
    }

    private static void testCoordinatorFallbacks() {
        AiConfigSnapshot snapshot = snapshot();
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("gpu.route", "adreno");
        String symptom = "启动后闪退 c0000005";
        AiDiagnosis noModel = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true, null, 8);
        check("no model falls back to rule", "local_rule".equals(noModel.engine) && noModel.fallbackReason.contains("不可用"));

        AiRawEngine unavailable = (system, user, timeout) -> { throw new IllegalStateException("missing library"); };
        AiDiagnosis unavailableResult = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true, unavailable, 8);
        check("engine failure falls back", "local_rule".equals(unavailableResult.engine) && !unavailableResult.fallbackReason.isEmpty());

        AiRawEngine badJson = (system, user, timeout) -> "I think it is a driver issue";
        AiDiagnosis badResult = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true, badJson, 8);
        check("parse failure falls back", "local_rule".equals(badResult.engine) && badResult.fallbackReason.contains("校验"));

        AiRawEngine low = (system, user, timeout) -> "{\"diagnosis\":\"maybe\",\"confidence\":0.2,\"changes\":[]}";
        AiDiagnosis lowResult = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true, low, 8);
        check("low confidence falls back", "local_rule".equals(lowResult.engine) && lowResult.fallbackReason.contains("置信度"));

        AiRawEngine timeoutEngine = (system, user, timeout) -> { throw new java.util.concurrent.TimeoutException("timeout"); };
        AiDiagnosis timeoutResult = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true, timeoutEngine, 8);
        check("timeout falls back", "local_rule".equals(timeoutResult.engine) && timeoutResult.fallbackReason.contains("超时"));

        AiRawEngine good = (system, user, timeout) ->
            "{\"diagnosis\":\"box64 优化过激\",\"confidence\":0.87,\"changes\":["
                + "{\"key\":\"env.set:BOX64_DYNAREC_STRONGMEM\",\"before\":\"0\",\"after\":\"1\",\"reason\":\"reduce crash\"}]}";
        AiDiagnosis goodResult = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true, good, 8);
        check("valid model output is used", "local_llm".equals(goodResult.engine) && goodResult.changes.size() == 1);
        check("model result keeps sanitized log", goodResult.logSummary.contains("FATAL"));

        final StringBuilder streamed = new StringBuilder();
        AiStreamingEngine streaming = new AiStreamingEngine() {
            @Override
            public String generate(String system, String user, long timeout) throws Exception {
                return validOutput();
            }

            @Override
            public String generate(String system, String user, long timeout,
                                   LlamaBridge.TokenSink sink) throws Exception {
                String raw = validOutput();
                sink.onTokenBytes(raw.getBytes(StandardCharsets.UTF_8));
                return raw;
            }
        };
        AiDiagnosis streamedResult = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, "FATAL", true,
            streaming, 8, bytes -> streamed.append(new String(bytes, StandardCharsets.UTF_8)));
        check("streaming tokens are forwarded", streamed.toString().contains("\"diagnosis\""));
        check("streaming result is used", "local_llm".equals(streamedResult.engine));
    }

    private static String validOutput() {
        return "{\"diagnosis\":\"box64 优化过激\",\"confidence\":0.87,\"changes\":["
            + "{\"key\":\"env.set:BOX64_DYNAREC_STRONGMEM\",\"before\":\"0\",\"after\":\"1\",\"reason\":\"reduce crash\"}]}";
    }

    private static void testBackupAndHistory() throws Exception {
        File temp = File.createTempFile("ai-selftest-", "");
        temp.delete();
        File base = new File(temp, "backups");
        File container = new File(new File(temp, "container"), ".container");
        container.getParentFile().mkdirs();
        write(container, "{\"name\":\"original\"}");
        AiBackupStore store = new AiBackupStore(base, container);
        String latest = "";
        for (int i = 0; i < 12; i++) latest = store.backup(1000L + i);
        check("backups pruned to 10", store.listBackups().size() == 10);
        write(container, "{\"name\":\"changed\"}");
        check("restore succeeds", store.restore(latest));
        check("restore content", read(container).contains("original"));
        check("path traversal rejected", store.backupFile("../.container") == null && !store.restore("../.container"));
        delete(temp);

        ArrayList<String> history = new ArrayList<>();
        for (int i = 0; i < 12; i++) AiHistory.addNewestFirst(history, "item-" + i, AiHistory.MAX_ITEMS);
        check("history max 10", history.size() == 10);
        check("history newest first", "item-11".equals(history.get(0)) && !history.contains("item-0"));
    }

    private static void testBubblePersistence() {
        Map<String, Boolean> persisted = new LinkedHashMap<>();
        AiBubbleState state = new AiBubbleState(persisted, null);
        check("bubble visible first time", state.isVisible(7));
        state.dismissThisTime(7);
        check("this-time dismiss hides bubble", !state.isVisible(7));
        check("this-time dismiss is not persisted", state.persistedSnapshot().isEmpty());
        AiBubbleState permanent = new AiBubbleState(persisted, null);
        permanent.dismissPermanently(7);
        Map<String, Boolean> saved = permanent.persistedSnapshot();
        check("permanent dismiss persisted globally", Boolean.TRUE.equals(saved.get(AiBubbleState.KEY_GLOBAL_DISABLED)));
        check("permanent dismiss persisted per container", Boolean.TRUE.equals(saved.get(AiBubbleState.containerKey(7))));
        AiBubbleState reloaded = new AiBubbleState(saved, null);
        check("permanent dismiss survives reload", !reloaded.isVisible(7) && !reloaded.isVisible(8));
    }

    private static AiConfigSnapshot snapshot() {
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("graphicsDriver", "vortek,gladio");
        fields.put("openglDriver", "gladio");
        fields.put("dxwrapper", "dxvk");
        fields.put("dxwrapperConfig", "version=2.4.1|");
        fields.put("graphicsDriverConfig", "maxDeviceMemory=1024|");
        fields.put("dxvkVersion", "2.4.1");
        fields.put("d8vk", "0");
        fields.put("resolution", "1280x720");
        fields.put("windowsVersion", "win10");
        fields.put("audioDriver", "alsa");
        fields.put("cpuList", "0,1,2,3");
        fields.put("cpuListWoW64", "0,1,2,3");
        fields.put("vramLimitMB", "1024");
        fields.put("box64Preset", "default");
        fields.put("gameEra", "custom");
        LinkedHashMap<String, String> env = new LinkedHashMap<>();
        env.put("BOX64_DYNAREC_STRONGMEM", "0");
        env.put("BOX64_DYNAREC_FORWARD", "512");
        env.put("BOX64_DYNAREC_BIGBLOCK", "3");
        env.put("BOX64_DYNAREC_SAFEFLAGS", "0");
        env.put("BOX64_DYNAREC_CALLRET", "1");
        env.put("BOX64_DYNAREC_X87DOUBLE", "0");
        return new AiConfigSnapshot(fields, env);
    }

    private static boolean isWhitelisted(String key) {
        return AiChangeValidator.allowedScalarKeys().contains(key)
            || AiChangeValidator.isBox64EnvKey(key)
            || key.startsWith(AiConfigSnapshot.PREFIX_ENV_SET)
            || key.startsWith(AiConfigSnapshot.PREFIX_ENV_UNSET);
    }

    private static void reject(String name, String json, AiConfigSnapshot snapshot) {
        try {
            AiResponseParser.parse(json, snapshot, 8);
            check(name + " rejected", false);
        }
        catch (AiValidationException e) {
            check(name + " rejected", true);
        }
    }

    private static void write(File file, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String read(File file) throws Exception {
        byte[] data = java.nio.file.Files.readAllBytes(file.toPath());
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void delete(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        }
        else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }
}
