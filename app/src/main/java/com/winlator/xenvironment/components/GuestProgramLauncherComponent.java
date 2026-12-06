package com.winlator.xenvironment.components;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.winlator.box64.Box64Preset;
import com.winlator.box64.Box64PresetManager;
import com.winlator.core.Callback;
import com.winlator.core.DefaultVersion;
import com.winlator.core.EnvVars;
import com.winlator.core.FileUtils;
import com.winlator.core.GeneralComponents;
import com.winlator.core.LocaleHelper;
import com.winlator.core.ProcessHelper;
import com.winlator.deviceprofile.Action;
import com.winlator.deviceprofile.Box64Rc;
import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.LaunchGuard;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.widget.LogView;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xenvironment.EnvironmentComponent;
import com.winlator.xenvironment.RootFS;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class GuestProgramLauncherComponent extends EnvironmentComponent {
    private String guestExecutable;
    private static int pid = -1;
    private EnvVars envVars;
    private String box64Preset = Box64Preset.CONSERVATIVE;
    private Callback<Integer> terminationCallback;
    private static final Object lock = new Object();

    @Override
    public void start() {
        synchronized (lock) {
            stop();
            extractBox64File();
            copyDefaultBox64RCFile();
            pid = execGuestProgram();
        }
    }

    @Override
    public void stop() {
        synchronized (lock) {
            if (pid != -1) {
                Process.killProcess(pid);
                pid = -1;
            }
        }
    }

    public Callback<Integer> getTerminationCallback() {
        return terminationCallback;
    }

    public void setTerminationCallback(Callback<Integer> terminationCallback) {
        this.terminationCallback = terminationCallback;
    }

    public String getGuestExecutable() {
        return guestExecutable;
    }

    public void setGuestExecutable(String guestExecutable) {
        this.guestExecutable = guestExecutable;
    }

    public EnvVars getEnvVars() {
        return envVars;
    }

    public void setEnvVars(EnvVars envVars) {
        this.envVars = envVars;
    }

    public String getBox64Preset() {
        return box64Preset;
    }

    public void setBox64Preset(String box64Preset) {
        this.box64Preset = box64Preset;
    }

    private int execGuestProgram() {
        RootFS rootFS = environment.getRootFS();
        File rootDir = rootFS.getRootDir();

        EnvVars envVars = new EnvVars();
        addBox64EnvVars(envVars);
        LocaleHelper.setEnvVars(envVars);

        envVars.put("HOME", rootDir+RootFS.HOME_PATH);
        envVars.put("USER", RootFS.USER);
        envVars.put("TMPDIR", rootDir+"/tmp");
        envVars.put("DISPLAY", ":0");
        envVars.put("PATH", rootDir+rootFS.getWinePath()+"/bin:"+rootDir+"/usr/local/bin:"+rootDir+"/usr/bin");
        envVars.put("LD_LIBRARY_PATH", rootFS.getLibDir().getPath());
        envVars.put("BOX64_LD_LIBRARY_PATH", rootDir+"/lib/x86_64-linux-gnu");
        envVars.put("ANDROID_SYSVSHM_SERVER", rootDir+UnixSocketConfig.SYSVSHM_SERVER_PATH);

        if (this.envVars != null) envVars.putAll(this.envVars);

        File shmDir = new File(rootDir, "/tmp/shm");
        if (!shmDir.isDirectory()) shmDir.mkdirs();

        String command = rootDir+"/usr/local/bin/box64 "+guestExecutable;

        return ProcessHelper.exec(command, envVars, rootDir, (status) -> {
            synchronized (lock) {
                pid = -1;
            }
            if (terminationCallback != null) terminationCallback.call(status);
        });
    }

    private void extractBox64File() {
        Context context = environment.getContext();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        String box64Version = preferences.getString("box64_version", DefaultVersion.BOX64);
        String currentBox64Version = preferences.getString("current_box64_version", "");

        if (!box64Version.equals(currentBox64Version)) {
            GeneralComponents.extractFile(GeneralComponents.Type.BOX64, context, box64Version, DefaultVersion.BOX64);
            preferences.edit().putString("current_box64_version", box64Version).apply();
        }
    }

    private void copyDefaultBox64RCFile() {
        Context context = environment.getContext();
        RootFS rootFS = environment.getRootFS();
        File rcFile = new File(rootFS.getRootDir(), "/etc/config.box64rc");
        FileUtils.copy(context, "box64/default.box64rc", rcFile);
        appendRuleBox64Overrides(context, rcFile);
    }

    /**
     * box64 的 rc 文件优先级高于环境变量（~/.box64rc > /etc/box64.box64rc > env），
     * 因此 BOX64_OVERRIDE 只能写进 rc。具体注入规则在 Box64Rc（纯 Java，可离线自检）里，
     * 这里只负责取动作、调用注入、把 path/injected/verified 写进日志。
     * 任何异常只记日志，保留默认 rc。
     */
    private void appendRuleBox64Overrides(Context context, File rcFile) {
        try {
            // runtimeFacts 传 null：图形驱动由 DeviceProfileService.setLaunchFacts 登记的会话事实补齐，
            // 避免这里与启动路径用两套事实算出两套动作。
            // 带上当前启动作用域：熔断降级必须落到真正生效的 rc 上，
            // 否则设备页显示降级、box64 读到的还是激进值。
            OptimizationPlan plan = DeviceProfileService.resolve(context, null, "box64rc",
                DeviceProfileService.activeScope());
            Map<String, String> desired = new LinkedHashMap<>();
            for (Action action : plan.actions()) {
                if (action.kind() != Action.Kind.BOX64_OVERRIDE) continue;
                desired.put(action.key(), action.value());
            }
            if (desired.isEmpty()) {
                DeviceProfileFileLogger.info("box64rc: no BOX64_OVERRIDE action, rc left untouched: path="+rcFile.getPath());
                return;
            }
            if (!rcFile.isFile()) {
                DeviceProfileFileLogger.warn("box64rc: rc file missing, skipping injection: path="+rcFile.getPath());
                return;
            }

            // 熔断降级时必须 force：否则用户手写过的 [*] 键会按"用户优先"保留，降级值静默失效。
            LaunchGuard.Diagnosis diagnosis = DeviceProfileService.lastDiagnosis(DeviceProfileService.activeScope());
            boolean force = diagnosis != null && diagnosis.crashed;
            Box64Rc.Result result = Box64Rc.inject(rcFile, desired, force);
            if (!result.overriddenByForce.isEmpty()) {
                DeviceProfileFileLogger.warn("box64rc: fallback overrode user values: ["
                    + OptimizationPlan.join(result.overriddenByForce) + "] path=" + rcFile.getPath());
            }
            if (!result.keptByUser.isEmpty()) {
                DeviceProfileFileLogger.info("box64rc: keys already declared in ["+Box64Rc.GLOBAL_SECTION
                    +"], user value wins: ["+OptimizationPlan.join(result.keptByUser)+"] path="+rcFile.getPath());
            }
            if (!result.changed()) {
                DeviceProfileFileLogger.info("box64rc: nothing to inject: path="+rcFile.getPath()
                    +" desired=["+OptimizationPlan.join(new ArrayList<>(desired.keySet()))+"]");
                return;
            }
            String line = "box64rc: path="+rcFile.getPath()+" existingSection="+result.existingSection
                +" injected=["+OptimizationPlan.join(result.injected)+"] verified="+result.verified;
            if (result.verified) DeviceProfileFileLogger.info(line);
            else DeviceProfileFileLogger.warn(line + " (read-back mismatch: box64 will ignore these values)");
        }
        catch (Exception e) {
            Log.w("DeviceProfile", "box64 rc override skipped, keeping default rc", e);
            DeviceProfileFileLogger.error("box64rc: injection failed, default rc kept: path="+rcFile.getPath(), e);
        }
    }

    private void addBox64EnvVars(EnvVars envVars) {
        Context context = environment.getContext();
        RootFS rootFS = environment.getRootFS();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        int box64Logs = preferences.getInt("box64_logs", 0);
        boolean saveToFile = preferences.getBoolean("save_logs_to_file", false);

        envVars.put("BOX64_NOBANNER", box64Logs >= 1 ? "0" : "1");
        envVars.put("BOX64_DYNAREC", "1");
        envVars.put("BOX64_UNITYPLAYER", "0");
        envVars.put("BOX64_DYNACACHE", "0");

        if (box64Logs >= 1) {
            envVars.put("BOX64_LOG", "1");
            envVars.put("BOX64_DYNAREC_MISSING", "1");

            if (box64Logs == 2) {
                envVars.put("BOX64_SHOWSEGV", "1");
                envVars.put("BOX64_DLSYM_ERROR", "1");
                envVars.put("BOX64_TRACE_FILE", "stderr");

                if (saveToFile) {
                    File parent = (new File(preferences.getString("log_file", LogView.getLogFile().getPath()))).getParentFile();
                    if (parent != null && parent.isDirectory()) {
                        File traceDir = new File(parent, "trace");
                        if (!traceDir.isDirectory()) traceDir.mkdirs();
                        FileUtils.clear(traceDir);

                        envVars.put("BOX64_TRACE_FILE", traceDir+"/box64-%pid.txt");
                    }
                }
            }
        }

        envVars.putAll(Box64PresetManager.getEnvVars(context, box64Preset));

        File box64RCFile = new File(rootFS.getRootDir(), "/etc/config.box64rc");
        envVars.put("BOX64_RCFILE", box64RCFile.getPath());
    }

    @Override
    public void onPause() {
        synchronized (lock) {
            if (pid != -1) {
                List<ProcessHelper.PStat> processes = ProcessHelper.getChildProcesses();
                for (int i = processes.size()-1; i >= 0; i--) {
                    ProcessHelper.PStat process = processes.get(i);
                    if (process.guestProcess && process.state != ProcessHelper.PState.STOPPED) {
                        ProcessHelper.suspendProcess(process.pid);
                    }
                }
            }
        }
    }

    @Override
    public void onResume() {
        synchronized (lock) {
            if (pid != -1) {
                List<ProcessHelper.PStat> processes = ProcessHelper.getChildProcesses();
                for (int i = 0; i < processes.size(); i++) {
                    ProcessHelper.PStat process = processes.get(i);
                    if (process.guestProcess && process.state == ProcessHelper.PState.STOPPED) {
                        ProcessHelper.resumeProcess(process.pid);
                    }
                }
            }
        }
    }
}