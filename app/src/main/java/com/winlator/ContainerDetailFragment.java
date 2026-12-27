package com.winlator;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.SubMenu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.preference.PreferenceManager;

import com.winlator.box64.Box64Preset;
import com.winlator.box64.Box64PresetManager;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.container.Drive;
import com.winlator.container.GraphicsDrivers;
import com.winlator.contentdialog.AddEnvVarDialog;
import com.winlator.contentdialog.AudioDriverConfigDialog;
import com.winlator.contentdialog.ContentDialog;
import com.winlator.contentdialog.VortekConfigDialog;
import com.winlator.core.AppUtils;
import com.winlator.core.Callback;
import com.winlator.widget.TaggedSelectionBox;
import com.winlator.container.DXWrapperPicker;
import com.winlator.container.DXWrappers;
import com.winlator.core.EnvVars;
import com.winlator.core.FileUtils;
import com.winlator.container.GraphicsDriverPicker;
import com.winlator.core.DefaultVersion;
import com.winlator.core.KeyValueSet;
import com.winlator.core.PreloaderDialog;
import com.winlator.core.StringUtils;
import com.winlator.core.WineInfo;
import com.winlator.core.WineInstaller;
import com.winlator.core.WineRegistryEditor;
import com.winlator.core.WineThemeManager;
import com.winlator.core.WineUtils;
import com.winlator.deviceprofile.Action;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.GameEraPreset;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.deviceprofile.PlanApplier;
import com.winlator.deviceprofile.RuleSet;
import com.winlator.widget.CPUListView;
import com.winlator.widget.ColorPickerView;
import com.winlator.widget.EnvVarsView;
import com.winlator.widget.FrameRating;
import com.winlator.widget.ImagePickerView;
import com.winlator.widget.SeekBar;
import com.winlator.win32.MSLogFont;
import com.winlator.win32.WinVersions;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ContainerDetailFragment extends Fragment {
    private static final String TAG_DEVICE_PROFILE = "DeviceProfile";
    private static final int MENU_DEVICE_PREVIEW = 0x44500001;
    private static final int MENU_DEVICE_ROLLBACK = 0x44500002;
    private static final ExecutorService DEVICE_PROFILE_EXECUTOR = Executors.newSingleThreadExecutor();
    private ContainerManager manager;
    private final int containerId;
    private Container container;
    private PreloaderDialog preloaderDialog;
    private Callback<String> openDirectoryCallback;
    /** 环境变量页；年代预设选中时要把 env 直接写进这一页，让用户当场看到。 */
    private EnvVarsView envVarsView;
    /** 用户在详情页亲手选过年代预设：这时才允许覆盖他已手改的 env。 */
    private boolean eraUserSelected;

    public ContainerDetailFragment() {
        this(0);
    }

    public ContainerDetailFragment(int containerId) {
        this.containerId = containerId;
    }

    /** 简易设置页点"高级设置"时带过来的值，避免让用户重填名称和分辨率。 */
    private String prefillName;
    private String prefillScreenSize;
    private String prefillGameEra;
    /** 与 layout 里 era_entries 的顺序一一对应。 */
    private static final String[] ERA_VALUES = {
        com.winlator.deviceprofile.GameEraPreset.OLD_3D,
        com.winlator.deviceprofile.GameEraPreset.ANY_2D,
        com.winlator.deviceprofile.GameEraPreset.NEW_3D,
        com.winlator.deviceprofile.GameEraPreset.CUSTOM
    };
    private static final int ERA_CUSTOM_INDEX = ERA_VALUES.length - 1;

    public static ContainerDetailFragment forCreateWithPrefill(String name, String screenSize) {
        return forCreateWithPrefill(name, screenSize, null);
    }

    /** 简易页把年代预设一起带过来：用户只改个别项时，其余参数仍然按这个年代走。 */
    public static ContainerDetailFragment forCreateWithPrefill(String name, String screenSize, String gameEra) {
        ContainerDetailFragment fragment = new ContainerDetailFragment();
        fragment.prefillName = name;
        fragment.prefillScreenSize = screenSize;
        fragment.prefillGameEra = gameEra;
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        preloaderDialog = new PreloaderDialog(getActivity());
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        if (requestCode == MainActivity.OPEN_DIRECTORY_REQUEST_CODE && resultCode == Activity.RESULT_OK) {
            if (data != null) {
                String path = FileUtils.getFilePathFromUri(data.getData());
                if (path != null && openDirectoryCallback != null) openDirectoryCallback.call(path);
            }
            openDirectoryCallback = null;
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ((AppCompatActivity)getActivity()).getSupportActionBar().setTitle(isEditMode() ? R.string.edit_container : R.string.new_container);
    }

    public boolean isEditMode() {
        return container != null;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup root, @Nullable Bundle savedInstanceState) {
        final Context context = getContext();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        final View view = inflater.inflate(R.layout.container_detail_fragment, root, false);
        manager = new ContainerManager(context);
        container = containerId > 0 ? manager.getContainerById(containerId) : null;

        if (!isEditMode()) warmUpDeviceFingerprint(context);

        final EditText etName = view.findViewById(R.id.ETName);

        if (isEditMode()) {
            etName.setText(container.getName());
        }
        else if (prefillName != null && !prefillName.trim().isEmpty()) {
            etName.setText(prefillName);
            etName.setSelection(etName.getText().length());
        }
        else etName.setText(getString(R.string.container)+"-"+manager.getNextContainerId());

        final ArrayList<WineInfo> wineInfos = WineInstaller.getInstalledWineInfos(context);
        final Spinner sWineVersion = view.findViewById(R.id.SWineVersion);
        if (wineInfos.size() > 1) loadWineVersionSpinner(view, sWineVersion, wineInfos);

        loadScreenSizeSpinner(view, isEditMode() ? container.getScreenSize()
            : (prefillScreenSize != null && !prefillScreenSize.isEmpty() ? prefillScreenSize : Container.DEFAULT_SCREEN_SIZE));

        final String oldGraphicsDriverConfig = isEditMode() ? container.getGraphicsDriverConfig() : "";
        String selectedGraphicsDriver = isEditMode() ? container.getGraphicsDriver() : GraphicsDrivers.getDefaultDriver(context);
        GraphicsDriverPicker graphicsDriverPicker = new GraphicsDriverPicker(view.findViewById(R.id.LLGraphicsDriver), selectedGraphicsDriver, oldGraphicsDriverConfig);

        String oldDXWrapperConfig = isEditMode() ? container.getDXWrapperConfig() : "";
        String selectedDXWrapper = isEditMode() ? container.getDXWrapper() : Container.DEFAULT_DXWRAPPER;
        DXWrapperPicker dxwrapperPicker = new DXWrapperPicker(view.findViewById(R.id.LLDXWrapper), graphicsDriverPicker, selectedDXWrapper, oldDXWrapperConfig);

        view.findViewById(R.id.BTHelpDXWrapper).setOnClickListener((v) -> AppUtils.showHelpBox(context, v, R.string.dxwrapper_help_content));

        Spinner sAudioDriver = view.findViewById(R.id.SAudioDriver);
        AppUtils.setSpinnerSelectionFromIdentifier(sAudioDriver, isEditMode() ? container.getAudioDriver() : Container.DEFAULT_AUDIO_DRIVER);

        final View vAudioDriverConfig = view.findViewById(R.id.BTAudioDriverConfig);
        vAudioDriverConfig.setTag(isEditMode() ? container.getAudioDriverConfig() : "");
        vAudioDriverConfig.setOnClickListener((v) -> (new AudioDriverConfigDialog(v)).show());

        final Spinner sHUDMode = view.findViewById(R.id.SHUDMode);
        sHUDMode.setSelection(isEditMode() ? container.getHUDMode() : FrameRating.Mode.DISABLED.ordinal());

        final Spinner sStartupSelection = view.findViewById(R.id.SStartupSelection);
        byte oldStartupSelection = isEditMode() ? container.getStartupSelection() : -1;
        sStartupSelection.setSelection(oldStartupSelection != -1 ? oldStartupSelection : Container.STARTUP_SELECTION_ESSENTIAL);

        final Spinner sWinVersion = view.findViewById(R.id.SWinVersion);
        sWinVersion.setTag((byte)-1);
        // 年代预设要能改 Windows 版本，所以这里不再延迟到高级页才加载。
        // 但只有注册表存在时才读：损坏/缺失的 system.reg 会让 loadSpinner 的后台线程抛异常，
        // 表现就是"点开某个容器设置直接闪退/打不开"。
        if (container == null || new File(container.getRootDir(), ".wine/system.reg").isFile()) {
            WinVersions.loadSpinner(container, sWinVersion);
        }
        setupD8VKToggle(view);
        setupAlwaysShowCursorToggle(view);

        final Spinner sBox64Preset = view.findViewById(R.id.SBox64Preset);
        Box64PresetManager.loadSpinner(sBox64Preset, isEditMode() ? container.getBox64Preset() : preferences.getString("box64_preset", Box64Preset.DEFAULT));

        final CPUListView cpuListView = view.findViewById(R.id.CPUListView);
        final CPUListView cpuListViewWoW64 = view.findViewById(R.id.CPUListViewWoW64);

        cpuListView.setCheckedCPUList(isEditMode() ? container.getCPUList(true) : Container.getFallbackCPUList());
        cpuListViewWoW64.setCheckedCPUList(isEditMode() ? container.getCPUListWoW64(true) : Container.getFallbackCPUList());
        applyDefaultCpuAffinity(view, cpuListView, cpuListViewWoW64);

        showDeviceAdaptSummary(view);

        createWineConfigurationTab(view);
        envVarsView = createEnvVarsTab(view);
        // 年代控件最后初始化：它需要 env 页和驱动/包装器 picker 都在，才能在用户选档时
        // 一次性把预设真正写进所有控件；旧容器打开时不主动改任何已保存字段。
        setupGameEra(view, sWinVersion, graphicsDriverPicker, dxwrapperPicker);
        createWinComponentsTab(view, isEditMode() ? container.getWinComponents() : Container.DEFAULT_WINCOMPONENTS);
        createDrivesTab(view);

        AppUtils.setupTabLayout(view, R.id.TabLayout, (tabResId) -> {
            if (tabResId == R.id.LLTabAdvanced) if (getIntTag(sWinVersion, -1) == -1) WinVersions.loadSpinner(container, sWinVersion);
        }, R.id.LLTabWineConfiguration, R.id.LLTabWinComponents, R.id.LLTabEnvVars, R.id.LLTabDrives, R.id.LLTabAdvanced);

        view.findViewById(R.id.BTConfirm).setOnClickListener((v) -> {
            try {
                // 黑名单只记录日志，不再弹窗、不拦保存、不自动改设置。
                ContainerProfileHelper.logBlacklist(getContext(),
                    graphicsDriverPicker.getGraphicsDriver(), d8vkForBlacklist(view),
                    isEditMode() ? "edit" : "new");
                String name = etName.getText().toString();
                String screenSize = getScreenSize(view);
                String envVars = envVarsView.getEnvVars();
                String graphicsDriver = graphicsDriverPicker.getGraphicsDriver();
                String dxwrapper = dxwrapperPicker.getDXWrapper();
                String dxwrapperConfig = dxwrapperPicker.getDXWrapperConfig();
                String graphicsDriverConfig = graphicsDriverPicker.getGraphicsDriverConfig();
                String audioDriverConfig = vAudioDriverConfig.getTag().toString();
                String audioDriver = StringUtils.parseIdentifier(sAudioDriver.getSelectedItem());
                String wincomponents = getWinComponents(view);
                String drives = getDrives(view);
                byte hudMode = (byte)sHUDMode.getSelectedItemPosition();
                String cpuList = cpuListView.getCheckedCPUListAsString();
                String cpuListWoW64 = cpuListViewWoW64.getCheckedCPUListAsString();
                byte startupSelection = (byte)sStartupSelection.getSelectedItemPosition();
                String box64Preset = Box64PresetManager.getSpinnerSelectedId(sBox64Preset);
                String desktopTheme = getDesktopTheme(view);

                final String gameEra = selectedEra(view);

                if (isEditMode()) {
                    // 预设只在用户切换年代时立即应用；普通保存不再重套整套矩阵，
                    // 这样用户随后手改的驱动、包装器、显存、env 都会保留。
                    // 唯一需要在保存时跟随控件同步的是 30 帧勾选框。
                    if (GameEraPreset.OLD_3D.equals(GameEraPreset.normalize(gameEra))) {
                        JSONObject frameData = new JSONObject();
                        frameData.put("dxwrapperConfig", dxwrapperConfig);
                        ContainerProfileHelper.applyFrameRateLimit(frameData, gameEra,
                            isLockFpsChecked(view));
                        dxwrapperConfig = frameData.optString("dxwrapperConfig", dxwrapperConfig);
                    }

                    container.setGameEra(gameEra);
                    // D8VK 以控件为准；黑名单只写日志，不再强制关闭。
                    CheckBox cbD8VK = view.findViewById(R.id.CBD8VK);
                    if (cbD8VK != null) {
                        container.putExtra("d8vk", cbD8VK.isChecked() ? "1" : "0");
                    }
                    // 鼠标开关和 D8VK 无关，编辑容器时无条件落盘。
                    if (isEditMode() && container != null) {
                        container.putExtra("alwaysShowCursor",
                            isAlwaysShowCursorChecked(view) ? "1" : "0");
                    }
                    container.setName(name);
                    container.setScreenSize(screenSize);
                    container.setEnvVars(envVars);
                    container.setCPUList(cpuList);
                    container.setCPUListWoW64(cpuListWoW64);
                    container.setGraphicsDriver(graphicsDriver);
                    container.setDXWrapper(dxwrapper);
                    container.setDXWrapperConfig(dxwrapperConfig);
                    container.setGraphicsDriverConfig(graphicsDriverConfig);
                    container.setAudioDriver(audioDriver);
                    container.setAudioDriverConfig(audioDriverConfig);
                    container.setWinComponents(wincomponents);
                    container.setDrives(drives);
                    container.setHUDMode(hudMode);
                    container.setStartupSelection(startupSelection);
                    container.setBox64Preset(box64Preset);
                    container.setDesktopTheme(desktopTheme);
                    container.saveData();

                    saveWineRegistryKeys(view);

                    // graphicsDriver 是 "vulkan,opengl" 复合串，equals(VORTEK) 永远为 false，
                    // 所以以前改了 Vortek 配置也不会提示重启。只比较 Vulkan 段。
                    boolean requireRestart = GraphicsDrivers.VORTEK.equals(GraphicsDrivers.parseIdentifiers(graphicsDriver)[0])
                        && VortekConfigDialog.isRequireRestart(oldGraphicsDriverConfig, graphicsDriverConfig);
                    if (requireRestart) ContentDialog.confirm(context, R.string.the_settings_have_been_changed_do_you_want_to_restart_the_app, () -> AppUtils.restartApplication(context));

                    getActivity().onBackPressed();
                }
                else {
                    JSONObject data = new JSONObject();
                    data.put("name", name);
                    data.put("screenSize", screenSize);
                    data.put("envVars", envVars);
                    data.put("cpuList", cpuList);
                    data.put("cpuListWoW64", cpuListWoW64);
                    data.put("graphicsDriver", graphicsDriver);
                    data.put("dxwrapper", dxwrapper);
                    data.put("dxwrapperConfig", dxwrapperConfig);
                    data.put("graphicsDriverConfig", graphicsDriverConfig);
                    data.put("audioDriver", audioDriver);
                    data.put("audioDriverConfig", audioDriverConfig);
                    data.put("wincomponents", wincomponents);
                    data.put("drives", drives);
                    data.put("hudMode", hudMode);
                    data.put("startupSelection", startupSelection);
                    data.put("box64Preset", box64Preset);
                    data.put("desktopTheme", desktopTheme);
                    // 页面上用户看到的 Windows 版本：预设会再覆盖它（预设为主）。
                    data.put("winVersion", selectedWinVersion(view));

                    if (wineInfos.size() > 1) {
                        data.put("wineVersion", wineInfos.get(sWineVersion.getSelectedItemPosition()).identifier());
                    }

                    data.put("alwaysShowCursor", isAlwaysShowCursorChecked(view) ? "1" : "0");
                    data.put("d8vk", d8vkForBlacklist(view));

                    // 预设已在用户选档时写进控件；这里只落用户最终看到的值。
                    // 新建的 30 帧勾选框仍通过 DXVK maxFrameRate 同步。
                    data.put("gameEra", gameEra);
                    if (GameEraPreset.OLD_3D.equals(GameEraPreset.normalize(gameEra))) {
                        ContainerProfileHelper.applyFrameRateLimit(data, gameEra,
                            isLockFpsChecked(view));
                    }
                    createContainerWithDeviceProfile(data);
                }
            }
            catch (JSONException e) {}
        });
        return view;
    }

    /**
     * 后台线程预热指纹（可能触发 EGL 探测），避免在点击"确认"时阻塞 UI 线程。
     * DeviceProfileService 内部会缓存结果，apply 阶段只读缓存。
     */
    private static void warmUpDeviceFingerprint(Context context) {
        if (context == null) return;
        final Context appContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        DEVICE_PROFILE_EXECUTOR.execute(() -> {
            try {
                DeviceFingerprint fingerprint = DeviceProfileService.getFingerprint(appContext);
                Log.d(TAG_DEVICE_PROFILE, "fingerprint warmed, complete="+fingerprint.isComplete());
            }
            catch (Exception e) {
                Log.w(TAG_DEVICE_PROFILE, "fingerprint warm-up failed", e);
            }
        });
    }

    /**
     * 设备物理内存（MB），0 = 指纹还没采到。
     * 显存上限按它兜底：物理内存吃紧时取"物理内存 1/4"与年代值里更小的那个。
     */
    private int physicalRamMb() {
        Context context = getContext();
        if (context == null) return 0;
        try {
            Context appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
            com.winlator.deviceprofile.DeviceFingerprint fp =
                com.winlator.deviceprofile.DeviceProfileService.getFingerprint(appContext);
            if (fp == null) return 0;
            return Integer.parseInt(fp.get(
                com.winlator.deviceprofile.DeviceFingerprint.RAM_MB).trim());
        }
        catch (RuntimeException e) {
            return 0;
        }
    }

    /**
     * 这台设备是 Adreno 还是非 Adreno 安全路线。指纹可能还没采完（异步预热），
     * 读不到就按非 Adreno 处理，禁止猜 Adreno。
     */
    private String socFamily() {
        Context context = getContext();
        if (context == null) return com.winlator.deviceprofile.GameEraPreset.SOC_NON_ADRENO;
        try {
            Context appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
            String family = com.winlator.deviceprofile.GameEraPreset.socFamily(
                com.winlator.deviceprofile.DeviceProfileService.getFingerprint(appContext));
            if (!family.isEmpty()) return family;
            // 指纹还没预热完（异步采集）：直接用 GL 探针值走唯一路线判定。
            return com.winlator.deviceprofile.GameEraPreset.socFamily(
                com.winlator.core.GPUHelper.glGetRenderer(appContext),
                com.winlator.core.GPUHelper.glGetVendor(appContext), 0, "");
        }
        catch (Exception e) {
            return com.winlator.deviceprofile.GameEraPreset.SOC_NON_ADRENO;
        }
    }

    /** 新建容器：dry-run 预览 -> 用户确认 -> 备份/应用/审计/回读校验 -> 真正创建。 */
    private void createContainerWithDeviceProfile(final JSONObject data) {
        final Context context = getContext();
        if (context == null) {
            startContainerCreation(data);
            return;
        }

        final OptimizationPlan plan = planForNewContainer(context, data);
        if (plan == null) {
            startContainerCreation(data);
            return;
        }

        if (plan.actions().isEmpty()) {
            Log.i(TAG_DEVICE_PROFILE, "no device-profile actions, creating container with original defaults");
            startContainerCreation(data);
            return;
        }

        new AlertDialog.Builder(context)
            .setTitle("设备优化预览")
            .setMessage(deviceProfilePreviewText(plan))
            .setPositiveButton("应用并创建", (dialog, which) -> {
                applyDeviceProfileToNewContainer(data, plan);
                startContainerCreation(data);
            })
            .setNegativeButton("取消", (dialog, which) -> Log.i(TAG_DEVICE_PROFILE, "device profile cancelled by user, container not created"))
            .show();
    }

    /**
     * 编辑已有容器时，把设备适配实际会生效的参数显示在顶部。
     * 规则是"页面显示 = 后端真实结果"：同一份 resolve、同一份文本。
     */
    private void showDeviceAdaptSummary(final View view) {
        final TextView summary = view.findViewById(R.id.TVDeviceAdaptSummary);
        if (summary == null || !isEditMode() || container == null) return;

        summary.setVisibility(View.VISIBLE);
        summary.setText("设备适配：读取中…");

        final Context appContext = getContext() != null ? getContext().getApplicationContext() : null;
        if (appContext == null) return;

        DEVICE_PROFILE_EXECUTOR.execute(() -> {
            try {
                Map<String, String> facts = new HashMap<>();
                String driver = container.getGraphicsDriver();
                if (driver != null && !driver.isEmpty()) facts.put(DeviceFingerprint.PRIMARY_DRIVER, driver);
                String dxwrapperRaw = container.getDXWrapperConfig();
                KeyValueSet dxwrapperConfig = new KeyValueSet(dxwrapperRaw == null ? "" : dxwrapperRaw);
                String dxvkVersion = dxwrapperConfig.get("version");
                if (!dxvkVersion.isEmpty()) facts.put(DeviceFingerprint.DXVK_VERSION, dxvkVersion);

                final OptimizationPlan plan = DeviceProfileService.resolve(appContext, facts, "container-edit");
                final String text = ContainerProfileHelper.actionSummary(plan);

                view.post(() -> {
                    if (!isAdded() || summary == null) return;
                    summary.setText("设备适配：" + text
                        + (ContainerProfileHelper.warnings(plan).isEmpty() ? "" : " ⚠"));
                    summary.setOnClickListener(v -> showDeviceAdaptDialog(plan));
                });
            }
            catch (Exception e) {
                Log.w(TAG_DEVICE_PROFILE, "device adapt summary failed", e);
            }
        });
    }

    private void showDeviceAdaptDialog(OptimizationPlan plan) {
        Context context = getContext();
        if (context == null) return;
        new AlertDialog.Builder(context)
            .setTitle("设备适配")
            .setMessage(ContainerProfileHelper.previewText(plan))
            .setPositiveButton(android.R.string.ok, null)
            .show();
    }

    /** 规则落地统一走 ContainerProfileHelper，和简易设置页保证同一份结果。 */
    private OptimizationPlan planForNewContainer(Context context, JSONObject data) {
        return ContainerProfileHelper.planFor(context, data);
    }

    private void startContainerCreation(final JSONObject data) {
        preloaderDialog.show(R.string.creating_container);
        final String winVersion = data != null ? data.optString("winVersion", "") : "";
        final String d8vk = data != null ? data.optString("d8vk", "") : "";
        manager.createContainerAsync(data, (container) -> {
            if (container != null) {
                this.container = container;
                // 这两项不在 container.json 里（一个是注册表、一个是 extra），
                // 建完容器必须补写，否则新建流程里预设永远是"看得见、落不下"。
                if (!d8vk.isEmpty()) container.putExtra("d8vk", d8vk);
                if (data != null) {
                    container.putExtra("alwaysShowCursor",
                        data.optString("alwaysShowCursor", "0"));
                }
                if (!winVersion.isEmpty()) {
                    applyWinVersionIdentifier(container, winVersion);
                    container.saveData();
                }
                View currentView = getView();
                if (currentView != null) saveWineRegistryKeys(currentView);
            }
            preloaderDialog.close();
            if (getActivity() != null) getActivity().onBackPressed();
        });
    }

    /** 页面上的 Windows 版本 identifier（选不到就返回空串）。 */
    private static String selectedWinVersion(View view) {
        if (view == null) return "";
        Spinner sWinVersion = view.findViewById(R.id.SWinVersion);
        if (sWinVersion == null || sWinVersion.getAdapter() == null) return "";
        int position = sWinVersion.getSelectedItemPosition();
        WinVersions.WinVersion[] versions = WinVersions.getWinVersions();
        if (position < 0 || position >= versions.length) return "";
        return versions[position].version;
    }

    /**
     * 按 identifier 把 Windows 版本写进容器注册表。
     * 只在 .wine/system.reg 已经存在时写：新建容器由 container_pattern 提供，
     * 万一缺失也绝不凭空造一个空注册表出来（那会让 wine 认为 prefix 已初始化）。
     */
    static void applyWinVersionIdentifier(Container container, String identifier) {
        if (container == null || identifier == null || identifier.trim().isEmpty()) return;
        int index = WinVersions.indexOf(identifier);
        if (index < 0) return;
        File systemRegFile = new File(container.getRootDir(), ".wine/system.reg");
        if (!systemRegFile.isFile()) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.LAUNCH,
                "win version skipped: no system.reg for container " + container.id);
            return;
        }
        try {
            WineUtils.setWinVersion(container, index);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                "win version applied: " + identifier + " container=" + container.id);
        }
        catch (Throwable e) {
            // 注册表写失败不能连累整个保存流程：容器参数照样要落盘。
            DeviceProfileFileLogger.error(DeviceProfileFileLogger.LAUNCH,
                "win version apply failed: " + identifier, e);
        }
    }

    private String deviceProfilePreviewText(OptimizationPlan plan) {
        return ContainerProfileHelper.previewText(plan);
    }

    /**
     * 只填空缺键：用户/原有默认已决定的字段一律跳过。
     * env 类动作交给 PlanApplier（备份 -> 写 -> 审计 -> 回读校验），失败只记日志不中断创建。
     */
    private void applyDeviceProfileToNewContainer(JSONObject data, OptimizationPlan plan) {
        final Context context = getContext();
        if (context == null) return;
        ContainerProfileHelper.apply(context, data, plan);
    }

    /**
     * 读取 View 上的整数 tag。tag 可能是 Byte/Integer 等不同包装类型，
     * 直接 (int) 强转会抛 ClassCastException（Byte cannot be cast to Integer）。
     */
    private static int getIntTag(View view, int fallback) {
        Object tag = view != null ? view.getTag() : null;
        return tag instanceof Number ? ((Number)tag).intValue() : fallback;
    }

    private void saveWineRegistryKeys(View view) {
        File userRegFile = new File(container.getRootDir(), ".wine/user.reg");
        try (WineRegistryEditor registryEditor = new WineRegistryEditor(userRegFile)) {
            Spinner sSystemFont = view.findViewById(R.id.SSystemFont);
            WineUtils.setSystemFont(registryEditor, sSystemFont.getSelectedItem().toString());

            SeekBar sbLogPixels = view.findViewById(R.id.SBLogPixels);
            registryEditor.setDwordValue("Control Panel\\Desktop", "LogPixels", (int)sbLogPixels.getValue());

            Spinner sMouseWarpOverride = view.findViewById(R.id.SMouseWarpOverride);
            String mouseWarpOverride = sMouseWarpOverride.getSelectedItem() != null ? sMouseWarpOverride.getSelectedItem().toString() : "disable";
            registryEditor.setStringValue("Software\\Wine\\DirectInput", "MouseWarpOverride", mouseWarpOverride);

            registryEditor.setStringValue("Software\\Wine\\Direct3D", "shader_backend", "glsl");
            registryEditor.setStringValue("Software\\Wine\\Direct3D", "UseGLSL", "enabled");
        }

        Spinner sWinVersion = view.findViewById(R.id.SWinVersion);
        int oldPosition = getIntTag(sWinVersion, -1);
        if (oldPosition != -1) {
            int newPosition = sWinVersion.getSelectedItemPosition();
            if (oldPosition != newPosition) WineUtils.setWinVersion(container, newPosition);
        }
    }

    // ---- 游戏年代预设 ----

    /**
     * 新建容器时 CPU 亲和性默认开启：后台读一次指纹，按新算法回填 native / WoW64。
     * 读不到拓扑就保持全部核心，不猜。
     */
    private void applyDefaultCpuAffinity(final View view, final CPUListView cpuListView,
                                         final CPUListView cpuListViewWoW64) {
        if (isEditMode()) return;
        final Context context = getContext();
        if (context == null || !DeviceProfileService.cpuAffinityEnabled(context)) return;
        final Context appContext = context.getApplicationContext() != null
            ? context.getApplicationContext() : context;
        DEVICE_PROFILE_EXECUTOR.execute(() -> {
            final String cores = DeviceProfileService.buildAffinityCsv(
                DeviceProfileService.getFingerprint(appContext));
            if (cores.isEmpty()) return;
            view.post(() -> {
                if (!isAdded() || view.getParent() == null) return;
                cpuListView.setCheckedCPUList(cores);
                cpuListViewWoW64.setCheckedCPUList(cores);
            });
        });
    }

    private void setupGameEra(final View view, final Spinner sWinVersion,
                              final GraphicsDriverPicker graphicsDriverPicker,
                              final DXWrapperPicker dxwrapperPicker) {
        final Spinner sGameEra = view.findViewById(R.id.SGameEra);
        if (sGameEra == null) return;

        String initial = isEditMode() ? container.getGameEra()
            : (prefillGameEra != null ? prefillGameEra : "");
        initial = com.winlator.deviceprofile.GameEraPreset.normalize(initial);
        sGameEra.setSelection(indexOfEra(initial), false);

        // Spinner 挂上监听后还会补发一次"当前项"回调；那次只展示摘要，
        // 旧容器打开时不改动任何已保存字段。
        final int initialIndex = indexOfEra(initial);
        final boolean[] initialCallbackHandled = {false};
        // 三档预设默认不锁 30；编辑旧容器时保留它已经写下的 30。
        final boolean storedLockFps = isEditMode() && "30".equals(
            new KeyValueSet(isEditMode() ? container.getDXWrapperConfig() : "").get("framerate"));
        sGameEra.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View selectedView, int position, long id) {
                if (!initialCallbackHandled[0] && position == initialIndex) {
                    initialCallbackHandled[0] = true;
                    updateEraNote(view, ERA_VALUES[position]);
                    syncLockFpsCheckBox(view, ERA_VALUES[position], storedLockFps);
                    return;
                }
                initialCallbackHandled[0] = true;
                eraUserSelected = true;
                applyEraToDetailUi(view, sWinVersion, ERA_VALUES[position],
                    graphicsDriverPicker, dxwrapperPicker);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        // 从简易页带过来的新建预设：此时已能访问 env 页与所有 picker，
        // 一次性把预设真正写进控件；旧容器不在这里套矩阵。
        if (!isEditMode() && com.winlator.deviceprofile.GameEraPreset.isPreset(initial)) {
            applyEraToDetailUi(view, sWinVersion, initial, graphicsDriverPicker, dxwrapperPicker);
        }
        else {
            updateEraNote(view, initial);
        }
    }

    /**
     * 交给黑名单判断的 D8VK 值。
     * 新建和编辑页面都显示这个实验开关，所以直接使用控件的真实值。
     */
    private static String d8vkForBlacklist(View view) {
        CheckBox checkBox = view.findViewById(R.id.CBD8VK);
        return checkBox != null && checkBox.isChecked() ? "1" : "0";
    }

    /**
     * 鼠标始终在最上层：默认关（原版行为：光标只出现在窗口里）。
     * 开启 = 老版本那种"系统光标藏了也硬画一个箭头在最上层"。
     */
    private void setupAlwaysShowCursorToggle(View view) {
        CheckBox checkBox = view.findViewById(R.id.CBAlwaysShowCursor);
        if (checkBox == null) return;
        checkBox.setChecked(isEditMode() && container != null
            && "1".equals(container.getExtra("alwaysShowCursor", "0")));
    }

    /** 新建容器时由 startContainerCreation 补写进容器 extra。 */
    private boolean isAlwaysShowCursorChecked(View view) {
        CheckBox checkBox = view.findViewById(R.id.CBAlwaysShowCursor);
        return checkBox != null && checkBox.isChecked();
    }

    private void setupD8VKToggle(View view) {
        CheckBox checkBox = view.findViewById(R.id.CBD8VK);
        if (checkBox == null) return;
        checkBox.setVisibility(View.VISIBLE);
        boolean checked = isEditMode() && container != null
            && "1".equals(container.getExtra("d8vk",
                com.winlator.deviceprofile.GameEraPreset.DEFAULT_D8VK_ENABLED ? "1" : "0"));
        checkBox.setChecked(checked);
        checkBox.setOnCheckedChangeListener((buttonView, on) ->
            updateD8VKWarning(view, on));
        updateD8VKWarning(view, checked);
    }

    private static void updateD8VKWarning(View view, boolean on) {
        TextView warning = view.findViewById(R.id.TVD8VKWarning);
        if (warning != null) warning.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private static int indexOfEra(String era) {
        for (int i = 0; i < ERA_VALUES.length; i++) if (ERA_VALUES[i].equals(era)) return i;
        return ERA_CUSTOM_INDEX;
    }

    /** 当前页面上选中的年代；自定义返回空串。 */
    private String selectedEra(View view) {
        Spinner sGameEra = view.findViewById(R.id.SGameEra);
        if (sGameEra == null) return "";
        int position = sGameEra.getSelectedItemPosition();
        if (position < 0 || position >= ERA_VALUES.length) return "";
        return ERA_VALUES[position];
    }

    /**
     * 用户选档时一次性把矩阵写进控件。之后保存只读控件，绝不重套整个矩阵，
     * 所以用户随后手改的驱动、包装器、显存、env 和 D8VK 全部优先。
     */
    private void applyEraToDetailUi(final View view, final Spinner sWinVersion, String era,
                                    final GraphicsDriverPicker graphicsDriverPicker,
                                    final DXWrapperPicker dxwrapperPicker) {
        final String normalized = com.winlator.deviceprofile.GameEraPreset.normalize(era);
        if (!com.winlator.deviceprofile.GameEraPreset.isPreset(normalized)) {
            syncLockFpsCheckBox(view, normalized, false);
            updateEraNote(view, normalized);
            return;
        }

        JSONObject data = new JSONObject();
        try {
            data.put("gameEra", normalized);
            data.put("graphicsDriver", graphicsDriverPicker.getGraphicsDriver());
            data.put("graphicsDriverConfig", graphicsDriverPicker.getGraphicsDriverConfig());
            data.put("dxwrapper", dxwrapperPicker.getDXWrapper());
            data.put("dxwrapperConfig", dxwrapperPicker.getDXWrapperConfig());
            data.put("envVars", envVarsView != null ? envVarsView.getEnvVars() : "");
            data.put("d8vk", d8vkForBlacklist(view));
            data.put("winVersion", selectedWinVersion(view));

            ContainerProfileHelper.applyEra(data, normalized, false, socFamily(), physicalRamMb());

            String driver = data.optString("graphicsDriver", "");
            if (!driver.isEmpty()) {
                graphicsDriverPicker.setGraphicsDriver(driver);
                graphicsDriverPicker.setGraphicsDriverConfig(
                    data.optString("graphicsDriverConfig", ""));
            }
            String dxwrapper = data.optString("dxwrapper", "");
            if (!dxwrapper.isEmpty()) {
                dxwrapperPicker.setDXWrapper(dxwrapper);
                dxwrapperPicker.setDXWrapperConfig(
                    data.optString("dxwrapperConfig", ""));
            }
            String env = data.optString("envVars", "");
            if (envVarsView != null) envVarsView.setEnvVars(new EnvVars(env));

            String win = data.optString("winVersion", "");
            if (!win.isEmpty()) selectWinVersionWhenReady(sWinVersion, win, 20);
            CheckBox d8vk = view.findViewById(R.id.CBD8VK);
            if (d8vk != null) d8vk.setChecked("1".equals(data.optString("d8vk", "0")));
            // 三档默认不锁 30；用户要锁就自己勾，保存时只同步这一个键。
            syncLockFpsCheckBox(view, normalized, false);
        }
        catch (JSONException e) {
            Log.w(TAG_DEVICE_PROFILE, "cannot apply era preset to detail UI", e);
        }
        updateEraNote(view, normalized);
    }

    /** 锁帧开关只属于古董档；默认勾上，但状态由用户决定。 */
    private static void syncLockFpsCheckBox(View view, String era, boolean checked) {
        CheckBox checkBox = view.findViewById(R.id.CBGameEraLockFps);
        if (checkBox == null) return;
        boolean old3d = com.winlator.deviceprofile.GameEraPreset.OLD_3D.equals(
            com.winlator.deviceprofile.GameEraPreset.normalize(era));
        checkBox.setVisibility(old3d ? View.VISIBLE : View.GONE);
        if (old3d) checkBox.setChecked(checked);
    }

    private boolean isLockFpsChecked(View view) {
        CheckBox checkBox = view.findViewById(R.id.CBGameEraLockFps);
        return checkBox != null && checkBox.getVisibility() == View.VISIBLE && checkBox.isChecked();
    }

    /** 编辑模式要等注册表读完、spinner 重新启用后再改，否则会被异步回填覆盖。 */
    private static void selectWinVersionWhenReady(final Spinner spinner, final String identifier, final int attempts) {
        if (spinner == null || attempts <= 0) return;
        if (spinner.getAdapter() == null) return;
        if (spinner.isEnabled()) {
            selectWinVersion(spinner, identifier);
            return;
        }
        spinner.postDelayed(() -> selectWinVersionWhenReady(spinner, identifier, attempts - 1), 100);
    }

    private void updateEraNote(View view, String era) {
        TextView note = view.findViewById(R.id.TVGameEraNote);
        if (note == null) return;
        String normalized = com.winlator.deviceprofile.GameEraPreset.normalize(era);
        int noteRes;
        switch (normalized) {
            case com.winlator.deviceprofile.GameEraPreset.OLD_3D:
                noteRes = R.string.game_era_note_old3d;
                break;
            case com.winlator.deviceprofile.GameEraPreset.ANY_2D:
                noteRes = R.string.game_era_note_any2d;
                break;
            case com.winlator.deviceprofile.GameEraPreset.NEW_3D:
                noteRes = R.string.game_era_note_new3d;
                break;
            default:
                noteRes = R.string.game_era_note_custom;
                break;
        }
        if (!com.winlator.deviceprofile.GameEraPreset.isPreset(normalized)) {
            note.setText(noteRes);
            return;
        }
        String eraScreenSize = com.winlator.deviceprofile.GameEraPreset.screenSize(normalized);
        note.setText(getString(R.string.game_era_note_with_summary, getString(noteRes),
            eraScreenSize.isEmpty() ? getString(R.string.game_era_keep_screen)
                : getString(R.string.game_era_screen, eraScreenSize),
            winVersionDescription(com.winlator.deviceprofile.GameEraPreset.winVersion(normalized)))
            + com.winlator.deviceprofile.GameEraPreset.noteExtra(normalized, socFamily()));
    }

    private void createWineConfigurationTab(View view) {
        Context context = getContext();

        WineThemeManager.ThemeInfo desktopTheme = new WineThemeManager.ThemeInfo(isEditMode() ? container.getDesktopTheme() : WineThemeManager.DEFAULT_DESKTOP_THEME);
        RadioGroup rgDesktopTheme = view.findViewById(R.id.RGDesktopTheme);
        rgDesktopTheme.check(desktopTheme.theme == WineThemeManager.Theme.LIGHT ? R.id.RBLight : R.id.RBDark);
        final ImagePickerView ipvDesktopBackgroundImage = view.findViewById(R.id.IPVDesktopBackgroundImage);
        ipvDesktopBackgroundImage.setSelectedSource(desktopTheme.wallpaperId);
        final ColorPickerView cpvDesktopBackgroundColor = view.findViewById(R.id.CPVDesktopBackgroundColor);
        cpvDesktopBackgroundColor.setColor(desktopTheme.backgroundColor);

        Spinner sDesktopBackgroundType = view.findViewById(R.id.SDesktopBackgroundType);
        sDesktopBackgroundType.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                WineThemeManager.BackgroundType type = WineThemeManager.BackgroundType.values()[position];
                ipvDesktopBackgroundImage.setVisibility(View.GONE);
                cpvDesktopBackgroundColor.setVisibility(View.GONE);

                if (type == WineThemeManager.BackgroundType.IMAGE) {
                    ipvDesktopBackgroundImage.setVisibility(View.VISIBLE);
                }
                else if (type == WineThemeManager.BackgroundType.COLOR) {
                    cpvDesktopBackgroundColor.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        sDesktopBackgroundType.setSelection(desktopTheme.backgroundType.ordinal());

        File containerDir = isEditMode() ? container.getRootDir() : null;
        File userRegFile = new File(containerDir, ".wine/user.reg");

        try (WineRegistryEditor registryEditor = new WineRegistryEditor(userRegFile)) {
            Spinner sSystemFont = view.findViewById(R.id.SSystemFont);
            MSLogFont msLogFont = (new MSLogFont()).fromByteArray(registryEditor.getHexValues("Control Panel\\Desktop\\WindowMetrics", "CaptionFont"));
            AppUtils.setSpinnerSelectionFromValue(sSystemFont, msLogFont.getFaceName());

            SeekBar sbLogPixels = view.findViewById(R.id.SBLogPixels);
            sbLogPixels.setValue(registryEditor.getDwordValue("Control Panel\\Desktop", "LogPixels", 96));

            List<String> mouseWarpOverrideList = Arrays.asList(context.getString(R.string.disable), context.getString(R.string.enable), context.getString(R.string.force));
            Spinner sMouseWarpOverride = view.findViewById(R.id.SMouseWarpOverride);
            sMouseWarpOverride.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, mouseWarpOverrideList));
            AppUtils.setSpinnerSelectionFromValue(sMouseWarpOverride, registryEditor.getStringValue("Software\\Wine\\DirectInput", "MouseWarpOverride", "disable"));
        }
    }

    public static String getScreenSize(View view) {
        Spinner sScreenSize = view.findViewById(R.id.SScreenSize);
        // 适配器为空时 getSelectedItem() 是 null，直接 toString 会崩掉整个页面。
        // 以前 detail 布局在 XML 里给了 entries 所以没暴露，简易页漏了就直接 NPE。
        if (sScreenSize == null) return Container.DEFAULT_SCREEN_SIZE;
        Object selected = sScreenSize.getSelectedItem();
        String value = selected == null ? "" : selected.toString();
        if (sScreenSize.getSelectedItemPosition() == 0) {
            value = Container.DEFAULT_SCREEN_SIZE;
            String strWidth = ((EditText)view.findViewById(R.id.ETScreenWidth)).getText().toString().trim();
            String strHeight = ((EditText)view.findViewById(R.id.ETScreenHeight)).getText().toString().trim();
            if (strWidth.matches("[0-9]+") && strHeight.matches("[0-9]+")) {
                int width = Integer.parseInt(strWidth);
                int height = Integer.parseInt(strHeight);
                if ((width % 2) == 0 && (height % 2) == 0) return width+"x"+height;
            }
        }
        return StringUtils.parseIdentifier(value);
    }

    private String getDesktopTheme(View view) {
        Spinner sDesktopBackgroundType = view.findViewById(R.id.SDesktopBackgroundType);
        WineThemeManager.BackgroundType type = WineThemeManager.BackgroundType.values()[sDesktopBackgroundType.getSelectedItemPosition()];
        RadioGroup rgDesktopTheme = view.findViewById(R.id.RGDesktopTheme);
        ImagePickerView ipvDesktopBackgroundImage = view.findViewById(R.id.IPVDesktopBackgroundImage);
        ColorPickerView cpvDesktopBackground = view.findViewById(R.id.CPVDesktopBackgroundColor);
        WineThemeManager.Theme theme = rgDesktopTheme.getCheckedRadioButtonId() == R.id.RBLight ? WineThemeManager.Theme.LIGHT : WineThemeManager.Theme.DARK;

        String desktopTheme = theme+","+type+","+cpvDesktopBackground.getColorAsString();
        if (type == WineThemeManager.BackgroundType.IMAGE) {
            String selectedSource = ipvDesktopBackgroundImage.getSelectedSource();
            String wallpaperId = !selectedSource.equals(WineThemeManager.DEFAULT_WALLPAPER_ID) && selectedSource.startsWith("wallpaper-") ? selectedSource : "0";
            File userWallpaperFile = WineThemeManager.getUserWallpaperFile(getContext());
            desktopTheme += ","+(userWallpaperFile.isFile() && selectedSource.equals("user-wallpaper") ? userWallpaperFile.lastModified() : wallpaperId);
        }
        return desktopTheme;
    }

    /** 年代预设用：把分辨率选择器设到指定值，找不到就落到"自定义"并填宽高。 */
    public static void setScreenSize(View view, String selectedValue) {
        Spinner sScreenSize = view.findViewById(R.id.SScreenSize);
        if (sScreenSize == null || sScreenSize.getAdapter() == null) return;
        boolean found = AppUtils.setSpinnerSelectionFromIdentifier(sScreenSize, selectedValue);
        if (found) return;
        sScreenSize.setSelection(0);
        String[] parts = (selectedValue == null ? "" : selectedValue).split("x");
        if (parts.length == 2) {
            ((EditText)view.findViewById(R.id.ETScreenWidth)).setText(parts[0]);
            ((EditText)view.findViewById(R.id.ETScreenHeight)).setText(parts[1]);
        }
    }

    /** 年代预设用：按 identifier（winxp/win7/win10…）选中 Windows 版本。 */
    public static void selectWinVersion(Spinner sWinVersion, String identifier) {
        if (sWinVersion == null || sWinVersion.getAdapter() == null) return;
        WinVersions.WinVersion[] versions = WinVersions.getWinVersions();
        for (int i = 0; i < versions.length; i++) {
            if (versions[i].version.equals(identifier)) {
                sWinVersion.setSelection(i);
                return;
            }
        }
    }

    /** WinVersions description（"Windows XP" 这种），给预设摘要用。 */
    public static String winVersionDescription(String identifier) {
        for (WinVersions.WinVersion version : WinVersions.getWinVersions()) {
            if (version.version.equals(identifier)) return version.description;
        }
        return identifier;
    }

    public static void loadScreenSizeSpinner(View view, String selectedValue) {
        final Spinner sScreenSize = view.findViewById(R.id.SScreenSize);

        final LinearLayout llCustomScreenSize = view.findViewById(R.id.LLCustomScreenSize);
        sScreenSize.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                llCustomScreenSize.setVisibility(sScreenSize.getSelectedItemPosition() == 0 ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        boolean found = AppUtils.setSpinnerSelectionFromIdentifier(sScreenSize, selectedValue);
        if (!found) {
            sScreenSize.setSelection(0);
            String[] screenSize = (selectedValue == null ? "" : selectedValue).split("x");
            // 自定义尺寸必须有 WxH 两段，否则下标越界会把新建页直接搞崩。
            if (screenSize.length == 2) {
                ((EditText)view.findViewById(R.id.ETScreenWidth)).setText(screenSize[0]);
                ((EditText)view.findViewById(R.id.ETScreenHeight)).setText(screenSize[1]);
            }
        }
    }

    public static String getWinComponents(View view) {
        ViewGroup parent = view.findViewById(R.id.LLTabWinComponents);
        ArrayList<View> views = new ArrayList<>();
        AppUtils.findViewsWithClass(parent, Spinner.class, views);
        String[] wincomponents = new String[views.size()];

        for (int i = 0; i < views.size(); i++) {
            Spinner spinner = (Spinner)views.get(i);
            wincomponents[i] = spinner.getTag()+"="+spinner.getSelectedItemPosition();
        }
        return String.join(",", wincomponents);
    }

    public static void createWinComponentsTab(View view, String wincomponents) {
        Context context = view.getContext();
        LayoutInflater inflater = LayoutInflater.from(context);
        ViewGroup tabView = view.findViewById(R.id.LLTabWinComponents);
        ViewGroup directxSectionView = tabView.findViewById(R.id.LLWinComponentsDirectX);
        ViewGroup generalSectionView = tabView.findViewById(R.id.LLWinComponentsGeneral);

        for (String[] wincomponent : new KeyValueSet(wincomponents)) {
            final String name = wincomponent[0];
            ViewGroup parent = name.startsWith("direct") || name.startsWith("x") ? directxSectionView : generalSectionView;
            View itemView = inflater.inflate(R.layout.wincomponent_list_item, parent, false);
            ((TextView)itemView.findViewById(R.id.TextView)).setText(StringUtils.getString(context, name));
            Spinner spinner = itemView.findViewById(R.id.Spinner);
            spinner.setSelection(Integer.parseInt(wincomponent[1]), false);
            spinner.setTag(name);
            parent.addView(itemView);
        }
    }

    private EnvVarsView createEnvVarsTab(final View view) {
        final Context context = view.getContext();
        final EnvVarsView envVarsView = view.findViewById(R.id.EnvVarsView);
        envVarsView.setEnvVars(new EnvVars(isEditMode() ? container.getEnvVars() : Container.DEFAULT_ENV_VARS));
        view.findViewById(R.id.BTAddEnvVar).setOnClickListener((v) -> (new AddEnvVarDialog(context, envVarsView)).show());
        return envVarsView;
    }

    private String getDrives(View view) {
        LinearLayout parent = view.findViewById(R.id.LLDrives);
        String drives = "";

        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            Spinner spinner = child.findViewById(R.id.Spinner);
            EditText editText = child.findViewById(R.id.EditText);
            String path = editText.getText().toString().replace(":", "").trim();
            if (!path.isEmpty()) drives += spinner.getSelectedItem()+path;
        }
        return drives;
    }

    private void createDrivesTab(View view) {
        final Context context = getContext();

        final LinearLayout parent = view.findViewById(R.id.LLDrives);
        final View emptyTextView = view.findViewById(R.id.TVDrivesEmptyText);
        LayoutInflater inflater = LayoutInflater.from(context);
        final String drives = isEditMode() ? container.getDrives() : Container.DEFAULT_DRIVES;
        final String[] driveLetters = new String[Container.MAX_DRIVE_LETTERS];
        for (int i = 0; i < driveLetters.length; i++) driveLetters[i] = ((char)(i + 68))+":";

        Callback<Drive> addItem = (drive) -> {
            final View itemView = inflater.inflate(R.layout.drive_list_item, parent, false);
            Spinner spinner = itemView.findViewById(R.id.Spinner);
            spinner.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, driveLetters));
            AppUtils.setSpinnerSelectionFromValue(spinner, drive.letter+":");

            final EditText editText = itemView.findViewById(R.id.EditText);
            editText.setText(drive.path);

            itemView.findViewById(R.id.BTSearch).setOnClickListener((v) -> showDriveSearchPopupMenu(v, drive, editText));
            itemView.findViewById(R.id.BTRemove).setOnClickListener((v) -> {
                parent.removeView(itemView);
                if (parent.getChildCount() == 0) emptyTextView.setVisibility(View.VISIBLE);
            });
            parent.addView(itemView);
        };
        for (Drive drive : Container.drivesIterator(drives)) addItem.call(drive);

        view.findViewById(R.id.BTAddDrive).setOnClickListener((v) -> {
            if (parent.getChildCount() >= Container.MAX_DRIVE_LETTERS) return;
            final String nextDriveLetter = String.valueOf(driveLetters[parent.getChildCount()].charAt(0));
            addItem.call(new Drive(nextDriveLetter, ""));
        });

        if (drives.isEmpty()) emptyTextView.setVisibility(View.VISIBLE);
    }

    private void showDriveSearchPopupMenu(View anchorView, final Drive drive, final EditText editText) {
        final FragmentActivity activity = getActivity();
        final Fragment $this = ContainerDetailFragment.this;

        PopupMenu popupMenu = new PopupMenu(activity, anchorView);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) popupMenu.setForceShowIcon(true);
        popupMenu.inflate(R.menu.drive_search_popup_menu);
        Menu menu = popupMenu.getMenu();
        SubMenu subMenu = menu.findItem(R.id.menu_item_locations).getSubMenu();
        ArrayList<Container> containers = manager.getContainers();
        for (int i = 0; i < containers.size(); i++) {
            Container container = containers.get(i);
            subMenu.add(0, 0, container.id, container.getName()+" (Drive C:)");
        }

        popupMenu.setOnMenuItemClickListener((menuItem) -> {
            int itemId = menuItem.getItemId();
            switch (itemId) {
                case R.id.menu_item_open_directory:
                    openDirectoryCallback = (path) -> {
                        drive.path = path;
                        editText.setText(path);
                    };

                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.fromFile(Environment.getExternalStorageDirectory()));
                    activity.startActivityFromFragment($this, intent, MainActivity.OPEN_DIRECTORY_REQUEST_CODE);
                    break;
                case R.id.menu_item_downloads:
                    drive.path = AppUtils.DIRECTORY_DOWNLOADS;
                    editText.setText(AppUtils.DIRECTORY_DOWNLOADS);
                    break;
                case R.id.menu_item_internal_storage:
                    drive.path = AppUtils.INTERNAL_STORAGE;
                    editText.setText(AppUtils.INTERNAL_STORAGE);
                    break;
                default:
                    Container container = manager.getContainerById(menuItem.getOrder());
                    if (container != null) {
                        String path = container.getRootDir()+"/.wine/drive_c";
                        drive.path = path;
                        editText.setText(path);
                    }
                    break;
            }
            return true;
        });

        popupMenu.show();
    }

    private void loadWineVersionSpinner(final View view, Spinner sWineVersion, final ArrayList<WineInfo> wineInfos) {
        final Context context = getContext();
        sWineVersion.setEnabled(!isEditMode());
        view.findViewById(R.id.LLWineVersion).setVisibility(View.VISIBLE);
        sWineVersion.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item, wineInfos));
        if (isEditMode()) AppUtils.setSpinnerSelectionFromValue(sWineVersion, WineInfo.fromIdentifier(context, container.getWineVersion()).toString());
    }
}
