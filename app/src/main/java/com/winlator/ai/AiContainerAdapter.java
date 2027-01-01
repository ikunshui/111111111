package com.winlator.ai;

import android.content.Context;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.container.DXWrappers;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.EnvVars;
import com.winlator.core.KeyValueSet;
import com.winlator.core.WineUtils;
import com.winlator.win32.WinVersions;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** Converts a Container to a read-only snapshot and applies already-validated changes. */
public final class AiContainerAdapter {
    private AiContainerAdapter() {}

    public static AiConfigSnapshot snapshot(Container container) {
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        String graphicsDriver = container.getGraphicsDriver();
        fields.put(AiConfigSnapshot.KEY_GRAPHICS_DRIVER, graphicsDriver);
        fields.put(AiConfigSnapshot.KEY_OPENGL_DRIVER, GraphicsDrivers.parseIdentifiers(graphicsDriver)[1]);
        fields.put(AiConfigSnapshot.KEY_DXWRAPPER, container.getDXWrapper());
        fields.put(AiConfigSnapshot.KEY_DXWRAPPER_CONFIG, container.getDXWrapperConfig());
        fields.put(AiConfigSnapshot.KEY_GRAPHICS_DRIVER_CONFIG, container.getGraphicsDriverConfig());

        KeyValueSet[] dxConfigs = DXWrappers.parseConfigs(container.getDXWrapper(), container.getDXWrapperConfig());
        fields.put(AiConfigSnapshot.KEY_DXVK_VERSION, dxConfigs[0].get("version", ""));
        String vram = dxConfigs[0].get("maxDeviceMemory", "");
        if (vram.isEmpty()) vram = dxConfigs[0].get("VideoMemorySize", "");
        if (vram.isEmpty()) {
            KeyValueSet[] driverConfigs = GraphicsDrivers.parseConfigs(graphicsDriver, container.getGraphicsDriverConfig());
            vram = driverConfigs[0].get("maxDeviceMemory", "");
        }
        fields.put(AiConfigSnapshot.KEY_VRAM_LIMIT_MB, vram.isEmpty() ? "0" : vram);

        fields.put(AiConfigSnapshot.KEY_D8VK, container.getExtra("d8vk", "0"));
        fields.put(AiConfigSnapshot.KEY_RESOLUTION, container.getScreenSize());
        fields.put(AiConfigSnapshot.KEY_WINDOWS_VERSION, container.getExtra("winVersion", ""));
        fields.put(AiConfigSnapshot.KEY_AUDIO_DRIVER, container.getAudioDriver());
        fields.put(AiConfigSnapshot.KEY_CPU_LIST, container.getCPUList() == null ? "" : container.getCPUList());
        fields.put(AiConfigSnapshot.KEY_CPU_LIST_WOW64, container.getCPUListWoW64() == null ? "" : container.getCPUListWoW64());
        fields.put(AiConfigSnapshot.KEY_BOX64_PRESET, container.getBox64Preset());
        fields.put(AiConfigSnapshot.KEY_GAME_ERA, container.getGameEra());
        return new AiConfigSnapshot(fields, parseEnv(container.getEnvVars()));
    }

    /**
     * Re-validates all changes against a fresh snapshot, backs up the target container, then applies
     * and saves only that container. Returns the backup id for rollback/audit.
     */
    public static String applyChanges(Context context, int containerId, List<AiChange> proposedChanges) throws Exception {
        if (proposedChanges == null || proposedChanges.isEmpty()) throw new IllegalArgumentException("没有可应用的改动");
        ContainerManager manager = new ContainerManager(context);
        Container container = manager.getContainerById(containerId);
        if (container == null) throw new IllegalArgumentException("目标容器不存在");
        if (container.getRootDir() == null || container.getConfigFile() == null) throw new IllegalArgumentException("容器配置不可用");

        AiConfigSnapshot current = snapshot(container);
        int maxCores = Math.max(1, Runtime.getRuntime().availableProcessors());
        List<AiChange> changes = AiChangeValidator.validateChanges(proposedChanges, current, maxCores);
        if (changes.isEmpty()) throw new IllegalArgumentException("配置已变化，当前没有需要应用的改动");

        boolean touchesWinVersion = false;
        for (AiChange change : changes) {
            if (AiConfigSnapshot.KEY_WINDOWS_VERSION.equals(change.key)) touchesWinVersion = true;
        }
        File systemReg = new File(container.getRootDir(), ".wine/system.reg");
        if (touchesWinVersion && !systemReg.isFile()) throw new IllegalStateException("容器注册表不存在，无法安全修改 Windows 版本");

        File backupDir = new File(new File(context.getFilesDir(), "ai/backups"), String.valueOf(containerId));
        AiBackupStore backupStore = new AiBackupStore(backupDir, container.getConfigFile());
        String backupId = backupStore.backup(System.currentTimeMillis());
        try {
            for (AiChange change : changes) applyChange(container, change);
            container.saveData();
            appendAudit(context, containerId, backupId, changes);
            return backupId;
        }
        catch (Exception e) {
            try {
                backupStore.restore(backupId);
            }
            catch (Exception ignored) {
            }
            throw e;
        }
    }

    public static boolean rollback(Context context, int containerId, String backupId) {
        Container container = new ContainerManager(context).getContainerById(containerId);
        if (container == null || container.getConfigFile() == null) return false;
        File backupDir = new File(new File(context.getFilesDir(), "ai/backups"), String.valueOf(containerId));
        try {
            return new AiBackupStore(backupDir, container.getConfigFile()).restore(backupId);
        }
        catch (Exception e) {
            return false;
        }
    }

    private static void applyChange(Container container, AiChange change) {
        String key = change.key;
        if (key.startsWith(AiConfigSnapshot.PREFIX_ENV_SET) || key.startsWith(AiConfigSnapshot.PREFIX_ENV_UNSET)) {
            String name = key.substring(key.indexOf(':') + 1);
            container.setEnvVars(updateEnv(container.getEnvVars(), name, change.after,
                key.startsWith(AiConfigSnapshot.PREFIX_ENV_UNSET)));
            return;
        }
        if (AiChangeValidator.isBox64EnvKey(key)) {
            container.setEnvVars(updateEnv(container.getEnvVars(), key, change.after, false));
            return;
        }
        switch (key) {
            case AiConfigSnapshot.KEY_GRAPHICS_DRIVER:
                container.setGraphicsDriver(change.after);
                break;
            case AiConfigSnapshot.KEY_OPENGL_DRIVER:
                container.setGraphicsDriver(GraphicsDrivers.replaceOpenGLDriver(container.getGraphicsDriver(), change.after));
                break;
            case AiConfigSnapshot.KEY_DXWRAPPER:
                container.setDXWrapper(change.after);
                break;
            case AiConfigSnapshot.KEY_DXVK_VERSION: {
                KeyValueSet[] configs = DXWrappers.parseConfigs(container.getDXWrapper(), container.getDXWrapperConfig());
                configs[0].put("version", change.after);
                container.setDXWrapperConfig(configs[0].toString() + "|" + configs[1].toString());
                break;
            }
            case AiConfigSnapshot.KEY_D8VK:
                container.putExtra("d8vk", change.after);
                break;
            case AiConfigSnapshot.KEY_RESOLUTION:
                container.setScreenSize(change.after);
                break;
            case AiConfigSnapshot.KEY_WINDOWS_VERSION: {
                int index = WinVersions.indexOf(change.after);
                if (index < 0) throw new IllegalArgumentException("Windows 版本非法");
                container.putExtra("winVersion", change.after);
                WineUtils.setWinVersion(container, index);
                break;
            }
            case AiConfigSnapshot.KEY_AUDIO_DRIVER:
                container.setAudioDriver(change.after);
                break;
            case AiConfigSnapshot.KEY_CPU_LIST:
                container.setCPUList(change.after);
                break;
            case AiConfigSnapshot.KEY_CPU_LIST_WOW64:
                container.setCPUListWoW64(change.after);
                break;
            case AiConfigSnapshot.KEY_CPU_AFFINITY:
                container.setCPUList(change.after);
                container.setCPUListWoW64(change.after);
                break;
            case AiConfigSnapshot.KEY_VRAM_LIMIT_MB: {
                KeyValueSet[] dxConfigs = DXWrappers.parseConfigs(container.getDXWrapper(), container.getDXWrapperConfig());
                dxConfigs[0].put("maxDeviceMemory", change.after);
                dxConfigs[0].put("VideoMemorySize", change.after);
                container.setDXWrapperConfig(dxConfigs[0].toString() + "|" + dxConfigs[1].toString());
                KeyValueSet[] driverConfigs = GraphicsDrivers.parseConfigs(container.getGraphicsDriver(), container.getGraphicsDriverConfig());
                driverConfigs[0].put("maxDeviceMemory", change.after);
                container.setGraphicsDriverConfig(driverConfigs[0].toString() + "|" + driverConfigs[1].toString());
                break;
            }
            default:
                throw new IllegalArgumentException("非白名单 key: " + key);
        }
    }

    private static LinkedHashMap<String, String> parseEnv(String raw) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (String token : envTokens(raw)) {
            int equals = token.indexOf('=');
            if (equals <= 0) continue;
            result.put(token.substring(0, equals), token.substring(equals + 1));
        }
        return result;
    }

    /** Splits on unescaped spaces so unrelated env values with escaped spaces are preserved. */
    private static List<String> envTokens(String raw) {
        ArrayList<String> tokens = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return tokens;
        int start = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ' && (i == 0 || raw.charAt(i - 1) != '\\')) {
                if (i > start) tokens.add(raw.substring(start, i));
                start = i + 1;
            }
        }
        if (start < raw.length()) tokens.add(raw.substring(start));
        return tokens;
    }

    private static String updateEnv(String raw, String name, String value, boolean remove) {
        ArrayList<String> tokens = new ArrayList<>(envTokens(raw));
        boolean replaced = false;
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            int equals = token.indexOf('=');
            if (equals <= 0) continue;
            if (!name.equals(token.substring(0, equals))) continue;
            if (remove) {
                tokens.remove(i);
            }
            else {
                tokens.set(i, name + "=" + value);
            }
            replaced = true;
            break;
        }
        if (!remove && !replaced) tokens.add(name + "=" + value);
        StringBuilder out = new StringBuilder();
        for (String token : tokens) {
            if (out.length() > 0) out.append(' ');
            out.append(token);
        }
        return out.toString();
    }

    private static void appendAudit(Context context, int containerId, String backupId, List<AiChange> changes) {
        try {
            File dir = new File(context.getFilesDir(), "ai");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File file = new File(dir, "audit.log");
            StringBuilder line = new StringBuilder();
            line.append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH).format(new Date()))
                .append(" container=").append(containerId)
                .append(" backup=").append(backupId)
                .append(" changes=");
            for (AiChange change : changes) {
                line.append(change.key).append('[').append(change.before).append("->").append(change.after).append("]; ");
            }
            line.append('\n');
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(line.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        catch (Exception ignored) {
        }
    }
}
