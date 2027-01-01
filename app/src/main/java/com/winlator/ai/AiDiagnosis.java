package com.winlator.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Result of one diagnosis, including engine provenance and enough data for history/diff/rollback. */
public final class AiDiagnosis {
    public String id = "";
    public int containerId;
    public String containerName = "";
    public long createdAt;
    public String symptom = "";
    public String diagnosis = "";
    public double confidence;
    public List<AiChange> changes = new ArrayList<>();
    /** "local_llm" or "local_rule". */
    public String engine = "local_rule";
    public String fallbackReason = "";
    public String logSummary = "";
    public boolean logFresh;
    public int logLineCount;
    public String backupId = "";
    public boolean applied;

    public AiDiagnosis copy() {
        AiDiagnosis copy = new AiDiagnosis();
        copy.id = id;
        copy.containerId = containerId;
        copy.containerName = containerName;
        copy.createdAt = createdAt;
        copy.symptom = symptom;
        copy.diagnosis = diagnosis;
        copy.confidence = confidence;
        copy.changes = new ArrayList<>(changes);
        copy.engine = engine;
        copy.fallbackReason = fallbackReason;
        copy.logSummary = logSummary;
        copy.logFresh = logFresh;
        copy.logLineCount = logLineCount;
        copy.backupId = backupId;
        copy.applied = applied;
        return copy;
    }

    public List<AiChange> changes() {
        return Collections.unmodifiableList(changes);
    }

    public boolean hasUsableChanges() {
        return !changes.isEmpty() && confidence >= AiChangeValidator.MIN_AUTO_CONFIDENCE;
    }

    public String diffText() {
        if (changes.isEmpty()) return "没有建议改动";
        StringBuilder out = new StringBuilder();
        for (AiChange change : changes) {
            if (out.length() > 0) out.append('\n');
            out.append(change.display());
        }
        return out.toString();
    }

    public Map<String, Object> toMap() {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("containerId", containerId);
        map.put("containerName", containerName);
        map.put("createdAt", createdAt);
        map.put("symptom", symptom);
        map.put("diagnosis", diagnosis);
        map.put("confidence", confidence);
        List<Object> list = new ArrayList<>();
        for (AiChange change : changes) list.add(change.toMap());
        map.put("changes", list);
        map.put("engine", engine);
        map.put("fallbackReason", fallbackReason);
        map.put("logSummary", logSummary);
        map.put("logFresh", logFresh);
        map.put("logLineCount", logLineCount);
        map.put("backupId", backupId);
        map.put("applied", applied);
        return map;
    }

    @SuppressWarnings("unchecked")
    public static AiDiagnosis fromMap(Map<?, ?> map) {
        AiDiagnosis d = new AiDiagnosis();
        d.id = string(map.get("id"));
        d.containerId = (int)number(map.get("containerId"), 0);
        d.containerName = string(map.get("containerName"));
        d.createdAt = (long)number(map.get("createdAt"), 0);
        d.symptom = string(map.get("symptom"));
        d.diagnosis = string(map.get("diagnosis"));
        d.confidence = (double)number(map.get("confidence"), 0);
        d.engine = string(map.get("engine"));
        d.fallbackReason = string(map.get("fallbackReason"));
        d.logSummary = string(map.get("logSummary"));
        d.logFresh = Boolean.TRUE.equals(map.get("logFresh"));
        d.logLineCount = (int)number(map.get("logLineCount"), 0);
        d.backupId = string(map.get("backupId"));
        d.applied = Boolean.TRUE.equals(map.get("applied"));
        d.changes = new ArrayList<>();
        Object changes = map.get("changes");
        if (changes instanceof List) {
            for (Object item : (List<?>)changes) {
                if (item instanceof Map) d.changes.add(AiChange.fromMap((Map<?, ?>)item));
            }
        }
        return d;
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static double number(Object value, double fallback) {
        if (value instanceof Number) return ((Number)value).doubleValue();
        try {
            return Double.parseDouble(String.valueOf(value));
        }
        catch (Exception e) {
            return fallback;
        }
    }
}
