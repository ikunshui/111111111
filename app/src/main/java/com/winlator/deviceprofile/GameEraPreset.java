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
 * 11.5 起新增「2D 游戏」档（TWO_D）：2D / 文字 / 视觉小说 / galgame，不按年代细分。
 * **警告：游戏里只要有 3D 场景（哪怕只是 3D 过场或 3D 人物立绘）就不要选这一档**，
 * 它刻意绕开 3D 管线：WineD3D + OpenGL、关 D8VK、关 Zink，3D 游戏选了会黑屏或直接崩。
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
    /**
     * 2D / 文字 / 视觉小说 / galgame（含 Ren'Py 这类 Python 引擎），不按年代细分。
     *
     * **游戏里只要有 3D 场景（3D 过场、3D 人物立绘、3D 背景）就不要选这一档**：
     * 这一档故意绕开 3D 管线（WineD3D + OpenGL、关 D8VK、不用 Zink），
     * 3D 游戏套上去大概率黑屏或 c0000005。
     */
    public static final String TWO_D = "2d";
    /** 十年前的游戏：DX10 / DX11，约 2011-2016。 */
    public static final String TENS = "dx11";
    /** 现代游戏：DX12 / Vulkan，约 2017 至今。 */
    public static final String MODERN = "dx12";

    /** 下拉框里的预设顺序，与值为空的自定义项分开维护。 */
    public static final String[] IDS = {CLASSIC, RETRO, TWO_D, TENS, MODERN};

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

    /**
     * 这一档是否要按 1GB 压显存。
     *
     * 只有古董（D3D8 / RenderWare 早期，GTA VC 那类）和 2D 两档压 1GB。
     *
     * 怀旧档（D3D9，如圣安地列斯）**不能压**：2026-12-13 实机给 2005 预设加上 1GB 之后，
     * 圣安地列斯从 R 星标到序章全黑、只有声音——D3D9 走 DXVK 时把显存上限报小，
     * 交换链/后缓冲分配不出来，画面就是一片黑。这一档恢复成"不碰显存"。
     */
    public static boolean wantsVideoMemoryCap(String era) {
        String normalized = normalize(era);
        return CLASSIC.equals(normalized) || TWO_D.equals(normalized);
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
        String normalized = normalize(era);
        // 只有现代档必须换 VKD3D（DXVK 不实现 D3D12）；
        // 2D 档故意退回 WineD3D：2D/galgame 不吃 Vulkan，少一层 DXVK 就少一类崩溃；
        // 其它年代保持容器当前的 DXVK，不再强制 WineD3D。
        if (MODERN.equals(normalized)) return "vkd3d";
        if (TWO_D.equals(normalized)) return "wined3d";
        return "";
    }

    /**
     * 这一档默认的 Windows 版本（WinVersions 的 identifier）。
     * 红警2/CS1.6 这类游戏在 Win10 下会直接起不来，所以必须跟着年代走。
     */
    public static String winVersion(String era) {
        switch (normalize(era)) {
            case CLASSIC:
            case RETRO:
            case TWO_D:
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
            case TWO_D:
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
        if (wantsVideoMemoryCap(normalized)) {
            // RenderWare / 早期 2D 引擎会把显存上限当成可用显存来算表面：
            // 不压到 1GB 就会申请失败（爆显存 / 黑屏 / c0000005）。
            config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
        }
        if (CLASSIC.equals(normalized) && lockFrameRate) {
            config.put("framerate", String.valueOf(CLASSIC_FRAME_RATE));
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 要写进 Turnip 驱动配置（graphicsDriverConfig 第一段）的键值。
     *
     * - 古董 / 怀旧 / 2D 压到 1GB（TU_OVERRIDE_HEAP_SIZE），和 DXVK 的 dxgi.maxDeviceMemory 保持一致；
     * - 呈现模式（presentMode）故意不动：它由 TurnipConfigDialog 统一管理，
     *   预设再写一遍会和用户手改的配置打架。
     */
    public static Map<String, String> turnipConfig(String era) {
        Map<String, String> config = new LinkedHashMap<>();
        if (wantsVideoMemoryCap(normalize(era))) {
            config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 预设写的环境变量。
     *
     * 古董档只关 mesa_glthread（GL 多线程在老游戏上容易死锁）。
     * 2D 档额外塞三个 Ren'Py 变量：它们对非 Ren'Py 游戏完全无害（没人读），
     * 但对 galgame 是最有效的兼容开关：
     * - RENPY_LESS_MEMORY=1    降低纹理/内存占用，手机上"爆显存"主要靠它；
     * - RENPY_GL_VSYNC=0       关垂直同步，模拟器里强制 60Hz 等待只会让画面更卡；
     * - RENPY_DISABLE_JOYSTICK=1 防止手柄被识别成鼠标乱点（Ren'Py 的经典问题）。
     */
    public static Map<String, String> envVars(String era) {
        Map<String, String> env = new LinkedHashMap<>();
        String normalized = normalize(era);
        if (CLASSIC.equals(normalized) || TWO_D.equals(normalized)) {
            // 老游戏 / 2D 在 GL 多线程渲染下容易死锁：强制关掉 glthread。
            env.put("mesa_glthread", "false");
        }
        if (TWO_D.equals(normalized)) {
            env.put("RENPY_LESS_MEMORY", "1");
            env.put("RENPY_GL_VSYNC", "0");
            env.put("RENPY_DISABLE_JOYSTICK", "1");
        }
        return Collections.unmodifiableMap(env);
    }

    /**
     * 需要从容器环境变量里删掉的键（"现代变量"）：古董档和 2D 档删。
     * mesa_glthread 不在这里：它由 envVars() 直接改成 false，保留这个键更好排查。
     */
    public static String[] envVarsToRemove(String era) {
        String normalized = normalize(era);
        if (!CLASSIC.equals(normalized) && !TWO_D.equals(normalized)) return new String[0];
        return new String[]{"ZINK_DESCRIPTORS", "ZINK_DEBUG"};
    }

    /**
     * 预设不创建的 D3D8 转译：古董档、2D 档关掉 D8VK，一律用 Wine 自带的原生 d3d8。
     * null 表示"不改容器的 D8VK 开关"。
     */
    public static Boolean d8vk(String era) {
        String normalized = normalize(era);
        // 怀旧档（D3D9，圣安地列斯那类）也关：2026-12-13 本机穷举出来的唯一能出图的组合里，
        // D8VK 是关着的；开着时 D3D9 游戏只出声不出画。D3D9 游戏本来也不需要 D3D8 转译。
        return CLASSIC.equals(normalized) || RETRO.equals(normalized) || TWO_D.equals(normalized)
            ? Boolean.FALSE : null;
    }

    /**
     * 强制使用的 OpenGL 驱动：古董档用 Zink，2D 档用 Gladio（原生 GL，不绕 Vulkan）。
     * 空串表示不动用户的 OpenGL 驱动。
     */
    public static String openGLDriver(String era) {
        String normalized = normalize(era);
        if (CLASSIC.equals(normalized)) return "zink";
        // 怀旧档走 VirGL：实机穷举（2026-12-13 OPPO K9，圣安地列斯）里
        // Gladio + D8VK 全黑只有声音，VirGL + 关 D8VK 直接出图，稳定 20~25 帧。
        if (RETRO.equals(normalized)) return "virgl";
        if (TWO_D.equals(normalized)) return "gladio";
        return "";
    }

    /**
     * 预设会碰到的环境变量：只有 mesa_glthread（2D 档还包含 RENPY_*）。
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
                return "怀旧游戏：VirGL、关 D8VK、1024x768、XP（不压显存、不换包装器）";
            case TWO_D:
                return "2D / 文字 / galgame：WineD3D、关 D8VK、Ren'Py 优化、显存 1GB、1024x768、XP";
            case TENS:
                return "十年前：分辨率/系统版本（DXVK 版本保持默认）";
            case MODERN:
                return "现代游戏：VKD3D";
            default:
                return "自定义：不套预设";
        }
    }
}
