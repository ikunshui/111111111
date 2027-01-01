package com.winlator.ai;

/** Engine that can stream generated text as UTF-8 byte chunks. */
public interface AiStreamingEngine extends AiRawEngine {
    String generate(String systemPrompt, String userPrompt, long timeoutMs,
                    LlamaBridge.TokenSink sink) throws Exception;
}
