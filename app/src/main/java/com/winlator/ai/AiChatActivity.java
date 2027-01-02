package com.winlator.ai;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.FileProvider;

import com.winlator.R;
import com.winlator.core.AppUtils;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Model test dialogue page. */
public final class AiChatActivity extends AppCompatActivity {
    private static final String CHAT_SYSTEM_PROMPT = "你是一个简洁、友好的中文助手。";
    private LinearLayout messagesContainer;
    private ScrollView scrollView;
    private TextView statusView;
    private EditText input;
    private Button sendButton;
    private Button stopButton;
    private Button shareLogButton;
    private ProgressBar loadingProgress;
    private final List<Message> messages = new ArrayList<>();
    private boolean thinking;
    private boolean cancelled;
    private boolean modelLoading;
    private int modelLoadRequest;
    private long thinkingStarted;
    private LinearLayout streamingBlock;
    private TextView streamingView;
    private final StringBuilder streamingText = new StringBuilder();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable thinkingTicker = new Runnable() {
        @Override
        public void run() {
            if (!thinking) return;
            long seconds = (SystemClock.elapsedRealtime() - thinkingStarted) / 1000L;
            boolean hasText = streamingView != null && streamingView.length() > 0;
            statusView.setText(getString(hasText ? R.string.ai_chat_streaming_seconds
                : R.string.ai_chat_waiting_seconds, seconds));
            handler.postDelayed(this, 1000L);
        }
    };

    private static final class Message {
        final String role;
        final String text;

        Message(String role, String text) {
            this.role = role;
            this.text = text;
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        AppUtils.setMainActivityTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ai_chat);
        View toolbar = findViewById(R.id.Toolbar);
        if (toolbar instanceof Toolbar) {
            ((Toolbar)toolbar).setNavigationOnClickListener((v) -> finish());
        }
        setTitle(R.string.ai_chat_title);
        messagesContainer = findViewById(R.id.LLChatMessages);
        scrollView = findViewById(R.id.SVAiChat);
        statusView = findViewById(R.id.TVAiChatStatus);
        input = findViewById(R.id.ETAiChatInput);
        sendButton = findViewById(R.id.BTAiSend);
        stopButton = findViewById(R.id.BTAiChatStop);
        shareLogButton = findViewById(R.id.BTAiChatShareLog);
        loadingProgress = findViewById(R.id.PBAiChatLoading);

        AiModelManager.ModelSpec openedSpec = AiModelManager.activeSpec(this);
        AiRunLog.log(this, "chat", "chat page opened: " + currentModelStatus()
            + " model=" + (openedSpec.fileName == null ? "api" : openedSpec.fileName)
            + " libraryLoaded=" + LlamaBridge.isLoaded());
        sendButton.setOnClickListener((v) -> send());
        stopButton.setOnClickListener((v) -> stopGeneration());
        shareLogButton.setOnClickListener((v) -> shareLog());
        prepareModel();
    }

    private void prepareModel() {
        if (modelLoading) return;
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        if (spec == AiModelManager.MODEL_API) {
            boolean ready = AiApiConfig.isReady(this);
            setChatInputReady(ready, currentModelStatus(),
                ready ? R.string.ai_chat_hint : R.string.ai_chat_not_ready_hint, false);
            return;
        }
        AiModelManager.Status status = AiModelManager.status(this, spec);
        if (!status.exists || !status.validGguf) {
            setChatInputReady(false, currentModelStatus(),
                R.string.ai_chat_not_ready_hint, false);
            return;
        }
        if (LocalLlmEngine.isLoadedFor(this, spec)) {
            setChatInputReady(true, currentModelStatus(), R.string.ai_chat_hint, false);
            return;
        }
        modelLoading = true;
        final int request = ++modelLoadRequest;
        setChatInputReady(false, getString(R.string.ai_chat_loading_model, spec.displayName),
            R.string.ai_chat_loading_hint, true);
        LocalLlmEngine.preloadAsync(getApplicationContext(), spec, false, new LocalLlmEngine.LoadCallback() {
            @Override
            public void onLoaded() {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != modelLoadRequest) return;
                    modelLoading = false;
                    setChatInputReady(true, currentModelStatus(), R.string.ai_chat_hint, false);
                });
            }

            @Override
            public void onFailed(Throwable error) {
                String message = error == null || error.getMessage() == null
                    ? "load failed" : error.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != modelLoadRequest) return;
                    modelLoading = false;
                    setChatInputReady(false, getString(R.string.ai_local_load_failed, message),
                        R.string.ai_chat_not_ready_hint, false);
                    Toast.makeText(AiChatActivity.this,
                        getString(R.string.ai_local_load_failed, message), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void setChatInputReady(boolean ready, CharSequence status, int hintRes,
                                   boolean loading) {
        statusView.setText(status);
        input.setEnabled(ready);
        input.setAlpha(ready ? 1f : 0.55f);
        input.setHint(ready ? R.string.ai_chat_hint : hintRes);
        sendButton.setEnabled(ready && !thinking);
        sendButton.setAlpha(ready && !thinking ? 1f : 0.45f);
        loadingProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
    }

    private void send() {
        if (thinking || modelLoading || !input.isEnabled()) return;
        String text = input.getText().toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.ai_chat_empty_input, Toast.LENGTH_SHORT).show();
            return;
        }
        Message user = new Message("user", text);
        messages.add(user);
        appendMessage(user);
        input.setText("");
        String system = CHAT_SYSTEM_PROMPT;
        int historyStart = Math.max(0, messages.size() - 8);
        int historyCount = messages.size() - historyStart;
        String[] historyRoles = new String[historyCount];
        String[] historyContents = new String[historyCount];
        for (int i = 0; i < historyCount; i++) {
            Message message = messages.get(historyStart + i);
            historyRoles[i] = "user".equals(message.role) ? "user" : "assistant";
            historyContents[i] = message.text;
        }
        thinking = true;
        cancelled = false;
        thinkingStarted = SystemClock.elapsedRealtime();
        streamingText.setLength(0);
        streamingView = appendStreamingPlaceholder();
        sendButton.setEnabled(false);
        stopButton.setVisibility(View.VISIBLE);
        stopButton.setEnabled(true);
        statusView.setText(getString(R.string.ai_chat_waiting_seconds, 0L));
        handler.removeCallbacks(thinkingTicker);
        handler.postDelayed(thinkingTicker, 1000L);
        AiRunLog.log(this, "chat", "send userChars=" + text.length()
            + " history=" + messages.size());

        final ByteArrayOutputStream pendingBytes = new ByteArrayOutputStream();
        final boolean[] firstToken = { true };
        LlamaBridge.TokenSink sink = bytes -> {
            pendingBytes.write(bytes, 0, bytes.length);
            byte[] all = pendingBytes.toByteArray();
            int usable = completeUtf8Prefix(all);
            if (usable <= 0) return;
            pendingBytes.reset();
            if (usable < all.length) pendingBytes.write(all, usable, all.length - usable);
            streamingText.append(new String(all, 0, usable, StandardCharsets.UTF_8));
            if (firstToken[0]) {
                firstToken[0] = false;
                AiRunLog.log(getApplicationContext(), "chat", "first token afterMs="
                    + (SystemClock.elapsedRealtime() - thinkingStarted) + " bytes=" + all.length);
            }
            String snapshot = displayStreamingText();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || streamingView == null) return;
                streamingView.setText(snapshot);
                scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
            });
        };

        new Thread(() -> {
            try {
                AiStreamingEngine engine = AiEngineFactory.createChatEngine(getApplicationContext());
                if (engine == null) throw new IllegalStateException("当前模型不可用");
                String reply = engine.generateChat(system, historyRoles, historyContents, 120000L, sink);
                if (reply == null || reply.trim().isEmpty()) throw new IllegalStateException("empty reply");
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    String finalText = reply.trim();
                    if (streamingView != null) streamingView.setText(finalText);
                    Message model = new Message("model", finalText);
                    messages.add(model);
                    streamingView = null;
                    streamingBlock = null;
                    streamingText.setLength(0);
                    finishThinking();
                });
            }
            catch (Throwable e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                final boolean wasCancelled = cancelled;
                AiRunLog.log(getApplicationContext(), "chat", "send failed cancelled=" + wasCancelled
                    + " error=" + message);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (wasCancelled && streamingView != null && streamingView.length() > 0) {
                        String partial = streamingView.getText().toString().trim();
                        if (!partial.isEmpty()) messages.add(new Message("model", partial));
                        streamingView = null;
                        streamingBlock = null;
                    }
                    else if (streamingBlock != null) {
                        messagesContainer.removeView(streamingBlock);
                        streamingView = null;
                        streamingBlock = null;
                    }
                    streamingText.setLength(0);
                    finishThinking();
                    if (wasCancelled) {
                        statusView.setText(R.string.ai_chat_stopped);
                    }
                    else {
                        String shown = "timeout".equalsIgnoreCase(message)
                            ? getString(R.string.ai_chat_timeout)
                            : getString(R.string.ai_chat_error, message);
                        statusView.setText(shown);
                        Toast.makeText(this, shown, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "ai-chat").start();
    }

    private void stopGeneration() {
        if (!thinking) return;
        cancelled = true;
        AiEngineFactory.cancel(this);
        stopButton.setEnabled(false);
        handler.removeCallbacks(thinkingTicker);
        statusView.setText(R.string.ai_chat_stopping);
        AiRunLog.log(this, "chat", "user requested stop");
    }

    private void shareLog() {
        File log = AiRunLog.file(this);
        if (!log.isFile() || log.length() == 0) {
            Toast.makeText(this, R.string.ai_chat_log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, "com.winlator.FileProvider", log);
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.ai_chat_share_log));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, getString(R.string.ai_chat_share_log)));
        }
        catch (Exception e) {
            Toast.makeText(this, e.toString(), Toast.LENGTH_LONG).show();
        }
    }

    private void finishThinking() {
        thinking = false;
        handler.removeCallbacks(thinkingTicker);
        stopButton.setVisibility(View.GONE);
        stopButton.setEnabled(true);
        setChatInputReady(true, currentModelStatus(), R.string.ai_chat_hint, false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!thinking) prepareModel();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(thinkingTicker);
        super.onDestroy();
    }

    private String currentModelStatus() {
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        if (spec == AiModelManager.MODEL_API) {
            String state = AiApiConfig.isReady(this) ? getString(R.string.ai_model_state_api_ready)
                : AiApiConfig.hasKey(this) ? getString(R.string.ai_model_state_api_unverified)
                : getString(R.string.ai_model_state_not_configured);
            return getString(R.string.ai_chat_model_status, spec.displayName, state);
        }
        AiModelManager.Status status = AiModelManager.status(this, spec);
        if (LocalLlmEngine.isLoadedFor(this, spec)) {
            return getString(R.string.ai_chat_model_status, spec.displayName,
                getString(R.string.ai_chat_ready_summary, AiLocalSettings.summary(this)));
        }
        return getString(R.string.ai_chat_model_status, spec.displayName,
            status.exists ? status.describe() : getString(R.string.ai_chat_model_missing));
    }

    private String displayStreamingText() {
        String display = streamingText.toString();
        int marker = display.indexOf("<|im_end|>");
        return marker >= 0 ? display.substring(0, marker) : display;
    }

    private TextView appendStreamingPlaceholder() {
        streamingBlock = new LinearLayout(this);
        streamingBlock.setOrientation(LinearLayout.VERTICAL);
        streamingBlock.setPadding(0, 8, 0, 8);

        TextView label = new TextView(this);
        label.setText(R.string.ai_chat_model);
        label.setTextColor(getResources().getColor(android.R.color.holo_blue_light));
        label.setTextSize(12f);
        streamingBlock.addView(label);

        TextView text = new TextView(this);
        text.setText("");
        text.setTextSize(15f);
        text.setPadding(0, 2, 0, 0);
        streamingBlock.addView(text);
        messagesContainer.addView(streamingBlock);
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
        return text;
    }

    /** Length of the longest prefix that contains only complete UTF-8 sequences. */
    private static int completeUtf8Prefix(byte[] bytes) {
        int i = 0;
        while (i < bytes.length) {
            int b = bytes[i] & 0xFF;
            if (b < 0x80) {
                i++;
                continue;
            }
            int need;
            if (b >= 0xC2 && b <= 0xDF) need = 1;
            else if (b >= 0xE0 && b <= 0xEF) need = 2;
            else if (b >= 0xF0 && b <= 0xF4) need = 3;
            else {
                i++;
                continue;
            }
            if (i + need >= bytes.length) break;
            boolean valid = true;
            for (int j = 1; j <= need; j++) {
                if ((bytes[i + j] & 0xC0) != 0x80) {
                    valid = false;
                    break;
                }
            }
            if (!valid) {
                i++;
                continue;
            }
            i += need + 1;
        }
        return i;
    }

    private void appendMessage(Message message) {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(0, 8, 0, 8);

        TextView label = new TextView(this);
        label.setText("user".equals(message.role) ? R.string.ai_chat_you : R.string.ai_chat_model);
        label.setTextColor(getResources().getColor(android.R.color.holo_blue_light));
        label.setTextSize(12f);
        block.addView(label);

        TextView text = new TextView(this);
        text.setText(message.text);
        text.setTextSize(15f);
        text.setPadding(0, 2, 0, 0);
        block.addView(text);
        messagesContainer.addView(block);
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }
}
