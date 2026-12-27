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
import android.widget.ScrollView;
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
    /** 日志落盘状态：能写就显示目录，写不了就提示缓冲了多少行。 */
    private TextView tvLogStorage;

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

        // 默认开：最多 4 个性能核是本软件的重点能力，用户要全核自己去关。
        CheckBox cbCpuAffinity = view.findViewById(R.id.CBBigCoreOnly);
        cbCpuAffinity.setChecked(preferences.getBoolean(DeviceProfileService.PREF_CPU_AFFINITY, true));
        cbCpuAffinity.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(DeviceProfileService.PREF_CPU_AFFINITY, checked).apply();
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

        tvLogStorage = view.findViewById(R.id.TVLogStorage);
        view.findViewById(R.id.BTExportLogs).setOnClickListener(v -> exportLogs(context));
        view.findViewById(R.id.BTViewLogBuffer).setOnClickListener(v -> showLogBuffer(context));
        updateLogStorageStatus(context);

        view.findViewById(R.id.BTSyncContainers).setOnClickListener(v -> syncCpuAffinityToContainers(context));

        view.findViewById(R.id.BTPreview).setOnClickListener(v -> showPreview());

        loadFingerprint();
        buildOverrideRows(context);
        return view;
    }

    @Override
    public void onResume() {
        super.onResume();
        // 用户可能刚去系统设置里给了存储权限：回来就再看一眼目录好了没有。
        if (getContext() != null) {
            DeviceProfileFileLogger.prepareStorage();
            updateLogStorageStatus(getContext());
        }
    }

    /** 刷新"日志写到哪了"这一行：正常就报目录，不正常就报缓冲行数。 */
    private void updateLogStorageStatus(Context context) {
        if (tvLogStorage == null || context == null) return;
        java.io.File dir = DeviceProfileFileLogger.currentDir();
        int pending = DeviceProfileFileLogger.spillCount();
        if (dir != null && pending == 0) {
            tvLogStorage.setText(getString(R.string.device_profile_log_ok, dir.getAbsolutePath()));
        }
        else {
            tvLogStorage.setText(getString(R.string.device_profile_log_pending,
                DeviceProfileFileLogger.DIR_PRIMARY, pending));
        }
    }

    /**
     * 把还没落盘的日志行直接摊在页面上。
     *
     * 这是"日志写不进 Documents"时唯一的证据出口：用户不用 root、不用 adb，
     * 打开设备适配页就能看到 App 到底走到了哪一步，甚至可以直接复制出来发给我。
     */
    private void showLogBuffer(final Context context) {
        final TextView text = new TextView(context);
        text.setTextSize(11);
        text.setTextIsSelectable(true);
        int pad = (int)(16 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad, pad, pad);

        java.io.File dir = DeviceProfileFileLogger.currentDir();
        StringBuilder sb = new StringBuilder();
        sb.append(dir != null
            ? getString(R.string.device_profile_log_ok, dir.getAbsolutePath())
            : getString(R.string.device_profile_log_pending,
                DeviceProfileFileLogger.DIR_PRIMARY, DeviceProfileFileLogger.spillCount()));
        sb.append("\n\n").append(getString(R.string.device_profile_log_note)).append("\n\n");

        java.util.List<String> lines = DeviceProfileFileLogger.spillSnapshot(200);
        if (lines.isEmpty()) sb.append(getString(R.string.device_profile_log_empty));
        else sb.append(android.text.TextUtils.join("\n", lines));
        text.setText(sb.toString());

        ScrollView scroll = new ScrollView(context);
        scroll.addView(text);

        new AlertDialog.Builder(context)
            .setTitle(getString(R.string.device_profile_log_buffer))
            .setView(scroll)
            .setPositiveButton(getString(R.string.device_profile_log_retry), (dialog, which) -> {
                DeviceProfileFileLogger.prepareStorage();
                updateLogStorageStatus(context);
                android.widget.Toast.makeText(context,
                    DeviceProfileFileLogger.storageReady()
                        ? getString(R.string.device_profile_log_ok, DeviceProfileFileLogger.DIR_PRIMARY)
                        : getString(R.string.device_profile_log_pending,
                            DeviceProfileFileLogger.DIR_PRIMARY, DeviceProfileFileLogger.spillCount()),
                    android.widget.Toast.LENGTH_LONG).show();
            })
            .setNegativeButton(android.R.string.ok, null)
            .show();
    }

    /**
     * 日志在私有目录时，用户没有 root/adb 就拿不到。
     * 这里把当前目录里的日志复制到可写位置，失败就明确告知没权限。
     */
    private void exportLogs(final Context context) {
        // 按钮统一改成"看日志"：正常时给目录 + 最近缓冲行，写不进去时给缓冲本身。
        // 用户要的是"我现在就能把日志拿出来"，而不是先复制到某个他找不到的文件夹。
        showLogBuffer(context);
    }

    /**
     * 把当前 CPU 亲和性同步到已有容器：开 -> 写入新的 4 核算法结果；关 -> 恢复全核。
     */
    private void syncCpuAffinityToContainers(final Context context) {
        final boolean enabled = preferences.getBoolean(DeviceProfileService.PREF_CPU_AFFINITY, true);
        new AlertDialog.Builder(context)
            .setTitle(getString(R.string.device_profile_sync_containers))
            .setMessage(enabled
                ? "将把当前 4 核亲和性算法结果写入所有现有容器（native / WoW64 同步）。"
                : "将把所有现有容器的 CPU 亲和性恢复为全部核心。")
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                final Context appContext = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
                EXECUTOR.execute(() -> {
                    int changed = 0;
                    try {
                        final String target = enabled
                            ? DeviceProfileService.buildAffinityCsv(DeviceProfileService.getFingerprint(appContext))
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
                        android.util.Log.w("DeviceProfile", "sync CPU affinity to containers failed", e);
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
        appendLine(sb, "GPU route", fingerprint.get(DeviceFingerprint.GPU_ROUTE));
        appendLine(sb, "CPU tier", fingerprint.get(DeviceFingerprint.CPU_TIER));
        appendLine(sb, "CPU cores", fingerprint.get(DeviceFingerprint.CPU_CORES));
        String affinity = fingerprint.get(DeviceFingerprint.CPU_PERF_LIST);
        if (!affinity.isEmpty()) appendLine(sb, "CPU affinity", affinity);
        if (!fingerprint.get(DeviceFingerprint.CPU_MAX_MHZ).isEmpty()) {
            appendLine(sb, "CPU max", fingerprint.get(DeviceFingerprint.CPU_MAX_MHZ) + " MHz");
        }
        if ("1".equals(fingerprint.get(DeviceFingerprint.CPU_LOW_PERF))) {
            appendLine(sb, "CPU warning", com.winlator.deviceprofile.CpuTopology.LOW_PERF_WARNING);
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
