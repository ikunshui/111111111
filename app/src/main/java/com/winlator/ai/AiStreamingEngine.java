package com.winlator.ai;

/** Engine that can stream generated text as UTF-8 byte chunks. */
public interface AiStreamingEngine extends AiRawEngine {
    String generate(String systemPrompt, String userPrompt, long timeoutMs,
                    LlamaBridge.TokenSink sink) throws Exception;

    /**
     * Chat-shaped entry point. Local engines use the GGUF's own chat template; other engines
     * keep their existing single-prompt implementation.
     */
    default String generateChat(String systemPrompt, String[] roles, String[] contents,
                                long timeoutMs, LlamaBridge.TokenSink sink) throws Exception {
        StringBuilder transcript = new StringBuilder();
        int count = roles == null || contents == null ? 0 : Math.min(roles.length, contents.length);
        for (int i = 0; i < count; i++) {
            String role = roles[i] == null ? "" : roles[i];
            String content = contents[i] == null ? "" : contents[i];
            transcript.append("assistant".equals(role) ? "助手：" : "用户：")
                .append(content).append('\n');
        }
        return generate(systemPrompt, transcript.toString(), timeoutMs, sink);
    }
}
