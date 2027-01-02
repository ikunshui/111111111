package com.winlator.ai;

import android.content.Context;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileService;

import java.util.LinkedHashMap;
import java.util.Map;

/** Android-side orchestration: reads config/fingerprint/log, calls the coordinator, stores history. */
public final class AiDiagnosisService {
    private AiDiagnosisService() {}

    public static AiDiagnosis analyze(Context context, int containerId, String symptom, AiLogMonitor.Session session) {
        return analyze(context, containerId, symptom, session, null);
    }

    public static AiDiagnosis analyze(Context context, int containerId, String symptom,
                                      AiLogMonitor.Session session, LlamaBridge.TokenSink sink) {
        ContainerManager manager = new ContainerManager(context);
        Container container = manager.getContainerById(containerId);
        if (container == null) throw new IllegalArgumentException("容器不存在");
        AiConfigSnapshot snapshot = AiContainerAdapter.snapshot(container);
        LinkedHashMap<String, String> facts = new LinkedHashMap<>();
        try {
            DeviceFingerprint fingerprint = DeviceProfileService.getFingerprint(context);
            if (fingerprint != null) facts.putAll(fingerprint.facts());
        }
        catch (Throwable ignored) {
        }
        String rawLog = session == null ? "" : session.rawSummary();
        boolean fresh = session != null && session.hasNewLogs;
        AiRawEngine engine = AiEngineFactory.createDiagnosisEngine(context);
        AiDiagnosis result = AiAnalysisCoordinator.analyze(snapshot, facts, symptom, rawLog, fresh, engine,
            Math.max(1, Runtime.getRuntime().availableProcessors()), sink);
        result.containerId = containerId;
        result.containerName = container.getName();
        result.createdAt = System.currentTimeMillis();
        result.symptom = symptom == null ? "" : symptom.trim();
        result.logLineCount = session == null ? 0 : session.lines.size();
        return new AiHistoryStore(context).add(result);
    }
}
