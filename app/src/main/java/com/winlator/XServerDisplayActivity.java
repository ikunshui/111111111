package com.winlator;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.Spinner;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.preference.PreferenceManager;

import com.google.android.material.navigation.NavigationView;
import com.winlator.alsaserver.ALSAClient;
import com.winlator.container.AudioDrivers;
import com.winlator.container.Container;
import com.winlator.container.ContainerAddonsAndroid;
import com.winlator.container.ContainerManager;
import com.winlator.container.DXWrappers;
import com.winlator.container.Drive;
import com.winlator.container.GraphicsDrivers;
import com.winlator.container.Shortcut;
import com.winlator.contentdialog.ActiveWindowsDialog;
import com.winlator.contentdialog.AudioDriverConfigDialog;
import com.winlator.contentdialog.ContentDialog;
import com.winlator.contentdialog.DXVKConfigDialog;
import com.winlator.contentdialog.DebugDialog;
import com.winlator.contentdialog.ScreenEffectDialog;
import com.winlator.contentdialog.TurnipConfigDialog;
import com.winlator.contentdialog.VKD3DConfigDialog;
import com.winlator.contentdialog.VirGLConfigDialog;
import com.winlator.contentdialog.WineD3DConfigDialog;
import com.winlator.core.AppUtils;
import com.winlator.core.DefaultVersion;
import com.winlator.core.EnvVars;
import com.winlator.core.FileUtils;
import com.winlator.core.GeneralComponents;
import com.winlator.core.KeyValueSet;
import com.winlator.core.LocaleHelper;
import com.winlator.core.PreloaderDialog;
import com.winlator.core.ProcessHelper;
import com.winlator.core.RenpyCompatFix;
import com.winlator.core.StringUtils;
import com.winlator.core.TarCompressorUtils;
import com.winlator.core.Win32AppWorkarounds;
import com.winlator.core.WineInfo;
import com.winlator.core.WineInstaller;
import com.winlator.core.WineRegistryEditor;
import com.winlator.core.WineStartMenuCreator;
import com.winlator.core.WineThemeManager;
import com.winlator.core.WineUtils;
import com.winlator.deviceprofile.Action;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.deviceprofile.GameEraPreset;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.LaunchGuard;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.deviceprofile.RuleSet;
import com.winlator.inputcontrols.ControlsProfile;
import com.winlator.inputcontrols.ExternalController;
import com.winlator.inputcontrols.InputControlsManager;
import com.winlator.math.Mathf;
import com.winlator.renderer.GLRenderer;
import com.winlator.services.ForegroundService;
import com.winlator.widget.FrameRating;
import com.winlator.widget.InputControlsView;
import com.winlator.widget.MagnifierView;
import com.winlator.widget.TouchpadView;
import com.winlator.widget.XServerView;
import com.winlator.winhandler.TaskManagerDialog;
import com.winlator.winhandler.WinHandler;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xenvironment.RootFS;
import com.winlator.xenvironment.XEnvironment;
import com.winlator.xenvironment.components.ALSAServerComponent;
import com.winlator.xenvironment.components.GuestProgramLauncherComponent;
import com.winlator.xenvironment.components.NetworkInfoUpdateComponent;
import com.winlator.xenvironment.components.PulseAudioComponent;
import com.winlator.xenvironment.components.SysVSharedMemoryComponent;
import com.winlator.xenvironment.components.VirGLRendererComponent;
import com.winlator.xenvironment.components.VortekRendererComponent;
import com.winlator.xenvironment.components.XServerComponent;
import com.winlator.xserver.Atom;
import com.winlator.xserver.Property;
import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.Window;
import com.winlator.xserver.WindowManager;
import com.winlator.xserver.XServer;
import com.winlator.xserver.extensions.GLXExtension;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Iterator;
import java.util.concurrent.Executors;

public class XServerDisplayActivity extends AppCompatActivity implements NavigationView.OnNavigationItemSelectedListener {
    private XServerView xServerView;
    private InputControlsView inputControlsView;
    private TouchpadView touchpadView;
    private XEnvironment environment;
    private DrawerLayout drawerLayout;
    private Container container;
    private XServer xServer;
    private InputControlsManager inputControlsManager;
    private RootFS rootFS;
    private FrameRating frameRating;
    private Runnable editInputControlsCallback;
    private Shortcut shortcut;
    private String[] graphicsDriver = {GraphicsDrivers.DEFAULT_VULKAN_DRIVER, GraphicsDrivers.DEFAULT_OPENGL_DRIVER};
    private String audioDriver = Container.DEFAULT_AUDIO_DRIVER;
    private String dxwrapper = Container.DEFAULT_DXWRAPPER;
    private ScreenInfo screenInfo = new ScreenInfo(Container.DEFAULT_SCREEN_SIZE);
    private KeyValueSet[] dxwrapperConfig;
    private KeyValueSet[] graphicsDriverConfig = {new KeyValueSet(), new KeyValueSet()};
    private KeyValueSet audioDriverConfig;
    private String wincomponents;
    private WineInfo wineInfo;
    private final EnvVars envVars = new EnvVars();
    private EnvVars overrideEnvVars;
    private ClipboardManager clipboardManager;
    private SharedPreferences preferences;
    private final WinHandler winHandler = new WinHandler(this);
    private float globalCursorSpeed = 1.0f;
    private boolean capturePointerOnExternalMouse = true;
    /** 首启提前退出的判定上限（秒）：低于它且没出窗口，按"还在初始化"处理。 */
    private static final int FIRST_LAUNCH_EXIT_GRACE_SECONDS = 90;
    /** 本次 guest 启动时刻与命令，只用于退出诊断（见 onGuestTerminated）。 */
    private long guestLaunchTimeMs = 0;
    private String guestExecLog = "";
    /** 容器建好后的第一次启动：这一次常常是"前缀/服务还在初始化"，提前退出属于已知现象。 */
    private boolean firstLaunchOfContainer = false;
    /** guest 是否已经映射过窗口；没出过窗口就退出＝连画面都没走到。 */
    private volatile boolean guestWindowMapped = false;
    private MagnifierView magnifierView;
    private DebugDialog debugDialog;
    /** 曾经用来跟踪 HUD 宿主的窗口 id，现在帧率改由 GLRenderer 回调统计，保留字段仅为兼容。 */
    public int frameRatingWindowId = -1;
    private Win32AppWorkarounds win32AppWorkarounds;
    private String screenEffectProfile;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        AppUtils.setActivityTheme(this);
        // 从桌面快捷方式直接进游戏时也要初始化日志目录，否则这次启动没有日志。
        // 先建目录再开 session：建不出来日志会留在内存缓冲里（设备适配页可见），不会乱写。
        com.winlator.deviceprofile.DeviceProfileFileLogger.init(this);
        com.winlator.deviceprofile.DeviceProfileFileLogger.prepareStorage();
        com.winlator.deviceprofile.DeviceProfileFileLogger.startSession(this, "game");
        com.winlator.deviceprofile.DeviceProfileFileLogger.step("activity onCreate begin (before super)");
        installNativeCrashReporter();
        super.onCreate(savedInstanceState);
        com.winlator.deviceprofile.DeviceProfileFileLogger.step("after super.onCreate");
        AppUtils.hideSystemUI(this);
        AppUtils.keepScreenOn(this);
        setContentView(R.layout.xserver_display_activity);
        com.winlator.deviceprofile.DeviceProfileFileLogger.step("layout inflated");
        ForegroundService.startSession(this);

        final PreloaderDialog preloaderDialog = new PreloaderDialog(this);
        preferences = PreferenceManager.getDefaultSharedPreferences(this);
        boolean useAndroidClipboardOnWine = preferences.getBoolean("use_android_clipboard_on_wine", false);
        clipboardManager = useAndroidClipboardOnWine ? (ClipboardManager)getSystemService(CLIPBOARD_SERVICE) : null;

        drawerLayout = findViewById(R.id.DrawerLayout);
        drawerLayout.setOnApplyWindowInsetsListener((view, windowInsets) -> windowInsets.replaceSystemWindowInsets(0, 0, 0, 0));
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);

        NavigationView navigationView = findViewById(R.id.NavigationView);
        ProcessHelper.removeAllDebugCallbacks();
        boolean enableLogs = preferences.getBoolean("enable_wine_debug", false) || preferences.getInt("box64_logs", 0) >= 1;
        if (enableLogs) ProcessHelper.addDebugCallback(debugDialog = new DebugDialog(this));
        Menu menu = navigationView.getMenu();
        menu.findItem(R.id.menu_item_logs).setVisible(enableLogs);
        navigationView.setNavigationItemSelectedListener(this);

        rootFS = RootFS.find(this);

        if (!isGenerateWineprefix()) {
            ContainerManager containerManager = new ContainerManager(this);
            container = containerManager.getContainerById(getIntent().getIntExtra("container_id", 0));
            com.winlator.deviceprofile.DeviceProfileFileLogger.step("container loaded: "
                + (container == null ? "null" : ("id=" + container.id + " era=" + container.getGameEra()
                + " dxwrapper=" + container.getDXWrapper() + " res=" + container.getScreenSize())));
            containerManager.activateContainer(container);

            boolean wineprefixNeedsUpdate = container.getExtra("wineprefixNeedsUpdate").equals("t");
            if (wineprefixNeedsUpdate) {
                preloaderDialog.show(R.string.updating_system_files);
                WineUtils.updateWineprefix(this, (status) -> {
                    if (status == 0) {
                        container.putExtra("wineprefixNeedsUpdate", null);
                        container.putExtra("wincomponents", null);
                        container.saveData();
                        AppUtils.restartActivity(this);
                    }
                    else finish();
                });
                return;
            }

            win32AppWorkarounds = new Win32AppWorkarounds(this);

            String wineVersion = container.getWineVersion();
            wineInfo = WineInfo.fromIdentifier(this, wineVersion);

            if (wineInfo != WineInfo.MAIN_WINE_INFO) rootFS.setWinePath(wineInfo.path);

            String shortcutPath = getIntent().getStringExtra("shortcut_path");
            if (shortcutPath != null && !shortcutPath.isEmpty()) shortcut = new Shortcut(container, new File(shortcutPath));

            String graphicsDriver = container.getGraphicsDriver();
            audioDriver = container.getAudioDriver();
            String dxwrapper = container.getDXWrapper();
            wincomponents = container.getWinComponents();
            String dxwrapperConfig = container.getDXWrapperConfig();
            String graphicsDriverConfig = container.getGraphicsDriverConfig();
            audioDriverConfig = new KeyValueSet(container.getAudioDriverConfig());
            screenInfo = new ScreenInfo(container.getScreenSize());

            if (shortcut != null) {
                graphicsDriver = shortcut.getExtra("graphicsDriver", container.getGraphicsDriver());
                audioDriver = shortcut.getExtra("audioDriver", container.getAudioDriver());
                dxwrapper = shortcut.getExtra("dxwrapper", container.getDXWrapper());
                wincomponents = shortcut.getExtra("wincomponents", container.getWinComponents());
                dxwrapperConfig = shortcut.getExtra("dxwrapperConfig", container.getDXWrapperConfig());
                graphicsDriverConfig = shortcut.getExtra("graphicsDriverConfig", container.getGraphicsDriverConfig());
                audioDriverConfig = new KeyValueSet(shortcut.getExtra("audioDriverConfig", container.getAudioDriverConfig()));
                screenInfo = new ScreenInfo(shortcut.getExtra("screenSize", container.getScreenSize()));

                String dinputMapperType = shortcut.getExtra("dinputMapperType");
                if (!dinputMapperType.isEmpty()) winHandler.gamepadHandler.setDInputMapperType(Byte.parseByte(dinputMapperType));

                win32AppWorkarounds.applyStartupWorkarounds(!shortcut.wmClass.isEmpty() ? shortcut.wmClass : shortcut.path);
            }
            else {
                Intent intent = getIntent();
                if (intent.hasExtra("exec_path")) win32AppWorkarounds.applyStartupWorkarounds(FileUtils.getName(intent.getStringExtra("exec_path")));
            }

            // 年代预设：古董档本来想用 Zink 跑老游戏的 D3D8，但 Mali 上 Zink 必崩（Vortek 包装的
            // Vulkan 一进游戏整进程消失），所以降级成 VirGL。
            // 关键：这里只改"还是 Zink"的情况。用户在容器里明确改成了 Gladio/VirGL 时，
            // 说明他自己试过并选了这条路，不能再被年代预设悄悄改回去——否则界面上写着 Gladio，
            // 实际跑的是 VirGL，测多少轮都看不到变化（2026-12-12 实机踩到）。
            final String launchEra = GameEraPreset.normalize(container.getGameEra());
            // 年代 × SoC 矩阵：Mali 上 Gladio 不可用，统一降到 VirGL（GameEraPreset 内部已按 soc 分流）。
            final String launchSoc = com.winlator.core.GPUHelper.isMali(this)
                ? GameEraPreset.SOC_MALI : GameEraPreset.SOC_ADRENO;
            String eraOpenGL = GameEraPreset.openGLDriver(launchEra, launchSoc);
            if (!eraOpenGL.isEmpty()) {
                String currentOpenGL = GraphicsDrivers.parseIdentifiers(graphicsDriver)[1];
                // 只改"还是 Zink"的情况（默认值）。用户明确改成了 Gladio/VirGL，
                // 说明他试过并选了这条路，预设不能再悄悄改回去（2026-12-12 实机踩过）。
                if (GraphicsDrivers.ZINK.equals(currentOpenGL)) {
                    graphicsDriver = GraphicsDrivers.replaceOpenGLDriver(graphicsDriver, eraOpenGL);
                    DeviceProfileFileLogger.step(launchEra + " era: OpenGL driver forced to "
                        + eraOpenGL + " (from " + currentOpenGL + ", soc=" + launchSoc + ")");
                }
                else {
                    DeviceProfileFileLogger.step(launchEra + " era: keep user OpenGL driver "
                        + currentOpenGL + ", era override skipped");
                }
            }
            this.graphicsDriver = GraphicsDrivers.parseIdentifiers(graphicsDriver);
            this.graphicsDriverConfig = GraphicsDrivers.parseConfigs(graphicsDriver, graphicsDriverConfig);
            this.dxwrapper = DXWrappers.parseIdentifier(dxwrapper);

            // 显式关掉 Vulkan（Vulkan=none）：DXVK/D8VK/VKD3D 全部依赖 Vulkan，
            // 不退回 wined3d 只会黑屏，所以在这里强制改掉并留痕。
            // 注意：这一段必须在下面 parseConfigs 之前，dxwrapper 最终值决定配置落在第几段。
            if (GraphicsDrivers.isVulkanDisabled(this.graphicsDriver[0])
                && !DXWrappers.WINED3D.equals(this.dxwrapper)) {
                DeviceProfileFileLogger.warn(DeviceProfileFileLogger.LAUNCH,
                    "vulkan disabled: dxwrapper " + this.dxwrapper + " -> wined3d (no Vulkan available)");
                this.dxwrapper = DXWrappers.WINED3D;
            }
            this.dxwrapperConfig = DXWrappers.parseConfigs(this.dxwrapper, dxwrapperConfig);

            // 显存上限最后一道保险：保存路径、启动路径、规则表都可能把 1GB 覆盖掉，
            // 这里在真正拉起 wine 之前再核一遍并写日志。
            // 老引擎（RenderWare / 早期 2D / Ren'Py）都是按驱动上报的显存来申请表面，
            // 报成 0（无上限）在手机上会直接"爆显存 → c0000005"。
            // 必须放在 dxwrapperConfig 解析之后：之前放在前面读到的是 null 字段，
            // 容器一打开就 NPE 直接闪退（2026-12-13 实机踩到，见 device_profile_session 日志）。
            if (GameEraPreset.wantsVideoMemoryCap(launchEra)) {
                String cap = String.valueOf(GameEraPreset.COMPAT_MAX_DEVICE_MEMORY_MB);
                if (DXWrappers.DXVK.equals(this.dxwrapper)) {
                    String currentDxCap = this.dxwrapperConfig[0].get("maxDeviceMemory", "0");
                    if ("0".equals(currentDxCap) || currentDxCap.isEmpty()) {
                        this.dxwrapperConfig[0].put("maxDeviceMemory", cap);
                        DeviceProfileFileLogger.step(launchEra + " era: DXVK maxDeviceMemory forced to " + cap + "MB");
                    }
                }
                if (GraphicsDrivers.TURNIP.equals(this.graphicsDriver[0])) {
                    String currentHeap = this.graphicsDriverConfig[0].get("maxDeviceMemory", "0");
                    if ("0".equals(currentHeap) || currentHeap.isEmpty()) {
                        this.graphicsDriverConfig[0].put("maxDeviceMemory", cap);
                        DeviceProfileFileLogger.step(launchEra + " era: TU_OVERRIDE_HEAP_SIZE forced to " + cap + "MB");
                    }
                }
            }
        }

        com.winlator.deviceprofile.DeviceProfileFileLogger.step("graphics config parsed: driver="
            + (graphicsDriver != null && graphicsDriver.length > 0 ? graphicsDriver[0] : "?")
            + " dxwrapper=" + dxwrapper);
        preloaderDialog.show(R.string.starting_up);

        inputControlsManager = new InputControlsManager(this);
        xServer = new XServer(this, screenInfo);
        xServer.setWinHandler(winHandler);
        final boolean[] flags = {false, shortcut != null || getIntent().hasExtra("exec_path")};
        xServer.windowManager.addOnWindowModificationListener(new WindowManager.OnWindowModificationListener() {
            @Override
            public void onUpdateWindowContent(Window window) {
                // 帧率不再靠窗口内容更新统计（见 setupUI 里的 setOnFrameRendered），这里什么都不做。
            }

            @Override
            public void onMapWindow(Window window) {
                if (!flags[0] && window.isRenderable() && !window.getClassName().isEmpty()) {
                    // 第一个可见窗口 = 容器真的起来了，这是"闪退"和"只是慢"的分界点。
                    DeviceProfileFileLogger.step("first window mapped: class=" + window.getClassName());
                    guestWindowMapped = true;
                    xServerView.getRenderer().setCursorVisible(true);
                    preloaderDialog.closeOnUiThread();
                    flags[0] = true;
                }

                if (flags[1] && window.attributes.isViewable() && window.isDesktopWindow()) {
                    window.attributes.setViewable(false);
                    if (window.attributes.isEnabled()) window.disableAllDescendants();
                }

                if (win32AppWorkarounds != null) win32AppWorkarounds.applyWindowWorkarounds(window);
                changeFrameRatingVisibility(window, true);
            }

            @Override
            public void onUnmapWindow(Window window) {
                // 窗口消失不再隐藏 HUD：全屏切换就是"unmap 旧窗口"，隐藏了就再也不回来。
                // HUD 在容器会话期间常驻，退出容器时随 Activity 一起结束。
            }
        });

        setupUI();
        com.winlator.deviceprofile.DeviceProfileFileLogger.step("setupUI done, starting background setup");

        Executors.newSingleThreadExecutor().execute(() -> {
            if (!isGenerateWineprefix()) {
                setupWineSystemFiles();
                extractGraphicsDriverFiles();
                changeWineAudioDriver();
            }
            setupXEnvironment();
        });
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.setSystemLocale(newBase));
    }

    /** 兜底：onCreate 里任何未捕获异常先落盘再抛出，避免"只有 session start 没有堆栈"。 */
    @Override
    protected void onStart() {
        try {
            com.winlator.deviceprofile.DeviceProfileFileLogger.step("activity onStart");
            super.onStart();
        }
        catch (Throwable e) {
            com.winlator.deviceprofile.DeviceProfileFileLogger.error(
                com.winlator.deviceprofile.DeviceProfileFileLogger.SESSION, "onStart failed", e);
            throw e;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == MainActivity.EDIT_INPUT_CONTROLS_REQUEST_CODE && resultCode == Activity.RESULT_OK) {
            if (editInputControlsCallback != null) {
                editInputControlsCallback.run();
                editInputControlsCallback = null;
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);

        if (hasFocus) {
            if (capturePointerOnExternalMouse) touchpadView.requestPointerCapture();

            if (winHandler != null && clipboardManager != null && clipboardManager.hasPrimaryClip()) {
                ClipData primaryClip = clipboardManager.getPrimaryClip();
                if (primaryClip != null && primaryClip.getItemCount() > 0) {
                    winHandler.setClipboardData(primaryClip.getItemAt(0).getText().toString());
                }
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (environment != null) {
            xServerView.onResume();
            environment.onResume();
        }
        ForegroundService.onResumeSession(this);
    }

    @Override
    public void onPause() {
        ForegroundService.onPauseSession(this);
        super.onPause();
        if (environment != null && !isInPictureInPictureMode()) {
            environment.onPause();
            xServerView.onPause();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        ForegroundService.setPipMode(isInPictureInPictureMode);
    }

    @Override
    protected void onDestroy() {
        // 正常退出登记：写 EXITED 并清零闪退连击，下次启动不再误判。
        // 旋转屏幕等配置变更同样会走 onDestroy，此时游戏还在跑，不能算退出。
        DeviceProfileFileLogger.step("activity onDestroy changingConfig=" + isChangingConfigurations());
        if (!isChangingConfigurations()) {
            try {
                DeviceProfileService.endRun(this, launchScope());
            }
            catch (Exception e) {
                Log.w("DeviceProfile", "endRun failed on destroy", e);
            }
        }
        winHandler.stop();
        if (environment != null) environment.stopEnvironmentComponents();
        // X 热路径日志平时只在内存里攒着（回调线程碰文件会拖死进程），
        // 正常收尾时主动刷一次，别把最后那几行现场丢掉。
        DeviceProfileFileLogger.flushHotPath();
        ForegroundService.stopSession(this);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (environment != null) {
            if (!drawerLayout.isDrawerOpen(GravityCompat.START)) {
                drawerLayout.openDrawer(GravityCompat.START);
            }
            else drawerLayout.closeDrawers();
        }
    }

    @Override
    public boolean onNavigationItemSelected(@NonNull MenuItem item) {
        final GLRenderer renderer = xServerView.getRenderer();
        switch (item.getItemId()) {
            case R.id.menu_item_keyboard:
                AppUtils.showKeyboard(this);
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_input_controls:
                showInputControlsDialog();
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_toggle_fullscreen:
                renderer.toggleFullscreen();
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_task_manager:
                (new TaskManagerDialog(this)).show();
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_active_windows:
                (new ActiveWindowsDialog(this)).show();
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_magnifier:
                if (magnifierView == null) {
                    final FrameLayout container = findViewById(R.id.FLXServerDisplay);
                    magnifierView = new MagnifierView(this);
                    magnifierView.setZoomButtonCallback((value) -> {
                        renderer.setMagnifierZoom(Mathf.clamp(renderer.getMagnifierZoom() + value, 1.0f, 3.0f));
                        magnifierView.setZoomValue(renderer.getMagnifierZoom());
                    });
                    magnifierView.setZoomValue(renderer.getMagnifierZoom());
                    magnifierView.setHideButtonCallback(() -> {
                        container.removeView(magnifierView);
                        magnifierView = null;
                    });
                    container.addView(magnifierView);
                }
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_screen_effect:
                (new ScreenEffectDialog(this)).show();
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_pip_mode:
                PictureInPictureParams pipParams = (new PictureInPictureParams.Builder())
                    .setAspectRatio(screenInfo.aspectRatio())
                    .build();
                enterPictureInPictureMode(pipParams);
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_logs:
                debugDialog.show();
                drawerLayout.closeDrawers();
                break;
            case R.id.menu_item_touchpad_help:
                showTouchpadHelpDialog();
                break;
            case R.id.menu_item_exit:
                exit();
                break;
        }
        return true;
    }

    public SharedPreferences getPreferences() {
        return preferences;
    }

    /**
     * guest 进程退出。原来这里直接 exit()，日志里就只剩"画面没了、app 自己重启回列表"，
     * 完全分不清是游戏自己退了、还是启动脚本失败。现在先落一条退出码 + 耗时 + 命令行。
     *
     * 另一个已知现象：容器刚建好的第一次启动常常还在初始化（服务/注册表/字体），
     * 没出窗口就退出。这一趟给用户一句明确提示，而不是让他以为预设又配坏了。
     */
    private void onGuestTerminated(int status) {
        long seconds = guestLaunchTimeMs > 0 ? (System.currentTimeMillis() - guestLaunchTimeMs) / 1000 : -1;
        DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
            "guest exited: status=" + status + " after=" + seconds + "s windowMapped=" + guestWindowMapped
                + " exec=" + guestExecLog);
        boolean looksLikeInit = firstLaunchOfContainer && !guestWindowMapped
            && (seconds < 0 || seconds < FIRST_LAUNCH_EXIT_GRACE_SECONDS);
        if (looksLikeInit) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.LAUNCH,
                "first launch exited before any window: prefix still initializing, asking user to relaunch");
            runOnUiThread(() -> {
                try {
                    android.widget.Toast.makeText(this, getString(R.string.first_launch_retry_hint),
                        android.widget.Toast.LENGTH_LONG).show();
                }
                catch (Throwable t) {
                    Log.w("Winlator", "first launch hint toast failed", t);
                }
            });
            // 提示要能看见：先留 2 秒再走原来的重启流程。
            new Handler(Looper.getMainLooper()).postDelayed(this::exit, 2000L);
            return;
        }
        exit();
    }

    private void exit() {
        DeviceProfileFileLogger.step("exit() called: stopping environment and restarting app");
        winHandler.stop();
        if (environment != null) environment.stopEnvironmentComponents();

        Intent intent = getIntent();
        if (intent.hasExtra("exec_path")) {
            AppUtils.RestartApplicationOptions options = new AppUtils.RestartApplicationOptions();
            options.containerId = container.id;
            options.startPath = FileUtils.getDirname(intent.getStringExtra("exec_path"));
            AppUtils.restartApplication(this, options);
        }
        else AppUtils.restartApplication(this);
        ForegroundService.stopSession(this);
    }

    private void setupWineSystemFiles() {
        // 本地运行库包：新建容器时已经装过；这里补一次只为兼容旧容器和"后来才打进 APK"的包。
        // 幂等（版本标记命中就直接返回），失败只记日志，不影响启动。
        ContainerAddonsAndroid.installIfNeeded(this, container.getRootDir());

        String appVersion = String.valueOf(AppUtils.getVersionCode(this));
        String rfsVersion = String.valueOf(rootFS.getVersion());
        boolean containerDataChanged = false;

        boolean wineprefixWasUpdated = WineUtils.isWineprefixWasUpdated(container);
        if (!container.getExtra("appVersion").equals(appVersion) || !container.getExtra("rfsVersion").equals(rfsVersion) || wineprefixWasUpdated) {
            applyGeneralPatches(container);
            container.putExtra("appVersion", appVersion);
            container.putExtra("rfsVersion", rfsVersion);
            containerDataChanged = true;
        }

        if (verifyUserRegistry()) containerDataChanged = true;
        if (extractDXWrapperFiles()) containerDataChanged = true;

        if (!wincomponents.equals(container.getExtra("wincomponents"))) {
            extractWinComponentFiles();
            container.putExtra("wincomponents", wincomponents);
            containerDataChanged = true;
        }

        String desktopTheme = container.getDesktopTheme();
        if (!(desktopTheme+","+xServer.screenInfo).equals(container.getExtra("desktopTheme"))) {
            WineThemeManager.apply(this, new WineThemeManager.ThemeInfo(desktopTheme), xServer.screenInfo);
            container.putExtra("desktopTheme", desktopTheme+","+xServer.screenInfo);
            containerDataChanged = true;
        }

        WineStartMenuCreator.create(this, container);
        WineUtils.createDosdevicesSymlinks(container, true);
        // Ren'Py 7.x SDK 的 Python 2.7 在 Wine 下会因 SocketServer/socketserver 大小写冲突
        // 在启动器 import webserver 时崩溃。启动容器时就修好，双保险。
        for (Drive drive : container.drivesIterator()) RenpyCompatFix.fixDriveRoot(new File(drive.path));

        String startupSelection = String.valueOf(container.getStartupSelection());
        if (!startupSelection.equals(container.getExtra("startupSelection")) || wineprefixWasUpdated) {
            WineUtils.changeServicesStatus(container, container.getStartupSelection());
            container.putExtra("startupSelection", startupSelection);
            containerDataChanged = true;
        }

        boolean openAndroidBrowserFromWine = preferences.getBoolean("open_android_browser_from_wine", true);
        String openAndroidBrowserFromWineStr = openAndroidBrowserFromWine ? "t" : "f";
        if (!openAndroidBrowserFromWineStr.equals(container.getExtra("openAndroidBrowserFromWine")) || wineprefixWasUpdated) {
            WineUtils.changeBrowsersRegistryKey(container, openAndroidBrowserFromWine);
            container.putExtra("openAndroidBrowserFromWine", openAndroidBrowserFromWineStr);
            containerDataChanged = true;
        }

        if (containerDataChanged) container.saveData();
    }

    private void setupXEnvironment() {
        String rootPath = rootFS.getRootDir().getPath();
        envVars.put("MESA_DEBUG", "silent");
        envVars.put("MESA_NO_ERROR", "1");
        envVars.put("WINEPREFIX", rootPath+RootFS.WINEPREFIX);
        envVars.put("WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER", "1");

        boolean enableWineDebug = preferences.getBoolean("enable_wine_debug", false);
        String wineDebugChannels = preferences.getString("wine_debug_channels", SettingsFragment.DEFAULT_WINE_DEBUG_CHANNELS);
        envVars.put("WINEDEBUG", enableWineDebug && !wineDebugChannels.isEmpty() ? "+"+wineDebugChannels.replace(",", ",+") : "-all");

        FileUtils.clear(rootFS.getTmpDir());

        GuestProgramLauncherComponent guestProgramLauncherComponent = new GuestProgramLauncherComponent();

        if (container != null) {
            if (container.getHUDMode() == FrameRating.Mode.FULL.ordinal()) envVars.put("X11_WND_GPU_INFO", "1");

            String desktopName = shortcut != null || getIntent().hasExtra("exec_path") ? "nogui" : "shell";
            String guestExecutable = "wine explorer /desktop="+desktopName+","+xServer.screenInfo+" "+getWineStartCommand();
            guestProgramLauncherComponent.setGuestExecutable(guestExecutable);
            guestExecLog = guestExecutable;

            envVars.putAll(container.getEnvVars());
            if (shortcut != null) envVars.putAll(shortcut.getExtra("envVars"));
            // 旧版本升级上来的容器可能残留 ZINK_*：这几档（古董 / 怀旧 / 2D）已经完全不碰 Zink，
            // 保存路径会删，但"只启动不保存"的老容器只有这里能兜住 —— 否则 ZINK_DEBUG
            // 会被 Zink 之外的驱动当成噪声带进环境。只删不写，不动用户自己设的其他变量。
            for (String legacyKey : GameEraPreset.envVarsToRemove(container.getGameEra())) {
                if (envVars.has(legacyKey)) {
                    envVars.remove(legacyKey);
                    DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                        "legacy env dropped: " + legacyKey + " (era=" + container.getGameEra() + ")");
                }
            }
            if (GameEraPreset.isOldGameEra(container.getGameEra())) {
                // 稳定/流畅模式都强制关闭 Mesa glthread。Gladio 不保证支持 Mesa 的
                // glthread 线程模型；即使变量被忽略，也按"关闭"处理并留下原因，避免
                // 老游戏把渲染/音频线程再拆成更多 GL worker。
                boolean changed = !"false".equals(envVars.get("mesa_glthread"));
                envVars.put("mesa_glthread", "false");
                envVars.put("MESA_GLTHREAD", "false");
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                    "era env forced: mesa_glthread=false (era=" + container.getGameEra()
                        + ", Gladio old-game policy, no Mesa glthread guarantee"
                        + (changed ? ", changed" : "") + ")");
            }
            if (!envVars.has("WINEESYNC")) envVars.put("WINEESYNC", "1");

            guestProgramLauncherComponent.setBox64Preset(shortcut != null ? shortcut.getExtra("box64Preset", container.getBox64Preset()) : container.getBox64Preset());
        }

        environment = new XEnvironment(this, rootFS);
        environment.addComponent(new SysVSharedMemoryComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.SYSVSHM_SERVER_PATH)));
        environment.addComponent(new XServerComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.XSERVER_PATH)));
        environment.addComponent(new NetworkInfoUpdateComponent());

        if (audioDriver.equals(AudioDrivers.ALSA)) {
            envVars.put("ANDROID_ALSA_SERVER", rootPath+UnixSocketConfig.ALSA_SERVER_PATH);
            envVars.put("ANDROID_ASERVER_USE_SHM", ALSAClient.USE_SHARED_MEMORY ? "true" : "false");

            ALSAClient.Options options = ALSAClient.Options.fromKeyValueSet(audioDriverConfig);
            environment.addComponent(new ALSAServerComponent(UnixSocketConfig.create(rootPath, UnixSocketConfig.ALSA_SERVER_PATH), options));
        }
        else if (audioDriver.equals(AudioDrivers.PULSEAUDIO)) {
            PulseAudioComponent pulseAudioComponent = new PulseAudioComponent(UnixSocketConfig.create(rootPath, UnixSocketConfig.PULSE_SERVER_PATH));
            envVars.put("PULSE_SERVER", rootPath+UnixSocketConfig.PULSE_SERVER_PATH);

            if (!audioDriverConfig.isEmpty()) {
                envVars.put("PULSE_LATENCY_MSEC", audioDriverConfig.getInt("latencyMillis", AudioDriverConfigDialog.DEFAULT_LATENCY_MILLIS));
                pulseAudioComponent.setVolume(audioDriverConfig.getFloat("volume", AudioDriverConfigDialog.DEFAULT_VOLUME));
                pulseAudioComponent.setPerformanceMode(audioDriverConfig.getInt("performanceMode", AudioDriverConfigDialog.DEFAULT_PERFORMANCE_MODE));
            }
            else envVars.put("PULSE_LATENCY_MSEC", AudioDriverConfigDialog.DEFAULT_LATENCY_MILLIS);
            environment.addComponent(pulseAudioComponent);
        }

        if (GraphicsDrivers.isVulkanDisabled(graphicsDriver[0])) {
            // 不加载 Vortek：这台设备的 Vulkan 建 instance 就会把进程带走（Mali/麒麟），
            // 桌面只走 OpenGL（Gladio/VirGL），这也是"无 Vulkan"档位存在的意义。
            DeviceProfileFileLogger.step("vulkan driver disabled, Vortek renderer not started");
        }
        if (graphicsDriver[0].equals(GraphicsDrivers.VORTEK)) {
            DeviceProfileFileLogger.step("starting Vortek renderer (Vulkan instance will be created)");
            VortekRendererComponent.Options options = VortekRendererComponent.Options.fromKeyValueSet(this, graphicsDriverConfig[0]);
            VortekRendererComponent vortekRendererComponent = new VortekRendererComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.VORTEK_SERVER_PATH), options);
            environment.addComponent(vortekRendererComponent);
        }
        if (graphicsDriver[1].equals(GraphicsDrivers.VIRGL)) {
            environment.addComponent(new VirGLRendererComponent(xServer, UnixSocketConfig.create(rootPath, UnixSocketConfig.VIRGL_SERVER_PATH)));
        }

        guestProgramLauncherComponent.setEnvVars(envVars);
        guestProgramLauncherComponent.setTerminationCallback(this::onGuestTerminated);
        // 建好容器后的第一次启动：这一趟经常还在初始化（服务/注册表/字体），
        // 提前退出是已知现象而不是配置错误，记下来好在退出时给出准确提示。
        if (container != null && !"1".equals(container.getExtra("firstLaunchDone"))) {
            firstLaunchOfContainer = true;
            container.putExtra("firstLaunchDone", "1");
            container.saveData();
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                "first launch of container " + container.id + ", early exit will be reported as initialization");
        }
        environment.addComponent(guestProgramLauncherComponent);

        if (isGenerateWineprefix()) {
            wineInfo = getIntent().getParcelableExtra("wine_info");
            if (wineInfo != null) WineInstaller.generateWineprefix(wineInfo, environment);
        }
        if (overrideEnvVars != null) {
            envVars.putAll(overrideEnvVars);
            overrideEnvVars = null;
        }
        // 稳定模式关掉 D8VK 后，D3D8 走 Wine 自带 D3D8/OpenGL；DXVK 的 maxFrameRate
        // 不会作用到这条链路。这里在 host 的 swap ack 前限速，让“锁 30 帧”对
        // D3D8 也真正生效，避免老游戏在高帧率下出现时序/对象生命周期崩溃。
        int hostFpsLimit = 0;
        String frameRateText = dxwrapperConfig != null && dxwrapperConfig.length > 0
            ? dxwrapperConfig[0].get("framerate", "0") : "0";
        try {
            hostFpsLimit = Integer.parseInt(frameRateText.trim());
        }
        catch (NumberFormatException ignored) { }
        if (isD8VKEnabled() || dxwrapper.equals(DXWrappers.WINED3D)) hostFpsLimit = 0;
        GLXExtension.setFrameRateLimit(hostFpsLimit);
        int appliedHostFpsLimit = GLXExtension.getFrameRateLimit();
        DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
            "host frame limiter: " + (appliedHostFpsLimit > 0 ? appliedHostFpsLimit + " fps" : "off")
                + " (framerate=" + frameRateText + ", d8vk=" + (isD8VKEnabled() ? "1" : "0") + ")");
        // 启动前把真正生效的图形链路写进日志：闪退时这几行就是全部线索。
        DeviceProfileFileLogger.step("launch env: vulkan=" + graphicsDriver[0]
            + " opengl=" + graphicsDriver[1]
            + " dxwrapper=" + dxwrapper
            + " d8vk=" + (isD8VKEnabled() ? "1" : "0")
            + " GALLIUM_DRIVER=" + envVars.get("GALLIUM_DRIVER")
            + " prefixExists=" + new File(rootPath + RootFS.WINEPREFIX + "/system.reg").isFile()
            + " vortekComponent=" + graphicsDriver[0].equals(GraphicsDrivers.VORTEK));
        environment.startEnvironmentComponents();
        guestLaunchTimeMs = System.currentTimeMillis();
        DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
            "guest exec: " + guestExecLog + " (d8vk=" + (isD8VKEnabled() ? "1" : "0") + ")");
        DeviceProfileFileLogger.step("environment components started, waiting for guest window");
        startLaunchWatchdog();

        winHandler.start();
        envVars.clear();
        graphicsDriver = null;
        dxwrapperConfig = null;
        graphicsDriverConfig = null;
        audioDriver = null;
        audioDriverConfig = null;
        wincomponents = null;
    }

    /**
     * 装原生信号处理器：进程被 SIGSEGV/SIGABRT 带走时，会把 signal/地址/PC 写进
     * device_profile_crash.txt。什么都不写 = 进程是被系统杀掉的，不是崩的。
     */
    private void installNativeCrashReporter() {
        try {
            java.io.File dir = com.winlator.deviceprofile.DeviceProfileFileLogger.currentDir();
            if (dir == null) return;
            java.io.File file = new java.io.File(dir, "device_profile_crash.txt");
            boolean installed = com.winlator.core.NativeCrashReporter.installIfPossible(file.getPath());
            com.winlator.deviceprofile.DeviceProfileFileLogger.step("native crash reporter installed=" + installed
                + " file=" + file.getPath());
        }
        catch (Throwable t) {
            com.winlator.deviceprofile.DeviceProfileFileLogger.error(
                com.winlator.deviceprofile.DeviceProfileFileLogger.SESSION,
                "cannot install native crash reporter", t);
        }
    }

    /**
     * 启动后 60 秒的存活心跳 + 内存探针。
     *
     * 这台机器上的闪退没有任何 Java 异常、也没有 guest 退出记录（进程是被原生代码带走的），
     * 那么"最后一条心跳 + 那一刻的可用内存"就是唯一能区分"驱动崩"还是"被系统 OOM 杀"的证据。
     * 只在启动期跑，一小时也写不了几 KB。
     */
    private void startLaunchWatchdog() {
        final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        final java.util.concurrent.atomic.AtomicInteger mainTick = new java.util.concurrent.atomic.AtomicInteger(0);
        new Thread(() -> {
            // 主线程一旦卡死（ANR 被杀）日志里也是"什么都没有"，这里每秒投一个空任务验证它活着。
            for (int i = 1; i <= 60; i++) {
                final int tick = i;
                mainHandler.post(() -> mainTick.set(tick));
                try {
                    Thread.sleep(1000L);
                }
                catch (InterruptedException e) {
                    return;
                }
                try {
                    long availMb = 0;
                    java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.FileReader("/proc/meminfo"));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("MemAvailable:")) {
                            availMb = Long.parseLong(line.replaceAll("[^0-9]", "")) / 1024L;
                            break;
                        }
                    }
                    reader.close();
                    long nativeMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L);
                    long javaMb = Runtime.getRuntime().totalMemory() / (1024L * 1024L);
                    int blockedFor = i - mainTick.get();
                    DeviceProfileFileLogger.step("alive " + i + "s availMb=" + availMb
                        + " javaHeapMb=" + javaMb + " nativeMb=" + nativeMb
                        + (blockedFor > 2 ? " MAIN_THREAD_BLOCKED=" + blockedFor + "s" : ""));
                }
                catch (Throwable ignored) {
                }
            }
        }, "launch-watchdog").start();
    }

    /**
     * 鼠标是否始终画在最上层。容器/快捷方式上的 "alwaysShowCursor"（"1"/"0"）说了算，
     * 默认关：原版 Winlator 的行为，光标只出现在窗口内容里。
     */
    private boolean isAlwaysShowCursorEnabled() {
        try {
            if (shortcut != null && !shortcut.getExtra("alwaysShowCursor").isEmpty()) {
                return "1".equals(shortcut.getExtra("alwaysShowCursor"));
            }
            if (container != null && !container.getExtra("alwaysShowCursor").isEmpty()) {
                return "1".equals(container.getExtra("alwaysShowCursor"));
            }
        }
        catch (Throwable ignored) {
        }
        return false;
    }

    /** 游戏内设置页勾选后立刻落盘，下次启动保持同一个状态。 */
    private void setAlwaysShowCursorEnabled(boolean enabled) {
        String value = enabled ? "1" : "0";
        try {
            if (shortcut != null) {
                shortcut.putExtra("alwaysShowCursor", value);
                shortcut.saveData();
            }
            if (container != null) {
                container.putExtra("alwaysShowCursor", value);
                container.saveData();
            }
        }
        catch (Throwable ignored) {
        }
    }

    private void setupUI() {
        FrameLayout rootView = findViewById(R.id.FLXServerDisplay);
        xServerView = new XServerView(this, xServer);
        final GLRenderer renderer = xServerView.getRenderer();
        renderer.setCursorVisible(false);
        // 鼠标始终在最上层：容器级开关，默认关（原版行为：光标只出现在窗口里）。
        // 开启后即使游戏把系统光标藏了，也硬画一个内置箭头在最上层。
        renderer.setAlwaysShowCursor(isAlwaysShowCursorEnabled());
        renderer.setCursorColor(preferences.getInt("cursor_color", 0xffffff));
        renderer.setCursorScale(preferences.getFloat("cursor_scale", 1.0f));
        renderer.setForceWindowsFullscreen(shortcut != null && shortcut.getExtra("forceFullscreen", "0").equals("1"));

        xServer.setRenderer(renderer);
        rootView.addView(xServerView);

        globalCursorSpeed = preferences.getFloat("cursor_speed", 1.0f);
        capturePointerOnExternalMouse = preferences.getBoolean("capture_pointer_on_external_mouse", true);
        touchpadView = new TouchpadView(this, xServer, capturePointerOnExternalMouse);
        touchpadView.setSensitivity(globalCursorSpeed);
        touchpadView.setMoveCursorToTouchpoint(preferences.getBoolean("move_cursor_to_touchpoint", false));
        touchpadView.setFourFingersTapCallback(() -> {
            if (!drawerLayout.isDrawerOpen(GravityCompat.START)) drawerLayout.openDrawer(GravityCompat.START);
        });
        rootView.addView(touchpadView);

        inputControlsView = new InputControlsView(this);
        inputControlsView.setOverlayOpacity(preferences.getFloat("overlay_opacity", InputControlsView.DEFAULT_OVERLAY_OPACITY));
        inputControlsView.setTouchpadView(touchpadView);
        inputControlsView.setXServer(xServer);
        inputControlsView.setVisibility(View.GONE);
        rootView.addView(inputControlsView);

        if (container != null && container.getHUDMode() != FrameRating.Mode.DISABLED.ordinal()) {
            frameRating = new FrameRating(this);
            frameRating.setMode(FrameRating.Mode.values()[container.getHUDMode()]);
            frameRating.setVisibility(View.GONE);
            rootView.addView(frameRating);
            // 帧计数挂在"真正画完一帧"的回调上（GLSurfaceView 是 WHEN_DIRTY，绘制即呈现）。
            // 以前挂在 X 窗口内容更新上，全屏/换分辨率后窗口一换就断粮，所以 3D 画面一出来就消失。
            renderer.setOnFrameRendered(() -> {
                FrameRating hud = frameRating;
                if (hud != null) hud.update();
            });
        }

        if (shortcut != null) {
            String controlsProfile = shortcut.getExtra("controlsProfile");
            if (!controlsProfile.isEmpty()) {
                ControlsProfile profile = inputControlsManager.getProfile(Integer.parseInt(controlsProfile));
                if (profile != null) showInputControls(profile);
            }
        }

        if (MainActivity.DEBUG_MODE) rootView.addView(AppUtils.createDebugMsgTextView(this));
        AppUtils.observeSoftKeyboardVisibility(drawerLayout, renderer::setScreenOffsetYRelativeToCursor);
    }

    private void showInputControlsDialog() {
        final ContentDialog dialog = new ContentDialog(this, R.layout.input_controls_dialog);
        dialog.setTitle(R.string.input_controls);
        dialog.setIcon(R.drawable.icon_input_controls);

        final Spinner sProfile = dialog.findViewById(R.id.SProfile);
        Runnable loadProfileSpinner = () -> {
            ArrayList<ControlsProfile> profiles = inputControlsManager.getProfiles(true);
            ArrayList<String> profileItems = new ArrayList<>();
            int selectedPosition = 0;
            profileItems.add("-- "+getString(R.string.disabled)+" --");
            for (int i = 0; i < profiles.size(); i++) {
                ControlsProfile profile = profiles.get(i);
                if (profile == inputControlsView.getProfile()) selectedPosition = i + 1;
                profileItems.add(profile.getName());
            }

            sProfile.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, profileItems));
            sProfile.setSelection(selectedPosition);
        };
        loadProfileSpinner.run();

        final CheckBox cbRelativeMouseMovement = dialog.findViewById(R.id.CBRelativeMouseMovement);
        cbRelativeMouseMovement.setChecked(xServer.isRelativeMouseMovement());

        final CheckBox cbShowTouchscreenControls = dialog.findViewById(R.id.CBShowTouchscreenControls);
        cbShowTouchscreenControls.setChecked(inputControlsView.isShowTouchscreenControls());

        final CheckBox cbAlwaysShowCursor = dialog.findViewById(R.id.CBAlwaysShowCursor);
        cbAlwaysShowCursor.setChecked(isAlwaysShowCursorEnabled());

        dialog.findViewById(R.id.BTSettings).setOnClickListener((v) -> {
            int position = sProfile.getSelectedItemPosition();
            Intent intent = new Intent(this, MainActivity.class);
            intent.putExtra("edit_input_controls", true);
            intent.putExtra("selected_profile_id", position > 0 ? inputControlsManager.getProfiles().get(position - 1).id : 0);
            editInputControlsCallback = () -> {
                hideInputControls();
                inputControlsManager.loadProfiles(true);
                loadProfileSpinner.run();
            };
            startActivityForResult(intent, MainActivity.EDIT_INPUT_CONTROLS_REQUEST_CODE);
        });

        dialog.setOnConfirmCallback(() -> {
            boolean alwaysShowCursor = cbAlwaysShowCursor.isChecked();
            // 跟着容器走：同一个容器下次启动还是这个状态，别的容器不受影响。
            setAlwaysShowCursorEnabled(alwaysShowCursor);
            xServerView.getRenderer().setAlwaysShowCursor(alwaysShowCursor);
            xServer.setRelativeMouseMovement(cbRelativeMouseMovement.isChecked());
            inputControlsView.setShowTouchscreenControls(cbShowTouchscreenControls.isChecked());
            int position = sProfile.getSelectedItemPosition();
            if (position > 0) {
                showInputControls(inputControlsManager.getProfiles().get(position - 1));
            }
            else hideInputControls();
        });

        dialog.show();
    }

    private void showInputControls(ControlsProfile profile) {
        inputControlsView.setVisibility(View.VISIBLE);
        inputControlsView.requestFocus();
        inputControlsView.setProfile(profile);

        touchpadView.setSensitivity(profile.getCursorSpeed() * globalCursorSpeed);
        touchpadView.setPointerButtonRightEnabled(false);

        GLRenderer renderer = xServerView.getRenderer();
        if (profile.isDisableMouseInput()) {
            renderer.setCursorVisible(false);
            touchpadView.setEnabled(false);
        }
        else {
            renderer.setCursorVisible(true);
            touchpadView.setEnabled(true);
        }

        inputControlsView.invalidate();
    }

    private void hideInputControls() {
        inputControlsView.setShowTouchscreenControls(true);
        inputControlsView.setVisibility(View.GONE);
        inputControlsView.setProfile(null);

        touchpadView.setSensitivity(globalCursorSpeed);
        touchpadView.setPointerButtonLeftEnabled(true);
        touchpadView.setPointerButtonRightEnabled(true);

        if (!touchpadView.isEnabled()) {
            touchpadView.setEnabled(true);
            xServerView.getRenderer().setCursorVisible(true);
        }

        inputControlsView.invalidate();
    }

    /**
     * R3 前置判定（dry-run）：只读设备指纹与规则表，把"将要做/被跳过/冲突"记进日志。
     * 不删除文件、不解压、不改动 envVars、不影响后续原有逻辑。
     *
     * 同时承担闪退登记：scope = 容器 + exe，首次进入时写 RUNNING 并取回判定结果，
     * 后续 stage 复用同一份判定，不会把自己写的 RUNNING 误读成闪退。
     * 判定为闪退只弹窗，不改任何参数。
     */
    private void logDeviceOptimizationPlan(String stage) {
        try {
            Map<String, String> runtimeFacts = new HashMap<>();
            if (graphicsDriver != null && graphicsDriver.length > 0 && graphicsDriver[0] != null) {
                runtimeFacts.put(DeviceFingerprint.PRIMARY_DRIVER, graphicsDriver[0]);
            }
            // DXVK_ASYNC 只在 async 分支版本上存在，把实际选择的版本作为事实交给规则表判断，
            // 避免规则无条件写一个对当前组件无效的变量。
            if (DXWrappers.DXVK.equals(dxwrapper) && dxwrapperConfig != null && dxwrapperConfig.length > 0) {
                String dxvkVersion = dxwrapperConfig[0].get("version");
                if (dxvkVersion != null && !dxvkVersion.isEmpty()) {
                    runtimeFacts.put(DeviceFingerprint.DXVK_VERSION, dxvkVersion);
                }
            }
            if (container != null && GameEraPreset.isPreset(container.getGameEra())) {
                runtimeFacts.put(DeviceFingerprint.GAME_ERA, container.getGameEra());
            }

            // 登记会话事实：box64 rc 注入与设备适配页都没有 Container，靠这里补齐驱动，
            // 否则它们会少命中一批 turnip 规则（页面显示与启动生效不一致）。
            DeviceProfileService.setLaunchFacts(runtimeFacts);

            final String scope = launchScope();
            if (scope != null) {
                String rulesetVersion = "";
                RuleSet ruleSet = DeviceProfileService.getRuleSet(this);
                if (ruleSet != null) rulesetVersion = ruleSet.rulesetVersion();
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.SESSION, "game launch scope=" + scope + " stage=" + stage);
                final LaunchGuard.Diagnosis diagnosis = DeviceProfileService.beginRun(this, scope, rulesetVersion);
                if (diagnosis.shouldPrompt()) {
                    // 用户要求：进容器不打任何弹窗。闪退只记账写日志，不再打扰。
                    DeviceProfileFileLogger.warn(DeviceProfileFileLogger.STATE,
                        "crash detected (no dialog by user request): " + diagnosis.describe());
                }
            }

            OptimizationPlan plan = DeviceProfileService.resolve(this, runtimeFacts, "launch:"+stage);
            applyOldGameAffinityOverride(plan);

            for (Action action : plan.actions()) {
                Log.i("DeviceProfile", "["+stage+"] dry-run would apply: "+action);
            }
            // 兼容性警告（例如三星 Xclipse）：规则表给原文，这里只负责弹一次。
            java.util.List<String> warnings = new java.util.ArrayList<>();
            for (Action action : plan.actions()) {
                if (action.isWarning()) warnings.add(action.value());
            }
            if (!warnings.isEmpty()) {
                // 同上：兼容性提示只进日志，不在启动时弹窗。
                for (String warning : warnings) {
                    DeviceProfileFileLogger.warn(DeviceProfileFileLogger.LAUNCH,
                        "compatibility warning (no dialog by user request): "
                            + warning.replace("\n", " / "));
                }
            }
            for (String skipped : plan.skipped()) {
                Log.i("DeviceProfile", "["+stage+"] dry-run skipped: "+skipped);
            }
            for (OptimizationPlan.Conflict conflict : plan.conflicts()) {
                Log.w("DeviceProfile", "["+stage+"] dry-run conflict: "+conflict);
            }
        }
        catch (Exception e) {
            Log.w("DeviceProfile", "["+stage+"] dry-run gate failed, continuing original flow", e);
        }
    }

    /**
     * launch 阶段的 plan 原本只做 dry-run。老游戏默认绑 2 个大核的旧容器如果已经在用
     * 6,7，启动时把它放宽到 plan 算出的 4 个高性能核；只改本次运行的任务亲和性，
     * 不改容器文件，也不覆盖用户手动设置过的其它 CPU 列表。
     */
    private void applyOldGameAffinityOverride(OptimizationPlan plan) {
        if (win32AppWorkarounds == null || container == null || plan == null) return;
        if (!GameEraPreset.isOldGameEra(container.getGameEra())) return;
        if (!getSharedPreferences("device_profile", MODE_PRIVATE).getBoolean("auto_adapt", true)) {
            // 用户关闭了自动适配：launch 阶段只应做日志，不应绕过去改运行时亲和性。
            return;
        }
        DeviceFingerprint fp = DeviceProfileService.getFingerprint(this);
        String bigList = DeviceProfileService.buildBigCoreCsv(fp);
        String perfList = DeviceProfileService.buildPerformanceCoreCsv(fp);
        if (bigList.isEmpty()) return;
        String cpuList = container.getCPUList(true);
        String cpuListWoW64 = container.getCPUListWoW64(true);
        // 只认"容器里还是预设自动写入的列表"（旧版 2 核，或新版 4 个高性能核）；
        // 手动改成别的组合时不碰。这样用户手动关闭开关也能把 4 核自动值释放掉。
        boolean autoBig = bigList.equals(cpuList) && bigList.equals(cpuListWoW64);
        boolean autoPerf = !perfList.isEmpty()
            && perfList.equals(cpuList) && perfList.equals(cpuListWoW64);
        if (!autoBig && !autoPerf) return;

        Action cpuAction = null;
        for (Action action : plan.actions()) {
            if (action.kind() == Action.Kind.CPU_LIST) {
                cpuAction = action;
                break;
            }
        }
        String target;
        if (cpuAction != null) {
            target = cpuAction.value();
        }
        else if (!DeviceProfileService.bigCoreOnly(this)) {
            // 手动关闭“只用高性能核”时，旧容器里遗留的 2 核列表也应在这次启动被解除。
            target = Container.getFallbackCPUList();
        }
        else {
            return;
        }
        if (target.isEmpty()) return;
        win32AppWorkarounds.setTaskAffinityCsv(target, target);
        DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
            "old-game launch affinity override: " + cpuList + " -> " + target);
    }

    /** 闪退检测作用域：容器 + 启动的 exe。拿不到 exe 时退化为容器级。 */
    private String launchScope() {
        if (container == null) return null;
        String exe = shortcut != null && shortcut.path != null ? shortcut.path : "";
        return DeviceProfileService.scopeOf(container.id, exe);
    }

    private void extractGraphicsDriverFiles() {
        logDeviceOptimizationPlan("graphics-driver");
        envVars.put("vblank_mode", "0");

        String cacheId = "";
        if (graphicsDriver[0].equals(GraphicsDrivers.TURNIP)) {
            cacheId += graphicsDriver[0]+"-"+graphicsDriverConfig[0].get("version", DefaultVersion.TURNIP);
        }
        else cacheId += graphicsDriver[0]+"-"+DefaultVersion.valueOf(graphicsDriver[0]);
        cacheId += "-"+graphicsDriver[1]+"-"+DefaultVersion.valueOf(graphicsDriver[1]);

        String currentGraphicsDriver = preferences.getString("current_graphics_driver", "");
        boolean changed = !cacheId.equals(currentGraphicsDriver);
        File rootDir = rootFS.getRootDir();
        File libDir = rootFS.getLibDir();

        if (changed) {
            FileUtils.delete(new File(libDir, "libvulkan_freedreno.so"));
            FileUtils.delete(new File(libDir, "libvulkan_vortek.so"));
            FileUtils.delete(new File(libDir, "libGL.so.1.7.0"));

            File vulkanICDDir = new File(rootDir, "/usr/share/vulkan/icd.d");
            FileUtils.delete(vulkanICDDir);
            vulkanICDDir.mkdirs();

            preferences.edit().putString("current_graphics_driver", cacheId).apply();
        }

        if (graphicsDriver[0].equals(GraphicsDrivers.TURNIP)) {
            TurnipConfigDialog.setEnvVars(this, graphicsDriverConfig[0], envVars);

            if (changed) {
                String version = graphicsDriverConfig[0].get("version", DefaultVersion.TURNIP);
                GeneralComponents.extractFile(GeneralComponents.Type.TURNIP, this, version, DefaultVersion.TURNIP);
            }
        }
        else if (graphicsDriver[0].equals(GraphicsDrivers.VORTEK) && (changed || MainActivity.DEBUG_MODE)) {
            TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "graphics_driver/vortek-" + DefaultVersion.VORTEK + ".tzst", rootDir);
        }

        switch (graphicsDriver[1]) {
            case GraphicsDrivers.ZINK:
                envVars.put("GALLIUM_DRIVER", "zink");
                envVars.put("ZINK_CONTEXT_THREADED", "1");
                if (graphicsDriver[0].equals(GraphicsDrivers.VORTEK)) envVars.put("MESA_GL_VERSION_OVERRIDE", "3.3");

                if (changed) TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "graphics_driver/zink-"+DefaultVersion.ZINK+".tzst", rootDir);
                break;
            case GraphicsDrivers.VIRGL:
                envVars.put("GALLIUM_DRIVER", "virpipe");
                envVars.put("VIRGL_NO_READBACK", "true");
                envVars.put("VIRGL_SERVER_PATH", rootDir+UnixSocketConfig.VIRGL_SERVER_PATH);
                VirGLConfigDialog.setEnvVars(graphicsDriverConfig[1], envVars);

                if (changed) TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "graphics_driver/virgl-"+DefaultVersion.VIRGL+".tzst", rootDir);
                break;
            case GraphicsDrivers.GLADIO:
                envVars.put("GLADIO_NO_ERROR", "1");

                if (changed || MainActivity.DEBUG_MODE) TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "graphics_driver/gladio-"+DefaultVersion.GLADIO+".tzst", rootDir);
                break;
        }
    }

    private void showTouchpadHelpDialog() {
        ContentDialog dialog = new ContentDialog(this, R.layout.touchpad_help_dialog);
        dialog.setTitle(R.string.touchpad_help);
        dialog.setIcon(R.drawable.icon_help);
        dialog.findViewById(R.id.BTCancel).setVisibility(View.GONE);
        dialog.show();
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return !winHandler.onGenericMotionEvent(event) && !touchpadView.onExternalMouseEvent(event) && super.dispatchGenericMotionEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return (!inputControlsView.onKeyEvent(event) && !winHandler.onKeyEvent(event) && xServer.keyboard.onKeyEvent(event)) ||
               (!ExternalController.isGameController(event.getDevice()) && super.dispatchKeyEvent(event));
    }

    public InputControlsView getInputControlsView() {
        return inputControlsView;
    }

    /** 容器/快捷方式上的 D8VK 开关，默认开；关掉则用 Wine 自带 d3d8。 */
    private boolean isD8VKEnabled() {
        // D8VK 是 D3D8 -> Vulkan，最终落到 Vortek；Mali 上这条链路出不了图，
        // 进游戏直接崩（麒麟 710A 实测：esync 之后就没了）。Mali 一律走 Wine 自带 d3d8。
        if (GraphicsDrivers.isVulkanDisabled(graphicsDriver[0])) {
            DeviceProfileFileLogger.step("d8vk disabled: Vulkan turned off for this container, using wine d3d8");
            return false;
        }
        if (com.winlator.core.GPUHelper.isMali(this)) {
            DeviceProfileFileLogger.step("d8vk disabled: Mali has no usable Vulkan path, using wine d3d8");
            return false;
        }
        try {
            if (shortcut != null) {
                String fromShortcut = shortcut.getExtra("d8vk");
                if (!fromShortcut.isEmpty()) return "1".equals(fromShortcut);
            }
            if (container != null && !container.getExtra("d8vk", "1").isEmpty()) {
                return "1".equals(container.getExtra("d8vk", "1"));
            }
        }
        catch (Throwable e) {
            Log.w("XServerDisplayActivity", "cannot read d8vk flag", e);
        }
        return true;
    }

    private boolean extractDXWrapperFiles() {
        logDeviceOptimizationPlan("dxwrapper");
        String cacheId = "";
        final boolean d8vkEnabled = isD8VKEnabled();
        if (dxwrapper.equals(DXWrappers.DXVK)) {
            DXVKConfigDialog.setEnvVars(this, dxwrapperConfig[0], envVars);
            cacheId += dxwrapper+"-"+dxwrapperConfig[0].get("version", com.winlator.core.GPUHelper.defaultDxvkVersion(this, graphicsDriver[0]))+"-d8vk="+(d8vkEnabled ? "1" : "0");
        }
        else if (dxwrapper.equals(DXWrappers.WINED3D)) {
            WineD3DConfigDialog.setEnvVars(dxwrapperConfig[0], envVars);
            cacheId += dxwrapper+"-"+dxwrapperConfig[0].get("version", DefaultVersion.WINED3D);
        }

        String ddrawWrapper = dxwrapperConfig[0].get("ddrawWrapper", DXWrappers.WINED3D);
        cacheId += "-"+DXWrappers.VKD3D+"-"+dxwrapperConfig[1].get("version", DefaultVersion.VKD3D)+"-"+ddrawWrapper;
        boolean changed = !cacheId.equals(container.getExtra("dxwrapper"));
        VKD3DConfigDialog.setEnvVars(dxwrapperConfig[1], envVars);

        if (ddrawWrapper.equals(DXWrappers.CNC_DDRAW)) envVars.put("CNC_DDRAW_CONFIG_FILE", "C:\\ProgramData\\cnc-ddraw\\ddraw.ini");

        if (!changed) return false;
        container.putExtra("dxwrapper", cacheId);

        File rootDir = rootFS.getRootDir();
        File windowsDir = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/windows");

        if (dxwrapper.equals(DXWrappers.WINED3D)) {
            String version = dxwrapperConfig[0].get("version", DefaultVersion.WINED3D);
            if (version.equals(WineInfo.MAIN_WINE_VERSION)) {
                final String[] dlls = {"d3d8.dll", "d3d9.dll", "d3d10.dll", "d3d10_1.dll", "d3d10core.dll", "d3d11.dll", "d3d12.dll", "d3d12core.dll", "dxgi.dll", "ddraw.dll", "wined3d.dll"};
                restoreBuiltinDllFiles(dlls);
            }
            else GeneralComponents.extractFile(GeneralComponents.Type.WINED3D, this, version, DefaultVersion.WINED3D);
        }
        else if (dxwrapper.equals(DXWrappers.DXVK)) {
            final boolean[] hasD3D8DllFile = {false};
            final boolean[] hasD3D10DllFile = {false};

            GeneralComponents.extractFile(GeneralComponents.Type.DXVK, this, dxwrapperConfig[0].get("version"), com.winlator.core.GPUHelper.defaultDxvkVersion(this, graphicsDriver[0]), (destination, size) -> {
                String name = destination.getName();
                if (name.equals("d3d10.dll")) {
                    hasD3D10DllFile[0] = true;
                }
                else if (name.equals("d3d8.dll")) {
                    hasD3D8DllFile[0] = true;
                }
                return destination;
            });

            if (!hasD3D8DllFile[0]) {
                // 用户可以在容器设置里关掉 D8VK：那就恢复 Wine 自带 d3d8，
                // 老 D3D8 游戏在 D8VK 上闪退时这是第一条建议。
                if (d8vkEnabled) {
                    TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "dxwrapper/d8vk-"+DefaultVersion.D8VK+".tzst", windowsDir);
                }
                else {
                    restoreBuiltinDllFiles("d3d8.dll");
                }
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH,
                    "d3d8 source: " + (d8vkEnabled ? "D8VK" : "wine builtin"));
            }
            if (!hasD3D10DllFile[0]) restoreBuiltinDllFiles("d3d10.dll", "d3d10_1.dll");
        }

        GeneralComponents.extractFile(GeneralComponents.Type.VKD3D, this, dxwrapperConfig[1].get("version"), DefaultVersion.VKD3D);

        File containerSysWoW64Dir = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/windows/syswow64");
        FileUtils.delete(new File(containerSysWoW64Dir, "ddraw_.dll"));

        switch (ddrawWrapper) {
            case DXWrappers.CNC_DDRAW:
                final String assetDir = "dxwrapper/cnc-ddraw-"+DefaultVersion.CNC_DDRAW;
                File configFile = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/ProgramData/cnc-ddraw/ddraw.ini");
                if (!configFile.isFile()) FileUtils.copy(this, assetDir+"/ddraw.ini", configFile);
                File shadersDir = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/ProgramData/cnc-ddraw/Shaders");
                FileUtils.delete(shadersDir);
                FileUtils.copy(this, assetDir+"/Shaders", shadersDir);
                TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, assetDir+"/ddraw.tzst", windowsDir);
                break;
            case DXWrappers.D7VK:
                restoreBuiltinDllFiles("ddraw.dll");
                (new File(containerSysWoW64Dir, "ddraw.dll")).renameTo(new File(containerSysWoW64Dir, "ddraw_.dll"));
                TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "dxwrapper/d7vk-"+DefaultVersion.D7VK+".tzst", windowsDir);
                break;
            default:
                restoreBuiltinDllFiles("ddraw.dll");
                break;
        }
        return true;
    }

    private void extractWinComponentFiles() {
        File rootDir = rootFS.getRootDir();
        File windowsDir = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/windows");
        File systemRegFile = new File(rootDir, RootFS.WINEPREFIX+"/system.reg");

        try {
            JSONObject wincomponentsJSONObject = new JSONObject(FileUtils.readString(this, "wincomponents/wincomponents.json"));
            // 按名字比对旧值：组件表以后可能增加/调整顺序（63 起加了 vcrun2015），
            // 按下标比对会错位，甚至在旧列表更短时把 next() 抛出去。
            KeyValueSet oldWinComponents = new KeyValueSet(container.getExtra("wincomponents", Container.FALLBACK_WINCOMPONENTS));
            java.util.Map<String, String> oldWinComponentValues = new java.util.LinkedHashMap<>();
            for (String[] oldWinComponent : oldWinComponents) oldWinComponentValues.put(oldWinComponent[0], oldWinComponent[1]);
            ArrayList<String> builtinDlls = new ArrayList<>();

            for (String[] wincomponent : new KeyValueSet(wincomponents)) {
                if (wincomponent[1].equals(oldWinComponentValues.get(wincomponent[0]))) continue;
                String identifier = wincomponent[0];
                boolean useNative = wincomponent[1].equals("1");

                if (useNative) {
                    TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "wincomponents/"+identifier+".tzst", windowsDir);
                }
                else {
                    JSONObject wincomponentJSONObject = wincomponentsJSONObject.getJSONObject(identifier);
                    if (wincomponentJSONObject.getBoolean("restoreBuiltinDlls")) {
                        JSONArray dlnames = wincomponentJSONObject.getJSONArray("dlnames");
                        for (int i = 0; i < dlnames.length(); i++) {
                            String dlname = dlnames.getString(i);
                            builtinDlls.add(!dlname.endsWith(".exe") ? dlname+".dll" : dlname);
                        }
                    }
                    else {
                        TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "wincomponents/"+identifier+".tzst", windowsDir, (destination, size) -> {
                            String name = destination.getName();
                            if (name.endsWith(".dll") || name.endsWith(".manifest") || name.endsWith("_deadbeef")) FileUtils.delete(destination);
                            return null;
                        });
                    }
                }

                WineUtils.setWinComponentRegistryKeys(systemRegFile, identifier, useNative);
            }

            if (!builtinDlls.isEmpty()) restoreBuiltinDllFiles(builtinDlls.toArray(new String[0]));
            WineUtils.overrideWinComponentDlls(this, container, wincomponents);
        }
        catch (JSONException e) {}
    }

    private void restoreBuiltinDllFiles(final String... dlls) {
        File rootDir = rootFS.getRootDir();
        File wineDir = new File(rootDir, rootFS.getWinePath());
        File wineSystem32Dir = new File(wineDir, "/lib/wine/x86_64-windows");
        File wineSysWoW64Dir = new File(wineDir, "/lib/wine/i386-windows");
        File containerSystem32Dir = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/windows/system32");
        File containerSysWoW64Dir = new File(rootDir, RootFS.WINEPREFIX+"/drive_c/windows/syswow64");;

        for (String dll : dlls) {
            FileUtils.copy(new File(wineSysWoW64Dir, dll), new File(containerSysWoW64Dir, dll));
            FileUtils.copy(new File(wineSystem32Dir, dll), new File(containerSystem32Dir, dll));
        }
    }

    private boolean isGenerateWineprefix() {
        return getIntent().getBooleanExtra("generate_wineprefix", false);
    }

    private String getWineStartCommand() {
        String cmdArgs = "";
        String execPath = null;
        String execArgs = "";

        if (shortcut != null) {
            execArgs = shortcut.getExtra("execArgs");
            execArgs = !execArgs.isEmpty() ? " "+execArgs : "";

            if (shortcut.isLinkPath()) {
                cmdArgs = "\""+shortcut.path+"\""+execArgs;
            }
            else execPath = shortcut.path;
        }
        else {
            Intent intent = getIntent();
            if (intent.hasExtra("exec_path")) {
                execPath = WineUtils.unixToDOSPath(intent.getStringExtra("exec_path"), container);

                if (execPath.endsWith(".lnk")) {
                    cmdArgs = "\""+execPath+"\"";
                    execPath = null;
                }
            }
        }

        if (execPath != null) {
            String execDir = FileUtils.getDirname(execPath);
            String filename = FileUtils.getName(execPath);
            int dotIndex, spaceIndex;
            if ((dotIndex = filename.lastIndexOf(".")) != -1 && (spaceIndex = filename.indexOf(" ", dotIndex)) != -1) {
                execArgs = filename.substring(spaceIndex+1)+execArgs;
                filename = filename.substring(0, spaceIndex);
            }
            cmdArgs = "/dir "+StringUtils.escapeDOSPath(execDir)+" \""+filename+"\""+execArgs;
        }

        if (cmdArgs.isEmpty()) cmdArgs = "/dir C:\\windows \"wfm.exe\"";

        if (overrideEnvVars != null && overrideEnvVars.has("EXTRA_EXEC_ARGS")) {
            cmdArgs += " "+overrideEnvVars.get("EXTRA_EXEC_ARGS");
            overrideEnvVars.remove("EXTRA_EXEC_ARGS");
        }
        return "C:\\windows\\winhandler.exe "+cmdArgs;
    }

    public XServer getXServer() {
        return xServer;
    }

    public WinHandler getWinHandler() {
        return winHandler;
    }

    public XServerView getXServerView() {
        return xServerView;
    }

    public Container getContainer() {
        return container;
    }

    public RootFS getRootFs() {
        return rootFS;
    }

    public EnvVars getOverrideEnvVars() {
        if (overrideEnvVars == null) overrideEnvVars = new EnvVars();
        return overrideEnvVars;
    }

    /** 当前图形驱动（"vulkan,opengl" 形式），老游戏 workaround 会改 OpenGL 那一项。 */
    public String getGraphicsDriver() {
        if (graphicsDriver == null) return "";
        return graphicsDriver[0] + (graphicsDriver.length > 1 ? "," + graphicsDriver[1] : "");
    }

    public void setGraphicsDriver(String graphicsDriver) {
        if (graphicsDriver != null && !graphicsDriver.isEmpty()) this.graphicsDriver = GraphicsDrivers.parseIdentifiers(graphicsDriver);
    }

    public String getDXWrapper() {
        return dxwrapper;
    }

    public void setDXWrapper(String dxwrapper) {
        this.dxwrapper = dxwrapper;
    }

    public ScreenInfo getScreenInfo() {
        return screenInfo;
    }

    public void setScreenInfo(ScreenInfo screenInfo) {
        this.screenInfo = screenInfo;
    }

    public String getWinComponents() {
        return wincomponents;
    }

    public void setWinComponents(String wincomponents) {
        this.wincomponents = wincomponents;
    }

    public DebugDialog getDebugDialog() {
        return debugDialog;
    }

    public String getScreenEffectProfile() {
        return screenEffectProfile;
    }

    public void setScreenEffectProfile(String screenEffectProfile) {
        this.screenEffectProfile = screenEffectProfile;
    }

    private void changeWineAudioDriver() {
        if (!audioDriver.equals(container.getExtra("audioDriver"))) {
            File rootDir = rootFS.getRootDir();
            File userRegFile = new File(rootDir, RootFS.WINEPREFIX+"/user.reg");
            try (WineRegistryEditor registryEditor = new WineRegistryEditor(userRegFile)) {
                if (audioDriver.equals(AudioDrivers.ALSA)) {
                    registryEditor.setStringValue("Software\\Wine\\Drivers", "Audio", "alsa");
                }
                else if (audioDriver.equals(AudioDrivers.PULSEAUDIO)) {
                    registryEditor.setStringValue("Software\\Wine\\Drivers", "Audio", "pulse");
                }
            }
            container.putExtra("audioDriver", audioDriver);
            container.saveData();
        }
    }

    private void applyGeneralPatches(Container container) {
        File rootDir = rootFS.getRootDir();
        FileUtils.delete(new File(rootDir, "/opt/apps"));
        TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "rootfs_patches.tzst", rootDir);
        TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, this, "pulseaudio.tzst", new File(getFilesDir(), "pulseaudio"));
        WineUtils.applySystemTweaks(this, wineInfo);
        container.putExtra("dxwrapper", null);
        container.putExtra("desktopTheme", null);
        SettingsFragment.resetPreferenceVersions(this);
    }

    /**
     * HUD 只在容器起来后的第一张能看的窗口出现时显示一次，之后常驻到退出容器。
     * 帧数由 GLRenderer 的绘制回调统计，不再依赖任何窗口 id。
     */
    private void showFrameRatingIfNeeded(Window window) {
        if (frameRating == null || window == null) return;
        if (frameRating.getVisibility() == View.VISIBLE) return;
        if (!window.attributes.isMapped()) return;
        if (window.getWidth() < ScreenInfo.MIN_WIDTH || window.getHeight() < ScreenInfo.MIN_HEIGHT) return;
        if (frameRating.getMode() == FrameRating.Mode.FULL) {
            Property gpuInfo = window.getProperty(Atom._NET_WM_GPU_INFO);
            frameRating.setGPUInfo(gpuInfo != null ? new String(gpuInfo.data.array()) : "N/A");
        }
        frameRating.reset();
        runOnUiThread(() -> frameRating.setVisibility(View.VISIBLE));
    }

    public void changeFrameRatingVisibility(Window window, boolean visible) {
        // 只处理"显示"，隐藏一律不再做（全屏切换就是 unmap 旧窗口，隐藏后再也回不来）。
        if (visible) showFrameRatingIfNeeded(window);
    }

    public boolean verifyUserRegistry() {
        File userRegFile = new File(rootFS.getRootDir(), RootFS.WINEPREFIX+"/user.reg");
        String lastModified = String.valueOf(userRegFile.lastModified());

        if (!lastModified.equals(container.getExtra("userRegLastModified"))) {
            try (WineRegistryEditor registryEditor = new WineRegistryEditor(userRegFile)) {
                registryEditor.removeKey("Software\\Wow6432Node\\Wine", true);
            }

            container.putExtra("userRegLastModified", lastModified);
            return true;
        }
        else return false;
    }
}
