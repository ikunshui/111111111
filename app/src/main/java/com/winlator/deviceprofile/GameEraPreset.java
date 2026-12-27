package com.winlator.deviceprofile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 三个年代预设的唯一规格表。所有判定都是单值、固定顺序、首个命中即停。
 *
 * 旧 ID 只做兼容映射，不再保留旧规格；已有容器启动时不会被预设回写。
 * GPU 路线和 CPU 档位分别由 {@link SocMatrix} 唯一判定：
 * - Adreno：Vortek/Gladio（DX7-DX9、2D）或 Turnip+DXVK（DX10+）；
 * - 非 Adreno：VirGL + WineD3D；
 * - D8VK：三档都关，用户可以在界面里手动再打开；
 * - Windows 最低 Win7，禁止 XP；
 * - 分辨率不强制，新建容器默认 1280x720，旧容器保持当前；
 * - 30 帧只写 DXVK maxFrameRate，不再有阻塞式 host 限帧；
 * - 黑名单只记录日志，不再弹窗或自动改动用户设置。
 */
public final class GameEraPreset {
    public static final String CUSTOM = "";
    public static final String OLD_3D = "old3d";
    public static final String ANY_2D = "2d";
    public static final String NEW_3D = "new3d";
    public static final String[] IDS = {OLD_3D, ANY_2D, NEW_3D};

    /** 30 帧只通过 DXVK maxFrameRate；用户勾选时才写。 */
    public static final int OLD_3D_FRAME_RATE = 30;
    /** D8VK 是实验开关，三档预设均关闭，默认也不自动开启。 */
    public static final boolean DEFAULT_D8VK_ENABLED = false;

    public static final int CAP_OLD_3D_MB = 1024;
    public static final int CAP_ANY_2D_MB = 1024;
    /** 新建容器默认分辨率；预设本身不强制覆盖旧容器。 */
    public static final String DEFAULT_SCREEN_SIZE = "1280x720";

    /**
     * 所有预设可以接管的 env 键。应用预设时先摘掉这些键，再写入当前档的唯一值，
     * 这样切档不会残留上一档的 TU_DEBUG / Ren'Py / 老扩展年份。
     */
    private static final String[] CONTROLLED_ENV_KEYS = {
        "mesa_glthread", "MESA_EXTENSION_MAX_YEAR", "TU_DEBUG",
        "TU_OVERRIDE_HEAP_SIZE", "RENPY_LESS_MEMORY", "RENPY_GL_VSYNC",
        "RENPY_DISABLE_JOYSTICK", "ZINK_DESCRIPTORS", "ZINK_DEBUG"
    };

    private static final String[] ALL_DXWRAPPER_KEYS = {
        "maxDeviceMemory", "VideoMemorySize", "version", "framerate", "ddrawWrapper"
    };

    private GameEraPreset() {}

    /** 空 / 未知值统一落到 CUSTOM；旧 ID 映射到三档，不破坏已有容器。 */
    public static String normalize(String era) {
        if (era == null) return CUSTOM;
        String value = era.trim().toLowerCase(Locale.ENGLISH);
        switch (value) {
            case OLD_3D:
            case "dx7":
            case "dx8":
            case "dx9":
            case "classic":
            case "retro":
                return OLD_3D;
            case ANY_2D:
            case "2d-new":
                return ANY_2D;
            case NEW_3D:
            case "dx10":
            case "dx11":
            case "dx12":
            case "tens":
            case "modern":
                return NEW_3D;
            default:
                return CUSTOM;
        }
    }

    public static boolean isPreset(String era) {
        return !normalize(era).isEmpty();
    }

    // ===================== GPU / CPU 唯一判定 =====================

    public static final String SOC_ADRENO = SocMatrix.GPU_ADRENO;
    public static final String SOC_NON_ADRENO = SocMatrix.GPU_NON_ADRENO;
    /** 兼容旧调用：所有“不是 Adreno”都走安全路线，包括未知设备和检测失败。 */
    public static final String SOC_MALI = SOC_NON_ADRENO;
    public static final String SOC_UNKNOWN = SOC_NON_ADRENO;

    public static String socFamily(DeviceFingerprint fingerprint) {
        return SocMatrix.gpuRoute(fingerprint);
    }

    public static String socFamily(String glRenderer, String glVendor, int adrenoModel, String socModel) {
        Map<String, String> facts = new LinkedHashMap<>();
        if (glRenderer != null && !glRenderer.isEmpty()) facts.put(DeviceFingerprint.GL_RENDERER, glRenderer);
        if (glVendor != null && !glVendor.isEmpty()) facts.put(DeviceFingerprint.GL_VENDOR, glVendor);
        if (socModel != null && !socModel.isEmpty()) facts.put(DeviceFingerprint.SOC_MODEL, socModel);
        if (adrenoModel > 0) facts.put(DeviceFingerprint.ADRENO_MODEL, String.valueOf(adrenoModel));
        return SocMatrix.gpuRoute(new DeviceFingerprint(facts, 0L));
    }

    public static boolean isAdreno(String route) {
        return SOC_ADRENO.equals(route);
    }

    /** 兼容旧名：只有非 Adreno 安全路线返回 true。 */
    public static boolean isMali(String route) {
        return !isAdreno(route);
    }

    public static final String VULKAN_TURNIP = "turnip";
    public static final String VULKAN_VORTEK = "vortek";
    public static final String OPENGL_VIRGL = "virgl";
    public static final String OPENGL_GLADIO = "gladio";

    /** 该档强制 Vulkan 驱动；空串 = 保持当前。 */
    public static String vulkanDriver(String era, String route) {
        if (!isAdreno(route)) return "";
        switch (normalize(era)) {
            case OLD_3D:
            case ANY_2D:
                return VULKAN_VORTEK;
            case NEW_3D:
                return VULKAN_TURNIP;
            default:
                return "";
        }
    }

    /** 该档强制 OpenGL 驱动；空串 = 保持当前。 */
    public static String openGLDriver(String era, String route) {
        String normalized = normalize(era);
        if (!isPreset(normalized)) return "";
        if (!isAdreno(route)) return OPENGL_VIRGL;
        switch (normalized) {
            case OLD_3D:
            case ANY_2D:
                return OPENGL_GLADIO;
            default:
                // 新 3D 的 Adreno 走 Turnip + DXVK/VKD3D，OpenGL 保持用户当前值。
                return "";
        }
    }

    /** Direct3D 包装器：经典老游戏/2D/非 Adreno 一律 WineD3D；新 3D 的 Adreno 才用 DXVK。 */
    public static String dxwrapper(String era, String route) {
        String normalized = normalize(era);
        if (!isPreset(normalized)) return "";
        if (NEW_3D.equals(normalized) && isAdreno(route)) return "dxvk";
        return "wined3d";
    }

    public static String ddrawWrapper(String era, String route) {
        return ANY_2D.equals(normalize(era)) ? "cnc-ddraw" : "";
    }

    /**
     * DXVK 版本：只对 Adreno 下发。经典老游戏写 1.10.3，当前包装器仍是 WineD3D，
     * 用户手动切到 DXVK 时自动沿用该版本；新 3D 写 2.3.1。非 Adreno 不写。
     */
    public static String dxvkVersion(String era, String route) {
        if (!isAdreno(route)) return "";
        String normalized = normalize(era);
        if (OLD_3D.equals(normalized)) return "1.10.3";
        if (NEW_3D.equals(normalized)) return "2.3.1";
        return "";
    }

    // ===================== Windows / 分辨率 / 显存 =====================

    /** 预设系统版本：最低 Win7，禁止 XP。 */
    public static String winVersion(String era) {
        switch (normalize(era)) {
            case OLD_3D:
            case ANY_2D:
                return "win7";
            case NEW_3D:
                return "win10";
            default:
                return "";
        }
    }

    /**
     * 预设不强制分辨率。新建容器默认 1280x720；旧容器保持当前分辨率，
     * 不再写入 800x600 / 1024x768 / 1920x1080。
     */
    public static String screenSize(String era) {
        return "";
    }

    /** 老 3D / 2D：1GB；新 3D：不强制（0）。 */
    public static int maxDeviceMemoryMb(String era, int physicalRamMb) {
        switch (normalize(era)) {
            case OLD_3D:
            case ANY_2D:
                return 1024;
            default:
                return 0;
        }
    }

    public static int maxDeviceMemoryMb(String era) {
        return maxDeviceMemoryMb(era, 0);
    }

    public static boolean wantsVideoMemoryCap(String era) {
        return maxDeviceMemoryMb(era) > 0;
    }

    /** Vulkan 侧显存池：只对老 3D/2D 的 Adreno（Vortek）写入，和 D3D 侧同值。 */
    public static int vulkanMemoryMb(String era, String route) {
        if (!isAdreno(route)) return 0;
        return maxDeviceMemoryMb(era);
    }

    public static String memoryLabel(String era) {
        int mb = maxDeviceMemoryMb(era);
        if (mb <= 0) return "";
        return (mb % 1024 == 0) ? (mb / 1024) + "GB" : mb + "MB";
    }

    public static boolean isFillOnlyKey(String key) {
        return false;
    }

    // ===================== 写进容器的配置 =====================

    public static Map<String, String> dxwrapperConfig(String era, boolean lockFrameRate,
                                                       String route, int physicalRamMb) {
        Map<String, String> config = new LinkedHashMap<>();
        String normalized = normalize(era);
        if (!isPreset(normalized)) return Collections.emptyMap();

        String ddraw = ddrawWrapper(normalized, route);
        if (!ddraw.isEmpty()) config.put("ddrawWrapper", ddraw);

        int cap = maxDeviceMemoryMb(normalized, physicalRamMb);
        if (cap > 0) {
            // DXVK 用 maxDeviceMemory，WineD3D 用 VideoMemorySize；两把尺子都按 1GB，
            // 用户手动切换包装器时显存口径不会忽然变成无上限。
            config.put("maxDeviceMemory", String.valueOf(cap));
            config.put("VideoMemorySize", String.valueOf(cap));
        }

        String version = dxvkVersion(normalized, route);
        if (!version.isEmpty()) config.put("version", version);

        if (OLD_3D.equals(normalized) && lockFrameRate) {
            config.put("framerate", String.valueOf(OLD_3D_FRAME_RATE));
        }
        return Collections.unmodifiableMap(config);
    }

    public static Map<String, String> dxwrapperConfig(String era, boolean lockFrameRate, String route) {
        return dxwrapperConfig(era, lockFrameRate, route, 0);
    }

    public static Map<String, String> dxwrapperConfig(String era) {
        return dxwrapperConfig(era, false, SOC_NON_ADRENO, 0);
    }

    public static String[] dxwrapperKeys(String era, String route) {
        List<String> keys = new ArrayList<>();
        String normalized = normalize(era);
        for (Map.Entry<String, String> entry
            : dxwrapperConfig(normalized, OLD_3D.equals(normalized), route, 0).entrySet()) {
            keys.add(entry.getKey());
        }
        // 预设拥有所有这些键；切档时把上一档留下的值清掉。
        for (String key : ALL_DXWRAPPER_KEYS) {
            if (!keys.contains(key)) keys.add(key);
        }
        return keys.toArray(new String[0]);
    }

    public static String[] dxwrapperKeys(String era) {
        return dxwrapperKeys(era, SOC_NON_ADRENO);
    }

    public static Map<String, String> turnipConfig(String era, String route) {
        Map<String, String> config = new LinkedHashMap<>();
        int cap = vulkanMemoryMb(era, route);
        if (cap > 0) config.put("maxDeviceMemory", String.valueOf(cap));
        return Collections.unmodifiableMap(config);
    }

    public static Map<String, String> turnipConfig(String era) {
        return turnipConfig(era, SOC_ADRENO);
    }

    public static String[] turnipKeys(String era) {
        return wantsVideoMemoryCap(era) ? new String[]{"maxDeviceMemory"} : new String[0];
    }

    // ===================== 环境变量 =====================

    public static boolean needsGlThreadDisabled(String era) {
        String normalized = normalize(era);
        return OLD_3D.equals(normalized) || ANY_2D.equals(normalized);
    }

    /**
     * 唯一 env 矩阵。应用时 {@link EraConfigText#applyEnv} 会先删除
     * {@link #controlledKeys()}，再写入这里的值，不会叠加旧档变量。
     */
    public static Map<String, String> envVars(String era, String route, int physicalRamMb) {
        Map<String, String> env = new LinkedHashMap<>();
        String normalized = normalize(era);
        if (!isPreset(normalized)) return Collections.emptyMap();

        if (OLD_3D.equals(normalized)) {
            env.put("mesa_glthread", "false");
            env.put("MESA_EXTENSION_MAX_YEAR", "2003");
            if (isAdreno(route)) env.put("TU_DEBUG", "noconform");
        }
        else if (ANY_2D.equals(normalized)) {
            env.put("mesa_glthread", "false");
            env.put("RENPY_LESS_MEMORY", "1");
            env.put("RENPY_GL_VSYNC", "0");
            env.put("RENPY_DISABLE_JOYSTICK", "1");
            if (isAdreno(route)) env.put("TU_DEBUG", "noconform");
        }
        else if (NEW_3D.equals(normalized)) {
            if (isAdreno(route)) env.put("TU_DEBUG", "noconform");
        }
        return Collections.unmodifiableMap(env);
    }

    public static Map<String, String> envVars(String era, String route) {
        return envVars(era, route, 0);
    }

    public static Map<String, String> envVars(String era) {
        return envVars(era, SOC_NON_ADRENO, 0);
    }

    /** 预设拥有的 env 键；应用/重置时按这份清单清场。 */
    public static String[] controlledKeys() {
        return CONTROLLED_ENV_KEYS.clone();
    }

    /** 兼容旧调用：返回全部可由预设清场的键；运行时不再强制改用户变量。 */
    public static String[] envVarsToRemove(String era) {
        return isPreset(era) ? controlledKeys() : new String[0];
    }

    // ===================== 驱动切换 / 说明 =====================

    /** 把预设矩阵套到当前 "vulkan,opengl" 上；空段保留用户当前选择。 */
    public static String applyDriverMatrix(String current, String era, String route) {
        String[] parts = parseDriver(current);
        String vulkan = vulkanDriver(era, route);
        String openGL = openGLDriver(era, route);
        return (vulkan.isEmpty() ? parts[0] : vulkan) + "," + (openGL.isEmpty() ? parts[1] : openGL);
    }

    public static String[] parseDriver(String graphicsDriver) {
        String value = graphicsDriver == null ? "" : graphicsDriver.trim();
        String[] parts = value.split(",");
        String vulkan = parts.length > 0 && !parts[0].isEmpty() ? parts[0] : VULKAN_VORTEK;
        String openGL = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : OPENGL_GLADIO;
        return new String[]{vulkan, openGL};
    }

    public static String displayName(String driver) {
        if (driver == null) return "";
        switch (driver.toLowerCase(Locale.ENGLISH)) {
            case VULKAN_TURNIP: return "Turnip";
            case VULKAN_VORTEK: return "Vortek";
            case OPENGL_VIRGL: return "VirGL";
            case OPENGL_GLADIO: return "Gladio";
            case "zink": return "Zink";
            case "wined3d": return "WineD3D";
            case "vkd3d": return "VKD3D";
            case "dxvk": return "DXVK";
            case "none": return "None";
            default: return driver;
        }
    }

    public static String warning(String era, String route) {
        if (NEW_3D.equals(normalize(era)) && !isAdreno(route)) {
            return "非 Adreno 安全路线使用 VirGL + WineD3D；DX10/11/12 不保证能进入，效果不理想时建议云游戏。";
        }
        return "";
    }

    public static String summary(String era, String route) {
        String normalized = normalize(era);
        String drivers = driverSummary(normalized, route);
        switch (normalized) {
            case OLD_3D:
                return "经典老游戏 DX7–DX9（2000-2010）：D8VK 关、显存 1GB、Win7（" + drivers + "）";
            case ANY_2D:
                return "2D / 视觉小说 / Galgame：cnc-ddraw、D8VK 关、显存 1GB、Win7（" + drivers + "）";
            case NEW_3D:
                return "3D 中高 / 次世代 DX10+：D8VK 关、Win10（" + drivers + "）";
            default:
                return "自定义：不套预设";
        }
    }

    public static String noteExtra(String era, String route) {
        String normalized = normalize(era);
        if (!isPreset(normalized)) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("\n\n唯一路线（").append(isAdreno(route) ? "Adreno" : "非 Adreno 安全路线")
            .append("）：").append(driverSummary(normalized, route));
        sb.append("\nCPU：按厂商/型号固定优先级命中 T1/T2/T3，唯一 Box64 参数；")
            .append("亲和性最多 4 核，native 与 WoW64 同列表。");
        String warn = warning(normalized, route);
        if (!warn.isEmpty()) sb.append("\n注意：").append(warn);
        return sb.toString();
    }

    public static String driverSummary(String era, String route) {
        String normalized = normalize(era);
        List<String> parts = new ArrayList<>();
        for (String id : new String[]{vulkanDriver(normalized, route), openGLDriver(normalized, route),
                                      dxwrapper(normalized, route)}) {
            if (id == null || id.isEmpty()) continue;
            parts.add(displayName(id));
        }
        if (ANY_2D.equals(normalized)) parts.add("cnc-ddraw");
        if (parts.isEmpty()) return "保持你自己的驱动设置";
        return String.join(" + ", parts);
    }
}
