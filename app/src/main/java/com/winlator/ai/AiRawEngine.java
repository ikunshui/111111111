package com.winlator.ai;

/** Abstraction over the local GGUF engine so the coordinator can be tested without native code. */
public interface AiRawEngine {
    String generate(String systemPrompt, String userPrompt, long timeoutMs) throws Exception;
}
