package com.winlator;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.winlator.deviceprofile.Action;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.deviceprofile.OverrideStore;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 设备适配总览页：指纹、总开关、锁定键、dry-run 预览。 */
public class DeviceProfileFragment extends Fragment {
    private static final String PREFS_NAME = "device_profile";
    private static final String[] OVERRIDE_KEYS = {
        "TU_DEBUG", "BOX64_DYNAREC_FORWARD", "BOX64_DYNAREC_STRONGMEM", "BOX64_DYNAREC_BIGBLOCK",
        // 锁住其中任意一个，新建容器里的年代预设就会退回「自定义」。
        "WINEESYNC", "MESA_VK_WSI_PRESENT_MODE", "BOX64_DYNAREC_SAFEFLAGS"
    };
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private SharedPreferences preferences;
    private TextView tvFingerprint;
    private TextView tvStatus;
    private LinearLayout llRules;
    private LinearLayout llOverrides;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.device_profile_fragment, container, false);
        final Context context = getContext();
        if (context == null) return view;
        preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);

        tvFingerprint = view.findViewById(R.id.TVFingerprint);
        tvStatus = view.findViewById(R.id.TVStatus);
        llRules = view.findViewById(R.id.LLRules);
        llOverrides = view.findViewById(R.id.LLOverrides);

        CheckBox cbAutoAdapt = view.findViewById(R.id.CBAutoAdapt);
        cbAutoAdapt.setChecked(preferences.getBoolean("auto_adapt", true));
        cbAutoAdapt.setOnCheckedChangeListener((buttonView, checked) ->
            preferences.edit().putBoolean("auto_adapt", checked).apply());

        // 默认关：排除小核对多线程渲染有风险，开不开由用户自己决定。
        CheckBox cbBigCoreOnly = view.findViewById(R.id.CBBigCoreOnly);
        cbBigCoreOnly.setChecked(preferences.getBoolean(DeviceProfileService.PREF_BIG_CORE_ONLY, false));
        cbBigCoreOnly.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(DeviceProfileService.PREF_BIG_CORE_ONLY, checked).apply();
            // 开关一变，预览里立刻能看到那行 CPU_LIST 动作，不用重进页面。
            loadFingerprint();
        });

        // 诊断日志开关：关掉之后一行都不写，方便用户自己决定要不要留日志。
        CheckBox cbLog = view.findViewById(R.id.CBDiagnosticLog);
        cbLog.setChecked(preferences.getBoolean("diagnostic_log", true));
        DeviceProfileFileLogger.setEnabled(cbLog.isChecked());
        cbLog.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean("diagnostic_log", checked).apply();
            DeviceProfileFileLogger.setEnabled(checked);
        });

        view.findViewById(R.id.BTExportLogs).setOnClickListener(v -> exportLogs(context));

        view.findViewById(R.id.BTSyncContainers).setOnClickListener(v -> syncBigCoreToContainers(context));

        view.findViewById(R.id.BTPreview).setOnClickListener(v -> showPreview());

        loadFingerprint();
        buildOverrideRows(context);
        return view;
    }

    /**
     * 日志在私有目录时，用户没有 root/adb 就拿不到。
     * 这里把当前目录里的日志复制到 Download，失败就明确告知没权限。
     */
    private void exportLogs(final Context context) {
        final java.io.File target = DeviceProfileFileLogger.downloadDir();
        if (target == null) {
            android.widget.Toast.makeText(context, R.string.device_profile_export_nodir, android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        final java.io.File current = DeviceProfileFileLogger.currentDir();
        if (current != null && current.getAbsolutePath().equals(target.getAbsolutePath())) {
            android.widget.Toast.makeText(context, R.string.device_profile_export_same, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        EXECUTOR.execute(() -> {
            final int copied = DeviceProfileFileLogger.exportTo(target);
            if (getActivity() == null) return;
            getActivity().runOnUiThread(() -> {
                if (!isAdded() || getContext() == null) return;
                android.widget.Toast.makeText(getContext(),
                    getString(R.string.device_profile_export_done, copied, target.getAbsolutePath()),
                    android.widget.Toast.LENGTH_LONG).show();
            });
        });
    }

    /**
     * 把"只用大核"当前状态同步到已有容器。
     *
     * 开关只影响新建容器是既定行为，但用户改了开关后希望老容器也跟着变，
     * 所以这里给一个显式动作：开 -> 写大核列表；关 -> 恢复全部核心。
     */
    private void syncBigCoreToContainers(final Context context) {
        final boolean enabled = preferences.getBoolean(DeviceProfileService.PREF_BIG_CORE_ONLY, false);
        new AlertDialog.Builder(context)
            .setTitle(getString(R.string.device_profile_sync_containers))
            .setMessage(enabled
                ? "将把当前大核设置写入所有现有容器的 CPU 亲和性。"
                : "将把所有现有容器的 CPU 亲和性恢复为全部核心。")
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                final Context appContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
                EXECUTOR.execute(() -> {
                    int changed = 0;
                    try {
                        final String target = enabled
                            ? DeviceProfileService.buildBigCoreCsv(DeviceProfileService.getFingerprint(appContext))
                            : Container.getFallbackCPUList();
                        if (enabled && target.isEmpty()) return;

                        ContainerManager manager = new ContainerManager(appContext);
                        for (Container container : manager.getContainers()) {
                            container.setCPUList(target);
                            container.setCPUListWoW64(target);
                            container.saveData();
                            changed++;
                        }
                    }
                    catch (Exception e) {
                        android.util.Log.w("DeviceProfile", "sync big core to containers failed", e);
                    }
                    final int count = changed;
                    if (getActivity() == null) return;
                    getActivity().runOnUiThread(() -> {
                        if (!isAdded() || getContext() == null) return;
                        android.widget.Toast.makeText(getContext(),
                            getString(R.string.device_profile_sync_done, count),
                            android.widget.Toast.LENGTH_SHORT).show();
                    });
                });
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void loadFingerprint() {
        final Context appContext = getContext() != null ? getContext().getApplicationContext() : null;
        if (appContext == null) return;
        EXECUTOR.execute(() -> {
            final DeviceFingerprint fingerprint = DeviceProfileService.getFingerprint(appContext);
            final OptimizationPlan plan = DeviceProfileService.resolveForUi(appContext);
            if (getActivity() == null) return;
            getActivity().runOnUiThread(() -> {
                if (!isAdded() || tvFingerprint == null) return;
                tvFingerprint.setText(formatFingerprint(fingerprint));
                tvStatus.setText(getString(fingerprint.isComplete()
                    ? R.string.device_profile_status_complete
                    : R.string.device_profile_status_incomplete)
                    + " · rules " + plan.coverage());
                renderRules(plan);
            });
        });
    }

    private String formatFingerprint(DeviceFingerprint fingerprint) {
        StringBuilder sb = new StringBuilder();
        appendLine(sb, "ABI", fingerprint.get(DeviceFingerprint.ABI));
        appendLine(sb, "Android API", fingerprint.get(DeviceFingerprint.ANDROID_API));
        appendLine(sb, "SoC", fingerprint.get(DeviceFingerprint.SOC_MODEL));
        appendLine(sb, "CPU cores", fingerprint.get(DeviceFingerprint.CPU_CORES));
        String bigCores = fingerprint.get(DeviceFingerprint.CPU_BIG_CORES);
        String bigList = fingerprint.get(DeviceFingerprint.CPU_BIG_LIST);
        if (!bigCores.isEmpty()) {
            appendLine(sb, "Big cores", bigCores + (bigList.isEmpty() ? "" : " [" + bigList + "]")
                + (fingerprint.get(DeviceFingerprint.CPU_MAX_MHZ).isEmpty()
                    ? "" : " @" + fingerprint.get(DeviceFingerprint.CPU_MAX_MHZ) + "MHz"));
        }
        appendLine(sb, "RAM (MB)", fingerprint.get(DeviceFingerprint.RAM_MB));
        appendLine(sb, "Adreno", fingerprint.get(DeviceFingerprint.ADRENO_MODEL));
        appendLine(sb, "GPU", fingerprint.get(DeviceFingerprint.GL_RENDERER));
        appendLine(sb, "Vulkan", fingerprint.get(DeviceFingerprint.VK_API_VERSION));
        appendLine(sb, "Primary driver", DeviceProfileService.launchFacts().get(DeviceFingerprint.PRIMARY_DRIVER));
        return sb.toString().trim();
    }

    private static void appendLine(StringBuilder sb, String label, String value) {
        if (value == null || value.isEmpty()) return;
        sb.append(label).append(": ").append(value).append('\n');
    }

    private void renderRules(OptimizationPlan plan) {
        llRules.removeAllViews();
        Context context = getContext();
        if (context == null) return;
        if (plan.actions().isEmpty() && plan.notes().isEmpty() && plan.skipped().isEmpty()) {
            llRules.addView(buildText(context, getString(R.string.device_profile_none)));
            return;
        }
        for (Action action : plan.actions()) {
            // 警告不是"将被应用的动作"，别混在 • 列表里让人以为要写盘。
            llRules.addView(buildText(context, action.isWarning()
                ? "⚠ " + action.value()
                : "• " + action.toString()));
        }
        for (String note : plan.notes()) {
            llRules.addView(buildText(context, "≈ " + note));
        }
        for (String skipped : plan.skipped()) {
            llRules.addView(buildText(context, "• " + skipped));
        }
    }

    private TextView buildText(Context context, String text) {
        TextView textView = new TextView(context);
        textView.setText(text);
        textView.setTextSize(13f);
        textView.setPadding(0, 4, 0, 4);
        return textView;
    }

    private void buildOverrideRows(Context context) {
        llOverrides.removeAllViews();
        OverrideStore store = DeviceProfileService.overrides(context);
        for (final String key : OVERRIDE_KEYS) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, 6, 0, 6);

            TextView label = new TextView(context);
            label.setText(key);
            label.setTextSize(12f);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            label.setLayoutParams(labelParams);

            final EditText value = new EditText(context);
            value.setTextSize(12f);
            value.setSingleLine(true);
            value.setHint(R.string.device_profile_value);
            LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            value.setLayoutParams(valueParams);
            if (store.isLocked(key)) value.setText(store.lockedEntries().get(key).value);

            final CheckBox lock = new CheckBox(context);
            lock.setText(R.string.device_profile_lock);
            lock.setTextSize(12f);
            lock.setChecked(store.isLocked(key));

            lock.setOnCheckedChangeListener((buttonView, checked) -> {
                OverrideStore current = DeviceProfileService.overrides(context);
                if (checked) {
                    String text = value.getText().toString().trim();
                    if (text.isEmpty()) {
                        buttonView.setChecked(false);
                        return;
                    }
                    current.lock(key, text, "user");
                }
                else current.unlock(key);
            });

            value.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    if (!lock.isChecked()) return;
                    OverrideStore current = DeviceProfileService.overrides(context);
                    current.lock(key, s.toString().trim(), "user");
                }
            });

            row.addView(label);
            row.addView(value);
            row.addView(lock);
            llOverrides.addView(row);
        }
    }

    private void showPreview() {
        Context context = getContext();
        if (context == null) return;
        OptimizationPlan plan = DeviceProfileService.resolveForUi(context);
        StringBuilder message = new StringBuilder();
        if (plan.actions().isEmpty() && plan.notes().isEmpty() && plan.skipped().isEmpty())
            message.append(getString(R.string.device_profile_none));
        for (Action action : plan.actions()) message.append("• ").append(action).append('\n');
        for (String note : plan.notes()) message.append("≈ ").append(note).append('\n');
        for (String skipped : plan.skipped()) message.append("• ").append(skipped).append('\n');
        if (!preferences.getBoolean("auto_adapt", true)) {
            message.append('\n').append(getString(R.string.device_profile_auto_hint));
        }
        new AlertDialog.Builder(context)
            .setTitle(R.string.device_profile_preview)
            .setMessage(message.toString())
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }
}
