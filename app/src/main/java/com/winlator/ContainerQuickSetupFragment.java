package com.winlator;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.SubMenu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.container.Drive;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.AppUtils;
import com.winlator.core.Callback;
import com.winlator.core.FileUtils;
import com.winlator.core.PreloaderDialog;
import com.winlator.core.WineUtils;
import com.winlator.deviceprofile.Action;
import com.winlator.deviceprofile.DeviceBlacklist;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.GameEraPreset;
import com.winlator.deviceprofile.IncompatibilityDialog;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.deviceprofile.OverrideStore;
import com.winlator.container.GraphicsDriverPicker;
import com.winlator.win32.WinVersions;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 新建容器的简易设置页。
 *
 * 设计目标：新手进来只看到"适配状态 + 名称 + 分辨率 + 系统版本 + 驱动"，
 * 其余全部收在底部「高级设置」，点了才进原来那张完整的容器详情页。
 *
 * 适配状态默认折叠，只显示 CPU 型号与是否适配成功；点开才看细节和规则列表。
 * 参数落地统一走 ContainerProfileHelper，保证和高级页算出来的完全一致。
 */
public class ContainerQuickSetupFragment extends Fragment {
    private static final String TAG = "DeviceProfile";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private ContainerManager manager;
    private PreloaderDialog preloaderDialog;
    private SharedPreferences preferences;

    private View view;
    private GraphicsDriverPicker driverPicker;
    /** 用户在"仍然保存"里点了放行，本次创建不再拦截。 */
    private boolean blacklistBypass;
    private OptimizationPlan plan;
    private boolean adaptExpanded;
    /** 新 4 核亲和性算法的结果；空表示检测失败，保持全部核心。 */
    private String affinityCoreList = "";
    /** 年代预设下拉框的值；与 Spinner 的 entries 顺序一一对应。 */
    private static final String[] ERA_VALUES = {GameEraPreset.OLD_3D, GameEraPreset.ANY_2D,
        GameEraPreset.NEW_3D, GameEraPreset.CUSTOM};
    private static final int ERA_CUSTOM_INDEX = ERA_VALUES.length - 1;
    /** 打开页面时的驱动选择；用户自己改过就说明手动接管了，预设要退回自定义。 */
    private String initialGraphicsDriver = "";
    private DeviceFingerprint fingerprint;
    private Callback<String> openDirectoryCallback;
    /** 年代预设的一次性提示气泡：看过一次就永远不再出现。 */
    private static final String PREF_ERA_TIP_SEEN = "game_era_tip_seen";

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        final Context context = getContext();
        view = inflater.inflate(R.layout.container_quick_setup, container, false);
        if (context == null) return view;

        preferences = PreferenceManager.getDefaultSharedPreferences(context);
        manager = new ContainerManager(context);
        preloaderDialog = new PreloaderDialog(getActivity());

        final EditText etName = view.findViewById(R.id.ETName);
        etName.setText(getString(R.string.container) + "-" + manager.getNextContainerId());

        ContainerDetailFragment.loadScreenSizeSpinner(view, Container.DEFAULT_SCREEN_SIZE);
        WinVersions.loadSpinner(null, (Spinner)view.findViewById(R.id.SWinVersion));

        driverPicker = new GraphicsDriverPicker(view.findViewById(R.id.LLGraphicsDriver),
            GraphicsDrivers.getDefaultDriver(context), "");

        initialGraphicsDriver = driverPicker.getGraphicsDriver();
        setupAdaptCard(context);
        setupEraCard();
        setupD8VKToggle();
        setupBigCoreCard();
        setupDrives(view);
        setupEraTip();

        // 第一次建容器时说明一次"适配状态"卡片，之后不再打扰。
        view.post(() -> {
            android.app.Activity activity = getActivity();
            if (activity == null || !isAdded()) return;
            DeviceAdaptIntro.showOnceForContainer(activity, () -> {
                FragmentManager fragmentManager = getParentFragmentManager();
                fragmentManager.beginTransaction()
                    .replace(R.id.FLFragmentContainer, new DeviceProfileFragment())
                    .commit();
            });
        });

        view.findViewById(R.id.BTCreate).setOnClickListener(v -> createContainer());
        view.findViewById(R.id.BTAdvanced).setOnClickListener(v -> openAdvanced(etName.getText().toString()));
        return view;
    }

    // ---- 适配状态卡片 ----

    private void setupAdaptCard(final Context context) {
        final View body = view.findViewById(R.id.LLAdaptBody);
        final TextView toggle = view.findViewById(R.id.TVAdaptToggle);
        view.findViewById(R.id.LLAdaptHeader).setOnClickListener(v -> {
            adaptExpanded = !adaptExpanded;
            body.setVisibility(adaptExpanded ? View.VISIBLE : View.GONE);
            toggle.setText(adaptExpanded ? R.string.quick_setup_collapse : R.string.quick_setup_expand);
        });

        final TextView header = view.findViewById(R.id.TVAdaptHeader);
        final TextView detail = view.findViewById(R.id.TVAdaptDetail);
        header.setText(R.string.quick_setup_adapt_loading);

        final Context appContext = context.getApplicationContext() != null
            ? context.getApplicationContext() : context;
        EXECUTOR.execute(() -> {
            final DeviceFingerprint fingerprintSnapshot = DeviceProfileService.getFingerprint(appContext);
            final OptimizationPlan resolved = ContainerProfileHelper.planFor(appContext, buildData("", false));
            final String cores = DeviceProfileService.buildAffinityCsv(fingerprintSnapshot);

            if (!isAdded()) return;
            final android.app.Activity activity = getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> {
                if (!isAdded() || view == null) return;
                plan = resolved;
                fingerprint = fingerprintSnapshot;
                affinityCoreList = cores;
                // 指纹是异步来的：刚进页面那次同步可能按"未知 SoC"走成了 Adreno 分支，
                // 拿到真实 GPU 后要按 Mali/Adreno 重新拨一次驱动（用户没手改过才会动）。
                Spinner eraSpinner = view.findViewById(R.id.SGameEra);
                if (eraSpinner != null) {
                    syncGraphicsDriverForEra(ERA_VALUES[eraSpinner.getSelectedItemPosition()]);
                }
                renderAdapt(header, detail, fingerprintSnapshot, resolved);
                updateBigCoreHint();
            });
        });
    }

    private void renderAdapt(TextView header, TextView detail, DeviceFingerprint fingerprint, OptimizationPlan plan) {
        String soc = fingerprint.get(DeviceFingerprint.SOC_MODEL);
        if (soc.isEmpty()) soc = fingerprint.get(DeviceFingerprint.BOARD);
        if (soc.isEmpty()) soc = "SoC 未知";

        String adreno = fingerprint.get(DeviceFingerprint.ADRENO_MODEL);
        String gpu = adreno.isEmpty() ? fingerprint.get(DeviceFingerprint.GL_RENDERER) : "Adreno " + adreno;
        if (gpu.isEmpty()) gpu = "GPU 未知";

        String label = soc + " · " + gpu;
        if (plan == null) {
            header.setText(getString(R.string.quick_setup_adapt_failed));
        }
        else if (plan.actions().isEmpty()) {
            header.setText(getString(R.string.quick_setup_adapt_partial, label));
        }
        else {
            header.setText(getString(R.string.quick_setup_adapt_ok, label));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("ABI: ").append(fingerprint.get(DeviceFingerprint.ABI)).append('\n');
        sb.append("Android API: ").append(fingerprint.get(DeviceFingerprint.ANDROID_API)).append('\n');
        sb.append("CPU: ").append(fingerprint.get(DeviceFingerprint.CPU_CORES)).append(" 核");
        if (!affinityCoreList.isEmpty()) sb.append("（亲和性：").append(affinityCoreList).append("）");
        sb.append('\n');
        sb.append("RAM: ").append(fingerprint.get(DeviceFingerprint.RAM_MB)).append(" MB\n");
        sb.append("驱动: ").append(DeviceProfileService.launchFacts().get(DeviceFingerprint.PRIMARY_DRIVER)).append('\n');
        sb.append("命中规则: ").append(plan == null ? "-" : plan.coverage()).append('\n');
        sb.append("将应用: ").append(ContainerProfileHelper.actionSummary(plan));

        List<String> warnings = ContainerProfileHelper.warnings(plan);
        for (String warning : warnings) sb.append('\n').append("⚠ ").append(warning);
        detail.setText(sb.toString());
    }

    // ---- 游戏年代预设 ----

    private void setupEraCard() {
        final Spinner spinner = view.findViewById(R.id.SGameEra);
        spinner.setSelection(ERA_CUSTOM_INDEX, false);
        updateEraNote(ERA_VALUES[spinner.getSelectedItemPosition()]);
        // Spinner 挂监听后会补发一次"当前项"，那次不能当成用户切换，否则会把页面刚加载的参数重置一遍。
        final boolean[] initialCallbackHandled = {false};
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View selectedView, int position, long id) {
                if (!initialCallbackHandled[0]) {
                    initialCallbackHandled[0] = true;
                    updateEraNote(ERA_VALUES[position]);
                    return;
                }
                applyEraToUi(ERA_VALUES[position]);
                updateEraNote(ERA_VALUES[position]);
                refreshPlanForEra(ERA_VALUES[position]);
                showEraWarningIfAny(ERA_VALUES[position]);
                // 用户已经玩过预设，气泡没有价值了。
                if (GameEraPreset.isPreset(ERA_VALUES[position])) dismissEraTip();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    /**
     * 换预设后重算一次规则，让折叠卡里的"将应用"立刻反映年代带来的 env，
     * 避免页面写着旧值、创建时却按新预设走。
     */
    private void refreshPlanForEra(final String era) {
        final Context context = getContext();
        if (context == null) return;
        final Context appContext = context.getApplicationContext() != null
            ? context.getApplicationContext() : context;
        EXECUTOR.execute(() -> {
            JSONObject data = buildData("", false);
            try {
                data.put("gameEra", GameEraPreset.normalize(era));
            }
            catch (Exception e) {
                Log.w(TAG, "cannot preview era preset", e);
            }
            final OptimizationPlan resolved = ContainerProfileHelper.planFor(appContext, data);
            final android.app.Activity activity = getActivity();
            if (activity == null) return;
            activity.runOnUiThread(() -> {
                if (!isAdded() || view == null || resolved == null) return;
                plan = resolved;
                if (fingerprint == null) return;
                renderAdapt(view.findViewById(R.id.TVAdaptHeader), view.findViewById(R.id.TVAdaptDetail),
                    fingerprint, resolved);
            });
        });
    }

    private void updateEraNote(String era) {
        TextView note = view.findViewById(R.id.TVGameEraNote);
        String normalized = GameEraPreset.normalize(era);
        int noteRes;
        switch (normalized) {
            case GameEraPreset.OLD_3D:
                noteRes = R.string.game_era_note_old3d;
                break;
            case GameEraPreset.ANY_2D:
                noteRes = R.string.game_era_note_any2d;
                break;
            case GameEraPreset.NEW_3D:
                noteRes = R.string.game_era_note_new3d;
                break;
            default:
                noteRes = R.string.game_era_note_custom;
                break;
        }
        if (!GameEraPreset.isPreset(normalized)) {
            note.setText(noteRes);
            return;
        }
        String eraScreenSize = GameEraPreset.screenSize(normalized);
        note.setText(getString(R.string.game_era_note_with_summary, getString(noteRes),
            eraScreenSize.isEmpty() ? getString(R.string.game_era_keep_screen)
                : getString(R.string.game_era_screen, eraScreenSize),
            ContainerDetailFragment.winVersionDescription(GameEraPreset.winVersion(normalized)))
            + GameEraPreset.noteExtra(normalized, socFamily()));
    }

    /** 这台设备是 Adreno 还是 Mali —— 年代预设的驱动矩阵靠它分流。 */
    private String socFamily() {
        String family = fingerprint != null ? GameEraPreset.socFamily(fingerprint)
            : GameEraPreset.SOC_UNKNOWN;
        if (!family.isEmpty()) return family;
        // 指纹还没预热完（异步采集）：退回 GL 探针，别把 Mali 当 Adreno 套 Vortek + Gladio。
        Context context = getContext();
        if (context == null) return GameEraPreset.SOC_UNKNOWN;
        Context appContext = context.getApplicationContext() != null
            ? context.getApplicationContext() : context;
        return com.winlator.core.GPUHelper.isMali(appContext)
            ? GameEraPreset.SOC_MALI : GameEraPreset.SOC_UNKNOWN;
    }

    /**
     * 设备物理内存（MB），0 = 指纹还没采到。
     * 显存上限要按它兜底：物理内存吃紧时给得比年代值小，避免显存池把安卓顶到 OOM。
     */
    private int physicalRamMb() {
        if (fingerprint == null) return 0;
        try {
            return Integer.parseInt(fingerprint.get(
                com.winlator.deviceprofile.DeviceFingerprint.RAM_MB).trim());
        }
        catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * 预设必须"看得见"：选中就把分辨率、Windows 版本这些可见控件改掉，
     * 用户看到的就是最终写进容器的值，也能随手再改回去。
     */
    private void applyEraToUi(String era) {
        if (view == null) return;
        String normalized = GameEraPreset.normalize(era);

        if (!GameEraPreset.isPreset(normalized)) {
            // 切回自定义：预设强制改过的分辨率 / Windows 版本当场还原。
            ContainerDetailFragment.setScreenSize(view, Container.DEFAULT_SCREEN_SIZE);
            ContainerDetailFragment.selectWinVersion((Spinner)view.findViewById(R.id.SWinVersion),
                WinVersions.DEFAULT_VERSION);
            syncLockFpsCheckBox(normalized, false);
            updateBigCoreHint();
            return;
        }

        // 驱动矩阵也要当场体现在控件上：预设说骁龙用 Vortek + Gladio，
        // 下拉框就必须显示 Vortek + Gladio，否则黑名单照着旧值弹窗、用户也以为预设没生效。
        syncGraphicsDriverForEra(normalized);

        // 古董档不再强设分辨率：空串表示保持用户当前选择。
        String eraScreenSize = GameEraPreset.screenSize(normalized);
        if (!eraScreenSize.isEmpty()) ContainerDetailFragment.setScreenSize(view, eraScreenSize);
        ContainerDetailFragment.selectWinVersion((Spinner)view.findViewById(R.id.SWinVersion),
            GameEraPreset.winVersion(normalized));
        // 锁帧开关只在古董档出现，选了就默认勾上，用户可随时取消。
        syncLockFpsCheckBox(normalized, true);
        updateBigCoreHint();
    }

    /** Mali 上选了跑不动的档（DX12 / DX10-11）时弹一次警告，别让用户以为能流畅玩。 */
    private void showEraWarningIfAny(String era) {
        String warning = GameEraPreset.warning(era, socFamily());
        if (warning.isEmpty() || getContext() == null) return;
        new android.app.AlertDialog.Builder(getContext())
            .setTitle("这台设备跑不动这一档")
            .setMessage(warning)
            .setPositiveButton("知道了", null)
            .show();
    }

    /**
     * 把年代 × SoC 矩阵写进驱动下拉框。
     *
     * 同步完之后要把 initialGraphicsDriver 一起更新：那个字段是"用户有没有手动改过驱动"的基准，
     * 不更新的话预设自己改的驱动会被当成用户手改，选完预设立刻退回自定义。
     */
    private void syncGraphicsDriverForEra(String era) {
        if (view == null || driverPicker == null) return;
        String current = driverPicker.getGraphicsDriver();
        // 用户已经手动改过驱动：预设不能再覆盖（和 selectedEra 的判定同一口径）。
        if (!current.equals(initialGraphicsDriver)) return;
        String updated = GameEraPreset.applyDriverMatrix(current, era, socFamily());
        if (updated.equals(current)) return;
        driverPicker.setGraphicsDriver(updated);
        initialGraphicsDriver = driverPicker.getGraphicsDriver();
    }

    /** 锁帧开关只属于古董档；预设只负责默认勾上，写不写 30 由用户决定。 */
    private void syncLockFpsCheckBox(String era, boolean checked) {
        if (view == null) return;
        CheckBox checkBox = view.findViewById(R.id.CBGameEraLockFps);
        if (checkBox == null) return;
        boolean old3d = GameEraPreset.OLD_3D.equals(GameEraPreset.normalize(era));
        checkBox.setVisibility(old3d ? View.VISIBLE : View.GONE);
        if (old3d) checkBox.setChecked(checked);
    }

    private boolean isLockFpsChecked() {
        if (view == null) return false;
        CheckBox checkBox = view.findViewById(R.id.CBGameEraLockFps);
        return checkBox != null && checkBox.getVisibility() == View.VISIBLE && checkBox.isChecked();
    }

    /**
     * 当前选中的预设。手动锁定的优先级最高：只要用户改过图形驱动，
     * 或者在设备适配页锁过预设会碰的变量，就一律退回「自定义」，不再悄悄套参数。
     */
    private String selectedEra() {
        if (view == null) return GameEraPreset.CUSTOM;
        Spinner spinner = view.findViewById(R.id.SGameEra);
        String era = ERA_VALUES[spinner.getSelectedItemPosition()];
        boolean driverChanged = driverPicker != null
            && !initialGraphicsDriver.equals(driverPicker.getGraphicsDriver());
        if (driverChanged || hasLockedEraKey()) {
            era = GameEraPreset.CUSTOM;
            if (spinner.getSelectedItemPosition() != ERA_CUSTOM_INDEX) {
                spinner.setSelection(ERA_CUSTOM_INDEX, false);
                Toast.makeText(getContext(), R.string.game_era_locked, Toast.LENGTH_SHORT).show();
            }
        }
        return era;
    }

    private boolean hasLockedEraKey() {
        final Context context = getContext();
        if (context == null) return false;
        try {
            OverrideStore store = DeviceProfileService.overrides(context);
            for (String key : GameEraPreset.controlledKeys()) if (store.isLocked(key)) return true;
        }
        catch (Exception e) {
            Log.w(TAG, "cannot read user locks for era preset", e);
        }
        return false;
    }

    // ---- 年代预设提示气泡 ----

    private void setupEraTip() {
        final View tip = view.findViewById(R.id.LLGameEraTip);
        if (tip == null) return;
        boolean seen = preferences.getBoolean(PREF_ERA_TIP_SEEN, false);
        tip.setVisibility(seen ? View.GONE : View.VISIBLE);
        view.findViewById(R.id.BTGameEraTipOk).setOnClickListener(v -> dismissEraTip());
    }

    private void dismissEraTip() {
        View tip = view.findViewById(R.id.LLGameEraTip);
        if (tip != null) tip.setVisibility(View.GONE);
        if (preferences != null) preferences.edit().putBoolean(PREF_ERA_TIP_SEEN, true).apply();
    }

    // ---- 硬盘目录（照抄原版驱动器页） ----

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == MainActivity.OPEN_DIRECTORY_REQUEST_CODE && resultCode == Activity.RESULT_OK && data != null) {
            String path = FileUtils.getFilePathFromUri(data.getData());
            if (path != null && openDirectoryCallback != null) openDirectoryCallback.call(path);
            openDirectoryCallback = null;
        }
    }

    private void setupDrives(final View view) {
        final Context context = getContext();
        if (context == null) return;

        // 默认折叠：页面够长了，需要映射硬盘时再展开。
        final View body = view.findViewById(R.id.LLDrivesBody);
        final TextView toggle = view.findViewById(R.id.TVDrivesToggle);
        view.findViewById(R.id.LLDrivesHeader).setOnClickListener(v -> {
            boolean expand = body.getVisibility() != View.VISIBLE;
            body.setVisibility(expand ? View.VISIBLE : View.GONE);
            toggle.setText(expand ? R.string.quick_setup_collapse : R.string.quick_setup_expand);
        });
        final LinearLayout parent = view.findViewById(R.id.LLDrives);
        final View emptyTextView = view.findViewById(R.id.TVDrivesEmptyText);
        final LayoutInflater inflater = LayoutInflater.from(context);
        final String[] driveLetters = new String[Container.MAX_DRIVE_LETTERS];
        for (int i = 0; i < driveLetters.length; i++) driveLetters[i] = ((char)(i + 68))+":";

        final Callback<Drive> addItem = (drive) -> {
            final View itemView = inflater.inflate(R.layout.drive_list_item, parent, false);
            Spinner spinner = itemView.findViewById(R.id.Spinner);
            spinner.setAdapter(new android.widget.ArrayAdapter<>(context,
                android.R.layout.simple_spinner_dropdown_item, driveLetters));
            AppUtils.setSpinnerSelectionFromValue(spinner, drive.letter+":");

            final EditText editText = itemView.findViewById(R.id.EditText);
            editText.setText(drive.path);

            itemView.findViewById(R.id.BTSearch).setOnClickListener((v) -> showDriveSearchPopupMenu(v, editText));
            itemView.findViewById(R.id.BTRemove).setOnClickListener((v) -> {
                parent.removeView(itemView);
                if (parent.getChildCount() == 0) emptyTextView.setVisibility(View.VISIBLE);
            });
            parent.addView(itemView);
            emptyTextView.setVisibility(View.GONE);
        };

        for (Drive drive : Container.drivesIterator(Container.DEFAULT_DRIVES)) addItem.call(drive);

        view.findViewById(R.id.BTAddDrive).setOnClickListener((v) -> {
            if (parent.getChildCount() >= Container.MAX_DRIVE_LETTERS) return;
            String nextLetter = driveLetters[parent.getChildCount()].substring(0, 1);
            addItem.call(new Drive(nextLetter, ""));
        });
    }

    /** 目录选择：打开目录 / 下载 / 内部存储，和原版驱动器页同一个菜单。 */
    private void showDriveSearchPopupMenu(View anchorView, final EditText editText) {
        final Activity activity = getActivity();
        if (activity == null) return;
        PopupMenu popupMenu = new PopupMenu(activity, anchorView);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) popupMenu.setForceShowIcon(true);
        popupMenu.inflate(R.menu.drive_search_popup_menu);
        // 和原版一样：定位子菜单里还能直接挂到别的容器的 C 盘。
        SubMenu subMenu = popupMenu.getMenu().findItem(R.id.menu_item_locations).getSubMenu();
        for (Container candidate : manager.getContainers()) {
            subMenu.add(0, 0, candidate.id, candidate.getName()+" (Drive C:)");
        }

        popupMenu.setOnMenuItemClickListener((menuItem) -> {
            int itemId = menuItem.getItemId();
            if (itemId == R.id.menu_item_open_directory) {
                openDirectoryCallback = (path) -> editText.setText(path);
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.fromFile(Environment.getExternalStorageDirectory()));
                startActivityForResult(intent, MainActivity.OPEN_DIRECTORY_REQUEST_CODE);
            }
            else if (itemId == R.id.menu_item_downloads) {
                editText.setText(AppUtils.DIRECTORY_DOWNLOADS);
            }
            else if (itemId == R.id.menu_item_internal_storage) {
                editText.setText(AppUtils.INTERNAL_STORAGE);
            }
            else {
                Container candidate = manager.getContainerById(menuItem.getOrder());
                if (candidate != null) editText.setText(candidate.getRootDir()+"/.wine/drive_c");
            }
            return true;
        });
        popupMenu.show();
    }

    /** 按原版规则拼成 "D:pathE:path"；空路径直接跳过。 */
    private String getDrives(View view) {
        LinearLayout parent = view.findViewById(R.id.LLDrives);
        if (parent == null) return Container.DEFAULT_DRIVES;
        StringBuilder drives = new StringBuilder();
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            Spinner spinner = child.findViewById(R.id.Spinner);
            EditText editText = child.findViewById(R.id.EditText);
            String path = editText.getText().toString().replace(":", "").trim();
            if (!path.isEmpty() && spinner.getSelectedItem() != null) {
                drives.append(spinner.getSelectedItem()).append(path);
            }
        }
        return drives.toString();
    }

    // ---- CPU 4 核亲和性开关 ----

    private void setupD8VKToggle() {
        final CheckBox checkBox = view.findViewById(R.id.CBD8VK);
        if (checkBox == null) return;
        checkBox.setChecked(GameEraPreset.DEFAULT_D8VK_ENABLED);
        checkBox.setOnCheckedChangeListener((buttonView, checked) ->
            updateD8VKWarning(checked));
        updateD8VKWarning(false);
    }

    private void updateD8VKWarning(boolean on) {
        if (view == null) return;
        TextView warning = view.findViewById(R.id.TVD8VKWarning);
        if (warning != null) warning.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private boolean isD8VKChecked() {
        if (view == null) return false;
        CheckBox checkBox = view.findViewById(R.id.CBD8VK);
        return checkBox != null && checkBox.isChecked();
    }

    private void setupBigCoreCard() {
        final CheckBox checkBox = view.findViewById(R.id.CBBigCore);
        checkBox.setChecked(preferences.getBoolean(DeviceProfileService.PREF_CPU_AFFINITY, true));
        checkBox.setOnCheckedChangeListener((buttonView, checked) -> updateBigCoreHint());
        updateBigCoreHint();
    }

    private void updateBigCoreHint() {
        if (view == null) return;
        final CheckBox checkBox = view.findViewById(R.id.CBBigCore);
        TextView hint = view.findViewById(R.id.TVBigCoreHint);
        if (affinityCoreList.isEmpty()) {
            // 读不到拓扑就禁用，但不改勾选状态：勾选值本身来自全局设置，
            // 一旦之后读到（缓存/权限恢复）就能直接沿用，不用用户再点一次。
            checkBox.setEnabled(false);
            hint.setText(R.string.quick_setup_big_core_unavailable);
            return;
        }
        checkBox.setEnabled(true);
        String shownList = affinityCoreList;
        // 只有在用户真的勾上时才提示"只用哪几个核"，否则保持原文案即可。
        String text = checkBox.isChecked()
            ? getString(R.string.quick_setup_big_core_on, shownList)
            : getString(R.string.quick_setup_big_core_hint);
        if (fingerprint != null
            && "1".equals(fingerprint.get(DeviceFingerprint.CPU_LOW_PERF))) {
            text += "\n" + com.winlator.deviceprofile.CpuTopology.LOW_PERF_WARNING;
        }
        hint.setText(text);
    }

    // ---- 创建 / 高级设置 ----

    private JSONObject buildData(String name, boolean applyAffinity) {
        JSONObject data = new JSONObject();
        try {
            data.put("name", name);
        }
        catch (Exception e) {
            Log.w(TAG, "cannot build container data", e);
        }
        if (applyAffinity && !affinityCoreList.isEmpty()) {
            try {
                data.put("cpuList", affinityCoreList);
                data.put("cpuListWoW64", affinityCoreList);
            }
            catch (Exception e) {
                Log.w(TAG, "cannot set cpu list", e);
            }
        }
        return data;
    }

    private void createContainer() {
        final Context context = getContext();
        if (context == null || view == null) return;

        final String name = ((EditText)view.findViewById(R.id.ETName)).getText().toString().trim();
        if (name.isEmpty()) {
            Toast.makeText(context, R.string.quick_setup_name_required, Toast.LENGTH_SHORT).show();
            return;
        }

        final boolean applyAffinity = ((CheckBox)view.findViewById(R.id.CBBigCore)).isChecked();
        final Spinner sWinVersion = view.findViewById(R.id.SWinVersion);
        final int winVersionIndex = sWinVersion.getSelectedItemPosition();

        try {
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "create: begin name=" + name);
            // 设备黑名单：这台机器上"一开就崩"的驱动/选项，先在创建前拦住。
            // D8VK 现在是用户可选的实验开关，必须按控件的真实值参与黑名单判断。
            if (!blacklistBypass) {
                final String currentDriver = driverPicker.getGraphicsDriver();
                final String currentD8vk = isD8VKChecked() ? "1" : "0";
                final java.util.List<DeviceBlacklist.Issue> issues =
                    DeviceBlacklist.check(context, currentDriver, currentD8vk);
                if (!issues.isEmpty()) {
                    final String fixedDriver = DeviceBlacklist.applySuggestions(issues, currentDriver);
                    final String fixedD8vk = DeviceBlacklist.applyD8VK(issues, currentD8vk);
                    final boolean hasD8vkIssue = DeviceBlacklist.hasD8VKIssue(issues);
                    DeviceProfileFileLogger.info(DeviceProfileFileLogger.UI,
                        "blacklist hit on create: driver=" + currentDriver + " issues=" + issues.size());
                    IncompatibilityDialog.show(
                        getActivity() != null ? getActivity() : context,
                        issues,
                        () -> {
                            driverPicker.setGraphicsDriver(fixedDriver);
                            if (hasD8vkIssue) {
                                CheckBox cb = view.findViewById(R.id.CBD8VK);
                                if (cb != null) cb.setChecked("1".equals(fixedD8vk));
                            }
                            DeviceProfileFileLogger.info(DeviceProfileFileLogger.UI,
                                "blacklist autofix on create: driver " + currentDriver + " -> " + fixedDriver);
                            boolean changed = !fixedDriver.equals(currentDriver)
                                || (hasD8vkIssue && !fixedD8vk.equals(currentD8vk));
                            if (!changed) {
                                Toast.makeText(context, "这条没有可自动修改的项，请手动调整后创建",
                                    Toast.LENGTH_LONG).show();
                                return;
                            }
                            Toast.makeText(context,
                                "已自动调整，正在创建…", Toast.LENGTH_LONG).show();
                            // 控件已改好，立刻重走创建流程，不让用户猜"到底改没改"。
                            view.postDelayed(() -> createContainer(), 250);
                        },
                        () -> {
                            blacklistBypass = true;
                            createContainer();
                        });
                    return;
                }
            }
            String era = selectedEra();
            JSONObject data = buildData(name, applyAffinity);
            if (!applyAffinity) {
                // 用户取消勾选时显式写空，防止随后的设备规则又把它补成 4 核。
                data.put("cpuList", "");
                data.put("cpuListWoW64", "");
            }
            data.put("screenSize", ContainerDetailFragment.getScreenSize(view));
            data.put("graphicsDriver", driverPicker.getGraphicsDriver());
            data.put("graphicsDriverConfig", driverPicker.getGraphicsDriverConfig());
            data.put("drives", getDrives(view));
            // 页面上能看到的 Windows 版本：预设会覆盖它（预设为主），但自定义档沿用用户选择。
            data.put("winVersion", selectedWinVersion());
            data.put("d8vk", isD8VKChecked() ? "1" : "0");
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                "create: data built driver=" + data.optString("graphicsDriver"));
            // 先套年代预设（预设为主，覆盖分辨率/系统版本/包装器/显存/可选锁帧），
            // 再让设备规则补 env，两边看到的才是同一份结果。
            ContainerProfileHelper.applyEra(data, era, isLockFpsChecked(), socFamily(), physicalRamMb());
            if (!era.isEmpty()) data.put("gameEra", era);
            // 预设改完驱动之后再过一遍黑名单：弹窗发生在套预设之前，
            // 预设如果改出一个本机必崩的组合，刚才那次确认就被绕过去了。
            String[] safe = ContainerProfileHelper.enforceBlacklist(context,
                data.optString("graphicsDriver", ""), data.optString("d8vk", "0"));
            data.put("graphicsDriver", safe[0]);
            data.put("d8vk", safe[1]);
            if (!safe[1].equals(isD8VKChecked() ? "1" : "0")) {
                CheckBox cb = view.findViewById(R.id.CBD8VK);
                if (cb != null) cb.setChecked("1".equals(safe[1]));
            }
            // 预设写进去的显存上限要同步回控件，点开 Turnip 配置才会显示 1 GB。
            driverPicker.setGraphicsDriverConfig(data.optString("graphicsDriverConfig", ""));
            // 年代预设可能换 OpenGL 驱动（怀旧→VirGL），下拉框也得跟着变，界面和落盘才一致。
            String eraDriver = data.optString("graphicsDriver", "");
            if (!eraDriver.isEmpty()) driverPicker.setGraphicsDriver(eraDriver);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "create: era applied era=" + era);

            OptimizationPlan resolved = ContainerProfileHelper.planFor(context, data);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "create: plan resolved");
            ContainerProfileHelper.apply(context, data, resolved);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                "create: plan applied driver=" + data.optString("graphicsDriver"));

            preloaderDialog.show(R.string.creating_container);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "create: manager call");
            manager.createContainerAsync(data, (container) -> {
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                    "create: manager callback container=" + (container != null));
                if (container != null) {
                    // D8VK 是实验开关，存在容器 extra（容器 JSON 不认这个键）。
                    container.putExtra("d8vk", data.optString("d8vk", "0"));
                    // 鼠标始终在最上层：默认关，用户勾了才写 1。
                    container.putExtra("alwaysShowCursor",
                        isAlwaysShowCursorChecked() ? "1" : "0");
                    // 简易页选了 Windows 版本就直接写进注册表，否则要等用户进高级页才生效。
                    // 按 identifier 而不是下标：applyEra 可能已经改过 data 里的 winVersion。
                    String winVersion = data.optString("winVersion", "");
                    if (!winVersion.isEmpty()) {
                        ContainerDetailFragment.applyWinVersionIdentifier(container, winVersion);
                    }
                    else {
                        applyWinVersion(container, winVersionIndex);
                    }
                    container.saveData();
                }
                preloaderDialog.close();
                if (getActivity() != null) getActivity().onBackPressed();
            });
        }
        catch (Throwable e) {
            preloaderDialog.close();
            Log.w(TAG, "create container failed", e);
            DeviceProfileFileLogger.error(DeviceProfileFileLogger.LAUNCH, "create: failed", e);
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            Toast.makeText(context, "创建失败：" + detail, Toast.LENGTH_LONG).show();
        }
    }

    /** 鼠标始终在最上层（默认关＝原版行为）。 */
    private boolean isAlwaysShowCursorChecked() {
        if (view == null) return false;
        CheckBox checkBox = view.findViewById(R.id.CBAlwaysShowCursor);
        return checkBox != null && checkBox.isChecked();
    }

    /** 简易页当前选中的 Windows 版本 identifier。 */
    private String selectedWinVersion() {
        if (view == null) return "";
        Spinner sWinVersion = view.findViewById(R.id.SWinVersion);
        if (sWinVersion == null || sWinVersion.getAdapter() == null) return "";
        int position = sWinVersion.getSelectedItemPosition();
        WinVersions.WinVersion[] versions = WinVersions.getWinVersions();
        if (position < 0 || position >= versions.length) return "";
        return versions[position].version;
    }

    private static void applyWinVersion(Container container, int index) {
        if (index < 0 || index >= WinVersions.getWinVersions().length) return;
        try {
            WineUtils.setWinVersion(container, index);
            container.saveData();
        }
        catch (Exception e) {
            Log.w(TAG, "cannot apply windows version to new container", e);
        }
    }

    /** 高级设置：带着已经填好的名称/分辨率进完整页面，不让用户重填一遍。 */
    private void openAdvanced(String name) {
        FragmentManager fragmentManager = getParentFragmentManager();
        ContainerDetailFragment detail = ContainerDetailFragment.forCreateWithPrefill(
            name, view != null ? ContainerDetailFragment.getScreenSize(view) : Container.DEFAULT_SCREEN_SIZE,
            selectedEra());
        fragmentManager.beginTransaction()
            .replace(R.id.FLFragmentContainer, detail)
            .commit();
    }
}
