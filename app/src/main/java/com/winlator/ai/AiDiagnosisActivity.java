package com.winlator.ai;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognizerIntent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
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
    private LinearLayout analysisOutputSection;
    private TextView analysisOutputView;
    private ScrollView diagnosisScroll;
    private TextView historyEmpty;
    private LinearLayout historyContainer;
    private Button reproNowButton;
    private Button voiceInputButton;
    private Button startAnalysisButton;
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
    private View analysisSection;
    private LinearLayout symptomSection;
    private LinearLayout apiActions;
    private LinearLayout downloadActions;
    private LinearLayout importActions;
    private Button apiKeyButton;
    private TextView apiInfo;
    private ProgressBar modelProgressBar;
    private TextView modelProgressView;
    private View localSettingsSection;
    private TextView localSummary;
    private Spinner localLoadModeSpinner;
    private Spinner localThreadsSpinner;
    private Spinner localContextSpinner;
    private Spinner localMaxTokensSpinner;
    private SeekBar localTemperatureBar;
    private TextView localTemperatureLabel;
    private Button localSaveButton;
    private Button localReloadButton;
    private ArrayList<Container> containers = new ArrayList<>();
    private int selectedContainerId = -1;
    private boolean waitingForReturn;
    private boolean leftPage;
    private boolean analyzing;
    private boolean modelReady;
    private boolean updatingModelSelection;
    private boolean apiTesting;
    private boolean localLoading;
    private String localLoadingSpecId;
    private String localLoadError;
    private int localLoadRequest;
    private int pendingAnalyzeContainerId = -1;
    private String pendingAnalyzeSymptom;
    private AiLogMonitor.Session pendingAnalyzeSession;
    private AiLogMonitor.Session reproSession;
    private int reproContainerId = -1;
    private volatile String analysisLiveText = "";
    private long analysisStartedAt;
    private final Handler analysisHandler = new Handler(Looper.getMainLooper());
    private final Runnable analysisTicker = new Runnable() {
        @Override
        public void run() {
            if (!analyzing) return;
            long seconds = (SystemClock.elapsedRealtime() - analysisStartedAt) / 1000L;
            String live = analysisLiveText;
            listenStatus.setText(live.isEmpty()
                ? getString(R.string.ai_analysis_waiting_seconds, seconds)
                : getString(R.string.ai_analysis_streaming_seconds, seconds, live.length()));
            analysisHandler.postDelayed(this, 1000L);
        }
    };
    private static final int REQUEST_AI_MODEL = 6002;
    private static final int REQUEST_AI_VOICE = 6004;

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
        analysisOutputSection = findViewById(R.id.LLAiAnalysisOutput);
        analysisOutputView = findViewById(R.id.TVAiAnalysisOutput);
        diagnosisScroll = findViewById(R.id.SVAiDiagnosis);
        historyEmpty = findViewById(R.id.TVAiHistoryEmpty);
        historyContainer = findViewById(R.id.LLAiHistory);
        reproNowButton = findViewById(R.id.BTAiReproNow);
        voiceInputButton = findViewById(R.id.BTAiVoiceInput);
        startAnalysisButton = findViewById(R.id.BTAiStartAnalysis);
        symptomSection = findViewById(R.id.LLAiSymptomSection);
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
        analysisSection = findViewById(R.id.FLAiAnalysisSection);
        moveAnalysisSectionToTop();
        apiActions = findViewById(R.id.LLAiApiActions);
        downloadActions = findViewById(R.id.LLAiDownloadActions);
        importActions = findViewById(R.id.LLAiImportActions);
        apiKeyButton = findViewById(R.id.BTAiApiKey);
        apiInfo = findViewById(R.id.TVAiApiInfo);
        modelProgressBar = findViewById(R.id.PBAiModel);
        modelProgressView = findViewById(R.id.TVAiModelProgress);
        localSettingsSection = findViewById(R.id.FLAiLocalSection);
        localSummary = findViewById(R.id.TVAiLocalSummary);
        localLoadModeSpinner = findViewById(R.id.SAiLocalLoadMode);
        localThreadsSpinner = findViewById(R.id.SAiLocalThreads);
        localContextSpinner = findViewById(R.id.SAiLocalContext);
        localMaxTokensSpinner = findViewById(R.id.SAiLocalMaxTokens);
        localTemperatureBar = findViewById(R.id.SBAiLocalTemperature);
        localTemperatureLabel = findViewById(R.id.TVAiLocalTemperature);
        localSaveButton = findViewById(R.id.BTAiLocalSave);
        localReloadButton = findViewById(R.id.BTAiLocalReload);
        initLocalSettingsUi();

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
            localLoadError = null;
            loadLocalControlsFromPrefs();
            refreshModelStatus();
        });
        updateModelSelectionUi();
        AiModelManager.ModelSpec initialSpec = AiModelManager.activeSpec(this);
        if (initialSpec != AiModelManager.MODEL_API && initialSpec != AiModelManager.MODEL_CUSTOM) {
            updateSourceOptions(initialSpec);
        }

        loadContainers();
        reproNowButton.setOnClickListener((v) -> startReproduction());
        voiceInputButton.setOnClickListener((v) -> startVoiceInput());
        startAnalysisButton.setOnClickListener((v) -> startAnalysisFromInput());
        modelTestButton.setOnClickListener((v) -> openModelTest());
        modelDownloadButton.setOnClickListener((v) -> startDownload());
        modelImportButton.setOnClickListener((v) -> confirmImport());
        modelPauseButton.setOnClickListener((v) -> pauseDownload());
        modelCancelButton.setOnClickListener((v) -> confirmCancelDownload());
        apiKeyButton.setOnClickListener((v) -> showApiKeyDialog());
        refreshModelStatus();
        refreshHistory();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshModelStatus();
        refreshHistory();
        if (waitingForReturn && leftPage && selectedContainerId >= 0) {
            handleReproductionReturn();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (waitingForReturn) leftPage = true;
    }

    @Override
    protected void onDestroy() {
        analysisHandler.removeCallbacks(analysisTicker);
        super.onDestroy();
    }

    /** The error-analysis block is authored inside the history wrapper but must appear first. */
    private void moveAnalysisSectionToTop() {
        if (analysisSection == null || restContainer == null) return;
        if (analysisSection.getParent() instanceof ViewGroup) {
            ((ViewGroup)analysisSection.getParent()).removeView(analysisSection);
        }
        if (restContainer.getParent() instanceof ViewGroup) {
            ((ViewGroup)restContainer.getParent()).addView(analysisSection, 0);
        }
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
                updateActionButtons();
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
        boolean localLoaded = !apiMode && LocalLlmEngine.isLoadedFor(this, spec);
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
            if (localLoading) {
                modelStatus.setText(R.string.ai_local_loading_status);
            }
            else if (localLoadError != null && !localLoadError.isEmpty()) {
                modelStatus.setText(getString(R.string.ai_local_load_failed, localLoadError));
            }
            else if (localLoaded) {
                modelStatus.setText(getString(R.string.ai_model_status_label,
                    getString(R.string.ai_local_ready_summary, AiLocalSettings.summary(this))));
            }
            else if (status.exists && status.validGguf) {
                modelStatus.setText(getString(R.string.ai_model_status_label,
                    getString(R.string.ai_model_configured_not_loaded)));
            }
            else {
                modelStatus.setText(getString(R.string.ai_model_status_label, status.describe()));
            }
            modelReady = status.exists && status.validGguf;
        }
        apiActions.setVisibility(apiMode ? View.VISIBLE : View.GONE);
        downloadActions.setVisibility(downloadMode ? View.VISIBLE : View.GONE);
        importActions.setVisibility(customMode ? View.VISIBLE : View.GONE);
        AiModelManager.Status currentStatus = AiModelManager.status(this, spec);
        localSettingsSection.setVisibility(!apiMode && currentStatus.exists && currentStatus.validGguf
            ? View.VISIBLE : View.GONE);
        updateModelSelectionUi();
        if (apiMode) {
            localSummary.setText(R.string.ai_local_summary_api);
        }
        else if (localLoading) {
            localSummary.setText(R.string.ai_local_summary_loading);
        }
        else if (localLoadError != null && !localLoadError.isEmpty()) {
            localSummary.setText(getString(R.string.ai_local_summary_failed, localLoadError));
        }
        else if (localLoaded) {
            localSummary.setText(getString(R.string.ai_local_summary_loaded,
                AiLocalSettings.summary(this)));
        }
        else {
            localSummary.setText(getString(R.string.ai_local_summary_configured,
                AiLocalSettings.summary(this)));
        }
        boolean modelTask = AiModelManager.isDownloading() || AiModelManager.isImporting()
            || apiTesting || localLoading;
        if (modelTask) {
            modelProgressBar.setVisibility(View.VISIBLE);
            modelProgressView.setVisibility(View.VISIBLE);
            if (localLoading) {
                modelProgressBar.setIndeterminate(true);
                modelProgressView.setText(R.string.ai_local_loading_short);
            }
            else if (AiModelManager.isDownloading() && modelProgressView.getText().length() == 0) {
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
        boolean modelBusy = AiModelManager.isBusy() || localLoading || apiTesting || analyzing;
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
        apiKeyButton.setEnabled(!modelBusy);
        boolean optionsEnabled = !modelBusy;
        modelGroup.setEnabled(optionsEnabled);
        modelApiButton.setEnabled(optionsEnabled);
        model15Button.setEnabled(optionsEnabled);
        model3Button.setEnabled(optionsEnabled);
        modelCustomButton.setEnabled(optionsEnabled);
        analysisSection.setVisibility(modelReady ? View.VISIBLE : View.GONE);
        restContainer.setVisibility(modelReady ? View.VISIBLE : View.GONE);
        boolean restEnabled = modelReady && !analyzing && !localLoading && !apiTesting;
        setRestAvailable(restEnabled);
        if (analyzing) analysisSection.setAlpha(1f);
        boolean hasLogs = reproSession != null;
        symptomSection.setVisibility(hasLogs ? View.VISIBLE : View.GONE);
        reproNowButton.setVisibility(hasLogs ? View.GONE : View.VISIBLE);
        reproNowButton.setEnabled(restEnabled && !waitingForReturn && !containers.isEmpty());
        containerSpinner.setEnabled(restEnabled && !hasLogs && !waitingForReturn);
        symptomEdit.setEnabled(restEnabled && hasLogs);
        voiceInputButton.setEnabled(restEnabled && hasLogs);
        startAnalysisButton.setEnabled(restEnabled && hasLogs);
        modelTestButton.setEnabled(restEnabled);
        applyEnabledAlpha(modelDownloadButton);
        applyEnabledAlpha(modelImportButton);
        applyEnabledAlpha(modelPauseButton);
        applyEnabledAlpha(modelCancelButton);
        applyEnabledAlpha(apiKeyButton);
        applyEnabledAlpha(reproNowButton);
        applyEnabledAlpha(voiceInputButton);
        applyEnabledAlpha(startAnalysisButton);
        applyEnabledAlpha(modelTestButton);
        updateLocalControlEnabled(optionsEnabled);
    }

    private void setRestAvailable(boolean available) {
        analysisSection.setAlpha(available ? 1f : 0.45f);
        setEnabledRecursive(analysisSection, available);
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

    private void initLocalSettingsUi() {
        localTemperatureBar.setMax(100);
        localTemperatureBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                updateLocalTemperatureLabel(progress / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        localSaveButton.setOnClickListener((v) -> saveLocalConfig(false));
        localReloadButton.setOnClickListener((v) -> saveLocalConfig(true));
        loadLocalControlsFromPrefs();
    }

    private void loadLocalControlsFromPrefs() {
        AiLocalConfig config = AiLocalSettings.get(this);

        ArrayList<String> modes = new ArrayList<>();
        modes.add(getString(R.string.ai_local_load_mode_auto));
        modes.add(getString(R.string.ai_local_load_mode_mmap));
        modes.add(getString(R.string.ai_local_load_mode_ram));
        setSpinnerItems(localLoadModeSpinner, modes, config.loadMode);

        int cores = Runtime.getRuntime().availableProcessors();
        int autoThreads = AiLocalConfig.resolveThreads(0, cores);
        int maxThreads = Math.max(1, Math.min(8, cores));
        ArrayList<String> threadItems = new ArrayList<>();
        threadItems.add(getString(R.string.ai_local_threads_auto, autoThreads));
        for (int i = 1; i <= maxThreads; i++) threadItems.add(String.valueOf(i));
        setSpinnerItems(localThreadsSpinner, threadItems,
            config.threads <= 0 ? 0 : Math.min(config.threads, maxThreads));

        ArrayList<String> contexts = new ArrayList<>();
        for (int value : AiLocalSettings.CONTEXT_OPTIONS) contexts.add(String.valueOf(value));
        setSpinnerItems(localContextSpinner, contexts,
            indexOf(AiLocalSettings.CONTEXT_OPTIONS, config.contextSize));

        ArrayList<String> tokenItems = new ArrayList<>();
        for (int value : AiLocalSettings.MAX_TOKEN_OPTIONS) tokenItems.add(String.valueOf(value));
        setSpinnerItems(localMaxTokensSpinner, tokenItems,
            indexOf(AiLocalSettings.MAX_TOKEN_OPTIONS, config.maxTokens));

        int temperatureProgress = Math.round(config.temperature * 100f);
        localTemperatureBar.setProgress(AiLocalConfig.clamp(temperatureProgress, 0, 100));
        updateLocalTemperatureLabel(config.temperature);
    }

    private static void setSpinnerItems(Spinner spinner, ArrayList<String> items, int selection) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(spinner.getContext(),
            android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        int safe = Math.max(0, Math.min(selection, items.size() - 1));
        spinner.setSelection(safe, false);
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) return i;
        }
        return 0;
    }

    private void updateLocalTemperatureLabel(float temperature) {
        localTemperatureLabel.setText(getString(R.string.ai_local_temperature_value, temperature));
    }

    private AiLocalConfig readLocalConfigFromUi() {
        int loadMode = localLoadModeSpinner.getSelectedItemPosition();
        if (loadMode < 0 || loadMode > AiLocalConfig.LOAD_RAM) loadMode = AiLocalConfig.LOAD_AUTO;
        int threads = Math.max(0, localThreadsSpinner.getSelectedItemPosition());
        int context = AiLocalSettings.CONTEXT_OPTIONS[
            Math.max(0, Math.min(localContextSpinner.getSelectedItemPosition(),
                AiLocalSettings.CONTEXT_OPTIONS.length - 1))];
        int maxTokens = AiLocalSettings.MAX_TOKEN_OPTIONS[
            Math.max(0, Math.min(localMaxTokensSpinner.getSelectedItemPosition(),
                AiLocalSettings.MAX_TOKEN_OPTIONS.length - 1))];
        float temperature = localTemperatureBar.getProgress() / 100f;
        return new AiLocalConfig(loadMode, threads, context, maxTokens, temperature);
    }

    private void saveLocalConfig(boolean forceReload) {
        if (AiModelManager.isBusy() || localLoading || apiTesting) return;
        AiLocalConfig config = readLocalConfigFromUi();
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        AiModelManager.Status status = AiModelManager.status(this, spec);
        boolean canReload = spec != AiModelManager.MODEL_API && status.exists && status.validGguf;
        boolean wasLoaded = canReload && LocalLlmEngine.isLoadedFor(this, spec);
        AiLocalSettings.save(this, config);
        localLoadError = null;
        boolean needReload = wasLoaded && !LocalLlmEngine.isLoadedFor(this, spec);
        if (forceReload && canReload) {
            maybePreloadLocalModel(true);
        }
        else if (needReload) {
            maybePreloadLocalModel(false);
        }
        else {
            refreshModelStatus();
            Toast.makeText(this, R.string.ai_local_saved, Toast.LENGTH_SHORT).show();
        }
    }

    private void updateLocalControlEnabled(boolean enabled) {
        localLoadModeSpinner.setEnabled(enabled);
        localThreadsSpinner.setEnabled(enabled);
        localContextSpinner.setEnabled(enabled);
        localMaxTokensSpinner.setEnabled(enabled);
        localTemperatureBar.setEnabled(enabled);
        localSaveButton.setEnabled(enabled);
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        AiModelManager.Status status = AiModelManager.status(this, spec);
        localReloadButton.setEnabled(enabled && spec != AiModelManager.MODEL_API
            && status.exists && status.validGguf);
        applyEnabledAlpha(localSaveButton);
        applyEnabledAlpha(localReloadButton);
    }

    private void maybePreloadLocalModel(boolean force) {
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        if (spec == AiModelManager.MODEL_API) {
            localLoading = false;
            localLoadingSpecId = null;
            localLoadError = null;
            return;
        }
        AiModelManager.Status status = AiModelManager.status(this, spec);
        if (!status.exists || !status.validGguf) {
            localLoading = false;
            localLoadingSpecId = null;
            return;
        }
        if (!force && LocalLlmEngine.isLoadedFor(this, spec)) {
            localLoading = false;
            localLoadingSpecId = null;
            localLoadError = null;
            return;
        }
        if (localLoading && spec.id.equals(localLoadingSpecId) && !force) return;

        localLoading = true;
        localLoadingSpecId = spec.id;
        localLoadError = null;
        final int request = ++localLoadRequest;
        refreshModelStatus();
        LocalLlmEngine.preloadAsync(getApplicationContext(), spec, force, new LocalLlmEngine.LoadCallback() {
            @Override
            public void onLoaded() {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != localLoadRequest) return;
                    if (AiModelManager.activeSpec(AiDiagnosisActivity.this) != spec) return;
                    localLoading = false;
                    localLoadingSpecId = null;
                    localLoadError = null;
                    refreshModelStatus();
                    refreshHistory();
                    runPendingAnalysisIfReady();
                });
            }

            @Override
            public void onFailed(Throwable error) {
                String message = error == null || error.getMessage() == null
                    ? "load failed" : error.getMessage();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || request != localLoadRequest) return;
                    localLoading = false;
                    localLoadingSpecId = null;
                    localLoadError = message;
                    if (pendingAnalyzeContainerId >= 0) {
                        pendingAnalyzeContainerId = -1;
                        pendingAnalyzeSymptom = null;
                        pendingAnalyzeSession = null;
                        analyzing = false;
                        listenStatus.setText(getString(R.string.ai_analysis_error, message));
                    }
                    refreshModelStatus();
                    Toast.makeText(AiDiagnosisActivity.this,
                        getString(R.string.ai_local_load_failed, message), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void runPendingAnalysisIfReady() {
        if (pendingAnalyzeContainerId < 0 || localLoading) return;
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        if (spec != AiModelManager.MODEL_API && !LocalLlmEngine.isLoadedFor(this, spec)) return;
        int id = pendingAnalyzeContainerId;
        String symptom = pendingAnalyzeSymptom;
        AiLogMonitor.Session session = pendingAnalyzeSession;
        pendingAnalyzeContainerId = -1;
        pendingAnalyzeSymptom = null;
        pendingAnalyzeSession = null;
        analyzing = true;
        runAnalysisThread(id, symptom, session);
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
        if (requestCode == REQUEST_AI_VOICE && resultCode == Activity.RESULT_OK && data != null) {
            ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty()) {
                String heard = results.get(0) == null ? "" : results.get(0).trim();
                if (!heard.isEmpty()) {
                    String existing = symptomEdit.getText().toString().trim();
                    String combined = existing.isEmpty() ? heard : existing + " " + heard;
                    symptomEdit.setText(combined);
                    symptomEdit.setSelection(combined.length());
                }
            }
            return;
        }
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
                    localLoadError = null;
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

    private void startReproduction() {
        if (!modelReady) {
            Toast.makeText(this, R.string.ai_model_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        if (selectedContainerId < 0) {
            Toast.makeText(this, R.string.ai_select_container, Toast.LENGTH_SHORT).show();
            return;
        }
        if (waitingForReturn || analyzing || localLoading) return;
        if (AiModelManager.activeSpec(this) != AiModelManager.MODEL_API) {
            AiLocalSettings.save(this, readLocalConfigFromUi());
        }
        AiLogMonitor.start(selectedContainerId);
        reproContainerId = selectedContainerId;
        reproSession = null;
        symptomEdit.setText("");
        AiRunLog.log(this, "repro", "start container=" + selectedContainerId
            + " modelReady=" + modelReady);
        waitingForReturn = true;
        leftPage = false;
        listenStatus.setText(R.string.ai_repro_ready);
        updateActionButtons();

        Intent intent = new Intent(this, XServerDisplayActivity.class);
        intent.putExtra("container_id", selectedContainerId);
        intent.putExtra("ai_repro_watch", true);
        startActivity(intent);
    }

    private void handleReproductionReturn() {
        waitingForReturn = false;
        leftPage = false;
        int containerId = reproContainerId >= 0 ? reproContainerId : selectedContainerId;
        boolean finished = AiLogMonitor.consumeReproFinished(containerId);
        AiLogMonitor.Session session = containerId >= 0
            ? AiLogMonitor.stopAndConsume(containerId) : null;
        AiRunLog.log(this, "repro", "return finished=" + finished
            + " session=" + (session != null)
            + " lines=" + (session == null ? 0 : session.lines.size()));
        if (!finished) {
            reproSession = null;
            reproContainerId = -1;
            listenStatus.setText(R.string.ai_repro_cancelled);
            updateActionButtons();
            return;
        }
        if (session == null || !session.hasNewLogs) {
            reproSession = null;
            reproContainerId = -1;
            listenStatus.setText(R.string.ai_repro_no_logs);
            updateActionButtons();
            return;
        }
        reproSession = session;
        symptomEdit.setText("");
        listenStatus.setText(getString(R.string.ai_repro_logs_found, session.lines.size()));
        updateActionButtons();
    }

    private void startAnalysisFromInput() {
        if (reproSession == null) return;
        String symptom = symptomEdit.getText().toString().trim();
        if (symptom.isEmpty()) {
            Toast.makeText(this, R.string.ai_symptom_required, Toast.LENGTH_SHORT).show();
            return;
        }
        if (analyzing || localLoading) return;
        int containerId = reproContainerId >= 0 ? reproContainerId : selectedContainerId;
        analyzeFor(containerId, symptom, reproSession);
    }

    private void startVoiceInput() {
        if (reproSession == null) return;
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.ai_voice_prompt));
        try {
            startActivityForResult(intent, REQUEST_AI_VOICE);
        }
        catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.ai_voice_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private void analyzeFor(int containerId, String symptom, AiLogMonitor.Session session) {
        if (containerId < 0) {
            Toast.makeText(this, R.string.ai_select_container, Toast.LENGTH_SHORT).show();
            return;
        }
        if (analyzing) return;
        analyzing = true;
        AiRunLog.log(this, "analysis", "start container=" + containerId
            + " symptomChars=" + (symptom == null ? 0 : symptom.length()));
        AiModelManager.ModelSpec spec = AiModelManager.activeSpec(this);
        if (spec != AiModelManager.MODEL_API) {
            AiLocalSettings.save(this, readLocalConfigFromUi());
            if (!LocalLlmEngine.isLoadedFor(this, spec)) {
                pendingAnalyzeContainerId = containerId;
                pendingAnalyzeSymptom = symptom;
                pendingAnalyzeSession = session;
                listenStatus.setText(R.string.ai_analysis_loading_model);
                localLoadError = null;
                updateActionButtons();
                maybePreloadLocalModel(false);
                if (!localLoading) {
                    pendingAnalyzeContainerId = -1;
                    pendingAnalyzeSymptom = null;
                    pendingAnalyzeSession = null;
                    analyzing = false;
                    listenStatus.setText(getString(R.string.ai_analysis_error,
                        getString(R.string.ai_model_missing)));
                    updateActionButtons();
                }
                return;
            }
        }
        runAnalysisThread(containerId, symptom, session);
    }

    private void runAnalysisThread(int containerId, String symptom, AiLogMonitor.Session session) {
        analyzing = true;
        analysisLiveText = "";
        analysisStartedAt = SystemClock.elapsedRealtime();
        listenStatus.setText(R.string.ai_analyzing);
        if (analysisOutputSection != null) {
            analysisOutputSection.setVisibility(View.VISIBLE);
            analysisOutputView.setText(R.string.ai_analysis_output_waiting);
        }
        analysisHandler.removeCallbacks(analysisTicker);
        analysisHandler.postDelayed(analysisTicker, 1000L);
        updateActionButtons();
        final ByteArrayOutputStream pendingBytes = new ByteArrayOutputStream();
        final StringBuilder streamed = new StringBuilder();
        final boolean[] firstToken = {true};
        final boolean[] scrollPending = {true};
        LlamaBridge.TokenSink sink = bytes -> {
            pendingBytes.write(bytes, 0, bytes.length);
            byte[] all = pendingBytes.toByteArray();
            int usable = completeUtf8Prefix(all);
            if (usable <= 0) return;
            pendingBytes.reset();
            if (usable < all.length) pendingBytes.write(all, usable, all.length - usable);
            streamed.append(new String(all, 0, usable, StandardCharsets.UTF_8));
            String live = streamed.toString();
            int marker = live.indexOf("<|im_end|>");
            if (marker >= 0) live = live.substring(0, marker);
            analysisLiveText = live;
            if (firstToken[0]) {
                firstToken[0] = false;
                AiRunLog.log(getApplicationContext(), "analysis", "first token afterMs="
                    + (SystemClock.elapsedRealtime() - analysisStartedAt)
                    + " bytes=" + all.length);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || analysisOutputView == null) return;
                analysisOutputSection.setVisibility(View.VISIBLE);
                analysisOutputView.setText(analysisLiveText);
                long seconds = (SystemClock.elapsedRealtime() - analysisStartedAt) / 1000L;
                listenStatus.setText(getString(R.string.ai_analysis_streaming_seconds,
                    seconds, analysisLiveText.length()));
                if (scrollPending[0] && diagnosisScroll != null) {
                    scrollPending[0] = false;
                    diagnosisScroll.post(() -> diagnosisScroll.smoothScrollTo(0,
                        Math.max(0, analysisOutputSection.getTop())));
                }
            });
        };
        new Thread(() -> {
            try {
                AiDiagnosis diagnosis = AiDiagnosisService.analyze(getApplicationContext(),
                    containerId, symptom, session, sink);
                AiRunLog.log(getApplicationContext(), "analysis", "done engine=" + diagnosis.engine
                    + " confidence=" + diagnosis.confidence
                    + " changes=" + diagnosis.changes.size());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    finishAnalysisUi();
                    analyzing = false;
                    reproSession = null;
                    reproContainerId = -1;
                    symptomEdit.setText("");
                    listenStatus.setText(R.string.ai_analysis_done);
                    updateActionButtons();
                    refreshHistory();
                    refreshModelStatus();
                    AiResultDialog.show(this, diagnosis, this::refreshHistory);
                });
            }
            catch (Throwable e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                AiRunLog.log(getApplicationContext(), "analysis", "failed error=" + message);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    finishAnalysisUi();
                    analyzing = false;
                    listenStatus.setText(getString(R.string.ai_analysis_error, message));
                    updateActionButtons();
                    refreshModelStatus();
                    Toast.makeText(this, getString(R.string.ai_analysis_error, message), Toast.LENGTH_LONG).show();
                });
            }
        }, "ai-diagnosis").start();
    }

    private void finishAnalysisUi() {
        analysisHandler.removeCallbacks(analysisTicker);
        analysisLiveText = "";
        if (analysisOutputSection != null) analysisOutputSection.setVisibility(View.GONE);
        if (analysisOutputView != null) analysisOutputView.setText(R.string.ai_analysis_output_waiting);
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
            row.setEnabled(modelReady && !analyzing);
            row.setOnClickListener((v) -> AiResultDialog.show(this, diagnosis, this::refreshHistory));
            historyContainer.addView(row);
        }
    }
}
