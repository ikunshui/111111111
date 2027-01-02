package com.winlator;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.view.MenuItem;

import androidx.annotation.IntRange;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;

import com.google.android.material.navigation.NavigationView;
import com.winlator.contentdialog.AboutDialog;
import com.winlator.core.AppUtils;
import com.winlator.core.Callback;
import com.winlator.core.LocaleHelper;
import com.winlator.core.PreloaderDialog;
import com.winlator.core.StorageAccess;
import com.winlator.xenvironment.RootFSInstaller;

public class MainActivity extends AppCompatActivity implements NavigationView.OnNavigationItemSelectedListener {
    public static final boolean DEBUG_MODE = false; // FIXME change to false
    public static final @IntRange(from = 1, to = 19) byte CONTAINER_PATTERN_COMPRESSION_LEVEL = 9;
    public static final byte PERMISSION_WRITE_EXTERNAL_STORAGE_REQUEST_CODE = 1;
    public static final byte OPEN_FILE_REQUEST_CODE = 2;
    public static final byte EDIT_INPUT_CONTROLS_REQUEST_CODE = 3;
    public static final byte OPEN_DIRECTORY_REQUEST_CODE = 4;
    private DrawerLayout drawerLayout;
    public final PreloaderDialog preloaderDialog = new PreloaderDialog(this);
    private boolean editInputControls = false;
    private int selectedProfileId;
    private Callback<Uri> openFileCallback;
    private SharedPreferences preferences;
    private Fragment currentFragment;
    /** 本次启动是否已经把权限申请界面摆出来了，避免 onCreate 与首次启动逻辑重复弹窗。 */
    private boolean storageRequested;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 日志目录初始化：有存储权限就写 Documents/winlatorikunshui，写不进去就留在内存里给设备适配页看。
        com.winlator.deviceprofile.DeviceProfileFileLogger.init(this);
        com.winlator.deviceprofile.DeviceProfileFileLogger.startSession(this, "main");
        AppUtils.setMainActivityTheme(this);
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null && SetupWizardActivity.shouldShow(this)) {
            // 首次使用（含升级后第一次）先走完整引导；设备适配详情仍可在设备适配页查看。
            DeviceAdaptIntro.markLaunchShown(this);
            startActivity(new Intent(this, SetupWizardActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.main_activity);

        drawerLayout = findViewById(R.id.DrawerLayout);
        NavigationView navigationView = findViewById(R.id.NavigationView);
        navigationView.setNavigationItemSelectedListener(this);

        setSupportActionBar(findViewById(R.id.Toolbar));
        ActionBar actionBar = getSupportActionBar();
        actionBar.setDisplayHomeAsUpEnabled(true);

        preferences = PreferenceManager.getDefaultSharedPreferences(this);

        // 存储权限闸门：先要权限 -> 建 Documents/winlatorikunshui -> 再写日志。
        // 建不出来就一行都不往外部存储写，日志全憋在设备适配页（见 DeviceProfileFileLogger.spill）。
        if (!requestAppPermissions()) {
            com.winlator.deviceprofile.DeviceProfileFileLogger.prepareStorage();
        }

        applyLaunchIntent(getIntent(), actionBar, true);

        // 首次启动引导：只弹一次，看完可在设备适配页复查。
        findViewById(R.id.DrawerLayout).post(() -> {
            if (isFinishing() || isDestroyed()) return;
            DeviceAdaptIntro.showOnceOnLaunch(this, () -> showFragment(new DeviceProfileFragment()));
        });
    }

    /**
     * 处理启动意图。onCreate 与 onNewIntent 共用：
     * 游戏里"前往设置"会把同一个 extra 送到已存在的实例上，不能只认第一次启动。
     */
    private void applyLaunchIntent(Intent intent, ActionBar actionBar, boolean firstLaunch) {
        NavigationView navigationView = findViewById(R.id.NavigationView);
        editInputControls = intent.getBooleanExtra("edit_input_controls", false);
        if (editInputControls) {
            selectedProfileId = intent.getIntExtra("selected_profile_id", 0);
            actionBar.setHomeAsUpIndicator(R.drawable.ic_m3_arrow_back);
            onNavigationItemSelected(navigationView.getMenu().findItem(R.id.menu_item_input_controls));
            navigationView.setCheckedItem(R.id.menu_item_input_controls);
        }
        else {
            boolean showShortcutsFirst = preferences.getBoolean("show_shortcuts_first", false);
            int selectedMenuItemId = intent.getIntExtra("selected_menu_item_id", 0);
            if (selectedMenuItemId > 0) intent.removeExtra("selected_menu_item_id");
            int menuItemId = selectedMenuItemId > 0 ? selectedMenuItemId : (showShortcutsFirst ? R.id.menu_item_shortcuts : R.id.menu_item_containers);

            actionBar.setHomeAsUpIndicator(R.drawable.ic_m3_menu);
            onNavigationItemSelected(navigationView.getMenu().findItem(menuItemId));
            navigationView.setCheckedItem(menuItemId);
            if (firstLaunch && !requestAppPermissions()) RootFSInstaller.installIfNeeded(this);

            int containerId = intent.getIntExtra("container_id", 0);
            String startPath = intent.getStringExtra("start_path");
            if (containerId > 0 && startPath != null) {
                showFragment(new ContainerFileManagerFragment(containerId, startPath));
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) applyLaunchIntent(intent, actionBar, false);
    }

    /**
     * 从系统设置页回来（比如刚给了「所有文件访问权限」）再试一次建目录：
     * 建成功就把内存缓冲补写进 Documents/winlatorikunshui，设备适配页上的提示随之消失。
     */
    @Override
    protected void onResume() {
        super.onResume();
        if (!com.winlator.deviceprofile.DeviceProfileFileLogger.storageReady()) {
            com.winlator.deviceprofile.DeviceProfileFileLogger.prepareStorage();
        }
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.setSystemLocale(newBase));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_WRITE_EXTERNAL_STORAGE_REQUEST_CODE
            || requestCode == StorageAccess.REQUEST_CODE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                // 权限到手的第一件事：把 Documents/winlatorikunshui 建出来并验证可写，
                // 顺便把憋在内存里的日志补写进去。建不出来也不影响启动，日志继续留在设备适配页。
                com.winlator.deviceprofile.DeviceProfileFileLogger.prepareStorage();
                RootFSInstaller.installIfNeeded(this);
            }
            else finish();
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == MainActivity.OPEN_FILE_REQUEST_CODE && resultCode == Activity.RESULT_OK) {
            if (openFileCallback != null) {
                openFileCallback.call(data.getData());
                openFileCallback = null;
            }
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if ((newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            newConfig.orientation == Configuration.ORIENTATION_PORTRAIT) && currentFragment instanceof BaseFileManagerFragment) {
            ((BaseFileManagerFragment)currentFragment).onOrientationChanged();
        }
    }

    @Override
    public void onBackPressed() {
        if (currentFragment != null && currentFragment.isVisible()) {
            if (currentFragment instanceof BaseFileManagerFragment) {
                BaseFileManagerFragment fileManagerFragment = (BaseFileManagerFragment)currentFragment;
                if (fileManagerFragment.onBackPressed()) return;
            }
            else if (currentFragment instanceof ContainersFragment) {
                finish();
            }
        }

        showFragment(new ContainersFragment());
    }

    public void setOpenFileCallback(Callback<Uri> openFileCallback) {
        this.openFileCallback = openFileCallback;
    }

    private boolean requestAppPermissions() {
        // 统一走 StorageAccess：老系统要 WRITE_EXTERNAL_STORAGE（旧版文件管理权限），
        // Android 11+ 且 targetSdk>=30 时再补「所有文件访问权限」。
        // 返回 true = 已经把申请界面摆到用户面前，等回调再继续。
        if (storageRequested) return true;
        boolean requested = StorageAccess.requestIfNeeded(this);
        if (requested) storageRequested = true;
        return requested;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem menuItem) {
        int itemId = menuItem.getItemId();
        if (itemId == R.id.menu_item_add ||
            itemId == R.id.menu_item_home ||
            itemId == R.id.menu_item_view_style ||
            itemId == R.id.menu_item_new_folder) {
            return super.onOptionsItemSelected(menuItem);
        }
        else {
            if (editInputControls) {
                setResult(RESULT_OK);
                finish();
            }
            else {
                if (currentFragment instanceof BaseFileManagerFragment) {
                    BaseFileManagerFragment fileManagerFragment = (BaseFileManagerFragment)currentFragment;
                    if (fileManagerFragment.onOptionsMenuClicked()) return true;
                }
                drawerLayout.openDrawer(GravityCompat.START);
            }
            return true;
        }
    }

    @Override
    public boolean onNavigationItemSelected(@NonNull MenuItem item) {
        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.getBackStackEntryCount() > 0) {
            fragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }

        switch (item.getItemId()) {
            case R.id.menu_item_shortcuts:
                preferences.edit().putBoolean("show_shortcuts_first", true).apply();
                showFragment(new ShortcutsFragment());
                break;
            case R.id.menu_item_containers:
                preferences.edit().putBoolean("show_shortcuts_first", false).apply();
                showFragment(new ContainersFragment());
                break;
            case R.id.menu_item_input_controls:
                showFragment(new InputControlsFragment(selectedProfileId));
                break;
            case R.id.menu_item_device_profile:
                showFragment(new DeviceProfileFragment());
                break;
            case R.id.menu_item_ai_diagnosis:
                startActivity(new Intent(this, com.winlator.ai.AiDiagnosisActivity.class));
                break;
            case R.id.menu_item_logs:
                showFragment(new LogFragment());
                break;
            case R.id.menu_item_settings:
                showFragment(new SettingsFragment());
                break;
            case R.id.menu_item_appearance:
                showFragment(new AppearanceFragment());
                break;
            case R.id.menu_item_about:
                (new AboutDialog(this)).show();
                break;
        }
        return true;
    }

    public void showFragment(Fragment fragment) {
        FragmentManager fragmentManager = getSupportFragmentManager();
        fragmentManager.beginTransaction()
            .replace(R.id.FLFragmentContainer, fragment)
            .commit();

        drawerLayout.closeDrawer(GravityCompat.START);
        currentFragment = fragment;
    }
}
