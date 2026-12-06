package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 游戏年代预设：把"这个年代的游戏在手机上要怎么跑"翻译成容器级配置。
 *
 * 只负责规则表表达不了的部分（Direct3D 包装器 / 帧率上限 / DXVK 版本 / 最大显存），
 * 环境变量交给 assets/deviceprofile/rules.json 里 game.era 那几条规则，
 * 这样"页面上写的"和"启动时真正生效的"仍然是同一条链路。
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

    /** 古董游戏默认锁 30 帧：老游戏物理/动画常与帧率绑定，跑 60 反而会出错。 */
    public static final int CLASSIC_FRAME_RATE = 30;

    /**
     * 老游戏"DXVK 卡加载"的显存上限。K9 上实测 1GB 完全不卡；
     * 其它设备（8GB 内存以下、或 Adreno 6xx）可能需要降到 512。
     */
    public static final int COMPAT_MAX_DEVICE_MEMORY_MB = 1024;

    /**
     * 十年前这一档钉住 DXVK 2.3.1：2.4 起部分老 DX11 游戏出现着色器编译卡死。
     * 必须与 DefaultVersion.DXVK_231 一致（本类纯 Java，自检不能引用 android 依赖，所以不直接引用）。
     */
    public static final String TENS_DXVK_VERSION = "2.3.1";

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

    /**
     * 预设要换掉的 Direct3D 包装器；空字符串表示保持容器默认（DXVK）。
     * 只有 DX12 时代必须换 VKD3D —— DXVK 根本不实现 D3D12。
     */
    public static String dxwrapper(String era) {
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

    /** 这一档默认的容器分辨率；古董游戏用 800x600，老游戏不认宽屏。 */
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

    /** 写进 dxwrapperConfig 的键值；只填用户没填过的键。 */
    public static Map<String, String> dxwrapperConfig(String era) {
        Map<String, String> config = new LinkedHashMap<>();
        switch (normalize(era)) {
            case CLASSIC:
                // 避开 DXVK 2.4 的原生 d3d8：2.3.1 里没有 d3d8.dll，启动时自动落到 D8VK。
                config.put("version", TENS_DXVK_VERSION);
                config.put("framerate", String.valueOf(CLASSIC_FRAME_RATE));
                // 红警2 走 DirectDraw，cnc-ddraw 比 Wine 自带 ddraw 稳得多。
                config.put("ddrawWrapper", "cnc-ddraw");
                config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
                break;
            case RETRO:
                config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
                break;
            case TENS:
                config.put("version", TENS_DXVK_VERSION);
                break;
            default:
                break;
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 要写进 Turnip 驱动配置（graphicsDriverConfig 第一段）的键值。
     *
     * - maxDeviceMemory：老游戏贴图小，显存分配激进反而容易在加载阶段被回收，压到 1GB；
     * - 呈现模式（presentMode）故意不动：它由 TurnipConfigDialog 统一管理，
     *   预设再写一遍会和用户手改的配置打架。
     */
    public static Map<String, String> turnipConfig(String era) {
        Map<String, String> config = new LinkedHashMap<>();
        switch (normalize(era)) {
            case CLASSIC:
            case RETRO:
                config.put("maxDeviceMemory", String.valueOf(COMPAT_MAX_DEVICE_MEMORY_MB));
                break;
            default:
                break;
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 预设会碰到的环境变量全表。
     *
     * 0.4.1 起预设**不再写任何环境变量**：K9 那套 MESA_GL_VERSION_OVERRIDE / WINEESYNC=0
     * 在 SM7250 + Adreno 620 上会让 GTA VC 直接 page fault。环境变量交给设备规则表，
     * 预设只碰"容器配置"（分辨率 / 系统版本 / 包装器 / 显存 / 帧率 / DXVK 版本）。
     */
    public static String[] controlledKeys() {
        return new String[0];
    }

    /** 给日志/预览用的一行摘要。 */
    public static String summary(String era) {
        switch (normalize(era)) {
            case CLASSIC:
                return "古董游戏：DXVK 2.3.1 + D8VK、30 帧、显存 1GB";
            case RETRO:
                return "怀旧游戏：显存 1GB";
            case TENS:
                return "十年前：DXVK " + TENS_DXVK_VERSION;
            case MODERN:
                return "现代游戏：VKD3D、全核翻译";
            default:
                return "自定义：不套预设";
        }
    }
}
