package com.winlator.ai;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** OpenAI-compatible chat-completions client. The API key is never logged. */
public final class AiRemoteEngine implements AiStreamingEngine {
    private static volatile HttpURLConnection currentConnection;
    private static final AtomicBoolean CANCELLED = new AtomicBoolean(false);
    private final Context context;

    public AiRemoteEngine(Context context) {
        this.context = context.getApplicationContext();
    }

    public static void cancelCurrent() {
        CANCELLED.set(true);
        HttpURLConnection connection = currentConnection;
        if (connection != null) {
            try {
                connection.disconnect();
            }
            catch (Throwable ignored) {
            }
        }
    }

    @Override
    public String generate(String systemPrompt, String userPrompt, long timeoutMs) throws Exception {
        return request(systemPrompt, userPrompt, timeoutMs, null, false, 512);
    }

    @Override
    public String generate(String systemPrompt, String userPrompt, long timeoutMs,
                           LlamaBridge.TokenSink sink) throws Exception {
        return request(systemPrompt, userPrompt, timeoutMs, sink, true, 512);
    }

    public void testConnection(long timeoutMs) throws Exception {
        request("只回复 OK", "测试连接", timeoutMs, null, false, 1);
    }

    private String request(String systemPrompt, String userPrompt, long timeoutMs,
                           LlamaBridge.TokenSink sink, boolean stream, int maxTokens) throws Exception {
        CANCELLED.set(false);
        String key = AiApiConfig.apiKey(context);
        if (key == null || key.trim().isEmpty()) throw new IOException("API 密钥未配置");
        String endpoint = normalizeEndpoint(AiApiConfig.endpoint(context));
        String model = AiApiConfig.model(context);
        Uri uri = Uri.parse(endpoint);
        String host = uri.getHost() == null ? "unknown" : uri.getHost();
        AiRunLog.log(context, "api", "request start host=" + host + " model=" + model
            + " stream=" + stream + " promptChars=" + (systemPrompt.length() + userPrompt.length()));
        long started = System.currentTimeMillis();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection)new URL(endpoint).openConnection();
            currentConnection = connection;
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout((int)Math.min(60_000L, Math.max(5_000L, timeoutMs)));
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("Accept", stream ? "text/event-stream" : "application/json");

            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("stream", stream);
            body.put("temperature", 0.2);
            body.put("max_tokens", maxTokens);
            JSONArray messages = new JSONArray();
            messages.put(new JSONObject().put("role", "system").put("content", systemPrompt));
            messages.put(new JSONObject().put("role", "user").put("content", userPrompt));
            body.put("messages", messages);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }

            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                String error = readError(connection, key);
                throw new IOException("HTTP " + code + (error.isEmpty() ? "" : " " + error));
            }

            String result;
            if (stream) {
                String contentType = connection.getContentType();
                if (contentType != null && contentType.toLowerCase().contains("event-stream")) {
                    result = readStream(connection.getInputStream(), sink, started, timeoutMs);
                }
                else {
                    result = parseCompletion(readAll(connection.getInputStream()));
                    if (sink != null && result != null && !result.isEmpty()) {
                        sink.onTokenBytes(result.getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            else {
                result = parseCompletion(readAll(connection.getInputStream()));
            }
            if (result == null) result = "";
            AiRunLog.log(context, "api", "request done elapsedMs="
                + (System.currentTimeMillis() - started) + " replyChars=" + result.length());
            return result;
        }
        catch (Throwable e) {
            if (CANCELLED.get()) {
                AiRunLog.log(context, "api", "request cancelled elapsedMs="
                    + (System.currentTimeMillis() - started));
                throw new IOException("cancelled");
            }
            AiRunLog.log(context, "api", "request failed elapsedMs="
                + (System.currentTimeMillis() - started) + " error=" + safeError(e.getMessage(), key));
            throw e;
        }
        finally {
            if (currentConnection == connection) currentConnection = null;
            if (connection != null) connection.disconnect();
        }
    }

    private String readStream(InputStream in, LlamaBridge.TokenSink sink, long started, long timeoutMs) throws Exception {
        StringBuilder out = new StringBuilder();
        long timeout = timeoutMs > 0 ? timeoutMs : 120_000L;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (CANCELLED.get()) throw new IOException("cancelled");
                if (System.currentTimeMillis() - started > timeout) throw new IOException("timeout");
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                JSONObject json = new JSONObject(data);
                if (json.has("error")) {
                    throw new IOException(safeError(json.optJSONObject("error") == null
                        ? json.optString("error") : json.optJSONObject("error").optString("message"), ""));
                }
                JSONArray choices = json.optJSONArray("choices");
                if (choices == null || choices.length() == 0) continue;
                JSONObject choice = choices.optJSONObject(0);
                if (choice == null) continue;
                JSONObject delta = choice.optJSONObject("delta");
                String piece = delta == null ? "" : delta.optString("content", "");
                if (piece.isEmpty()) continue;
                out.append(piece);
                if (sink != null) sink.onTokenBytes(piece.getBytes(StandardCharsets.UTF_8));
            }
        }
        return out.toString();
    }

    private String parseCompletion(String raw) throws Exception {
        JSONObject json = new JSONObject(raw);
        if (json.has("error")) {
            JSONObject error = json.optJSONObject("error");
            throw new IOException(error == null ? "API error" : error.optString("message", "API error"));
        }
        JSONArray choices = json.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new IOException("API 返回为空");
        JSONObject message = choices.optJSONObject(0) == null ? null
            : choices.optJSONObject(0).optJSONObject("message");
        String content = message == null ? "" : message.optString("content", "");
        if (content.isEmpty()) throw new IOException("API 返回为空");
        return content;
    }

    private String readError(HttpURLConnection connection, String key) {
        try {
            InputStream stream = connection.getErrorStream();
            if (stream == null) return "";
            String raw = readAll(stream);
            JSONObject json = new JSONObject(raw);
            JSONObject error = json.optJSONObject("error");
            String message = error == null ? raw : error.optString("message", raw);
            return safeError(message, key);
        }
        catch (Throwable ignored) {
            return "";
        }
    }

    private static String safeError(String message, String key) {
        if (message == null) return "";
        String out = message;
        if (key != null && !key.isEmpty()) out = out.replace(key, "[redacted]");
        out = out.replaceAll("(?i)sk-[A-Za-z0-9_-]{4,}", "[redacted]");
        return out.length() > 300 ? out.substring(0, 300) : out;
    }

    private static String readAll(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) text.append(line).append('\n');
        }
        return text.toString();
    }

    private static String normalizeEndpoint(String endpoint) {
        String value = endpoint == null ? "" : endpoint.trim();
        if (value.isEmpty()) value = AiApiConfig.DEFAULT_ENDPOINT;
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        if (value.endsWith("/chat/completions")) return value;
        if (value.endsWith("/v1")) return value + "/chat/completions";
        return value + "/v1/chat/completions";
    }
}
