package com.winlator.ai;

import android.content.Context;

/** Picks the engine that matches the currently selected AI mode. */
public final class AiEngineFactory {
    private AiEngineFactory() {}

    public static AiStreamingEngine createChatEngine(Context context) {
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(context);
        if (spec == AiModelManager.MODEL_API) {
            return AiApiConfig.isReady(context) ? new AiRemoteEngine(context) : null;
        }
        if (spec == AiModelManager.MODEL_CUSTOM) {
            return AiModelManager.status(context, spec).validGguf ? new LocalLlmEngine(context) : null;
        }
        return AiModelManager.status(context, spec).validGguf ? new LocalLlmEngine(context) : null;
    }

    public static AiRawEngine createDiagnosisEngine(Context context) {
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(context);
        if (spec == AiModelManager.MODEL_API) {
            return AiApiConfig.isReady(context) ? new AiRemoteEngine(context) : null;
        }
        return AiModelManager.status(context, spec).validGguf ? new LocalLlmEngine(context) : null;
    }

    public static void cancel(Context context) {
        if (AiModelManager.activeSpec(context) == AiModelManager.MODEL_API) {
            AiRemoteEngine.cancelCurrent();
        }
        else {
            LlamaBridge.cancel();
        }
    }
}
