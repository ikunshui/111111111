package com.winlator.ai;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

/** Model test dialogue page; image files are accepted as attachments (not vision input for the default text model). */
public final class AiChatActivity extends AppCompatActivity {
    private static final int REQUEST_IMAGE = 5001;
    private LinearLayout messagesContainer;
    private ScrollView scrollView;
    private TextView statusView;
    private EditText input;
    private Button attachButton;
    private Button sendButton;
    private Button stopButton;
    private Button shareLogButton;
    private final List<Message> messages = new ArrayList<>();
    private Uri pendingImage;
    private String pendingImageName = "";
    private boolean thinking;
    private boolean cancelled;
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
        final Uri image;

        Message(String role, String text, Uri image) {
            this.role = role;
            this.text = text;
            this.image = image;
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
        attachButton = findViewById(R.id.BTAiAttachImage);
        sendButton = findViewById(R.id.BTAiSend);
        stopButton = findViewById(R.id.BTAiChatStop);
        shareLogButton = findViewById(R.id.BTAiChatShareLog);

        statusView.setText(currentModelStatus());
        AiModelManager.ModelSpec openedSpec = AiModelManager.activeSpec(this);
        AiRunLog.log(this, "chat", "chat page opened: " + currentModelStatus()
            + " model=" + (openedSpec.fileName == null ? "api" : openedSpec.fileName)
            + " libraryLoaded=" + LlamaBridge.isLoaded());
        attachButton.setOnClickListener((v) -> pickImage());
        sendButton.setOnClickListener((v) -> send());
        stopButton.setOnClickListener((v) -> stopGeneration());
        shareLogButton.setOnClickListener((v) -> shareLog());
    }

    private void pickImage() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, REQUEST_IMAGE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            pendingImage = data.getData();
            try {
                int flags = data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION;
                if (flags != 0) getContentResolver().takePersistableUriPermission(pendingImage, flags);
            }
            catch (Exception ignored) {
            }
            pendingImageName = displayName(pendingImage);
            Toast.makeText(this, pendingImageName, Toast.LENGTH_SHORT).show();
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.isEmpty()) return name;
                }
            }
        }
        catch (Exception ignored) {
        }
        return "image";
    }

    private void send() {
        if (thinking) return;
        String text = input.getText().toString().trim();
        if (text.isEmpty() && pendingImage == null) {
            Toast.makeText(this, R.string.ai_chat_empty_input, Toast.LENGTH_SHORT).show();
            return;
        }
        String modelText = text;
        if (pendingImage != null) {
            String note = getString(R.string.ai_chat_image_attached, pendingImageName);
            modelText = modelText.isEmpty() ? note : modelText + "\n" + note;
        }
        Message user = new Message("user", modelText, pendingImage);
        messages.add(user);
        appendMessage(user);
        input.setText("");
        pendingImage = null;
        pendingImageName = "";
        String prompt = buildPrompt();
        String system = "你是一个用于测试本地 GGUF 模型的对话助手。回答要简洁、直接。不要假装能看到未提供的图片内容。";
        thinking = true;
        cancelled = false;
        thinkingStarted = SystemClock.elapsedRealtime();
        streamingText.setLength(0);
        streamingView = appendStreamingPlaceholder();
        sendButton.setEnabled(false);
        attachButton.setEnabled(false);
        stopButton.setVisibility(View.VISIBLE);
        stopButton.setEnabled(true);
        statusView.setText(getString(R.string.ai_chat_waiting_seconds, 0L));
        handler.removeCallbacks(thinkingTicker);
        handler.postDelayed(thinkingTicker, 1000L);
        AiRunLog.log(this, "chat", "send userChars=" + text.length()
            + " hasImage=" + (user.image != null) + " history=" + messages.size());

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
                String reply = engine.generate(system, prompt, 120000L, sink);
                if (reply == null || reply.trim().isEmpty()) throw new IllegalStateException("empty reply");
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    String finalText = reply.trim();
                    if (streamingView != null) streamingView.setText(finalText);
                    Message model = new Message("model", finalText, null);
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
                        if (!partial.isEmpty()) messages.add(new Message("model", partial, null));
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
        sendButton.setEnabled(true);
        attachButton.setEnabled(true);
        stopButton.setVisibility(View.GONE);
        stopButton.setEnabled(true);
        statusView.setText(currentModelStatus());
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(thinkingTicker);
        super.onDestroy();
    }

    private String buildPrompt() {
        StringBuilder prompt = new StringBuilder("下面是本地模型测试对话：\n");
        int start = Math.max(0, messages.size() - 8);
        for (int i = start; i < messages.size(); i++) {
            Message message = messages.get(i);
            prompt.append("user".equals(message.role) ? "用户：" : "助手：")
                .append(message.text).append('\n');
        }
        prompt.append("请回答最后一条用户消息。");
        return prompt.toString();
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

        if (message.image != null) {
            ImageView image = new ImageView(this);
            image.setImageURI(message.image);
            image.setAdjustViewBounds(true);
            image.setMaxHeight(240);
            LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            block.addView(image, imageParams);
        }

        TextView text = new TextView(this);
        text.setText(message.text);
        text.setTextSize(15f);
        text.setPadding(0, 2, 0, 0);
        block.addView(text);
        messagesContainer.addView(block);
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }
}
