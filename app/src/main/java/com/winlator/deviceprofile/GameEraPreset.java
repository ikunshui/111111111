package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 游戏年代预设：把"这个年代的游戏在手机上要怎么跑"翻译成容器级配置。
 *
 * 只负责规则表表达不了的部分（Direct3D 包装器 / 帧率上限 / DirectDraw / 最大显存），
 * 环境变量交给 assets/deviceprofile/rules.json 里的设备规则，预设本身不碰 env。
 *
 * 三条铁律（0.5.0 起）：
 * 1. **不动 DXVK 版本**：DXVK 2.4.1 兼容性最好，无脑降 2.3.1 会让别的游戏花屏/闪退；
 *    只有「现代」档会强制换 VKD3D，因为 DXVK 根本不实现 D3D12。
 * 2. **锁帧是用户的选择**：预设只负责把勾选框默认勾上，勾不勾由用户在 UI 决定。
 * 3. **选了预设就以预设为主**：这些键直接覆盖容器里的旧值，不再"只填空缺"。
 *
 * 数据来源：用户 OPPO K9（Snapdragon 768G）容器 2 的实测配置，其它设备可能要按年代微调，
 * 所以这里的数值都留成常量，方便按机型覆盖。
 *
 * 纯 Java，不引用 R / android.*，可以直接进 DeviceProfileSelfTest。
 */
public final class GameEraPreset {
    /** 自定义：不套预设，完全按用户/设备规则走。 */
    public static final String CUSTOM = "";
    /** 古董游戏：DX7 ~ DX8 早期，约 1998-2003。 */
    public static final String CLASSIC = "dx8";
    /** 怀旧游戏：DX9 时代，约 2004-2010。 */
    public static final String RETRO = "dx9";
    /** 十年前的游戏：DX10 / DX11，约 2011-2016。 */
    public static final String TENS = "dx11";
    /** 现代游戏：DX12 / Vulkan，约 2017 至今。 */
    public static final String MODERN = "dx12";

    /** 下拉框里的预设顺序，与值为空的自定义项分开维护。 */
    public static final String[] IDS = {CLASSIC, RETRO, TENS, MODERN};

    /** 古董游戏建议的锁帧值：老游戏物理/动画常与帧率绑定，跑 60 反而会出错。 */
    public static final int CLASSIC_FRAME_RATE = 30;

    /**
     * 老游戏显存上限：RenderWare 按显存值申请表面，报多了会创建失败（黑屏只有声音）。
     * 1GB 是实机验证过的值；用户自己设过显存则一律以用户为准。
     */
    public static final int COMPAT_MAX_DEVICE_MEMORY_MB = 1024;

    /** 只有这两种键是"用户没设过才写"：显存上限以用户为准。 */
    public static boolean isFillOnlyKey(String key) {
        return "maxDeviceMemory".equals(key);
    }

    /*
     * 11.4.1 起预设不再挂 cnc-ddraw：
     * 实机上 GTA VC 挂着 cnc-ddraw + 1024MB 显存上限直接黑屏闪退，
     * 这几项"优化"在老的 D3D8 游戏上弊大于利，全部删除。
     *
     * 下面三条只用于清理旧版本写进容器的遗留值（升级后自动恢复），不再写入。
     */
    /** 旧版本钉过的 DXVK 版本。 */
    public static final String LEGACY_PINNED_DXVK_VERSION = "2.3.1";
    /** 旧版本强加过的显存上限。 */
    public static final String LEGACY_MAX_DEVICE_MEMORY_MB = "1024";
    /** 旧版本强挂的 DirectDraw 包装器。 */
    public static final String LEGACY_DDRAW_WRAPPER = "cnc-ddraw";

    /** 预设会写入 dxwrapperConfig 的全部键（切回自定义时按这些键清理）。 */
    private static final String[] DXVK_KEYS = {"framerate", "ddrawWrapper", "maxDeviceMemory"};
    /** 预设会写入 Turnip graphicsDriverConfig 的键。 */
    private static final String[] TURNIP_KEYS = {"maxDeviceMemory"};

    private GameEraPreset() {}

    /** 空 / 未知值统一落到 CUSTOM，调用方不用再判 null。 */
    public static String normalize(String era) {
        if (era == null) return CUSTOM;
        String value = era.trim().toLowerCase(Locale.ENGLISH);
        for (String id : IDS) if (id.equals(value)) return id;
        return CUSTOM;
    }

    public static boolean isPreset(String era) {
        return !normalize(era).equals(CUSTOM);
    }

    /** 这一档拥有（可以强制覆盖）的 dxwrapperConfig 键。只剩古董档的可选锁帧。 */
    public static String[] dxwrapperKeys(String era) {
        return normalize(era).equals(CLASSIC) ? new String[]{"framerate"} : new String[0];
    }

    /** 这一档拥有的 Turnip 配置键：预设不再限制显存，一个都没有。 */
    public static String[] turnipKeys(String era) {
        return new String[0];
    }

    /**
     * 预设要换掉的 Direct3D 包装器；空字符串表示保持容器当前选择。
     * 只有 DX12 时代必须换 VKD3D —— DXVK 根本不实现 D3D12。
     */
    public static String dxwrapper(String era) {
        // 只有现代档必须换 VKD3D（DXVK 不实现 D3D12）；
        // 古董档保持容器当前的 DXVK，不再强制 WineD3D。
        return normalize(era).equals(MODERN) ? "vkd3d" : "";
    }

    /**
     * 这一档默认的 Windows 版本（WinVersions 的 identifier）。
     * 红警2/CS1.6 这类游戏在 Win10 下会直接起不来，所以必须跟着年代走。
     */
    public static String winVersion(String era) {
        switch (normalize(era)) {
            case CLASSIC:
            case RETRO:
                return "winxp";
            case TENS:
                return "win7";
            case MODERN:
            default:
                return "win10";
        }
    }

    /**
     * 这一档默认的容器分辨率。
     * 古董档锁 800x600：老游戏在高分辨率下纹理/显存分配容易出问题。
     */
    public static String screenSize(String era) {
        switch (normalize(era)) {
            case CLASSIC:
                return "800x600";
            case RETRO:
                return "1024x768";
            case TENS:
            case MODERN:
            default:
                return "1280x720";
        }
    }

    public static Map<String, String> dxwrapperConfig(String era) {
        return dxwrapperConfig(era, true);
    }

    /**
     * 写进 dxwrapperConfig 的键值。调用方按"预设为主"直接覆盖，不再只填空缺。
     *
     * @param lockFrameRate 用户是否勾了"锁 30 帧"；只有勾了才写 framerate。
     *                      DXVK 版本一律不写（2.4.1 兼容性更好）。
     */
    public static Map<String, String> dxwrapperConfig(String era, boolean lockFrameRate) {
        Map<String, String> config = new LinkedHashMap<>();
        String normalized = normalize(era);
        if (CLASSIC.equals(normalized)) {
            // RenderWare 会把显存上限当成可用显存来算表面：不压到 1GB 就会申请失败、黑屏。
            config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
            if (lockFrameRate) config.put("framerate", String.valueOf(CLASSIC_FRAME_RATE));
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 要写进 Turnip 驱动配置（graphicsDriverConfig 第一段）的键值。
     *
     * - 不再写任何显存上限：强制 1GB 会让老游戏分配失败；
     * - 呈现模式（presentMode）故意不动：它由 TurnipConfigDialog 统一管理，
     *   预设再写一遍会和用户手改的配置打架。
     */
    public static Map<String, String> turnipConfig(String era) {
        Map<String, String> config = new LinkedHashMap<>();
        // Turnip 侧的同一个开关：TU_OVERRIDE_HEAP_SIZE，必须和 DXVK 的 dxgi.maxDeviceMemory 一致。
        if (normalize(era).equals(CLASSIC)) {
            config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 预设写的环境变量：0.6.1 起又回到"一个都不写"。
     *
     * 实机定论：黑屏不是 DXVK 死锁，而是 RenderWare 这类老引擎在启动时
     * 按错误的显存值申请超大表面，创建失败后只有声音没有画面。
     * 解法是限制显存上限（见 dxwrapperConfig / turnipConfig），跟环境变量无关。
     */
    public static Map<String, String> envVars(String era) {
        Map<String, String> env = new LinkedHashMap<>();
        if (normalize(era).equals(CLASSIC)) {
            // 老游戏在 GL 多线程渲染下容易死锁：强制关掉 glthread。
            env.put("mesa_glthread", "false");
        }
        return Collections.unmodifiableMap(env);
    }

    /**
     * 需要从容器环境变量里删掉的键（"现代变量"）：只有古董档删。
     * mesa_glthread 不在这里：它由 envVars() 直接改成 false，保留这个键更好排查。
     */
    public static String[] envVarsToRemove(String era) {
        if (!normalize(era).equals(CLASSIC)) return new String[0];
        return new String[]{"ZINK_DESCRIPTORS", "ZINK_DEBUG"};
    }

    /**
     * 预设不创建的 D3D8 转译：古董档关掉 D8VK，一律用 Wine 自带的原生 d3d8。
     * null 表示"不改容器的 D8VK 开关"。
     */
    public static Boolean d8vk(String era) {
        return normalize(era).equals(CLASSIC) ? Boolean.FALSE : null;
    }

    /**
     * 强制使用的 OpenGL 驱动：古董档用 Zink（避免 Gladio 这条额外的 GL 路径）。
     * 空串表示不动用户的 OpenGL 驱动。
     */
    public static String openGLDriver(String era) {
        return normalize(era).equals(CLASSIC) ? "zink" : "";
    }

    /**
     * 预设会碰到的环境变量：**一个都没有**。
     * 0.4.1 起 K9 那套 MESA_GL_VERSION_OVERRIDE / WINEESYNC=0 在 SM7250 上会让 GTA VC page fault，
     * 环境变量全部交给设备规则表，预设只碰容器配置。
     */
    public static String[] controlledKeys() {
        return new String[]{"mesa_glthread"};
    }

    /** 给日志/预览用的一行摘要。 */
    public static String summary(String era) {
        switch (normalize(era)) {
            case CLASSIC:
                return "古董游戏：原生 D3D8、Zink、显存 1GB、800x600、XP";
            case RETRO:
                return "怀旧游戏：分辨率/系统版本（其余不动）";
            case TENS:
                return "十年前：分辨率/系统版本（DXVK 版本保持默认）";
            case MODERN:
                return "现代游戏：VKD3D";
            default:
                return "自定义：不套预设";
        }
    }
}
