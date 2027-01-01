package com.winlator.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic fallback engine. It never calls native code or the network and only emits
 * changes that pass {@link AiChangeValidator}.
 */
public final class AiLocalRuleEngine {
    private AiLocalRuleEngine() {}

    public static AiDiagnosis analyze(AiConfigSnapshot snapshot, Map<String, String> facts, String symptom,
                                      String sanitizedLog, boolean logFresh, int maxCores) {
        AiDiagnosis result = new AiDiagnosis();
        result.engine = "local_rule";
        result.logFresh = logFresh;
        result.logSummary = sanitizedLog == null ? "" : sanitizedLog;
        String text = ((symptom == null ? "" : symptom) + "\n" + (sanitizedLog == null ? "" : sanitizedLog))
            .toLowerCase(Locale.ROOT);
        List<AiChange> changes = new ArrayList<>();

        if (containsAny(text, "闪退", "崩溃", "crash", "c0000005", "0xc0000005", "意外退出", "停止运行", "exception")) {
            add(changes, snapshot, "env.set:BOX64_DYNAREC_STRONGMEM", "1", "先降低内存访问优化强度，减少崩溃", maxCores);
            add(changes, snapshot, "env.set:BOX64_DYNAREC_SAFEFLAGS", "1", "保守处理标志位，优先保证稳定", maxCores);
            add(changes, snapshot, "env.set:BOX64_DYNAREC_BIGBLOCK", "1", "降低 Basic Block 优化强度", maxCores);
            result.diagnosis = "症状包含闪退或崩溃信号，优先按稳定性处理，减少 Box64 激进优化。";
            result.confidence = changes.isEmpty() ? 0.58 : 0.68;
        }
        else if (containsAny(text, "黑屏", "花屏", "白屏", "没有画面", "无画面", "black screen")) {
            String route = facts == null ? "" : facts.getOrDefault("gpu.route", "");
            String targetDriver = "adreno".equalsIgnoreCase(route) ? "turnip,gladio" : "vortek,virgl";
            add(changes, snapshot, AiConfigSnapshot.KEY_GRAPHICS_DRIVER, targetDriver,
                "按当前 GPU 路线切换到更保守的图形驱动组合", maxCores);
            add(changes, snapshot, AiConfigSnapshot.KEY_DXWRAPPER, "wined3d",
                "先切到 WineD3D，排除 DXVK/D8VK 画面路径问题", maxCores);
            result.diagnosis = "症状包含无画面或花屏，优先排查图形驱动与 D3D 包装器。";
            result.confidence = changes.isEmpty() ? 0.55 : 0.66;
        }
        else if (containsAny(text, "没有声音", "没声音", "杂音", "爆音", "音频", "audio", "sound")) {
            String current = snapshot.get(AiConfigSnapshot.KEY_AUDIO_DRIVER);
            String target = "alsa".equalsIgnoreCase(current) ? "pulseaudio" : "alsa";
            add(changes, snapshot, AiConfigSnapshot.KEY_AUDIO_DRIVER, target,
                "切换音频后端，排除当前音频驱动兼容问题", maxCores);
            result.diagnosis = "症状指向音频输出异常，建议切换音频驱动后端后复测。";
            result.confidence = changes.isEmpty() ? 0.54 : 0.64;
        }
        else if (containsAny(text, "卡顿", "掉帧", "帧数低", "帧率低", "lag", "stutter", "slow", "太慢")) {
            add(changes, snapshot, "env.set:BOX64_DYNAREC_FORWARD", "512", "适度降低 Box64 前向编译范围，减少卡顿波动", maxCores);
            add(changes, snapshot, "env.set:BOX64_DYNAREC_BIGBLOCK", "2", "折中 Basic Block 优化强度", maxCores);
            if (facts != null) {
                String perf = facts.get("cpu.perfList");
                if (perf != null && !perf.trim().isEmpty()) {
                    add(changes, snapshot, AiConfigSnapshot.KEY_CPU_LIST, perf.trim(),
                        "将 native 线程绑定到检测到的性能核", maxCores);
                    add(changes, snapshot, AiConfigSnapshot.KEY_CPU_LIST_WOW64, perf.trim(),
                        "让 WoW64 线程与 native 保持同一性能核亲和性", maxCores);
                }
            }
            result.diagnosis = "症状指向性能或卡顿，建议先保守降低 Box64 优化并检查 CPU 亲和性。";
            result.confidence = changes.isEmpty() ? 0.54 : 0.64;
        }
        else if (containsAny(text, "老游戏", "经典游戏", "dx7", "dx8", "directx 7", "directx 8")) {
            add(changes, snapshot, AiConfigSnapshot.KEY_DXWRAPPER, "wined3d", "老游戏优先走 WineD3D，减少新版 DXVK 兼容风险", maxCores);
            add(changes, snapshot, AiConfigSnapshot.KEY_D8VK, "0", "关闭实验性 D8VK，回到稳定路径", maxCores);
            result.diagnosis = "症状与老游戏/DirectX 7-8 路径相关，建议使用更保守的包装器组合。";
            result.confidence = changes.isEmpty() ? 0.55 : 0.65;
        }
        else if (containsAny(text, "dxvk", "dx11", "dx12", "d3d11", "画面异常", "闪烁")) {
            if ("dxvk".equalsIgnoreCase(snapshot.get(AiConfigSnapshot.KEY_DXWRAPPER))) {
                add(changes, snapshot, AiConfigSnapshot.KEY_DXVK_VERSION, "2.3.1",
                    "切到较稳定的 DXVK 2.3.1，避免新版本编译或画面回归", maxCores);
            }
            else {
                add(changes, snapshot, AiConfigSnapshot.KEY_DXWRAPPER, "dxvk",
                    "当前不是 DXVK，先切到 DXVK 再复测 DirectX 画面问题", maxCores);
            }
            result.diagnosis = "症状与 DirectX 11/12 画面路径相关，建议先切换 D3D 包装器或 DXVK 版本。";
            result.confidence = changes.isEmpty() ? 0.55 : 0.63;
        }
        else if (containsAny(text, "strongmem", "内存访问", "非法访问")) {
            add(changes, snapshot, "env.set:BOX64_DYNAREC_STRONGMEM", "1",
                "提高内存访问一致性，缓解非法访问类崩溃", maxCores);
            result.diagnosis = "症状指向内存访问稳定性，建议开启 STRONGMEM 后复测。";
            result.confidence = changes.isEmpty() ? 0.54 : 0.66;
        }
        else {
            result.diagnosis = "未匹配到明确的本地规则症状。可以补充更具体的错误日志，或先安装本地模型后重试。";
            result.confidence = 0.3;
        }

        try {
            result.changes = AiChangeValidator.validateChanges(changes, snapshot, maxCores);
        }
        catch (AiValidationException e) {
            result.changes = new ArrayList<>();
            result.diagnosis = result.diagnosis + "（本地规则建议未通过白名单校验，已不提供改动）";
            result.confidence = Math.min(result.confidence, 0.4);
        }
        return result;
    }

    private static void add(List<AiChange> changes, AiConfigSnapshot snapshot, String key, String after,
                            String reason, int maxCores) {
        try {
            String normalizedKey = AiChangeValidator.normalizeKey(key);
            String normalizedAfter = AiChangeValidator.normalizeAndValidateValue(normalizedKey, after, snapshot, maxCores);
            String before = snapshot.currentValue(normalizedKey);
            if (before.equals(normalizedAfter)) return;
            changes.add(new AiChange(normalizedKey, before, normalizedAfter, reason));
        }
        catch (AiValidationException ignored) {
        }
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) if (text.contains(needle)) return true;
        return false;
    }
}
