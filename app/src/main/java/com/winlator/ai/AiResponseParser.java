package com.winlator.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Parses the strict JSON contract and runs the whitelist validator. */
public final class AiResponseParser {
    private AiResponseParser() {}

    public static AiDiagnosis parse(String raw, AiConfigSnapshot snapshot, int maxCores) throws AiValidationException {
        if (raw == null || raw.trim().isEmpty()) throw new AiValidationException("模型输出为空");
        Object parsed;
        try {
            parsed = AiJson.parse(raw.trim());
        }
        catch (AiJson.ParseException e) {
            throw new AiValidationException("模型输出不是严格 JSON", e);
        }
        if (!(parsed instanceof Map)) throw new AiValidationException("模型输出根节点必须是 JSON 对象");
        Map<?, ?> root = (Map<?, ?>)parsed;
        if (root.size() != 3 || !root.containsKey("diagnosis") || !root.containsKey("confidence") || !root.containsKey("changes")) {
            throw new AiValidationException("顶层字段必须且只能包含 diagnosis/confidence/changes");
        }
        Object diagnosisValue = root.get("diagnosis");
        Object confidenceValue = root.get("confidence");
        Object changesValue = root.get("changes");
        if (!(diagnosisValue instanceof String)) throw new AiValidationException("diagnosis 必须是字符串");
        String diagnosis = ((String)diagnosisValue).trim();
        if (diagnosis.isEmpty() || diagnosis.length() > 4000) throw new AiValidationException("diagnosis 为空或过长");
        if (!(confidenceValue instanceof Number)) throw new AiValidationException("confidence 必须是数字");
        double confidence = ((Number)confidenceValue).doubleValue();
        if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new AiValidationException("confidence 必须在 0.0 到 1.0 之间");
        }
        if (!(changesValue instanceof List)) throw new AiValidationException("changes 必须是数组");
        List<?> rawChanges = (List<?>)changesValue;
        if (rawChanges.size() > AiChangeValidator.MAX_CHANGES) throw new AiValidationException("changes 超过上限");
        ArrayList<AiChange> changes = new ArrayList<>();
        for (Object item : rawChanges) {
            if (!(item instanceof Map)) throw new AiValidationException("change 必须是对象");
            Map<?, ?> map = (Map<?, ?>)item;
            if (map.size() != 4 || !map.containsKey("key") || !map.containsKey("before")
                || !map.containsKey("after") || !map.containsKey("reason")) {
                throw new AiValidationException("change 必须且只能包含 key/before/after/reason");
            }
            Object key = map.get("key");
            Object before = map.get("before");
            Object after = map.get("after");
            Object reason = map.get("reason");
            if (!(key instanceof String) || !(before instanceof String)
                || !(after instanceof String) || !(reason instanceof String)) {
                throw new AiValidationException("change 字段必须是字符串");
            }
            changes.add(new AiChange((String)key, (String)before, (String)after, (String)reason));
        }
        List<AiChange> validated = AiChangeValidator.validateChanges(changes, snapshot, maxCores);
        AiDiagnosis result = new AiDiagnosis();
        result.diagnosis = diagnosis;
        result.confidence = confidence;
        result.changes = validated;
        result.engine = "local_llm";
        return result;
    }
}
