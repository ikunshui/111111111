package com.winlator.ai;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.winlator.R;
import com.winlator.XServerDisplayActivity;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** AI diagnosis / tuning main page, including history and model-test entry. */
public final class AiDiagnosisActivity extends AppCompatActivity {
    private Spinner containerSpinner;
    private EditText symptomEdit;
    private TextView modelStatus;
    private TextView listenStatus;
    private TextView historyEmpty;
    private LinearLayout historyContainer;
    private Button startButton;
    private Button analyzeNowButton;
    private Button modelTestButton;
    private ArrayList<Container> containers = new ArrayList<>();
    private int selectedContainerId = -1;
    private boolean waitingForReturn;
    private boolean leftPage;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ai_diagnosis);
        setTitle(R.string.ai_diagnosis_title);

        containerSpinner = findViewById(R.id.SAiContainer);
        symptomEdit = findViewById(R.id.ETAiSymptom);
        modelStatus = findViewById(R.id.TVAiModelStatus);
        listenStatus = findViewById(R.id.TVAiListenStatus);
        historyEmpty = findViewById(R.id.TVAiHistoryEmpty);
        historyContainer = findViewById(R.id.LLAiHistory);
        startButton = findViewById(R.id.BTAiStart);
        analyzeNowButton = findViewById(R.id.BTAiAnalyzeNow);
        modelTestButton = findViewById(R.id.BTAiModelTest);

        loadContainers();
        startButton.setOnClickListener((v) -> startListening());
        analyzeNowButton.setOnClickListener((v) -> stopAndAnalyze());
        modelTestButton.setOnClickListener((v) -> openModelTest());
        refreshModelStatus();
        refreshHistory();

        if (savedInstanceState == null && getIntent().getBooleanExtra("auto_analyze", false)) {
            int id = getIntent().getIntExtra("container_id", -1);
            AiLogMonitor.Session session = AiLogMonitor.stopAndConsume(id);
            String symptom = getString(R.string.ai_sidebar_symptom);
            analyzeFor(id, symptom, session);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshModelStatus();
        refreshHistory();
        if (waitingForReturn && leftPage && selectedContainerId >= 0) {
            stopAndAnalyze();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (waitingForReturn) leftPage = true;
    }

    private void loadContainers() {
        containers = new ContainerManager(this).getContainers();
        ArrayList<String> names = new ArrayList<>();
        int selectedIndex = 0;
        int preferredId = getIntent().getIntExtra("container_id", -1);
        for (int i = 0; i < containers.size(); i++) {
            Container container = containers.get(i);
            names.add(container.getName() + " (#" + container.id + ")");
            if (preferredId >= 0 && container.id == preferredId) selectedIndex = i;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        containerSpinner.setAdapter(adapter);
        if (!containers.isEmpty()) {
            containerSpinner.setSelection(selectedIndex);
            selectedContainerId = containers.get(selectedIndex).id;
        }
        containerSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                selectedContainerId = position < containers.size() ? containers.get(position).id : -1;
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
                selectedContainerId = -1;
            }
        });
        if (containers.isEmpty()) {
            listenStatus.setText(R.string.ai_no_container);
            startButton.setEnabled(false);
        }
    }

    private void refreshModelStatus() {
        AiModelManager.Status status = AiModelManager.status(this);
        modelStatus.setText(getString(R.string.ai_model_status_label, status.describe()));
    }

    private void startListening() {
        String symptom = symptomEdit.getText().toString().trim();
        if (symptom.length() < 10) {
            Toast.makeText(this, R.string.ai_symptom_too_short, Toast.LENGTH_SHORT).show();
            return;
        }
        if (selectedContainerId < 0) {
            Toast.makeText(this, R.string.ai_select_container, Toast.LENGTH_SHORT).show();
            return;
        }
        AiLogMonitor.start(selectedContainerId);
        waitingForReturn = true;
        leftPage = false;
        listenStatus.setText(R.string.ai_listen_waiting);
        analyzeNowButton.setVisibility(View.VISIBLE);
        startButton.setEnabled(false);
        startButton.setText(R.string.ai_listen_active);

        new AlertDialog.Builder(this)
            .setTitle(R.string.ai_reproduce_title)
            .setMessage(R.string.ai_please_reproduce)
            .setPositiveButton(R.string.ai_go_reproduce, (dialog, which) -> {
                Intent intent = new Intent(this, XServerDisplayActivity.class);
                intent.putExtra("container_id", selectedContainerId);
                startActivity(intent);
            })
            .setNegativeButton(R.string.ai_close, null)
            .show();
    }

    private void stopAndAnalyze() {
        if (selectedContainerId < 0) return;
        String symptom = symptomEdit.getText().toString().trim();
        waitingForReturn = false;
        leftPage = false;
        analyzeNowButton.setVisibility(View.GONE);
        startButton.setText(R.string.ai_start_diagnosis);
        AiLogMonitor.Session session = AiLogMonitor.stopAndConsume(selectedContainerId);
        analyzeFor(selectedContainerId, symptom, session);
    }

    private void analyzeFor(int containerId, String symptom, AiLogMonitor.Session session) {
        if (containerId < 0) {
            Toast.makeText(this, R.string.ai_select_container, Toast.LENGTH_SHORT).show();
            return;
        }
        startButton.setEnabled(false);
        analyzeNowButton.setEnabled(false);
        modelTestButton.setEnabled(false);
        listenStatus.setText(R.string.ai_analyzing);
        new Thread(() -> {
            try {
                AiDiagnosis diagnosis = AiDiagnosisService.analyze(getApplicationContext(), containerId, symptom, session);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    finishAnalysisUi();
                    refreshHistory();
                    refreshModelStatus();
                    AiResultDialog.show(this, diagnosis, this::refreshHistory);
                });
            }
            catch (Throwable e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    finishAnalysisUi();
                    listenStatus.setText(getString(R.string.ai_analysis_error, message));
                    Toast.makeText(this, getString(R.string.ai_analysis_error, message), Toast.LENGTH_LONG).show();
                });
            }
        }, "ai-diagnosis").start();
    }

    private void finishAnalysisUi() {
        waitingForReturn = false;
        leftPage = false;
        startButton.setEnabled(true);
        startButton.setText(R.string.ai_start_diagnosis);
        analyzeNowButton.setVisibility(View.GONE);
        analyzeNowButton.setEnabled(true);
        modelTestButton.setEnabled(true);
        listenStatus.setText(R.string.ai_listen_idle);
    }

    private void openModelTest() {
        if (!AiModelManager.status(this).exists) {
            Toast.makeText(this, R.string.ai_model_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        startActivity(new Intent(this, AiChatActivity.class));
    }

    private void refreshHistory() {
        List<AiDiagnosis> history = new AiHistoryStore(this).list();
        historyContainer.removeAllViews();
        historyEmpty.setVisibility(history.isEmpty() ? View.VISIBLE : View.GONE);
        SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm", Locale.ENGLISH);
        for (AiDiagnosis diagnosis : history) {
            TextView row = new TextView(this);
            row.setPadding(0, 10, 0, 10);
            row.setTextColor(getResources().getColor(android.R.color.white));
            String title = getString(R.string.ai_history_item_title,
                format.format(new Date(diagnosis.createdAt)), diagnosis.containerName);
            row.setText(title + "\n" + diagnosis.diagnosis + "\n"
                + getString(diagnosis.applied ? R.string.ai_history_applied : R.string.ai_history_not_applied));
            row.setOnClickListener((v) -> AiResultDialog.show(this, diagnosis, this::refreshHistory));
            historyContainer.addView(row);
        }
    }
}
