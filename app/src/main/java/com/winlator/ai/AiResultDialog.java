package com.winlator.ai;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.winlator.R;

import java.util.Locale;

/** Result popup with apply/copy/close and undo after apply. */
public final class AiResultDialog {
    private final Context context;
    private final AiDiagnosis diagnosis;
    private final Runnable onChange;
    private AlertDialog dialog;

    private AiResultDialog(Context context, AiDiagnosis diagnosis, Runnable onChange) {
        this.context = context;
        this.diagnosis = diagnosis;
        this.onChange = onChange;
    }

    public static void show(Context context, AiDiagnosis diagnosis, Runnable onChange) {
        new AiResultDialog(context, diagnosis, onChange).show();
    }

    private void show() {
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_ai_result, null);
        TextView diagnosisView = view.findViewById(R.id.TVAiDiagnosis);
        TextView engineView = view.findViewById(R.id.TVAiEngine);
        TextView confidenceView = view.findViewById(R.id.TVAiConfidence);
        TextView freshnessView = view.findViewById(R.id.TVAiFreshness);
        TextView fallbackView = view.findViewById(R.id.TVAiFallback);
        TextView changesView = view.findViewById(R.id.TVAiChanges);
        TextView logView = view.findViewById(R.id.TVAiLogSummary);

        diagnosisView.setText(diagnosis.diagnosis);
        String engineLabel = "local_llm".equals(diagnosis.engine)
            ? context.getString(R.string.ai_engine_local_llm)
            : "remote_api".equals(diagnosis.engine)
            ? context.getString(R.string.ai_engine_remote_api)
            : context.getString(R.string.ai_engine_local_rule);
        engineView.setText(context.getString(R.string.ai_engine_label, engineLabel));
        confidenceView.setText(context.getString(R.string.ai_confidence_label,
            String.format(Locale.US, "%.2f", diagnosis.confidence)));
        freshnessView.setText(diagnosis.logFresh
            ? context.getString(R.string.ai_freshness_new, diagnosis.logLineCount)
            : context.getString(R.string.ai_freshness_none));
        if (diagnosis.fallbackReason == null || diagnosis.fallbackReason.isEmpty()) {
            fallbackView.setVisibility(View.GONE);
        }
        else {
            fallbackView.setVisibility(View.VISIBLE);
            fallbackView.setText(context.getString(R.string.ai_fallback_label, diagnosis.fallbackReason));
        }
        if (diagnosis.changes.isEmpty()) {
            changesView.setText(R.string.ai_no_changes);
        }
        else {
            changesView.setText(diagnosis.diffText());
        }
        if (diagnosis.confidence < AiChangeValidator.MIN_AUTO_CONFIDENCE) {
            changesView.append("\n\n" + context.getString(R.string.ai_low_confidence));
        }
        logView.setText(diagnosis.logSummary == null || diagnosis.logSummary.isEmpty()
            ? context.getString(R.string.ai_freshness_none) : diagnosis.logSummary);

        boolean canApply = diagnosis.hasUsableChanges() && !diagnosis.applied;
        boolean canUndo = diagnosis.applied && diagnosis.backupId != null && !diagnosis.backupId.isEmpty();
        AlertDialog.Builder builder = new AlertDialog.Builder(context)
            .setTitle(R.string.ai_result_title)
            .setView(view)
            .setNegativeButton(R.string.ai_close, null)
            .setNeutralButton(R.string.ai_copy_suggestions, null);
        if (canApply) builder.setPositiveButton(R.string.ai_apply_changes, null);
        else if (canUndo) builder.setPositiveButton(R.string.ai_rollback, null);
        dialog = builder.create();
        dialog.show();

        Button neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neutral != null) neutral.setOnClickListener((v) -> copySuggestions());
        if (canApply) {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) positive.setOnClickListener((v) -> confirmApply());
        }
        else if (canUndo) {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) positive.setOnClickListener((v) -> rollback());
        }
    }

    private void confirmApply() {
        new AlertDialog.Builder(context)
            .setTitle(R.string.ai_confirm_apply_title)
            .setMessage(context.getString(R.string.ai_confirm_apply_message)
                + "\n\n" + diagnosis.diffText())
            .setPositiveButton(android.R.string.ok, (d, which) -> apply())
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void apply() {
        try {
            String backupId = AiContainerAdapter.applyChanges(context, diagnosis.containerId, diagnosis.changes);
            diagnosis.applied = true;
            diagnosis.backupId = backupId;
            new AiHistoryStore(context).markApplied(diagnosis.id, backupId);
            AiRunLog.log(context, "apply", "success container=" + diagnosis.containerId
                + " changes=" + diagnosis.changes.size() + " backup=" + backupId);
            Toast.makeText(context, context.getString(R.string.ai_apply_success, backupId), Toast.LENGTH_LONG).show();
            Toast.makeText(context, R.string.ai_restart_hint, Toast.LENGTH_LONG).show();
            if (onChange != null) onChange.run();
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) {
                positive.setText(R.string.ai_rollback);
                positive.setOnClickListener((v) -> rollback());
            }
        }
        catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            Toast.makeText(context, context.getString(R.string.ai_apply_fail, message), Toast.LENGTH_LONG).show();
        }
    }

    private void rollback() {
        if (AiContainerAdapter.rollback(context, diagnosis.containerId, diagnosis.backupId)) {
            diagnosis.applied = false;
            new AiHistoryStore(context).markRolledBack(diagnosis.id);
            AiRunLog.log(context, "apply", "rollback container=" + diagnosis.containerId
                + " backup=" + diagnosis.backupId);
            Toast.makeText(context, R.string.ai_rollback_success, Toast.LENGTH_LONG).show();
            if (onChange != null) onChange.run();
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (positive != null) positive.setVisibility(View.GONE);
        }
        else {
            Toast.makeText(context, R.string.ai_rollback_fail, Toast.LENGTH_LONG).show();
        }
    }

    private void copySuggestions() {
        StringBuilder text = new StringBuilder();
        text.append(diagnosis.diagnosis).append('\n')
            .append("confidence=").append(String.format(Locale.US, "%.2f", diagnosis.confidence)).append('\n')
            .append("engine=").append(diagnosis.engine).append('\n');
        if (diagnosis.fallbackReason != null && !diagnosis.fallbackReason.isEmpty()) {
            text.append("fallback=").append(diagnosis.fallbackReason).append('\n');
        }
        text.append(diagnosis.diffText());
        ClipboardManager clipboard = (ClipboardManager)context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("AI suggestions", text.toString()));
            Toast.makeText(context, R.string.ai_copy_suggestions, Toast.LENGTH_SHORT).show();
        }
    }
}
