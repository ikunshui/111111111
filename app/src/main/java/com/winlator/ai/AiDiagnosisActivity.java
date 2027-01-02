package com.winlator.ai;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.text.InputType;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.winlator.R;
import com.winlator.core.AppUtils;
import com.winlator.XServerDisplayActivity;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;

import java.io.File;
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
    private Button modelDownloadButton;
    private Button modelImportButton;
    private Button modelPauseButton;
    private Button modelCancelButton;
    private Spinner modelSourceSpinner;
    private RadioGroup modelGroup;
    private RadioButton modelApiButton;
    private RadioButton model15Button;
    private RadioButton model3Button;
    private RadioButton modelCustomButton;
    private LinearLayout restContainer;
    private LinearLayout apiActions;
    private LinearLayout downloadActions;
    private LinearLayout importActions;
    private Button apiKeyButton;
    private TextView apiInfo;
    private ProgressBar modelProgressBar;
    private TextView modelProgressView;
    private ArrayList<Container> containers = new ArrayList<>();
    private int selectedContainerId = -1;
    private boolean waitingForReturn;
    private boolean leftPage;
    private boolean listening;
    private boolean analyzing;
    private boolean modelReady;
    private boolean updatingModelSelection;
    private boolean apiTesting;
    private static final int REQUEST_AI_MODEL = 6002;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        AppUtils.setMainActivityTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ai_diagnosis);
        View toolbar = findViewById(R.id.Toolbar);
        if (toolbar instanceof Toolbar) {
            ((Toolbar)toolbar).setNavigationOnClickListener((v) -> finish());
        }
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
        modelDownloadButton = findViewById(R.id.BTAiModelDownload);
        modelImportButton = findViewById(R.id.BTAiModelImport);
        modelPauseButton = findViewById(R.id.BTAiModelPause);
        modelCancelButton = findViewById(R.id.BTAiModelCancel);
        modelSourceSpinner = findViewById(R.id.SAiModelSource);
        modelGroup = findViewById(R.id.RGAiModel);
        modelApiButton = findViewById(R.id.RBAiModelApi);
        model15Button = findViewById(R.id.RBAiModel15);
        model3Button = findViewById(R.id.RBAiModel3);
        modelCustomButton = findViewById(R.id.RBAiModelCustom);
        restContainer = findViewById(R.id.LLAiRest);
        apiActions = findViewById(R.id.LLAiApiActions);
        downloadActions = findViewById(R.id.LLAiDownloadActions);
        importActions = findViewById(R.id.LLAiImportActions);
        apiKeyButton = findViewById(R.id.BTAiApiKey);
        apiInfo = findViewById(R.id.TVAiApiInfo);
        modelProgressBar = findViewById(R.id.PBAiModel);
        modelProgressView = findViewById(R.id.TVAiModelProgress);

        modelGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (updatingModelSelection || AiModelManager.isBusy()) return;
            AiModelManager.ModelSpec spec;
            if (checkedId == R.id.RBAiModelApi) spec = AiModelManager.MODEL_API;
            else if (checkedId == R.id.RBAiModel3) spec = AiModelManager.MODEL_3B;
            else if (checkedId == R.id.RBAiModel15) spec = AiModelManager.MODEL_1_5B;
            else spec = AiModelManager.MODEL_CUSTOM;
            AiModelManager.setActiveSpec(this, spec);
            if (spec != AiModelManager.MODEL_API && spec != AiModelManager.MODEL_CUSTOM) {
                updateSourceOptions(spec);
            }
            refreshModelStatus();
        });
        updateModelSelectionUi();
        AiModelManager.ModelSpec initialSpec = AiModelManager.activeSpec(this);
        if (initialSpec != AiModelManager.MODEL_API && initialSpec != AiModelManager.MODEL_CUSTOM) {
            updateSourceOptions(initialSpec);
        }

        loadContainers();
        startButton.setOnClickListener((v) -> startListening());
        analyzeNowButton.setOnClickListener((v) -> stopAndAnalyze());
        modelTestButton.setOnClickListener((v) -> openModelTest());
        modelDownloadButton.setOnClickListener((v) -> startDownload());
        modelImportButton.setOnClickListener((v) -> confirmImport());
        modelPauseButton.setOnClickListener((v) -> pauseDownload());
        modelCancelButton.setOnClickListener((v) -> confirmCancelDownload());
        apiKeyButton.setOnClickListener((v) -> showApiKeyDialog());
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
        }
    }

    private void refreshModelStatus() {
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        boolean apiMode = spec == AiModelManager.MODEL_API;
        boolean downloadMode = spec == AiModelManager.MODEL_3B || spec == AiModelManager.MODEL_1_5B;
        boolean customMode = spec == AiModelManager.MODEL_CUSTOM;
        if (apiMode) {
            String state = AiApiConfig.isReady(this) ? getString(R.string.ai_model_state_api_ready)
                : AiApiConfig.hasKey(this) ? getString(R.string.ai_model_state_api_unverified)
                : getString(R.string.ai_model_state_not_configured);
            modelStatus.setText(getString(R.string.ai_model_status_label, state));
            modelReady = AiApiConfig.isReady(this);
            apiInfo.setText(AiApiConfig.hasKey(this)
                ? getString(R.string.ai_api_info, AiApiConfig.endpoint(this), AiApiConfig.model(this))
                : getString(R.string.ai_api_info_empty, AiApiConfig.DEFAULT_ENDPOINT, AiApiConfig.DEFAULT_MODEL));
            apiKeyButton.setText(AiApiConfig.hasKey(this)
                ? R.string.ai_api_key_edit_button : R.string.ai_api_key_button);
        }
        else {
            AiModelManager.Status status = AiModelManager.status(this, spec);
            modelStatus.setText(getString(R.string.ai_model_status_label, status.describe()));
            modelReady = status.exists && status.validGguf;
        }
        apiActions.setVisibility(apiMode ? View.VISIBLE : View.GONE);
        downloadActions.setVisibility(downloadMode ? View.VISIBLE : View.GONE);
        importActions.setVisibility(customMode ? View.VISIBLE : View.GONE);
        updateModelSelectionUi();
        if (AiModelManager.isDownloading() || AiModelManager.isImporting() || apiTesting) {
            modelProgressBar.setVisibility(View.VISIBLE);
            modelProgressView.setVisibility(View.VISIBLE);
            if (AiModelManager.isDownloading() && modelProgressView.getText().length() == 0) {
                modelProgressView.setText(R.string.ai_model_connecting);
            }
        }
        else {
            modelProgressBar.setVisibility(View.GONE);
            modelProgressView.setVisibility(View.GONE);
        }
        updateActionButtons();
    }

    private void updateActionButtons() {
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        AiModelManager.Status status = AiModelManager.status(this, spec);
        boolean modelBusy = AiModelManager.isBusy();
        boolean downloading = AiModelManager.isDownloading();
        boolean apiMode = spec == AiModelManager.MODEL_API;
        boolean downloadMode = spec == AiModelManager.MODEL_3B || spec == AiModelManager.MODEL_1_5B;
        boolean customMode = spec == AiModelManager.MODEL_CUSTOM;
        modelDownloadButton.setEnabled(!modelBusy);
        modelImportButton.setEnabled(!modelBusy);
        modelDownloadButton.setText(status.partial && !status.exists
            ? R.string.ai_model_resume_button : R.string.ai_model_download_button);
        modelPauseButton.setVisibility(downloadMode && downloading ? View.VISIBLE : View.GONE);
        modelCancelButton.setVisibility(downloadMode && (downloading || (status.partial && !modelBusy))
            ? View.VISIBLE : View.GONE);
        modelSourceSpinner.setEnabled(!modelBusy && downloadMode);
        apiKeyButton.setEnabled(!modelBusy && !apiTesting);
        boolean optionsEnabled = !modelBusy && !apiTesting;
        modelGroup.setEnabled(optionsEnabled);
        modelApiButton.setEnabled(optionsEnabled);
        model15Button.setEnabled(optionsEnabled);
        model3Button.setEnabled(optionsEnabled);
        modelCustomButton.setEnabled(optionsEnabled);
        setRestAvailable(modelReady);
        startButton.setEnabled(modelReady && !containers.isEmpty() && !listening && !analyzing);
        analyzeNowButton.setEnabled(listening && !analyzing);
        modelTestButton.setEnabled(modelReady && !analyzing);
        applyEnabledAlpha(modelDownloadButton);
        applyEnabledAlpha(modelImportButton);
        applyEnabledAlpha(modelPauseButton);
        applyEnabledAlpha(modelCancelButton);
        applyEnabledAlpha(apiKeyButton);
        applyEnabledAlpha(startButton);
        applyEnabledAlpha(analyzeNowButton);
        applyEnabledAlpha(modelTestButton);
    }

    private void setRestAvailable(boolean available) {
        restContainer.setAlpha(available ? 1f : 0.45f);
        setEnabledRecursive(restContainer, available);
    }

    private static void setEnabledRecursive(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setEnabledRecursive(group.getChildAt(i), enabled);
            }
        }
    }

    private void updateModelSelectionUi() {
        AiModelManager.ModelSpec active = AiModelManager.activeSpec(this);
        updatingModelSelection = true;
        if (active == AiModelManager.MODEL_API) modelApiButton.setChecked(true);
        else if (active == AiModelManager.MODEL_3B) model3Button.setChecked(true);
        else if (active == AiModelManager.MODEL_1_5B) model15Button.setChecked(true);
        else modelCustomButton.setChecked(true);
        updatingModelSelection = false;
        String apiState = AiApiConfig.isReady(this) ? getString(R.string.ai_model_state_api_ready)
            : AiApiConfig.hasKey(this) ? getString(R.string.ai_model_state_api_unverified)
            : getString(R.string.ai_model_state_not_configured);
        modelApiButton.setText(getString(R.string.ai_model_option_api) + "（" + apiState + "）");
        model15Button.setText(getString(R.string.ai_model_option_1_5b)
            + "（" + getString(AiModelManager.status(this, AiModelManager.MODEL_1_5B).exists
            ? R.string.ai_model_state_installed : R.string.ai_model_state_missing) + "）");
        model3Button.setText(getString(R.string.ai_model_option_3b)
            + "（" + getString(AiModelManager.status(this, AiModelManager.MODEL_3B).exists
            ? R.string.ai_model_state_installed : R.string.ai_model_state_missing) + "）");
        modelCustomButton.setText(getString(R.string.ai_model_option_custom)
            + "（" + getString(AiModelManager.status(this, AiModelManager.MODEL_CUSTOM).exists
            ? R.string.ai_model_state_installed : R.string.ai_model_state_missing) + "）");
    }

    private void updateSourceOptions(AiModelManager.ModelSpec spec) {
        ArrayList<String> sources = new ArrayList<>();
        sources.add(getString(R.string.ai_model_source_modelscope));
        if (spec.hasGithub()) sources.add(getString(R.string.ai_model_source_github));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, sources);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        modelSourceSpinner.setAdapter(adapter);
        modelSourceSpinner.setSelection(0);
    }

    private static void applyEnabledAlpha(View view) {
        view.setAlpha(view.isEnabled() ? 1f : 0.45f);
    }

    private void startDownload() {
        if (AiModelManager.isBusy()) {
            Toast.makeText(this, R.string.ai_model_busy, Toast.LENGTH_SHORT).show();
            return;
        }
        modelProgressBar.setVisibility(View.VISIBLE);
        modelProgressBar.setIndeterminate(true);
        modelProgressView.setVisibility(View.VISIBLE);
        modelProgressView.setText("");
        updateActionButtons();
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        int source = modelSourceSpinner.getSelectedItemPosition() == 1 && spec.hasGithub()
            ? AiModelManager.SOURCE_GITHUB : AiModelManager.SOURCE_MODELSCOPE;
        AiModelManager.downloadAsync(getApplicationContext(), spec, source, modelListener(spec, false));
    }

    private void pauseDownload() {
        if (!AiModelManager.isDownloading()) return;
        AiModelManager.pauseDownload();
        modelPauseButton.setEnabled(false);
        applyEnabledAlpha(modelPauseButton);
        modelStatus.postDelayed(this::refreshModelStatus, 600);
        modelStatus.postDelayed(this::refreshModelStatus, 2000);
    }

    private void confirmCancelDownload() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.ai_model_cancel_title)
            .setMessage(R.string.ai_model_cancel_message)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                AiModelManager.cancelDownload(getApplicationContext(), AiModelManager.activeSpec(getApplicationContext()));
                modelProgressBar.setVisibility(View.GONE);
                modelProgressView.setVisibility(View.GONE);
                refreshModelStatus();
                modelStatus.postDelayed(this::refreshModelStatus, 600);
                modelStatus.postDelayed(this::refreshModelStatus, 2000);
                if (!AiModelManager.isBusy()) {
                    Toast.makeText(this, R.string.ai_model_cancelled, Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void confirmImport() {
        if (AiModelManager.isBusy()) {
            Toast.makeText(this, R.string.ai_model_busy, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(R.string.ai_model_import_warning_title)
            .setMessage(R.string.ai_model_import_warning_message)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                startActivityForResult(intent, REQUEST_AI_MODEL);
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void showApiKeyDialog() {
        if (apiTesting || AiModelManager.isBusy()) return;
        boolean hasKey = AiApiConfig.hasKey(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 16, 40, 0);

        TextView hint = new TextView(this);
        hint.setText(R.string.ai_api_key_hint);
        hint.setTextSize(12f);
        box.addView(hint);

        EditText keyEdit = new EditText(this);
        keyEdit.setHint(hasKey ? R.string.ai_api_key_keep_hint : R.string.ai_api_key_label);
        keyEdit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyEdit.setSingleLine(true);
        box.addView(keyEdit);

        EditText endpointEdit = new EditText(this);
        endpointEdit.setHint(R.string.ai_api_endpoint_label);
        endpointEdit.setSingleLine(true);
        endpointEdit.setText(AiApiConfig.endpoint(this));
        box.addView(endpointEdit);

        EditText modelEdit = new EditText(this);
        modelEdit.setHint(R.string.ai_api_model_label);
        modelEdit.setSingleLine(true);
        modelEdit.setText(AiApiConfig.model(this));
        box.addView(modelEdit);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.ai_api_key_title)
            .setView(box)
            .setPositiveButton(R.string.ai_api_save_test, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v -> {
                String key = keyEdit.getText().toString().trim();
                if (key.isEmpty() && !hasKey) {
                    Toast.makeText(this, R.string.ai_api_key_required, Toast.LENGTH_SHORT).show();
                    return;
                }
                AiApiConfig.save(this, key, endpointEdit.getText().toString(), modelEdit.getText().toString());
                dialog.dismiss();
                testApiConfig();
            }));
        dialog.show();
    }

    private void testApiConfig() {
        apiTesting = true;
        modelProgressBar.setVisibility(View.VISIBLE);
        modelProgressBar.setIndeterminate(true);
        modelProgressView.setVisibility(View.VISIBLE);
        modelProgressView.setText(R.string.ai_api_testing);
        updateActionButtons();
        new Thread(() -> {
            String error = null;
            try {
                new AiRemoteEngine(getApplicationContext()).testConnection(20_000L);
                AiApiConfig.setVerified(getApplicationContext(), true);
            }
            catch (Throwable e) {
                AiApiConfig.setVerified(getApplicationContext(), false);
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final String message = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                apiTesting = false;
                modelProgressBar.setVisibility(View.GONE);
                modelProgressView.setVisibility(View.GONE);
                refreshModelStatus();
                Toast.makeText(AiDiagnosisActivity.this,
                    message == null ? getString(R.string.ai_api_verified)
                        : getString(R.string.ai_api_verify_failed, message),
                    Toast.LENGTH_LONG).show();
            });
        }, "ai-api-test").start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_AI_MODEL && resultCode == Activity.RESULT_OK
            && data != null && data.getData() != null) {
            Uri uri = data.getData();
            modelProgressBar.setVisibility(View.VISIBLE);
            modelProgressBar.setIndeterminate(true);
            modelProgressView.setVisibility(View.VISIBLE);
            modelProgressView.setText("");
            updateActionButtons();
            AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
            AiModelManager.importAsync(getApplicationContext(), uri, spec, modelListener(spec, true));
        }
    }

    private AiModelManager.Listener modelListener(AiModelManager.ModelSpec spec, boolean importing) {
        return new AiModelManager.Listener() {
            @Override
            public void onProgress(long done, long total, int source) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    modelProgressBar.setVisibility(View.VISIBLE);
                    modelProgressView.setVisibility(View.VISIBLE);
                    updateActionButtons();
                    String sourceName = source == 1 ? getString(R.string.ai_model_source_modelscope)
                        : source == 2 ? getString(R.string.ai_model_source_local)
                        : getString(R.string.ai_model_source_github);
                    if (source == 2) {
                        modelProgressBar.setIndeterminate(total <= 0);
                        if (total > 0) modelProgressBar.setProgress((int)Math.min(100, done * 100 / total));
                        modelProgressView.setText(getString(R.string.ai_model_importing, done / 1024 / 1024));
                    }
                    else {
                        long shownTotal = total > 0 ? total : spec.expectedBytes;
                        modelProgressBar.setIndeterminate(false);
                        modelProgressBar.setProgress((int)Math.min(100, done * 100 / Math.max(1, shownTotal)));
                        modelProgressView.setText(getString(R.string.ai_model_downloading,
                            done / 1024 / 1024, shownTotal / 1024 / 1024, sourceName));
                    }
                });
            }

            @Override
            public void onSuccess(File file) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    modelProgressBar.setVisibility(View.GONE);
                    modelProgressView.setVisibility(View.GONE);
                    refreshModelStatus();
                    Toast.makeText(AiDiagnosisActivity.this,
                        getString(importing ? R.string.ai_model_import_done : R.string.ai_model_download_done,
                            file.getAbsolutePath()),
                        Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    modelProgressBar.setVisibility(View.GONE);
                    modelProgressView.setVisibility(View.GONE);
                    refreshModelStatus();
                    Toast.makeText(AiDiagnosisActivity.this,
                        getString(importing ? R.string.ai_model_import_failed : R.string.ai_model_download_failed,
                            message),
                        Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onPaused() {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    modelProgressBar.setVisibility(View.GONE);
                    modelProgressView.setVisibility(View.GONE);
                    refreshModelStatus();
                    Toast.makeText(AiDiagnosisActivity.this, R.string.ai_model_paused,
                        Toast.LENGTH_LONG).show();
                });
            }

            @Override
            public void onCancelled() {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    modelProgressBar.setVisibility(View.GONE);
                    modelProgressView.setVisibility(View.GONE);
                    refreshModelStatus();
                    Toast.makeText(AiDiagnosisActivity.this, R.string.ai_model_cancelled,
                        Toast.LENGTH_SHORT).show();
                });
            }
        };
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
        listening = true;
        listenStatus.setText(R.string.ai_listen_waiting);
        analyzeNowButton.setVisibility(View.VISIBLE);
        startButton.setText(R.string.ai_listen_active);
        updateActionButtons();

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
        listening = false;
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
        analyzing = true;
        updateActionButtons();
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
        listening = false;
        analyzing = false;
        startButton.setText(R.string.ai_start_diagnosis);
        analyzeNowButton.setVisibility(View.GONE);
        listenStatus.setText(R.string.ai_listen_idle);
        refreshModelStatus();
    }

    private void openModelTest() {
        if (!modelReady) {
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
            row.setEnabled(modelReady);
            row.setOnClickListener((v) -> AiResultDialog.show(this, diagnosis, this::refreshHistory));
            historyContainer.addView(row);
        }
    }
}
