package com.winlator.ai;

import java.util.Map;

/**
 * Runs the local GGUF engine when available and falls back to deterministic rules on any
 * unavailable/timeout/parse/validation/low-confidence condition. The result's engine field always
 * says which engine actually produced the displayed result.
 */
public final class AiAnalysisCoordinator {
    public static final long MODEL_TIMEOUT_MS = 120_000L;

    private AiAnalysisCoordinator() {}

    public static AiDiagnosis analyze(AiConfigSnapshot snapshot, Map<String, String> facts, String symptom,
                                      String rawLog, boolean logFresh, AiRawEngine engine, int maxCores) {
        return analyze(snapshot, facts, symptom, rawLog, logFresh, engine, maxCores, null);
    }

    public static AiDiagnosis analyze(AiConfigSnapshot snapshot, Map<String, String> facts, String symptom,
                                      String rawLog, boolean logFresh, AiRawEngine engine, int maxCores,
                                      LlamaBridge.TokenSink sink) {
        String sanitized = AiLogSanitizer.sanitize(rawLog, 3000);
        if (engine == null) {
            return fallback(snapshot, facts, symptom, sanitized, logFresh, maxCores,
                "AI 模型不可用，已回退本地规则");
        }
        String raw;
        try {
            String systemPrompt = AiPromptBuilder.systemPrompt();
            String userPrompt = AiPromptBuilder.userPrompt(symptom, snapshot, facts, sanitized, logFresh);
            if (sink != null && engine instanceof AiStreamingEngine) {
                raw = ((AiStreamingEngine)engine).generate(systemPrompt, userPrompt, MODEL_TIMEOUT_MS, sink);
            }
            else {
                raw = engine.generate(systemPrompt, userPrompt, MODEL_TIMEOUT_MS);
            }
        }
        catch (Exception e) {
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase(java.util.Locale.ROOT);
            String reason = message.contains("timeout") || message.contains("超时")
                ? "AI 模型响应超时，已回退本地规则"
                : "AI 模型调用失败，已回退本地规则";
            return fallback(snapshot, facts, symptom, sanitized, logFresh, maxCores, reason);
        }
        try {
            AiDiagnosis parsed = AiResponseParser.parse(raw, snapshot, maxCores);
            if (parsed.confidence < AiChangeValidator.MIN_AUTO_CONFIDENCE) {
                return fallback(snapshot, facts, symptom, sanitized, logFresh, maxCores,
                    "本地模型置信度低于 " + AiChangeValidator.MIN_AUTO_CONFIDENCE + "，已回退本地规则");
            }
            parsed.symptom = symptom == null ? "" : symptom.trim();
            parsed.logSummary = sanitized;
            parsed.logFresh = logFresh;
            parsed.engine = "AiRemoteEngine".equals(engine.getClass().getSimpleName())
                ? "remote_api" : "local_llm";
            parsed.fallbackReason = "";
            return parsed;
        }
        catch (AiValidationException e) {
            return fallback(snapshot, facts, symptom, sanitized, logFresh, maxCores,
                "本地模型输出未通过严格 JSON/白名单校验，已回退本地规则");
        }
    }

    private static AiDiagnosis fallback(AiConfigSnapshot snapshot, Map<String, String> facts, String symptom,
                                        String sanitizedLog, boolean logFresh, int maxCores, String reason) {
        AiDiagnosis result = AiLocalRuleEngine.analyze(snapshot, facts, symptom, sanitizedLog, logFresh, maxCores);
        result.engine = "local_rule";
        result.fallbackReason = reason == null ? "" : reason;
        result.logSummary = sanitizedLog == null ? "" : sanitizedLog;
        result.logFresh = logFresh;
        result.symptom = symptom == null ? "" : symptom.trim();
        return result;
    }
}
